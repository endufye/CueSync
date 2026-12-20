package org.cuesync.app.ui.screens

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.VolumeUp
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.cuesync.app.bt.BtConnectionState
import org.cuesync.app.bt.BtDeviceItem
import org.cuesync.app.bt.BtSessionManager
import org.cuesync.app.bt.BtUiState
import org.cuesync.app.bt.DeviceTelemetry
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.core.PermissionHelper
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.ActionType
import org.cuesync.app.engine.AudioStreamType
import org.cuesync.app.engine.BuiltInSoundId
import org.cuesync.app.engine.CueAction
import org.cuesync.app.engine.OverlayMode
import org.cuesync.app.engine.PostActionRunner
import org.cuesync.app.engine.PostScenarioAction
import org.cuesync.app.engine.ScenarioRepository
import org.cuesync.app.engine.TorchPattern
import org.cuesync.app.engine.VibratePreset
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.NeonCard
import org.cuesync.app.ui.theme.StatusPill
import java.util.Locale
import kotlin.math.roundToInt

private fun tr(isRu: Boolean, en: String, ru: String): String = if (isRu) ru else en

private fun openBluetoothSettings(context: Context) {
    runCatching {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.onFailure {
        PermissionHelper.openAppInfo(context)
    }
}

@Composable
fun BluetoothRemoteScreen(languageCode: String) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val isRu = languageCode == AppPrefs.LANG_RU

    val btState by BtSessionManager.uiState.collectAsState()
    val scenarios by ScenarioRepository.scenarios.collectAsState()
    val localActiveRuns by ActionExecutor.activeRuns.collectAsState()
    val rootAllowedLocally by PostActionRunner.rootPowerAllowed.collectAsState()

    var hasBtPerm by remember { mutableStateOf(PermissionHelper.isBluetoothGranted(context)) }
    var btEnabled by remember { mutableStateOf(BtSessionManager.isBluetoothEnabled(context)) }
    val btAvailable = remember { BtSessionManager.isBluetoothAvailable(context) }
    var bondedDevices by remember {
        mutableStateOf(
            if (hasBtPerm && btEnabled) BtSessionManager.getBondedDevices(context) else emptyList()
        )
    }

    val refreshBtInfo: () -> Unit = {
        hasBtPerm = PermissionHelper.isBluetoothGranted(context)
        btEnabled = BtSessionManager.isBluetoothEnabled(context)
        bondedDevices = if (hasBtPerm && btEnabled) {
            BtSessionManager.getBondedDevices(context)
        } else {
            emptyList()
        }
    }

    LaunchedEffect(Unit) {
        PostActionRunner.init(context)
        refreshBtInfo()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshBtInfo()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val btPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshBtInfo()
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
                        text = tr(isRu, "Bluetooth Remote", "Bluetooth-пульт"),
                        color = CueColors.TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = tr(
                            isRu,
                            "Direct RFCOMM link (2 phones, no internet needed).",
                            "Прямой канал RFCOMM (2 телефона, без интернета)."
                        ),
                        color = CueColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
                IconButton(onClick = refreshBtInfo) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = tr(isRu, "Refresh", "Обновить"),
                        tint = CueColors.NeonCyan
                    )
                }
            }
        }

        // Availability / Permission / Power checks
        if (!btAvailable) {
            item {
                NeonCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CueColors.NeonRed.copy(alpha = 0.6f)
                ) {
                    Text(
                        text = tr(
                            isRu,
                            "This device has no Bluetooth adapter.",
                            "На этом устройстве нет Bluetooth-адаптера."
                        ),
                        color = CueColors.NeonRed,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            return@LazyColumn
        }

        if (!hasBtPerm) {
            item {
                NeonCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CueColors.NeonAmber.copy(alpha = 0.7f)
                ) {
                    Text(
                        text = tr(
                            isRu,
                            "Bluetooth permission required",
                            "Нужно разрешение Bluetooth"
                        ),
                        color = CueColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = tr(
                            isRu,
                            "Grant Bluetooth Classic access to connect two phones directly.",
                            "Разрешите доступ к Bluetooth Classic для прямой связи двух телефонов."
                        ),
                        color = CueColors.TextSecondary,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            btPermLauncher.launch(PermissionHelper.bluetoothRuntimePermissions())
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CueColors.NeonCyan,
                            contentColor = CueColors.BgObsidian
                        )
                    ) {
                        Text(tr(isRu, "Grant Access", "Выдать доступ"), fontWeight = FontWeight.Bold)
                    }
                }
            }
            return@LazyColumn
        }

        if (!btEnabled) {
            item {
                NeonCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CueColors.NeonAmber.copy(alpha = 0.7f)
                ) {
                    Text(
                        text = tr(isRu, "Bluetooth is turned off", "Bluetooth выключен"),
                        color = CueColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = tr(
                            isRu,
                            "Enable Bluetooth and pair both phones once in system settings.",
                            "Включите Bluetooth и один раз выполните сопряжение обоих телефонов в настройках."
                        ),
                        color = CueColors.TextSecondary,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { openBluetoothSettings(context) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CueColors.NeonCyan,
                                contentColor = CueColors.BgObsidian
                            )
                        ) {
                            Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(isRu, "BT Settings", "Настройки BT"), fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = refreshBtInfo,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, CueColors.BorderSubtle),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
                        ) {
                            Text(tr(isRu, "Check", "Проверить"))
                        }
                    }
                }
            }
        }

        // State-specific UI
        when (btState.state) {
            BtConnectionState.IDLE -> {
                item {
                    RoleSelectionIdleSection(
                        isRu = isRu,
                        bondedDevices = bondedDevices,
                        lastStatus = btState.lastStatusMessage,
                        onStartTarget = {
                            refreshBtInfo()
                            BtSessionManager.startTargetListening(context)
                        },
                        onRefreshDevices = refreshBtInfo,
                        onOpenBtSettings = { openBluetoothSettings(context) },
                        onConnectDevice = { dev ->
                            refreshBtInfo()
                            BtSessionManager.connectToTarget(context, dev)
                        }
                    )
                }
            }

            BtConnectionState.TARGET_LISTENING -> {
                item {
                    TargetListeningCard(
                        isRu = isRu,
                        status = btState.lastStatusMessage,
                        rootAllowed = rootAllowedLocally,
                        onStop = { BtSessionManager.disconnect(context) }
                    )
                }
            }

            BtConnectionState.TARGET_AWAITING_APPROVAL -> {
                item {
                    TargetApprovalCard(
                        isRu = isRu,
                        btState = btState,
                        onAccept = { BtSessionManager.respondToIncomingConnection(true) },
                        onReject = { BtSessionManager.respondToIncomingConnection(false) }
                    )
                }
            }

            BtConnectionState.TARGET_CONNECTED -> {
                item {
                    TargetConnectedCard(
                        isRu = isRu,
                        btState = btState,
                        localActiveCount = localActiveRuns.size,
                        rootAllowed = rootAllowedLocally,
                        onStopAllLocal = {
                            ActionExecutor.stopAll(
                                context = context,
                                cancelAlarms = true,
                                stopTriggerMonitor = false,
                                disconnectBt = false,
                                disconnectRoom = false
                            )
                        },
                        onDisconnect = { BtSessionManager.disconnect(context) }
                    )
                }
            }

            BtConnectionState.CONTROLLER_CONNECTING,
            BtConnectionState.CONTROLLER_AWAITING_APPROVAL -> {
                item {
                    ControllerConnectingCard(
                        isRu = isRu,
                        btState = btState,
                        onCancel = { BtSessionManager.disconnect(context) }
                    )
                }
            }

            BtConnectionState.CONTROLLER_CONNECTED -> {
                item {
                    ControllerHeaderCard(
                        isRu = isRu,
                        btState = btState,
                        onStopTargetAll = { BtSessionManager.sendStopAllToTarget() },
                        onDisconnect = { BtSessionManager.disconnect(context) }
                    )
                }

                item {
                    RemoteTelemetryCard(
                        isRu = isRu,
                        telemetry = btState.remoteTelemetry,
                        latencyMs = btState.latencyMs
                    )
                }

                item {
                    LiveVolumeCard(
                        isRu = isRu,
                        telemetry = btState.remoteTelemetry
                    )
                }

                item {
                    LiveEffectsDeckCard(
                        isRu = isRu,
                        context = context
                    )
                }

                item {
                    ArmedBtSenderCard(
                        isRu = isRu,
                        context = context,
                        scenarios = scenarios,
                        isTransferring = btState.isTransferring,
                        targetRootAllowed = btState.remoteTelemetry?.rootPowerAllowed == true
                    )
                }
            }
        }
    }
}

