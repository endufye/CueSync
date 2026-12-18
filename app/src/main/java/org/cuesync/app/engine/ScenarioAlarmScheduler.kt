package org.cuesync.app.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import org.cuesync.app.MainActivity
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.core.PermissionHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class ArmResult(
    val success: Boolean,
    val triggerAtEpochMs: Long = 0L,
    val usedExactAlarm: Boolean = true
)

object ScenarioAlarmScheduler {
    const val ACTION_FIRE_SCENARIO = "org.cuesync.app.ACTION_FIRE_SCENARIO"
    const val ACTION_KILL_ALL = "org.cuesync.app.ACTION_KILL_ALL"
    const val EXTRA_SCENARIO_ID = "extra_scenario_id"

    private const val ACTION_EXACT_ALARM_CHANGED =
        "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"

    fun computeTriggerEpochMs(trigger: ScenarioTrigger): Long {
        val now = System.currentTimeMillis()
        return when (trigger.type) {
            TriggerType.COUNTDOWN_SECONDS -> {
                now + trigger.countdownSeconds.coerceIn(1, 86_400) * 1000L
            }
            TriggerType.EXACT_TIME -> {
                val cal = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, trigger.hour.coerceIn(0, 23))
                    set(Calendar.MINUTE, trigger.minute.coerceIn(0, 59))
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (cal.timeInMillis <= now + 1000L) {
                    cal.add(Calendar.DAY_OF_YEAR, 1)
                }
                cal.timeInMillis
            }
            else -> now + 3000L
        }
    }

    fun armScenario(context: Context, scenario: CueScenario): ArmResult {
        val targetMs = computeTriggerEpochMs(scenario.trigger)
        return armScenarioAt(context, scenario, targetMs)
    }

    /** Schedules a scenario for an exact UTC epoch timestamp (also reused by BT & Rooms). */
    fun armScenarioAt(context: Context, scenario: CueScenario, triggerAtEpochMs: Long): ArmResult {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return ArmResult(success = false)

        val firePending = buildFirePendingIntent(appCtx, scenario.id)
        val showPending = PendingIntent.getActivity(
            appCtx,
            scenario.id.hashCode() xor 0x5A5A,
            Intent(appCtx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val exactAllowed = PermissionHelper.isExactAlarmGranted(appCtx)
        var usedExact = false

        try {
            if (exactAllowed) {
                val info = AlarmManager.AlarmClockInfo(triggerAtEpochMs, showPending)
                am.setAlarmClock(info, firePending)
                usedExact = true
            } else {
                AppLogger.w(
                    "Alarm",
                    "SCHEDULE_EXACT_ALARM not granted: falling back to inexact alarm (Android 12+ may restrict background FGS)."
                )
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, firePending)
                usedExact = false
            }
        } catch (sec: SecurityException) {
            AppLogger.w("Alarm", "Exact alarm blocked by OS, falling back to inexact: ${sec.message}")
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtEpochMs, firePending)
            usedExact = false
        } catch (t: Throwable) {
            AppLogger.e("Alarm", "Failed to schedule alarm for '${scenario.name}'", t)
            return ArmResult(success = false)
        }

        ScenarioRepository.updateArmedTimestamp(scenario.id, triggerAtEpochMs)
        val formatted = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(triggerAtEpochMs))
        AppLogger.i("Alarm", "Armed '${scenario.name}' for $formatted (exact=$usedExact)")
        return ArmResult(success = true, triggerAtEpochMs = triggerAtEpochMs, usedExactAlarm = usedExact)
    }

    /** Re-schedules still-future alarms and clears stale/expired timestamps after reboot or restart. */
    fun reconcileArmedAlarms(context: Context) {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        val armedList = ScenarioRepository.scenarios.value.filter { it.armedAtEpochMs != null }
        if (armedList.isEmpty()) return

        var rescheduled = 0
        var cleared = 0

        for (sc in armedList) {
            val targetMs = sc.armedAtEpochMs ?: continue
            if (targetMs <= now + 1000L) {
                ScenarioRepository.updateArmedTimestamp(sc.id, null)
                cleared++
            } else {
                val res = armScenarioAt(appCtx, sc, targetMs)
                if (res.success) {
                    rescheduled++
                } else {
                    ScenarioRepository.updateArmedTimestamp(sc.id, null)
                    cleared++
                }
            }
        }
        AppLogger.i("Alarm", "Reconciled armed timers: rescheduled=$rescheduled, clearedExpired=$cleared")
    }

    /** Cancels ONLY one specific armed scenario timer. */
    fun cancelScenario(context: Context, scenarioId: String) {
        val appCtx = context.applicationContext
        val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val pending = buildFirePendingIntent(appCtx, scenarioId)
        am?.cancel(pending)
        pending.cancel()
        ScenarioRepository.updateArmedTimestamp(scenarioId, null)
        AppLogger.i("Alarm", "Disarmed scenario $scenarioId")
    }

    /** Cancels ALL armed scenario timers. */
    fun cancelAll(context: Context) {
        val armed = ScenarioRepository.scenarios.value.filter { it.armedAtEpochMs != null }
        armed.forEach { cancelScenario(context, it.id) }
    }

    private fun buildFirePendingIntent(context: Context, scenarioId: String): PendingIntent {
        val intent = Intent(context, ScenarioAlarmReceiver::class.java).apply {
            action = ACTION_FIRE_SCENARIO
            putExtra(EXTRA_SCENARIO_ID, scenarioId)
        }
        return PendingIntent.getBroadcast(
            context,
            scenarioId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    internal fun isExactAlarmStateChangedAction(action: String?): Boolean {
        return action == ACTION_EXACT_ALARM_CHANGED ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
    }
}

class ScenarioAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val appCtx = context.applicationContext
        AppLogger.init(appCtx)
        AppPrefs.init(appCtx)
        ScenarioRepository.init(appCtx)
        PostActionRunner.init(appCtx)

        val action = intent?.action
        when {
            action == ScenarioAlarmScheduler.ACTION_KILL_ALL -> {
                AppLogger.w("Receiver", "Notification Kill-Switch pressed.")
                ActionExecutor.stopAll(appCtx, cancelAlarms = true)
            }

            action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED ||
                ScenarioAlarmScheduler.isExactAlarmStateChangedAction(action) -> {
                AppLogger.i("Receiver", "System event '$action': reconciling timers and volumes.")
                ActionExecutor.restorePendingVolumesIfIdle(appCtx)
                ScenarioAlarmScheduler.reconcileArmedAlarms(appCtx)
            }

            action == ScenarioAlarmScheduler.ACTION_FIRE_SCENARIO -> {
                val scenarioId = intent.getStringExtra(ScenarioAlarmScheduler.EXTRA_SCENARIO_ID)
                if (scenarioId.isNullOrBlank()) return

                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val wl = runCatching {
                    pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CueSync:AlarmBridge")?.apply {
                        acquire(10_000L)
                    }
                }.getOrNull()

                try {
                    ScenarioRepository.updateArmedTimestamp(scenarioId, null)
                    val scenario = ScenarioRepository.getById(scenarioId)
                    if (scenario == null) {
                        AppLogger.w("Receiver", "Alarm fired for unknown scenario $scenarioId")
                        return
                    }
                    AppLogger.i("Receiver", "Exact alarm fired for '${scenario.name}'")
                    ActionExecutor.runScenario(appCtx, scenario)
                } finally {
                    runCatching {
                        if (wl?.isHeld == true) wl.release()
                    }
                }
            }
        }
    }
}
