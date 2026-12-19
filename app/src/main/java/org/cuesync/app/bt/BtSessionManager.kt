package org.cuesync.app.bt

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.PermissionHelper
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.AudioStreamType
import org.cuesync.app.engine.CueAction
import org.cuesync.app.engine.CueScenario
import org.cuesync.app.engine.ScenarioAlarmScheduler
import org.cuesync.app.engine.ScenarioRepository
import org.cuesync.app.engine.ScenarioTrigger
import org.cuesync.app.engine.TriggerType
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

enum class BtRole {
    NONE,
    TARGET,
    CONTROLLER
}

enum class BtConnectionState {
    IDLE,
    TARGET_LISTENING,
    TARGET_AWAITING_APPROVAL,
    TARGET_CONNECTED,
    CONTROLLER_CONNECTING,
    CONTROLLER_AWAITING_APPROVAL,
    CONTROLLER_CONNECTED
}

data class BtDeviceItem(
    val name: String,
    val address: String
)

data class BtUiState(
    val role: BtRole = BtRole.NONE,
    val state: BtConnectionState = BtConnectionState.IDLE,
    val peerName: String = "",
    val peerAddress: String = "",
    val confirmCode: String = "",
    val latencyMs: Long = -1L,
    val remoteTelemetry: DeviceTelemetry? = null,
    val lastStatusMessage: String = "",
    val isTransferring: Boolean = false
)

object BtSessionManager {
    private const val HANDSHAKE_TIMEOUT_MS = 10_000L
    private const val CONTROLLER_ACK_TIMEOUT_MS = 50_000L
    private const val IDLE_WATCHDOG_TIMEOUT_MS = 25_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()
    private val sessionCounter = AtomicLong(0L)
    private val cancelMediaUpload = AtomicBoolean(false)

    private val _uiState = MutableStateFlow(BtUiState())
    val uiState: StateFlow<BtUiState> = _uiState.asStateFlow()

    @Volatile
    private var serverSocket: BluetoothServerSocket? = null
    @Volatile
    private var activeSocket: BluetoothSocket? = null
    @Volatile
    private var activeOut: DataOutputStream? = null

    private var sessionJob: Job? = null
    private var heartbeatJob: Job? = null
    private var telemetryJob: Job? = null
    private var watchdogJob: Job? = null

    @Volatile
    private var pendingApproval: CompletableDeferred<Boolean>? = null

    fun isBluetoothAvailable(context: Context): Boolean = getAdapter(context) != null

