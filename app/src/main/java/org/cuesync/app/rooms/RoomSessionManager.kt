package org.cuesync.app.rooms

import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.cuesync.app.bt.DeviceTelemetry
import org.cuesync.app.bt.DeviceTelemetryHelper
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.AudioStreamType
import org.cuesync.app.engine.CueAction
import org.cuesync.app.engine.CueScenario
import org.cuesync.app.engine.PostActionRunner
import org.cuesync.app.engine.ScenarioAlarmScheduler
import org.cuesync.app.engine.ScenarioRepository
import org.cuesync.app.engine.ScenarioTrigger
import org.cuesync.app.engine.TriggerType
import java.io.File
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class RoomConnectionState {
    IDLE,
    CONNECTING,
    HOST_ACTIVE,
    HOST_RECONNECTING,
    MEMBER_ACTIVE
}

data class RoomUiState(
    val state: RoomConnectionState = RoomConnectionState.IDLE,
    val roomCode: String = "",
    val relayUrl: String = "",
    val clientId: String = "",
    val members: List<RoomMemberSummary> = emptyList(),
    val memberTelemetry: Map<String, DeviceTelemetry> = emptyMap(),
    val clockOffsetMs: Long = 0L,
    val clockSynced: Boolean = false,
    val rttMs: Long = -1L,
    val isTransferring: Boolean = false,
    // Member-side consent & assignment state
    val pendingAssignment: RoomScenarioPayload? = null,
    val approvedAssignment: RoomScenarioPayload? = null,
    val consentGranted: Boolean = false,
    val lastStatus: String = ""
)

object RoomSessionManager {
    private val HOST_RECONNECT_DELAYS_MS = longArrayOf(2_000L, 3_000L, 4_000L, 5_000L, 6_000L, 8_000L)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionCounter = AtomicLong(0L)

