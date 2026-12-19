package org.cuesync.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.cuesync.app.BuildConfig
import org.cuesync.app.core.AppLogger
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class RemoteVersionInfo(
    val versionCode: Int = 0,
    val versionName: String = "",
    val apkName: String = "CueSync-release.apk",
    val apkSize: Long = 0L,
    val sha256: String = "",
    val mandatory: Boolean = true
)

data class UpdateUiState(
    val requiredUpdate: RemoteVersionInfo? = null,
    val isDownloading: Boolean = false,
    val isInstallingRoot: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val awaitingUnknownSourcesPermission: Boolean = false,
    val statusMessage: String = "",
    val errorMessage: String = ""
)

object AppUpdateManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val checkClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val _uiState = MutableStateFlow(UpdateUiState())
    val uiState: StateFlow<UpdateUiState> = _uiState.asStateFlow()

    private val updateBusy = AtomicBoolean(false)

    @Volatile
    private var checkedThisLaunch = false

    @Volatile
    private var lastDownloadedApk: File? = null

    private var downloadJob: Job? = null

    /**
     * Checks GitHub Releases (latest/version.json) strictly ONCE per app launch.
     * If offline or unreachable, silently skips without blocking the app.
     */
    fun checkOnLaunch(context: Context) {
        if (checkedThisLaunch) return
        checkedThisLaunch = true

        val repo = BuildConfig.GITHUB_REPO.trim()
        if (repo.isBlank() || !repo.contains('/')) {
            AppLogger.i("Update", "Skipped update check: GITHUB_REPO not configured.")
            return
        }

        val appCtx = context.applicationContext
        cleanupPartialFiles(appCtx)

        scope.launch {
            val url = "https://github.com/$repo/releases/download/latest/version.json?t=${System.currentTimeMillis()}"
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Cache-Control", "no-cache")
                    .header("User-Agent", "CueSync/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()

                checkClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        AppLogger.i("Update", "Update check skipped (HTTP ${resp.code})")
                        return@launch
                    }
                    val body = resp.body?.string().orEmpty()
                    val remote = json.decodeFromString<RemoteVersionInfo>(body)
                    if (remote.versionCode > BuildConfig.VERSION_CODE && remote.mandatory) {
                        AppLogger.i(
                            "Update",
                            "Mandatory update found: #${remote.versionCode} (${remote.versionName}) > current #${BuildConfig.VERSION_CODE}"
                        )
                        // Keep cached verified APK if Android restarted the process after unknown-sources toggle
                        val cachedApk = File(File(appCtx.cacheDir, "updates"), "cuesync_update.apk")
                        if (cachedApk.exists() && verifySha256(cachedApk, remote.sha256)) {
                            lastDownloadedApk = cachedApk
                        }
                        _uiState.value = UpdateUiState(requiredUpdate = remote)
                    } else {
                        AppLogger.i("Update", "App is up to date (#${BuildConfig.VERSION_CODE})")
                        cleanupOldApks(appCtx)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // Offline, DNS error, timeout -> stay silent and allow normal app usage
                AppLogger.i("Update", "Update check skipped (offline/unreachable): ${t.message}")
            }
        }
    }

    /** Called when MainActivity finishes normally so the next app open checks again. */
    fun resetSessionCheck() {
        if (_uiState.value.requiredUpdate == null) {
            checkedThisLaunch = false
        }
    }

    /** If user just returned from Android "Install unknown apps" settings, continue install automatically. */
    fun onResumeCheckPendingInstall(context: Context) {
        val st = _uiState.value
        val apk = lastDownloadedApk
        if (!st.awaitingUnknownSourcesPermission || apk == null || !apk.exists()) return
        val appCtx = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || appCtx.packageManager.canRequestPackageInstalls()) {
            _uiState.update { it.copy(awaitingUnknownSourcesPermission = false, errorMessage = "") }
            launchStandardInstaller(appCtx, apk)
        }
    }

    fun startUpdate(context: Context, useRootSilentInstall: Boolean, isRu: Boolean) {
        val info = _uiState.value.requiredUpdate ?: return
        if (!updateBusy.compareAndSet(false, true)) return

        val repo = BuildConfig.GITHUB_REPO.trim()
        if (repo.isBlank()) {
            updateBusy.set(false)
            return
        }

        val safeApkName = info.apkName.substringAfterLast('/').trim()
        if (!safeApkName.endsWith(".apk", ignoreCase = true) ||
            !safeApkName.matches(Regex("^[A-Za-z0-9._-]+$"))
        ) {
            updateBusy.set(false)
            _uiState.update {
                it.copy(errorMessage = if (isRu) "Некорректное имя файла обновления" else "Invalid update filename")
            }
            return
        }

        val appCtx = context.applicationContext
        downloadJob = scope.launch {
            try {
                // Reuse already downloaded and verified APK if user tapped again
                val existing = lastDownloadedApk
                val apkFile = if (existing != null && existing.exists() && verifySha256(existing, info.sha256)) {
                    existing
                } else {
                    downloadApk(appCtx, repo, safeApkName, info, isRu) ?: return@launch
                }

                lastDownloadedApk = apkFile

                if (useRootSilentInstall) {
                    val rootOk = tryRootSilentInstall(appCtx, apkFile, isRu)
                    if (!rootOk) {
                        _uiState.update {
                            it.copy(
                                isInstallingRoot = false,
                                statusMessage = if (isRu) {
                                    "Root-установка не завершилась — открываем обычный установщик..."
                                } else {
                                    "Root install did not complete — opening standard installer..."
                                }
                            )
                        }
                        withContext(Dispatchers.Main) {
                            launchStandardInstaller(appCtx, apkFile)
                        }
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        launchStandardInstaller(appCtx, apkFile)
                    }
                }
            } finally {
                updateBusy.set(false)
            }
        }
    }

    private suspend fun downloadApk(
        appCtx: Context,
        repo: String,
        safeApkName: String,
        info: RemoteVersionInfo,
        isRu: Boolean
    ): File? {
        _uiState.update {
            it.copy(
                isDownloading = true,
                downloadProgress = 0f,
                downloadedBytes = 0L,
                totalBytes = info.apkSize,
                errorMessage = "",
                statusMessage = if (isRu) "Скачивание обновления..." else "Downloading update..."
            )
        }

        val dir = File(appCtx.cacheDir, "updates").apply { if (!exists()) mkdirs() }
        val partFile = File(dir, "cuesync_update.apk.part")
        val finalFile = File(dir, "cuesync_update.apk")
        val url = "https://github.com/$repo/releases/download/latest/$safeApkName?t=${System.currentTimeMillis()}"

        return try {
            val req = Request.Builder()
                .url(url)
                .header("Cache-Control", "no-cache")
                .header("User-Agent", "CueSync/${BuildConfig.VERSION_NAME}")
                .get()
                .build()

            downloadClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IllegalStateException("Empty body")
                val expectedLen = body.contentLength().takeIf { it > 0L } ?: info.apkSize
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                var lastEmitMs = 0L

                partFile.outputStream().use { out ->
                    body.byteStream().use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            digest.update(buf, 0, read)
                            downloaded += read

                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= 100L) {
                                lastEmitMs = now
                                val progress = if (expectedLen > 0L) {
                                    (downloaded.toFloat() / expectedLen.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                _uiState.update {
                                    it.copy(
                                        downloadProgress = progress,
                                        downloadedBytes = downloaded,
                                        totalBytes = expectedLen
                                    )
                                }
                            }
                        }
                    }
                }

                if (downloaded < 100_000L) {
                    partFile.delete()
                    throw IllegalStateException("APK file is incomplete")
                }

                val computedHex = digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
                if (info.sha256.isNotBlank() && !computedHex.equals(info.sha256.trim(), ignoreCase = true)) {
                    partFile.delete()
                    throw IllegalStateException(
                        if (isRu) "Ошибка проверки SHA-256. Попробуйте снова." else "SHA-256 verification failed. Try again."
                    )
                }

                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }

                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        downloadedBytes = downloaded,
                        totalBytes = downloaded,
                        statusMessage = if (isRu) "Файл проверен (SHA-256 OK)" else "APK verified (SHA-256 OK)"
                    )
                }
                finalFile
            }
        } catch (ce: CancellationException) {
            partFile.delete()
            _uiState.update { it.copy(isDownloading = false) }
            throw ce
        } catch (t: Throwable) {
            partFile.delete()
            AppLogger.e("Update", "APK download failed", t)
            _uiState.update {
                it.copy(
                    isDownloading = false,
                    statusMessage = "",
                    errorMessage = if (isRu) {
                        "Ошибка загрузки: ${t.message ?: "проверьте интернет"}"
                    } else {
                        "Download failed: ${t.message ?: "check internet"}"
                    }
                )
            }
            null
        }
    }

    private suspend fun tryRootSilentInstall(
        appCtx: Context,
        apkFile: File,
        isRu: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        _uiState.update {
            it.copy(
                isInstallingRoot = true,
                errorMessage = "",
                statusMessage = if (isRu) {
                    "Тихая установка через Root (приложение перезапустится само)..."
                } else {
                    "Installing silently via Root (app will relaunch automatically)..."
                }
            )
        }

        var copyProc: Process? = null
        try {
            copyProc = ProcessBuilder(
                "su",
                "-c",
                "cat > /data/local/tmp/cuesync_update.apk && chmod 644 /data/local/tmp/cuesync_update.apk"
            ).redirectErrorStream(true).start()

            val proc = copyProc
            // Drain stdout/stderr so su never blocks on full pipe buffer
            val drainJob = launch {
                runCatching { proc.inputStream.bufferedReader().readText() }
            }

            val copyFinished = withTimeoutOrNull(15_000L) {
                apkFile.inputStream().use { input ->
                    proc.outputStream.use { out ->
                        input.copyTo(out)
                    }
                }
                proc.waitFor(15, TimeUnit.SECONDS)
            } == true

            drainJob.cancel()
            if (!copyFinished || proc.exitValue() != 0) {
                runCatching { proc.destroyForcibly() }
                AppLogger.w("Update", "Root copy failed or timed out")
                return@withContext false
            }

            val pkg = appCtx.packageName
            val installCmd =
                "(sleep 1; if pm install -r /data/local/tmp/cuesync_update.apk; then " +
                    "rm -f /data/local/tmp/cuesync_update.apk; " +
                    "am start -n $pkg/.MainActivity; " +
                    "else rm -f /data/local/tmp/cuesync_update.apk; fi) </dev/null >/dev/null 2>&1 &"

            val execProc = ProcessBuilder("su", "-c", installCmd).redirectErrorStream(true).start()
            val execOk = execProc.waitFor(5, TimeUnit.SECONDS) && execProc.exitValue() == 0
            if (!execOk) {
                runCatching { execProc.destroyForcibly() }
                AppLogger.w("Update", "Root pm install trigger failed")
                return@withContext false
            }

            AppLogger.i("Update", "Triggered detached Root pm install.")
            // If pm install succeeds, Android terminates this process and relaunches the new version.
            // If we are still alive after 15s, pm install failed (e.g. signature mismatch / no space).
            delay(15_000L)
            AppLogger.w("Update", "Root silent install did not restart app within 15s; falling back.")
            false
        } catch (ce: CancellationException) {
            runCatching { copyProc?.destroyForcibly() }
            throw ce
        } catch (t: Throwable) {
            runCatching { copyProc?.destroyForcibly() }
            AppLogger.w("Update", "Root silent install failed: ${t.message}")
            false
        }
    }

    private fun launchStandardInstaller(appCtx: Context, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !appCtx.packageManager.canRequestPackageInstalls()
        ) {
            _uiState.update { it.copy(awaitingUnknownSourcesPermission = true) }
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appCtx.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { appCtx.startActivity(settingsIntent) }
            return
        }

        val uri = FileProvider.getUriForFile(
            appCtx,
            "${appCtx.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            appCtx.startActivity(installIntent)
        }.onFailure { err ->
            AppLogger.e("Update", "Failed to open APK installer", err)
            _uiState.update { it.copy(errorMessage = "Installer error: ${err.message}") }
        }
    }

    private fun verifySha256(file: File, expectedHex: String): Boolean {
        if (expectedHex.isBlank()) return true
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(16 * 1024)
            file.inputStream().use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    digest.update(buf, 0, read)
                }
            }
            val hex = digest.digest().joinToString("") { "%02x".format(Locale.US, it) }
            hex.equals(expectedHex.trim(), ignoreCase = true)
        }.getOrDefault(false)
    }

    private fun cleanupPartialFiles(appCtx: Context) {
        runCatching {
            val dir = File(appCtx.cacheDir, "updates")
            if (dir.exists()) {
                dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            }
        }
    }

    private fun cleanupOldApks(appCtx: Context) {
        runCatching {
            val dir = File(appCtx.cacheDir, "updates")
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }
}
