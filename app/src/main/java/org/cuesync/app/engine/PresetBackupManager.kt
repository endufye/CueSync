package org.cuesync.app.engine

import android.content.Context
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.cuesync.app.core.AppLogger
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class CuePresetBundle(
    val formatVersion: Int = 1,
    val exportedAtEpochMs: Long = System.currentTimeMillis(),
    val scenarios: List<CueScenario> = emptyList()
)

sealed class PresetExportResult {
    data class Success(val scenariosCount: Int, val mediaCount: Int) : PresetExportResult()
    data class Error(val reason: String) : PresetExportResult()
}

sealed class PresetImportResult {
    data class Success(val scenariosCount: Int, val mediaCount: Int) : PresetImportResult()
    data class Error(val reason: String) : PresetImportResult()
}

object PresetBackupManager {
    private const val PRESETS_ENTRY_NAME = "presets.json"
    private const val MEDIA_DIR_PREFIX = "media/"
    private const val MAX_JSON_BYTES = 5 * 1024 * 1024L
    private const val MAX_TOTAL_IMPORT_BYTES = 30 * 1024 * 1024L
    private const val MAX_ZIP_ENTRIES = 200

    fun exportToJsonUri(
        context: Context,
        uri: Uri,
        scenarios: List<CueScenario>
    ): PresetExportResult {
        return try {
            val cleaned = scenarios.map { it.copy(armedAtEpochMs = null) }
            val payload = ScenarioRepository.json.encodeToString(
                CuePresetBundle(scenarios = cleaned)
            )
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
                out.flush()
            } ?: return PresetExportResult.Error("Cannot open output file")

            AppLogger.i("Backup", "Exported ${cleaned.size} scenario(s) to JSON.")
            PresetExportResult.Success(scenariosCount = cleaned.size, mediaCount = 0)
        } catch (t: Throwable) {
            AppLogger.e("Backup", "JSON export failed", t)
            PresetExportResult.Error(t.message ?: "Export error")
        }
    }

    fun exportToZipUri(
        context: Context,
        uri: Uri,
        scenarios: List<CueScenario>
    ): PresetExportResult {
        return try {
            val cleaned = scenarios.map { it.copy(armedAtEpochMs = null) }
            val payload = ScenarioRepository.json.encodeToString(
                CuePresetBundle(scenarios = cleaned)
            )

            val uniqueMediaNames = cleaned
                .flatMap { it.actions }
                .mapNotNull { it.mediaFileName?.takeIf(String::isNotBlank) }
                .map { File(it).name }
                .distinct()

            var exportedMediaCount = 0

            context.contentResolver.openOutputStream(uri)?.use { rawOut ->
                ZipOutputStream(rawOut).use { zos ->
                    zos.putNextEntry(ZipEntry(PRESETS_ENTRY_NAME))
                    zos.write(payload.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()

                    val buffer = ByteArray(16 * 1024)
                    for (name in uniqueMediaNames) {
                        val file = ScenarioRepository.resolveMediaFile(context, name) ?: continue
                        zos.putNextEntry(ZipEntry(MEDIA_DIR_PREFIX + name))
                        file.inputStream().use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                zos.write(buffer, 0, read)
                            }
                        }
                        zos.closeEntry()
                        exportedMediaCount++
                    }
                }
            } ?: return PresetExportResult.Error("Cannot open output ZIP file")

            AppLogger.i(
                "Backup",
                "Exported ${cleaned.size} scenario(s) and $exportedMediaCount media file(s) to ZIP."
            )
            PresetExportResult.Success(
                scenariosCount = cleaned.size,
                mediaCount = exportedMediaCount
            )
        } catch (t: Throwable) {
            AppLogger.e("Backup", "ZIP export failed", t)
            PresetExportResult.Error(t.message ?: "ZIP export error")
        }
    }

    fun importFromUri(context: Context, uri: Uri): PresetImportResult {
        val appCtx = context.applicationContext
        val tempFile = File(appCtx.cacheDir, "import_tmp_${UUID.randomUUID().toString().take(8)}.bin")
        return try {
            // Stream directly to disk instead of allocating up to 30+ MB in heap
            val writtenBytes = appCtx.contentResolver.openInputStream(uri)?.use { input ->
                copyToFileCapped(input, tempFile, MAX_TOTAL_IMPORT_BYTES)
            } ?: return PresetImportResult.Error("Cannot open selected file")

            if (writtenBytes == 0L) {
                return PresetImportResult.Error("Selected file is empty")
            }

            val header = ByteArray(4)
            val headerRead = FileInputStream(tempFile).use { it.read(header) }
            val isZip = headerRead == 4 &&
                header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()

            if (isZip) {
                importZipFile(appCtx, tempFile)
            } else {
                if (writtenBytes > MAX_JSON_BYTES) {
                    return PresetImportResult.Error("JSON file is too large")
                }
                val jsonText = tempFile.readText(Charsets.UTF_8)
                val parsed = parseScenariosFlexible(jsonText)
                    ?: return PresetImportResult.Error("Invalid CueSync JSON preset format")
                val importedCount = persistImportedScenarios(parsed, mediaRenameMap = emptyMap())
                AppLogger.i("Backup", "Imported $importedCount scenario(s) from JSON (disabled by default).")
                PresetImportResult.Success(scenariosCount = importedCount, mediaCount = 0)
            }
        } catch (t: Throwable) {
            AppLogger.e("Backup", "Preset import failed", t)
            PresetImportResult.Error(t.message ?: "Import error")
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private fun importZipFile(appCtx: Context, zipFile: File): PresetImportResult {
        val mediaDir = File(appCtx.filesDir, "media").apply {
            if (!exists()) mkdirs()
        }
        // Stage media in cacheDir first; commit to files/media/ ONLY after presets.json validates
        val stagingDir = File(appCtx.cacheDir, "zip_stage_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
        }

        try {
            var jsonText: String? = null
            var totalExtracted = 0L
            var entryCount = 0
            val stagedMedia = mutableMapOf<String, File>()

            ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 32 * 1024)).use { zis ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entryCount++
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        return PresetImportResult.Error("Archive has too many entries")
                    }
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }

                    val entryName = entry.name.replace('\\', '/')
                    when {
                        entryName.equals(PRESETS_ENTRY_NAME, ignoreCase = true) ||
                            (jsonText == null && entryName.endsWith(".json", ignoreCase = true) && !entryName.contains("/")) -> {
                            val baos = ByteArrayOutputStream()
                            var entryLen = 0L
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                entryLen += read
                                totalExtracted += read
                                if (entryLen > MAX_JSON_BYTES || totalExtracted > MAX_TOTAL_IMPORT_BYTES) {
                                    return PresetImportResult.Error("Archive exceeds safe size limit")
                                }
                                baos.write(buffer, 0, read)
                            }
                            jsonText = baos.toString("UTF-8")
                        }

                        entryName.startsWith(MEDIA_DIR_PREFIX, ignoreCase = true) -> {
                            val safeName = sanitizeName(File(entryName).name)
                            if (safeName.isBlank()) {
                                zis.closeEntry()
                                continue
                            }
                            val stagedFile = File(stagingDir, safeName)
                            var fileBytes = 0L
                            var exceeded = false

                            stagedFile.outputStream().use { out ->
                                while (true) {
                                    val read = zis.read(buffer)
                                    if (read <= 0) break
                                    fileBytes += read
                                    totalExtracted += read
                                    if (fileBytes > ScenarioRepository.MAX_MEDIA_BYTES ||
                                        totalExtracted > MAX_TOTAL_IMPORT_BYTES
                                    ) {
                                        exceeded = true
                                        break
                                    }
                                    out.write(buffer, 0, read)
                                }
                            }

                            if (exceeded) {
                                stagedFile.delete()
                                AppLogger.w("Backup", "Skipped media '$safeName' > 1.5 MB during ZIP import")
                            } else {
                                stagedMedia[safeName] = stagedFile
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }

            val text = jsonText ?: return PresetImportResult.Error("No presets.json found inside ZIP")
            val parsed = parseScenariosFlexible(text)
                ?: return PresetImportResult.Error("Invalid presets.json inside ZIP")

            // Only commit media files actually referenced by parsed scenarios, with unique prefixes
            val referencedNames = parsed
                .flatMap { it.actions }
                .mapNotNull { it.mediaFileName?.takeIf(String::isNotBlank) }
                .map { sanitizeName(File(it).name) }
                .toSet()

            val renameMap = mutableMapOf<String, String>()
            var importedMedia = 0

            for ((origSafeName, stagedFile) in stagedMedia) {
                if (!referencedNames.contains(origSafeName)) continue
                val uniqueName = "imp_${UUID.randomUUID().toString().take(8)}_${origSafeName}".take(80)
                val destFile = File(mediaDir, uniqueName)
                if (!stagedFile.renameTo(destFile)) {
                    stagedFile.copyTo(destFile, overwrite = true)
                    stagedFile.delete()
                }
                renameMap[origSafeName] = uniqueName
                importedMedia++
            }

            // Persist scenarios FIRST so enforceMediaQuota treats the newly imported media as referenced
            val importedCount = persistImportedScenarios(parsed, mediaRenameMap = renameMap)
            if (importedMedia > 0) {
                ScenarioRepository.enforceMediaQuota(mediaDir)
            }

            AppLogger.i(
                "Backup",
                "Imported $importedCount scenario(s) (disabled by default) and $importedMedia media file(s) from ZIP."
            )
            return PresetImportResult.Success(scenariosCount = importedCount, mediaCount = importedMedia)
        } finally {
            runCatching { stagingDir.deleteRecursively() }
        }
    }

    private fun sanitizeName(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.')
        return if (cleaned == "." || cleaned == "..") "" else cleaned.take(64)
    }

    private fun parseScenariosFlexible(jsonText: String): List<CueScenario>? {
        val j = ScenarioRepository.json
        runCatching {
            return j.decodeFromString<CuePresetBundle>(jsonText).scenarios
        }
        runCatching {
            return j.decodeFromString<List<CueScenario>>(jsonText)
        }
        runCatching {
            return listOf(j.decodeFromString<CueScenario>(jsonText))
        }
        return null
    }

    private fun persistImportedScenarios(
        scenarios: List<CueScenario>,
        mediaRenameMap: Map<String, String>
    ): Int {
        val existingIds = ScenarioRepository.scenarios.value.map { it.id }.toMutableSet()
        var count = 0
        for (raw in scenarios) {
            val uniqueId = if (existingIds.contains(raw.id)) {
                UUID.randomUUID().toString()
            } else {
                raw.id
            }
            existingIds.add(uniqueId)

            val remappedActions = raw.actions.map { act ->
                val rawMedia = act.mediaFileName
                if (rawMedia.isNullOrBlank()) {
                    act
                } else {
                    val safe = sanitizeName(File(rawMedia).name)
                    val renamed = mediaRenameMap[safe]
                    if (renamed != null) act.copy(mediaFileName = renamed) else act
                }
            }

            // Security: imported scenarios start disabled so user reviews triggers/post-actions first
            val safeScenario = raw.copy(
                id = uniqueId,
                enabled = false,
                actions = remappedActions,
                armedAtEpochMs = null
            )
            ScenarioRepository.upsert(safeScenario)
            count++
        }
        return count
    }

    private fun copyToFileCapped(
        input: java.io.InputStream,
        target: File,
        maxBytes: Long
    ): Long {
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        target.outputStream().use { out ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalStateException("File exceeds ${maxBytes / (1024 * 1024)} MB limit")
                }
                out.write(buffer, 0, read)
            }
        }
        return total
    }
}