@Composable
private fun RoleSelectionIdleSection(
    isRu: Boolean,
    bondedDevices: List<BtDeviceItem>,
    lastStatus: String,
    onStartTarget: () -> Unit,
    onRefreshDevices: () -> Unit,
    onOpenBtSettings: () -> Unit,
    onConnectDevice: (BtDeviceItem) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (lastStatus.isNotBlank()) {
            StatusPill(text = lastStatus, accentColor = CueColors.TextSecondary)
        }

        // Target Role Card
        NeonCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = CueColors.NeonCyan.copy(alpha = 0.55f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    Icons.Rounded.PhoneAndroid,
                    contentDescription = null,
                    tint = CueColors.NeonCyan,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = tr(isRu, "Target (Receiver)", "Приёмник (Target)"),
                    color = CueColors.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = tr(
                    isRu,
                    "Leave this phone ready to accept a paired Controller. You will confirm the 4-digit code before any command runs.",
                    "Этот телефон ждёт подключения Пульта. Команды не выполнятся, пока вы не подтвердите 4-значный код."
                ),
                color = CueColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onStartTarget,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonCyan,
                    contentColor = CueColors.BgObsidian
                )
            ) {
                Icon(Icons.Rounded.Bluetooth, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr(isRu, "Start Waiting", "Начать ожидание"), fontWeight = FontWeight.Bold)
            }
        }

        // Controller Role Card
        NeonCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = CueColors.NeonViolet.copy(alpha = 0.55f)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Rounded.BluetoothConnected,
                        contentDescription = null,
                        tint = CueColors.NeonViolet,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = tr(isRu, "Controller (Remote)", "Пульт (Controller)"),
                        color = CueColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                IconButton(onClick = onRefreshDevices) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = CueColors.NeonViolet)
                }
            }

            Text(
                text = tr(
                    isRu,
                    "Pick a paired phone running CueSync in Target mode.",
                    "Выберите сопряжённый телефон, на котором включён режим «Приёмник»."
                ),
                color = CueColors.TextSecondary,
                fontSize = 13.sp
            )

            Spacer(Modifier.height(10.dp))

            if (bondedDevices.isEmpty()) {
                Text(
                    text = tr(
                        isRu,
                        "No paired devices found. Pair both phones once in Android Bluetooth settings.",
                        "Сопряжённые устройства не найдены. Один раз соедините телефоны в настройках Bluetooth Android."
                    ),
                    color = CueColors.NeonAmber,
                    fontSize = 12.sp
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    bondedDevices.forEach { dev ->
                        NeonCard(
                            modifier = Modifier.fillMaxWidth(),
                            containerColor = CueColors.SurfaceElevated,
                            borderColor = CueColors.BorderSubtle,
                            contentPadding = 12.dp,
                            onClick = { onConnectDevice(dev) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = dev.name,
                                        color = CueColors.TextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = dev.address,
                                        color = CueColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                StatusPill(
                                    text = tr(isRu, "Connect", "Подкл."),
                                    accentColor = CueColors.NeonViolet
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            OutlinedButton(
                onClick = onOpenBtSettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CueColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
            ) {
                Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr(isRu, "Pair in System Bluetooth Settings", "Сопряжение в настройках Bluetooth"), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun TargetListeningCard(
    isRu: Boolean,
    status: String,
    rootAllowed: Boolean,
    onStop: () -> Unit
) {
    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonCyan
    ) {
        Text(
            text = tr(isRu, "Target Mode: Waiting...", "Приёмник: ожидание..."),
            color = CueColors.NeonCyan,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = CueColors.NeonCyan,
            trackColor = CueColors.SurfaceElevated
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = status.ifBlank {
                tr(isRu, "Waiting for Controller to connect via RFCOMM.", "Ожидание подключения Пульта по RFCOMM.")
            },
            color = CueColors.TextSecondary,
            fontSize = 13.sp
        )
        if (rootAllowed) {
            Spacer(Modifier.height(8.dp))
            StatusPill(
                text = tr(isRu, "Root power actions: ENABLED on this phone", "Root-выключение: РАЗРЕШЕНО"),
                accentColor = CueColors.NeonRed
            )
        }
        Spacer(Modifier.height(14.dp))
        OutlinedButton(
            onClick = onStop,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, CueColors.NeonRed),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonRed)
        ) {
            Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(tr(isRu, "Stop Waiting", "Остановить ожидание"), fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun TargetApprovalCard(
    isRu: Boolean,
    btState: BtUiState,
    onAccept: () -> Unit,
    onReject: () -> Unit
) {
    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonAmber,
        containerColor = CueColors.NeonAmber.copy(alpha = 0.08f)
    ) {
        Text(
            text = tr(isRu, "Incoming Controller Request", "Запрос подключения Пульта"),
            color = CueColors.NeonAmber,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "${btState.peerName} (${btState.peerAddress.ifBlank { "BT" }})",
            color = CueColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(14.dp))
        Text(
            text = tr(isRu, "Verify code matches the Controller:", "Сверьте код с экраном Пульта:"),
            color = CueColors.TextSecondary,
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
        Text(
            text = btState.confirmCode,
            color = CueColors.NeonCyan,
            fontSize = 42.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 6.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onReject,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CueColors.NeonRed),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonRed)
            ) {
                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Reject", "Отклонить"), fontWeight = FontWeight.Bold)
            }
            Button(
                onClick = onAccept,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonGreen,
                    contentColor = CueColors.BgObsidian
                )
            ) {
                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Accept", "Принять"), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun TargetConnectedCard(
    isRu: Boolean,
    btState: BtUiState,
    localActiveCount: Int,
    rootAllowed: Boolean,
    onStopAllLocal: () -> Unit,
    onDisconnect: () -> Unit
) {
    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonGreen
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = tr(isRu, "Target Connected", "Приёмник подключён"),
                    color = CueColors.NeonGreen,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = tr(
                        isRu,
                        "Controlled by: ${btState.peerName}",
                        "Пульт: ${btState.peerName}"
                    ),
                    color = CueColors.TextPrimary,
                    fontSize = 14.sp
                )
            }
            StatusPill(text = "RFCOMM", accentColor = CueColors.NeonGreen)
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = btState.lastStatusMessage,
            color = CueColors.TextSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = tr(
                isRu,
                "Active local actions: $localActiveCount",
                "Активных действий сейчас: $localActiveCount"
            ),
            color = CueColors.TextSecondary,
            fontSize = 12.sp
        )
        if (rootAllowed) {
            Spacer(Modifier.height(8.dp))
            StatusPill(
                text = tr(isRu, "Root shutdown/reboot ALLOWED", "Root-выключение РАЗРЕШЕНО"),
                accentColor = CueColors.NeonRed
            )
        }

        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onStopAllLocal,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonRed,
                    contentColor = CueColors.TextPrimary
                )
            ) {
                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "STOP ALL", "СТОП ВСЁ"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CueColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
            ) {
                Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Disconnect", "Отключить"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ControllerConnectingCard(
    isRu: Boolean,
    btState: BtUiState,
    onCancel: () -> Unit
) {
    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonViolet
    ) {
        Text(
            text = if (btState.state == BtConnectionState.CONTROLLER_AWAITING_APPROVAL) {
                tr(isRu, "Confirm on Target Phone", "Подтвердите на Приёмнике")
            } else {
                tr(isRu, "Connecting...", "Подключение...")
            },
            color = CueColors.NeonViolet,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = btState.peerName,
            color = CueColors.TextPrimary,
            fontSize = 14.sp
        )
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth(),
            color = CueColors.NeonViolet,
            trackColor = CueColors.SurfaceElevated
        )
        if (btState.confirmCode.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = btState.confirmCode,
                color = CueColors.NeonCyan,
                fontSize = 40.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 6.sp,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        }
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
private fun ControllerHeaderCard(
    isRu: Boolean,
    btState: BtUiState,
    onStopTargetAll: () -> Unit,
    onDisconnect: () -> Unit
) {
    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonGreen
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = btState.peerName.ifBlank { tr(isRu, "Target", "Приёмник") },
                    color = CueColors.NeonGreen,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = btState.lastStatusMessage.ifBlank {
                        tr(isRu, "Connected", "Подключено")
                    },
                    color = CueColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
            if (btState.latencyMs >= 0L) {
                StatusPill(text = "${btState.latencyMs} ms", accentColor = CueColors.NeonCyan)
            }
        }

        if (btState.isTransferring) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = CueColors.NeonCyan,
                trackColor = CueColors.SurfaceElevated
            )
        }

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onStopTargetAll,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonRed,
                    contentColor = CueColors.TextPrimary
                )
            ) {
                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "STOP TARGET", "СТОП ВСЁ"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = onDisconnect,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CueColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
            ) {
                Icon(Icons.Rounded.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Disconnect", "Отключить"), fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun RemoteTelemetryCard(
    isRu: Boolean,
    telemetry: DeviceTelemetry?,
    latencyMs: Long
) {
    NeonCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = tr(isRu, "Target Telemetry", "Телеметрия приёмника"),
            color = CueColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))

        if (telemetry == null) {
            Text(
                text = tr(isRu, "Waiting for first status snapshot...", "Ожидание первого пакета телеметрии..."),
                color = CueColors.TextSecondary,
                fontSize = 12.sp
            )
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    val batText = if (telemetry.batteryPercent >= 0) {
                        "${telemetry.batteryPercent}%${if (telemetry.isCharging) " ⚡" else ""}"
                    } else {
                        "?"
                    }
                    StatusPill(
                        text = tr(isRu, "Battery $batText", "Заряд $batText"),
                        accentColor = if (telemetry.batteryPercent in 0..19) CueColors.NeonRed else CueColors.NeonGreen
                    )
                }
                item {
                    StatusPill(
                        text = if (telemetry.screenOn) {
                            tr(isRu, "Screen ON", "Экран ВКЛ")
                        } else {
                            tr(isRu, "Screen OFF", "Экран ВЫКЛ")
                        },
                        accentColor = if (telemetry.screenOn) CueColors.NeonCyan else CueColors.TextSecondary
                    )
                }
                item {
                    StatusPill(
                        text = tr(isRu, "Media: ${telemetry.readyMediaFiles.size}", "Медиа: ${telemetry.readyMediaFiles.size}"),
                        accentColor = CueColors.NeonViolet
                    )
                }
                item {
                    StatusPill(
                        text = tr(isRu, "Runs: ${telemetry.activeRunsCount}", "Активно: ${telemetry.activeRunsCount}"),
                        accentColor = if (telemetry.activeRunsCount > 0) CueColors.NeonAmber else CueColors.TextSecondary
                    )
                }
                if (latencyMs >= 0L) {
                    item {
                        StatusPill(text = "RTT $latencyMs ms", accentColor = CueColors.NeonCyan)
                    }
                }
                item {
                    StatusPill(
                        text = if (telemetry.rootPowerAllowed) {
                            tr(isRu, "Root power: ON", "Root-выкл: ВКЛ")
                        } else {
                            tr(isRu, "Root power: OFF", "Root-выкл: ВЫКЛ")
                        },
                        accentColor = if (telemetry.rootPowerAllowed) CueColors.NeonRed else CueColors.TextSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveVolumeCard(
    isRu: Boolean,
    telemetry: DeviceTelemetry?
) {
    val sliderValues = remember { mutableStateMapOf<AudioStreamType, Float>() }
    var draggingStream by remember { mutableStateOf<AudioStreamType?>(null) }

    LaunchedEffect(telemetry?.volumes) {
        val remote = telemetry?.volumes ?: return@LaunchedEffect
        AudioStreamType.entries.forEach { st ->
            if (draggingStream != st) {
                remote[st]?.let { pct ->
                    sliderValues[st] = pct.toFloat()
                }
            }
        }
    }

    NeonCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Rounded.VolumeUp, contentDescription = null, tint = CueColors.NeonCyan, modifier = Modifier.size(18.dp))
            Text(
                text = tr(isRu, "Live Volume (Target)", "Live-громкость (Приёмник)"),
                color = CueColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = tr(
                isRu,
                "Release a slider to send the new level. RING/NOTIFICATION need DND access if DND is on.",
                "Отпустите ползунок для отправки уровня. Для RING/NOTIFICATION при активном DND нужно право DND."
            ),
            color = CueColors.TextSecondary,
            fontSize = 11.sp
        )
        Spacer(Modifier.height(6.dp))

        AudioStreamType.entries.forEach { st ->
            val currentVal = sliderValues[st] ?: (telemetry?.volumes?.get(st)?.toFloat() ?: 50f)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(st.name, color = CueColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("${currentVal.roundToInt()}%", color = CueColors.NeonCyan, fontSize = 12.sp)
            }
            Slider(
                value = currentVal,
                onValueChange = {
                    draggingStream = st
                    sliderValues[st] = it
                },
                onValueChangeFinished = {
                    val target = (sliderValues[st] ?: currentVal).roundToInt()
                    draggingStream = null
                    BtSessionManager.sendLiveVolume(st, target, rememberForRestore = false)
                },
                valueRange = 0f..100f,
                colors = SliderDefaults.colors(
                    thumbColor = if (st == AudioStreamType.ALARM) CueColors.NeonAmber else CueColors.NeonCyan,
                    activeTrackColor = if (st == AudioStreamType.ALARM) CueColors.NeonAmber else CueColors.NeonCyan
                )
            )
        }
    }
}

