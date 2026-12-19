package org.cuesync.app.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AlarmOff
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cuesync.app.core.AppPrefs
import org.cuesync.app.core.PermissionHelper
import org.cuesync.app.engine.ActionExecutor
import org.cuesync.app.engine.ActionType
import org.cuesync.app.engine.AudioStreamType
import org.cuesync.app.engine.BuiltInSoundId
import org.cuesync.app.engine.CueAction
import org.cuesync.app.engine.CueScenario
import org.cuesync.app.engine.ExecutionMode
import org.cuesync.app.engine.MediaImportResult
import org.cuesync.app.engine.OverlayMode
import org.cuesync.app.engine.PostActionRunner
import org.cuesync.app.engine.PostScenarioAction
import org.cuesync.app.engine.PresetBackupManager
import org.cuesync.app.engine.PresetExportResult
import org.cuesync.app.engine.PresetImportResult
import org.cuesync.app.engine.ScenarioAlarmScheduler
import org.cuesync.app.engine.ScenarioRepository
import org.cuesync.app.engine.ScenarioTrigger
import org.cuesync.app.engine.TorchPattern
import org.cuesync.app.engine.TriggerType
import org.cuesync.app.engine.VibratePreset
import org.cuesync.app.triggers.CueNotificationListenerService
import org.cuesync.app.triggers.TriggerMonitorService
import org.cuesync.app.ui.theme.CueColors
import org.cuesync.app.ui.theme.NeonCard
import org.cuesync.app.ui.theme.StatusPill
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

private fun tr(isRu: Boolean, en: String, ru: String): String = if (isRu) ru else en

