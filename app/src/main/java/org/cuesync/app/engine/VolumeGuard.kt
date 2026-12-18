package org.cuesync.app.engine

import android.content.Context
import android.media.AudioManager
import android.os.Build
import org.cuesync.app.core.AppLogger
import kotlin.math.roundToInt

data class VolumeSetResult(
    val success: Boolean,
    val appliedPercent: Int,
    val dndBlocked: Boolean = false
)

class VolumeGuard(context: Context) {

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val lock = Any()
    // Stores the first captured original volume index per Android stream type
    private val savedOriginalVolumes = mutableMapOf<Int, Int>()

    fun toAndroidStream(stream: AudioStreamType): Int = when (stream) {
        AudioStreamType.MUSIC -> AudioManager.STREAM_MUSIC
        AudioStreamType.ALARM -> AudioManager.STREAM_ALARM
        AudioStreamType.RING -> AudioManager.STREAM_RING
        AudioStreamType.NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
    }

    fun getVolumePercent(stream: AudioStreamType): Int {
        val androidStream = toAndroidStream(stream)
        val max = audioManager.getStreamMaxVolume(androidStream)
        if (max <= 0) return 0
        val current = audioManager.getStreamVolume(androidStream)
        return ((current.toFloat() / max.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
    }

    fun snapshotAllPercents(): Map<AudioStreamType, Int> =
        AudioStreamType.entries.associateWith { getVolumePercent(it) }

    fun setVolumePercent(
        stream: AudioStreamType,
        percent: Int,
        rememberForRestore: Boolean
    ): VolumeSetResult {
        val clamped = percent.coerceIn(0, 100)
        val androidStream = toAndroidStream(stream)
        val max = audioManager.getStreamMaxVolume(androidStream)
        val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            audioManager.getStreamMinVolume(androidStream)
        } else {
            0
        }

        val targetIndex = (min + ((max - min) * (clamped / 100f))).roundToInt().coerceIn(min, max)

        return synchronized(lock) {
            if (rememberForRestore && !savedOriginalVolumes.containsKey(androidStream)) {
                savedOriginalVolumes[androidStream] = audioManager.getStreamVolume(androidStream)
            }

            try {
                audioManager.setStreamVolume(androidStream, targetIndex, 0)
                val actual = getVolumePercent(stream)
                AppLogger.i(
                    "Volume",
                    "Set $stream -> $clamped% (index $targetIndex/$max, restore=$rememberForRestore)"
                )
                VolumeSetResult(success = true, appliedPercent = actual)
            } catch (sec: SecurityException) {
                // Happens on RING/NOTIFICATION if Do Not Disturb is active and DND policy wasn't granted
                AppLogger.w(
                    "Volume",
                    "DND blocked volume change on $stream (grant optional DND permission or use ALARM): ${sec.message}"
                )
                VolumeSetResult(
                    success = false,
                    appliedPercent = getVolumePercent(stream),
                    dndBlocked = true
                )
            } catch (t: Throwable) {
                AppLogger.e("Volume", "Failed to set volume on $stream", t)
                VolumeSetResult(success = false, appliedPercent = getVolumePercent(stream))
            }
        }
    }

    fun restoreAll() {
        synchronized(lock) {
            if (savedOriginalVolumes.isEmpty()) return
            for ((androidStream, originalIndex) in savedOriginalVolumes) {
                try {
                    audioManager.setStreamVolume(androidStream, originalIndex, 0)
                } catch (sec: SecurityException) {
                    AppLogger.w("Volume", "Skipped restore on stream $androidStream due to DND")
                } catch (t: Throwable) {
                    AppLogger.e("Volume", "Error restoring stream $androidStream", t)
                }
            }
            AppLogger.i("Volume", "Restored ${savedOriginalVolumes.size} audio stream(s).")
            savedOriginalVolumes.clear()
        }
    }
}
