package org.cuesync.app.bt

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.PostActionRunner
import java.io.File

object DeviceTelemetryHelper {

    fun collect(context: Context, latencyMs: Long = -1L): DeviceTelemetry {
        val appCtx = context.applicationContext

        val batteryIntent = runCatching {
            appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()

        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) {
            ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
        } else {
            -1
        }

        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenOn = pm?.isInteractive ?: true

        val cm = appCtx.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val hasFlash = runCatching {
            cm?.cameraIdList?.any { id ->
                cm.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } == true
        }.getOrDefault(false)

        val volumes = runCatching {
            ActionExecutor.getVolumeGuard(appCtx).snapshotAllPercents()
        }.getOrDefault(emptyMap())

        val mediaDir = File(appCtx.filesDir, "media")
        val readyMedia = runCatching {
            mediaDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(".part") }
                ?.map { it.name }
                ?.sorted()
                ?.take(50)
                ?: emptyList()
        }.getOrDefault(emptyList())

        val deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()

        return DeviceTelemetry(
            deviceName = deviceLabel,
            batteryPercent = batteryPct,
            isCharging = charging,
            screenOn = screenOn,
            hasFlash = hasFlash,
            rootPowerAllowed = PostActionRunner.isRootPowerAllowed(appCtx),
            activeRunsCount = ActionExecutor.activeRuns.value.size,
            volumes = volumes,
            readyMediaFiles = readyMedia,
            latencyMs = latencyMs,
            updatedAtMs = System.currentTimeMillis()
        )
    }
}
