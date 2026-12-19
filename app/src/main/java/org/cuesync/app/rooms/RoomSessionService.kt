package org.cuesync.app.rooms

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
import androidx.core.content.ContextCompat
import org.cuesync.app.MainActivity
import org.cuesync.app.R
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.engine.ScenarioAlarmReceiver
import org.cuesync.app.engine.ScenarioAlarmScheduler

class RoomSessionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }

        // Android 12-17 contract: MUST call startForeground() before stopping if launched via startForegroundService()
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(this), fgsType)
        } catch (t: Throwable) {
            AppLogger.e("RoomFGS", "startForeground failed", t)
            synchronized(stateLock) {
                serviceRunning = false
                startRequested = false
                stopPending = false
            }
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_LEAVE_ROOM) {
            synchronized(stateLock) {
                serviceRunning = false
                startRequested = false
                stopPending = false
            }
            RoomSessionManager.disconnect(applicationContext, closeIfHost = false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val shouldStopNow: Boolean
        synchronized(stateLock) {
            startRequested = false
            val isIdle = RoomSessionManager.uiState.value.state == RoomConnectionState.IDLE
            if (stopPending || isIdle) {
                serviceRunning = false
                stopPending = false
                shouldStopNow = true
            } else {
                serviceRunning = true
                shouldStopNow = false
            }
        }

        if (shouldStopNow) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        synchronized(stateLock) {
            serviceRunning = false
            startRequested = false
            stopPending = false
        }
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "CueSync Internet Room",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active Internet Room sync session"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "cuesync_room_session"
        private const val NOTIFICATION_ID = 1004

        const val ACTION_START_OR_UPDATE = "org.cuesync.app.ROOM_FGS_START"
        const val ACTION_LEAVE_ROOM = "org.cuesync.app.ROOM_FGS_LEAVE"

        private val stateLock = Any()

        @Volatile
        private var startRequested = false

        @Volatile
        private var serviceRunning = false

        @Volatile
        private var stopPending = false

        fun startOrUpdate(context: Context) {
            val appCtx = context.applicationContext
            val needStartService: Boolean
            synchronized(stateLock) {
                stopPending = false
                if (serviceRunning) {
                    needStartService = false
                } else {
                    startRequested = true
                    needStartService = true
                }
            }

            if (!needStartService) {
                updateNotificationIfRunning(appCtx)
                return
            }

            val intent = Intent(appCtx, RoomSessionService::class.java).apply {
                action = ACTION_START_OR_UPDATE
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure { err ->
                synchronized(stateLock) {
                    startRequested = false
                    stopPending = false
                }
                AppLogger.w("RoomFGS", "Could not start RoomSessionService: ${err.message}")
            }
        }

        fun updateNotificationIfRunning(context: Context) {
            if (!serviceRunning) return
            runCatching {
                val nm = context.applicationContext
                    .getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(context.applicationContext))
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            val canStopDirectly: Boolean
            synchronized(stateLock) {
                when {
                    serviceRunning -> {
                        serviceRunning = false
                        startRequested = false
                        stopPending = false
                        canStopDirectly = true
                    }
                    startRequested -> {
                        // Service was requested via startForegroundService() but hasn't hit onStartCommand() yet.
                        // Do NOT call stopService() now or Android will throw ForegroundServiceDidNotStartInTimeException.
                        stopPending = true
                        canStopDirectly = false
                    }
                    else -> {
                        canStopDirectly = false
                    }
                }
            }
            if (canStopDirectly) {
                runCatching {
                    appCtx.stopService(Intent(appCtx, RoomSessionService::class.java))
                }
            }
        }

        private fun buildNotification(context: Context): Notification {
            val isRu = AppPrefs.getSavedLanguage(context) == AppPrefs.LANG_RU
            val st = RoomSessionManager.uiState.value

            val openPending = PendingIntent.getActivity(
                context,
                40,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val leavePending = PendingIntent.getService(
                context,
                41,
                Intent(context, RoomSessionService::class.java).apply {
                    action = ACTION_LEAVE_ROOM
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val killPending = PendingIntent.getBroadcast(
                context,
                42,
                Intent(context, ScenarioAlarmReceiver::class.java).apply {
                    action = ScenarioAlarmScheduler.ACTION_KILL_ALL
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = when (st.state) {
                RoomConnectionState.CONNECTING ->
                    if (isRu) "Комната: подключение..." else "Room: Connecting..."
                RoomConnectionState.HOST_ACTIVE ->
                    if (isRu) "Комната ${st.roomCode} (Хост)" else "Room ${st.roomCode} (Host)"
                RoomConnectionState.HOST_RECONNECTING ->
                    if (isRu) "Комната ${st.roomCode}: переподключение..." else "Room ${st.roomCode}: Reconnecting..."
                RoomConnectionState.MEMBER_ACTIVE ->
                    if (isRu) "Комната ${st.roomCode} (Участник)" else "Room ${st.roomCode} (Member)"
                RoomConnectionState.IDLE ->
                    if (isRu) "Интернет-комната" else "Internet Room"
            }

            val body = if (st.members.isNotEmpty()) {
                if (isRu) "Участников: ${st.members.size} • ${st.lastStatus}"
                else "Members: ${st.members.size} • ${st.lastStatus}"
            } else {
                st.lastStatus.ifBlank {
                    if (isRu) "Подключение к релею активно" else "Relay connection active"
                }
            }

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_app_icon)
                .setContentTitle(title)
                .setContentText(body)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPending)
                .addAction(0, if (isRu) "Выйти" else "Leave", leavePending)
                .addAction(0, if (isRu) "СТОП ВСЁ" else "STOP ALL", killPending)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        }
    }
}
