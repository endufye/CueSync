package org.cuesync.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Login
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.cuesync.app.bt.DeviceTelemetry
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.ActionType
import org.cuesync.app.engine.AudioStreamType
import org.cuesync.app.engine.BuiltInSoundId
import org.cuesync.app.engine.CueAction
import org.cuesync.app.engine.CueScenario
import org.cuesync.app.engine.OverlayMode
import org.cuesync.app.engine.PostActionRunner
import org.cuesync.app.engine.PostScenarioAction
import org.cuesync.app.engine.ScenarioRepository
import org.cuesync.app.engine.TorchPattern
import org.cuesync.app.engine.VibratePreset
import org.cuesync.app.rooms.RoomConnectionState
import org.cuesync.app.rooms.RoomMemberSummary
import org.cuesync.app.rooms.RoomMsgType
import org.cuesync.app.rooms.RoomProtocol
import org.cuesync.app.rooms.RoomScenarioPayload
import org.cuesync.app.rooms.RoomSessionManager
import org.cuesync.app.rooms.RoomUiState
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.NeonCard
import org.cuesync.app.ui.theme.StatusPill
import java.util.Locale
import kotlin.math.roundToInt

data class PendingRoomJoin(
    val code: String,
    val relayUrl: String? = null
)

private fun tr(isRu: Boolean, en: String, ru: String): String = if (isRu) ru else en

private fun generateQrBitmap(content: String, sizePx: Int = 512): Bitmap? {
    return runCatching {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val rowOffset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) AndroidColor.BLACK else AndroidColor.WHITE
            }
        }
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
        }
    }.getOrNull()
}

private fun copyToClipboard(context: Context, label: String, text: String, toastMsg: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
}

private fun shareInvite(context: Context, roomCode: String, joinUri: String, isRu: Boolean) {
    val body = if (isRu) {
        "Комната CueSync: $roomCode\nСсылка для входа: $joinUri"
    } else {
        "CueSync Room: $roomCode\nJoin link: $joinUri"
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, body)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, if (isRu) "Пригласить в комнату" else "Share Room"))
    }
}