    fun isBluetoothEnabled(context: Context): Boolean = getAdapter(context)?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun getBondedDevices(context: Context): List<BtDeviceItem> {
        if (!PermissionHelper.isBluetoothGranted(context)) return emptyList()
        val adapter = getAdapter(context) ?: return emptyList()
        return runCatching {
            adapter.bondedDevices
                ?.map { dev ->
                    BtDeviceItem(
                        name = dev.name?.takeIf { it.isNotBlank() } ?: dev.address,
                        address = dev.address
                    )
                }
                ?.sortedBy { it.name.lowercase(Locale.US) }
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    // ===================== TARGET (RECEIVER) =====================

    @SuppressLint("MissingPermission")
    fun startTargetListening(context: Context) {
        val appCtx = context.applicationContext
        if (!PermissionHelper.isBluetoothGranted(appCtx)) {
            updateStatus("Bluetooth permission required")
            return
        }
        val adapter = getAdapter(appCtx)
        if (adapter == null || !adapter.isEnabled) {
            updateStatus("Bluetooth is turned off")
            return
        }

        disconnect(appCtx)
        val myToken = sessionCounter.incrementAndGet()

        _uiState.value = BtUiState(
            role = BtRole.TARGET,
            state = BtConnectionState.TARGET_LISTENING,
            lastStatusMessage = "Waiting for Controller..."
        )
        BluetoothSessionService.startOrUpdate(appCtx)

        sessionJob = scope.launch {
            var localServer: BluetoothServerSocket? = null
            try {
                localServer = adapter.listenUsingRfcommWithServiceRecord(
                    BtProtocol.SERVICE_NAME,
                    BtProtocol.SERVICE_UUID
                )
                if (sessionCounter.get() != myToken) {
                    runCatching { localServer.close() }
                    return@launch
                }
                serverSocket = localServer
                AppLogger.i("BT", "Target RFCOMM server listening (session #$myToken)")

                while (isActive && sessionCounter.get() == myToken) {
                    val client = try {
                        localServer.accept()
                    } catch (t: Throwable) {
                        if (isActive && sessionCounter.get() == myToken) {
                            AppLogger.i("BT", "Server accept ended: ${t.message}")
                        }
                        break
                    }

                    handleIncomingTargetClient(appCtx, client, myToken)

                    if (isActive && sessionCounter.get() == myToken) {
                        _uiState.value = BtUiState(
                            role = BtRole.TARGET,
                            state = BtConnectionState.TARGET_LISTENING,
                            lastStatusMessage = "Disconnected. Waiting for Controller..."
                        )
                        BluetoothSessionService.updateNotificationIfRunning(appCtx)
                    }
                }
            } catch (_: CancellationException) {
                // Normal shutdown
            } catch (t: Throwable) {
                AppLogger.e("BT", "Target listener error", t)
                if (sessionCounter.get() == myToken) {
                    updateStatus("BT listener error: ${t.message}")
                }
            } finally {
                runCatching { localServer?.close() }
                if (sessionCounter.get() == myToken) {
                    closeSocketsOnly()
                    if (_uiState.value.state != BtConnectionState.IDLE) {
                        _uiState.value = BtUiState(lastStatusMessage = "Bluetooth stopped")
                    }
                    BluetoothSessionService.stop(appCtx)
                }
            }
        }
    }

    fun respondToIncomingConnection(accept: Boolean) {
        pendingApproval?.complete(accept)
    }

    @SuppressLint("MissingPermission")
    private suspend fun handleIncomingTargetClient(
        appCtx: Context,
        socket: BluetoothSocket,
        myToken: Long
    ) {
        val mediaDir = File(appCtx.filesDir, "media")
        val input = DataInputStream(BufferedInputStream(socket.inputStream, 32 * 1024))
        val output = DataOutputStream(BufferedOutputStream(socket.outputStream, 32 * 1024))

        activeSocket = socket
        activeOut = output

        // Watchdog for silent rogue device before HELLO completes
        val handshakeDone = AtomicBoolean(false)
        val handshakeTimer = scope.launch {
            delay(HANDSHAKE_TIMEOUT_MS)
            if (!handshakeDone.get()) {
                AppLogger.w("BT", "Target dropped silent peer (no HELLO within ${HANDSHAKE_TIMEOUT_MS}ms)")
                runCatching { socket.close() }
            }
        }

        val lastActivityMs = AtomicLong(System.currentTimeMillis())

        try {
            // 1. Read HELLO with allowBinary = false (0 bytes can be written to disk pre-auth)
            val firstFrame = BtProtocol.readFrame(input, mediaDir, allowBinary = false)
            handshakeDone.set(true)
            handshakeTimer.cancel()

            if (firstFrame.packet.type != BtPacketType.HELLO) {
                AppLogger.w("BT", "Target rejected unexpected first packet: ${firstFrame.packet.type}")
                return
            }

            val peerName = firstFrame.packet.deviceName.ifBlank {
                runCatching { socket.remoteDevice?.name }.getOrNull().orEmpty().ifBlank { "Controller" }
            }
            val peerAddr = runCatching { socket.remoteDevice?.address }.getOrNull().orEmpty()
            val code = firstFrame.packet.confirmCode.ifBlank { "----" }

            val approval = CompletableDeferred<Boolean>()
            pendingApproval = approval

            _uiState.update {
                it.copy(
                    state = BtConnectionState.TARGET_AWAITING_APPROVAL,
                    peerName = peerName,
                    peerAddress = peerAddr,
                    confirmCode = code,
                    lastStatusMessage = "Incoming request from $peerName (code $code)"
                )
            }
            BluetoothSessionService.updateNotificationIfRunning(appCtx)
            AppLogger.i("BT", "Incoming BT controller awaiting owner approval (code=$code)")

            val approved = withTimeoutOrNull(45_000L) { approval.await() } == true
            pendingApproval = null

            sendPacket(
                BtPacket(
                    type = BtPacketType.HELLO_ACK,
                    deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                    confirmCode = code,
                    accepted = approved,
                    message = if (approved) "Approved" else "Rejected by Target owner"
                ),
                targetOut = output
            )

            if (!approved || sessionCounter.get() != myToken) {
                AppLogger.i("BT", "Owner rejected incoming BT connection.")
                return
            }

            lastActivityMs.set(System.currentTimeMillis())
            _uiState.update {
                it.copy(
                    state = BtConnectionState.TARGET_CONNECTED,
                    lastStatusMessage = "Connected to $peerName"
                )
            }
            BluetoothSessionService.updateNotificationIfRunning(appCtx)
            AppLogger.i("BT", "Target approved and connected.")

            // Idle watchdog: drop dead/silent controller after 25s of no PING or commands
            watchdogJob?.cancel()
            watchdogJob = scope.launch {
                while (isActive && sessionCounter.get() == myToken &&
                    _uiState.value.state == BtConnectionState.TARGET_CONNECTED
                ) {
                    delay(5000L)
                    if (System.currentTimeMillis() - lastActivityMs.get() > IDLE_WATCHDOG_TIMEOUT_MS) {
                        AppLogger.w("BT", "Target idle watchdog: no heartbeat for ${IDLE_WATCHDOG_TIMEOUT_MS / 1000}s, closing socket.")
                        runCatching { socket.close() }
                        break
                    }
                }
            }

            // Send initial telemetry and refresh every 4s
            sendTelemetrySnapshot(appCtx, output)
            telemetryJob?.cancel()
            telemetryJob = scope.launch {
                while (isActive && sessionCounter.get() == myToken &&
                    _uiState.value.state == BtConnectionState.TARGET_CONNECTED
                ) {
                    delay(4000L)
                    sendTelemetrySnapshot(appCtx, output)
                }
            }

            // Authorized receive loop (now binary media chunks are allowed)
            while (scope.isActive && sessionCounter.get() == myToken) {
                val frame = BtProtocol.readFrame(input, mediaDir, allowBinary = true)
                lastActivityMs.set(System.currentTimeMillis())
                val shouldClose = handleTargetPacket(appCtx, frame, output)
                if (shouldClose) break
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.i("BT", "Target client session ended: ${t.message}")
        } finally {
            handshakeDone.set(true)
            handshakeTimer.cancel()
            pendingApproval?.complete(false)
            pendingApproval = null
            watchdogJob?.cancel()
            watchdogJob = null
            telemetryJob?.cancel()
            telemetryJob = null
            cleanupPartialMedia(mediaDir)
            if (activeSocket === socket) {
                closeClientSocketOnly()
            } else {
                runCatching { output.close() }
                runCatching { socket.close() }
            }
        }
    }

    /** Returns true if connection should be closed. Heavy replies are dispatched off the read loop. */
    private fun handleTargetPacket(
        appCtx: Context,
        frame: ReceivedBtFrame,
        out: DataOutputStream
    ): Boolean {
        val pkt = frame.packet
        when (pkt.type) {
            BtPacketType.PING -> {
                scope.launch {
                    sendPacket(
                        BtPacket(
                            type = BtPacketType.PONG,
                            requestId = pkt.requestId,
                            timestampMs = pkt.timestampMs
                        ),
                        targetOut = out
                    )
                }
            }

            BtPacketType.SET_VOLUME -> {
                val stream = pkt.stream ?: return false
                val pct = pkt.volumePercent ?: return false
                scope.launch {
                    val res = ActionExecutor.getVolumeGuard(appCtx)
                        .setVolumePercent(stream, pct, pkt.rememberForRestore)
                    sendPacket(
                        BtPacket(
                            type = BtPacketType.ACK,
                            requestId = pkt.requestId,
                            ok = res.success,
                            message = if (res.dndBlocked) "Blocked by DND" else "$stream -> ${res.appliedPercent}%"
                        ),
                        targetOut = out
                    )
                    sendTelemetrySnapshot(appCtx, out)
                }
            }

            BtPacketType.RUN_ACTION -> {
                val action = pkt.action ?: return false
                val title = pkt.actionTitle.ifBlank { "BT Live: ${action.type}" }
                AppLogger.i("BT", "Target executing live action: $title")
                ActionExecutor.runSingleAction(appCtx, action, title)
                scope.launch {
                    sendPacket(
                        BtPacket(
                            type = BtPacketType.ACK,
                            requestId = pkt.requestId,
                            ok = true,
                            message = "Executed $title"
                        ),
                        targetOut = out
                    )
                    sendTelemetrySnapshot(appCtx, out)
                }
            }

            BtPacketType.MEDIA_UPLOAD -> {
                if (pkt.isFinalChunk) {
                    val saved = frame.savedMediaFile
                    AppLogger.i("BT", "Target received media '${saved?.name}' (${saved?.length() ?: 0} bytes)")
                    scope.launch {
                        sendPacket(
                            BtPacket(
                                type = BtPacketType.ACK,
                                requestId = pkt.requestId,
                                ok = saved != null,
                                message = if (saved != null) "Media ready: ${saved.name}" else "Media save failed"
                            ),
                            targetOut = out
                        )
                        sendTelemetrySnapshot(appCtx, out)
                    }
                }
            }

            BtPacketType.ARM_SCENARIO -> {
                val incoming = pkt.scenario ?: return false
                val delayMs = pkt.triggerDelayMs.coerceIn(1000L, 86_400_000L)
                val targetEpochMs = System.currentTimeMillis() + delayMs

                // Security: sanitize incoming scenario so Controller CANNOT plant persistent auto-triggers
                val armedId = "bt_armed_${incoming.id}"
                val sanitizedScenario = incoming.copy(
                    id = armedId,
                    name = "[BT] ${incoming.name.take(48)}",
                    enabled = false,
                    trigger = ScenarioTrigger(type = TriggerType.MANUAL),
                    armedAtEpochMs = null
                )
                ScenarioRepository.upsert(sanitizedScenario)
                val res = ScenarioAlarmScheduler.armScenarioAt(appCtx, sanitizedScenario, targetEpochMs)
                val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(targetEpochMs))

                AppLogger.i(
                    "BT",
                    "Target armed sanitized one-shot BT scenario '${sanitizedScenario.name}' for $timeStr (exact=${res.usedExactAlarm}, post=${sanitizedScenario.postAction})"
                )
                _uiState.update {
                    it.copy(lastStatusMessage = "Armed '${incoming.name}' for $timeStr")
                }
                scope.launch {
                    sendPacket(
                        BtPacket(
                            type = BtPacketType.ACK,
                            requestId = pkt.requestId,
                            ok = res.success,
                            message = if (res.success) "Armed for $timeStr" else "Failed to arm alarm"
                        ),
                        targetOut = out
                    )
                    sendTelemetrySnapshot(appCtx, out)
                }
            }

            BtPacketType.STOP_ALL -> {
                AppLogger.w("BT", "Target received STOP_ALL from Controller.")
                ActionExecutor.stopAll(
                    context = appCtx,
                    cancelAlarms = true,
                    stopTriggerMonitor = false,
                    disconnectBt = false,
                    disconnectRoom = false
                )
                scope.launch {
                    sendPacket(
                        BtPacket(
                            type = BtPacketType.ACK,
                            requestId = pkt.requestId,
                            ok = true,
                            message = "All actions & timers stopped on Target"
                        ),
                        targetOut = out
                    )
                    sendTelemetrySnapshot(appCtx, out)
                }
            }

            BtPacketType.DISCONNECT -> {
                AppLogger.i("BT", "Controller requested disconnect.")
                return true
            }

            BtPacketType.UNKNOWN -> {
                AppLogger.w("BT", "Ignored unknown packet type from newer client.")
            }

            else -> Unit
        }
        return false
    }

    private fun sendTelemetrySnapshot(appCtx: Context, out: DataOutputStream) {
        val snapshot = DeviceTelemetryHelper.collect(appCtx)
        sendPacket(BtPacket(type = BtPacketType.TELEMETRY, telemetry = snapshot), targetOut = out)
    }

    // ===================== CONTROLLER (REMOTE) =====================

    @SuppressLint("MissingPermission")
    fun connectToTarget(context: Context, device: BtDeviceItem) {
        val appCtx = context.applicationContext
        if (!PermissionHelper.isBluetoothGranted(appCtx)) {
            updateStatus("Bluetooth permission required")
            return
        }
        val adapter = getAdapter(appCtx)
        if (adapter == null || !adapter.isEnabled) {
            updateStatus("Bluetooth is turned off")
            return
        }

        disconnect(appCtx)
        val myToken = sessionCounter.incrementAndGet()
        cancelMediaUpload.set(false)

        val confirmCode = Random.nextInt(1000, 10000).toString()
        _uiState.value = BtUiState(
            role = BtRole.CONTROLLER,
            state = BtConnectionState.CONTROLLER_CONNECTING,
            peerName = device.name,
            peerAddress = device.address,
            confirmCode = confirmCode,
            lastStatusMessage = "Connecting to ${device.name}..."
        )
        BluetoothSessionService.startOrUpdate(appCtx)

        sessionJob = scope.launch {
            var localSocket: BluetoothSocket? = null
            try {
                runCatching { if (adapter.isDiscovering) adapter.cancelDiscovery() }
                val remote = adapter.getRemoteDevice(device.address)
                localSocket = remote.createRfcommSocketToServiceRecord(BtProtocol.SERVICE_UUID)
                if (sessionCounter.get() != myToken) {
                    runCatching { localSocket.close() }
                    return@launch
                }
                activeSocket = localSocket

                localSocket.connect()

                val input = DataInputStream(BufferedInputStream(localSocket.inputStream, 32 * 1024))
                val output = DataOutputStream(BufferedOutputStream(localSocket.outputStream, 32 * 1024))
                activeOut = output

                _uiState.update {
                    it.copy(
                        state = BtConnectionState.CONTROLLER_AWAITING_APPROVAL,
                        lastStatusMessage = "Confirm code $confirmCode on ${device.name}"
                    )
                }
                BluetoothSessionService.updateNotificationIfRunning(appCtx)

                sendPacket(
                    BtPacket(
                        type = BtPacketType.HELLO,
                        deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                        confirmCode = confirmCode
                    ),
                    targetOut = output
                )

                val mediaDir = File(appCtx.filesDir, "media")
                val ackDone = AtomicBoolean(false)
                val ackTimer = scope.launch {
                    delay(CONTROLLER_ACK_TIMEOUT_MS)
                    if (!ackDone.get()) {
                        AppLogger.w("BT", "Controller timed out waiting for HELLO_ACK")
                        runCatching { localSocket.close() }
                    }
                }
                val ackFrame = try {
                    BtProtocol.readFrame(input, mediaDir, allowBinary = false)
                } finally {
                    ackDone.set(true)
                    ackTimer.cancel()
                }

                if (ackFrame.packet.type != BtPacketType.HELLO_ACK || !ackFrame.packet.accepted) {
                    val reason = ackFrame.packet.message.ifBlank { "Connection rejected" }
                    AppLogger.w("BT", "Controller handshake rejected: $reason")
                    if (sessionCounter.get() == myToken) {
                        _uiState.value = BtUiState(lastStatusMessage = reason)
                    }
                    return@launch
                }

                val targetName = ackFrame.packet.deviceName.ifBlank { device.name }
                val lastActivityMs = AtomicLong(System.currentTimeMillis())

                _uiState.update {
                    it.copy(
                        state = BtConnectionState.CONTROLLER_CONNECTED,
                        peerName = targetName,
                        lastStatusMessage = "Connected to $targetName"
                    )
                }
                BluetoothSessionService.updateNotificationIfRunning(appCtx)
                AppLogger.i("BT", "Controller connected (session #$myToken)")

                heartbeatJob?.cancel()
                heartbeatJob = scope.launch {
                    while (isActive && sessionCounter.get() == myToken &&
                        _uiState.value.state == BtConnectionState.CONTROLLER_CONNECTED
                    ) {
                        sendPacket(
                            BtPacket(
                                type = BtPacketType.PING,
                                requestId = UUID.randomUUID().toString().take(8),
                                timestampMs = System.currentTimeMillis()
                            ),
                            targetOut = output
                        )
                        delay(5000L)
                    }
                }

                watchdogJob?.cancel()
                watchdogJob = scope.launch {
                    while (isActive && sessionCounter.get() == myToken &&
                        _uiState.value.state == BtConnectionState.CONTROLLER_CONNECTED
                    ) {
                        delay(5000L)
                        if (System.currentTimeMillis() - lastActivityMs.get() > IDLE_WATCHDOG_TIMEOUT_MS) {
                            AppLogger.w("BT", "Controller idle watchdog: no reply for ${IDLE_WATCHDOG_TIMEOUT_MS / 1000}s, closing socket.")
                            runCatching { localSocket.close() }
                            break
                        }
                    }
                }

                // Controller only receives JSON control/telemetry frames (allowBinary = false)
                while (isActive && sessionCounter.get() == myToken) {
                    val frame = BtProtocol.readFrame(input, mediaDir, allowBinary = false)
                    lastActivityMs.set(System.currentTimeMillis())
                    handleControllerPacket(frame.packet)
                    if (frame.packet.type == BtPacketType.DISCONNECT) break
                }
            } catch (_: CancellationException) {
                // Normal disconnect
            } catch (t: Throwable) {
                AppLogger.e("BT", "Controller connection failed", t)
                if (sessionCounter.get() == myToken) {
                    _uiState.value = BtUiState(lastStatusMessage = "Connection failed: ${t.message}")
                }
            } finally {
                runCatching { localSocket?.close() }
                if (sessionCounter.get() == myToken) {
                    heartbeatJob?.cancel()
                    heartbeatJob = null
                    watchdogJob?.cancel()
                    watchdogJob = null
                    closeSocketsOnly()
                    if (_uiState.value.state != BtConnectionState.IDLE) {
                        _uiState.update { prev ->
                            BtUiState(lastStatusMessage = prev.lastStatusMessage.ifBlank { "Disconnected" })
                        }
                    }
                    BluetoothSessionService.stop(appCtx)
                }
            }
        }
    }

    private fun handleControllerPacket(pkt: BtPacket) {
        when (pkt.type) {
            BtPacketType.PONG -> {
                val rtt = (System.currentTimeMillis() - pkt.timestampMs).coerceAtLeast(0L)
                _uiState.update { prev ->
                    prev.copy(
                        latencyMs = rtt,
                        remoteTelemetry = prev.remoteTelemetry?.copy(latencyMs = rtt)
                    )
                }
            }

            BtPacketType.TELEMETRY -> {
                val tel = pkt.telemetry ?: return
                _uiState.update { prev ->
                    prev.copy(remoteTelemetry = tel.copy(latencyMs = prev.latencyMs))
                }
            }

            BtPacketType.ACK -> {
                if (pkt.message.isNotBlank()) {
                    _uiState.update { it.copy(lastStatusMessage = pkt.message) }
                }
            }

            BtPacketType.DISCONNECT -> {
                _uiState.update { it.copy(lastStatusMessage = "Target disconnected") }
            }

            BtPacketType.UNKNOWN -> {
                AppLogger.w("BT", "Ignored unknown packet from peer.")
            }

            else -> Unit
        }
    }

    // ===================== CONTROLLER COMMANDS =====================

    fun sendLiveVolume(stream: AudioStreamType, percent: Int, rememberForRestore: Boolean = false) {
        if (_uiState.value.state != BtConnectionState.CONTROLLER_CONNECTED) return
        scope.launch {
            sendPacket(
                BtPacket(
                    type = BtPacketType.SET_VOLUME,
                    stream = stream,
                    volumePercent = percent.coerceIn(0, 100),
                    rememberForRestore = rememberForRestore
                )
            )
        }
    }

    fun sendLiveAction(context: Context, action: CueAction, title: String) {
        if (_uiState.value.state != BtConnectionState.CONTROLLER_CONNECTED) return
        val appCtx = context.applicationContext
        scope.launch {
            cancelMediaUpload.set(false)
            val mediaName = action.mediaFileName
            if (!mediaName.isNullOrBlank()) {
                val alreadyOnTarget = _uiState.value.remoteTelemetry?.readyMediaFiles?.contains(mediaName) == true
                if (!alreadyOnTarget) {
                    val file = ScenarioRepository.resolveMediaFile(appCtx, mediaName)
                    if (file != null) {
                        val uploaded = streamMediaChunked(file, manageTransferFlag = true)
                        if (!uploaded) return@launch
                    }
                }
            }

            sendPacket(
                BtPacket(
                    type = BtPacketType.RUN_ACTION,
                    action = action,
                    actionTitle = title
                )
            )
        }
    }

    fun sendArmedScenario(context: Context, scenario: CueScenario, delaySeconds: Int) {
        if (_uiState.value.state != BtConnectionState.CONTROLLER_CONNECTED) return
        val appCtx = context.applicationContext
        val delayMs = delaySeconds.coerceIn(2, 86_400) * 1000L

        scope.launch {
            try {
                cancelMediaUpload.set(false)
                _uiState.update {
                    it.copy(
                        isTransferring = true,
                        lastStatusMessage = "Sending scenario & media..."
                    )
                }

                val mediaNames = scenario.actions
                    .mapNotNull { it.mediaFileName?.takeIf(String::isNotBlank) }
                    .distinct()

                for (name in mediaNames) {
                    val file = ScenarioRepository.resolveMediaFile(appCtx, name) ?: continue
                    AppLogger.i("BT", "Streaming media '${file.name}' (${file.length()} bytes) in 64 KB chunks")
                    val ok = streamMediaChunked(file, manageTransferFlag = false)
                    if (!ok) {
                        updateStatus("Transfer cancelled")
                        return@launch
                    }
                }

                sendPacket(
                    BtPacket(
                        type = BtPacketType.ARM_SCENARIO,
                        scenario = scenario.copy(
                            trigger = ScenarioTrigger(type = TriggerType.MANUAL),
                            armedAtEpochMs = null
                        ),
                        triggerDelayMs = delayMs
                    )
                )
                AppLogger.i("BT", "Sent Armed BT scenario '${scenario.name}' (delay=${delaySeconds}s)")
            } catch (t: Throwable) {
                AppLogger.e("BT", "Failed to send armed scenario", t)
                updateStatus("Transfer failed: ${t.message}")
            } finally {
                _uiState.update { it.copy(isTransferring = false) }
            }
        }
    }

    fun sendStopAllToTarget() {
        if (_uiState.value.state != BtConnectionState.CONTROLLER_CONNECTED) return
        // Immediately abort any ongoing multi-chunk file transfer so STOP_ALL gets the socket within ~250ms
        cancelMediaUpload.set(true)
        scope.launch {
            sendPacket(BtPacket(type = BtPacketType.STOP_ALL))
        }
    }

    fun disconnect(context: Context) {
        val appCtx = context.applicationContext
        sessionCounter.incrementAndGet()
        cancelMediaUpload.set(true)

        val wasActive = _uiState.value.state != BtConnectionState.IDLE
        val outToClose = activeOut
        val sockToClose = activeSocket
        val srvToClose = serverSocket
        activeOut = null
        activeSocket = null
        serverSocket = null

        pendingApproval?.complete(false)
        pendingApproval = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        telemetryJob?.cancel()
        telemetryJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        sessionJob?.cancel()
        sessionJob = null

        _uiState.update { prev ->
            BtUiState(lastStatusMessage = if (wasActive) "Disconnected" else prev.lastStatusMessage)
        }
        BluetoothSessionService.stop(appCtx)

        // Never block the calling (Main) thread on BT socket I/O or writeLock
        if (outToClose != null || sockToClose != null || srvToClose != null) {
            scope.launch(Dispatchers.IO) {
                if (wasActive && outToClose != null && sockToClose != null) {
                    val sendJob = launch {
                        runCatching {
                            synchronized(writeLock) {
                                BtProtocol.writeFrame(outToClose, BtPacket(type = BtPacketType.DISCONNECT))
                            }
                        }
                    }
                    withTimeoutOrNull(400L) { sendJob.join() }
                    if (sendJob.isActive) {
                        runCatching { sockToClose.close() }
                        sendJob.cancel()
                    }
                }
                runCatching { outToClose?.close() }
                runCatching { sockToClose?.close() }
                runCatching { srvToClose?.close() }
            }
        }
    }

    // ===================== INTERNAL HELPERS =====================

    private fun streamMediaChunked(file: File, manageTransferFlag: Boolean = true): Boolean {
        val totalSize = file.length()
        if (totalSize <= 0L || totalSize > ScenarioRepository.MAX_MEDIA_BYTES) return false

        if (manageTransferFlag) {
            _uiState.update { it.copy(isTransferring = true) }
        }
        val buf = ByteArray(BtProtocol.MEDIA_CHUNK_BYTES)
        var offset = 0L

        return try {
            file.inputStream().use { input ->
                while (offset < totalSize) {
                    if (cancelMediaUpload.get() || _uiState.value.state != BtConnectionState.CONTROLLER_CONNECTED) {
                        return false
                    }
                    val read = input.read(buf)
                    if (read <= 0) break
                    val isFinal = (offset + read) >= totalSize
                    val sent = sendPacket(
                        BtPacket(
                            type = BtPacketType.MEDIA_UPLOAD,
                            mediaFileName = file.name,
                            chunkOffset = offset,
                            totalFileSize = totalSize,
                            isFinalChunk = isFinal
                        ),
                        binaryChunk = buf,
                        binaryLen = read
                    )
                    if (!sent) return false
                    offset += read
                }
            }
            true
        } catch (t: Throwable) {
            AppLogger.w("BT", "Chunked upload failed for '${file.name}': ${t.message}")
            false
        } finally {
            if (manageTransferFlag) {
                _uiState.update { it.copy(isTransferring = false) }
            }
        }
    }

    private fun sendPacket(
        packet: BtPacket,
        binaryChunk: ByteArray? = null,
        binaryLen: Int = binaryChunk?.size ?: 0,
        targetOut: DataOutputStream? = null
    ): Boolean {
        val out = targetOut ?: activeOut ?: return false
        return try {
            synchronized(writeLock) {
                BtProtocol.writeFrame(out, packet, binaryChunk, binaryLen)
            }
            true
        } catch (t: Throwable) {
            AppLogger.w("BT", "Failed to send ${packet.type}: ${t.message}")
            false
        }
    }

    private fun cleanupPartialMedia(mediaDir: File) {
        runCatching {
            mediaDir.listFiles()?.filter { it.isFile && it.name.endsWith(".part") }?.forEach { it.delete() }
        }
    }

    private fun closeClientSocketOnly() {
        runCatching { activeOut?.close() }
        activeOut = null
        runCatching { activeSocket?.close() }
        activeSocket = null
    }

    private fun closeSocketsOnly() {
        closeClientSocketOnly()
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun updateStatus(msg: String) {
        _uiState.update { it.copy(lastStatusMessage = msg) }
    }

    private fun getAdapter(context: Context): BluetoothAdapter? {
        val mgr = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter
    }
}
