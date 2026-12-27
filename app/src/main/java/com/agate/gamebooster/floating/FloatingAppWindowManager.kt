package com.agate.gamebooster.floating

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.graphics.drawable.Drawable
import android.hardware.display.VirtualDisplay
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import com.agate.gamebooster.mapping.TouchOverlayManager
import com.agate.gamebooster.mapping.UinputTouchInjector
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.service.LiveLogger
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Mi-Freeform-style Custom VirtualDisplay Floating Window manager.
 *
 * Launches apps onto a crisp, dedicated [VirtualDisplay] hosted inside a Material 3 dark overlay
 * window (`FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL`) so the game running underneath never pauses
 * or loses touch input. Uses [RootVirtualDisplayInputDaemon] for low-latency touch & Back key
 * injection and falls back cleanly to native freeform if VirtualDisplay creation or launch fails.
 */
class FloatingAppWindowManager(context: Context) {

    companion object {
        private const val TAG = "FloatingAppWindowMgr"
        private const val LOADING_FADE_DURATION_MS = 160L
        private const val LOADING_SAFETY_TIMEOUT_MS = 750L
    }

    private val appContext: Context = context.applicationContext ?: context
    private val resolvedWindowPair = UinputTouchInjector.resolveWindowManager(appContext)
    private val uiContext: Context = resolvedWindowPair.first
    private val windowManager: WindowManager = resolvedWindowPair.second
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bridge = RootVirtualDisplayBridge(appContext)
    private val workerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "FloatingWindow-Worker").apply { isDaemon = true }
    }

    private val sessionCounter = AtomicLong(0L)

    @Volatile
    private var isDestroyed = false

    @Volatile
    private var windowOpen = false

    @Volatile
    private var activePackageName: String? = null

    @Volatile
    private var activeComponentName: String? = null

    @Volatile
    private var activeDisplayId: Int = Display.INVALID_DISPLAY

    @Volatile
    private var currentVdWidthPx: Int = 0

    @Volatile
    private var currentVdHeightPx: Int = 0

    @Volatile
    private var currentVdDpi: Int = 0

    // Main-thread UI & VirtualDisplay state
    private var viewHolder: FloatingWindowViewHolder? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var bubbleHolder: FloatingBubbleViewHolder? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var isMinimized: Boolean = false
    private var activeIcon: Drawable? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var virtualSurface: Surface? = null
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var currentBounds: FloatingWindowLayoutMath.WindowBounds? = null
    private var lastScreenWidthPx: Int = 0
    private var lastScreenHeightPx: Int = 0
    private var loadingDismissed: Boolean = false
    private var loadingFallbackRunnable: Runnable? = null

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            this@FloatingAppWindowManager.onConfigurationChanged()
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    init {
        runCatching { appContext.registerComponentCallbacks(componentCallbacks) }
    }

    /**
     * Opens [packageName] in a crisp Mi-Freeform-style VirtualDisplay floating window.
     *
     * Thread-safe (may be called from Main or IO). If VirtualDisplay creation or activity launch
     * fails for any reason, tears down cleanly and invokes [onFallbackFreeform] exactly once.
     */
    fun openApp(
        packageName: String,
        appLabel: String,
        onFallbackFreeform: (String) -> Unit
    ): Boolean {
        if (isDestroyed) return false
        val pkg = packageName.trim()
        if (!FloatingDaemonProtocol.isValidPackageName(pkg)) {
            Log.w(TAG, "openApp rejected invalid packageName=$packageName")
            return false
        }

        val fallbackFired = AtomicBoolean(false)
        fun fireFallbackOnce(reason: String) {
            if (fallbackFired.compareAndSet(false, true)) {
                LiveLogger.w(TAG, "VirtualDisplay fallback for $pkg: $reason")
                runCatching {
                    workerExecutor.execute {
                        if (isDestroyed) return@execute
                        runCatching { onFallbackFreeform(pkg) }
                            .onFailure { Log.w(TAG, "onFallbackFreeform threw: ${it.message}") }
                    }
                }.onFailure {
                    // Executor already shut down during destroy — skip fallback.
                    Log.d(TAG, "Skipping fallback after shutdown for $pkg")
                }
            }
        }

        val pm = appContext.packageManager
        val launchIntent = runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull()
        val componentName = launchIntent?.component?.flattenToShortString()
        if (componentName.isNullOrBlank() || !FloatingDaemonProtocol.isValidComponentName(componentName)) {
            fireFallbackOnce("no launchable component resolved")
            return false
        }

        if (!Settings.canDrawOverlays(appContext)) {
            fireFallbackOnce("overlay permission not granted")
            return false
        }

        if (!RootManager.isRootGranted()) {
            fireFallbackOnce("root not granted")
            return false
        }

        // If the same app is already open, simply restore it if minimized.
        if (windowOpen && activePackageName == pkg) {
            runOnMain {
                if (!isDestroyed && windowOpen && activePackageName == pkg && isMinimized) {
                    restoreFromBubbleOnMain()
                }
            }
            return true
        }

        val label = appLabel.trim().ifEmpty {
            runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
        }
        val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()

        val token = sessionCounter.incrementAndGet()
        windowOpen = true
        activePackageName = pkg
        activeComponentName = componentName

        runOnMain {
            if (isDestroyed || sessionCounter.get() != token) return@runOnMain
            attachFloatingWindowOnMain(
                token = token,
                packageName = pkg,
                componentName = componentName,
                appLabel = label,
                appIcon = icon,
                onFailureFallback = ::fireFallbackOnce
            )
        }

        return true
    }

    /**
     * Returns true while a floating app window (expanded or minimized to bubble) is active.
     */
    fun isWindowOpen(): Boolean = !isDestroyed && windowOpen

    /**
     * Closes the floating window (and bubble if minimized), releases the VirtualDisplay & Surface,
     * and stops the persistent input daemon cleanly.
     */
    fun closeWindow() {
        val token = sessionCounter.incrementAndGet()
        windowOpen = false
        activePackageName = null
        activeComponentName = null
        activeDisplayId = Display.INVALID_DISPLAY

        runOnMain {
            tearDownUiAndDisplayOnMain(expectedToken = null)
        }
        runCatching {
            workerExecutor.execute {
                // Only stop daemon if no newer session started right after closeWindow()
                if (sessionCounter.get() == token || isDestroyed) {
                    bridge.stopDaemon()
                    bridge.restoreVirtualDisplayEnvironment()
                }
            }
        }
    }

    /**
     * Permanently tears down the floating window subsystem, releasing all views, VirtualDisplay,
     * daemon processes, callbacks, and background threads. Safe to call multiple times.
     */
    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        sessionCounter.incrementAndGet()
        windowOpen = false
        activePackageName = null
        activeComponentName = null
        activeDisplayId = Display.INVALID_DISPLAY

        runCatching { appContext.unregisterComponentCallbacks(componentCallbacks) }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            tearDownUiAndDisplayOnMain(expectedToken = null)
        } else {
            mainHandler.post { tearDownUiAndDisplayOnMain(expectedToken = null) }
        }

        // Drain pending launch work before restoring the flags on the same serial executor.
        workerExecutor.execute {
            bridge.destroy()
            bridge.restoreVirtualDisplayEnvironment()
        }
        workerExecutor.shutdown()
    }

    /**
     * Optional lifecycle hook for [com.agate.gamebooster.service.FloatingOverlayService.onConfigurationChanged].
     * Also invoked automatically via registered [ComponentCallbacks].
     */
    fun onConfigurationChanged() {
        if (isDestroyed) return
        runOnMain {
            if (isDestroyed || !windowOpen) return@runOnMain
            val holder = viewHolder ?: return@runOnMain
            val params = windowParams ?: return@runOnMain

            val (newScreenW, newScreenH) = currentScreenSize()
            if (newScreenW == lastScreenWidthPx && newScreenH == lastScreenHeightPx) return@runOnMain

            val oldW = if (lastScreenWidthPx > 0) lastScreenWidthPx else newScreenW
            val oldH = if (lastScreenHeightPx > 0) lastScreenHeightPx else newScreenH
            lastScreenWidthPx = newScreenW
            lastScreenHeightPx = newScreenH

            val density = currentDensity()
            val prevBounds = currentBounds ?: FloatingWindowLayoutMath.WindowBounds(
                params.x, params.y, params.width, params.height
            )
            val adapted = FloatingWindowLayoutMath.adaptBoundsForScreenChange(
                previous = prevBounds,
                oldScreenWidthPx = oldW,
                oldScreenHeightPx = oldH,
                newScreenWidthPx = newScreenW,
                newScreenHeightPx = newScreenH,
                density = density
            )
            currentBounds = adapted
            params.x = adapted.x
            params.y = adapted.y
            params.width = adapted.width
            params.height = adapted.height
            runCatching { windowManager.updateViewLayout(holder.rootFrame, params) }

            resizeVirtualDisplayToWindow(adapted, density)

            val bubble = bubbleHolder
            val bParams = bubbleParams
            if (isMinimized && bubble != null && bParams != null) {
                val bubbleSize = FloatingWindowLayoutMath.bubbleSizePx(density)
                val margin = FloatingWindowLayoutMath.edgeMarginPx(density)
                val snapped = FloatingWindowLayoutMath.snapBubbleToEdge(
                    x = bParams.x,
                    y = bParams.y,
                    bubbleSizePx = bubbleSize,
                    screenWidthPx = newScreenW,
                    screenHeightPx = newScreenH,
                    edgeMarginPx = margin
                )
                bParams.x = snapped.x
                bParams.y = snapped.y
                runCatching { windowManager.updateViewLayout(bubble.rootBubble, bParams) }
            }
        }
    }

    /**
     * Optional hook to refresh Material 3 colors live when [ThemeManager.currentColorMode] changes.
     */
    fun refreshTheme() {
        if (isDestroyed) return
        runOnMain {
            if (isDestroyed) return@runOnMain
            val palette = FloatingWindowPalette.resolve(uiContext)
            viewHolder?.applyPalette(palette)
            bubbleHolder?.applyPalette(palette)
        }
    }

    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun attachFloatingWindowOnMain(
        token: Long,
        packageName: String,
        componentName: String,
        appLabel: String,
        appIcon: Drawable?,
        onFailureFallback: (String) -> Unit
    ) {
        // Tear down any previous window cleanly without disturbing the new session state.
        tearDownUiAndDisplayOnMain(expectedToken = null)

        val (screenW, screenH) = currentScreenSize()
        lastScreenWidthPx = screenW
        lastScreenHeightPx = screenH
        val density = currentDensity()

        val initialBounds = FloatingWindowLayoutMath.computeInitialWindowBounds(
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density
        )
        currentBounds = initialBounds
        activeIcon = appIcon
        isMinimized = false
        loadingDismissed = false

        val holder = FloatingWindowViewHolder.build(uiContext)
        val palette = FloatingWindowPalette.resolve(uiContext)
        holder.applyPalette(palette)
        holder.bindAppInfo(appLabel, appIcon)

        val params = WindowManager.LayoutParams(
            initialBounds.width,
            initialBounds.height,
            TouchOverlayManager.resolveOverlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = initialBounds.x
            y = initialBounds.y
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        wireHeaderButtons(holder, packageName, componentName)
        wireHeaderDragging(holder)
        wireCornerResizing(holder)
        wireTextureTouchForwarding(holder.textureView)

        holder.textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
                if (isDestroyed || sessionCounter.get() != token) return
                activeSurfaceTexture = surfaceTexture
                startVirtualDisplayAndLaunchOnMain(
                    token = token,
                    surfaceTexture = surfaceTexture,
                    contentWidthPx = width,
                    contentHeightPx = height,
                    componentName = componentName,
                    onFailureFallback = onFailureFallback
                )
            }

            override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
                // Smooth GPU scaling during corner resize; crisp VirtualDisplay.resize fires on drag end.
            }

            override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
                if (activeSurfaceTexture === surfaceTexture) {
                    activeSurfaceTexture = null
                }
                return true
            }

            override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) {
                if (!loadingDismissed && activeDisplayId > Display.DEFAULT_DISPLAY) {
                    dismissLoadingOverlayOnMain()
                }
            }
        }

        val added = try {
            windowManager.addView(holder.rootFrame, params)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to attach floating window view: ${e.message}")
            false
        }

        if (!added) {
            windowOpen = false
            activePackageName = null
            activeComponentName = null
            onFailureFallback("WindowManager.addView failed")
            return
        }

        viewHolder = holder
        windowParams = params
    }

    private fun startVirtualDisplayAndLaunchOnMain(
        token: Long,
        surfaceTexture: SurfaceTexture,
        contentWidthPx: Int,
        contentHeightPx: Int,
        componentName: String,
        onFailureFallback: (String) -> Unit
    ) {
        val spec = FloatingWindowLayoutMath.computeVirtualDisplaySpec(
            contentWidthPx = contentWidthPx,
            contentHeightPx = contentHeightPx,
            deviceDensityDpi = currentDensityDpi()
        )
        runCatching { surfaceTexture.setDefaultBufferSize(spec.widthPx, spec.heightPx) }

        val surface = Surface(surfaceTexture)
        val created = VirtualDisplayFactory.create(
            context = appContext,
            widthPx = spec.widthPx,
            heightPx = spec.heightPx,
            densityDpi = spec.densityDpi,
            surface = surface
        )

        if (created == null) {
            runCatching { surface.release() }
            failAndTearDownSession(token, "VirtualDisplay creation failed", onFailureFallback)
            return
        }

        virtualSurface = surface
        virtualDisplay = created.virtualDisplay
        activeDisplayId = created.displayId
        currentVdWidthPx = spec.widthPx
        currentVdHeightPx = spec.heightPx
        currentVdDpi = spec.densityDpi

        val displayId = created.displayId
        runCatching {
            workerExecutor.execute {
                if (isDestroyed || sessionCounter.get() != token) return@execute
                if (!bridge.prepareVirtualDisplayEnvironment()) {
                    failAndTearDownSession(token, "Cannot prepare multi-window settings", onFailureFallback)
                    return@execute
                }
                bridge.ensureDaemonReady()

                if (isDestroyed || sessionCounter.get() != token) return@execute
                val launchResult = bridge.launchComponent(displayId, componentName)
                if (isDestroyed || sessionCounter.get() != token) return@execute

                if (!launchResult.success) {
                    failAndTearDownSession(
                        token = token,
                        reason = "am start failed: ${launchResult.reason}",
                        onFailureFallback = onFailureFallback
                    )
                } else {
                    LiveLogger.i(TAG, "launched $componentName onto VirtualDisplay id=$displayId")
                    mainHandler.post {
                        if (!isDestroyed && sessionCounter.get() == token) {
                            scheduleLoadingSafetyDismiss(token)
                        }
                    }
                }
            }
        }.onFailure {
            failAndTearDownSession(token, "worker executor unavailable", onFailureFallback)
        }
    }

    private fun failAndTearDownSession(
        token: Long,
        reason: String,
        onFailureFallback: (String) -> Unit
    ) {
        runOnMain {
            if (sessionCounter.get() == token) {
                windowOpen = false
                activePackageName = null
                activeComponentName = null
                activeDisplayId = Display.INVALID_DISPLAY
                tearDownUiAndDisplayOnMain(expectedToken = token)
            }
        }
        runCatching {
            workerExecutor.execute {
                if (sessionCounter.get() == token || isDestroyed) {
                    bridge.stopDaemon()
                    bridge.restoreVirtualDisplayEnvironment()
                }
            }
        }
        onFailureFallback(reason)
    }

    private fun wireHeaderButtons(
        holder: FloatingWindowViewHolder,
        packageName: String,
        componentName: String
    ) {
        holder.backButton.setOnClickListener {
            val id = activeDisplayId
            if (id > Display.DEFAULT_DISPLAY) {
                bridge.sendKey(id, KeyEvent.KEYCODE_BACK)
            }
        }
        holder.minimizeButton.setOnClickListener {
            minimizeToBubbleOnMain()
        }
        holder.expandButton.setOnClickListener {
            expandToFullscreen(packageName, componentName)
        }
        holder.closeButton.setOnClickListener {
            closeWindow()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun wireHeaderDragging(holder: FloatingWindowViewHolder) {
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f

        holder.headerBar.setOnTouchListener { _, event ->
            val params = windowParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    holder.setBorderHighlighted(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (screenW, screenH) = currentScreenSize()
                    val headerH = FloatingWindowLayoutMath.headerHeightPx(currentDensity())
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    val (clampedX, clampedY) = FloatingWindowLayoutMath.clampDragPosition(
                        x = startX + dx,
                        y = startY + dy,
                        windowWidthPx = params.width,
                        headerHeightPx = headerH,
                        screenWidthPx = screenW,
                        screenHeightPx = screenH
                    )
                    params.x = clampedX
                    params.y = clampedY
                    currentBounds = FloatingWindowLayoutMath.WindowBounds(
                        x = clampedX,
                        y = clampedY,
                        width = params.width,
                        height = params.height
                    )
                    runCatching { windowManager.updateViewLayout(holder.rootFrame, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holder.setBorderHighlighted(false)
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun wireCornerResizing(holder: FloatingWindowViewHolder) {
        var startW = 0
        var startH = 0
        var downRawX = 0f
        var downRawY = 0f

        holder.resizeHandle.setOnTouchListener { _, event ->
            val params = windowParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startW = params.width
                    startH = params.height
                    downRawX = event.rawX
                    downRawY = event.rawY
                    holder.setBorderHighlighted(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val (screenW, screenH) = currentScreenSize()
                    val density = currentDensity()
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    val resized = FloatingWindowLayoutMath.clampResizeBounds(
                        currentX = params.x,
                        currentY = params.y,
                        proposedWidthPx = startW + dx,
                        proposedHeightPx = startH + dy,
                        screenWidthPx = screenW,
                        screenHeightPx = screenH,
                        density = density
                    )
                    params.x = resized.x
                    params.y = resized.y
                    params.width = resized.width
                    params.height = resized.height
                    currentBounds = resized
                    runCatching { windowManager.updateViewLayout(holder.rootFrame, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holder.setBorderHighlighted(false)
                    val bounds = currentBounds ?: FloatingWindowLayoutMath.WindowBounds(
                        params.x, params.y, params.width, params.height
                    )
                    resizeVirtualDisplayToWindow(bounds, currentDensity())
                    true
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun wireTextureTouchForwarding(textureView: TextureView) {
        textureView.setOnTouchListener { view, event ->
            val displayId = activeDisplayId
            val vdW = currentVdWidthPx
            val vdH = currentVdHeightPx
            if (displayId <= Display.DEFAULT_DISPLAY || vdW <= 0 || vdH <= 0) {
                return@setOnTouchListener true
            }
            val viewW = view.width
            val viewH = view.height
            if (viewW <= 0 || viewH <= 0) return@setOnTouchListener true

            val pointerCount = event.pointerCount.coerceIn(1, 10)
            if (pointerCount == 1 && event.getPointerId(0) == 0) {
                val pt = FloatingWindowLayoutMath.mapViewTouchToVirtualDisplay(
                    viewX = event.x,
                    viewY = event.y,
                    viewWidthPx = viewW,
                    viewHeightPx = viewH,
                    vdWidthPx = vdW,
                    vdHeightPx = vdH
                )
                bridge.sendSingleTouch(
                    displayId = displayId,
                    action = event.actionMasked,
                    x = pt.x,
                    y = pt.y,
                    downTimeMs = event.downTime,
                    eventTimeMs = event.eventTime
                )
            } else {
                val samples = ArrayList<FloatingDaemonProtocol.PointerSample>(pointerCount)
                for (i in 0 until pointerCount) {
                    val pt = FloatingWindowLayoutMath.mapViewTouchToVirtualDisplay(
                        viewX = event.getX(i),
                        viewY = event.getY(i),
                        viewWidthPx = viewW,
                        viewHeightPx = viewH,
                        vdWidthPx = vdW,
                        vdHeightPx = vdH
                    )
                    samples.add(
                        FloatingDaemonProtocol.PointerSample(
                            id = event.getPointerId(i),
                            x = pt.x,
                            y = pt.y
                        )
                    )
                }
                bridge.sendMultiTouch(
                    displayId = displayId,
                    action = event.action,
                    downTimeMs = event.downTime,
                    eventTimeMs = event.eventTime,
                    pointers = samples
                )
            }
            true
        }
    }

    private fun resizeVirtualDisplayToWindow(
        bounds: FloatingWindowLayoutMath.WindowBounds,
        density: Float
    ) {
        val vd = virtualDisplay ?: return
        val headerH = FloatingWindowLayoutMath.headerHeightPx(density)
        val contentW = bounds.width.coerceAtLeast(1)
        val contentH = (bounds.height - headerH - 1).coerceAtLeast(1)
        val spec = FloatingWindowLayoutMath.computeVirtualDisplaySpec(
            contentWidthPx = contentW,
            contentHeightPx = contentH,
            deviceDensityDpi = currentDensityDpi()
        )
        if (spec.widthPx == currentVdWidthPx &&
            spec.heightPx == currentVdHeightPx &&
            spec.densityDpi == currentVdDpi
        ) {
            return
        }

        runCatching { activeSurfaceTexture?.setDefaultBufferSize(spec.widthPx, spec.heightPx) }
        runCatching { vd.resize(spec.widthPx, spec.heightPx, spec.densityDpi) }
            .onSuccess {
                currentVdWidthPx = spec.widthPx
                currentVdHeightPx = spec.heightPx
                currentVdDpi = spec.densityDpi
            }
            .onFailure { Log.w(TAG, "VirtualDisplay.resize failed: ${it.message}") }
    }

    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun minimizeToBubbleOnMain() {
        val holder = viewHolder ?: return
        val params = windowParams ?: return
        if (isMinimized) return

        // Keep the root window attached as View.GONE + FLAG_NOT_TOUCHABLE so TextureView's
        // SurfaceTexture and the VirtualDisplay stay 100% live without disturbing the running app.
        isMinimized = true
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        holder.rootFrame.visibility = View.GONE
        runCatching { windowManager.updateViewLayout(holder.rootFrame, params) }

        val density = currentDensity()
        val bubbleSize = FloatingWindowLayoutMath.bubbleSizePx(density)
        val margin = FloatingWindowLayoutMath.edgeMarginPx(density)
        val (screenW, screenH) = currentScreenSize()

        val startPos = FloatingWindowLayoutMath.snapBubbleToEdge(
            x = params.x + params.width - bubbleSize,
            y = params.y,
            bubbleSizePx = bubbleSize,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            edgeMarginPx = margin
        )

        val bubble = FloatingBubbleViewHolder.build(uiContext)
        bubble.applyPalette(FloatingWindowPalette.resolve(uiContext))
        bubble.bindIcon(activeIcon)

        val bParams = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            TouchOverlayManager.resolveOverlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = startPos.x
            y = startPos.y
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        val touchSlop = ViewConfiguration.get(uiContext).scaledTouchSlop.coerceAtLeast(8)
        var startX = 0
        var startY = 0
        var downRawX = 0f
        var downRawY = 0f
        var moved = false

        bubble.rootBubble.setOnTouchListener { v, event ->
            val curBParams = bubbleParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = curBParams.x
                    startY = curBParams.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    moved = false
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90L).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moved && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moved = true
                    }
                    if (moved) {
                        val (curW, curH) = currentScreenSize()
                        val clamped = FloatingWindowLayoutMath.clampBubblePosition(
                            x = startX + dx.toInt(),
                            y = startY + dy.toInt(),
                            bubbleSizePx = bubbleSize,
                            screenWidthPx = curW,
                            screenHeightPx = curH,
                            edgeMarginPx = margin
                        )
                        curBParams.x = clamped.x
                        curBParams.y = clamped.y
                        runCatching { windowManager.updateViewLayout(bubble.rootBubble, curBParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
                    if (!moved && event.actionMasked == MotionEvent.ACTION_UP) {
                        restoreFromBubbleOnMain()
                    } else {
                        val (curW, curH) = currentScreenSize()
                        val snapped = FloatingWindowLayoutMath.snapBubbleToEdge(
                            x = curBParams.x,
                            y = curBParams.y,
                            bubbleSizePx = bubbleSize,
                            screenWidthPx = curW,
                            screenHeightPx = curH,
                            edgeMarginPx = margin
                        )
                        curBParams.x = snapped.x
                        curBParams.y = snapped.y
                        runCatching { windowManager.updateViewLayout(bubble.rootBubble, curBParams) }
                    }
                    true
                }
                else -> false
            }
        }

        val added = try {
            windowManager.addView(bubble.rootBubble, bParams)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to attach minimized bubble: ${e.message}")
            false
        }

        if (added) {
            bubbleHolder = bubble
            bubbleParams = bParams
        } else {
            // Roll back minimize if bubble attachment failed.
            restoreFromBubbleOnMain()
        }
    }

    private fun restoreFromBubbleOnMain() {
        detachViewSafely(bubbleHolder?.rootBubble)
        bubbleHolder = null
        bubbleParams = null
        isMinimized = false

        val holder = viewHolder ?: return
        val params = windowParams ?: return

        val (screenW, screenH) = currentScreenSize()
        val density = currentDensity()
        val clamped = FloatingWindowLayoutMath.clampResizeBounds(
            currentX = params.x,
            currentY = params.y,
            proposedWidthPx = params.width,
            proposedHeightPx = params.height,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            density = density
        )
        currentBounds = clamped
        params.x = clamped.x
        params.y = clamped.y
        params.width = clamped.width
        params.height = clamped.height
        params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        holder.rootFrame.visibility = View.VISIBLE
        runCatching { windowManager.updateViewLayout(holder.rootFrame, params) }
        resizeVirtualDisplayToWindow(clamped, density)
    }

    private fun expandToFullscreen(packageName: String, componentName: String) {
        val token = sessionCounter.get()
        runCatching {
            workerExecutor.execute {
                val res = bridge.launchComponent(Display.DEFAULT_DISPLAY, componentName)
                if (!res.success) {
                    runCatching {
                        val intent = appContext.packageManager.getLaunchIntentForPackage(packageName)
                        if (intent != null) {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            appContext.startActivity(intent)
                        }
                    }.onFailure { Log.w(TAG, "Expand fallback startActivity failed: ${it.message}") }
                }
                // Give ActivityTaskManager a brief moment to reparent the task onto Display 0 before releasing VD.
                runCatching { Thread.sleep(120L) }
                if (sessionCounter.get() == token) {
                    closeWindow()
                }
            }
        }.onFailure {
            closeWindow()
        }
    }

    private fun scheduleLoadingSafetyDismiss(token: Long) {
        cancelLoadingFallback()
        val r = Runnable {
            if (!isDestroyed && sessionCounter.get() == token) {
                dismissLoadingOverlayOnMain()
            }
        }
        loadingFallbackRunnable = r
        mainHandler.postDelayed(r, LOADING_SAFETY_TIMEOUT_MS)
    }

    private fun dismissLoadingOverlayOnMain() {
        if (loadingDismissed) return
        loadingDismissed = true
        cancelLoadingFallback()
        val overlay = viewHolder?.loadingOverlay ?: return
        overlay.animate()
            .alpha(0f)
            .setDuration(LOADING_FADE_DURATION_MS)
            .withEndAction { overlay.visibility = View.GONE }
            .start()
    }

    private fun cancelLoadingFallback() {
        loadingFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        loadingFallbackRunnable = null
    }

    private fun tearDownUiAndDisplayOnMain(expectedToken: Long?) {
        if (expectedToken != null && sessionCounter.get() != expectedToken) return
        cancelLoadingFallback()

        // Release VirtualDisplay first so rendering stops cleanly before detaching TextureView.
        activeDisplayId = Display.INVALID_DISPLAY
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        detachViewSafely(bubbleHolder?.rootBubble)
        bubbleHolder = null
        bubbleParams = null

        val holder = viewHolder
        if (holder != null) {
            holder.textureView.surfaceTextureListener = null
            holder.textureView.setOnTouchListener(null)
            detachViewSafely(holder.rootFrame)
        }
        viewHolder = null
        windowParams = null

        runCatching { virtualSurface?.release() }
        virtualSurface = null
        activeSurfaceTexture = null

        isMinimized = false
        activeIcon = null
        currentBounds = null
        currentVdWidthPx = 0
        currentVdHeightPx = 0
        currentVdDpi = 0
        loadingDismissed = false
    }

    private fun detachViewSafely(view: View?) {
        val v = view ?: return
        if (v.isAttachedToWindow) {
            runCatching { windowManager.removeViewImmediate(v) }
                .onFailure {
                    if (it !is IllegalArgumentException) {
                        Log.w(TAG, "removeViewImmediate failed: ${it.message}")
                    }
                }
        }
    }

    private fun currentScreenSize(): Pair<Int, Int> {
        val (w, h, _) = UinputTouchInjector.resolveDisplayMetrics(windowManager, uiContext)
        return w.coerceAtLeast(320) to h.coerceAtLeast(320)
    }

    private fun currentDensity(): Float =
        uiContext.resources.displayMetrics.density.takeIf { it.isFinite() && it > 0f } ?: 2.5f

    private fun currentDensityDpi(): Int =
        uiContext.resources.displayMetrics.densityDpi.takeIf { it > 0 } ?: 400

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
