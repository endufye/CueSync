package org.cuesync.app.core

import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Prevents Android 12-17 ForegroundServiceDidNotStartInTimeException caused by
 * calling stopService() before a queued startForegroundService() hits onStartCommand().
 */
class ForegroundServiceGuard(private val logTag: String) {
    private val lock = Any()
    private var pendingStarts = 0
    private var foregroundRunning = false
    private var stopPending = false

    val isRunning: Boolean
        get() = synchronized(lock) { foregroundRunning }

    /**
     * Starts the foreground service or notifies the caller if it is already active.
     * Set [alwaysDeliverIntent] = true when onStartCommand must re-run even if already running
     * (e.g., TriggerMonitorService refreshing sensors/receivers).
     */
    fun requestStart(
        context: Context,
        intent: Intent,
        alwaysDeliverIntent: Boolean = false,
        onAlreadyRunning: (() -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        val shouldCallStartFgs: Boolean
        val alreadyActive: Boolean

        synchronized(lock) {
            stopPending = false
            alreadyActive = foregroundRunning && pendingStarts == 0
            if (!alwaysDeliverIntent && (foregroundRunning || pendingStarts > 0)) {
                shouldCallStartFgs = false
            } else {
                pendingStarts++
                shouldCallStartFgs = true
            }
        }

        if (!shouldCallStartFgs) {
            if (alreadyActive) {
                onAlreadyRunning?.invoke()
            }
            return
        }

        runCatching {
            ContextCompat.startForegroundService(appCtx, intent)
        }.onFailure { err ->
            synchronized(lock) {
                if (pendingStarts > 0) pendingStarts--
                if (pendingStarts == 0 && !foregroundRunning) {
                    stopPending = false
                }
            }
            AppLogger.w(logTag, "Could not start foreground service: ${err.message}")
        }
    }

    /**
     * Safely stops the service. If a startForegroundService() call is still in flight,
     * defers stopping until onStartCommand() completes startForeground().
     */
    fun requestStop(context: Context, serviceClass: Class<out Service>) {
        val appCtx = context.applicationContext
        val canStopNow: Boolean

        synchronized(lock) {
            when {
                pendingStarts > 0 -> {
                    stopPending = true
                    canStopNow = false
                }
                foregroundRunning -> {
                    foregroundRunning = false
                    stopPending = false
                    canStopNow = true
                }
                else -> {
                    stopPending = false
                    canStopNow = false
                }
            }
        }

        if (canStopNow) {
            runCatching {
                appCtx.stopService(Intent(appCtx, serviceClass))
            }
        }
    }

    /** Call immediately after ServiceCompat.startForeground() throws. */
    fun onForegroundFailed() {
        synchronized(lock) {
            if (pendingStarts > 0) pendingStarts--
            foregroundRunning = false
            if (pendingStarts == 0) {
                stopPending = false
            }
        }
    }

    /**
     * Call inside onStartCommand() right after ServiceCompat.startForeground() succeeds
     * when handling an explicit notification stop/disconnect action.
     * Returns true if the service should stop itself immediately.
     */
    fun onForceStopInStartCommand(): Boolean {
        return synchronized(lock) {
            // Notification actions use PendingIntent.getService (not startForegroundService),
            // so do not decrement pendingStarts here.
            foregroundRunning = false
            if (pendingStarts > 0) {
                stopPending = true
                false
            } else {
                stopPending = false
                true
            }
        }
    }

    /**
     * Call inside onStartCommand() right after ServiceCompat.startForeground() succeeds.
     * Returns true if the service should immediately call stopForeground() and stopSelfResult(startId).
     */
    fun onForegroundEntered(isIdleNow: Boolean): Boolean {
        return synchronized(lock) {
            if (pendingStarts > 0) pendingStarts--
            val shouldStop = (stopPending || isIdleNow) && pendingStarts == 0
            if (shouldStop) {
                foregroundRunning = false
                stopPending = false
                true
            } else {
                foregroundRunning = true
                false
            }
        }
    }

    /** Call in Service.onDestroy(). */
    fun onServiceDestroyed() {
        synchronized(lock) {
            foregroundRunning = false
            if (pendingStarts == 0) {
                stopPending = false
            }
        }
    }
}