@Composable
fun InternetRoomsScreen(
    languageCode: String,
    relayUrl: String,
    pendingJoin: PendingRoomJoin?,
    onConsumePendingJoin: () -> Unit,
    onApplyRelayUrl: (String) -> Boolean,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val isRu = languageCode == AppPrefs.LANG_RU

    val roomState by RoomSessionManager.uiState.collectAsState()
    val scenarios by ScenarioRepository.scenarios.collectAsState()
    val rootAllowedLocally by PostActionRunner.rootPowerAllowed.collectAsState()

    var joinCodeInput by remember { mutableStateOf("") }
    var suggestedRelayFromQr by remember { mutableStateOf<String?>(null) }
    var selectedTargetId by remember { mutableStateOf(RoomMsgType.TARGET_ALL) }

    LaunchedEffect(Unit) {
        PostActionRunner.init(context)
    }

    LaunchedEffect(pendingJoin) {
        val incoming = pendingJoin ?: return@LaunchedEffect
        joinCodeInput = incoming.code.uppercase(Locale.US).filter { it.isLetterOrDigit() }.take(6)
        val qrRelay = incoming.relayUrl?.trim()
        if (!qrRelay.isNullOrBlank() &&
            qrRelay.startsWith("wss://", ignoreCase = true) &&
            !qrRelay.equals(relayUrl, ignoreCase = true)
        ) {
            suggestedRelayFromQr = qrRelay
        }
        onConsumePendingJoin()
    }

    // Reset target selection if that member left the room
    LaunchedEffect(roomState.members) {
        if (selectedTargetId != RoomMsgType.TARGET_ALL &&
            roomState.members.none { it.clientId == selectedTargetId && it.role == RoomMsgType.ROLE_MEMBER }
        ) {
            selectedTargetId = RoomMsgType.TARGET_ALL
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CueColors.BgObsidian),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr(isRu, "Internet Rooms", "Интернет-комнаты"),
                        color = CueColors.TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = tr(
                            isRu,
                            "Synchronized multi-phone rooms via your encrypted relay.",
                            "Синхронный запуск на группе телефонов через ваш WSS-релей."
                        ),
                        color = CueColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.Public,
                    contentDescription = null,
                    tint = if (roomState.state == RoomConnectionState.IDLE) CueColors.TextSecondary else CueColors.NeonGreen,
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        // Optional confirmation banner if a scanned QR points to another wss:// relay
        suggestedRelayFromQr?.let { qrRelay ->
            item {
                NeonCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CueColors.NeonAmber,
                    containerColor = CueColors.NeonAmber.copy(alpha = 0.08f)
                ) {
                    Text(
                        text = tr(isRu, "QR link uses another Relay server", "QR-ссылка ведёт на другой релей"),
                        color = CueColors.NeonAmber,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = AppPrefs.maskUrlForLog(qrRelay),
                        color = CueColors.TextPrimary,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (onApplyRelayUrl(qrRelay)) {
                                    Toast.makeText(
                                        context,
                                        tr(isRu, "Relay URL updated", "Адрес релея обновлён"),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                suggestedRelayFromQr = null
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CueColors.NeonAmber,
                                contentColor = CueColors.BgObsidian
                            )
                        ) {
                            Text(tr(isRu, "Use This Relay", "Применить"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { suggestedRelayFromQr = null },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, CueColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
                        ) {
                            Text(tr(isRu, "Keep Mine", "Оставить мой"), fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        when (roomState.state) {
            RoomConnectionState.IDLE -> {
                item {
                    RoomIdleSection(
                        isRu = isRu,
                        relayUrl = relayUrl,
                        lastStatus = roomState.lastStatus,
                        joinCodeInput = joinCodeInput,
                        onJoinCodeChange = { raw ->
                            joinCodeInput = raw.uppercase(Locale.US).filter { it.isLetterOrDigit() }.take(6)
                        },
                        onCreateRoom = { RoomSessionManager.createRoom(context) },
                        onJoinRoom = { RoomSessionManager.joinRoom(context, joinCodeInput) },
                        onOpenSettings = onOpenSettings
                    )
                }
            }

            RoomConnectionState.CONNECTING,
            RoomConnectionState.HOST_RECONNECTING -> {
                item {
                    RoomConnectingCard(
                        isRu = isRu,
                        roomState = roomState,
                        onCancel = { RoomSessionManager.disconnect(context, closeIfHost = false) }
                    )
                }
            }

            RoomConnectionState.HOST_ACTIVE -> {
                item {
                    HostRoomHeaderCard(
                        isRu = isRu,
                        context = context,
                        roomState = roomState,
                        onStopAll = { RoomSessionManager.sendStopAllToRoom(selectedTargetId) },
                        onCloseRoom = { RoomSessionManager.disconnect(context, closeIfHost = true) }
                    )
                }

                item {
                    HostMembersCard(
                        isRu = isRu,
                        members = roomState.members,
                        telemetryMap = roomState.memberTelemetry,
                        selectedTargetId = selectedTargetId,
                        onSelectTarget = { selectedTargetId = it },
                        onKick = { RoomSessionManager.kickMember(it) }
                    )
                }

                item {
                    HostScenariosControlCard(
                        isRu = isRu,
                        context = context,
                        scenarios = scenarios,
                        selectedTargetId = selectedTargetId,
                        members = roomState.members,
                        isTransferring = roomState.isTransferring
                    )
                }

                item {
                    HostLiveDirectorCard(
                        isRu = isRu,
                        context = context,
                        selectedTargetId = selectedTargetId,
                        members = roomState.members
                    )
                }
            }

            RoomConnectionState.MEMBER_ACTIVE -> {
                item {
                    MemberHeaderCard(
                        isRu = isRu,
                        roomState = roomState,
                        rootAllowed = rootAllowedLocally,
                        onStopLocal = {
                            ActionExecutor.stopAll(
                                context = context,
                                cancelAlarms = true,
                                stopTriggerMonitor = false,
                                disconnectBt = false,
                                disconnectRoom = false
                            )
                        },
                        onLeave = { RoomSessionManager.disconnect(context, closeIfHost = false) }
                    )
                }

                roomState.pendingAssignment?.let { pending ->
                    item {
                        MemberConsentCard(
                            isRu = isRu,
                            assignment = pending,
                            rootAllowedLocally = rootAllowedLocally,
                            isTransferring = roomState.isTransferring,
                            onAccept = { RoomSessionManager.respondToConsent(context, accept = true) },
                            onDecline = { RoomSessionManager.respondToConsent(context, accept = false) }
                        )
                    }
                }

                item {
                    MemberStatusCard(
                        isRu = isRu,
                        roomState = roomState
                    )
                }
            }
        }
    }
}

@Composable
private fun RoomIdleSection(
    isRu: Boolean,
    relayUrl: String,
    lastStatus: String,
    joinCodeInput: String,
    onJoinCodeChange: (String) -> Unit,
    onCreateRoom: () -> Unit,
    onJoinRoom: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Active Relay summary pill
        NeonCard(modifier = Modifier.fillMaxWidth(), contentPadding = 12.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr(isRu, "Relay Server", "Сервер релея"),
                        color = CueColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    Text(
                        text = AppPrefs.maskUrlForLog(relayUrl),
                        color = CueColors.NeonCyan,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                OutlinedButton(
                    onClick = onOpenSettings,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, CueColors.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
                ) {
                    Text(tr(isRu, "Change", "Сменить"), fontSize = 11.sp)
                }
            }
            if (lastStatus.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(text = lastStatus, color = CueColors.NeonAmber, fontSize = 12.sp)
            }
        }

        // Create Room (Host)
        NeonCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = CueColors.NeonCyan.copy(alpha = 0.55f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Groups, contentDescription = null, tint = CueColors.NeonCyan, modifier = Modifier.size(22.dp))
                Text(
                    text = tr(isRu, "Create Room (Host)", "Создать комнату (Хост)"),
                    color = CueColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = tr(
                    isRu,
                    "Generate a 6-character code and QR. Assign scenarios, run Live Director, or arm NTP-synchronized playback across all phones.",
                    "Получите 6-значный код и QR. Назначайте сценарии, управляйте в Live Director или запускайте синхронный Armed Sync на всех телефонах."
                ),
                color = CueColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onCreateRoom,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonCyan,
                    contentColor = CueColors.BgObsidian
                )
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr(isRu, "Create Room", "Создать комнату"), fontWeight = FontWeight.Bold)
            }
        }

        // Join Room (Member)
        NeonCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = CueColors.NeonViolet.copy(alpha = 0.55f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Login, contentDescription = null, tint = CueColors.NeonViolet, modifier = Modifier.size(22.dp))
                Text(
                    text = tr(isRu, "Join Room (Member)", "Войти в комнату (Участник)"),
                    color = CueColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = tr(
                    isRu,
                    "Enter the 6-character room code or scan the Host QR with your standard phone camera. Nothing runs until you review and accept consent.",
                    "Введите 6-значный код или отсканируйте QR Хоста обычной камерой. Ничего не запустится, пока вы не просмотрите и не подтвердите согласие."
                ),
                color = CueColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = joinCodeInput,
                onValueChange = onJoinCodeChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(tr(isRu, "6-character Room Code", "6-значный код комнаты")) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                shape = RoundedCornerShape(12.dp),
                colors = roomTextFieldColors()
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onJoinRoom,
                enabled = joinCodeInput.length == 6,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonViolet,
                    contentColor = CueColors.TextPrimary
                )
            ) {
                Icon(Icons.Rounded.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr(isRu, "Join Room", "Войти"), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun RoomConnectingCard(
    isRu: Boolean,
    roomState: RoomUiState,
    onCancel: () -> Unit
) {
    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonCyan
    ) {
        Text(
            text = if (roomState.state == RoomConnectionState.HOST_RECONNECTING) {
                tr(isRu, "Reconnecting to Room ${roomState.roomCode}...", "Переподключение к комнате ${roomState.roomCode}...")
            } else {
                tr(isRu, "Connecting to Relay...", "Подключение к релею...")
            },
            color = CueColors.NeonCyan,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = CueColors.NeonCyan,
            trackColor = CueColors.SurfaceElevated
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = roomState.lastStatus,
            color = CueColors.TextSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, CueColors.NeonRed),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonRed)
        ) {
            Text(tr(isRu, "Cancel", "Отмена"), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun HostRoomHeaderCard(
    isRu: Boolean,
    context: Context,
    roomState: RoomUiState,
    onStopAll: () -> Unit,
    onCloseRoom: () -> Unit
) {
    var showQr by remember { mutableStateOf(false) }
    val joinUri = remember(roomState.roomCode, roomState.relayUrl) {
        RoomProtocol.buildJoinUri(roomState.roomCode, roomState.relayUrl)
    }
    val qrBitmap = remember(joinUri, showQr) {
        if (showQr) generateQrBitmap(joinUri, 512) else null
    }

    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonGreen
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = tr(isRu, "ROOM CODE (HOST)", "КОД КОМНАТЫ (ХОСТ)"),
                    color = CueColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = roomState.roomCode,
                    color = CueColors.NeonCyan,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 4.sp
                )
            }

            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusPill(
                    text = if (roomState.clockSynced) "RTT ${roomState.rttMs}ms" else tr(isRu, "Syncing...", "Синхр..."),
                    accentColor = if (roomState.clockSynced) CueColors.NeonGreen else CueColors.NeonAmber
                )
                if (roomState.clockSynced) {
                    Text(
                        text = "Δ ${roomState.clockOffsetMs} ms",
                        color = CueColors.TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }
        }

        if (roomState.lastStatus.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(text = roomState.lastStatus, color = CueColors.TextSecondary, fontSize = 12.sp)
        }

        if (roomState.isTransferring) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = CueColors.NeonCyan,
                trackColor = CueColors.SurfaceElevated
            )
        }

        Spacer(Modifier.height(10.dp))

        // Invite actions row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    copyToClipboard(
                        context,
                        "CueSync Room",
                        roomState.roomCode,
                        tr(isRu, "Room code copied", "Код комнаты скопирован")
                    )
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, CueColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Copy", "Копия"), fontSize = 12.sp)
            }

            OutlinedButton(
                onClick = { shareInvite(context, roomState.roomCode, joinUri, isRu) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, CueColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Share", "Ссылк."), fontSize = 12.sp)
            }

            OutlinedButton(
                onClick = { showQr = !showQr },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, CueColors.NeonCyan.copy(alpha = 0.65f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonCyan)
            ) {
                Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (showQr) tr(isRu, "Hide QR", "Скрыть") else "QR", fontSize = 12.sp)
            }
        }

        if (showQr && qrBitmap != null) {
            Spacer(Modifier.height(12.dp))
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color.White)
                        .padding(12.dp)
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "Room QR Code",
                        modifier = Modifier.size(210.dp)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = tr(
                    isRu,
                    "Scan with any phone camera to open CueSync with this room code.",
                    "Наведите обычную камеру телефона — откроется CueSync с этим кодом."
                ),
                color = CueColors.TextSecondary,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        }

        Spacer(Modifier.height(12.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onStopAll,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonRed,
                    contentColor = CueColors.TextPrimary
                )
            ) {
                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "STOP ROOM", "СТОП ВСЁ"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = onCloseRoom,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CueColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
            ) {
                Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Close Room", "Закрыть"), fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun HostMembersCard(
    isRu: Boolean,
    members: List<RoomMemberSummary>,
    telemetryMap: Map<String, DeviceTelemetry>,
    selectedTargetId: String,
    onSelectTarget: (String) -> Unit,
    onKick: (String) -> Unit
) {
    val guests = remember(members) { members.filter { it.role == RoomMsgType.ROLE_MEMBER } }

    NeonCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = tr(isRu, "Participants (${guests.size})", "Участники (${guests.size})"),
            color = CueColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))

        // Target selector row (ALL or individual phone)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                FilterChip(
                    selected = selectedTargetId == RoomMsgType.TARGET_ALL,
                    onClick = { onSelectTarget(RoomMsgType.TARGET_ALL) },
                    label = { Text(tr(isRu, "ALL (${guests.size})", "ВСЕ (${guests.size})"), fontSize = 12.sp) },
                    colors = roomChipColors()
                )
            }
            items(guests, key = { it.clientId }) { member ->
                FilterChip(
                    selected = selectedTargetId == member.clientId,
                    onClick = { onSelectTarget(member.clientId) },
                    label = { Text(member.deviceName.take(18), fontSize = 12.sp) },
                    colors = roomChipColors()
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        if (guests.isEmpty()) {
            Text(
                text = tr(
                    isRu,
                    "No members joined yet. Share the room code or QR.",
                    "Участников пока нет. Покажите QR или отправьте код комнаты."
                ),
                color = CueColors.TextSecondary,
                fontSize = 12.sp
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                guests.forEach { m ->
                    val tel = telemetryMap[m.clientId]
                    NeonCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = CueColors.SurfaceElevated,
                        borderColor = if (m.consentGranted) CueColors.NeonGreen.copy(alpha = 0.55f) else CueColors.BorderSubtle,
                        contentPadding = 10.dp
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = m.deviceName.ifBlank { m.clientId },
                                    color = CueColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.height(4.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    item {
                                        StatusPill(
                                            text = if (m.consentGranted) {
                                                tr(isRu, "Consent OK", "Согласие OK")
                                            } else {
                                                tr(isRu, "No consent", "Ждёт согласия")
                                            },
                                            accentColor = if (m.consentGranted) CueColors.NeonGreen else CueColors.NeonAmber
                                        )
                                    }
                                    if (tel != null && tel.batteryPercent >= 0) {
                                        item {
                                            StatusPill(
