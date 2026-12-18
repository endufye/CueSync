package org.cuesync.app.engine

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class ExecutionMode {
    SEQUENTIAL,
    PARALLEL
}

@Serializable
enum class TriggerType {
    MANUAL,
    COUNTDOWN_SECONDS,
    EXACT_TIME,
    NOTIFICATION,
    SCREEN_UNLOCK,
    CHARGING,
    SHAKE
}

@Serializable
enum class PostScenarioAction {
    NONE,
    GO_HOME,
    FAKE_SHUTDOWN,
    FAKE_REBOOT,
    ROOT_SHUTDOWN,
    ROOT_REBOOT
}

@Serializable
data class ScenarioTrigger(
    val type: TriggerType = TriggerType.MANUAL,
    val countdownSeconds: Int = 10,
    val hour: Int = 12,
    val minute: Int = 0,
    val packageFilter: String = "",
    val keywordFilter: String = "",
    val cooldownSeconds: Int = 30
)

@Serializable
enum class ActionType {
    VOLUME,
    SOUND,
    TTS,
    OVERLAY,
    TORCH,
    VIBRATE,
    FAKE_NOTIFICATION,
    DELAY
}

@Serializable
enum class AudioStreamType {
    MUSIC,
    ALARM,
    RING,
    NOTIFICATION
}

@Serializable
enum class BuiltInSoundId {
    ALARM_SIREN,
    AIRHORN,
    RADAR_PING,
    CYBER_ALERT,
    GLITCH_PULSE
}

@Serializable
enum class OverlayMode {
    TEXT,
    IMAGE,
    PRANK_UPDATE,
    PRANK_LOW_BATTERY
}

@Serializable
enum class TorchPattern {
    STEADY,
    STROBE,
    SOS,
    OFF
}

@Serializable
enum class VibratePreset {
    PULSE,
    HEARTBEAT,
    SOS,
    CONTINUOUS,
    CUSTOM
}

@Serializable
data class CueAction(
    val id: String = UUID.randomUUID().toString(),
    val type: ActionType,
    val delayBeforeMs: Long = 0L,

    // VOLUME & SOUND & TTS
    val stream: AudioStreamType = AudioStreamType.ALARM,
    val levelPercent: Int = 80,
    val autoRestoreVolume: Boolean = true,

    // SOUND
    val builtInSound: BuiltInSoundId? = BuiltInSoundId.ALARM_SIREN,
    val mediaFileName: String? = null,
    val loop: Boolean = false,
    val durationMs: Long = 4000L,
    val fadeInMs: Long = 0L,

    // TTS
    val text: String = "",
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,

    // OVERLAY & FAKE_NOTIFICATION
    val overlayMode: OverlayMode = OverlayMode.TEXT,
    val title: String = "",
    val body: String = "",
    val bgColorHex: String = "#070A12",
    val textColorHex: String = "#00F0FF",
    val brightnessPercent: Int = -1,
    val closeOnDoubleTap: Boolean = true,
    val playNotificationSound: Boolean = true,

    // TORCH
    val torchPattern: TorchPattern = TorchPattern.STROBE,
    val strobeHz: Float = 5.0f,

    // VIBRATE
    val vibratePreset: VibratePreset = VibratePreset.PULSE,
    val customTimingsMs: List<Long> = emptyList()
)

@Serializable
data class CueScenario(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val executionMode: ExecutionMode = ExecutionMode.SEQUENTIAL,
    val trigger: ScenarioTrigger = ScenarioTrigger(),
    val actions: List<CueAction> = emptyList(),
    val postAction: PostScenarioAction = PostScenarioAction.NONE,
    val postActionDurationMs: Long = 10_000L,
    val armedAtEpochMs: Long? = null
)
