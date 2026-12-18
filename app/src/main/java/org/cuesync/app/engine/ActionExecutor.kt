package org.cuesync.app.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.cuesync.app.R
import org.cuesync.app.bt.BtSessionManager
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.PermissionHelper
import org.cuesync.app.triggers.TriggerMonitorService
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ActiveRunInfo(
    val runId: String,
    val scenarioId: String?,
    val title: String,
    val startedAtMs: Long,
    val actionsCount: Int
)

object ActionExecutor {
    private const val FAKE_CHANNEL_SOUND = "cuesync_fake_sound"
    private const val FAKE_CHANNEL_SILENT = "cuesync_fake_silent"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val fakeNotifCounter = AtomicInteger(4000)

    private val lock = Any()
    private var volumeGuard: VolumeGuard? = null
    private var hardware: HardwareEffects? = null
    private var overlayManager: OverlayManager? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private data class RunningEntry(
        val info: ActiveRunInfo,
        val job: Job,
        val shouldRestoreVolume: AtomicBoolean = AtomicBoolean(false)
    )

    private val activeMap = ConcurrentHashMap<String, RunningEntry>()

    private val _activeRuns = MutableStateFlow<List<ActiveRunInfo>>(emptyList())
    val activeRuns: StateFlow<List<ActiveRunInfo>> = _activeRuns.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private fun ensureComponents(context: Context) {
        synchronized(lock) {
            val appCtx = context.applicationContext
            if (volumeGuard == null) volumeGuard = VolumeGuard(appCtx)
            if (hardware == null) hardware = HardwareEffects(appCtx)
            if (overlayManager == null) overlayManager = OverlayManager(appCtx)
        }
    }

    fun getVolumeGuard(context: Context): VolumeGuard {
        ensureComponents(context)
        return volumeGuard!!
    }

    fun runScenario(context: Context, scenario: CueScenario): String {
        val appCtx = context.applicationContext
        ensureComponents(appCtx)
        val runId = UUID.randomUUID().toString()
        val info = ActiveRunInfo(
            runId = runId,
            scenarioId = scenario.id,
            title = scenario.name,
            startedAtMs = System.currentTimeMillis(),
            actionsCount = scenario.actions.size
        )
        return launchTrackedRun(
            appCtx = appCtx,
            info = info,
            mode = scenario.executionMode,
            actions = scenario.actions,
            postAction = scenario.postAction,
            postActionDurationMs = scenario.postActionDurationMs
        )
    }

    fun runSingleAction(context: Context, action: CueAction, title: String): String {
        val appCtx = context.applicationContext
        ensureComponents(appCtx)
        val runId = UUID.randomUUID().toString()
        val info = ActiveRunInfo(
            runId = runId,
            scenarioId = null,
            title = title,
            startedAtMs = System.currentTimeMillis(),
            actionsCount = 1
        )
        return launchTrackedRun(
            appCtx = appCtx,
            info = info,
            mode = ExecutionMode.SEQUENTIAL,
            actions = listOf(action),
            postAction = PostScenarioAction.NONE,
            postActionDurationMs = 0L
        )
    }

    private fun launchTrackedRun(
        appCtx: Context,
        info: ActiveRunInfo,
        mode: ExecutionMode,
        actions: List<CueAction>,
        postAction: PostScenarioAction,
        postActionDurationMs: Long
    ): String {
        val restoreFlag = AtomicBoolean(false)
        acquireWakeLock(appCtx)
        ExecutionForegroundService.startOrUpdate(appCtx)

        val job = scope.launch {
            AppLogger.i(
                "Exec",
                "Started run '${info.title}' (id=${info.runId.take(6)}, mode=$mode, actions=${actions.size}, post=$postAction)"
            )
            try {
                if (mode == ExecutionMode.PARALLEL) {
                    coroutineScope {
                        actions.forEachIndexed { idx, action ->
                            launch {
                                executeAction(appCtx, info.runId, idx + 1, actions.size, action, restoreFlag)
                            }
                        }
                    }
                } else {
                    actions.forEachIndexed { idx, action ->
                        executeAction(appCtx, info.runId, idx + 1, actions.size, action, restoreFlag)
                    }
                }

                if (postAction != PostScenarioAction.NONE) {
                    if ((postAction == PostScenarioAction.ROOT_SHUTDOWN || postAction == PostScenarioAction.ROOT_REBOOT) &&
                        restoreFlag.compareAndSet(true, false)
                    ) {
                        volumeGuard?.restoreAll()
                    }
                    overlayManager?.let { om ->
                        PostActionRunner.execute(
                            context = appCtx,
                            runId = info.runId,
                            postAction = postAction,
                            durationMs = postActionDurationMs,
                            overlayManager = om
                        )
                    }
                }

                AppLogger.i("Exec", "Completed run '${info.title}' (${info.runId.take(6)})")
            } catch (_: CancellationException) {
                AppLogger.i("Exec", "Cancelled run '${info.title}' (${info.runId.take(6)})")
            } catch (t: Throwable) {
                AppLogger.e("Exec", "Run '${info.title}' failed", t)
            } finally {
                onRunFinished(appCtx, info.runId, restoreFlag.get())
            }
        }

        activeMap[info.runId] = RunningEntry(info = info, job = job, shouldRestoreVolume = restoreFlag)
        publishState(appCtx)
        return info.runId
    }

