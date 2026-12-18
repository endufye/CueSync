package org.cuesync.app.bt

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import org.cuesync.app.engine.AudioStreamType
import org.cuesync.app.engine.CueAction
import org.cuesync.app.engine.CueScenario
import org.cuesync.app.engine.ScenarioRepository
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

@Serializable
enum class BtPacketType {
    HELLO,
    HELLO_ACK,
    PING,
    PONG,
    TELEMETRY,
    SET_VOLUME,
    RUN_ACTION,
    MEDIA_UPLOAD,
    ARM_SCENARIO,
    STOP_ALL,
    ACK,
    DISCONNECT,
    UNKNOWN
}

@Serializable
data class DeviceTelemetry(
    val deviceName: String = "",
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val screenOn: Boolean = true,
    val hasFlash: Boolean = false,
    val rootPowerAllowed: Boolean = false,
    val activeRunsCount: Int = 0,
    val volumes: Map<AudioStreamType, Int> = emptyMap(),
    val readyMediaFiles: List<String> = emptyList(),
    val latencyMs: Long = -1L,
    val updatedAtMs: Long = 0L
)

@Serializable
data class BtPacket(
    val type: BtPacketType = BtPacketType.UNKNOWN,
    val requestId: String = "",
    val timestampMs: Long = System.currentTimeMillis(),

    // Handshake
    val deviceName: String = "",
    val confirmCode: String = "",
    val accepted: Boolean = false,

    // Telemetry
    val telemetry: DeviceTelemetry? = null,

    // Live volume
    val stream: AudioStreamType? = null,
    val volumePercent: Int? = null,
    val rememberForRestore: Boolean = false,

    // Live single action
    val action: CueAction? = null,
    val actionTitle: String = "",

    // Armed BT scenario (relative delay so offline clock skew doesn't break timing)
    val scenario: CueScenario? = null,
    val triggerDelayMs: Long = 0L,

    // Optional trailing binary payload (supports 64 KB chunks so STOP_ALL is never blocked)
    val mediaFileName: String? = null,
    val binarySize: Long = 0L,
    val chunkOffset: Long = 0L,
    val totalFileSize: Long = 0L,
    val isFinalChunk: Boolean = true,

    // Generic ACK / status
    val ok: Boolean = true,
    val message: String = ""
)

data class ReceivedBtFrame(
    val packet: BtPacket,
    val savedMediaFile: File? = null
)

object BtProtocol {
    const val SERVICE_NAME = "CueSyncRFCOMM"
    val SERVICE_UUID: UUID = UUID.fromString("c0e5c0de-7a3b-4c91-9f2a-1188aabbccdd")

    const val MEDIA_CHUNK_BYTES = 64 * 1024 // 64 KB chunks for responsive STOP_ALL
    const val MAX_TOTAL_MEDIA_BYTES = 150L * 1024L * 1024L // 150 MB disk cap
    private const val MAX_JSON_BYTES = 512 * 1024
    private const val IO_BUF_SIZE = 16 * 1024

    fun sanitizeMediaName(rawName: String?): String {
        val base = rawName?.takeIf { it.isNotBlank() }?.let { File(it).name }
            ?: "bt_${System.currentTimeMillis()}.bin"
        return base.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trimStart('.')
            .ifBlank { "bt_${System.currentTimeMillis()}.bin" }
            .take(80)
    }

    fun writeFrame(
        out: DataOutputStream,
        packet: BtPacket,
        binaryChunk: ByteArray? = null,
        binaryLen: Int = binaryChunk?.size ?: 0
    ) {
        val effectiveLen = if (binaryChunk != null && binaryLen > 0) {
            if (binaryLen > ScenarioRepository.MAX_MEDIA_BYTES) {
                throw IOException("Binary chunk exceeds 1.5 MB limit")
            }
            binaryLen
        } else {
            0
        }

        val finalPacket = packet.copy(binarySize = effectiveLen.toLong())
        val jsonBytes = ScenarioRepository.json.encodeToString(finalPacket).toByteArray(Charsets.UTF_8)
        if (jsonBytes.size > MAX_JSON_BYTES) {
            throw IOException("JSON frame exceeds max allowed size")
        }

        // Wire format: [4-byte big-endian JSON length][JSON UTF-8][optional binary bytes]
        out.writeInt(jsonBytes.size)
        out.write(jsonBytes)
        if (effectiveLen > 0 && binaryChunk != null) {
            out.write(binaryChunk, 0, effectiveLen)
        }
        out.flush()
    }