@Composable
private fun LiveEffectsDeckCard(
    isRu: Boolean,
    context: Context
) {
    var selectedStream by remember { mutableStateOf(AudioStreamType.MUSIC) }
    var strobeHz by remember { mutableFloatStateOf(6f) }
    var ttsText by remember { mutableStateOf("") }
    var overlayTitle by remember { mutableStateOf("CUESYNC") }
    var overlayBody by remember { mutableStateOf("") }
    var overlayMode by remember { mutableStateOf(OverlayMode.TEXT) }

    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonViolet.copy(alpha = 0.5f)
    ) {
        Text(
            text = tr(isRu, "Live Effects Deck", "Живой пульт эффектов"),
            color = CueColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))

        // Sound channel + built-in sounds
        Text(
            text = tr(isRu, "Sound channel", "Канал звука"),
            color = CueColors.TextSecondary,
            fontSize = 12.sp
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selectedStream == AudioStreamType.MUSIC,
                onClick = { selectedStream = AudioStreamType.MUSIC },
                label = { Text("MUSIC") },
                colors = btChipColors()
            )
            FilterChip(
                selected = selectedStream == AudioStreamType.ALARM,
                onClick = { selectedStream = AudioStreamType.ALARM },
                label = { Text("ALARM") },
                colors = btChipColors()
            )
        }
        Spacer(Modifier.height(4.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(BuiltInSoundId.entries) { sid ->
                OutlinedButton(
                    onClick = {
                        BtSessionManager.sendLiveAction(
                            context,
                            CueAction(
                                type = ActionType.SOUND,
                                builtInSound = sid,
                                stream = selectedStream,
                                durationMs = 2000L
                            ),
                            "BT ${sid.name}"
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, CueColors.NeonCyan.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonCyan)
                ) {
                    Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(sid.name.replace('_', ' '), fontSize = 11.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Torch & Strobe
        Text(
            text = "${tr(isRu, "Torch / Strobe", "Фонарик / Стробоскоп")} (${"%.0f".format(Locale.US, strobeHz)} Hz)",
            color = CueColors.TextSecondary,
            fontSize = 12.sp
        )
        Slider(
            value = strobeHz,
            onValueChange = { strobeHz = it },
            valueRange = 1f..12f,
            colors = SliderDefaults.colors(
                thumbColor = CueColors.NeonAmber,
                activeTrackColor = CueColors.NeonAmber
            )
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf(TorchPattern.STEADY, TorchPattern.STROBE, TorchPattern.SOS, TorchPattern.OFF)) { tp ->
                OutlinedButton(
                    onClick = {
                        BtSessionManager.sendLiveAction(
                            context,
                            CueAction(
                                type = ActionType.TORCH,
                                torchPattern = tp,
                                strobeHz = strobeHz,
                                durationMs = 3000L
                            ),
                            "BT Torch ${tp.name}"
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, CueColors.NeonAmber.copy(alpha = 0.55f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonAmber)
                ) {
                    Icon(Icons.Rounded.FlashlightOn, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tp.name, fontSize = 11.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Vibration
        Text(
            text = tr(isRu, "Vibration", "Вибрация"),
            color = CueColors.TextSecondary,
            fontSize = 12.sp
        )
        Spacer(Modifier.height(4.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf(VibratePreset.PULSE, VibratePreset.HEARTBEAT, VibratePreset.SOS, VibratePreset.CONTINUOUS)) { vp ->
                OutlinedButton(
                    onClick = {
                        BtSessionManager.sendLiveAction(
                            context,
                            CueAction(
                                type = ActionType.VIBRATE,
                                vibratePreset = vp,
                                durationMs = 2500L
                            ),
                            "BT Vibrate ${vp.name}"
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    border = BorderStroke(1.dp, CueColors.NeonViolet.copy(alpha = 0.6f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonViolet)
                ) {
                    Icon(Icons.Rounded.Vibration, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(vp.name, fontSize = 11.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // TTS Voice
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = ttsText,
                onValueChange = { ttsText = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                label = { Text(tr(isRu, "Say via TTS...", "Озвучить текст (TTS)..."), fontSize = 12.sp) },
                shape = RoundedCornerShape(12.dp),
                colors = btTextFieldColors()
            )
            Button(
                onClick = {
                    val clean = ttsText.trim()
                    if (clean.isEmpty()) return@Button
                    BtSessionManager.sendLiveAction(
                        context,
                        CueAction(
                            type = ActionType.TTS,
                            text = clean,
                            stream = selectedStream
                        ),
                        "BT TTS"
                    )
                },
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonCyan,
                    contentColor = CueColors.BgObsidian
                )
            ) {
                Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }

        Spacer(Modifier.height(12.dp))

        // Overlay / Fake Notification quick sender
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf(OverlayMode.TEXT, OverlayMode.PRANK_UPDATE, OverlayMode.PRANK_LOW_BATTERY)) { om ->
                FilterChip(
                    selected = overlayMode == om,
                    onClick = { overlayMode = om },
                    label = { Text(om.name.replace('_', ' '), fontSize = 11.sp) },
                    colors = btChipColors()
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = overlayTitle,
            onValueChange = { overlayTitle = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(tr(isRu, "Title (Overlay / Fake Notif)", "Заголовок (Оверлей / Уведомл.)"), fontSize = 12.sp) },
            shape = RoundedCornerShape(12.dp),
            colors = btTextFieldColors()
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = overlayBody,
            onValueChange = { overlayBody = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(tr(isRu, "Message text", "Текст сообщения"), fontSize = 12.sp) },
            shape = RoundedCornerShape(12.dp),
            colors = btTextFieldColors()
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    BtSessionManager.sendLiveAction(
                        context,
                        CueAction(
                            type = ActionType.OVERLAY,
                            overlayMode = overlayMode,
                            title = overlayTitle,
                            body = overlayBody,
                            brightnessPercent = 85,
                            durationMs = 5000L,
                            closeOnDoubleTap = true
                        ),
                        "BT Overlay"
                    )
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CueColors.NeonViolet,
                    contentColor = CueColors.TextPrimary
                )
            ) {
                Icon(Icons.Rounded.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Show Overlay", "Оверлей"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = {
                    BtSessionManager.sendLiveAction(
                        context,
                        CueAction(
                            type = ActionType.FAKE_NOTIFICATION,
                            title = overlayTitle.ifBlank { "CueSync" },
                            body = overlayBody.ifBlank { "Remote notification" },
                            playNotificationSound = false
                        ),
                        "BT Fake Notif"
                    )
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, CueColors.NeonCyan.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonCyan)
            ) {
                Icon(Icons.Rounded.Notifications, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(tr(isRu, "Fake Notif", "Уведомл."), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ArmedBtSenderCard(
    isRu: Boolean,
    context: Context,
    scenarios: List<org.cuesync.app.engine.CueScenario>,
    isTransferring: Boolean,
    targetRootAllowed: Boolean
) {
    var delaySecText by remember { mutableStateOf("10") }

    NeonCard(
        modifier = Modifier.fillMaxWidth(),
        borderColor = CueColors.NeonAmber.copy(alpha = 0.55f)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Rounded.Alarm, contentDescription = null, tint = CueColors.NeonAmber, modifier = Modifier.size(18.dp))
            Text(
                text = tr(isRu, "Armed BT (Delayed Scenario)", "Отложенная отправка (Armed BT)"),
                color = CueColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = tr(
                isRu,
                "Transfers the scenario + attached media to the Target and arms its local AlarmManager. You can disconnect BT right after.",
                "Отправляет сценарий и медиа на Приёмник и взводит его локальный AlarmManager. После отправки BT можно отключить и уйти."
            ),
            color = CueColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 17.sp
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = delaySecText,
            onValueChange = { delaySecText = it.filter(Char::isDigit).take(5) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(tr(isRu, "Fire delay on Target (sec)", "Задержка запуска на Приёмнике (сек)")) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = RoundedCornerShape(12.dp),
            colors = btTextFieldColors()
        )
        Spacer(Modifier.height(10.dp))

        if (scenarios.isEmpty()) {
            Text(
                text = tr(
                    isRu,
                    "No local scenarios saved yet. Create one in the Scenarios tab first.",
                    "Нет локальных сценариев. Сначала создайте сценарий во вкладке «Сценарии»."
                ),
                color = CueColors.TextSecondary,
                fontSize = 12.sp
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                scenarios.forEach { sc ->
                    val usesRoot = sc.postAction == PostScenarioAction.ROOT_SHUTDOWN ||
                        sc.postAction == PostScenarioAction.ROOT_REBOOT
                    NeonCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = CueColors.SurfaceElevated,
                        borderColor = if (usesRoot) CueColors.NeonRed.copy(alpha = 0.55f) else CueColors.BorderSubtle,
                        contentPadding = 12.dp
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = sc.name,
                                    color = CueColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = tr(
                                        isRu,
                                        "Actions: ${sc.actions.size}${if (sc.postAction != PostScenarioAction.NONE) " • ${sc.postAction.name}" else ""}",
                                        "Действий: ${sc.actions.size}${if (sc.postAction != PostScenarioAction.NONE) " • ${sc.postAction.name}" else ""}"
                                    ),
                                    color = if (usesRoot) CueColors.NeonRed else CueColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                                if (usesRoot && !targetRootAllowed) {
                                    Text(
                                        text = tr(
                                            isRu,
                                            "Warning: Root power-off switch is OFF on Target.",
                                            "Внимание: на Приёмнике выключен тумблер Root-выключения."
                                        ),
                                        color = CueColors.NeonAmber,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    if (sc.actions.isEmpty() && sc.postAction == PostScenarioAction.NONE) {
                                        Toast.makeText(
                                            context,
                                            tr(isRu, "Add at least one action first", "Сначала добавьте хотя бы одно действие"),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                        return@Button
                                    }
                                    val delaySec = (delaySecText.toIntOrNull() ?: 10).coerceIn(2, 86_400)
                                    BtSessionManager.sendArmedScenario(context, sc, delaySec)
                                    Toast.makeText(
                                        context,
                                        tr(isRu, "Sending '${sc.name}'...", "Отправка «${sc.name}»..."),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                enabled = !isTransferring,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CueColors.NeonAmber,
                                    contentColor = CueColors.BgObsidian
                                )
                            ) {
                                Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(tr(isRu, "Arm", "Взвести"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun btChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = CueColors.NeonCyan.copy(alpha = 0.2f),
    selectedLabelColor = CueColors.NeonCyan,
    labelColor = CueColors.TextSecondary
)

@Composable
private fun btTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = CueColors.NeonCyan,
    unfocusedBorderColor = CueColors.BorderSubtle,
    focusedLabelColor = CueColors.NeonCyan,
    unfocusedLabelColor = CueColors.TextSecondary,
    focusedTextColor = CueColors.TextPrimary,
    unfocusedTextColor = CueColors.TextPrimary,
    cursorColor = CueColors.NeonCyan
)
