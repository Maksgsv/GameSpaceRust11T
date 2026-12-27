package com.agate.gamebooster.crosshair

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.agate.gamebooster.mapping.TouchOverlayManager
import com.agate.gamebooster.mapping.UinputTouchInjector

/**
 * Pure, testable specification of the [WindowManager.LayoutParams] used for the crosshair window.
 */
internal data class OverlayWindowSpec(
    val widthPx: Int,
    val heightPx: Int,
    val windowType: Int,
    val flags: Int,
    val format: Int,
    val gravity: Int,
    val offsetXPx: Int,
    val offsetYPx: Int,
    val alpha: Float,
    val cutoutMode: Int
)

/**
 * Manages the hardware-accelerated, zero-touch-interference in-game Crosshair overlay window.
 *
 * Guarantees:
 * - Never intercepts focus or touch events (`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE`).
 * - Respects Android 12+ (`API 31+`) `InputManager.maximumObscuringOpacityForTouch` so touches
 *   directly over the center crosshair always pass through to the game without being dropped.
 * - Uses a compact square window tightly fitted around the reticle (`sizeDp + padding`) for
 *   near-zero SurfaceFlinger overdraw.
 * - Updates live in-place without flicker when adjusting style, color, size, thickness, opacity,
 *   or offset, and re-centers cleanly across screen rotations.
 */
class CrosshairOverlayManager(context: Context) {

    companion object {
        private const val TAG = "CrosshairOverlayManager"
        private const val WINDOW_TITLE = "AgateCrosshairOverlay"
        internal const val DEFAULT_ANDROID_12_MAX_TOUCH_OPACITY: Float = 0.80f

        internal const val OVERLAY_WINDOW_FLAGS: Int =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

        internal fun resolveWindowAlpha(
            requestedOpacity: Float,
            maxSafeTouchOpacity: Float
        ): Float {
            val safeOpacity = if (requestedOpacity.isFinite()) {
                requestedOpacity.coerceIn(CrosshairConfig.MIN_OPACITY, CrosshairConfig.MAX_OPACITY)
            } else {
                CrosshairConfig.DEFAULT_OPACITY
            }
            val safeCeiling = if (maxSafeTouchOpacity.isFinite()) {
                maxSafeTouchOpacity.coerceIn(CrosshairConfig.MIN_OPACITY, CrosshairConfig.MAX_OPACITY)
            } else {
                DEFAULT_ANDROID_12_MAX_TOUCH_OPACITY
            }
            return safeOpacity.coerceAtMost(safeCeiling)
        }

        internal fun computeOverlayWindowSpec(
            config: CrosshairConfig,
            density: Float,
            maxSafeTouchOpacity: Float = 1.0f
        ): OverlayWindowSpec {
            val norm = config.normalized()
            val windowSizePx = CrosshairGeometry.computeOverlayWindowSizePx(norm, density)
            val offsetXPx = CrosshairGeometry.computeOffsetPx(norm.offsetXDp, density)
            val offsetYPx = CrosshairGeometry.computeOffsetPx(norm.offsetYDp, density)
            val windowAlpha = resolveWindowAlpha(norm.opacity, maxSafeTouchOpacity)
            return OverlayWindowSpec(
                widthPx = windowSizePx,
                heightPx = windowSizePx,
                windowType = TouchOverlayManager.resolveOverlayWindowType(),
                flags = OVERLAY_WINDOW_FLAGS,
                format = PixelFormat.TRANSLUCENT,
                gravity = Gravity.CENTER,
                offsetXPx = offsetXPx,
                offsetYPx = offsetYPx,
                alpha = windowAlpha,
                cutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            )
        }

        private fun createLayoutParams(spec: OverlayWindowSpec): WindowManager.LayoutParams {
            return WindowManager.LayoutParams(
                spec.widthPx,
                spec.heightPx,
                spec.windowType,
                spec.flags,
                spec.format
            ).apply {
                gravity = spec.gravity
                x = spec.offsetXPx
                y = spec.offsetYPx
                alpha = spec.alpha
                layoutInDisplayCutoutMode = spec.cutoutMode
                title = WINDOW_TITLE
            }
        }

        private fun applySpecToLayoutParams(
            spec: OverlayWindowSpec,
            params: WindowManager.LayoutParams
        ): Boolean {
            val changed = params.width != spec.widthPx ||
                params.height != spec.heightPx ||
                params.type != spec.windowType ||
                params.flags != spec.flags ||
                params.format != spec.format ||
                params.gravity != spec.gravity ||
                params.x != spec.offsetXPx ||
                params.y != spec.offsetYPx ||
                params.alpha != spec.alpha ||
                params.layoutInDisplayCutoutMode != spec.cutoutMode

            if (changed) {
                params.width = spec.widthPx
                params.height = spec.heightPx
                params.type = spec.windowType
                params.flags = spec.flags
                params.format = spec.format
                params.gravity = spec.gravity
                params.x = spec.offsetXPx
                params.y = spec.offsetYPx
                params.alpha = spec.alpha
                params.layoutInDisplayCutoutMode = spec.cutoutMode
            }
            return changed
        }
    }