    fun readFrame(
        input: DataInputStream,
        mediaDir: File,
        allowBinary: Boolean
    ): ReceivedBtFrame {
        val jsonLen = input.readInt()
        if (jsonLen <= 0 || jsonLen > MAX_JSON_BYTES) {
            throw IOException("Invalid JSON frame length: $jsonLen")
        }

        val jsonBytes = ByteArray(jsonLen)
        input.readFully(jsonBytes)
        val jsonText = jsonBytes.toString(Charsets.UTF_8)
        val packet = ScenarioRepository.json.decodeFromString<BtPacket>(jsonText)

        var savedFile: File? = null
        val binSize = packet.binarySize
        if (binSize < 0L || binSize > ScenarioRepository.MAX_MEDIA_BYTES) {
            throw IOException("Invalid incoming binary payload size: $binSize")
        }

        if (binSize > 0L) {
            // Security: strictly reject any disk write before the Target owner approves the session
            if (!allowBinary) {
                throw IOException("Binary payload rejected before session approval")
            }

            val declaredTotal = if (packet.totalFileSize > 0L) packet.totalFileSize else binSize
            if (declaredTotal > ScenarioRepository.MAX_MEDIA_BYTES) {
                throw IOException("Declared media file exceeds 1.5 MB limit: $declaredTotal")
            }
            if (packet.chunkOffset < 0L || packet.chunkOffset + binSize > ScenarioRepository.MAX_MEDIA_BYTES) {
                throw IOException("Chunk offset/size out of bounds")
            }

            if (!mediaDir.exists()) mediaDir.mkdirs()
            val safeName = sanitizeMediaName(packet.mediaFileName)
            val target = File(mediaDir, safeName)
            val part = File(mediaDir, "$safeName.part")

            if (packet.chunkOffset == 0L && part.exists()) {
                part.delete()
            }
            if (packet.chunkOffset > 0L && (!part.exists() || part.length() != packet.chunkOffset)) {
                part.delete()
                throw IOException("Out-of-order media chunk offset=${packet.chunkOffset}")
            }

            val buffer = ByteArray(IO_BUF_SIZE)
            var remaining = binSize
            try {
                FileOutputStream(part, packet.chunkOffset > 0L).use { fos ->
                    while (remaining > 0L) {
                        val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                        input.readFully(buffer, 0, toRead)
                        fos.write(buffer, 0, toRead)
                        remaining -= toRead
                    }
                }

                if (packet.isFinalChunk) {
                    if (part.length() > ScenarioRepository.MAX_MEDIA_BYTES) {
                        part.delete()
                        throw IOException("Assembled media exceeds 1.5 MB limit")
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                    savedFile = target
                    enforceMediaDirQuota(mediaDir, protectFile = target)
                }
            } catch (t: Throwable) {
                part.delete()
                throw t
            }
        }

        return ReceivedBtFrame(packet = packet, savedMediaFile = savedFile)
    }

    /** Enforces the 150 MB disk cap on files/media/ by deleting oldest files first. */
    fun enforceMediaDirQuota(mediaDir: File, protectFile: File? = null) {
        if (!mediaDir.exists()) return
        val files = mediaDir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sortedBy { it.lastModified() }
            ?: return

        var totalBytes = files.sumOf { it.length() }
        if (totalBytes <= MAX_TOTAL_MEDIA_BYTES) return

        for (candidate in files) {
            if (totalBytes <= MAX_TOTAL_MEDIA_BYTES) break
            if (protectFile != null && candidate.absolutePath == protectFile.absolutePath) continue
            val len = candidate.length()
            if (candidate.delete()) {
                totalBytes -= len
            }
        }
    }
}
