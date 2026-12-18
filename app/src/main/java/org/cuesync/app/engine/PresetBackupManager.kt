package org.cuesync.app.engine

import android.content.Context
import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.cuesync.app.core.AppLogger
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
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
                    // 1. Write scenarios JSON
                    zos.putNextEntry(ZipEntry(PRESETS_ENTRY_NAME))
                    zos.write(payload.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()

                    // 2. Bundle referenced media files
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
        return try {
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { input ->
                readCappedBytes(input, MAX_TOTAL_IMPORT_BYTES)
            } ?: return PresetImportResult.Error("Cannot open selected file")

            if (rawBytes.isEmpty()) {
                return PresetImportResult.Error("Selected file is empty")
            }

            val isZip = rawBytes.size >= 4 &&
                rawBytes[0] == 0x50.toByte() &&
                rawBytes[1] == 0x4B.toByte() &&
                rawBytes[2] == 0x03.toByte() &&
                rawBytes[3] == 0x04.toByte()

            if (isZip) {
                importZipBytes(context, rawBytes)
            } else {
                if (rawBytes.size > MAX_JSON_BYTES) {
                    return PresetImportResult.Error("JSON file is too large")
                }
                val jsonText = rawBytes.toString(Charsets.UTF_8)
                val parsed = parseScenariosFlexible(jsonText)
                    ?: return PresetImportResult.Error("Invalid CueSync JSON preset format")
                val importedCount = persistImportedScenarios(parsed)
                AppLogger.i("Backup", "Imported $importedCount scenario(s) from JSON.")
                PresetImportResult.Success(scenariosCount = importedCount, mediaCount = 0)
            }
        } catch (t: Throwable) {
            AppLogger.e("Backup", "Preset import failed", t)
            PresetImportResult.Error(t.message ?: "Import error")
        }
    }

    private fun importZipBytes(context: Context, zipBytes: ByteArray): PresetImportResult {
        val mediaDir = File(context.applicationContext.filesDir, "media").apply {
            if (!exists()) mkdirs()
        }

        var jsonText: String? = null
        var importedMedia = 0
        var totalExtracted = 0L

        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val entry = zis.nextEntry ?: break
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
                        // Zip-slip protection: strip any directory segments
                        val safeName = File(entryName).name
                        if (safeName.isBlank() || safeName == "." || safeName == "..") {
                            zis.closeEntry()
                            continue
                        }
                        val targetFile = File(mediaDir, safeName)
                        var fileBytes = 0L
                        var exceeded = false

                        targetFile.outputStream().use { out ->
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
                            targetFile.delete()
                            AppLogger.w("Backup", "Skipped media '$safeName' > 1.5 MB during ZIP import")
                        } else {
                            importedMedia++
                        }
                    }
                }
                zis.closeEntry()
            }
        }

        val text = jsonText ?: return PresetImportResult.Error("No presets.json found inside ZIP")
        val parsed = parseScenariosFlexible(text)
            ?: return PresetImportResult.Error("Invalid presets.json inside ZIP")

        val importedCount = persistImportedScenarios(parsed)
        AppLogger.i(
            "Backup",
            "Imported $importedCount scenario(s) and $importedMedia media file(s) from ZIP."
        )
        return PresetImportResult.Success(scenariosCount = importedCount, mediaCount = importedMedia)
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

    private fun persistImportedScenarios(scenarios: List<CueScenario>): Int {
        val existingIds = ScenarioRepository.scenarios.value.map { it.id }.toMutableSet()
        var count = 0
        for (raw in scenarios) {
            val uniqueId = if (existingIds.contains(raw.id)) {
                UUID.randomUUID().toString()
            } else {
                raw.id
            }
            existingIds.add(uniqueId)
            val safeScenario = raw.copy(
                id = uniqueId,
                armedAtEpochMs = null
            )
            ScenarioRepository.upsert(safeScenario)
            count++
        }
        return count
    }

    private fun readCappedBytes(input: java.io.InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalStateException("File exceeds ${maxBytes / (1024 * 1024)} MB limit")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }
}