    private val okHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // Required for persistent WebSockets
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
    }

    private val _uiState = MutableStateFlow(RoomUiState())
    val uiState: StateFlow<RoomUiState> = _uiState.asStateFlow()

    @Volatile
    private var activeSocket: WebSocket? = null
    @Volatile
    private var currentToken: String = ""
    @Volatile
    private var currentRelayUrl: String = ""
    @Volatile
    private var isHostRole: Boolean = false
    @Volatile
    private var hostReconnectAttempt: Int = 0

    private var telemetryJob: Job? = null
    private var ntpJob: Job? = null
    private var reconnectJob: Job? = null

    // Per-room caches: Host (localName -> remoteMediaId), Member (remoteMediaId -> localName)
    private val uploadedMediaCache = ConcurrentHashMap<String, String>()
    private val downloadedMediaCache = ConcurrentHashMap<String, String>()

    // NTP sampling accumulator
    private data class NtpSample(val rttMs: Long, val offsetMs: Long)
    private val ntpSamples = mutableListOf<NtpSample>()
    private val ntpLock = Any()

    // ===================== PUBLIC ENTRY POINTS =====================

    fun createRoom(context: Context) {
        val appCtx = context.applicationContext
        val relayUrl = AppPrefs.getRelayUrl(appCtx)
        hostReconnectAttempt = 0
        connectInternal(
            appCtx = appCtx,
            relayUrl = relayUrl,
            host = true,
            joinCode = null,
            rejoinToken = null
        )
    }

    fun joinRoom(context: Context, rawRoomCode: String) {
        val appCtx = context.applicationContext
        val cleanCode = rawRoomCode.trim().uppercase(Locale.US).filter { it.isLetterOrDigit() }
        if (cleanCode.length != 6) {
            _uiState.update { it.copy(lastStatus = "Enter a valid 6-character room code") }
            return
        }
        val relayUrl = AppPrefs.getRelayUrl(appCtx)
        hostReconnectAttempt = 0
        connectInternal(
            appCtx = appCtx,
            relayUrl = relayUrl,
            host = false,
            joinCode = cleanCode,
            rejoinToken = null
        )
    }

    fun disconnect(context: Context, closeIfHost: Boolean = false) {
        val appCtx = context.applicationContext
        val wasHost = isHostRole
        val socket = activeSocket
        val hadSession = _uiState.value.state != RoomConnectionState.IDLE

        sessionCounter.incrementAndGet()
        cancelBackgroundJobs()

        if (socket != null) {
            val msgType = if (wasHost && closeIfHost) {
                RoomMsgType.CLOSE_ROOM
            } else {
                RoomMsgType.LEAVE_ROOM
            }
            runCatching { sendEnvelopeOn(socket, RoomEnvelope(type = msgType)) }
            runCatching { socket.close(1000, "User left room") }
        }

        activeSocket = null
        currentToken = ""
        isHostRole = false
        hostReconnectAttempt = 0
        uploadedMediaCache.clear()
        downloadedMediaCache.clear()

        _uiState.update { prev ->
            RoomUiState(
                lastStatus = if (hadSession) "Left room" else prev.lastStatus
            )
        }
        RoomSessionService.stop(appCtx)
    }

    // ===================== HOST ACTIONS =====================

    fun kickMember(targetClientId: String) {
        if (_uiState.value.state != RoomConnectionState.HOST_ACTIVE) return
        sendEnvelope(
            RoomEnvelope(
                type = RoomMsgType.KICK_MEMBER,
                targetClientId = targetClientId
            )
        )
    }

    fun assignScenario(
        context: Context,
        scenario: CueScenario,
        targetClientId: String = RoomMsgType.TARGET_ALL
    ) {
        if (_uiState.value.state != RoomConnectionState.HOST_ACTIVE) return
        val appCtx = context.applicationContext
        scope.launch {
            val mediaIds = uploadReferencedMedia(appCtx, scenario) ?: return@launch
            val sanitized = scenario.copy(
                trigger = ScenarioTrigger(type = TriggerType.MANUAL),
                armedAtEpochMs = null
            )
            val payloadJson = ScenarioRepository.json.encodeToJsonElement(
                RoomScenarioPayload(scenario = sanitized, mediaIds = mediaIds)
            )
            sendEnvelope(
                RoomEnvelope(
                    type = RoomMsgType.ASSIGN_SCENARIO,
                    requestId = shortId(),
                    targetClientId = targetClientId,
                    scenarioId = scenario.id,
                    payload = payloadJson
                )
            )
            _uiState.update { it.copy(lastStatus = "Sent '${scenario.name}' for consent") }
        }
    }

    fun sendLiveVolume(
        stream: AudioStreamType,
        percent: Int,
        targetClientId: String = RoomMsgType.TARGET_ALL
    ) {
        if (_uiState.value.state != RoomConnectionState.HOST_ACTIVE) return
        val payloadJson = ScenarioRepository.json.encodeToJsonElement(
            RoomLivePayload(
                kind = RoomLiveKind.SET_VOLUME,
                stream = stream,
                volumePercent = percent.coerceIn(0, 100),
                rememberForRestore = false
            )
        )
        sendEnvelope(
            RoomEnvelope(
                type = RoomMsgType.LIVE_CMD,
                requestId = shortId(),
                targetClientId = targetClientId,
                payload = payloadJson
            )
        )
    }

    fun sendLiveAction(
        context: Context,
        action: CueAction,
        title: String,
        targetClientId: String = RoomMsgType.TARGET_ALL
    ) {
        if (_uiState.value.state != RoomConnectionState.HOST_ACTIVE) return
        val appCtx = context.applicationContext
        scope.launch {
            var uploadedMediaId: String? = null
            val localMedia = action.mediaFileName
            if (!localMedia.isNullOrBlank()) {
                val file = ScenarioRepository.resolveMediaFile(appCtx, localMedia)
                if (file != null) {
                    uploadedMediaId = uploadSingleMedia(file)
                }
            }
            val payloadJson = ScenarioRepository.json.encodeToJsonElement(
                RoomLivePayload(
                    kind = RoomLiveKind.RUN_ACTION,
                    action = action,
                    actionTitle = title,
                    mediaId = uploadedMediaId
                )
            )
            sendEnvelope(
                RoomEnvelope(
                    type = RoomMsgType.LIVE_CMD,
                    requestId = shortId(),
                    targetClientId = targetClientId,
                    payload = payloadJson
                )
            )
        }
    }

    fun sendArmSync(
        context: Context,
        scenario: CueScenario,
        delaySeconds: Int,
        targetClientId: String = RoomMsgType.TARGET_ALL
    ) {
        if (_uiState.value.state != RoomConnectionState.HOST_ACTIVE) return
        val appCtx = context.applicationContext
        scope.launch {
            val mediaIds = uploadReferencedMedia(appCtx, scenario) ?: return@launch
            val delayMs = delaySeconds.coerceIn(3, 86_400) * 1000L
            // Target execution timestamp strictly in synchronized server UTC clock
            val serverNow = System.currentTimeMillis() + _uiState.value.clockOffsetMs
            val executeAtMs = serverNow + delayMs

            val sanitized = scenario.copy(
                trigger = ScenarioTrigger(type = TriggerType.MANUAL),
                armedAtEpochMs = null
            )
            val payloadJson = ScenarioRepository.json.encodeToJsonElement(
                RoomScenarioPayload(scenario = sanitized, mediaIds = mediaIds)
            )

            sendEnvelope(
                RoomEnvelope(
                    type = RoomMsgType.ARM_SYNC,
                    requestId = shortId(),
                    targetClientId = targetClientId,
                    scenarioId = scenario.id,
                    executeAtMs = executeAtMs,
                    payload = payloadJson
                )
            )

            val localFireTime = SimpleDateFormat("HH:mm:ss", Locale.US)
                .format(Date(executeAtMs - _uiState.value.clockOffsetMs))
            AppLogger.i("Room", "Broadcast ARM_SYNC '${scenario.name}' for $localFireTime (delay=${delaySeconds}s)")
            _uiState.update { it.copy(lastStatus = "Armed Sync '${scenario.name}' for $localFireTime") }
        }
    }

    fun sendStopAllToRoom(targetClientId: String = RoomMsgType.TARGET_ALL) {
        if (_uiState.value.state != RoomConnectionState.HOST_ACTIVE) return
        sendEnvelope(
            RoomEnvelope(
                type = RoomMsgType.STOP_ALL,
                requestId = shortId(),
                targetClientId = targetClientId
            )
        )
        _uiState.update { it.copy(lastStatus = "Sent STOP ALL to room") }
    }

    // ===================== MEMBER ACTIONS =====================

    fun respondToConsent(context: Context, accept: Boolean) {
        val appCtx = context.applicationContext
        val pending = _uiState.value.pendingAssignment
        if (_uiState.value.state != RoomConnectionState.MEMBER_ACTIVE) return

        scope.launch {
            if (accept && pending != null) {
                val ok = preloadAssignedMedia(appCtx, pending.mediaIds)
                if (!ok) {
                    _uiState.update { it.copy(lastStatus = "Media download failed; consent not sent") }
                    return@launch
                }
            }

            val rootOk = PostActionRunner.isRootPowerAllowed(appCtx)
            sendEnvelope(
                RoomEnvelope(
                    type = RoomMsgType.CONSENT_RESPONSE,
                    scenarioId = pending?.scenario?.id ?: "",
                    accepted = accept,
                    rootPowerAllowed = rootOk,
                    message = if (accept) "Ready" else "Declined"
                )
            )

            _uiState.update { prev ->
                prev.copy(
                    consentGranted = accept,
                    approvedAssignment = if (accept) pending else null,
                    pendingAssignment = null,
                    lastStatus = if (accept) "Consent granted • Ready for sync" else "Declined Host scenario"
                )
            }
            RoomSessionService.updateNotificationIfRunning(appCtx)
            sendMemberTelemetry(appCtx)
        }
    }

    // ===================== INTERNAL CONNECTION & RECONNECT =====================

    private fun connectInternal(
        appCtx: Context,
        relayUrl: String,
        host: Boolean,
        joinCode: String?,
        rejoinToken: String?
    ) {
        val myToken = sessionCounter.incrementAndGet()
        cancelBackgroundJobs()
        runCatching { activeSocket?.close(1000, "Reconnecting") }
        activeSocket = null

        currentRelayUrl = relayUrl
        isHostRole = host
        if (rejoinToken == null) {
            currentToken = ""
            uploadedMediaCache.clear()
            downloadedMediaCache.clear()
        }

        _uiState.update { prev ->
            if (rejoinToken != null) {
                prev.copy(
                    state = RoomConnectionState.HOST_RECONNECTING,
                    lastStatus = "Reconnecting to room ${joinCode.orEmpty()} (${hostReconnectAttempt}/${HOST_RECONNECT_DELAYS_MS.size})..."
                )
            } else {
                RoomUiState(
                    state = RoomConnectionState.CONNECTING,
                    roomCode = joinCode.orEmpty(),
                    relayUrl = relayUrl,
                    lastStatus = "Connecting to ${AppPrefs.maskUrlForLog(relayUrl)}..."
                )
            }
        }

        // FGS starts only once ROOM_CREATED / ROOM_JOINED confirms an active session.
        val request = try {
            Request.Builder().url(relayUrl).build()
        } catch (t: Throwable) {
            AppLogger.e("Room", "Invalid Relay URL", t)
            hostReconnectAttempt = 0
            _uiState.value = RoomUiState(lastStatus = "Invalid Relay URL: ${t.message}")
            RoomSessionService.stop(appCtx)
            return
        }

        AppLogger.i("Room", "Connecting to ${AppPrefs.maskUrlForLog(relayUrl)} (host=$host, session=#$myToken)")

        val ws = okHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (sessionCounter.get() != myToken) {
                    webSocket.close(1000, "Stale session")
                    return
                }
                val deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                val rootAllowed = PostActionRunner.isRootPowerAllowed(appCtx)

                val initialEnv = when {
                    host && !rejoinToken.isNullOrBlank() && !joinCode.isNullOrBlank() -> RoomEnvelope(
                        type = RoomMsgType.REJOIN_HOST,
                        requestId = shortId(),
                        roomCode = joinCode,
                        token = rejoinToken,
                        deviceName = deviceLabel
                    )
                    host -> RoomEnvelope(
                        type = RoomMsgType.CREATE_ROOM,
                        requestId = shortId(),
                        deviceName = deviceLabel
                    )
                    else -> RoomEnvelope(
                        type = RoomMsgType.JOIN_ROOM,
                        requestId = shortId(),
                        roomCode = joinCode,
                        deviceName = deviceLabel,
                        rootPowerAllowed = rootAllowed
                    )
                }
                sendEnvelopeOn(webSocket, initialEnv)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (sessionCounter.get() != myToken) return
                val env = runCatching {
                    RoomProtocol.wireJson.decodeFromString<RoomEnvelope>(text)
                }.onFailure { err ->
                    AppLogger.w("Room", "Malformed JSON from relay: ${err.message}")
                }.getOrNull() ?: return

                handleIncomingEnvelope(appCtx, env, myToken)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                handleSocketDrop(appCtx, myToken, reason.ifBlank { "Connection closed" })
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                AppLogger.w("Room", "WebSocket error: ${t.message}")
                val readable = if (t is UnknownHostException) {
                    "DNS error: cannot resolve relay host (check internet / DNS / VPN)"
                } else {
                    t.message ?: "Connection failed"
                }
                handleSocketDrop(appCtx, myToken, readable)
            }
        })

        activeSocket = ws
    }

    private fun handleSocketDrop(appCtx: Context, myToken: Long, reason: String) {
        if (sessionCounter.get() != myToken) return

        val stateNow = _uiState.value
        val canRejoinHost = isHostRole &&
            (stateNow.state == RoomConnectionState.HOST_ACTIVE || stateNow.state == RoomConnectionState.HOST_RECONNECTING) &&
            stateNow.roomCode.isNotBlank() &&
            currentToken.isNotBlank()

        if (canRejoinHost && hostReconnectAttempt < HOST_RECONNECT_DELAYS_MS.size) {
            val delayMs = HOST_RECONNECT_DELAYS_MS[hostReconnectAttempt]
            hostReconnectAttempt++
            val attemptNum = hostReconnectAttempt
            val maxAttempts = HOST_RECONNECT_DELAYS_MS.size

            AppLogger.w(
                "Room",
                "Host socket dropped ($reason); REJOIN_HOST attempt $attemptNum/$maxAttempts in ${delayMs}ms."
            )
            cancelBackgroundJobs()
            _uiState.update {
                it.copy(
                    state = RoomConnectionState.HOST_RECONNECTING,
                    lastStatus = "Connection lost, rejoining ($attemptNum/$maxAttempts)..."
                )
            }
            RoomSessionService.updateNotificationIfRunning(appCtx)

            val savedCode = stateNow.roomCode
            val savedToken = currentToken
            val savedUrl = currentRelayUrl

            reconnectJob = scope.launch {
                delay(delayMs)
                if (sessionCounter.get() == myToken) {
                    connectInternal(
                        appCtx = appCtx,
                        relayUrl = savedUrl,
                        host = true,
                        joinCode = savedCode,
                        rejoinToken = savedToken
                    )
                }
            }
            return
        }

        val finalStatus = if (canRejoinHost) {
            "Reconnect timed out (30s grace window expired)"
        } else {
            reason
        }
        cancelBackgroundJobs()
        activeSocket = null
        currentToken = ""
        isHostRole = false
        hostReconnectAttempt = 0
        _uiState.value = RoomUiState(lastStatus = finalStatus)
        RoomSessionService.stop(appCtx)
    }

    private fun handleIncomingEnvelope(appCtx: Context, env: RoomEnvelope, myToken: Long) {
        when (env.type) {
            RoomMsgType.ROOM_CREATED -> {
                val code = env.roomCode.orEmpty()
                currentToken = env.token.orEmpty()
                isHostRole = true
                hostReconnectAttempt = 0
                _uiState.update {
                    it.copy(
                        state = RoomConnectionState.HOST_ACTIVE,
                        roomCode = code,
                        clientId = env.clientId.orEmpty(),
                        members = env.members,
                        lastStatus = "Room $code ready"
                    )
                }
                RoomSessionService.startOrUpdate(appCtx)
                AppLogger.i("Room", "Created room $code as Host")
                startNtpSyncLoop(myToken)
            }

            RoomMsgType.ROOM_JOINED -> {
                val code = env.roomCode.orEmpty()
                val joinedAsHost = env.role == RoomMsgType.ROLE_HOST
                currentToken = env.token.orEmpty()
                isHostRole = joinedAsHost
                hostReconnectAttempt = 0

                _uiState.update { prev ->
                    prev.copy(
                        state = if (joinedAsHost) RoomConnectionState.HOST_ACTIVE else RoomConnectionState.MEMBER_ACTIVE,
                        roomCode = code,
                        clientId = env.clientId.orEmpty(),
                        members = env.members,
                        lastStatus = if (joinedAsHost) "Rejoined room $code" else "Joined room $code"
                    )
                }
                RoomSessionService.startOrUpdate(appCtx)
                AppLogger.i("Room", "Joined room $code (role=${env.role})")
                startNtpSyncLoop(myToken)
                if (!joinedAsHost) {
                    startMemberTelemetryLoop(appCtx, myToken)
                }
            }

            RoomMsgType.ROOM_STATE -> {
                _uiState.update { prev ->
                    val activeIds = env.members.map { it.clientId }.toSet()
                    prev.copy(
                        members = env.members,
                        memberTelemetry = prev.memberTelemetry.filterKeys { it in activeIds }
                    )
                }
                RoomSessionService.updateNotificationIfRunning(appCtx)
            }

            RoomMsgType.TIME_SYNC_RES -> {
                val t1 = env.clientSendMs ?: return
                val t2 = env.serverRecvMs ?: return
                val t3 = env.serverSendMs ?: return
                val t4 = System.currentTimeMillis()
                val rtt = ((t4 - t1) - (t3 - t2)).coerceAtLeast(0L)
                val offset = ((t2 - t1) + (t3 - t4)) / 2L

                synchronized(ntpLock) {
                    ntpSamples.add(NtpSample(rttMs = rtt, offsetMs = offset))
                    if (ntpSamples.size > 7) ntpSamples.removeAt(0)
                    val best = ntpSamples.sortedBy { it.rttMs }.take(3)
                    val medianOffset = best.map { it.offsetMs }.sorted()[best.size / 2]
                    val minRtt = best.first().rttMs

                    _uiState.update {
                        it.copy(
                            clockOffsetMs = medianOffset,
                            clockSynced = true,
                            rttMs = minRtt
                        )
                    }
                }
            }

            RoomMsgType.ASSIGN_SCENARIO -> {
                val payloadEl = env.payload ?: return
                val assigned = runCatching {
                    ScenarioRepository.json.decodeFromJsonElement<RoomScenarioPayload>(payloadEl)
                }.onFailure { err ->
                    AppLogger.w("Room", "Failed to decode ASSIGN_SCENARIO: ${err.message}")
                }.getOrNull() ?: return

                AppLogger.i("Room", "Received scenario '${assigned.scenario.name}' for consent review")
                _uiState.update {
                    it.copy(
                        pendingAssignment = assigned,
                        consentGranted = false,
                        lastStatus = "Review Host scenario: ${assigned.scenario.name}"
                    )
                }
                RoomSessionService.updateNotificationIfRunning(appCtx)
            }

            RoomMsgType.CONSENT_RESPONSE -> {
                val who = env.deviceName?.ifBlank { env.clientId.orEmpty() } ?: "Member"
                val ok = env.accepted == true
                _uiState.update {
                    it.copy(lastStatus = "$who ${if (ok) "accepted" else "declined"} consent")
                }
            }

            RoomMsgType.LIVE_CMD -> {
                if (!_uiState.value.consentGranted) {
                    AppLogger.w("Room", "Blocked LIVE_CMD: local consent not granted.")
                    return
                }
                val payloadEl = env.payload ?: return
                val cmd = runCatching {
                    ScenarioRepository.json.decodeFromJsonElement<RoomLivePayload>(payloadEl)
                }.getOrNull() ?: return

                handleMemberLiveCommand(appCtx, cmd)
            }

            RoomMsgType.ARM_SYNC -> {
                if (!_uiState.value.consentGranted) {
                    AppLogger.w("Room", "Blocked ARM_SYNC: local consent not granted.")
                    return
                }
                val payloadEl = env.payload ?: return
                val executeAtServerMs = env.executeAtMs ?: return
                val assigned = runCatching {
                    ScenarioRepository.json.decodeFromJsonElement<RoomScenarioPayload>(payloadEl)
                }.getOrNull() ?: return

                handleMemberArmSync(appCtx, assigned, executeAtServerMs)
            }

            RoomMsgType.STOP_ALL -> {
                AppLogger.w("Room", "Received STOP_ALL from Host.")
                ActionExecutor.stopAll(
                    context = appCtx,
                    cancelAlarms = true,
                    stopTriggerMonitor = false,
                    disconnectBt = false,
                    disconnectRoom = false
                )
                _uiState.update { it.copy(lastStatus = "Host triggered STOP ALL") }
                sendMemberTelemetry(appCtx)
            }

            RoomMsgType.TELEMETRY -> {
                val cid = env.clientId ?: return
                val payloadEl = env.payload ?: return
                val tel = runCatching {
                    ScenarioRepository.json.decodeFromJsonElement<DeviceTelemetry>(payloadEl)
                }.getOrNull() ?: return
                _uiState.update { prev ->
                    prev.copy(memberTelemetry = prev.memberTelemetry + (cid to tel))
                }
            }

            RoomMsgType.ROOM_CLOSED, RoomMsgType.KICKED -> {
                val msg = env.message ?: if (env.type == RoomMsgType.KICKED) "Removed by Host" else "Room closed"
                AppLogger.i("Room", "Session ended by server: $msg")
                sessionCounter.incrementAndGet()
                cancelBackgroundJobs()
                runCatching { activeSocket?.close(1000, msg) }
                activeSocket = null
                currentToken = ""
                isHostRole = false
                hostReconnectAttempt = 0
                _uiState.value = RoomUiState(lastStatus = msg)
                RoomSessionService.stop(appCtx)
            }

            RoomMsgType.ERROR -> {
                val errMsg = env.error ?: "Relay error"
                AppLogger.w("Room", "Server error: $errMsg")
                if (_uiState.value.state == RoomConnectionState.CONNECTING ||
                    _uiState.value.state == RoomConnectionState.HOST_RECONNECTING
                ) {
                    sessionCounter.incrementAndGet()
                    cancelBackgroundJobs()
                    runCatching { activeSocket?.close(1000, errMsg) }
                    activeSocket = null
                    currentToken = ""
                    isHostRole = false
                    hostReconnectAttempt = 0
                    _uiState.value = RoomUiState(lastStatus = errMsg)
                    RoomSessionService.stop(appCtx)
                } else {
                    _uiState.update { it.copy(lastStatus = errMsg) }
                }
            }

            RoomMsgType.ACK -> Unit
        }
    }

    private fun handleMemberLiveCommand(appCtx: Context, cmd: RoomLivePayload) {
        scope.launch {
            when (cmd.kind) {
                RoomLiveKind.SET_VOLUME -> {
                    val stream = cmd.stream ?: return@launch
                    val pct = cmd.volumePercent ?: return@launch
                    ActionExecutor.getVolumeGuard(appCtx)
                        .setVolumePercent(stream, pct, cmd.rememberForRestore)
                    sendMemberTelemetry(appCtx)
                }

                RoomLiveKind.RUN_ACTION -> {
                    var action = cmd.action ?: return@launch
                    val mediaId = cmd.mediaId
                    if (!mediaId.isNullOrBlank()) {
                        val localName = downloadSingleMedia(appCtx, mediaId)
                        if (localName != null) {
                            action = action.copy(mediaFileName = localName)
                        }
                    }
                    val title = cmd.actionTitle.ifBlank { "Room Live: ${action.type}" }
                    ActionExecutor.runSingleAction(appCtx, action, title)
                    sendMemberTelemetry(appCtx)
                }

                RoomLiveKind.RUN_ASSIGNED -> {
                    val approved = _uiState.value.approvedAssignment ?: return@launch
                    val remapped = remapScenarioMedia(appCtx, approved)
                    ActionExecutor.runScenario(appCtx, remapped)
                    sendMemberTelemetry(appCtx)
                }
            }
        }
    }

    private fun handleMemberArmSync(
        appCtx: Context,
        assigned: RoomScenarioPayload,
        executeAtServerMs: Long
    ) {
        scope.launch {
            val mediaOk = preloadAssignedMedia(appCtx, assigned.mediaIds)
            if (!mediaOk) {
                _uiState.update { it.copy(lastStatus = "ARM_SYNC failed: could not download media") }
                return@launch
            }

            val remapped = remapScenarioMedia(appCtx, assigned)
            // Security: strictly one-shot, cannot plant persistent background triggers
            val sanitized = remapped.copy(
                id = "room_armed_${remapped.id}",
                name = "[Room] ${remapped.name.take(48)}",
                enabled = false,
                trigger = ScenarioTrigger(type = TriggerType.MANUAL),
                armedAtEpochMs = null
            )

            val localFireMs = executeAtServerMs - _uiState.value.clockOffsetMs
            val now = System.currentTimeMillis()

            if (localFireMs <= now + 500L) {
                AppLogger.i("Room", "ARM_SYNC target time already reached; running '${sanitized.name}' immediately.")
                ActionExecutor.runScenario(appCtx, sanitized)
            } else {
                ScenarioRepository.upsert(sanitized)
                val res = ScenarioAlarmScheduler.armScenarioAt(appCtx, sanitized, localFireMs)
                val formatted = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(localFireMs))
                AppLogger.i(
                    "Room",
                    "Member armed sync scenario '${sanitized.name}' for $formatted (exact=${res.usedExactAlarm}, offset=${_uiState.value.clockOffsetMs}ms)"
                )
                _uiState.update { it.copy(lastStatus = "Armed Sync for $formatted") }
            }
            sendMemberTelemetry(appCtx)
        }
    }

    // ===================== NTP & TELEMETRY LOOPS =====================

    private fun startNtpSyncLoop(myToken: Long) {
        synchronized(ntpLock) { ntpSamples.clear() }
        ntpJob?.cancel()
        ntpJob = scope.launch {
            repeat(5) {
                if (!isActive || sessionCounter.get() != myToken) return@launch
                sendEnvelope(
                    RoomEnvelope(
                        type = RoomMsgType.TIME_SYNC_REQ,
                        requestId = shortId(),
                        clientSendMs = System.currentTimeMillis()
                    )
                )
                delay(280L)
            }
            while (isActive && sessionCounter.get() == myToken) {
                delay(30_000L)
                sendEnvelope(
                    RoomEnvelope(
                        type = RoomMsgType.TIME_SYNC_REQ,
                        requestId = shortId(),
                        clientSendMs = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private fun startMemberTelemetryLoop(appCtx: Context, myToken: Long) {
        telemetryJob?.cancel()
        telemetryJob = scope.launch {
            sendMemberTelemetry(appCtx)
            while (isActive && sessionCounter.get() == myToken &&
                _uiState.value.state == RoomConnectionState.MEMBER_ACTIVE
            ) {
                delay(5000L)
                sendMemberTelemetry(appCtx)
            }
        }
    }

    private fun sendMemberTelemetry(appCtx: Context) {
        if (_uiState.value.state != RoomConnectionState.MEMBER_ACTIVE) return
        val tel = DeviceTelemetryHelper.collect(appCtx, latencyMs = _uiState.value.rttMs)
        val payloadJson = ScenarioRepository.json.encodeToJsonElement(tel)
        sendEnvelope(
            RoomEnvelope(
                type = RoomMsgType.TELEMETRY,
                rootPowerAllowed = tel.rootPowerAllowed,
                payload = payloadJson
            )
        )
    }

    // ===================== STREAMING MEDIA UPLOAD / DOWNLOAD =====================

    private suspend fun uploadReferencedMedia(
        appCtx: Context,
        scenario: CueScenario
    ): Map<String, String>? {
        val names = scenario.actions
            .mapNotNull { it.mediaFileName?.takeIf(String::isNotBlank) }
            .distinct()
        if (names.isEmpty()) return emptyMap()

        _uiState.update { it.copy(isTransferring = true, lastStatus = "Uploading media...") }
        return try {
            val result = mutableMapOf<String, String>()
            for (name in names) {
                val cached = uploadedMediaCache[name]
                if (cached != null) {
                    result[name] = cached
                    continue
                }
                val file = ScenarioRepository.resolveMediaFile(appCtx, name) ?: continue
                val mediaId = uploadSingleMedia(file)
                if (mediaId == null) {
                    _uiState.update { it.copy(lastStatus = "Failed to upload media '$name'") }
                    return null
                }
                uploadedMediaCache[name] = mediaId
                result[name] = mediaId
            }
            result
        } finally {
            _uiState.update { it.copy(isTransferring = false) }
        }
    }

    private suspend fun uploadSingleMedia(file: File): String? = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() > ScenarioRepository.MAX_MEDIA_BYTES) return@withContext null
        val httpBase = RoomProtocol.deriveHttpBaseUrl(currentRelayUrl) ?: return@withContext null
        val roomCode = _uiState.value.roomCode
        val token = currentToken
        if (roomCode.isBlank() || token.isBlank()) return@withContext null

        try {
            val req = Request.Builder()
                .url("$httpBase/media/upload")
                .header("X-Room-Code", roomCode)
                .header("X-Client-Token", token)
                .header("X-File-Name", file.name)
                .post(file.asRequestBody("application/octet-stream".toMediaType()))
                .build()

            okHttp.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    AppLogger.w("RoomMedia", "Upload failed HTTP ${resp.code} for '${file.name}'")
                    return@withContext null
                }
                val body = resp.body?.string().orEmpty()
                val parsed = RoomProtocol.wireJson.decodeFromString<MediaUploadResponse>(body)
                if (parsed.mediaId.isBlank()) return@withContext null
                AppLogger.i("RoomMedia", "Uploaded '${file.name}' -> ${parsed.mediaId} (${parsed.size} bytes)")
                parsed.mediaId
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.e("RoomMedia", "Upload error for '${file.name}'", t)
            null
        }
    }

    private suspend fun preloadAssignedMedia(
        appCtx: Context,
        mediaIds: Map<String, String>
    ): Boolean {
        if (mediaIds.isEmpty()) return true
        _uiState.update { it.copy(isTransferring = true, lastStatus = "Downloading room media...") }
        return try {
            for ((_, mediaId) in mediaIds) {
                if (downloadSingleMedia(appCtx, mediaId) == null) {
                    return false
                }
            }
            true
        } finally {
            _uiState.update { it.copy(isTransferring = false) }
        }
    }

    private suspend fun downloadSingleMedia(appCtx: Context, mediaId: String): String? =
        withContext(Dispatchers.IO) {
            downloadedMediaCache[mediaId]?.let { existingName ->
                if (ScenarioRepository.resolveMediaFile(appCtx, existingName) != null) {
                    return@withContext existingName
                }
            }

            val httpBase = RoomProtocol.deriveHttpBaseUrl(currentRelayUrl) ?: return@withContext null
            val roomCode = _uiState.value.roomCode
            val token = currentToken
            if (roomCode.isBlank() || token.isBlank()) return@withContext null

            val safeId = File(mediaId).name.replace(Regex("[^A-Za-z0-9._-]"), "_")
            if (safeId.isBlank()) return@withContext null

            val mediaDir = File(appCtx.filesDir, "media").apply { if (!exists()) mkdirs() }
            val localName = "rm_${roomCode}_$safeId".take(80)
            val target = File(mediaDir, localName)
            val part = File(mediaDir, "$localName.part")

            try {
                val req = Request.Builder()
                    .url("$httpBase/media/download/$roomCode/$safeId")
                    .header("X-Client-Token", token)
                    .get()
                    .build()

                okHttp.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        AppLogger.w("RoomMedia", "Download failed HTTP ${resp.code} for $safeId")
                        return@withContext null
                    }
                    val bodyStream = resp.body?.byteStream() ?: return@withContext null
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    part.outputStream().use { out ->
                        while (true) {
                            val read = bodyStream.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > ScenarioRepository.MAX_MEDIA_BYTES) {
                                part.delete()
                                AppLogger.w("RoomMedia", "Rejected downloaded media > 1.5 MB")
                                return@withContext null
                            }
                            out.write(buf, 0, read)
                        }
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                    ScenarioRepository.enforceMediaQuota(mediaDir, protectFile = target)
                    downloadedMediaCache[mediaId] = localName
                    AppLogger.i("RoomMedia", "Downloaded room media '$localName' ($total bytes)")
                    localName
                }
            } catch (ce: CancellationException) {
                part.delete()
                throw ce
            } catch (t: Throwable) {
                part.delete()
                AppLogger.e("RoomMedia", "Download error for $safeId", t)
                null
            }
        }

    private fun remapScenarioMedia(appCtx: Context, assigned: RoomScenarioPayload): CueScenario {
        val remappedActions = assigned.scenario.actions.map { act ->
            val origName = act.mediaFileName
            if (origName.isNullOrBlank()) {
                act
            } else {
                val remoteId = assigned.mediaIds[origName]
                val localDownloaded = remoteId?.let { downloadedMediaCache[it] }
                if (localDownloaded != null && ScenarioRepository.resolveMediaFile(appCtx, localDownloaded) != null) {
                    act.copy(mediaFileName = localDownloaded)
                } else {
                    act.copy(mediaFileName = null)
                }
            }
        }
        return assigned.scenario.copy(actions = remappedActions)
    }

    // ===================== HELPERS =====================

    private fun sendEnvelope(env: RoomEnvelope): Boolean {
        val ws = activeSocket ?: return false
        return sendEnvelopeOn(ws, env)
    }

    private fun sendEnvelopeOn(ws: WebSocket, env: RoomEnvelope): Boolean {
        return try {
            val text = RoomProtocol.wireJson.encodeToString(env)
            ws.send(text)
        } catch (t: Throwable) {
            AppLogger.w("Room", "Failed to send ${env.type}: ${t.message}")
            false
        }
    }

    private fun cancelBackgroundJobs() {
        ntpJob?.cancel()
        ntpJob = null
        telemetryJob?.cancel()
        telemetryJob = null
        reconnectJob?.cancel()
        reconnectJob = null
    }

    private fun shortId(): String = UUID.randomUUID().toString().take(8)
}
