package org.cuesync.app.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.cuesync.app.core.AppLogger
import java.io.File
import java.util.UUID

sealed class MediaImportResult {
    data class Success(val fileName: String, val sizeBytes: Long) : MediaImportResult()
    data class TooLarge(val maxBytes: Long) : MediaImportResult()
    data class Error(val reason: String) : MediaImportResult()
}

object ScenarioRepository {
    const val MAX_MEDIA_BYTES = 1_572_864L // 1.5 MB hard limit

    val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private var scenariosFile: File? = null
    private var mediaDir: File? = null

    private val _scenarios = MutableStateFlow<List<CueScenario>>(emptyList())
    val scenarios: StateFlow<List<CueScenario>> = _scenarios.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            val appCtx = context.applicationContext
            scenariosFile = File(appCtx.filesDir, "scenarios.json")
            mediaDir = File(appCtx.filesDir, "media").apply {
                if (!exists()) mkdirs()
            }

            val file = scenariosFile!!
            if (file.exists()) {
                val loaded = runCatching {
                    json.decodeFromString<List<CueScenario>>(file.readText())
                }.onFailure { err ->
                    AppLogger.e("Repo", "Failed to parse scenarios.json, keeping empty list", err)
                }.getOrDefault(emptyList())
                _scenarios.value = loaded
            } else {
                val starter = createStarterScenarios()
                _scenarios.value = starter
                saveLocked(starter)
                AppLogger.i("Repo", "Created ${starter.size} starter scenarios.")
            }
        }
    }

    fun getById(id: String): CueScenario? = _scenarios.value.firstOrNull { it.id == id }

    fun upsert(scenario: CueScenario) {
        synchronized(lock) {
            val current = _scenarios.value.toMutableList()
            val idx = current.indexOfFirst { it.id == scenario.id }
            if (idx >= 0) {
                current[idx] = scenario
            } else {
                current.add(0, scenario)
            }
            _scenarios.value = current
            saveLocked(current)
            AppLogger.i("Repo", "Saved scenario '${scenario.name}' (${scenario.actions.size} actions)")
        }
    }

    fun delete(id: String) {
        synchronized(lock) {
            val updated = _scenarios.value.filterNot { it.id == id }
            _scenarios.value = updated
            saveLocked(updated)
            AppLogger.i("Repo", "Deleted scenario $id")
        }
    }

    fun updateArmedTimestamp(id: String, epochMs: Long?) {
        synchronized(lock) {
            val current = _scenarios.value.map { sc ->
                if (sc.id == id) sc.copy(armedAtEpochMs = epochMs) else sc
            }
            _scenarios.value = current
            saveLocked(current)
        }
    }

    fun resolveMediaFile(context: Context, fileName: String?): File? {
        if (fileName.isNullOrBlank()) return null
        val dir = mediaDir ?: File(context.applicationContext.filesDir, "media")
        val sanitized = File(fileName).name
        val candidate = File(dir, sanitized)
        return candidate.takeIf { it.exists() && it.isFile }
    }

    fun importMediaUri(context: Context, uri: Uri, prefix: String): MediaImportResult {
        return try {
            val appCtx = context.applicationContext
            val dir = mediaDir ?: File(appCtx.filesDir, "media").also {
                if (!it.exists()) it.mkdirs()
                mediaDir = it
            }

            val resolver = appCtx.contentResolver
            val originalName = queryDisplayName(context, uri) ?: "$prefix.bin"
            val ext = originalName.substringAfterLast('.', "").lowercase()
                .filter { it.isLetterOrDigit() }
                .take(8)
                .ifEmpty { "bin" }

            val targetName = "${prefix}_${UUID.randomUUID().toString().take(8)}.$ext"
            val targetFile = File(dir, targetName)

            var totalBytes = 0L
            resolver.openInputStream(uri)?.use { input ->
                targetFile.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        totalBytes += read
                        if (totalBytes > MAX_MEDIA_BYTES) {
                            targetFile.delete()
                            AppLogger.w("Repo", "Rejected media > 1.5 MB: $originalName")
                            return MediaImportResult.TooLarge(MAX_MEDIA_BYTES)
                        }
                        output.write(buffer, 0, read)
                    }
                }
            } ?: return MediaImportResult.Error("Cannot open selected file")

            AppLogger.i("Repo", "Imported media '$targetName' ($totalBytes bytes)")
            MediaImportResult.Success(targetName, totalBytes)
        } catch (t: Throwable) {
            AppLogger.e("Repo", "Media import failed", t)
            MediaImportResult.Error(t.message ?: "Import error")
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }

    private fun saveLocked(list: List<CueScenario>) {
        val file = scenariosFile ?: return
        runCatching {
            val tmp = File(file.parentFile, "scenarios.json.tmp")
            tmp.writeText(json.encodeToString(list))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure { err ->
            AppLogger.e("Repo", "Failed to save scenarios.json", err)
        }
    }

    private fun createStarterScenarios(): List<CueScenario> = listOf(
        CueScenario(
            id = "demo-cyber-alert",
            name = "Cyber Alert Demo",
            executionMode = ExecutionMode.PARALLEL,
            trigger = ScenarioTrigger(type = TriggerType.COUNTDOWN_SECONDS, countdownSeconds = 5),
            actions = listOf(
                CueAction(
                    type = ActionType.VOLUME,
                    stream = AudioStreamType.ALARM,
                    levelPercent = 70,
                    autoRestoreVolume = true
                ),
                CueAction(
                    type = ActionType.SOUND,
                    builtInSound = BuiltInSoundId.CYBER_ALERT,
                    stream = AudioStreamType.ALARM,
                    durationMs = 3500L,
                    fadeInMs = 600L
                ),
                CueAction(
                    type = ActionType.TORCH,
                    torchPattern = TorchPattern.STROBE,
                    strobeHz = 6f,
                    durationMs = 3500L
                ),
                CueAction(
                    type = ActionType.VIBRATE,
                    vibratePreset = VibratePreset.PULSE,
                    durationMs = 3000L
                ),
                CueAction(
                    type = ActionType.OVERLAY,
                    overlayMode = OverlayMode.TEXT,
                    title = "CUESYNC SIGNAL",
                    body = "Double tap to dismiss",
                    bgColorHex = "#070A12",
                    textColorHex = "#00F0FF",
                    brightnessPercent = 85,
                    durationMs = 4500L,
                    closeOnDoubleTap = true
                )
            )
        ),
        CueScenario(
            id = "demo-tts-prank",
            name = "Voice + Fake Update",
            executionMode = ExecutionMode.SEQUENTIAL,
            trigger = ScenarioTrigger(type = TriggerType.MANUAL),
            actions = listOf(
                CueAction(
                    type = ActionType.VOLUME,
                    stream = AudioStreamType.ALARM,
                    levelPercent = 65,
                    autoRestoreVolume = true
                ),
                CueAction(
                    type = ActionType.TTS,
                    text = "System synchronization complete.",
                    speechRate = 1.0f,
                    pitch = 0.95f,
                    stream = AudioStreamType.ALARM
                ),
                CueAction(
                    type = ActionType.OVERLAY,
                    overlayMode = OverlayMode.PRANK_UPDATE,
                    title = "System Update",
                    body = "Installing security patch 87%...",
                    brightnessPercent = 75,
                    durationMs = 6000L,
                    closeOnDoubleTap = true
                )
            )
        )
    )
}