    /** Stops ONLY one specific running execution without interrupting other active runs. */
    fun stopRun(context: Context, runId: String) {
        val appCtx = context.applicationContext
        val entry = activeMap[runId] ?: return
        AppLogger.i("Exec", "Selective stop requested for '${entry.info.title}' (${runId.take(6)})")
        overlayManager?.dismissIfOwner(runId)
        entry.job.cancel()
        publishState(appCtx)
    }

    /** Stops all currently running executions of a specific scenario ID. */
    fun stopScenario(context: Context, scenarioId: String) {
        val matching = activeMap.values.filter { it.info.scenarioId == scenarioId }
        matching.forEach { stopRun(context, it.info.runId) }
    }

    /** Emergency Kill-Switch: stops ALL running actions, restores volume, cancels timers, triggers and BT session. */
    fun stopAll(
        context: Context,
        cancelAlarms: Boolean = true,
        stopTriggerMonitor: Boolean = true,
        disconnectBt: Boolean = true
    ) {
        val appCtx = context.applicationContext
        AppLogger.w(
            "KillSwitch",
            "EMERGENCY STOP ALL triggered (cancelAlarms=$cancelAlarms, stopTriggers=$stopTriggerMonitor, disconnectBt=$disconnectBt)"
        )

        val entries = activeMap.values.toList()
        activeMap.clear()
        entries.forEach { it.job.cancel() }

        hardware?.stopAll()
        overlayManager?.dismissAll()
        volumeGuard?.restoreAll()

        if (cancelAlarms) {
            ScenarioAlarmScheduler.cancelAll(appCtx)
        }
        if (stopTriggerMonitor) {
            TriggerMonitorService.stop(appCtx)
        }
        if (disconnectBt) {
            scope.launch(Dispatchers.IO) {
                BtSessionManager.disconnect(appCtx)
            }
        }

        releaseWakeLock()
        _activeRuns.value = emptyList()
        _isRunning.value = false
        ExecutionForegroundService.stop(appCtx)
    }

    private fun onRunFinished(appCtx: Context, runId: String, hadVolumeRestore: Boolean) {
        activeMap.remove(runId)
        overlayManager?.dismissIfOwner(runId)

        val remaining = activeMap.values.toList()
        if (remaining.isEmpty()) {
            if (hadVolumeRestore) {
                volumeGuard?.restoreAll()
            }
            releaseWakeLock()
            publishState(appCtx)
            ExecutionForegroundService.stop(appCtx)
        } else {
            publishState(appCtx)
            ExecutionForegroundService.startOrUpdate(appCtx)
        }
    }

    private fun publishState(appCtx: Context) {
        val list = activeMap.values
            .map { it.info }
            .sortedByDescending { it.startedAtMs }
        _activeRuns.value = list
        _isRunning.value = list.isNotEmpty()
        if (list.isNotEmpty()) {
            ExecutionForegroundService.updateNotificationIfRunning(appCtx)
        }
    }

