package org.cuesync.app.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.cuesync.app.MainActivity
import org.cuesync.app.R
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.core.ForegroundServiceGuard

class ExecutionForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val notification = buildNotification(this)

        val fgsType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            else -> 0
        }

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        } catch (t: Throwable) {
            AppLogger.e("FGS", "startForeground failed", t)
            guard.onForegroundFailed()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_STOP_SERVICE) {
            if (guard.onForceStopInStartCommand()) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }

        if (guard.onForegroundEntered(isIdleNow = ActionExecutor.activeRuns.value.isEmpty())) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        guard.onServiceDestroyed()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "CueSync Active Execution",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active scenario execution and Kill-Switch control"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "cuesync_exec_fgs"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START_OR_UPDATE = "org.cuesync.app.FGS_START_OR_UPDATE"
        private const val ACTION_STOP_SERVICE = "org.cuesync.app.FGS_STOP"

        private val guard = ForegroundServiceGuard("FGS")

        fun startOrUpdate(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, ExecutionForegroundService::class.java).apply {
                action = ACTION_START_OR_UPDATE
            }
            guard.requestStart(
                context = appCtx,
                intent = intent,
                alwaysDeliverIntent = false,
                onAlreadyRunning = { updateNotificationIfRunning(appCtx) }
            )
        }

        fun updateNotificationIfRunning(context: Context) {
            if (!guard.isRunning) return
            runCatching {
                val nm = context.applicationContext
                    .getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(context.applicationContext))
            }
        }

        fun stop(context: Context) {
            guard.requestStop(context.applicationContext, ExecutionForegroundService::class.java)
        }

        private fun buildNotification(context: Context): Notification {
            val isRu = AppPrefs.getSavedLanguage(context) == AppPrefs.LANG_RU
            val runs = ActionExecutor.activeRuns.value

            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                10,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            // Kill-Switch broadcast (reliable during FGS transitions on Android 14-17)
            val killIntent = Intent(context, ScenarioAlarmReceiver::class.java).apply {
                action = ScenarioAlarmScheduler.ACTION_KILL_ALL
            }
            val killPending = PendingIntent.getBroadcast(
                context,
                11,
                killIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = if (isRu) {
                "CueSync активен (${runs.size})"
            } else {
                "CueSync Active (${runs.size})"
            }
            val text = when {
                runs.isEmpty() -> if (isRu) "Завершение..." else "Finishing..."
                runs.size == 1 -> runs.first().title
                else -> runs.joinToString(", ") { it.title }.take(90)
            }
            val stopLabel = if (isRu) "СТОП ВСЁ" else "STOP ALL"

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_app_icon)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPending)
                .addAction(0, stopLabel, killPending)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        }
    }
}
