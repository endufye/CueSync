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
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeLock = Any()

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
        BluetoothSessionService.startOrUpdate(appCtx)

        _uiState.value = BtUiState(
            role = BtRole.TARGET,
            state = BtConnectionState.TARGET_LISTENING,
            lastStatusMessage = "Waiting for Controller..."
        )

        sessionJob = scope.launch {
            try {
                val srv = adapter.listenUsingRfcommWithServiceRecord(
                    BtProtocol.SERVICE_NAME,
                    BtProtocol.SERVICE_UUID
                )
                serverSocket = srv
                AppLogger.i("BT", "Target RFCOMM server listening (UUID=${BtProtocol.SERVICE_UUID})")

                while (isActive) {
                    val client = try {
                        srv.accept()
                    } catch (t: Throwable) {
                        if (isActive) AppLogger.i("BT", "Server accept ended: ${t.message}")
                        break
                    }

                    handleIncomingTargetClient(appCtx, client)

                    if (isActive) {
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
                updateStatus("BT listener error: ${t.message}")
            } finally {
                closeSocketsOnly()
                if (_uiState.value.state != BtConnectionState.IDLE) {
                    _uiState.value = BtUiState(lastStatusMessage = "Bluetooth stopped")
                }
                BluetoothSessionService.stop(appCtx)
            }
        }
    }

    fun respondToIncomingConnection(accept: Boolean) {
        pendingApproval?.complete(accept)
    }

    @SuppressLint("MissingPermission")
    private suspend fun handleIncomingTargetClient(appCtx: Context, socket: BluetoothSocket) {
        val mediaDir = File(appCtx.filesDir, "media")
        val input = DataInputStream(BufferedInputStream(socket.inputStream, 32 * 1024))
        val output = DataOutputStream(BufferedOutputStream(socket.outputStream, 32 * 1024))

        activeSocket = socket
        activeOut = output

        try {
            // 1. Expect HELLO with confirmation code from Controller
            val firstFrame = BtProtocol.readFrame(input, mediaDir)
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

            _uiState.value = _uiState.value.copy(
                state = BtConnectionState.TARGET_AWAITING_APPROVAL,
                peerName = peerName,
                peerAddress = peerAddr,
                confirmCode = code,
                lastStatusMessage = "Incoming request from $peerName (code $code)"
            )
            BluetoothSessionService.updateNotificationIfRunning(appCtx)
            AppLogger.i("BT", "Incoming BT controller '$peerName' awaiting owner approval (code=$code)")

            val approved = withTimeoutOrNull(45_000L) { approval.await() } == true
            pendingApproval = null

            sendPacket(
                BtPacket(
                    type = BtPacketType.HELLO_ACK,
                    deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                    confirmCode = code,
                    accepted = approved,
                    message = if (approved) "Approved" else "Rejected by Target owner"
                )
            )

            if (!approved) {
                AppLogger.i("BT", "Owner rejected connection from '$peerName'")
                return
            }

            _uiState.value = _uiState.value.copy(
                state = BtConnectionState.TARGET_CONNECTED,
                lastStatusMessage = "Connected to $peerName"
            )
            BluetoothSessionService.updateNotificationIfRunning(appCtx)
            AppLogger.i("BT", "Target approved and connected to '$peerName'")

            // Send initial telemetry immediately and keep refreshing every 4s
            sendTelemetrySnapshot(appCtx)
            telemetryJob?.cancel()
            telemetryJob = scope.launch {
                while (isActive && _uiState.value.state == BtConnectionState.TARGET_CONNECTED) {
                    delay(4000L)
                    sendTelemetrySnapshot(appCtx)
                }
            }

            // Main receive loop on Target
            while (scope.isActive) {
                val frame = BtProtocol.readFrame(input, mediaDir)
                handleTargetPacket(appCtx, frame)
                if (frame.packet.type == BtPacketType.DISCONNECT) break
            }
        } catch (_: CancellationException) {
            throw CancellationException()
        } catch (t: Throwable) {
            AppLogger.i("BT", "Target client session ended: ${t.message}")
        } finally {
            pendingApproval?.complete(false)
            pendingApproval = null
            telemetryJob?.cancel()
            telemetryJob = null
            closeClientSocketOnly()
        }
    }

    private fun handleTargetPacket(appCtx: Context, frame: ReceivedBtFrame) {
        val pkt = frame.packet
        when (pkt.type) {
            BtPacketType.PING -> {
                sendPacket(
                    BtPacket(
                        type = BtPacketType.PONG,
                        requestId = pkt.requestId,
                        timestampMs = pkt.timestampMs
                    )
                )
            }

            BtPacketType.SET_VOLUME -> {
                val stream = pkt.stream ?: return
                val pct = pkt.volumePercent ?: return
                val res = ActionExecutor.getVolumeGuard(appCtx)
                    .setVolumePercent(stream, pct, pkt.rememberForRestore)
                sendPacket(
                    BtPacket(
                        type = BtPacketType.ACK,
                        requestId = pkt.requestId,
                        ok = res.success,
                        message = if (res.dndBlocked) "Blocked by DND" else "$stream -> ${res.appliedPercent}%"
                    )
                )
                sendTelemetrySnapshot(appCtx)
            }

            BtPacketType.RUN_ACTION -> {
                val action = pkt.action ?: return
                val title = pkt.actionTitle.ifBlank { "BT Live: ${action.type}" }
                AppLogger.i("BT", "Target executing live action: $title")
                ActionExecutor.runSingleAction(appCtx, action, title)
                sendPacket(
                    BtPacket(
                        type = BtPacketType.ACK,
                        requestId = pkt.requestId,
                        ok = true,
                        message = "Executed $title"
                    )
                )
                sendTelemetrySnapshot(appCtx)
            }

            BtPacketType.MEDIA_UPLOAD -> {
                val saved = frame.savedMediaFile
                AppLogger.i("BT", "Target received media file '${saved?.name}' (${saved?.length() ?: 0} bytes)")
                sendPacket(
                    BtPacket(
                        type = BtPacketType.ACK,
                        requestId = pkt.requestId,
                        ok = saved != null,
                        message = if (saved != null) "Media ready: ${saved.name}" else "Media save failed"
                    )
                )
                sendTelemetrySnapshot(appCtx)
            }

            BtPacketType.ARM_SCENARIO -> {
                val incoming = pkt.scenario ?: return
                val delayMs = pkt.triggerDelayMs.coerceIn(1000L, 86_400_000L)
                val targetEpochMs = System.currentTimeMillis() + delayMs

                val armedId = "bt_armed_${incoming.id}"
                val armedScenario = incoming.copy(
                    id = armedId,
                    name = "[BT] ${incoming.name}",
                    enabled = true,
                    armedAtEpochMs = null
                )
                ScenarioRepository.upsert(armedScenario)
                val res = ScenarioAlarmScheduler.armScenarioAt(appCtx, armedScenario, targetEpochMs)
                val timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(targetEpochMs))

                AppLogger.i(
                    "BT",
                    "Target armed BT scenario '${armedScenario.name}' for $timeStr (exact=${res.usedExactAlarm}, post=${armedScenario.postAction})"
                )
                _uiState.value = _uiState.value.copy(
                    lastStatusMessage = "Armed '${incoming.name}' for $timeStr"
                )
                sendPacket(
                    BtPacket(
                        type = BtPacketType.ACK,
                        requestId = pkt.requestId,
                        ok = res.success,
                        message = if (res.success) "Armed for $timeStr" else "Failed to arm alarm"
                    )
                )
                sendTelemetrySnapshot(appCtx)
            }

            BtPacketType.STOP_ALL -> {
                AppLogger.w("BT", "Target received STOP_ALL from Controller.")
                // Stop active runs & timers on Target without tearing down the BT control link
                ActionExecutor.stopAll(
                    context = appCtx,
                    cancelAlarms = true,
                    stopTriggerMonitor = false,
                    disconnectBt = false
                )
                sendPacket(
                    BtPacket(
                        type = BtPacketType.ACK,
                        requestId = pkt.requestId,
                        ok = true,
                        message = "All actions & timers stopped on Target"
                    )
                )
                sendTelemetrySnapshot(appCtx)
            }

            BtPacketType.DISCONNECT -> {
                AppLogger.i("BT", "Controller requested disconnect.")
            }

            else -> Unit
        }
    }

    private fun sendTelemetrySnapshot(appCtx: Context) {
        val snapshot = DeviceTelemetryHelper.collect(appCtx)
        sendPacket(BtPacket(type = BtPacketType.TELEMETRY, telemetry = snapshot))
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
        BluetoothSessionService.startOrUpdate(appCtx)

        val confirmCode = Random.nextInt(1000, 10000).toString()
        _uiState.value = BtUiState(
            role = BtRole.CONTROLLER,
            state = BtConnectionState.CONTROLLER_CONNECTING,
            peerName = device.name,
            peerAddress = device.address,
            confirmCode = confirmCode,
            lastStatusMessage = "Connecting to ${device.name}..."
        )

        sessionJob = scope.launch {
            try {
                runCatching { if (adapter.isDiscovering) adapter.cancelDiscovery() }
                val remote = adapter.getRemoteDevice(device.address)
                val sock = remote.createRfcommSocketToServiceRecord(BtProtocol.SERVICE_UUID)
                activeSocket = sock

                sock.connect()

                val input = DataInputStream(BufferedInputStream(sock.inputStream, 32 * 1024))
                val output = DataOutputStream(BufferedOutputStream(sock.outputStream, 32 * 1024))
                activeOut = output

                _uiState.value = _uiState.value.copy(
                    state = BtConnectionState.CONTROLLER_AWAITING_APPROVAL,
                    lastStatusMessage = "Confirm code $confirmCode on ${device.name}"
                )
                BluetoothSessionService.updateNotificationIfRunning(appCtx)

                sendPacket(
                    BtPacket(
                        type = BtPacketType.HELLO,
                        deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                        confirmCode = confirmCode
                    )
                )

                val mediaDir = File(appCtx.filesDir, "media")
                val ackFrame = BtProtocol.readFrame(input, mediaDir)
                if (ackFrame.packet.type != BtPacketType.HELLO_ACK || !ackFrame.packet.accepted) {
                    val reason = ackFrame.packet.message.ifBlank { "Connection rejected" }
                    AppLogger.w("BT", "Controller handshake rejected: $reason")
                    _uiState.value = BtUiState(lastStatusMessage = reason)
                    return@launch
                }

                val targetName = ackFrame.packet.deviceName.ifBlank { device.name }
                _uiState.value = _uiState.value.copy(
                    state = BtConnectionState.CONTROLLER_CONNECTED,
                    peerName = targetName,
                    lastStatusMessage = "Connected to $targetName"
                )
                BluetoothSessionService.updateNotificationIfRunning(appCtx)
                AppLogger.i("BT", "Controller connected to '$targetName'")

                // Start 5-second heartbeat ping loop
                heartbeatJob?.cancel()
                heartbeatJob = scope.launch {
                    while (isActive && _uiState.value.state == BtConnectionState.CONTROLLER_CONNECTED) {
                        sendPacket(
                            BtPacket(
                                type = BtPacketType.PING,
                                requestId = UUID.randomUUID().toString().take(8),
                                timestampMs = System.currentTimeMillis()
                            )
                        )
                        delay(5000L)
                    }
                }

                // Read replies, pongs, telemetry
                while (isActive) {
                    val frame = BtProtocol.readFrame(input, mediaDir)
                    handleControllerPacket(frame.packet)
                    if (frame.packet.type == BtPacketType.DISCONNECT) break
                }
            } catch (_: CancellationException) {
                // Normal disconnect
            } catch (t: Throwable) {
                AppLogger.e("BT", "Controller connection failed", t)
                _uiState.value = BtUiState(lastStatusMessage = "Connection failed: ${t.message}")
            } finally {
                heartbeatJob?.cancel()
                heartbeatJob = null
                closeSocketsOnly()
                if (_uiState.value.state != BtConnectionState.IDLE) {
                    _uiState.value = BtUiState(
                        lastStatusMessage = _uiState.value.lastStatusMessage.ifBlank { "Disconnected" }
                    )
                }
                BluetoothSessionService.stop(appCtx)
            }
        }
    }

    private fun handleControllerPacket(pkt: BtPacket) {
        when (pkt.type) {
            BtPacketType.PONG -> {
                val rtt = (System.currentTimeMillis() - pkt.timestampMs).coerceAtLeast(0L)
                val currentTel = _uiState.value.remoteTelemetry
                _uiState.value = _uiState.value.copy(
                    latencyMs = rtt,
                    remoteTelemetry = currentTel?.copy(latencyMs = rtt)
                )
            }

            BtPacketType.TELEMETRY -> {
                val tel = pkt.telemetry ?: return
                _uiState.value = _uiState.value.copy(
                    remoteTelemetry = tel.copy(latencyMs = _uiState.value.latencyMs)
                )
            }

            BtPacketType.ACK -> {
                if (pkt.message.isNotBlank()) {
                    _uiState.value = _uiState.value.copy(lastStatusMessage = pkt.message)
                }
            }

            BtPacketType.DISCONNECT -> {
                _uiState.value = _uiState.value.copy(lastStatusMessage = "Target disconnected")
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
            // Auto-upload referenced media file if Target doesn't have it yet
            val mediaName = action.mediaFileName
            if (!mediaName.isNullOrBlank()) {
                val alreadyOnTarget = _uiState.value.remoteTelemetry?.readyMediaFiles?.contains(mediaName) == true
                if (!alreadyOnTarget) {
                    val file = ScenarioRepository.resolveMediaFile(appCtx, mediaName)
                    if (file != null) {
                        _uiState.value = _uiState.value.copy(isTransferring = true)
                        sendPacket(
                            BtPacket(
                                type = BtPacketType.MEDIA_UPLOAD,
                                mediaFileName = file.name
                            ),
                            binaryFile = file
                        )
                        _uiState.value = _uiState.value.copy(isTransferring = false)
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
                _uiState.value = _uiState.value.copy(
                    isTransferring = true,
                    lastStatusMessage = "Sending scenario & media..."
                )

                val mediaNames = scenario.actions
                    .mapNotNull { it.mediaFileName?.takeIf(String::isNotBlank) }
                    .distinct()

                for (name in mediaNames) {
                    val file = ScenarioRepository.resolveMediaFile(appCtx, name) ?: continue
                    AppLogger.i("BT", "Streaming media '${file.name}' (${file.length()} bytes) to Target")
                    sendPacket(
                        BtPacket(
                            type = BtPacketType.MEDIA_UPLOAD,
                            mediaFileName = file.name
                        ),
                        binaryFile = file
                    )
                }

                sendPacket(
                    BtPacket(
                        type = BtPacketType.ARM_SCENARIO,
                        scenario = scenario.copy(armedAtEpochMs = null),
                        triggerDelayMs = delayMs
                    )
                )
                AppLogger.i("BT", "Sent Armed BT scenario '${scenario.name}' (delay=${delaySeconds}s)")
            } catch (t: Throwable) {
                AppLogger.e("BT", "Failed to send armed scenario", t)
                updateStatus("Transfer failed: ${t.message}")
            } finally {
                _uiState.value = _uiState.value.copy(isTransferring = false)
            }
        }
    }

    fun sendStopAllToTarget() {
        if (_uiState.value.state != BtConnectionState.CONTROLLER_CONNECTED) return
        scope.launch {
            sendPacket(BtPacket(type = BtPacketType.STOP_ALL))
        }
    }

    fun disconnect(context: Context) {
        val appCtx = context.applicationContext
        val wasActive = _uiState.value.state != BtConnectionState.IDLE
        if (wasActive && activeOut != null) {
            runCatching {
                synchronized(writeLock) {
                    activeOut?.let { BtProtocol.writeFrame(it, BtPacket(type = BtPacketType.DISCONNECT)) }
                }
            }
        }

        pendingApproval?.complete(false)
        pendingApproval = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        telemetryJob?.cancel()
        telemetryJob = null
        sessionJob?.cancel()
        sessionJob = null

        closeSocketsOnly()
        _uiState.value = BtUiState(
            lastStatusMessage = if (wasActive) "Disconnected" else _uiState.value.lastStatusMessage
        )
        BluetoothSessionService.stop(appCtx)
    }

    // ===================== INTERNAL HELPERS =====================

    private fun sendPacket(packet: BtPacket, binaryFile: File? = null): Boolean {
        val out = activeOut ?: return false
        return try {
            synchronized(writeLock) {
                BtProtocol.writeFrame(out, packet, binaryFile)
            }
            true
        } catch (t: Throwable) {
            AppLogger.w("BT", "Failed to send ${packet.type}: ${t.message}")
            false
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
        _uiState.value = _uiState.value.copy(lastStatusMessage = msg)
    }

    private fun getAdapter(context: Context): BluetoothAdapter? {
        val mgr = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return mgr?.adapter
    }
}
