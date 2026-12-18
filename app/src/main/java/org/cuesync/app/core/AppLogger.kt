package org.cuesync.app.core

import android.content.Context
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.cuesync.app.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object AppLogger {
    private const val MAX_LOG_BYTES = 150_000L
    private const val MAX_MEMORY_LINES = 400

    private val lock = Any()
    private val crashHandlerInstalled = AtomicBoolean(false)
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    private var logFile: File? = null
    private var crashFile: File? = null

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val _crashes = MutableStateFlow<List<String>>(emptyList())
    val crashes: StateFlow<List<String>> = _crashes.asStateFlow()

    private val _lastCrashTime = MutableStateFlow<String?>(null)
    val lastCrashTime: StateFlow<String?> = _lastCrashTime.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            val dir = File(context.applicationContext.filesDir, "logs")
            if (!dir.exists()) dir.mkdirs()

            logFile = File(dir, "cuesync.log")
            crashFile = File(dir, "crashes.log")

            _logs.value = readTailLines(logFile)
            _crashes.value = readTailLines(crashFile)
            _lastCrashTime.value = extractLastCrashTimestamp(_crashes.value)
        }

        installCrashHandler()
    }

    private fun installCrashHandler() {
        if (!crashHandlerInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                recordCrash(thread.name, throwable)
            } catch (_: Throwable) {
                // Never hide the original crash
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    fun i(tag: String, message: String) = append("I", tag, message, null)
    fun w(tag: String, message: String) = append("W", tag, message, null)
    fun e(tag: String, message: String, throwable: Throwable? = null) =
        append("E", tag, message, throwable)

    private fun append(level: String, tag: String, message: String, throwable: Throwable?) {
        val timestamp = synchronized(lock) { timeFormat.format(Date()) }
        val baseLine = "$timestamp [$level/$tag] $message"
        val fullEntry = if (throwable != null) {
            "$baseLine\n${Log.getStackTraceString(throwable).trimEnd()}"
        } else {
            baseLine
        }

        when (level) {
            "E" -> Log.e("CueSync/$tag", message, throwable)
            "W" -> Log.w("CueSync/$tag", message, throwable)
            else -> Log.i("CueSync/$tag", message)
        }

        synchronized(lock) {
            writeLine(logFile, fullEntry)
            val updated = (_logs.value + fullEntry.lines()).takeLast(MAX_MEMORY_LINES)
            _logs.value = updated
        }
    }

    private fun recordCrash(threadName: String, throwable: Throwable) {
        val timestamp = synchronized(lock) { timeFormat.format(Date()) }
        val stack = Log.getStackTraceString(throwable).trimEnd()
        val entry = buildString {
            appendLine("=== CRASH @ $timestamp ===")
            appendLine("Thread: $threadName")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine(stack)
            appendLine("=========================")
        }.trimEnd()

        synchronized(lock) {
            writeLine(crashFile, entry)
            writeLine(logFile, "$timestamp [CRASH/$threadName] ${throwable::class.java.simpleName}: ${throwable.message}")
            _crashes.value = (_crashes.value + entry.lines()).takeLast(MAX_MEMORY_LINES)
            _logs.value = (_logs.value + "$timestamp [CRASH/$threadName] ${throwable.message}").takeLast(MAX_MEMORY_LINES)
            _lastCrashTime.value = timestamp
        }
    }

    fun exportAllText(): String = synchronized(lock) {
        buildString {
            appendLine("CueSync Diagnostic Report")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Package: ${BuildConfig.APPLICATION_ID}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine()
            appendLine("--- CRASHES ---")
            val crashText = crashFile?.takeIf { it.exists() }?.readText().orEmpty().trim()
            appendLine(crashText.ifEmpty { "(none)" })
            appendLine()
            appendLine("--- RECENT LOGS ---")
            val logText = logFile?.takeIf { it.exists() }?.readText().orEmpty().trim()
            appendLine(logText.ifEmpty { "(none)" })
        }
    }

    fun clearAll() {
        synchronized(lock) {
            runCatching { logFile?.writeText("") }
            runCatching { crashFile?.writeText("") }
            _logs.value = emptyList()
            _crashes.value = emptyList()
            _lastCrashTime.value = null
        }
    }

    private fun writeLine(file: File?, content: String) {
        if (file == null) return
        runCatching {
            file.appendText("$content\n")
            if (file.length() > MAX_LOG_BYTES) {
                val lines = file.readLines()
                val kept = lines.takeLast(lines.size / 2)
                file.writeText(kept.joinToString("\n") + "\n")
            }
        }
    }

    private fun readTailLines(file: File?): List<String> {
        if (file == null || !file.exists()) return emptyList()
        return runCatching { file.readLines().takeLast(MAX_MEMORY_LINES) }
            .getOrDefault(emptyList())
    }

    private fun extractLastCrashTimestamp(lines: List<String>): String? {
        val marker = "=== CRASH @ "
        return lines.lastOrNull { it.startsWith(marker) }
            ?.removePrefix(marker)
            ?.removeSuffix(" ===")
            ?.trim()
    }
}
