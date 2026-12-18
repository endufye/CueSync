package org.cuesync.app.engine

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs
import java.util.concurrent.TimeUnit

object PostActionRunner {
    private const val PREFS_NAME = "cuesync_prefs"
    private const val KEY_ALLOW_ROOT_POWER = "allow_root_power_actions"
    private const val ROOT_GRACE_DELAY_MS = 3000L

    private val _rootPowerAllowed = MutableStateFlow(false)
    val rootPowerAllowed: StateFlow<Boolean> = _rootPowerAllowed.asStateFlow()

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _rootPowerAllowed.value = sp.getBoolean(KEY_ALLOW_ROOT_POWER, false)
    }

    fun isRootPowerAllowed(context: Context): Boolean {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val allowed = sp.getBoolean(KEY_ALLOW_ROOT_POWER, false)
        _rootPowerAllowed.value = allowed
        return allowed
    }

    fun setRootPowerAllowed(context: Context, allowed: Boolean) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putBoolean(KEY_ALLOW_ROOT_POWER, allowed).commit()
        _rootPowerAllowed.value = allowed
        AppLogger.i("PostAction", "Local opt-in for Root power actions set to: $allowed")
    }

    suspend fun checkRootAccess(): Boolean = withContext(Dispatchers.IO) {
        try {
            val process = ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                AppLogger.w("Root", "Root check timed out after 5s.")
                return@withContext false
            }
            val out = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val ok = process.exitValue() == 0 && out.contains("uid=0")
            AppLogger.i("Root", "Root check result: ok=$ok (exit=${process.exitValue()}, out='${out.take(60)}')")
            ok
        } catch (t: Throwable) {
            AppLogger.w("Root", "Root binary 'su' unavailable: ${t.message}")
            false
        }
    }

    suspend fun execute(
        context: Context,
        runId: String,
        postAction: PostScenarioAction,
        durationMs: Long,
        overlayManager: OverlayManager
    ) {
        val appCtx = context.applicationContext
        val isRu = AppPrefs.getSavedLanguage(appCtx) == AppPrefs.LANG_RU

        when (postAction) {
            PostScenarioAction.NONE -> return

            PostScenarioAction.GO_HOME -> {
                AppLogger.i("PostAction", "Minimizing to Home screen.")
                withContext(Dispatchers.Main) {
                    runCatching {
                        val home = Intent(Intent.ACTION_MAIN).apply {
                            addCategory(Intent.CATEGORY_HOME)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        appCtx.startActivity(home)
                    }.onFailure { err ->
                        AppLogger.w("PostAction", "GO_HOME failed: ${err.message}")
                    }
                }
            }

            PostScenarioAction.FAKE_SHUTDOWN -> {
                AppLogger.i("PostAction", "Running FAKE_SHUTDOWN overlay (${durationMs}ms).")
                overlayManager.showOverlay(
                    ownerRunId = runId,
                    action = CueAction(
                        type = ActionType.OVERLAY,
                        overlayMode = OverlayMode.PRANK_UPDATE,
                        title = if (isRu) "Выключение..." else "Shutting down...",
                        body = " ",
                        brightnessPercent = 30,
                        durationMs = 1800L,
                        closeOnDoubleTap = true
                    ),
                    mediaFile = null
                )
                overlayManager.showOverlay(
                    ownerRunId = runId,
                    action = CueAction(
                        type = ActionType.OVERLAY,
                        overlayMode = OverlayMode.TEXT,
                        title = " ",
                        body = "",
                        bgColorHex = "#000000",
                        textColorHex = "#000000",
                        brightnessPercent = 1,
                        durationMs = durationMs.coerceIn(2000L, 300_000L),
                        closeOnDoubleTap = true
                    ),
                    mediaFile = null
                )
            }

            PostScenarioAction.FAKE_REBOOT -> {
                AppLogger.i("PostAction", "Running FAKE_REBOOT overlay (${durationMs}ms).")
                overlayManager.showOverlay(
                    ownerRunId = runId,
                    action = CueAction(
                        type = ActionType.OVERLAY,
                        overlayMode = OverlayMode.PRANK_UPDATE,
                        title = if (isRu) "Перезагрузка..." else "Restarting...",
                        body = " ",
                        brightnessPercent = 35,
                        durationMs = 1800L,
                        closeOnDoubleTap = true
                    ),
                    mediaFile = null
                )
                overlayManager.showOverlay(
                    ownerRunId = runId,
                    action = CueAction(
                        type = ActionType.OVERLAY,
                        overlayMode = OverlayMode.TEXT,
                        title = " ",
                        body = "",
                        bgColorHex = "#000000",
                        textColorHex = "#000000",
                        brightnessPercent = 1,
                        durationMs = 2200L,
                        closeOnDoubleTap = true
                    ),
                    mediaFile = null
                )
                overlayManager.showOverlay(
                    ownerRunId = runId,
                    action = CueAction(
                        type = ActionType.OVERLAY,
                        overlayMode = OverlayMode.PRANK_UPDATE,
                        title = "Android",
                        body = if (isRu) "Запуск системы..." else "Starting Android...",
                        brightnessPercent = 55,
                        durationMs = durationMs.coerceIn(2000L, 120_000L),
                        closeOnDoubleTap = true
                    ),
                    mediaFile = null
                )
            }

            PostScenarioAction.ROOT_SHUTDOWN,
            PostScenarioAction.ROOT_REBOOT -> {
                val isReboot = postAction == PostScenarioAction.ROOT_REBOOT
                if (!isRootPowerAllowed(appCtx)) {
                    AppLogger.w(
                        "PostAction",
                        "Skipped $postAction: Root power opt-in is OFF on this device. Enable it in Scenario Editor first."
                    )
                    return
                }

                AppLogger.w(
                    "PostAction",
                    "Executing $postAction in${ROOT_GRACE_DELAY_MS / 1000}s (tap STOP ALL to abort)..."
                )
                try {
                    delay(ROOT_GRACE_DELAY_MS)
                } catch (ce: CancellationException) {
                    AppLogger.i("PostAction", "$postAction aborted before execution.")
                    throw ce
                }

                execRootPowerCommand(reboot = isReboot)
            }
        }
    }

    private suspend fun execRootPowerCommand(reboot: Boolean) = withContext(Dispatchers.IO) {
        // Prefer graceful Android framework shutdown/reboot so filesystems flush cleanly
        val cmd = if (reboot) {
            "svc power reboot || setprop sys.powerctl reboot || reboot"
        } else {
            "svc power shutdown || setprop sys.powerctl shutdown || reboot -p"
        }

        try {
            AppLogger.w("Root", "Invoking su command: $cmd")
            val process = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(8, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                AppLogger.w("Root", "Power command timed out (root prompt may be waiting for user approval).")
                return@withContext
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val exit = process.exitValue()
            if (exit == 0) {
                AppLogger.i("Root", "Power command accepted by su (exit=0).")
            } else {
                AppLogger.e("Root", "Power command failed (exit=$exit):${output.take(160)}")
            }
        } catch (t: Throwable) {
            AppLogger.e("Root", "Failed to run su power command (device not rooted?)", t)
        }
    }
}