@Composable
fun LocalScenariosScreen(languageCode: String) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val isRu = languageCode == AppPrefs.LANG_RU

    LaunchedEffect(Unit) {
        PostActionRunner.init(context)
    }

    var notifPermOk by remember { mutableStateOf(PermissionHelper.isNotificationListenerEnabled(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifPermOk = PermissionHelper.isNotificationListenerEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val scenarios by ScenarioRepository.scenarios.collectAsState()
    val activeRuns by ActionExecutor.activeRuns.collectAsState()
    val triggerMonitorRunning by TriggerMonitorService.isRunning.collectAsState()
    val notifListenerConnected by CueNotificationListenerService.isConnected.collectAsState()

    val armedScenarios = remember(scenarios) {
        scenarios.filter { it.armedAtEpochMs != null }
    }
    val dynamicTriggerCount = remember(scenarios) {
        scenarios.count { sc ->
            sc.enabled && sc.trigger.type in setOf(
                TriggerType.SCREEN_UNLOCK,
                TriggerType.CHARGING,
                TriggerType.SHAKE
            )
        }
    }
    val notifTriggerCount = remember(scenarios) {
        scenarios.count { sc -> sc.enabled && sc.trigger.type == TriggerType.NOTIFICATION }
    }

    var editingScenario by remember { mutableStateOf<CueScenario?>(null) }
    var showQuickPanel by remember { mutableStateOf(false) }

    val volumeGuard = remember(context) { ActionExecutor.getVolumeGuard(context) }
    var alarmVol by remember { mutableFloatStateOf(volumeGuard.getVolumePercent(AudioStreamType.ALARM).toFloat()) }
    var musicVol by remember { mutableFloatStateOf(volumeGuard.getVolumePercent(AudioStreamType.MUSIC).toFloat()) }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                PresetBackupManager.exportToJsonUri(context, uri, ScenarioRepository.scenarios.value)
            }
            val msg = when (res) {
                is PresetExportResult.Success -> tr(
                    isRu,
                    "Exported ${res.scenariosCount} scenario(s) to JSON",
                    "Экспортировано сценариев в JSON: ${res.scenariosCount}"
                )
                is PresetExportResult.Error -> res.reason
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    val exportZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                PresetBackupManager.exportToZipUri(context, uri, ScenarioRepository.scenarios.value)
            }
            val msg = when (res) {
                is PresetExportResult.Success -> tr(
                    isRu,
                    "Exported ${res.scenariosCount} scenario(s) + ${res.mediaCount} media file(s) to ZIP",
                    "В ZIP сохранено: ${res.scenariosCount} сцен. и ${res.mediaCount} медиа"
                )
                is PresetExportResult.Error -> res.reason
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    val importPresetLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                PresetBackupManager.importFromUri(context, uri)
            }
            if (res is PresetImportResult.Success && TriggerMonitorService.isRunning.value) {
                TriggerMonitorService.startOrRefresh(context)
            }
            val msg = when (res) {
                is PresetImportResult.Success -> tr(
                    isRu,
                    "Imported ${res.scenariosCount} scenario(s) and ${res.mediaCount} media file(s)",
                    "Импортировано: ${res.scenariosCount} сцен. и ${res.mediaCount} медиа"
                )
                is PresetImportResult.Error -> res.reason
            }
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CueColors.BgObsidian),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header + New button
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tr(isRu, "Local Scenarios", "Локальные сценарии"),
                        color = CueColors.TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = tr(
                            isRu,
                            "If -> Then triggers, exact timers, post-actions & presets.",
                            "Триггеры «Если → То», таймеры, финалы и пресеты."
                        ),
                        color = CueColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }

                Button(
                    onClick = {
                        editingScenario = CueScenario(
                            id = UUID.randomUUID().toString(),
                            name = tr(isRu, "New Scenario", "Новый сценарий"),
                            executionMode = ExecutionMode.SEQUENTIAL,
                            trigger = ScenarioTrigger(type = TriggerType.MANUAL),
                            actions = emptyList()
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CueColors.NeonCyan,
                        contentColor = CueColors.BgObsidian
                    )
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(tr(isRu, "New", "Создать"), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }

        // Active Runs & Armed Timers Control Panel
        if (activeRuns.isNotEmpty() || armedScenarios.isNotEmpty()) {
            item {
                NeonCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = CueColors.NeonRed.copy(alpha = 0.7f),
                    containerColor = CueColors.NeonRed.copy(alpha = 0.08f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = CueColors.NeonRed,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = tr(
                                    isRu,
                                    "Active (${activeRuns.size}) • Armed (${armedScenarios.size})",
                                    "Активно (${activeRuns.size}) • Таймеров (${armedScenarios.size})"
                                ),
                                color = CueColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Button(
                            onClick = { ActionExecutor.stopAll(context, cancelAlarms = true) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CueColors.NeonRed,
                                contentColor = CueColors.TextPrimary
                            )
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(isRu, "STOP ALL", "СТОП ВСЁ"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (activeRuns.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        activeRuns.forEach { run ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = run.title,
                                        color = CueColors.NeonCyan,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = tr(
                                            isRu,
                                            "Running • ${run.actionsCount} action(s)",
                                            "Выполняется • действий: ${run.actionsCount}"
                                        ),
                                        color = CueColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                OutlinedButton(
                                    onClick = { ActionExecutor.stopRun(context, run.runId) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    border = BorderStroke(1.dp, CueColors.NeonAmber),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonAmber)
                                ) {
                                    Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr(isRu, "Stop", "Стоп"), fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    if (armedScenarios.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                        armedScenarios.forEach { armed ->
                            val ts = armed.armedAtEpochMs ?: return@forEach
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = armed.name,
                                        color = CueColors.NeonAmber,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = tr(
                                            isRu,
                                            "Armed for ${timeFmt.format(Date(ts))}",
                                            "Сработает в ${timeFmt.format(Date(ts))}"
                                        ),
                                        color = CueColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                OutlinedButton(
                                    onClick = { ScenarioAlarmScheduler.cancelScenario(context, armed.id) },
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    border = BorderStroke(1.dp, CueColors.BorderSubtle),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
                                ) {
                                    Icon(Icons.Rounded.AlarmOff, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(tr(isRu, "Disarm", "Снять"), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Trigger Monitor Card
        item {
            NeonCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = if (triggerMonitorRunning) {
                    CueColors.NeonGreen.copy(alpha = 0.65f)
                } else {
                    CueColors.BorderSubtle
                }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Sensors,
                            contentDescription = null,
                            tint = if (triggerMonitorRunning) CueColors.NeonGreen else CueColors.NeonCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = tr(isRu, "Trigger Monitor", "Монитор триггеров"),
                                color = CueColors.TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (triggerMonitorRunning) {
                                    tr(
                                        isRu,
                                        "Active • unlock / charge / shake ($dynamicTriggerCount)",
                                        "Активен • разблок. / зарядка / тряска ($dynamicTriggerCount)"
                                    )
                                } else {
                                    tr(
                                        isRu,
                                        "Idle (0 MB) • unlock / charge / shake ($dynamicTriggerCount)",
                                        "Выключен (0 МБ) • разблок. / зарядка / тряска ($dynamicTriggerCount)"
                                    )
                                },
                                color = if (triggerMonitorRunning) CueColors.NeonGreen else CueColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Switch(
                        checked = triggerMonitorRunning,
                        onCheckedChange = { enable ->
                            if (enable) {
                                TriggerMonitorService.startOrRefresh(context)
                            } else {
                                TriggerMonitorService.stop(context)
                            }
                        },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = CueColors.BgObsidian,
                            checkedTrackColor = CueColors.NeonGreen
                        )
                    )
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.NotificationsActive,
                            contentDescription = null,
                            tint = if (notifPermOk) CueColors.NeonCyan else CueColors.NeonAmber,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = tr(
                                isRu,
                                "Notification triggers ($notifTriggerCount): ${
                                    when {
                                        notifListenerConnected -> "Connected"
                                        notifPermOk -> "Granted"
                                        else -> "Access needed"
                                    }
                                }",
                                "Триггеры уведомлений ($notifTriggerCount): ${
                                    when {
                                        notifListenerConnected -> "Подключено"
                                        notifPermOk -> "Выдано"
                                        else -> "Нет доступа"
                                    }
                                }"
                            ),
                            color = CueColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }

                    if (!notifPermOk) {
                        OutlinedButton(
                            onClick = { PermissionHelper.openNotificationListenerSettings(context) },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            border = BorderStroke(1.dp, CueColors.NeonAmber),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonAmber)
                        ) {
                            Text(tr(isRu, "Grant", "Выдать"), fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // Preset Export / Import
        item {
            NeonCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = tr(isRu, "Presets Backup & Share", "Экспорт и импорт пресетов"),
                    color = CueColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { exportJsonLauncher.launch("cuesync-presets.json") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        border = BorderStroke(1.dp, CueColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.TextPrimary)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("JSON", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = { exportZipLauncher.launch("cuesync-bundle.zip") },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        border = BorderStroke(1.dp, CueColors.NeonViolet.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonViolet)
                    ) {
                        Icon(Icons.Rounded.Archive, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("ZIP+Media", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }

                    Button(
                        onClick = {
                            importPresetLauncher.launch(
                                arrayOf("application/json", "application/zip", "application/octet-stream", "*/*")
                            )
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CueColors.SurfaceElevated,
                            contentColor = CueColors.NeonCyan
                        )
                    ) {
                        Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(isRu, "Import", "Импорт"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Quick Test & Live Volume Deck
        item {
            NeonCard(
                modifier = Modifier.fillMaxWidth(),
                borderColor = CueColors.NeonViolet.copy(alpha = 0.45f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = tr(isRu, "Quick Test & Volume Deck", "Быстрый тест и громкость"),
                        color = CueColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedButton(
                        onClick = {
                            if (!showQuickPanel) {
                                alarmVol = volumeGuard.getVolumePercent(AudioStreamType.ALARM).toFloat()
                                musicVol = volumeGuard.getVolumePercent(AudioStreamType.MUSIC).toFloat()
                            }
                            showQuickPanel = !showQuickPanel
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        border = BorderStroke(1.dp, CueColors.NeonViolet.copy(alpha = 0.6f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonViolet)
                    ) {
                        Text(
                            text = if (showQuickPanel) tr(isRu, "Hide", "Скрыть") else tr(isRu, "Open", "Открыть"),
                            fontSize = 12.sp
                        )
                    }
                }

                if (showQuickPanel) {
                    Spacer(Modifier.height(10.dp))

                    Text(
                        text = "${tr(isRu, "ALARM volume", "Громкость ALARM")}: ${alarmVol.roundToInt()}%",
                        color = CueColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Slider(
                        value = alarmVol,
                        onValueChange = { alarmVol = it },
                        onValueChangeFinished = {
                            volumeGuard.setVolumePercent(AudioStreamType.ALARM, alarmVol.roundToInt(), false)
                        },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = CueColors.NeonCyan,
                            activeTrackColor = CueColors.NeonCyan
                        )
                    )

                    Text(
                        text = "${tr(isRu, "MUSIC volume", "Громкость MUSIC")}: ${musicVol.roundToInt()}%",
                        color = CueColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Slider(
                        value = musicVol,
                        onValueChange = { musicVol = it },
                        onValueChangeFinished = {
                            volumeGuard.setVolumePercent(AudioStreamType.MUSIC, musicVol.roundToInt(), false)
                        },
                        valueRange = 0f..100f,
                        colors = SliderDefaults.colors(
                            thumbColor = CueColors.NeonViolet,
                            activeTrackColor = CueColors.NeonViolet
                        )
                    )

                    Spacer(Modifier.height(6.dp))

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            QuickEffectChip(
                                icon = Icons.Rounded.MusicNote,
                                label = tr(isRu, "Ping", "Звук")
                            ) {
                                ActionExecutor.runSingleAction(
                                    context,
                                    CueAction(
                                        type = ActionType.SOUND,
                                        builtInSound = BuiltInSoundId.RADAR_PING,
                                        stream = AudioStreamType.MUSIC,
                                        durationMs = 1200L
                                    ),
                                    tr(isRu, "Quick Ping", "Тест звука")
                                )
                            }
                        }
                        item {
                            QuickEffectChip(
                                icon = Icons.Rounded.FlashlightOn,
                                label = tr(isRu, "Strobe 2s", "Стробо 2с")
                            ) {
                                ActionExecutor.runSingleAction(
                                    context,
                                    CueAction(
                                        type = ActionType.TORCH,
                                        torchPattern = TorchPattern.STROBE,
                                        strobeHz = 6f,
                                        durationMs = 2000L
                                    ),
                                    tr(isRu, "Quick Strobe", "Тест стробоскопа")
                                )
                            }
                        }
                        item {
                            QuickEffectChip(
                                icon = Icons.Rounded.Vibration,
                                label = tr(isRu, "Vibrate", "Вибро")
                            ) {
                                ActionExecutor.runSingleAction(
                                    context,
                                    CueAction(
                                        type = ActionType.VIBRATE,
                                        vibratePreset = VibratePreset.HEARTBEAT,
                                        durationMs = 2000L
                                    ),
                                    tr(isRu, "Quick Vibrate", "Тест вибрации")
                                )
                            }
                        }
                        item {
                            QuickEffectChip(
                                icon = Icons.Rounded.Layers,
                                label = tr(isRu, "Overlay", "Оверлей")
                            ) {
                                ActionExecutor.runSingleAction(
                                    context,
                                    CueAction(
                                        type = ActionType.OVERLAY,
                                        overlayMode = OverlayMode.TEXT,
                                        title = "CUESYNC TEST",
                                        body = tr(isRu, "Double-tap to close", "Двойной тап чтобы закрыть"),
                                        brightnessPercent = 85,
                                        durationMs = 4000L
                                    ),
                                    tr(isRu, "Quick Overlay", "Тест оверлея")
                                )
                            }
                        }
                        item {
                            QuickEffectChip(
                                icon = Icons.Rounded.Notifications,
                                label = tr(isRu, "Notif", "Уведомл.")
                            ) {
                                ActionExecutor.runSingleAction(
                                    context,
                                    CueAction(
                                        type = ActionType.FAKE_NOTIFICATION,
                                        title = tr(isRu, "Incoming Alert", "Новое уведомление"),
                                        body = tr(isRu, "Local fake notification test", "Тест локального уведомления")
                                    ),
                                    tr(isRu, "Quick Notification", "Тест уведомления")
                                )
                            }
                        }
                    }
                }
            }
        }

        // Scenarios List
        if (scenarios.isEmpty()) {
            item {
                NeonCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = tr(
                            isRu,
                            "No scenarios yet. Tap \"New\" to build your first action chain.",
                            "Сценариев пока нет. Нажмите «Создать», чтобы собрать первую цепочку."
                        ),
                        color = CueColors.TextSecondary,
                        fontSize = 14.sp
                    )
                }
            }
        } else {
            items(scenarios, key = { it.id }) { scenario ->
                val isScenarioRunning = activeRuns.any { it.scenarioId == scenario.id }
                val isArmed = scenario.armedAtEpochMs != null
                val canArm = scenario.trigger.type == TriggerType.COUNTDOWN_SECONDS ||
                    scenario.trigger.type == TriggerType.EXACT_TIME
                val isAutoTrigger = scenario.trigger.type in setOf(
                    TriggerType.NOTIFICATION,
                    TriggerType.SCREEN_UNLOCK,
                    TriggerType.CHARGING,
                    TriggerType.SHAKE
                )

                NeonCard(
                    modifier = Modifier.fillMaxWidth(),
                    borderColor = when {
                        isScenarioRunning -> CueColors.NeonCyan
                        isArmed -> CueColors.NeonAmber
                        isAutoTrigger && scenario.enabled -> CueColors.NeonGreen.copy(alpha = 0.5f)
                        else -> CueColors.BorderSubtle
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = scenario.name,
                                color = if (scenario.enabled) CueColors.TextPrimary else CueColors.TextSecondary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                item {
                                    StatusPill(
                                        text = if (scenario.executionMode == ExecutionMode.PARALLEL) {
                                            tr(isRu, "Parallel", "Параллельно")
                                        } else {
                                            tr(isRu, "Sequential", "По очереди")
                                        },
                                        accentColor = CueColors.NeonViolet
                                    )
                                }
                                item {
                                    StatusPill(
                                        text = triggerLabel(scenario.trigger, isRu),
                                        accentColor = when {
                                            isArmed -> CueColors.NeonAmber
                                            isAutoTrigger && scenario.enabled -> CueColors.NeonGreen
                                            else -> CueColors.NeonCyan
                                        }
                                    )
                                }
                                if (scenario.postAction != PostScenarioAction.NONE) {
                                    item {
                                        val isRoot = scenario.postAction == PostScenarioAction.ROOT_SHUTDOWN ||
                                            scenario.postAction == PostScenarioAction.ROOT_REBOOT
                                        StatusPill(
                                            text = postActionBadge(scenario.postAction, isRu),
                                            accentColor = if (isRoot) CueColors.NeonRed else CueColors.NeonAmber
                                        )
                                    }
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isAutoTrigger) {
                                Switch(
                                    checked = scenario.enabled,
                                    onCheckedChange = { checked ->
                                        ScenarioRepository.upsert(scenario.copy(enabled = checked))
                                        if (TriggerMonitorService.isRunning.value) {
                                            TriggerMonitorService.startOrRefresh(context)
                                        }
                                    },
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = CueColors.BgObsidian,
                                        checkedTrackColor = CueColors.NeonGreen
                                    )
                                )
                            }
                            IconButton(onClick = { editingScenario = scenario }) {
                                Icon(
                                    Icons.Rounded.Edit,
                                    contentDescription = tr(isRu, "Edit", "Редактировать"),
                                    tint = CueColors.TextSecondary
                                )
                            }
                            IconButton(onClick = {
                                if (isScenarioRunning) ActionExecutor.stopScenario(context, scenario.id)
                                if (isArmed) ScenarioAlarmScheduler.cancelScenario(context, scenario.id)
                                ScenarioRepository.delete(scenario.id)
                                if (TriggerMonitorService.isRunning.value) {
                                    TriggerMonitorService.startOrRefresh(context)
                                }
                            }) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = tr(isRu, "Delete", "Удалить"),
                                    tint = CueColors.NeonRed
                                )
                            }
                        }
                    }

                    if (isAutoTrigger) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = triggerDetailsText(scenario.trigger, isRu),
                            color = CueColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }

                    if (scenario.actions.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(scenario.actions) { act ->
                                StatusPill(
                                    text = shortActionBadge(act, isRu),
                                    accentColor = CueColors.TextSecondary
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isScenarioRunning) {
                            Button(
                                onClick = { ActionExecutor.stopScenario(context, scenario.id) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CueColors.NeonRed,
                                    contentColor = CueColors.TextPrimary
                                )
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr(isRu, "Stop This", "Остановить"), fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Button(
                                onClick = {
                                    if (scenario.actions.isEmpty() && scenario.postAction == PostScenarioAction.NONE) {
                                        Toast.makeText(
                                            context,
                                            tr(isRu, "Add at least one action first", "Сначала добавьте хотя бы одно действие"),
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    } else {
                                        ActionExecutor.runScenario(context, scenario)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CueColors.NeonCyan,
                                    contentColor = CueColors.BgObsidian
                                )
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(tr(isRu, "Run Now", "Запустить"), fontWeight = FontWeight.Bold)
                            }
                        }

                        if (canArm) {
                            if (isArmed) {
                                OutlinedButton(
                                    onClick = { ScenarioAlarmScheduler.cancelScenario(context, scenario.id) },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, CueColors.NeonAmber),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonAmber)
                                ) {
                                    Icon(Icons.Rounded.AlarmOff, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(tr(isRu, "Disarm", "Снять таймер"), fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = {
                                        if (scenario.actions.isEmpty() && scenario.postAction == PostScenarioAction.NONE) {
                                            Toast.makeText(
                                                context,
                                                tr(isRu, "Add at least one action first", "Сначала добавьте хотя бы одно действие"),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                            return@OutlinedButton
                                        }
                                        val res = ScenarioAlarmScheduler.armScenario(context, scenario)
                                        val msg = if (res.success) {
                                            val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                                            tr(
                                                isRu,
                                                "Armed for ${fmt.format(Date(res.triggerAtEpochMs))}",
                                                "Таймер взведён на ${fmt.format(Date(res.triggerAtEpochMs))}"
                                            )
                                        } else {
                                            tr(isRu, "Failed to arm timer", "Не удалось взвести таймер")
                                        }
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, CueColors.NeonCyan.copy(alpha = 0.6f)),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonCyan)
                                ) {
                                    Icon(Icons.Rounded.Alarm, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(tr(isRu, "Arm Timer", "Взвести"), fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingScenario?.let { draft ->
        ScenarioEditorDialog(
            initial = draft,
            isRu = isRu,
            onDismiss = { editingScenario = null },
            onSave = { updated ->
                ScenarioRepository.upsert(updated)
                if (TriggerMonitorService.isRunning.value) {
                    TriggerMonitorService.startOrRefresh(context)
                }
                editingScenario = null
            }
        )
    }
}

@Composable
private fun QuickEffectChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        border = BorderStroke(1.dp, CueColors.NeonCyan.copy(alpha = 0.5f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = CueColors.NeonCyan)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ScenarioEditorDialog(
    initial: CueScenario,
    isRu: Boolean,
    onDismiss: () -> Unit,
    onSave: (CueScenario) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rootPowerAllowed by PostActionRunner.rootPowerAllowed.collectAsState()

    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var mode by remember(initial.id) { mutableStateOf(initial.executionMode) }
    var triggerType by remember(initial.id) { mutableStateOf(initial.trigger.type) }
    var countdownText by remember(initial.id) { mutableStateOf(initial.trigger.countdownSeconds.toString()) }
    var hourText by remember(initial.id) { mutableStateOf(initial.trigger.hour.toString().padStart(2, '0')) }
    var minuteText by remember(initial.id) { mutableStateOf(initial.trigger.minute.toString().padStart(2, '0')) }
    var packageFilter by remember(initial.id) { mutableStateOf(initial.trigger.packageFilter) }
    var keywordFilter by remember(initial.id) { mutableStateOf(initial.trigger.keywordFilter) }
    var cooldownText by remember(initial.id) { mutableStateOf(initial.trigger.cooldownSeconds.toString()) }
    var postAction by remember(initial.id) { mutableStateOf(initial.postAction) }
    var postDurationSec by remember(initial.id) { mutableStateOf((initial.postActionDurationMs / 1000L).coerceAtLeast(2L).toString()) }
    var actions by remember(initial.id) { mutableStateOf(initial.actions) }

    var editingActionIndex by remember(initial.id) { mutableStateOf<Int?>(null) }
    var editingActionDraft by remember(initial.id) { mutableStateOf<CueAction?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = CueColors.BgObsidian
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CueColors.SurfaceDark)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = null, tint = CueColors.TextPrimary)
                    }
                    Text(
                        text = tr(isRu, "Scenario Editor", "Редактор сценария"),
                        color = CueColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Button(
                        onClick = {
                            val cleanName = name.trim().ifEmpty { tr(isRu, "Untitled Scenario", "Без названия") }
                            val trigger = initial.trigger.copy(
                                type = triggerType,
                                countdownSeconds = (countdownText.toIntOrNull() ?: 10).coerceIn(1, 86_400),
                                hour = (hourText.toIntOrNull() ?: 12).coerceIn(0, 23),
                                minute = (minuteText.toIntOrNull() ?: 0).coerceIn(0, 59),
                                packageFilter = packageFilter.trim(),
                                keywordFilter = keywordFilter.trim(),
                                cooldownSeconds = (cooldownText.toIntOrNull() ?: 30).coerceIn(1, 86_400)
                            )
                            val postMs = (postDurationSec.toLongOrNull() ?: 10L).coerceIn(2L, 300L) * 1000L

                            // Keep current armed state fresh; disarm if trigger config changed
                            val latestArmed = ScenarioRepository.getById(initial.id)?.armedAtEpochMs
                            val triggerChanged = trigger != initial.trigger
                            if (triggerChanged && latestArmed != null) {
                                ScenarioAlarmScheduler.cancelScenario(context, initial.id)
                            }

                            onSave(
                                initial.copy(
                                    name = cleanName,
                                    executionMode = mode,
                                    trigger = trigger,
                                    actions = actions,
                                    postAction = postAction,
                                    postActionDurationMs = postMs,
                                    armedAtEpochMs = if (triggerChanged) null else latestArmed
                                )
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = CueColors.NeonCyan,
                            contentColor = CueColors.BgObsidian
                        )
                    ) {
                        Text(tr(isRu, "Save", "Сохранить"), fontWeight = FontWeight.Bold)
                    }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text(tr(isRu, "Scenario name", "Название сценария")) },
                            shape = RoundedCornerShape(12.dp),
                            colors = cueTextFieldColors()
                        )
                    }

                    // Execution mode
                    item {
                        NeonCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = tr(isRu, "Execution Order", "Порядок выполнения"),
                                color = CueColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = mode == ExecutionMode.SEQUENTIAL,
                                    onClick = { mode = ExecutionMode.SEQUENTIAL },
                                    label = { Text(tr(isRu, "Sequential", "По очереди")) },
                                    colors = cueChipColors()
                                )
                                FilterChip(
                                    selected = mode == ExecutionMode.PARALLEL,
                                    onClick = { mode = ExecutionMode.PARALLEL },
                                    label = { Text(tr(isRu, "Parallel", "Параллельно")) },
                                    colors = cueChipColors()
                                )
                            }
                        }
                    }

                    // Trigger configuration
                    item {
                        NeonCard(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = tr(isRu, "Trigger (If)", "Триггер запуска (Если)"),
                                color = CueColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(8.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(TriggerType.entries) { candidate ->
                                    FilterChip(
                                        selected = triggerType == candidate,
                                        onClick = { triggerType = candidate },
                                        label = { Text(triggerTypeName(candidate, isRu), fontSize = 12.sp) },
                                        colors = cueChipColors()
                                    )
                                }
                            }

                            when (triggerType) {
                                TriggerType.COUNTDOWN_SECONDS -> {
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = countdownText,
                                        onValueChange = { countdownText = it.filter(Char::isDigit).take(5) },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text(tr(isRu, "Seconds until fire", "Через сколько секунд")) },
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = cueTextFieldColors()
                                    )
                                }

                                TriggerType.EXACT_TIME -> {
                                    Spacer(Modifier.height(10.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlinedTextField(
                                            value = hourText,
                                            onValueChange = { hourText = it.filter(Char::isDigit).take(2) },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true,
                                            label = { Text(tr(isRu, "Hour (0–23)", "Часы (0–23)")) },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = cueTextFieldColors()
                                        )
                                        OutlinedTextField(
                                            value = minuteText,
                                            onValueChange = { minuteText = it.filter(Char::isDigit).take(2) },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true,
                                            label = { Text(tr(isRu, "Minute (0–59)", "Минуты (0–59)")) },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = cueTextFieldColors()
                                        )
                                    }
                                }

                                TriggerType.NOTIFICATION -> {
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = packageFilter,
                                        onValueChange = { packageFilter = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text(tr(isRu, "App package filter (optional, e.g. telegram)", "Фильтр пакета (опционально, напр. telegram)")) },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = cueTextFieldColors()
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedTextField(
                                        value = keywordFilter,
                                        onValueChange = { keywordFilter = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        label = { Text(tr(isRu, "Keyword filter (optional)", "Ключевое слово в тексте (опционально)")) },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = cueTextFieldColors()
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    OutlinedText
