package org.cuesync.app.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import org.cuesync.app.core.AppLogger
import java.io.File
import java.util.UUID

sealed class MediaImportResult {
    data class Success(val fileName: String, val sizeBytes: Long) : MediaImportResult()
    data class TooLarge(val maxBytes: Long) : MediaImportResult()
    data class Error(val reason: String) : MediaImportResult()
}

object ScenarioRepository {
    const val MAX_MEDIA_BYTES = 1_572_864L // 1.5 MB per file
    const val MAX_TOTAL_MEDIA_BYTES = 150L * 1024L * 1024L // 150 MB total cap

    val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val lock = Any()
    private var scenariosFile: File? = null
    private var mediaDir: File? = null

    private val _scenarios = MutableStateFlow<List<CueScenario>>(emptyList())
    val scenarios: StateFlow<List<CueScenario>> = _scenarios.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            val appCtx = context.applicationContext
            val file = File(appCtx.filesDir, "scenarios.json")
            scenariosFile = file
            mediaDir = File(appCtx.filesDir, "media").apply {
                if (!exists()) mkdirs()
            }

            if (file.exists()) {
                _scenarios.value = loadScenariosSafelyLocked(file)
            } else {
                val starter = createStarterScenarios()
                _scenarios.value = starter
                saveLocked(starter)
                AppLogger.i("Repo", "Created ${starter.size} starter demo scenario(s).")
            }
        }
    }

    private fun loadScenariosSafelyLocked(file: File): List<CueScenario> {
        val rawText = runCatching { file.readText() }.getOrElse { err ->
            AppLogger.e("Repo", "Failed to read scenarios.json", err)
            return emptyList()
        }

        val root = runCatching { json.parseToJsonElement(rawText) }.getOrElse { err ->
            backupCorruptFileLocked(file, "invalid JSON: ${err.message}")
            return emptyList()
        }

        val arr = root as? JsonArray ?: run {
            backupCorruptFileLocked(file, "root is not a JSON array")
            return emptyList()
        }

        val loaded = mutableListOf<CueScenario>()
        var skipped = 0
        for (element in arr) {
            val parsed = runCatching {
                json.decodeFromJsonElement<CueScenario>(element)
            }.onFailure { err ->
                AppLogger.w("Repo", "Skipped corrupt scenario entry: ${err.message}")
            }.getOrNull()

            if (parsed != null) {
                loaded.add(parsed)
            } else {
                skipped++
            }
        }

        if (skipped > 0) {
            backupCorruptFileLocked(file, "$skipped corrupt entry/entries skipped")
        }
        return loaded
    }

    private fun backupCorruptFileLocked(file: File, reason: String) {
        runCatching {
            val backup = File(file.parentFile, "scenarios.json.corrupt")
            file.copyTo(backup, overwrite = true)
            AppLogger.w("Repo", "Backed up scenarios.json -> scenarios.json.corrupt ($reason)")
        }.onFailure { err ->
            AppLogger.e("Repo", "Failed to back up corrupt scenarios.json", err)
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
            val removed = _scenarios.value.firstOrNull { it.id == id }
            val updated = _scenarios.value.filterNot { it.id == id }
            _scenarios.value = updated
            saveLocked(updated)
            AppLogger.i("Repo", "Deleted scenario $id")

            // Remove media files that belonged to the deleted scenario and are no longer referenced
            if (removed != null) {
                val stillReferenced = updated
                    .flatMap { it.actions }
                    .mapNotNull { it.mediaFileName?.takeIf(String::isNotBlank) }
                    .map { File(it).name }
                    .toSet()

                val dir = mediaDir ?: return
                val orphanedNames = removed.actions
                    .mapNotNull { it.mediaFileName?.takeIf(String::isNotBlank) }
                    .map { File(it).name }
                    .distinct()
                    .filterNot { stillReferenced.contains(it) }

                for (name in orphanedNames) {
                    val file = File(dir, name)
                    if (file.exists() && file.delete()) {
                        AppLogger.i("Repo", "Cleaned up unused media file '$name'.")
                    }
                }
            }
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
        val dir = synchronized(lock) { mediaDir } ?: File(context.applicationContext.filesDir, "media")
        val sanitized = File(fileName).name
        val candidate = File(dir, sanitized)
        return candidate.takeIf { it.exists() && it.isFile }
    }

    fun importMediaUri(context: Context, uri: Uri, prefix: String): MediaImportResult {
        return try {
            val appCtx = context.applicationContext
            val dir = synchronized(lock) {
                mediaDir ?: File(appCtx.filesDir, "media").also {
                    if (!it.exists()) it.mkdirs()
                    mediaDir = it
                }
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

            enforceMediaQuota(dir, protectFile = targetFile)
            AppLogger.i("Repo", "Imported media '$targetName' ($totalBytes bytes)")
            MediaImportResult.Success(targetName, totalBytes)
        } catch (t: Throwable) {
            AppLogger.e("Repo", "Media import failed", t)
            MediaImportResult.Error(t.message ?: "Import error")
        }
    }

    /** Enforces the 150 MB disk cap on files/media/ by deleting oldest unreferenced files first. */
    fun enforceMediaQuota(dir: File, protectFile: File? = null) {
        if (!dir.exists()) return
        val referencedNames = _scenarios.value
            .flatMap { it.actions }
            .mapNotNull { it.mediaFileName?.takeIf(String::isNotBlank) }
            .map { File(it).name }
            .toSet()

        val files = dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sortedWith(compareBy<File> { it.name in referencedNames }.thenBy { it.lastModified() })
            ?: return

        var totalBytes = files.sumOf { it.length() }
        if (totalBytes <= MAX_TOTAL_MEDIA_BYTES) return

        var deletedCount = 0
        for (candidate in files) {
            if (totalBytes <= MAX_TOTAL_MEDIA_BYTES) break
            if (protectFile != null && candidate.absolutePath == protectFile.absolutePath) continue
            val len = candidate.length()
            if (candidate.delete()) {
                totalBytes -= len
                deletedCount++
            }
        }
        if (deletedCount > 0) {
            AppLogger.i("Repo", "Media quota cleanup removed $deletedCount old file(s).")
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
            id = "demo-silent-pulse",
            name = "Silent Signal Demo",
            executionMode = ExecutionMode.PARALLEL,
            trigger = ScenarioTrigger(type = TriggerType.COUNTDOWN_SECONDS, countdownSeconds = 5),
            actions = listOf(
                CueAction(
                    type = ActionType.VIBRATE,
                    vibratePreset = VibratePreset.PULSE,
                    durationMs = 2000L
                ),
                CueAction(
                    type = ActionType.OVERLAY,
                    overlayMode = OverlayMode.TEXT,
                    title = "CUESYNC SIGNAL",
                    body = "Silent demo — double tap to dismiss",
                    bgColorHex = "#070A12",
                    textColorHex = "#00F0FF",
                    brightnessPercent = 70,
                    durationMs = 4000L,
                    closeOnDoubleTap = true
                )
            )
        )
    )
}
