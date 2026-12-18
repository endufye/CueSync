package org.cuesync.app.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs

/**
 * Dedicated exported receiver strictly for OS-protected lifecycle broadcasts
 * (BOOT_COMPLETED, MY_PACKAGE_REPLACED, exact-alarm permission state changes).
 * Keeping this separate allows ScenarioAlarmReceiver to remain exported="false".
 */
class BootReconcileReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isSupported = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            ScenarioAlarmScheduler.isExactAlarmStateChangedAction(action)
        if (!isSupported) return

        val appCtx = context.applicationContext
        AppLogger.init(appCtx)
        AppPrefs.init(appCtx)
        ScenarioRepository.init(appCtx)
        PostActionRunner.init(appCtx)

        AppLogger.i("Boot", "OS event '$action': restoring pending volumes & reconciling armed timers.")
        ActionExecutor.restorePendingVolumesIfIdle(appCtx)
        ScenarioAlarmScheduler.reconcileArmedAlarms(appCtx)
    }
}
