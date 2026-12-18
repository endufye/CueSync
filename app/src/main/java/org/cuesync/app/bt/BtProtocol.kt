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
    DISCONNECT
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
    val type: BtPacketType,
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

    // Optional trailing binary file payload (streamed right after JSON)
    val mediaFileName: String? = null,
    val binarySize: Long = 0L,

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

    private const val MAX_JSON_BYTES = 512 * 1024 // 512 KB cap
    private const val CHUNK_SIZE = 16 * 1024

    fun writeFrame(
        out: DataOutputStream,
        packet: BtPacket,
        binaryFile: File? = null
    ) {
        val effectiveSize = if (binaryFile != null && binaryFile.exists()) {
            binaryFile.length().also { size ->
                if (size > ScenarioRepository.MAX_MEDIA_BYTES) {
                    throw IOException("Media file exceeds 1.5 MB limit")
                }
            }
        } else {
            0L
        }

        val finalPacket = if (effectiveSize > 0L) {
            packet.copy(
                mediaFileName = packet.mediaFileName ?: binaryFile?.name,
                binarySize = effectiveSize
            )
        } else {
            packet.copy(binarySize = 0L)
        }

        val jsonBytes = ScenarioRepository.json.encodeToString(finalPacket).toByteArray(Charsets.UTF_8)
        if (jsonBytes.size > MAX_JSON_BYTES) {
            throw IOException("JSON frame exceeds max allowed size")
        }

        // Wire format: [4-byte big-endian JSON length][JSON UTF-8][optional binary file bytes]
        out.writeInt(jsonBytes.size)
        out.write(jsonBytes)

        if (effectiveSize > 0L && binaryFile != null) {
            val buffer = ByteArray(CHUNK_SIZE)
            var remaining = effectiveSize
            binaryFile.inputStream().use { input ->
                while (remaining > 0L) {
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = input.read(buffer, 0, toRead)
                    if (read <= 0) throw IOException("Unexpected EOF reading media file")
                    out.write(buffer, 0, read)
                    remaining -= read
                }
            }
        }
        out.flush()
    }

    fun readFrame(
        input: DataInputStream,
        mediaDir: File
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
        if (binSize > 0L) {
            if (binSize > ScenarioRepository.MAX_MEDIA_BYTES) {
                throw IOException("Incoming binary payload exceeds 1.5 MB limit: $binSize")
            }
            if (!mediaDir.exists()) mediaDir.mkdirs()

            val rawName = packet.mediaFileName?.takeIf { it.isNotBlank() }
                ?: "bt_${System.currentTimeMillis()}.bin"
            val safeName = File(rawName).name
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "bt_${System.currentTimeMillis()}.bin" }

            val target = File(mediaDir, safeName)
            val tmp = File(mediaDir, "$safeName.part")
            val buffer = ByteArray(CHUNK_SIZE)
            var remaining = binSize

            try {
                tmp.outputStream().use { out ->
                    while (remaining > 0L) {
                        val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                        input.readFully(buffer, 0, toRead)
                        out.write(buffer, 0, toRead)
                        remaining -= toRead
                    }
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                savedFile = target
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        }

        return ReceivedBtFrame(packet = packet, savedMediaFile = savedFile)
    }
}