    private suspend fun executeAction(
        appCtx: Context,
        runId: String,
        stepIndex: Int,
        totalSteps: Int,
        action: CueAction,
        restoreFlag: AtomicBoolean
    ) {
        AppLogger.i(
            "Exec",
            "Step $stepIndex/$totalSteps: ${action.type} (delay=${action.delayBeforeMs}ms, stream=${action.stream}, media=${action.mediaFileName ?: "-"}, dur=${action.durationMs}ms)"
        )

        if (action.delayBeforeMs > 0L) {
            delay(action.delayBeforeMs.coerceAtMost(3_600_000L))
        }

        when (action.type) {
            ActionType.DELAY -> {
                val ms = action.durationMs.coerceIn(50L, 3_600_000L)
                delay(ms)
            }

            ActionType.VOLUME -> {
                if (action.autoRestoreVolume) {
                    restoreFlag.set(true)
                }
                volumeGuard?.setVolumePercent(
                    stream = action.stream,
                    percent = action.levelPercent,
                    rememberForRestore = action.autoRestoreVolume
                )
            }

            ActionType.SOUND -> {
                val file = ScenarioRepository.resolveMediaFile(appCtx, action.mediaFileName)
                if (!action.mediaFileName.isNullOrBlank() && file == null) {
                    AppLogger.w("Audio", "Media file '${action.mediaFileName}' not found on disk, falling back to built-in sound.")
                }
                hardware?.runSound(
                    builtInSound = action.builtInSound,
                    mediaFile = file,
                    stream = action.stream,
                    loop = action.loop,
                    durationMs = action.durationMs,
                    fadeInMs = action.fadeInMs
                )
            }

            ActionType.TTS -> {
                hardware?.runTts(
                    text = action.text,
                    speechRate = action.speechRate,
                    pitch = action.pitch,
                    stream = action.stream
                )
            }

            ActionType.OVERLAY -> {
                val file = ScenarioRepository.resolveMediaFile(appCtx, action.mediaFileName)
                overlayManager?.showOverlay(
                    ownerRunId = runId,
                    action = action,
                    mediaFile = file
                )
            }

            ActionType.TORCH -> {
                hardware?.runTorch(
                    pattern = action.torchPattern,
                    strobeHz = action.strobeHz,
                    durationMs = action.durationMs
                )
            }

            ActionType.VIBRATE -> {
                hardware?.runVibrate(
                    preset = action.vibratePreset,
                    customTimings = action.customTimingsMs,
                    durationMs = action.durationMs
                )
            }

            ActionType.FAKE_NOTIFICATION -> {
                postFakeNotification(appCtx, action)
            }
        }
    }

    private fun postFakeNotification(appCtx: Context, action: CueAction) {
        if (!PermissionHelper.isPostNotificationsGranted(appCtx)) {
            AppLogger.w("FakeNotif", "Skipped fake notification: POST_NOTIFICATIONS not granted.")
            return
        }

        val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channelId = if (action.playNotificationSound) FAKE_CHANNEL_SOUND else FAKE_CHANNEL_SILENT

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (nm.getNotificationChannel(channelId) == null) {
                val importance = if (action.playNotificationSound) {
                    NotificationManager.IMPORTANCE_HIGH
                } else {
                    NotificationManager.IMPORTANCE_LOW
                }
                val ch = NotificationChannel(
                    channelId,
                    if (action.playNotificationSound) "CueSync Alerts" else "CueSync Silent Alerts",
                    importance
                )
                nm.createNotificationChannel(ch)
            }
        }

        val notif = NotificationCompat.Builder(appCtx, channelId)
            .setSmallIcon(R.drawable.ic_app_icon)
            .setContentTitle(action.title.ifBlank { "CueSync" })
            .setContentText(action.body.ifBlank { "Notification triggered" })
            .setStyle(NotificationCompat.BigTextStyle().bigText(action.body))
            .setAutoCancel(true)
            .setPriority(
                if (action.playNotificationSound) NotificationCompat.PRIORITY_HIGH
                else NotificationCompat.PRIORITY_LOW
            )
            .build()

        nm.notify(fakeNotifCounter.incrementAndGet(), notif)
        AppLogger.i("FakeNotif", "Posted notification: '${action.title}'")
    }

    private fun acquireWakeLock(appCtx: Context) {
        synchronized(lock) {
            if (wakeLock?.isHeld == true) return
            runCatching {
                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CueSync:ActionExec").apply {
                    setReferenceCounted(false)
                    acquire(5 * 60 * 1000L)
                }
            }
        }
    }

    private fun releaseWakeLock() {
        synchronized(lock) {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            }
            wakeLock = null
        }
    }
}
