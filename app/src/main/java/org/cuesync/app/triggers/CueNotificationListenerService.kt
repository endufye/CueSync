package org.cuesync.app.triggers

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.cuesync.app.core.AppLogger
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.ScenarioRepository
import org.cuesync.app.engine.TriggerType
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class CueNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        _isConnected.value = true
        AppLogger.i("NotifTrigger", "Notification listener connected.")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _isConnected.value = false
        AppLogger.i("NotifTrigger", "Notification listener disconnected.")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        // Never trigger on CueSync's own notifications or persistent ongoing bars
        if (sbn.packageName == packageName) return
        if (sbn.isOngoing) return

        val candidates = ScenarioRepository.scenarios.value.filter { sc ->
            sc.enabled &&
                sc.trigger.type == TriggerType.NOTIFICATION &&
                sc.actions.isNotEmpty()
        }
        if (candidates.isEmpty()) return

        val extras = sbn.notification?.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val combinedLower = "$title $text $bigText".lowercase(Locale.getDefault())
        val pkg = sbn.packageName.orEmpty()
        val now = System.currentTimeMillis()

        for (scenario in candidates) {
            val trigger = scenario.trigger
            if (!matchesPackageFilter(pkg, trigger.packageFilter)) {
                continue
            }

            val keywordFilter = trigger.keywordFilter.trim()
            if (keywordFilter.isNotEmpty() &&
                !combinedLower.contains(keywordFilter.lowercase(Locale.getDefault()))
            ) {
                continue
            }

            val cooldownMs = trigger.cooldownSeconds.coerceIn(1, 86_400) * 1000L
            val lastFired = lastFiredByScenario[scenario.id] ?: 0L
            if (now - lastFired < cooldownMs) {
                continue
            }

            lastFiredByScenario[scenario.id] = now
            AppLogger.i(
                "NotifTrigger",
                "Matched '${scenario.name}' from $pkg (cooldown=${trigger.cooldownSeconds}s)"
            )
            ActionExecutor.runScenario(applicationContext, scenario)
        }
    }

    private fun matchesPackageFilter(packageName: String, rawFilter: String): Boolean {
        val filter = rawFilter.trim().lowercase(Locale.US)
        if (filter.isEmpty()) return true
        val pkg = packageName.trim().lowercase(Locale.US)
        if (pkg.isEmpty()) return false

        return if ('.' in filter) {
            // Exact package or strict prefix (e.g. "com.whatsapp" does NOT match "evil.com.whatsapp.x")
            pkg == filter || pkg.startsWith("$filter.")
        } else {
            // Short app name matches only a full dot-separated package segment (e.g. "telegram" -> "org.telegram.messenger")
            pkg.split('.').any { it == filter }
        }
    }

    companion object {
        private val lastFiredByScenario = ConcurrentHashMap<String, Long>()

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        fun resetCooldowns() {
            lastFiredByScenario.clear()
        }
    }
}
