package org.cuesync.app.triggers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.cuesync.app.MainActivity
import org.cuesync.app.R
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.core.ForegroundServiceGuard
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.ScenarioAlarmReceiver
import org.cuesync.app.engine.ScenarioAlarmScheduler
import org.cuesync.app.engine.ScenarioRepository
import org.cuesync.app.engine.TriggerType
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

class TriggerMonitorService : Service(), SensorEventListener {

    private var receiverRegistered = false
    private var sensorRegistered = false
    private var sensorManager: SensorManager? = null

    private var lastPeakTimeMs = 0L
    private var shakeCount = 0

    private val eventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_USER_PRESENT -> {
                    AppLogger.i("TriggerMon", "Event received: SCREEN_UNLOCK (USER_PRESENT)")
                    fireMatchingScenarios(TriggerType.SCREEN_UNLOCK)
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    AppLogger.i("TriggerMon", "Event received: POWER_CONNECTED")
                    fireMatchingScenarios(TriggerType.CHARGING)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(this), fgsType)
        } catch (t: Throwable) {
            AppLogger.e("TriggerMon", "startForeground failed", t)
            guard.onForegroundFailed()
            _isRunning.value = false
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_STOP_MONITOR) {
            cleanupMonitors()
            _isRunning.value = false
            if (guard.onForceStopInStartCommand()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }

        if (guard.onForegroundEntered(isIdleNow = false)) {
            cleanupMonitors()
            _isRunning.value = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        setupMonitors()
        _isRunning.value = true
        updateNotification(this)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cleanupMonitors()
        guard.onServiceDestroyed()
        _isRunning.value = false
        super.onDestroy()
    }

    private fun setupMonitors() {
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_POWER_CONNECTED)
            }
            ContextCompat.registerReceiver(
                this,
                eventReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
            AppLogger.i("TriggerMon", "Broadcast listener registered (unlock/charging).")
        }

        val hasShakeTrigger = ScenarioRepository.scenarios.value.any {
            it.enabled && it.trigger.type == TriggerType.SHAKE && it.actions.isNotEmpty()
        }

        if (hasShakeTrigger && !sensorRegistered) {
            val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (sm != null && accel != null) {
                sensorManager = sm
                sm.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
                sensorRegistered = true
                AppLogger.i("TriggerMon", "Accelerometer shake listener registered.")
            } else {
                AppLogger.w("TriggerMon", "No accelerometer sensor available.")
            }
        } else if (!hasShakeTrigger && sensorRegistered) {
            runCatching { sensorManager?.unregisterListener(this) }
            sensorRegistered = false
            AppLogger.i("TriggerMon", "Accelerometer listener unregistered (no enabled SHAKE scenarios).")
        }
    }

    private fun cleanupMonitors() {
        if (receiverRegistered) {
            runCatching { unregisterReceiver(eventReceiver) }
            receiverRegistered = false
        }
        if (sensorRegistered) {
            runCatching { sensorManager?.unregisterListener(this) }
            sensorRegistered = false
        }
        AppLogger.i("TriggerMon", "Trigger monitors cleaned up (0 MB idle).")
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return

        val gx = event.values[0] / SensorManager.GRAVITY_EARTH
        val gy = event.values[1] / SensorManager.GRAVITY_EARTH
        val gz = event.values[2] / SensorManager.GRAVITY_EARTH
        val gForce = sqrt(gx * gx + gy * gy + gz * gz)

        if (gForce < SHAKE_G_THRESHOLD) return

        val now = System.currentTimeMillis()
        val delta = now - lastPeakTimeMs
        if (delta < 120L) return

        if (delta > 750L) {
            shakeCount = 1
        } else {
            shakeCount++
        }
        lastPeakTimeMs = now

        if (shakeCount >= 2) {
            shakeCount = 0
            AppLogger.i("TriggerMon", "Event detected: DOUBLE SHAKE (g=${"%.2f".format(Locale.US, gForce)})")
            fireMatchingScenarios(TriggerType.SHAKE)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun fireMatchingScenarios(type: TriggerType) {
        val now = System.currentTimeMillis()
        val matches = ScenarioRepository.scenarios.value.filter { sc ->
            sc.enabled && sc.trigger.type == type && sc.actions.isNotEmpty()
        }

        if (matches.isEmpty()) {
            AppLogger.w("TriggerMon", "Event $type ignored: 0 enabled scenarios with trigger=$type.")
            return
        }

        for (scenario in matches) {
            val cooldownMs = scenario.trigger.cooldownSeconds.coerceIn(1, 86_400) * 1000L
            val last = lastFiredByScenario[scenario.id] ?: 0L
            if (now - last < cooldownMs) {
                val leftSec = ((cooldownMs - (now - last)) / 1000L).coerceAtLeast(1L)
                AppLogger.i("TriggerMon", "Skipped '${scenario.name}' on $type (cooldown${leftSec}s left)")
                continue
            }

            lastFiredByScenario[scenario.id] = now
            AppLogger.i("TriggerMon", "Firing '${scenario.name}' on$type")
            ActionExecutor.runScenario(applicationContext, scenario)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "CueSync Trigger Monitor",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Monitors unlock, charging, and shake triggers when enabled"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "cuesync_trigger_mon"
        private const val NOTIFICATION_ID = 1002
        private const val SHAKE_G_THRESHOLD = 2.4f

        const val ACTION_START_OR_REFRESH = "org.cuesync.app.TRIGGER_MON_START"
        const val ACTION_STOP_MONITOR = "org.cuesync.app.TRIGGER_MON_STOP"

        private val guard = ForegroundServiceGuard("TriggerMon")
        private val lastFiredByScenario = ConcurrentHashMap<String, Long>()

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun startOrRefresh(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, TriggerMonitorService::class.java).apply {
                action = ACTION_START_OR_REFRESH
            }
            guard.requestStart(
                context = appCtx,
                intent = intent,
                alwaysDeliverIntent = true
            )
        }

        fun stop(context: Context) {
            _isRunning.value = false
            guard.requestStop(context.applicationContext, TriggerMonitorService::class.java)
        }

        private fun updateNotification(context: Context) {
            if (!guard.isRunning) return
            runCatching {
                val nm = context.applicationContext
                    .getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(context.applicationContext))
            }
        }

        private fun buildNotification(context: Context): Notification {
            val isRu = AppPrefs.getSavedLanguage(context) == AppPrefs.LANG_RU
            val dynamicCount = ScenarioRepository.scenarios.value.count { sc ->
                sc.enabled && sc.trigger.type in setOf(
                    TriggerType.SCREEN_UNLOCK,
                    TriggerType.CHARGING,
                    TriggerType.SHAKE
                )
            }

            val openPending = PendingIntent.getActivity(
                context,
                20,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val stopMonPending = PendingIntent.getService(
                context,
                21,
                Intent(context, TriggerMonitorService::class.java).apply {
                    action = ACTION_STOP_MONITOR
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val killPending = PendingIntent.getBroadcast(
                context,
                22,
                Intent(context, ScenarioAlarmReceiver::class.java).apply {
                    action = ScenarioAlarmScheduler.ACTION_KILL_ALL
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = if (isRu) {
                "Монитор триггеров активен ($dynamicCount)"
            } else {
                "Trigger Monitor Active ($dynamicCount)"
            }
            val body = if (isRu) {
                "Отслеживание разблокировки, зарядки и встряхивания"
            } else {
                "Listening for unlock, charging, and shake triggers"
            }

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_app_icon)
                .setContentTitle(title)
                .setContentText(body)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPending)
                .addAction(0, if (isRu) "Выключить" else "Turn Off", stopMonPending)
                .addAction(0, if (isRu) "СТОП ВСЁ" else "STOP ALL", killPending)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        }
    }
}