    private val appContext: Context = context.applicationContext ?: context
    private val resolvedWindowPair = UinputTouchInjector.resolveWindowManager(appContext)
    private val uiContext: Context = resolvedWindowPair.first
    private val windowManager: WindowManager = resolvedWindowPair.second
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var currentConfig: CrosshairConfig = CrosshairConfig()

    @Volatile
    private var showing: Boolean = false

    @Volatile
    private var isDestroyed: Boolean = false

    private var overlayView: CrosshairOverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    private val configChangedRunnable = Runnable {
        if (!isDestroyed) {
            applyCurrentConfigOnMain(forceLayoutUpdate = true)
        }
    }

    /**
     * Updates the crosshair configuration live:
     * - Attaches the overlay window when `config.enabled` is true.
     * - Removes the overlay window cleanly when `config.enabled` is false.
     * - Updates layout bounds/offsets/opacity and invalidates in-place with zero flicker
     *   when the overlay is already attached.
     */
    fun updateConfig(config: CrosshairConfig) {
        if (isDestroyed) return
        currentConfig = config.normalized()
        runOnMain {
            if (!isDestroyed) {
                applyCurrentConfigOnMain(forceLayoutUpdate = false)
            }
        }
    }

    fun isShowing(): Boolean = !isDestroyed && showing && overlayView != null

    /**
     * Re-applies centered layout, display density, and pixel offsets after orientation or
     * display configuration changes.
     */
    fun onConfigurationChanged() {
        if (isDestroyed) return
        mainHandler.removeCallbacks(configChangedRunnable)
        mainHandler.post(configChangedRunnable)
    }

