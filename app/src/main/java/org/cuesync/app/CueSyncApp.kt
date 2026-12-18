package org.cuesync.app

import android.app.Application
import android.os.Build
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.PostActionRunner
import org.cuesync.app.engine.ScenarioAlarmScheduler
import org.cuesync.app.engine.ScenarioRepository

class CueSyncApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        AppPrefs.init(this)
        ScenarioRepository.init(this)
        PostActionRunner.init(this)
        ActionExecutor.restorePendingVolumesIfIdle(this)
        ScenarioAlarmScheduler.reconcileArmedAlarms(this)
        AppLogger.i(
            "App",
            "CueSync ${BuildConfig.VERSION_NAME} initialized on ${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})"
        )
    }
}
