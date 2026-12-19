package org.cuesync.app.engine

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.cuesync.app.core.AppLogger
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

class HardwareEffects(private val context: Context) {

    private val appContext = context.applicationContext
    private val cameraManager =
        appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val activeAudioTracks = CopyOnWriteArrayList<AudioTrack>()
    private val activeMediaPlayers = CopyOnWriteArrayList<MediaPlayer>()

    private val ttsMutex = Mutex()
    private val ttsLock = Any()
    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var activeTtsDeferred: CompletableDeferred<Unit>? = null

    private val flashLock = Any()
    private var cachedFlashCameraId: String? = null
    private var flashChecked = false

    private fun streamVolumeInfo(stream: AudioStreamType): String {
        val am = audioManager ?: return "vol=?"
        val androidStream = when (stream) {
            AudioStreamType.MUSIC -> AudioManager.STREAM_MUSIC
            AudioStreamType.ALARM -> AudioManager.STREAM_ALARM
            AudioStreamType.RING -> AudioManager.STREAM_RING
            AudioStreamType.NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
        }
        val cur = am.getStreamVolume(androidStream)
        val max = am.getStreamMaxVolume(androidStream)
        return "vol=$cur/$max"
    }

    // ===================== TORCH =====================

    fun hasFlash(): Boolean = findFlashCameraId() != null

