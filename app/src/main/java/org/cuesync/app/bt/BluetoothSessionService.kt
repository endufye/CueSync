package org.cuesync.app.bt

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

class BluetoothSessionService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(this), fgsType)
            serviceRunning = true
        } catch (t: Throwable) {
            AppLogger.e("BtFGS", "startForeground failed", t)
            serviceRunning = false
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_DISCONNECT_BT) {
            BtSessionManager.disconnect(applicationContext)
            serviceRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        // Prevent stuck FGS if session already finished before onStartCommand ran
        if (BtSessionManager.uiState.value.state == BtConnectionState.IDLE) {
            serviceRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceRunning = false
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "CueSync Bluetooth Remote",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active Bluetooth RFCOMM remote control session"
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "cuesync_bt_session"
        private const val NOTIFICATION_ID = 1003

        const val ACTION_START_OR_UPDATE = "org.cuesync.app.BT_FGS_START"
        const val ACTION_DISCONNECT_BT = "org.cuesync.app.BT_FGS_DISCONNECT"

        @Volatile
        private var serviceRunning = false

        fun startOrUpdate(context: Context) {
            val appCtx = context.applicationContext
            if (serviceRunning) {
                updateNotificationIfRunning(appCtx)
                return
            }
            val intent = Intent(appCtx, BluetoothSessionService::class.java).apply {
                action = ACTION_START_OR_UPDATE
            }
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure { err ->
                AppLogger.w("BtFGS", "Could not start BluetoothSessionService: ${err.message}")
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
            serviceRunning = false
            runCatching {
                appCtx.stopService(Intent(appCtx, BluetoothSessionService::class.java))
            }
        }

        private fun buildNotification(context: Context): Notification {
            val isRu = AppPrefs.getSavedLanguage(context) == AppPrefs.LANG_RU
            val bt = BtSessionManager.uiState.value

            val openPending = PendingIntent.getActivity(
                context,
                30,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val discPending = PendingIntent.getService(
                context,
                31,
                Intent(context, BluetoothSessionService::class.java).apply {
                    action = ACTION_DISCONNECT_BT
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val killPending = PendingIntent.getBroadcast(
                context,
                32,
                Intent(context, ScenarioAlarmReceiver::class.java).apply {
                    action = ScenarioAlarmScheduler.ACTION_KILL_ALL
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val title = when (bt.state) {
                BtConnectionState.TARGET_LISTENING ->
                    if (isRu) "BT Приёмник: ожидание" else "BT Target: Listening"
                BtConnectionState.TARGET_AWAITING_APPROVAL ->
                    if (isRu) "Входящий BT-пульт (код ${bt.confirmCode})" else "Incoming BT Remote (code ${bt.confirmCode})"
                BtConnectionState.TARGET_CONNECTED ->
                    if (isRu) "BT Приёмник: ${bt.peerName}" else "BT Target: ${bt.peerName}"
                BtConnectionState.CONTROLLER_CONNECTING,
                BtConnectionState.CONTROLLER_AWAITING_APPROVAL ->
                    if (isRu) "BT Пульт: подключение..." else "BT Controller: Connecting..."
                BtConnectionState.CONTROLLER_CONNECTED ->
                    if (isRu) "BT Пульт → ${bt.peerName}" else "BT Controller -> ${bt.peerName}"
                BtConnectionState.IDLE ->
                    if (isRu) "Bluetooth-сессия" else "Bluetooth Session"
            }

            val body = bt.lastStatusMessage.ifBlank {
                if (isRu) "Прямой канал RFCOMM активен" else "Direct RFCOMM link active"
            }

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_app_icon)
                .setContentTitle(title)
                .setContentText(body)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPending)
                .addAction(0, if (isRu) "Отключить BT" else "Disconnect", discPending)
                .addAction(0, if (isRu) "СТОП ВСЁ" else "STOP ALL", killPending)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        }
    }
}
