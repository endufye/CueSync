package org.cuesync.app.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.cuesync.app.core.AppLogger
import org.cuesync.app.core.AppPrefs
import java.io.File

class OverlayManager(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager =
        appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val lock = Any()
    private var currentView: View? = null
    private var currentOwnerRunId: String? = null
    private var currentAnimatedDrawable: Drawable? = null
    private var currentDismissSignal: CompletableDeferred<Unit>? = null

    suspend fun showOverlay(
        ownerRunId: String,
        action: CueAction,
        mediaFile: File?
    ) {
        if (!Settings.canDrawOverlays(appContext)) {
            AppLogger.w("Overlay", "Overlay skipped: SYSTEM_ALERT_WINDOW permission not granted.")
            return
        }

        // Decode & downsample image/GIF off the main thread to avoid ANR and OOM
        val preloadedDrawable = if (
            action.overlayMode == OverlayMode.IMAGE &&
            mediaFile != null &&
            mediaFile.exists()
        ) {
            decodeDrawableSafely(mediaFile)
        } else {
            null
        }

        wakeScreenBriefly()

        val dismissSignal = CompletableDeferred<Unit>()
        val callerContext = currentCoroutineContext()

        try {
            val shown = withContext(Dispatchers.Main) {
                if (!callerContext.isActive) {
                    false
                } else {
                    attachOverlayView(ownerRunId, action, preloadedDrawable, dismissSignal)
                }
            }
            if (!shown) return

            val totalMs = action.durationMs.coerceIn(500L, 300_000L)
            val endTime = System.currentTimeMillis() + totalMs

            while (currentCoroutineContext().isActive &&
                !dismissSignal.isCompleted &&
                System.currentTimeMillis() < endTime
            ) {
                delay(80L)
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            dismissIfOwner(ownerRunId)
        }
    }

    fun dismissIfOwner(ownerRunId: String) {
        mainHandler.post {
            synchronized(lock) {
                if (currentOwnerRunId == ownerRunId) {
                    detachLocked()
                }
            }
        }
    }

    fun dismissAll() {
        mainHandler.post {
            synchronized(lock) {
                detachLocked()
            }
        }
    }

    private suspend fun decodeDrawableSafely(file: File): Drawable? = withContext(Dispatchers.IO) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                    val w = info.size.width
                    val h = info.size.height
                    val longest = maxOf(w, h)
                    if (longest > MAX_IMAGE_DIM_PX) {
                        val scale = MAX_IMAGE_DIM_PX.toFloat() / longest.toFloat()
                        decoder.setTargetSize(
                            (w * scale).toInt().coerceAtLeast(1),
                            (h * scale).toInt().coerceAtLeast(1)
                        )
                    }
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sampleSize = 1
                val longest = maxOf(bounds.outWidth, bounds.outHeight)
                while (longest / sampleSize > MAX_IMAGE_DIM_PX) {
                    sampleSize *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return@withContext null
                BitmapDrawable(appContext.resources, bmp)
            }
        } catch (t: Throwable) {
            AppLogger.e("Overlay", "Failed to decode image/GIF '${file.name}'", t)
            null
        }
    }

    private fun attachOverlayView(
        ownerRunId: String,
        action: CueAction,
        preloadedDrawable: Drawable?,
        dismissSignal: CompletableDeferred<Unit>
    ): Boolean {
        synchronized(lock) {
            detachLocked()

            val isRu = AppPrefs.getSavedLanguage(appContext) == AppPrefs.LANG_RU
            val density = appContext.resources.displayMetrics.density
            fun dp(v: Int): Int = (v * density).toInt()

            val bgColor = parseColorSafe(action.bgColorHex, Color.parseColor("#070A12"))
            val fgColor = parseColorSafe(action.textColorHex, Color.parseColor("#00F0FF"))

            val root = FrameLayout(appContext).apply {
                setBackgroundColor(
                    when (action.overlayMode) {
                        OverlayMode.PRANK_UPDATE -> Color.parseColor("#0B1020")
                        OverlayMode.PRANK_LOW_BATTERY -> Color.parseColor("#14060A")
                        else -> bgColor
                    }
                )
                isClickable = true
                isFocusable = true
            }

            var lastTapMs = 0L
            root.setOnClickListener {
                if (!action.closeOnDoubleTap) return@setOnClickListener
                val now = System.currentTimeMillis()
                if (now - lastTapMs <= 380L) {
                    dismissSignal.complete(Unit)
                    dismissIfOwner(ownerRunId)
                } else {
                    lastTapMs = now
                }
            }

            val contentView: View = when (action.overlayMode) {
                OverlayMode.IMAGE -> buildImageContent(action, preloadedDrawable, fgColor, dp(24))
                OverlayMode.PRANK_UPDATE -> buildPrankUpdateContent(action, isRu, dp(24))
                OverlayMode.PRANK_LOW_BATTERY -> buildPrankBatteryContent(action, isRu, dp(24))
                OverlayMode.TEXT -> buildTextContent(action, fgColor, dp(28))
            }

            root.addView(
                contentView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )

            // Always-accessible close button (safety guarantee)
            val closeBtn = TextView(appContext).apply {
                text = "✕"
                setTextColor(Color.WHITE)
                textSize = 18f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.argb(140, 20, 28, 48))
                    setStroke(dp(1), Color.argb(160, 255, 255, 255))
                }
                setOnClickListener {
                    dismissSignal.complete(Unit)
                    dismissIfOwner(ownerRunId)
                }
            }
            val closeParams = FrameLayout.LayoutParams(dp(42), dp(42)).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = dp(42)
                marginEnd = dp(18)
            }
            root.addView(closeBtn, closeParams)

            if (action.closeOnDoubleTap) {
                val hint = TextView(appContext).apply {
                    text = if (isRu) "Двойной тап или ✕ чтобы закрыть" else "Double-tap or ✕ to close"
                    setTextColor(Color.argb(145, 234, 242, 255))
                    textSize = 12f
                    gravity = Gravity.CENTER
                }
                val hintParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(28)
                }
                root.addView(hint, hintParams)
            }

            @Suppress("DEPRECATION")
            val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                screenBrightness = if (action.brightnessPercent in 0..100) {
                    (action.brightnessPercent / 100f).coerceAtLeast(0.01f)
                } else {
                    WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }

            return try {
                windowManager.addView(root, params)
                currentView = root
                currentOwnerRunId = ownerRunId
                currentDismissSignal = dismissSignal
                AppLogger.i(
                    "Overlay",
                    "Shown ${action.overlayMode} overlay (brightness=${action.brightnessPercent} pct, ${action.durationMs}ms)"
                )
                true
            } catch (t: Throwable) {
                stopAnimatedDrawableLocked()
                AppLogger.e("Overlay", "Failed to add overlay window", t)
                false
            }
        }
    }

    private fun buildTextContent(action: CueAction, fgColor: Int, padPx: Int): View {
        return LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(padPx, padPx, padPx, padPx)

            addView(TextView(appContext).apply {
                text = action.title.ifBlank { "CUESYNC" }
                setTextColor(fgColor)
                textSize = 34f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            })

            if (action.body.isNotBlank()) {
                addView(TextView(appContext).apply {
                    text = action.body
                    setTextColor(Color.parseColor("#EAF2FF"))
                    textSize = 19f
                    gravity = Gravity.CENTER
                    setPadding(0, padPx / 2, 0, 0)
                })
            }
        }
    }

    private fun buildImageContent(
        action: CueAction,
        preloadedDrawable: Drawable?,
        fgColor: Int,
        padPx: Int
    ): View {
        if (preloadedDrawable == null) {
            return buildTextContent(action, fgColor, padPx)
        }

        val container = FrameLayout(appContext)
        val imageView = ImageView(appContext).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(preloadedDrawable)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && preloadedDrawable is AnimatedImageDrawable) {
            preloadedDrawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            preloadedDrawable.start()
            currentAnimatedDrawable = preloadedDrawable
        }

        container.addView(
            imageView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        if (action.title.isNotBlank()) {
            val caption = TextView(appContext).apply {
                text = action.title
                setTextColor(fgColor)
                textSize = 24f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setBackgroundColor(Color.argb(145, 7, 10, 18))
                setPadding(padPx, padPx / 2, padPx, padPx / 2)
            }
            val captionParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM
                bottomMargin = padPx * 3
            }
            container.addView(caption, captionParams)
        }
        return container
    }

    private fun buildPrankUpdateContent(action: CueAction, isRu: Boolean, padPx: Int): View {
        return LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(padPx, padPx, padPx, padPx)

            addView(ProgressBar(appContext).apply {
                isIndeterminate = true
            })

            addView(TextView(appContext).apply {
                text = action.title.ifBlank {
                    if (isRu) "Обновление системы" else "System Update"
                }
                setTextColor(Color.WHITE)
                textSize = 26f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, padPx, 0, padPx / 3)
            })

            addView(TextView(appContext).apply {
                text = action.body.ifBlank {
                    if (isRu) "Установка компонентов... Не выключайте устройство (87%)"
                    else "Installing components... Do not turn off device (87%)"
                }
                setTextColor(Color.parseColor("#9FB2D6"))
                textSize = 15f
                gravity = Gravity.CENTER
            })
        }
    }

    private fun buildPrankBatteryContent(action: CueAction, isRu: Boolean, padPx: Int): View {
        return LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(padPx, padPx, padPx, padPx)

            addView(TextView(appContext).apply {
                text = "1%"
                setTextColor(Color.parseColor("#FF3B6B"))
                textSize = 68f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
            })

            addView(TextView(appContext).apply {
                text = action.title.ifBlank {
                    if (isRu) "Критический заряд батареи" else "Critical Battery Level"
                }
                setTextColor(Color.WHITE)
                textSize = 24f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(0, padPx / 2, 0, padPx / 3)
            })

            addView(TextView(appContext).apply {
                text = action.body.ifBlank {
                    if (isRu) "Устройство выключится через 5 секунд."
                    else "Device will power off in 5 seconds."
                }
                setTextColor(Color.parseColor("#FFB3C1"))
                textSize = 16f
                gravity = Gravity.CENTER
            })
        }
    }

    private fun stopAnimatedDrawableLocked() {
        val anim = currentAnimatedDrawable
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && anim is AnimatedImageDrawable) {
            runCatching { anim.stop() }
        }
        currentAnimatedDrawable = null
    }

    private fun detachLocked() {
        stopAnimatedDrawableLocked()
        currentDismissSignal?.complete(Unit)
        currentDismissSignal = null
        currentView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        currentView = null
        currentOwnerRunId = null
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun wakeScreenBriefly() {
        runCatching {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (!pm.isInteractive) {
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        PowerManager.ON_AFTER_RELEASE,
                    "CueSync:OverlayWake"
                )
                wl.acquire(2500L)
            }
        }
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return runCatching { Color.parseColor(hex.trim()) }.getOrDefault(fallback)
    }

    companion object {
        private const val MAX_IMAGE_DIM_PX = 1920
    }
}