    private fun findFlashCameraId(): String? {
        synchronized(flashLock) {
            if (flashChecked) return cachedFlashCameraId
            val cm = cameraManager ?: return null
            val queryResult = runCatching {
                val ids = cm.cameraIdList
                ids.firstOrNull { id ->
                    val chars = cm.getCameraCharacteristics(id)
                    chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                        chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                } ?: ids.firstOrNull { id ->
                    cm.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
            }
            if (queryResult.isSuccess) {
                cachedFlashCameraId = queryResult.getOrNull()
                flashChecked = true
            }
            return cachedFlashCameraId
        }
    }

    private fun setTorchRaw(on: Boolean): Boolean {
        val cm = cameraManager ?: return false
        val id = findFlashCameraId() ?: return false
        return try {
            cm.setTorchMode(id, on)
            true
        } catch (t: Throwable) {
            AppLogger.w("Torch", "setTorchMode($on) failed: ${t.message}")
            false
        }
    }

    suspend fun runTorch(
        pattern: TorchPattern,
        strobeHz: Float,
        durationMs: Long
    ) = withContext(Dispatchers.IO) {
        if (pattern == TorchPattern.OFF) {
            AppLogger.i("Torch", "Torch pattern is OFF — turning flash off.")
            setTorchRaw(false)
            return@withContext
        }
        if (!hasFlash()) {
            AppLogger.w("Torch", "No camera flash hardware available.")
            return@withContext
        }

        val totalMs = durationMs.coerceIn(200L, 120_000L)
        val endTime = System.currentTimeMillis() + totalMs

        try {
            when (pattern) {
                TorchPattern.STEADY -> {
                    if (setTorchRaw(true)) {
                        delay(totalMs)
                    }
                }

                TorchPattern.STROBE -> {
                    val hz = strobeHz.coerceIn(1f, 12f)
                    val halfPeriodMs = (500f / hz).toLong().coerceAtLeast(40L)
                    var state = false
                    while (isActive && System.currentTimeMillis() < endTime) {
                        state = !state
                        setTorchRaw(state)
                        val remaining = endTime - System.currentTimeMillis()
                        if (remaining <= 0L) break
                        delay(min(halfPeriodMs, remaining))
                    }
                }

                TorchPattern.SOS -> {
                    val unit = 180L
                    val sequence = listOf(
                        unit to unit, unit to unit, unit to (unit * 3),
                        (unit * 3) to unit, (unit * 3) to unit, (unit * 3) to (unit * 3),
                        unit to unit, unit to unit, unit to (unit * 6)
                    )
                    var idx = 0
                    while (isActive && System.currentTimeMillis() < endTime) {
                        val (onMs, offMs) = sequence[idx % sequence.size]
                        idx++
                        setTorchRaw(true)
                        delay(min(onMs, (endTime - System.currentTimeMillis()).coerceAtLeast(0L)))
                        setTorchRaw(false)
                        val rem = endTime - System.currentTimeMillis()
                        if (rem <= 0L) break
                        delay(min(offMs, rem))
                    }
                }

                TorchPattern.OFF -> setTorchRaw(false)
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            setTorchRaw(false)
        }
    }

    fun stopTorch() {
        setTorchRaw(false)
    }

    // ===================== VIBRATION =====================

    @Suppress("DEPRECATION")
    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    suspend fun runVibrate(
        preset: VibratePreset,
        customTimings: List<Long>,
        durationMs: Long
    ) = withContext(Dispatchers.Default) {
        val vibrator = getVibrator()
        if (vibrator == null || !vibrator.hasVibrator()) {
            AppLogger.w("Vibrate", "Device has no vibrator.")
            return@withContext
        }

        val totalMs = durationMs.coerceIn(150L, 60_000L)
        val pattern = when (preset) {
            VibratePreset.PULSE -> longArrayOf(0, 260, 140, 260, 140)
            VibratePreset.HEARTBEAT -> longArrayOf(0, 140, 110, 220, 520)
            VibratePreset.SOS -> longArrayOf(
                0, 150, 120, 150, 120, 150, 320,
                400, 120, 400, 120, 400, 320,
                150, 120, 150, 120, 150, 500
            )
            VibratePreset.CONTINUOUS -> longArrayOf(0, totalMs)
            VibratePreset.CUSTOM -> {
                val valid = customTimings.map { it.coerceIn(20L, 5000L) }
                if (valid.size >= 2) valid.toLongArray() else longArrayOf(0, 300, 200)
            }
        }

        val repeatIndex = if (preset == VibratePreset.CONTINUOUS) -1 else 0

        try {
            val effect = VibrationEffect.createWaveform(pattern, repeatIndex)
            vibrator.vibrate(effect)
            delay(totalMs)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.e("Vibrate", "Vibration error", t)
        } finally {
            runCatching { vibrator.cancel() }
        }
    }

    fun stopVibrate() {
        runCatching { getVibrator()?.cancel() }
    }

    // ===================== AUDIO (BUILT-IN + CUSTOM FILE) =====================

    private fun buildAudioAttributes(stream: AudioStreamType): AudioAttributes {
        val usage = when (stream) {
            AudioStreamType.ALARM -> AudioAttributes.USAGE_ALARM
            AudioStreamType.RING -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE
            AudioStreamType.NOTIFICATION -> AudioAttributes.USAGE_NOTIFICATION
            AudioStreamType.MUSIC -> AudioAttributes.USAGE_MEDIA
        }
        return AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }

    suspend fun runSound(
        builtInSound: BuiltInSoundId?,
        mediaFile: File?,
        stream: AudioStreamType,
        loop: Boolean,
        durationMs: Long,
        fadeInMs: Long
    ) {
        if (mediaFile != null && mediaFile.exists()) {
            playCustomMediaFile(mediaFile, stream, loop, durationMs, fadeInMs)
        } else {
            val id = builtInSound ?: BuiltInSoundId.ALARM_SIREN
            playBuiltInSynth(id, stream, loop, durationMs, fadeInMs)
        }
    }

    private suspend fun playCustomMediaFile(
        file: File,
        stream: AudioStreamType,
        loop: Boolean,
        durationMs: Long,
        fadeInMs: Long
    ) = withContext(Dispatchers.IO) {
        val player = MediaPlayer()
        activeMediaPlayers.add(player)
        try {
            player.setAudioAttributes(buildAudioAttributes(stream))
            player.setDataSource(file.absolutePath)
            player.isLooping = loop
            player.prepare()

            val targetDuration = if (durationMs > 0L) {
                durationMs.coerceIn(300L, 180_000L)
            } else {
                player.duration.toLong().coerceIn(500L, 180_000L)
            }

            if (fadeInMs > 0L) {
                player.setVolume(0.05f, 0.05f)
            } else {
                player.setVolume(1.0f, 1.0f)
            }

            player.start()
            AppLogger.i(
                "Audio",
                "Playing custom file '${file.name}' on $stream (${streamVolumeInfo(stream)}, ${targetDuration}ms)"
            )

            val start = System.currentTimeMillis()
            val effectiveFade = fadeInMs.coerceIn(0L, targetDuration)

            while (isActive && System.currentTimeMillis() - start < targetDuration) {
                val elapsed = System.currentTimeMillis() - start
                val stillPlaying = runCatching { player.isPlaying }.getOrDefault(false)
                if (!loop && elapsed > 300L && !stillPlaying) break
                if (effectiveFade > 0L) {
                    val vol = (0.05f + 0.95f * (elapsed.toFloat() / effectiveFade.toFloat()))
                        .coerceIn(0.05f, 1.0f)
                    if (runCatching { player.setVolume(vol, vol) }.isFailure) break
                }
                delay(50L)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.e("Audio", "MediaPlayer failed for ${file.name}", t)
        } finally {
            activeMediaPlayers.remove(player)
            runCatching {
                if (player.isPlaying) player.stop()
            }
            runCatching { player.release() }
        }
    }

    private suspend fun playBuiltInSynth(
        soundId: BuiltInSoundId,
        stream: AudioStreamType,
        loop: Boolean,
        durationMs: Long,
        fadeInMs: Long
    ) = withContext(Dispatchers.IO) {
        val sampleRate = 22050
        val pcm = synthesizePcm(soundId, sampleRate)
        val byteLen = pcm.size * 2
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )

        var track: AudioTrack? = null
        try {
            val built = AudioTrack.Builder()
                .setAudioAttributes(buildAudioAttributes(stream))
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(byteLen, minBuf))
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            if (built.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { built.release() }
                AppLogger.w("Audio", "AudioTrack failed to initialize for $soundId")
                return@withContext
            }

            track = built
            activeAudioTracks.add(built)

            built.write(pcm, 0, pcm.size)
            val clipDurationMs = (pcm.size * 1000L) / sampleRate
            val targetDuration = if (durationMs > 0L) {
                durationMs.coerceIn(300L, 120_000L)
            } else {
                clipDurationMs
            }

            if (loop || targetDuration > clipDurationMs) {
                built.setLoopPoints(0, pcm.size, -1)
            }

            if (fadeInMs > 0L) {
                built.setVolume(0.05f)
            } else {
                built.setVolume(1.0f)
            }

            built.play()
            AppLogger.i(
                "Audio",
                "Playing built-in $soundId on $stream (${streamVolumeInfo(stream)}, ${targetDuration}ms)"
            )

            val start = System.currentTimeMillis()
            val effectiveFade = fadeInMs.coerceIn(0L, targetDuration)
            while (isActive && System.currentTimeMillis() - start < targetDuration) {
                if (effectiveFade > 0L) {
                    val elapsed = System.currentTimeMillis() - start
                    val vol = (0.05f + 0.95f * (elapsed.toFloat() / effectiveFade.toFloat()))
                        .coerceIn(0.05f, 1.0f)
                    if (runCatching { built.setVolume(vol) }.isFailure) break
                }
                delay(40L)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.e("Audio", "AudioTrack failed for $soundId", t)
        } finally {
            track?.let { t ->
                activeAudioTracks.remove(t)
                runCatching { t.stop() }
                runCatching { t.release() }
            }
        }
    }

    private fun synthesizePcm(soundId: BuiltInSoundId, sampleRate: Int): ShortArray {
        val durationSec = when (soundId) {
            BuiltInSoundId.ALARM_SIREN -> 1.4
            BuiltInSoundId.AIRHORN -> 1.0
            BuiltInSoundId.RADAR_PING -> 1.1
            BuiltInSoundId.CYBER_ALERT -> 1.0
            BuiltInSoundId.GLITCH_PULSE -> 0.9
        }
        val count = (sampleRate * durationSec).toInt()
        val out = ShortArray(count)
        var phase = 0.0

        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate
            val progress = i.toDouble() / count
            val sample: Double = when (soundId) {
                BuiltInSoundId.ALARM_SIREN -> {
                    val freq = 720.0 + 420.0 * sin(2.0 * PI * 1.4 * t)
                    phase += 2.0 * PI * freq / sampleRate
                    0.85 * sin(phase) + 0.15 * sin(phase * 3.0)
                }
                BuiltInSoundId.AIRHORN -> {
                    val f1 = 440.0
                    val f2 = 554.37
                    val f3 = 659.25
                    val env = if (progress > 0.85) (1.0 - progress) / 0.15 else 1.0
                    val raw = sin(2.0 * PI * f1 * t) + 0.8 * sin(2.0 * PI * f2 * t) + 0.7 * sin(2.0 * PI * f3 * t)
                    (raw / 2.2).coerceIn(-0.95, 0.95) * env
                }
                BuiltInSoundId.RADAR_PING -> {
                    val env = kotlin.math.exp(-4.2 * t)
                    sin(2.0 * PI * 1480.0 * t) * env
                }
                BuiltInSoundId.CYBER_ALERT -> {
                    val step = (progress * 4.0).toInt()
                    val freq = when (step) {
                        0 -> 880.0
                        1 -> 1320.0
                        2 -> 990.0
                        else -> 1760.0
                    }
                    val localPos = (progress * 4.0) - step
                    val env = if (localPos > 0.75) 0.0 else 1.0
                    (0.75 * sin(2.0 * PI * freq * t) + 0.25 * sin(4.0 * PI * freq * t)) * env
                }
                BuiltInSoundId.GLITCH_PULSE -> {
                    val gate = if (((i / 550) % 2) == 0) 1.0 else 0.15
                    val freq = if (((i / 1100) % 2) == 0) 520.0 else 1560.0
                    sin(2.0 * PI * freq * t) * gate
                }
            }
            val edge = min(1.0, min(i / 110.0, (count - 1 - i) / 110.0))
            out[i] = (sample * edge * Short.MAX_VALUE * 0.75).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        return out
    }

    // ===================== TEXT TO SPEECH (SERIALIZED) =====================

    suspend fun runTts(
        text: String,
        speechRate: Float,
        pitch: Float,
        stream: AudioStreamType
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            AppLogger.w("TTS", "Skipped TTS: text is empty.")
            return
        }

        ttsMutex.withLock {
            val engine = getOrInitTts() ?: run {
                AppLogger.w("TTS", "TextToSpeech engine unavailable on this device.")
                return
            }

            val done = CompletableDeferred<Unit>()
            activeTtsDeferred = done
            val utteranceId = "cue_${UUID.randomUUID()}"

            try {
                engine.setAudioAttributes(buildAudioAttributes(stream))
                engine.setSpeechRate(speechRate.coerceIn(0.4f, 2.5f))
                engine.setPitch(pitch.coerceIn(0.4f, 2.0f))
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit
                    override fun onDone(id: String?) {
                        if (id == utteranceId) done.complete(Unit)
                    }
                    @Deprecated("Required override for older Android APIs")
                    override fun onError(id: String?) {
                        if (id == utteranceId) done.complete(Unit)
                    }
                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId) done.complete(Unit)
                    }
                })

                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
                }
                val result = engine.speak(clean, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
                if (result != TextToSpeech.SUCCESS) {
                    AppLogger.w("TTS", "TTS speak() returned $result")
                    done.complete(Unit)
                } else {
                    AppLogger.i("TTS", "Speaking ${clean.length} chars on $stream (${streamVolumeInfo(stream)})")
                }

                withTimeoutOrNull(30_000L) {
                    while (currentCoroutineContext().isActive && !done.isCompleted) {
                        delay(50L)
                    }
                }
            } catch (ce: CancellationException) {
                runCatching { engine.stop() }
                throw ce
            } finally {
                if (activeTtsDeferred === done) activeTtsDeferred = null
            }
        }
    }

    private suspend fun getOrInitTts(): TextToSpeech? {
        synchronized(ttsLock) { tts }?.let { return it }
        val initDeferred = CompletableDeferred<Boolean>()
        var instance: TextToSpeech? = null
        try {
            withContext(Dispatchers.Main) {
                instance = TextToSpeech(appContext) { status ->
                    initDeferred.complete(status == TextToSpeech.SUCCESS)
                }
            }
            val ok = withTimeoutOrNull(5000L) { initDeferred.await() } == true
            return synchronized(ttsLock) {
                if (ok && instance != null) {
                    tts = instance
                    instance
                } else {
                    runCatching { instance?.shutdown() }
                    null
                }
            }
        } catch (ce: CancellationException) {
            runCatching { instance?.shutdown() }
            throw ce
        } catch (t: Throwable) {
            AppLogger.w("TTS", "TextToSpeech init failed: ${t.message}")
            runCatching { instance?.shutdown() }
            return null
        }
    }

    // ===================== STOP ALL =====================

    fun stopAll() {
        stopTorch()
        stopVibrate()

        activeAudioTracks.forEach { track ->
            runCatching { track.stop() }
            runCatching { track.release() }
        }
        activeAudioTracks.clear()

        activeMediaPlayers.forEach { player ->
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.release() }
        }
        activeMediaPlayers.clear()

        activeTtsDeferred?.complete(Unit)
        activeTtsDeferred = null
        val oldTts = synchronized(ttsLock) {
            val ref = tts
            tts = null
            ref
        }
        if (oldTts != null) {
            runCatching { oldTts.stop() }
            runCatching { oldTts.shutdown() }
        }
    }
}
