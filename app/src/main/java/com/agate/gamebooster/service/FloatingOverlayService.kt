package com.agate.gamebooster.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelSnapshotManager
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.SidebarToolsController
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.mapping.GameMappingStore
import com.agate.gamebooster.mapping.JsonProfileManager
import com.agate.gamebooster.mapping.MappingNodeConfig
import com.agate.gamebooster.mapping.TouchEngine
import com.agate.gamebooster.mapping.TouchInjector
import com.agate.gamebooster.mapping.TouchOverlayManager
import com.agate.gamebooster.mapping.UinputTouchInjector
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.ui.screens.DualSidebarOverlay
import com.agate.gamebooster.ui.screens.SidebarControlState
import com.agate.gamebooster.ui.screens.SidebarShortcutApp
import com.agate.gamebooster.ui.theme.GameBoosterTheme
import com.agate.gamebooster.ui.theme.ThemeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * Serializes rapid UI commands with latest-wins coalescing so blocking root/IPC writes never
 * execute concurrently or commit stale intermediate values out of order.
 */
internal class LatestWinsSerialRunner<T>(
    private val sharedMutex: Mutex = Mutex(),
    private val debounceMs: Long = 0L,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val lock = Any()
    private var hasPending = false
    private var pendingValue: T? = null
    private var workerRunning = false
    private var activeRunId = 0L
    private var workerJob: Job? = null

    fun submit(scope: CoroutineScope, value: T, action: suspend (T) -> Unit) {
        val myRunId = synchronized(lock) {
            pendingValue = value
            hasPending = true
            if (workerRunning) {
                -1L
            } else {
                workerRunning = true
                ++activeRunId
            }
        }
        if (myRunId < 0L) return

        val launched = try {
            scope.launch(dispatcher) {
                try {
                    while (true) {
                        if (debounceMs > 0L) {
                            delay(debounceMs)
                        }
                        @Suppress("UNCHECKED_CAST")
                        val next = synchronized(lock) {
                            if (activeRunId != myRunId || !hasPending) {
                                if (activeRunId == myRunId) {
                                    workerRunning = false
                                    workerJob = null
                                    activeRunId++
                                }
                                return@launch
                            }
                            hasPending = false
                            val v = pendingValue as T
                            pendingValue = null
                            v
                        }
                        sharedMutex.withLock {
                            action(next)
                        }
                    }
                } finally {
                    synchronized(lock) {
                        if (activeRunId == myRunId) {
                            workerRunning = false
                            workerJob = null
                            hasPending = false
                            pendingValue = null
                            activeRunId++
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            synchronized(lock) {
                if (activeRunId == myRunId) {
                    workerRunning = false
                    workerJob = null
                    hasPending = false
                    pendingValue = null
                    activeRunId++
                }
            }
            throw t
        }
        synchronized(lock) {
            if (activeRunId == myRunId && workerRunning) {
                workerJob = launched
            }
        }
    }

    fun cancel() {
        val toCancel = synchronized(lock) {
            hasPending = false
            pendingValue = null
            workerRunning = false
            activeRunId++
            workerJob.also { workerJob = null }
        }
        toCancel?.cancel()
    }
}

class FloatingOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    companion object {
        private const val TAG = "FloatingOverlayService"
        const val EXTRA_GAME_PACKAGE = "extra_game_package"
        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        val isRunning: Boolean
            get() = _isRunningFlow.value

        @Volatile
        var hasStandaloneTuningActive: Boolean = false
            internal set

        internal fun clearStandaloneTuningFlag() {
            hasStandaloneTuningActive = false
        }

        // Shared process-wide mutex serializing mapping disk operations across service instances
        // and async onDestroy() edit-mode saves.
        private val mappingOpMutex = Mutex()

        @Volatile
        private var activeInstanceRef: WeakReference<FloatingOverlayService>? = null

        fun refreshEdgePosition() {
            activeInstanceRef?.get()?.applyEdgeSideFromConfig()
        }

        fun refreshShortcuts() {
            activeInstanceRef?.get()?.reloadShortcutsAsync()
        }

        fun refreshTheme() {
            activeInstanceRef?.get()?.applyEdgeHandleThemeColors()
        }

        private fun resolveSpecialUseFgsType(): Int {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
        }
    }

    private data class PerfLevelRequest(
        val level: String,
        val uiSnapshot: SidebarControlState
    )

    private data class RefreshRateRequest(
        val hz: Int,
        val perfLevel: String
    )

    private data class BypassToggleRequest(
        val enable: Boolean,
        val perfLevel: String
    )

    private data class PendingEditSave(
        val packageName: String,
        val profileId: String,
        val nodes: List<MappingNodeConfig>,
        val baseWidthPx: Int,
        val baseHeightPx: Int
    )

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private lateinit var telemetryCollector: TelemetryCollector
    private lateinit var windowManager: WindowManager
    private val kernelTuner = KernelTuner()
    private val telemetryBgController = TelemetryAndBackgroundController()

    private var edgeHandleView: FrameLayout? = null
    private var edgeHandlePill: FrameLayout? = null
    private var edgeHandlePillBackground: GradientDrawable? = null
    private var edgeHandleBarBackground: GradientDrawable? = null
    private var edgeHandleParams: WindowManager.LayoutParams? = null

    private var dualPanelContainer: FrameLayout? = null
    private var dualPanelComposeView: ComposeView? = null
    private var isDualPanelAttached = false
    private var sidebarBackHandler: (() -> Boolean)? = null
    private var backInvokedCleanup: (() -> Unit)? = null

    private var collapseJob: Job? = null
    private val pendingCollapseCallbacks = mutableListOf<() -> Unit>()
    private var refreshStateJob: Job? = null
    private var reloadShortcutsJob: Job? = null
    private var loadMappingJob: Job? = null
    private var recordJob: Job? = null

    private val tuningWriteMutex = Mutex()
    private val perfLevelRunner = LatestWinsSerialRunner<PerfLevelRequest>(sharedMutex = tuningWriteMutex)
    private val refreshRateRunner = LatestWinsSerialRunner<RefreshRateRequest>(sharedMutex = tuningWriteMutex)
    private val bypassRunner = LatestWinsSerialRunner<BypassToggleRequest>(sharedMutex = tuningWriteMutex)
    private val touchCommitRunner = LatestWinsSerialRunner<TouchProfile>(sharedMutex = tuningWriteMutex, debounceMs = 40L)
    private val gyroToggleRunner = LatestWinsSerialRunner<Boolean>()
    private val dndToggleRunner = LatestWinsSerialRunner<Boolean>()
    private val brightnessRunner = LatestWinsSerialRunner<Float>(debounceMs = 40L)
    private val audioWriteMutex = Mutex()
    private val volumeRunner = LatestWinsSerialRunner<Float>(sharedMutex = audioWriteMutex)
    private val muteToggleRunner = LatestWinsSerialRunner<Boolean>(sharedMutex = audioWriteMutex)

    @Volatile
    private var loadedMappingPackage: String? = null

    @Volatile
    private var boundGamePackage: String? = null

    @Volatile
    private var isOverlayInitialized = false

    private lateinit var touchInjector: TouchInjector
    private lateinit var touchEngine: TouchEngine
    private lateinit var touchOverlayManager: TouchOverlayManager

    private val isLeftEdgeState = mutableStateOf(true)
    private val isExpandedVisibleState = mutableStateOf(false)
    private val controlState = mutableStateOf(SidebarControlState())
    private val brightnessFlow = MutableStateFlow(0.7f)
    private val volumeFlow = MutableStateFlow(0.5f)

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        ServiceCompat.startForeground(
            this,
            1001,
            createNotification(),
            resolveSpecialUseFgsType()
        )
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW permission not granted; stopping FloatingOverlayService")
            stopSelf()
            return
        }
        _isRunningFlow.value = true
        activeInstanceRef = WeakReference(this)
        boundGamePackage = GameDetectorService.activeGamePackage?.trim()?.takeIf { it.isNotEmpty() }
        ThemeManager.init(this)
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        telemetryCollector = TelemetryCollector(scope, applicationContext)

        touchInjector = UinputTouchInjector(applicationContext)
        touchEngine = TouchEngine(
            injector = touchInjector,
            screenBoundsProvider = { touchOverlayManager.getScreenBounds() },
            profileBoundsProvider = { touchOverlayManager.getProfileBounds() }
        )
        touchOverlayManager = TouchOverlayManager(applicationContext, touchEngine).apply {
            setListener(object : TouchOverlayManager.Listener {
                override fun onMappingStateChanged(
                    nodeCount: Int,
                    isEditing: Boolean,
                    isVisible: Boolean,
                    targetPreviewEnabled: Boolean
                ) {
                    val wasEditing = controlState.value.isMappingEditMode
                    controlState.value = controlState.value.copy(
                        mappingNodeCount = nodeCount,
                        isMappingEditMode = isEditing,
                        isMappingEnabled = isVisible,
                        isTargetPreviewEnabled = targetPreviewEnabled
                    )
                    if (wasEditing && !isEditing) {
                        persistActiveProfileNodesAsync()
                    }
                }
            })
        }

        val savedEdge = GameConfigManager.getSidebarEdge(this)
        isLeftEdgeState.value = (savedEdge != "right")
        controlState.value = controlState.value.copy(edgeSide = savedEdge)

        if (!attachEdgeHandleWindow()) {
            stopSelf()
            return
        }
        isOverlayInitialized = true
        loadInitialMappingProfileAsync()
        refreshLiveControlStateAsync()

        touchEngine.getInjectorErrorFlow()?.let { errorFlow ->
            scope.launch {
                errorFlow.collect { err ->
                    if (!err.isNullOrBlank()) {
                        Log.w(TAG, "Touch injector daemon error: $err")
                    }
                    if (isOverlayInitialized && ::touchOverlayManager.isInitialized) {
                        touchOverlayManager.onInjectorErrorChanged(err)
                    }
                }
            }
        }

        // Drop the initial replay because onCreate() already kicked off the initial load above.
        scope.launch {
            GameDetectorService.activeGamePackageFlow.drop(1).collect { activePkg ->
                val normalized = activePkg?.trim()?.takeIf { it.isNotEmpty() }
                if (normalized != boundGamePackage) {
                    boundGamePackage = normalized
                }
                refreshLiveControlStateAsync()
                if (::touchOverlayManager.isInitialized && currentMappingPackage() != loadedMappingPackage) {
                    loadInitialMappingProfileAsync()
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isOverlayInitialized) return START_NOT_STICKY
        val extraPkg = intent?.getStringExtra(EXTRA_GAME_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() }
        val packageChanged = extraPkg != null && extraPkg != boundGamePackage
        if (packageChanged) {
            boundGamePackage = extraPkg
            refreshLiveControlStateAsync()
            if (::touchOverlayManager.isInitialized && currentMappingPackage() != loadedMappingPackage) {
                loadInitialMappingProfileAsync()
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isOverlayInitialized) return
        repositionEdgeHandleForCurrentDisplay()
        touchOverlayManager.onConfigurationChanged()
    }

    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun attachEdgeHandleWindow(): Boolean {
        val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
        val yFraction = GameConfigManager.getSidebarHandleYFraction(this)
        val isLeft = isLeftEdgeState.value

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            TouchOverlayManager.resolveOverlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Use physical LEFT/RIGHT gravity so edge selection and horizontal swipe direction
            // remain consistent regardless of RTL locale layout direction.
            gravity = Gravity.TOP or (if (isLeft) Gravity.LEFT else Gravity.RIGHT)
            x = 0
            y = (screenHeight * yFraction).toInt()
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        edgeHandleParams = params

        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density + 0.5f).toInt().coerceAtLeast(1)
        val swipeInwardSlopPx = 12f * density
        val dragVerticalSlopPx = 6f * density
        val tapSlopPx = 9f * density

        val colorScheme = ThemeManager.buildM3DarkColorScheme(this, ThemeManager.currentColorMode)
        val pillFillArgb = colorScheme.surfaceContainerLow.copy(alpha = 0.85f).toArgb()
        val pillStrokeArgb = colorScheme.primary.copy(alpha = 0.75f).toArgb()
        val barArgb = colorScheme.primary.toArgb()

        val outerRadius = dp(10f).toFloat()
        val innerRadius = dp(2f).toFloat()
        val pillDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(pillFillArgb)
            setStroke(dp(1f), pillStrokeArgb)
            cornerRadii = buildEdgeHandleRadii(isLeft, outerRadius, innerRadius)
        }
        edgeHandlePillBackground = pillDrawable

        val barDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = innerRadius
            setColor(barArgb)
        }
        edgeHandleBarBackground = barDrawable

        val barView = View(this).apply {
            background = barDrawable
        }

        val pillContainer = FrameLayout(this).apply {
            background = pillDrawable
            addView(
                barView,
                FrameLayout.LayoutParams(dp(2.5f), dp(28f), Gravity.CENTER)
            )
        }
        edgeHandlePill = pillContainer

        val handleView = FrameLayout(this).apply {
            minimumWidth = dp(18f)
            minimumHeight = dp(92f)
            addView(
                pillContainer,
                FrameLayout.LayoutParams(
                    dp(7f),
                    dp(64f),
                    Gravity.CENTER_VERTICAL or (if (isLeft) Gravity.LEFT else Gravity.RIGHT)
                ).apply {
                    leftMargin = if (isLeft) dp(2f) else 0
                    rightMargin = if (isLeft) 0 else dp(2f)
                }
            )
            var lastExclW = -1
            var lastExclH = -1
            val exclusionRect = Rect()
            val exclusionList = listOf(exclusionRect)
            addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
                val w = view.width
                val h = view.height
                if (w > 0 && h > 0 && (w != lastExclW || h != lastExclH)) {
                    lastExclW = w
                    lastExclH = h
                    exclusionRect.set(0, 0, w, h)
                    view.systemGestureExclusionRects = exclusionList
                }
            }
        }
        edgeHandleView = handleView

        var initialY = 0
        var downRawX = 0f
        var downRawY = 0f
        var isDraggingVertically = false
        var expandTriggered = false

        handleView.setOnTouchListener { _, event ->
            val currentParams = edgeHandleParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = currentParams.y
                    downRawX = event.rawX
                    downRawY = event.rawY
                    isDraggingVertically = false
                    expandTriggered = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val leftSide = isLeftEdgeState.value

                    val isInwardSwipe = if (leftSide) dx > swipeInwardSlopPx else dx < -swipeInwardSlopPx
                    if (!expandTriggered && !isDraggingVertically && isInwardSwipe && abs(dx) > abs(dy)) {
                        expandTriggered = true
                        expandSidebar()
                        return@setOnTouchListener true
                    }

                    if (!expandTriggered && (isDraggingVertically || abs(dy) > dragVerticalSlopPx)) {
                        isDraggingVertically = true
                        val dispH = resources.displayMetrics.heightPixels.coerceAtLeast(480)
                        val minY = (dispH * 0.02f).toInt()
                        val maxY = (dispH * 0.82f).toInt()
                        currentParams.y = (initialY + dy.toInt()).coerceIn(minY, maxY)
                        try {
                            windowManager.updateViewLayout(edgeHandleView, currentParams)
                        } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDraggingVertically) {
                        val dispH = resources.displayMetrics.heightPixels.coerceAtLeast(480)
                        val newFraction = (currentParams.y.toFloat() / dispH.toFloat()).coerceIn(0.02f, 0.85f)
                        GameConfigManager.setSidebarHandleYFraction(this@FloatingOverlayService, newFraction)
                    } else if (!expandTriggered && event.actionMasked == MotionEvent.ACTION_UP) {
                        val dx = abs(event.rawX - downRawX)
                        val dy = abs(event.rawY - downRawY)
                        if (dx < tapSlopPx && dy < tapSlopPx) {
                            expandSidebar()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        return try {
            windowManager.addView(handleView, params)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed attaching edge handle overlay: ${e.message}")
            edgeHandleView = null
            edgeHandlePill = null
            edgeHandlePillBackground = null
            edgeHandleBarBackground = null
            edgeHandleParams = null
            false
        }
    }

    private fun expandSidebar() {
        if (!isOverlayInitialized) return
        collapseJob?.cancel()
        collapseJob = null
        pendingCollapseCallbacks.clear()

        if (!isDualPanelAttached && !attachDualPanelWindow()) {
            edgeHandleView?.visibility = View.VISIBLE
            telemetryCollector.stop()
            if (::touchOverlayManager.isInitialized) {
                touchOverlayManager.setSidebarExpanded(false)
            }
            isExpandedVisibleState.value = false
            return
        }

        if (::touchOverlayManager.isInitialized) {
            touchOverlayManager.setSidebarExpanded(true)
        }
        edgeHandleView?.visibility = View.GONE
        telemetryCollector.start(intervalMs = 1000L)
        refreshLiveControlStateAsync()
        isExpandedVisibleState.value = true
    }

    private fun collapseSidebar(afterCollapsed: (() -> Unit)? = null) {
        if (!isOverlayInitialized) {
            afterCollapsed?.invoke()
            return
        }
        if (!isDualPanelAttached && !isExpandedVisibleState.value) {
            afterCollapsed?.invoke()
            if (::touchOverlayManager.isInitialized) {
                touchOverlayManager.setSidebarExpanded(false)
            }
            return
        }

        if (afterCollapsed != null) {
            pendingCollapseCallbacks.add(afterCollapsed)
        }
        isExpandedVisibleState.value = false
        telemetryCollector.stop()

        if (collapseJob?.isActive == true) {
            return
        }
        collapseJob = scope.launch {
            try {
                delay(200L)
                detachDualPanelWindow()
                edgeHandleView?.visibility = View.VISIBLE
                val callbacks = pendingCollapseCallbacks.toList()
                pendingCollapseCallbacks.clear()
                for (cb in callbacks) {
                    cb.invoke()
                }
                if (::touchOverlayManager.isInitialized) {
                    touchOverlayManager.setSidebarExpanded(false)
                }
            } finally {
                collapseJob = null
            }
        }
    }

    private fun handleSidebarBackPress(): Boolean {
        if (sidebarBackHandler?.invoke() == true) {
            return true
        }
        collapseSidebar()
        return true
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun installOnBackInvokedCallback(target: View): () -> Unit {
        val callback = OnBackInvokedCallback {
            handleSidebarBackPress()
        }
        var registeredDispatcher: OnBackInvokedDispatcher? = null
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                val dispatcher = v.findOnBackInvokedDispatcher() ?: return
                try {
                    dispatcher.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                        callback
                    )
                    registeredDispatcher = dispatcher
                } catch (_: Exception) {}
            }

            override fun onViewDetachedFromWindow(v: View) {
                try {
                    registeredDispatcher?.unregisterOnBackInvokedCallback(callback)
                } catch (_: Exception) {}
                registeredDispatcher = null
            }
        }
        target.addOnAttachStateChangeListener(attachListener)
        return {
            target.removeOnAttachStateChangeListener(attachListener)
            try {
                registeredDispatcher?.unregisterOnBackInvokedCallback(callback)
            } catch (_: Exception) {}
            registeredDispatcher = null
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun attachDualPanelWindow(): Boolean {
        @Suppress("DEPRECATION")
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            TouchOverlayManager.resolveOverlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        val backInterceptWrapper = object : FrameLayout(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        keyDispatcherState?.startTracking(event, this)
                        return true
                    }
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                        return handleSidebarBackPress()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isFocusableInTouchMode = true
            setViewTreeLifecycleOwner(this@FloatingOverlayService)
            setViewTreeSavedStateRegistryOwner(this@FloatingOverlayService)
        }

        val backCleanup = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            installOnBackInvokedCallback(backInterceptWrapper)
        } else {
            null
        }

        val composePanel = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@FloatingOverlayService)
            setViewTreeSavedStateRegistryOwner(this@FloatingOverlayService)
            setContent {
                GameBoosterTheme {
                    val gyroActive by GyroBoostController.isLocked.collectAsState()
                    val recordingActive by SidebarToolsController.isRecording.collectAsState()
                    val current = controlState.value.copy(
                        isGyroLockActive = gyroActive,
                        isRecording = recordingActive
                    )

                    DualSidebarOverlay(
                        visible = isExpandedVisibleState.value,
                        telemetryFlow = telemetryCollector.telemetry,
                        gyroHzFlow = GyroBoostController.measuredHz,
                        brightnessFlow = brightnessFlow,
                        volumeFlow = volumeFlow,
                        state = current,
                        onDismiss = remember { { collapseSidebar() } },
                        onSelectPerfLevel = remember { ::handlePerfLevelChange },
                        onSelectRefreshRate = remember { ::handleRefreshRateChange },
                        onTouchProfileChange = remember { ::handleTouchProfilePreview },
                        onTouchProfileCommit = remember { ::handleTouchProfileCommit },
                        onToggleGyroLock = remember { ::handleGyroLockToggle },
                        onToggleBypassCharging = remember { ::handleBypassToggle },
                        onCleanRam = remember { ::handleCleanRam },
                        onToggleDnd = remember { ::handleDndToggle },
                        onToggleRecord = remember { ::handleToggleRecord },
                        onTakeScreenshot = remember { ::handleTakeScreenshot },
                        onToggleMute = remember { ::handleToggleMute },
                        onBrightnessChange = remember { ::handleBrightnessChange },
                        onVolumeChange = remember { ::handleVolumeChange },
                        onLaunchFloatingApp = remember { ::handleLaunchFloatingApp },
                        onSetMappingEnabled = remember { ::handleSetMappingEnabled },
                        onEnterMappingEdit = remember { ::handleEnterMappingEdit },
                        onAddMappingNode = remember { ::handleAddMappingNode },
                        onSelectMappingProfile = remember { ::handleSelectMappingProfile },
                        onCreateMappingProfile = remember { ::handleCreateMappingProfile },
                        onRenameMappingProfile = remember { ::handleRenameMappingProfile },
                        onSaveMappingProfile = remember { ::handleSaveMappingProfile },
                        onDeleteMappingProfile = remember { ::handleDeleteMappingProfile },
                        onClearMappingNodes = remember { ::handleClearMappingNodes },
                        onToggleMappingTargetPreview = remember { ::handleToggleMappingTargetPreview },
                        onRegisterBackHandler = remember { { handler -> sidebarBackHandler = handler } }
                    )
                }
            }
        }

        backInterceptWrapper.addView(
            composePanel,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        return try {
            windowManager.addView(backInterceptWrapper, params)
            backInvokedCleanup = backCleanup
            dualPanelComposeView = composePanel
            dualPanelContainer = backInterceptWrapper
            isDualPanelAttached = true
            backInterceptWrapper.requestFocus()
            true
        } catch (e: Exception) {
            backCleanup?.invoke()
            sidebarBackHandler = null
            composePanel.disposeComposition()
            dualPanelComposeView = null
            dualPanelContainer = null
            isDualPanelAttached = false
            Log.e(TAG, "Failed attaching dual-panel overlay: ${e.message}")
            false
        }
    }

    private fun detachDualPanelWindow() {
        backInvokedCleanup?.invoke()
        backInvokedCleanup = null
        sidebarBackHandler = null
        dualPanelComposeView?.disposeComposition()
        dualPanelComposeView = null
        if (isDualPanelAttached && dualPanelContainer != null) {
            try {
                windowManager.removeView(dualPanelContainer)
            } catch (_: Exception) {}
            dualPanelContainer = null
            isDualPanelAttached = false
        }
    }

    private fun resolveActiveGamePackage(
        context: Context = applicationContext,
        allowRootVerify: Boolean = false
    ): String? {
        val liveDetectorPkg = GameDetectorService.activeGamePackage?.trim()?.takeIf { it.isNotEmpty() }
        if (liveDetectorPkg != null) {
            boundGamePackage = liveDetectorPkg
            return liveDetectorPkg
        }
        val explicitPkg = boundGamePackage?.trim()?.takeIf { it.isNotEmpty() }
        if (explicitPkg != null) {
            return explicitPkg
        }
        val persisted = GameConfigManager.getActiveSessionPackage(context) ?: return null
        if (GameDetectorService.isRunning) {
            return persisted
        }
        if (allowRootVerify && RootManager.isRootGranted()) {
            if (GameDetectorService.isPackageVisibleOrResumedTaskViaRoot(persisted)) {
                return persisted
            }
            GameConfigManager.clearActiveSession(context)
        }
        return null
    }

    private fun handleDestroyedStandaloneApply(appCtx: Context, isStandalone: Boolean): Boolean {
        if (isOverlayInitialized && activeInstanceRef?.get() === this) {
            return false
        }
        if (isStandalone) {
            hasStandaloneTuningActive = false
            GameDetectorService.notifyStandaloneOverlayStopped()
            GameDetectorService.processCleanupScope.launch {
                try {
                    GameDetectorService.sessionLifecycleMutex.withLock {
                        if (GameDetectorService.activeGamePackage == null &&
                            GameDetectorService.pendingManualLaunchPackage == null &&
                            activeInstanceRef?.get() == null
                        ) {
                            SidebarToolsController.restoreSessionToolOverrides()
                            kernelTuner.restoreDefaultMode(appCtx)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Orphaned standalone tuning restore warning: ${e.message}")
                }
            }
        }
        return true
    }

    private fun refreshLiveControlStateAsync() {
        if (!isOverlayInitialized) return
        val appCtx = applicationContext
        refreshStateJob?.cancel()
        refreshStateJob = scope.launch(Dispatchers.IO) {
            try {
                val activePkg = resolveActiveGamePackage(appCtx, allowRootVerify = true)
                val perfLevel = if (activePkg != null) {
                    GameConfigManager.getGamePerfLevel(appCtx, activePkg)
                } else if (GameConfigManager.isGlobalCpuLockDefault(appCtx)) {
                    "extreme"
                } else {
                    "balanced"
                }
                val refreshRate = if (activePkg != null) {
                    GameConfigManager.getGameRefreshRate(appCtx, activePkg)
                } else {
                    120
                }
                val touchProfile = if (activePkg != null) {
                    GameConfigManager.getCustomTouchProfile(appCtx, activePkg)
                } else {
                    GameConfigManager.getGlobalTouchProfile(appCtx)
                }
                val isBypass = kernelTuner.power.isBypassActive()
                val toolsSnap = SidebarToolsController.readSnapshot(appCtx)
                val availRam = telemetryBgController.getAvailableRamMb()
                val edge = GameConfigManager.getSidebarEdge(appCtx)
                val shortcuts = loadShortcutAppsSync(appCtx)
                val pkgForMap = activePkg ?: "global"
                mappingOpMutex.withLock {
                    val mappingStore = JsonProfileManager.loadStore(appCtx, pkgForMap)
                    val activeMapProf = mappingStore.activeProfile()
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized) {
                            return@withContext
                        }
                        brightnessFlow.value = toolsSnap.brightnessFraction
                        volumeFlow.value = toolsSnap.volumeFraction
                        val sameMappingPkg = (pkgForMap == currentMappingPackage())
                        val cur = controlState.value
                        controlState.value = cur.copy(
                            perfLevel = perfLevel,
                            refreshRate = refreshRate,
                            touchProfile = touchProfile,
                            isBypassCharging = isBypass,
                            isDndEnabled = toolsSnap.isDndEnabled,
                            isMuted = toolsSnap.isMuted,
                            isRecording = toolsSnap.isRecording,
                            availableRamMb = availRam,
                            edgeSide = edge,
                            shortcutApps = shortcuts,
                            mappingProfiles = if (sameMappingPkg) mappingStore.profiles else cur.mappingProfiles,
                            activeMappingProfileId = if (sameMappingPkg) activeMapProf.id else cur.activeMappingProfileId,
                            activeMappingProfileName = if (sameMappingPkg) activeMapProf.name else cur.activeMappingProfileName,
                            mappingNodeCount = touchOverlayManager.getNodesSnapshot().size,
                            isMappingEnabled = touchOverlayManager.isOverlayVisible(),
                            isMappingEditMode = touchOverlayManager.isInEditMode(),
                            isTargetPreviewEnabled = touchOverlayManager.isTargetPreviewEnabled()
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "refreshLiveControlStateAsync error: ${e.message}")
            }
        }
    }

    private fun reloadShortcutsAsync() {
        if (!isOverlayInitialized) return
        val appCtx = applicationContext
        reloadShortcutsJob?.cancel()
        reloadShortcutsJob = scope.launch(Dispatchers.IO) {
            try {
                val shortcuts = loadShortcutAppsSync(appCtx)
                withContext(Dispatchers.Main) {
                    if (!isOverlayInitialized) return@withContext
                    controlState.value = controlState.value.copy(shortcutApps = shortcuts)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "reloadShortcutsAsync error: ${e.message}")
            }
        }
    }

    private fun loadShortcutAppsSync(context: Context = applicationContext): List<SidebarShortcutApp> {
        val pm = context.packageManager
        val pkgs = GameConfigManager.getSidebarShortcutPackages(context)
        return pkgs.mapNotNull { pkg ->
            try {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                val label = pm.getApplicationLabel(appInfo).toString()
                SidebarShortcutApp(packageName = pkg, label = label)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun handlePerfLevelChange(level: String) {
        val normalized = GameConfigManager.normalizePerfLevel(level)
        val uiSnapshot = controlState.value.copy(perfLevel = normalized)
        controlState.value = uiSnapshot
        val appCtx = applicationContext
        perfLevelRunner.submit(scope, PerfLevelRequest(normalized, uiSnapshot)) { req ->
            try {
                val activePkg = resolveActiveGamePackage(appCtx, allowRootVerify = true)
                if (activePkg != null) {
                    GameConfigManager.setGamePerfLevel(appCtx, activePkg, req.level)
                }
                val touchProfile = if (activePkg != null) {
                    GameConfigManager.getCustomTouchProfile(appCtx, activePkg)
                } else {
                    req.uiSnapshot.touchProfile
                }
                val bypass = if (activePkg != null) {
                    GameConfigManager.isAppBypassCharging(appCtx, activePkg)
                } else {
                    req.uiSnapshot.isBypassCharging
                }
                val gyroLock = if (activePkg != null) {
                    GameConfigManager.isAppGyroLockEnabled(appCtx, activePkg)
                } else {
                    req.uiSnapshot.isGyroLockActive
                }
                val fpsgoBypass = if (activePkg != null) {
                    GameConfigManager.isAppFpsgoDisabled(appCtx, activePkg)
                } else {
                    true
                }
                val refreshRate = if (activePkg != null) {
                    GameConfigManager.getGameRefreshRate(appCtx, activePkg)
                } else {
                    req.uiSnapshot.refreshRate
                }
                val thermalBypass = GameConfigManager.isThermalBypassEnabled(appCtx)

                kernelTuner.applyExtremeMode(
                    enableCpuLock = (req.level == "extreme"),
                    touchProfile = touchProfile,
                    enableBypassCharging = bypass,
                    enableGyroLock = gyroLock,
                    enableThermalBypass = thermalBypass,
                    enableFpsgoBypass = fpsgoBypass,
                    perfLevel = req.level,
                    refreshRate = refreshRate,
                    context = appCtx
                )
                val isStandalone = (GameDetectorService.activeGamePackage == null && activePkg == null)
                if (handleDestroyedStandaloneApply(appCtx, isStandalone)) {
                    return@submit
                }
                val actualBypass = kernelTuner.power.isBypassActive()
                if (isStandalone) {
                    hasStandaloneTuningActive = true
                }
                GameDetectorService.notifySidebarTuningApplied(
                    context = appCtx,
                    perfLevel = req.level,
                    bypassCharging = actualBypass,
                    thermalBypass = thermalBypass
                )
                withContext(Dispatchers.Main) {
                    if (!isOverlayInitialized) return@withContext
                    controlState.value = controlState.value.copy(isBypassCharging = actualBypass)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handlePerfLevelChange error: ${e.message}")
            }
        }
    }

    private fun handleRefreshRateChange(hz: Int) {
        val safeHz = GameConfigManager.normalizeRefreshRate(hz)
        val uiSnapshot = controlState.value.copy(refreshRate = safeHz)
        controlState.value = uiSnapshot
        val appCtx = applicationContext
        refreshRateRunner.submit(scope, RefreshRateRequest(safeHz, uiSnapshot.perfLevel)) { req ->
            try {
                val activePkg = resolveActiveGamePackage(appCtx, allowRootVerify = true)
                if (activePkg != null) {
                    GameConfigManager.setGameRefreshRate(appCtx, activePkg, req.hz)
                }
                val applied = kernelTuner.setDisplayRefreshRate(req.hz, context = appCtx)
                val isStandalone = (activePkg == null && GameDetectorService.activeGamePackage == null)
                if (applied && handleDestroyedStandaloneApply(appCtx, isStandalone)) {
                    return@submit
                }
                if (applied && isStandalone) {
                    hasStandaloneTuningActive = true
                    val preserveThermal = GameDetectorService.sessionThermalBypassApplied
                    val levelForGuard = when {
                        preserveThermal && req.perfLevel != "powersave" -> req.perfLevel
                        preserveThermal -> "balanced"
                        else -> "powersave"
                    }
                    GameDetectorService.notifySidebarTuningApplied(
                        context = appCtx,
                        perfLevel = levelForGuard,
                        bypassCharging = kernelTuner.power.isBypassActive(),
                        thermalBypass = preserveThermal
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleRefreshRateChange error: ${e.message}")
            }
        }
    }

    private fun handleTouchProfilePreview(profile: TouchProfile) {
        controlState.value = controlState.value.copy(touchProfile = profile)
    }

    private fun handleTouchProfileCommit(profile: TouchProfile) {
        controlState.value = controlState.value.copy(touchProfile = profile)
        val appCtx = applicationContext
        touchCommitRunner.submit(scope, profile) { targetProfile ->
            try {
                val activePkg = resolveActiveGamePackage(appCtx, allowRootVerify = true)
                if (activePkg != null) {
                    GameConfigManager.saveCustomTouchProfile(appCtx, activePkg, targetProfile)
                    kernelTuner.touch.applyTouchProfile(targetProfile, appCtx)
                } else {
                    GameConfigManager.saveGlobalTouchProfile(appCtx, targetProfile)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleTouchProfileCommit error: ${e.message}")
            }
        }
    }

    private fun handleGyroLockToggle(enable: Boolean) {
        val appCtx = applicationContext
        gyroToggleRunner.submit(scope, enable) { targetEnable ->
            try {
                resolveActiveGamePackage(appCtx, allowRootVerify = true)?.let {
                    GameConfigManager.setAppGyroLockEnabled(appCtx, it, targetEnable)
                }
                GyroBoostController.setGameSessionLock(appCtx, targetEnable)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleGyroLockToggle error: ${e.message}")
            }
        }
    }

    private fun handleBypassToggle(enable: Boolean) {
        val snapshotPerfLevel = controlState.value.perfLevel
        controlState.value = controlState.value.copy(isBypassCharging = enable)
        val appCtx = applicationContext
        bypassRunner.submit(scope, BypassToggleRequest(enable, snapshotPerfLevel)) { req ->
            try {
                if (req.enable) {
                    KernelSnapshotManager.ensureSnapshot(appCtx)
                }
                val activePkg = resolveActiveGamePackage(appCtx, allowRootVerify = true)
                if (activePkg != null) {
                    GameConfigManager.setAppBypassCharging(appCtx, activePkg, req.enable)
                }
                val floor = GameConfigManager.getBatteryProtectionFloor(appCtx)
                val maxBatTempC = GameConfigManager.getThermalThresholdBattery(appCtx) / 10.0f
                val actualActive = kernelTuner.power.setBypassCharging(
                    enable = req.enable,
                    floor = floor,
                    maxBatteryTempC = maxBatTempC
                )
                val isStandalone = (activePkg == null && GameDetectorService.activeGamePackage == null)
                if (actualActive && handleDestroyedStandaloneApply(appCtx, isStandalone)) {
                    return@submit
                }
                if (actualActive && isStandalone) {
                    hasStandaloneTuningActive = true
                    val preserveThermal = GameDetectorService.sessionThermalBypassApplied
                    val levelForGuard = when {
                        preserveThermal && req.perfLevel != "powersave" -> req.perfLevel
                        preserveThermal -> "balanced"
                        else -> "powersave"
                    }
                    GameDetectorService.notifySidebarTuningApplied(
                        context = appCtx,
                        perfLevel = levelForGuard,
                        bypassCharging = true,
                        thermalBypass = preserveThermal
                    )
                } else if (actualActive && GameDetectorService.isThermalBypassTripped) {
                    // Re-arm detached guard-daemon if charge-stop is re-enabled after an earlier thermal trip.
                    GameDetectorService.notifyThresholdsUpdated(appCtx)
                }
                withContext(Dispatchers.Main) {
                    if (!isOverlayInitialized) return@withContext
                    controlState.value = controlState.value.copy(isBypassCharging = actualActive)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleBypassToggle error: ${e.message}")
                val actual = runCatching { kernelTuner.power.isBypassActive() }.getOrDefault(false)
                withContext(Dispatchers.Main) {
                    if (!isOverlayInitialized) return@withContext
                    controlState.value = controlState.value.copy(isBypassCharging = actual)
                }
            }
        }
    }

    private fun handleCleanRam() {
        if (controlState.value.isCleaningRam) return
        controlState.value = controlState.value.copy(isCleaningRam = true)
        scope.launch(Dispatchers.IO) {
            try {
                val res = telemetryBgController.clearBackgroundProcesses()
                withContext(Dispatchers.Main) {
                    if (!isOverlayInitialized) return@withContext
                    controlState.value = controlState.value.copy(
                        isCleaningRam = false,
                        lastReclaimedMb = res.freedMemMb,
                        availableRamMb = res.availableRamMb
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Clean RAM failed: ${e.message}")
                withContext(Dispatchers.Main) {
                    if (isOverlayInitialized) {
                        controlState.value = controlState.value.copy(isCleaningRam = false)
                    }
                }
            }
        }
    }

    private fun handleDndToggle(enable: Boolean) {
        controlState.value = controlState.value.copy(isDndEnabled = enable)
        dndToggleRunner.submit(scope, enable) { targetEnable ->
            try {
                SidebarToolsController.setDndEnabled(targetEnable)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleDndToggle error: ${e.message}")
            }
        }
    }

    private fun handleToggleRecord() {
        if (recordJob?.isActive == true) return
        val appCtx = applicationContext
        val currentlyRecording = SidebarToolsController.isRecording.value
        if (currentlyRecording) {
            recordJob = scope.launch(Dispatchers.IO) {
                try {
                    SidebarToolsController.stopScreenRecord(appCtx)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "stopScreenRecord error: ${e.message}")
                }
            }
        } else {
            collapseSidebar {
                if (!isOverlayInitialized) return@collapseSidebar
                if (recordJob?.isActive == true) return@collapseSidebar
                recordJob = scope.launch(Dispatchers.IO) {
                    try {
                        delay(120L)
                        SidebarToolsController.startScreenRecord()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "startScreenRecord error: ${e.message}")
                    }
                }
            }
        }
    }

    private fun handleToggleMute(mute: Boolean) {
        val appCtx = applicationContext
        controlState.value = controlState.value.copy(isMuted = mute)
        muteToggleRunner.submit(scope, mute) { targetMute ->
            try {
                val newVolume = SidebarToolsController.setMediaMuted(appCtx, targetMute)
                withContext(Dispatchers.Main) {
                    if (!isOverlayInitialized) return@withContext
                    volumeFlow.value = newVolume
                    controlState.value = controlState.value.copy(isMuted = targetMute || newVolume <= 0f)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleToggleMute error: ${e.message}")
            }
        }
    }

    private fun handleTakeScreenshot() {
        val appCtx = applicationContext
        collapseSidebar {
            if (!isOverlayInitialized) return@collapseSidebar
            scope.launch(Dispatchers.IO) {
                try {
                    delay(120L)
                    SidebarToolsController.captureCleanScreenshot(appCtx)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "captureCleanScreenshot error: ${e.message}")
                }
            }
        }
    }

    private fun handleBrightnessChange(fraction: Float) {
        val safeFraction = if (fraction.isFinite()) fraction.coerceIn(0.05f, 1f) else brightnessFlow.value
        brightnessFlow.value = safeFraction
        val appCtx = applicationContext
        brightnessRunner.submit(scope, safeFraction) { targetFraction ->
            try {
                SidebarToolsController.setBrightnessFraction(targetFraction, appCtx)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleBrightnessChange error: ${e.message}")
            }
        }
    }

    private fun handleVolumeChange(fraction: Float) {
        val safeFraction = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else volumeFlow.value
        volumeFlow.value = safeFraction
        val appCtx = applicationContext
        volumeRunner.submit(scope, safeFraction) { targetFraction ->
            try {
                val nowMuted = SidebarToolsController.setVolumeFraction(appCtx, targetFraction)
                withContext(Dispatchers.Main) {
                    if (!isOverlayInitialized) return@withContext
                    if (controlState.value.isMuted != nowMuted) {
                        controlState.value = controlState.value.copy(isMuted = nowMuted)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleVolumeChange error: ${e.message}")
            }
        }
    }

    private fun handleLaunchFloatingApp(packageName: String) {
        val appCtx = applicationContext
        collapseSidebar {
            if (!isOverlayInitialized) return@collapseSidebar
            scope.launch(Dispatchers.IO) {
                try {
                    delay(80L)
                    SidebarToolsController.launchFloatingApp(appCtx, packageName)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "launchFloatingApp error: ${e.message}")
                }
            }
        }
    }

    private fun currentMappingPackage(): String =
        resolveActiveGamePackage(applicationContext) ?: "global"

    private fun applyMappingStoreState(store: GameMappingStore) {
        val active = store.activeProfile()
        controlState.value = controlState.value.copy(
            mappingProfiles = store.profiles,
            activeMappingProfileId = active.id,
            activeMappingProfileName = active.name
        )
    }

    private fun loadInitialMappingProfileAsync() {
        val pkg = currentMappingPackage()
        loadedMappingPackage = pkg
        val appCtx = applicationContext
        loadMappingJob?.cancel()
        loadMappingJob = scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    val store = JsonProfileManager.loadStore(appCtx, pkg)
                    val enabled = JsonProfileManager.isMappingEnabledForGame(appCtx, pkg)
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        val prof = store.activeProfile()
                        touchOverlayManager.loadNodes(prof.nodes, prof.baseWidthPx, prof.baseHeightPx)
                        touchOverlayManager.setOverlayVisibility(enabled)
                        applyMappingStoreState(store)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "loadInitialMappingProfileAsync error: ${e.message}")
            }
        }
    }

    private fun persistActiveProfileNodesAsync() {
        val pkg = loadedMappingPackage ?: currentMappingPackage()
        val targetProfileId = controlState.value.activeMappingProfileId
        val snapshotNodes = touchOverlayManager.getNodesSnapshot()
        val (baseW, baseH) = touchOverlayManager.getProfileBounds()
        val appCtx = applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    val updated = JsonProfileManager.saveNodesToProfile(
                        appCtx,
                        pkg,
                        targetProfileId,
                        snapshotNodes,
                        baseW,
                        baseH,
                        activateProfile = false
                    )
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        applyMappingStoreState(updated)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "persistActiveProfileNodesAsync error: ${e.message}")
            }
        }
    }

    private fun setMappingEnabledSerializedAsync(pkg: String, enabled: Boolean) {
        val appCtx = applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    JsonProfileManager.setMappingEnabledForGame(appCtx, pkg, enabled)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "setMappingEnabledSerializedAsync error: ${e.message}")
            }
        }
    }

    private fun handleSetMappingEnabled(enabled: Boolean) {
        val pkg = currentMappingPackage()
        val appCtx = applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    JsonProfileManager.setMappingEnabledForGame(appCtx, pkg, enabled)
                    val store = JsonProfileManager.loadStore(appCtx, pkg)
                    val activeProfile = store.activeProfile()
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        if (enabled && touchOverlayManager.getNodesSnapshot().isEmpty() && activeProfile.nodes.isNotEmpty()) {
                            touchOverlayManager.loadNodes(activeProfile.nodes, activeProfile.baseWidthPx, activeProfile.baseHeightPx)
                        }
                        touchOverlayManager.setOverlayVisibility(enabled)
                        applyMappingStoreState(store)
                        if (enabled) {
                            collapseSidebar()
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleSetMappingEnabled error: ${e.message}")
            }
        }
    }

    private fun handleEnterMappingEdit() {
        val pkg = currentMappingPackage()
        setMappingEnabledSerializedAsync(pkg, true)
        collapseSidebar {
            if (!isOverlayInitialized || !::touchOverlayManager.isInitialized) return@collapseSidebar
            touchOverlayManager.toggleEditMode(true)
        }
    }

    private fun handleAddMappingNode(mode: ActionMode) {
        val pkg = currentMappingPackage()
        setMappingEnabledSerializedAsync(pkg, true)
        collapseSidebar {
            if (!isOverlayInitialized || !::touchOverlayManager.isInitialized) return@collapseSidebar
            touchOverlayManager.toggleEditMode(true)
            touchOverlayManager.addNode(mode)
        }
    }

    private fun handleSelectMappingProfile(profileId: String) {
        val pkg = currentMappingPackage()
        val appCtx = applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    val updated = JsonProfileManager.selectActiveProfile(appCtx, pkg, profileId)
                    val selectedProfile = updated.activeProfile()
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        touchOverlayManager.loadNodes(
                            selectedProfile.nodes,
                            selectedProfile.baseWidthPx,
                            selectedProfile.baseHeightPx
                        )
                        applyMappingStoreState(updated)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleSelectMappingProfile error: ${e.message}")
            }
        }
    }

    private fun handleCreateMappingProfile(name: String) {
        val pkg = currentMappingPackage()
        val (baseW, baseH) = touchOverlayManager.getScreenBounds()
        val appCtx = applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    val updated = JsonProfileManager.createProfile(appCtx, pkg, name, baseW, baseH)
                    val created = updated.activeProfile()
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        touchOverlayManager.loadNodes(created.nodes, created.baseWidthPx, created.baseHeightPx)
                        applyMappingStoreState(updated)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleCreateMappingProfile error: ${e.message}")
            }
        }
    }

    private fun handleRenameMappingProfile(profileId: String, newName: String) {
        val pkg = currentMappingPackage()
        val appCtx = applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    val updated = JsonProfileManager.renameProfile(appCtx, pkg, profileId, newName)
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        applyMappingStoreState(updated)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleRenameMappingProfile error: ${e.message}")
            }
        }
    }

    private fun handleSaveMappingProfile(profileId: String) {
        val pkg = currentMappingPackage()
        val snapshotNodes = touchOverlayManager.getNodesSnapshot()
        val (baseW, baseH) = touchOverlayManager.getProfileBounds()
        val appCtx = applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    val updated = JsonProfileManager.saveNodesToProfile(
                        appCtx,
                        pkg,
                        profileId,
                        snapshotNodes,
                        baseW,
                        baseH,
                        activateProfile = true
                    )
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        applyMappingStoreState(updated)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleSaveMappingProfile error: ${e.message}")
            }
        }
    }

    private fun handleDeleteMappingProfile(profileId: String) {
        val pkg = currentMappingPackage()
        val deletedWasActive = (controlState.value.activeMappingProfileId == profileId)
        val appCtx = applicationContext
        scope.launch(Dispatchers.IO) {
            try {
                mappingOpMutex.withLock {
                    val updated = JsonProfileManager.deleteProfile(appCtx, pkg, profileId)
                    val active = updated.activeProfile()
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        if (deletedWasActive && updated.profiles.none { it.id == profileId }) {
                            touchOverlayManager.loadNodes(active.nodes, active.baseWidthPx, active.baseHeightPx)
                        }
                        applyMappingStoreState(updated)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleDeleteMappingProfile error: ${e.message}")
            }
        }
    }

    private fun handleClearMappingNodes() {
        touchOverlayManager.clearAllNodes()
        persistActiveProfileNodesAsync()
    }

    private fun handleToggleMappingTargetPreview(enabled: Boolean) {
        touchOverlayManager.setTargetPreviewEnabled(enabled)
    }

    private fun applyEdgeSideFromConfig() {
        if (!isOverlayInitialized) return
        scope.launch(Dispatchers.Main) {
            if (!isOverlayInitialized) return@launch
            val edge = GameConfigManager.getSidebarEdge(this@FloatingOverlayService)
            val isLeft = (edge != "right")
            isLeftEdgeState.value = isLeft
            controlState.value = controlState.value.copy(edgeSide = edge)
            repositionEdgeHandleForCurrentDisplay()
        }
    }

    private fun applyEdgeHandleThemeColors() {
        if (!isOverlayInitialized) return
        scope.launch(Dispatchers.Main) {
            if (!isOverlayInitialized) return@launch
            val colorScheme = ThemeManager.buildM3DarkColorScheme(
                this@FloatingOverlayService,
                ThemeManager.currentColorMode
            )
            val density = resources.displayMetrics.density
            val strokePx = (1f * density + 0.5f).toInt().coerceAtLeast(1)
            edgeHandlePillBackground?.apply {
                setColor(colorScheme.surfaceContainerLow.copy(alpha = 0.85f).toArgb())
                setStroke(strokePx, colorScheme.primary.copy(alpha = 0.75f).toArgb())
            }
            edgeHandleBarBackground?.setColor(colorScheme.primary.toArgb())
            edgeHandleView?.invalidate()
        }
    }

    private fun buildEdgeHandleRadii(isLeft: Boolean, outer: Float, inner: Float): FloatArray {
        return if (isLeft) {
            floatArrayOf(inner, inner, outer, outer, outer, outer, inner, inner)
        } else {
            floatArrayOf(outer, outer, inner, inner, inner, inner, outer, outer)
        }
    }

    @SuppressLint("RtlHardcoded")
    private fun repositionEdgeHandleForCurrentDisplay() {
        val params = edgeHandleParams ?: return
        val handle = edgeHandleView ?: return
        val isLeft = isLeftEdgeState.value
        val density = resources.displayMetrics.density
        val marginPx = (2f * density + 0.5f).toInt().coerceAtLeast(1)
        val outerRadius = (10f * density + 0.5f)
        val innerRadius = (2f * density + 0.5f)
        edgeHandlePill?.let { pill ->
            val lp = pill.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.gravity = Gravity.CENTER_VERTICAL or (if (isLeft) Gravity.LEFT else Gravity.RIGHT)
                lp.leftMargin = if (isLeft) marginPx else 0
                lp.rightMargin = if (isLeft) 0 else marginPx
                pill.layoutParams = lp
            }
        }
        edgeHandlePillBackground?.cornerRadii = buildEdgeHandleRadii(isLeft, outerRadius, innerRadius)
        val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
        val yFraction = GameConfigManager.getSidebarHandleYFraction(this)
        params.gravity = Gravity.TOP or (if (isLeft) Gravity.LEFT else Gravity.RIGHT)
        params.x = 0
        params.y = (screenHeight * yFraction).toInt()
        try {
            windowManager.updateViewLayout(handle, params)
        } catch (_: Exception) {}
    }

    private fun createNotification(): Notification {
        val channelId = "overlay_game_sidebar"
        val channel = NotificationChannel(
            channelId,
            "In-Game Floating Sidebar",
            NotificationManager.IMPORTANCE_LOW
        )
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)

        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Game Space Sidebar Active")
            .setContentText("Swipe edge handle for performance controls & quick tools")
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isOverlayInitialized = false
        super.onDestroy()
        _isRunningFlow.value = false
        if (activeInstanceRef?.get() === this) {
            activeInstanceRef = null
        }
        if (lifecycleRegistry.currentState != Lifecycle.State.INITIALIZED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        if (::telemetryCollector.isInitialized) {
            telemetryCollector.stop()
        }
        val shouldStopRecording = SidebarToolsController.isRecording.value
        val noActiveGame = GameDetectorService.activeGamePackage == null &&
            GameDetectorService.pendingManualLaunchPackage == null
        val shouldRestoreStandalone = hasStandaloneTuningActive && noActiveGame
        val shouldRestoreOverrides = noActiveGame
        val destroyGen = GameDetectorService.sessionGeneration.get()
        if (shouldRestoreStandalone) {
            GameDetectorService.standaloneRestorePending.set(true)
        }
        if (hasStandaloneTuningActive) {
            hasStandaloneTuningActive = false
            GameDetectorService.notifyStandaloneOverlayStopped()
        }
        val appCtx = applicationContext
        val pendingEditSave = if (::touchOverlayManager.isInitialized && touchOverlayManager.isInEditMode()) {
            val pkg = loadedMappingPackage ?: currentMappingPackage()
            val profileId = controlState.value.activeMappingProfileId
            val nodesSnapshot = touchOverlayManager.getNodesSnapshot()
            val (baseW, baseH) = touchOverlayManager.getProfileBounds()
            PendingEditSave(pkg, profileId, nodesSnapshot, baseW, baseH)
        } else {
            null
        }
        if (noActiveGame) {
            GyroBoostController.stopGameSession()
        }
        if (::touchOverlayManager.isInitialized) {
            touchOverlayManager.destroy()
        }
        if (::touchEngine.isInitialized) {
            touchEngine.destroy()
        }
        pendingCollapseCallbacks.clear()
        collapseJob?.cancel()
        refreshStateJob?.cancel()
        reloadShortcutsJob?.cancel()
        loadMappingJob?.cancel()
        recordJob?.cancel()
        perfLevelRunner.cancel()
        refreshRateRunner.cancel()
        bypassRunner.cancel()
        touchCommitRunner.cancel()
        gyroToggleRunner.cancel()
        dndToggleRunner.cancel()
        brightnessRunner.cancel()
        volumeRunner.cancel()
        muteToggleRunner.cancel()
        scope.cancel()
        detachDualPanelWindow()
        if (edgeHandleView != null && ::windowManager.isInitialized) {
            try {
                windowManager.removeView(edgeHandleView)
            } catch (_: Exception) {}
            edgeHandleView = null
            edgeHandlePill = null
            edgeHandlePillBackground = null
            edgeHandleBarBackground = null
            edgeHandleParams = null
        }
        if (pendingEditSave != null || shouldStopRecording || shouldRestoreStandalone || shouldRestoreOverrides) {
            GameDetectorService.processCleanupScope.launch {
                if (pendingEditSave != null) {
                    try {
                        mappingOpMutex.withLock {
                            JsonProfileManager.saveNodesToProfile(
                                appCtx,
                                pendingEditSave.packageName,
                                pendingEditSave.profileId,
                                pendingEditSave.nodes,
                                pendingEditSave.baseWidthPx,
                                pendingEditSave.baseHeightPx
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "onDestroy profile save warning: ${e.message}")
                    }
                }
                if (shouldStopRecording) {
                    try {
                        SidebarToolsController.stopScreenRecord(appCtx)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "onDestroy stopScreenRecord warning: ${e.message}")
                    }
                }
                if (shouldRestoreStandalone || shouldRestoreOverrides) {
                    try {
                        GameDetectorService.sessionLifecycleMutex.withLock {
                            val stillSameEpoch = GameDetectorService.sessionGeneration.get() == destroyGen &&
                                GameDetectorService.activeGamePackage == null &&
                                GameDetectorService.pendingManualLaunchPackage == null &&
                                activeInstanceRef?.get() == null
                            if (!stillSameEpoch) {
                                Log.d(TAG, "Skipping stale FloatingOverlayService teardown (newer session/overlay active)")
                                return@withLock
                            }
                            SidebarToolsController.restoreSessionToolOverrides()
                            if (shouldRestoreStandalone) {
                                kernelTuner.restoreDefaultMode(appCtx)
                            }
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "onDestroy standalone restore warning: ${e.message}")
                    } finally {
                        if (shouldRestoreStandalone) {
                            GameDetectorService.standaloneRestorePending.set(false)
                        }
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