    /**
     * Cleanly detaches the overlay window and releases all pending callbacks.
     */
    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        showing = false
        mainHandler.removeCallbacksAndMessages(null)
        runOnMain {
            detachOverlayOnMain()
        }
    }

    private inline fun runOnMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post { block() }
        }
    }

    private fun resolveDensity(): Float {
        val d = uiContext.resources.displayMetrics.density
        return CrosshairGeometry.sanitizeDensity(d)
    }

    private fun resolveMaxSafeTouchOpacity(): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 1.0f
        return try {
            val inputManager = appContext.getSystemService(InputManager::class.java)
            val maxOpacity = inputManager?.maximumObscuringOpacityForTouch
            if (maxOpacity != null && maxOpacity.isFinite() && maxOpacity > 0f) {
                maxOpacity.coerceIn(CrosshairConfig.MIN_OPACITY, CrosshairConfig.MAX_OPACITY)
            } else {
                DEFAULT_ANDROID_12_MAX_TOUCH_OPACITY
            }
        } catch (_: Exception) {
            DEFAULT_ANDROID_12_MAX_TOUCH_OPACITY
        }
    }

    private fun applyCurrentConfigOnMain(forceLayoutUpdate: Boolean) {
        val target = currentConfig
        if (!target.enabled) {
            detachOverlayOnMain()
            return
        }

        val density = resolveDensity()
        val spec = computeOverlayWindowSpec(
            config = target,
            density = density,
            maxSafeTouchOpacity = resolveMaxSafeTouchOpacity()
        )
        // WindowManager.LayoutParams.alpha applies opacity cleanly at hardware-compositor level,
        // avoiding dark-outline bleed-through on semi-transparent foreground strokes.
        val drawConfig = target.copy(opacity = 1.0f)

        val existingView = overlayView
        val existingParams = overlayParams
        if (existingView != null && existingParams != null) {
            existingView.updateRenderState(drawConfig, density, spec.widthPx)
            val layoutChanged = applySpecToLayoutParams(spec, existingParams)
            if (layoutChanged || forceLayoutUpdate) {
                try {
                    windowManager.updateViewLayout(existingView, existingParams)
                } catch (_: IllegalArgumentException) {
                    // View was detached externally; fall back to clean re-attach.
                    detachOverlayOnMain()
                    attachOverlayOnMain(drawConfig, density, spec)
                    return
                } catch (e: Exception) {
                    Log.w(TAG, "Failed updating crosshair overlay layout: ${e.message}")
                }
            }
            existingView.invalidate()
            showing = true
            return
        }

        attachOverlayOnMain(drawConfig, density, spec)
    }

    private fun attachOverlayOnMain(
        drawConfig: CrosshairConfig,
        density: Float,
        spec: OverlayWindowSpec
    ) {
        if (!Settings.canDrawOverlays(appContext)) {
            Log.w(TAG, "Overlay permission missing; skipping crosshair attach")
            showing = false
            return
        }

        val params = createLayoutParams(spec)
        val view = CrosshairOverlayView(uiContext).apply {
            updateRenderState(drawConfig, density, spec.widthPx)
        }

        try {
            windowManager.addView(view, params)
            overlayView = view
            overlayParams = params
            showing = true
        } catch (e: Exception) {
            Log.e(TAG, "Failed attaching crosshair overlay window: ${e.message}")
            overlayView = null
            overlayParams = null
            showing = false
        }
    }

    private fun detachOverlayOnMain() {
        val view = overlayView
        overlayView = null
        overlayParams = null
        showing = false
        if (view != null) {
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: IllegalArgumentException) {
                // Already removed from WindowManager.
            } catch (e: Exception) {
                Log.w(TAG, "Failed removing crosshair overlay window: ${e.message}")
            }
        }
    }

    private class CrosshairOverlayView(context: Context) : View(context) {
        private val paintCache = CrosshairPaintCache()
        private var renderConfig: CrosshairConfig = CrosshairConfig()
        private var renderDensity: Float = 1f
        private var expectedSizePx: Int = CrosshairGeometry.MIN_WINDOW_SIZE_PX

        init {
            isClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            isLongClickable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setWillNotDraw(false)
        }

        fun updateRenderState(config: CrosshairConfig, density: Float, windowSizePx: Int) {
            renderConfig = config
            renderDensity = density
            expectedSizePx = windowSizePx
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(
                resolveSize(expectedSizePx, widthMeasureSpec),
                resolveSize(expectedSizePx, heightMeasureSpec)
            )
        }

        override fun dispatchTouchEvent(event: MotionEvent?): Boolean = false

        override fun onTouchEvent(event: MotionEvent?): Boolean = false

        override fun onDraw(canvas: Canvas) {
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            drawCrosshairOnCanvas(
                canvas = canvas,
                centerX = w * 0.5f,
                centerY = h * 0.5f,
                density = renderDensity,
                config = renderConfig,
                paints = paintCache
            )
        }
    }
}
