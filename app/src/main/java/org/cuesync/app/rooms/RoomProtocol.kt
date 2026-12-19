package org.cuesync.app.rooms

import android.net.Uri
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.cuesync.app.engine.AudioStreamType
import org.cuesync.app.engine.CueAction
import org.cuesync.app.engine.CueScenario
import java.util.Locale

object RoomMsgType {
    // Client -> Server
    const val CREATE_ROOM = "CREATE_ROOM"
    const val JOIN_ROOM = "JOIN_ROOM"
    const val REJOIN_HOST = "REJOIN_HOST"
    const val LEAVE_ROOM = "LEAVE_ROOM"
    const val CLOSE_ROOM = "CLOSE_ROOM"
    const val KICK_MEMBER = "KICK_MEMBER"
    const val TIME_SYNC_REQ = "TIME_SYNC_REQ"
    const val ASSIGN_SCENARIO = "ASSIGN_SCENARIO"
    const val CONSENT_RESPONSE = "CONSENT_RESPONSE"
    const val LIVE_CMD = "LIVE_CMD"
    const val ARM_SYNC = "ARM_SYNC"
    const val STOP_ALL = "STOP_ALL"
    const val TELEMETRY = "TELEMETRY"

    // Server -> Client
    const val ROOM_CREATED = "ROOM_CREATED"
    const val ROOM_JOINED = "ROOM_JOINED"
    const val ROOM_STATE = "ROOM_STATE"
    const val ROOM_CLOSED = "ROOM_CLOSED"
    const val KICKED = "KICKED"
    const val TIME_SYNC_RES = "TIME_SYNC_RES"
    const val ACK = "ACK"
    const val ERROR = "ERROR"

    const val ROLE_HOST = "host"
    const val ROLE_MEMBER = "member"
    const val TARGET_ALL = "ALL"
}

@Serializable
data class RoomMemberSummary(
    val clientId: String = "",
    val deviceName: String = "",
    val role: String = "",
    val consentGranted: Boolean = false,
    val rootPowerAllowed: Boolean = false,
    val online: Boolean = true
)

@Serializable
data class RoomEnvelope(
    val type: String = "",
    val requestId: String? = null,
    val roomCode: String? = null,
    val clientId: String? = null,
    val targetClientId: String? = null,
    val token: String? = null,
    val deviceName: String? = null,
    val role: String? = null,

    // NTP-like clock sync (Unix ms)
    val serverTimeMs: Long? = null,
    val clientSendMs: Long? = null,
    val serverRecvMs: Long? = null,
    val serverSendMs: Long? = null,

    // Armed Sync UTC target timestamp (server clock)
    val executeAtMs: Long? = null,

    // Consent / status
    val accepted: Boolean? = null,
    val consentGranted: Boolean? = null,
    val rootPowerAllowed: Boolean? = null,
    val scenarioId: String? = null,

    // Nested JSON payload
    val payload: JsonElement? = null,

    // Roster & diagnostics
    val members: List<RoomMemberSummary> = emptyList(),
    val message: String? = null,
    val error: String? = null
)

@Serializable
data class RoomScenarioPayload(
    val scenario: CueScenario,
    /** Maps original local mediaFileName -> server mediaId */
    val mediaIds: Map<String, String> = emptyMap()
)

@Serializable
enum class RoomLiveKind {
    SET_VOLUME,
    RUN_ACTION,
    RUN_ASSIGNED
}

@Serializable
data class RoomLivePayload(
    val kind: RoomLiveKind,
    val stream: AudioStreamType? = null,
    val volumePercent: Int? = null,
    val rememberForRestore: Boolean = false,
    val action: CueAction? = null,
    val actionTitle: String = "",
    val mediaId: String? = null
)

@Serializable
data class MediaUploadResponse(
    val mediaId: String = "",
    val size: Long = 0L,
    val expiresAtMs: Long = 0L
)

object RoomProtocol {
    val wireJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = false
    }

    /** Converts wss://host:8443/ws -> https://host:8443 (or ws:// -> http://) for media endpoints. */
    fun deriveHttpBaseUrl(wsUrl: String): String? {
        val parsed = runCatching { Uri.parse(wsUrl.trim()) }.getOrNull() ?: return null
        val scheme = when (parsed.scheme?.lowercase(Locale.US)) {
            "wss" -> "https"
            "ws" -> "http"
            else -> return null
        }
        val host = parsed.host?.takeIf { it.isNotBlank() } ?: return null
        val port = if (parsed.port != -1) ":${parsed.port}" else ""
        return "$scheme://$host$port"
    }

    /** Builds a shareable/scannable deep link for QR codes. */
    fun buildJoinUri(roomCode: String, relayUrl: String): String {
        return Uri.Builder()
            .scheme("cuesync")
            .authority("join")
            .appendQueryParameter("code", roomCode.uppercase(Locale.US))
            .appendQueryParameter("relay", relayUrl)
            .build()
            .toString()
    }
}
