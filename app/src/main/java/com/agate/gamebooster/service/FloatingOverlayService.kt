package com.agate.gamebooster.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.SidebarToolsController
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.mapping.GameMappingStore
import com.agate.gamebooster.mapping.JsonProfileManager
import com.agate.gamebooster.mapping.TouchEngine
import com.agate.gamebooster.mapping.TouchInjector
import com.agate.gamebooster.mapping.TouchOverlayManager
import com.agate.gamebooster.mapping.UinputTouchInjector
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.screens.DualSidebarOverlay
import com.agate.gamebooster.ui.screens.SidebarControlState
import com.agate.gamebooster.ui.screens.SidebarShortcutApp
import com.agate.gamebooster.ui.theme.GameBoosterTheme
import com.agate.gamebooster.ui.theme.ThemeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    companion object {
        private const val TAG = "FloatingOverlayService"
        const val EXTRA_GAME_PACKAGE = "extra_game_package"
        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

        val isRunning: Boolean
            get() = _isRunningFlow.value

        @Volatile
        private var activeInstance: FloatingOverlayService? = null

        fun refreshEdgePosition() {
            activeInstance?.applyEdgeSideFromConfig()
        }

        fun refreshShortcuts() {
            activeInstance?.reloadShortcutsAsync()
        }

        fun refreshTheme() {
            activeInstance?.applyEdgeHandleThemeColors()
        }
    }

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
    private var collapseJob: Job? = null
    private var brightnessJob: Job? = null
    private var touchCommitJob: Job? = null
    private var refreshStateJob: Job? = null
    private var reloadShortcutsJob: Job? = null
    private var loadMappingJob: Job? = null
    private var perfLevelJob: Job? = null
    private var bypassJob: Job? = null
    private var recordJob: Job? = null
    private var refreshRateJob: Job? = null
    private var gyroToggleJob: Job? = null
    private var dndToggleJob: Job? = null
    private val mappingOpMutex = Mutex()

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
        startForeground(1001, createNotification())
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW permission not granted; stopping FloatingOverlayService")
            stopSelf()
            return
        }
        _isRunningFlow.value = true
        activeInstance = this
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

        attachEdgeHandleWindow()
        isOverlayInitialized = true
        reloadShortcutsAsync()
        loadInitialMappingProfileAsync()
        refreshLiveControlStateAsync()
        scope.launch {
            GameDetectorService.activeGamePackageFlow.collect { activePkg ->
                if (!activePkg.isNullOrEmpty() && activePkg != boundGamePackage) {
                    boundGamePackage = activePkg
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
        if (extraPkg != null) {
            boundGamePackage = extraPkg
        }
        refreshLiveControlStateAsync()
        if (::touchOverlayManager.isInitialized && currentMappingPackage() != loadedMappingPackage) {
            loadInitialMappingProfileAsync()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isOverlayInitialized) return
        repositionEdgeHandleForCurrentDisplay()
        touchOverlayManager.onConfigurationChanged()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachEdgeHandleWindow() {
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
            gravity = Gravity.TOP or (if (isLeft) Gravity.START else Gravity.END)
            x = 0
            y = (screenHeight * yFraction).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        edgeHandleParams = params

        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density + 0.5f).toInt().coerceAtLeast(1)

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

        edgeHandleView = FrameLayout(this).apply {
            minimumWidth = dp(18f)
            minimumHeight = dp(92f)
            addView(
                pillContainer,
                FrameLayout.LayoutParams(
                    dp(7f),
                    dp(64f),
                    Gravity.CENTER_VERTICAL or (if (isLeft) Gravity.START else Gravity.END)
                ).apply {
                    marginStart = if (isLeft) dp(2f) else 0
                    marginEnd = if (isLeft) 0 else dp(2f)
                }
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
        }

        var initialY = 0
        var downRawX = 0f
        var downRawY = 0f
        var isDraggingVertically = false
        var expandTriggered = false

        edgeHandleView?.setOnTouchListener { _, event ->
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

                    val isInwardSwipe = if (leftSide) dx > 30f else dx < -30f
                    if (!expandTriggered && !isDraggingVertically && isInwardSwipe && abs(dx) > abs(dy)) {
                        expandTriggered = true
                        expandSidebar()
                        return@setOnTouchListener true
                    }

                    if (!expandTriggered && (isDraggingVertically || abs(dy) > 16f)) {
                        isDraggingVertically = true
                        val dispH = resources.displayMetrics.heightPixels.coerceAtLeast(480)
                        val minY = (dispH * 0.02f).toInt()
                        val maxY = (dispH * 0.82f).toInt()
                        currentParams.y = (initialY + dy.toInt()).coerceIn(minY, maxY)
                        try {
                            windowManager.updateViewLayout(edgeHandleView, currentParams)
                        } catch (ignored: Exception) {}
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
                        if (dx < 24f && dy < 24f) {
                            expandSidebar()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        try {
            windowManager.addView(edgeHandleView, params)
        } catch (e: Exception) {
            Log.e(TAG, "Failed attaching edge handle overlay: ${e.message}")
        }
    }

    private fun expandSidebar() {
        if (!isOverlayInitialized) return
        collapseJob?.cancel()
        collapseJob = null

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

        isExpandedVisibleState.value = false
        telemetryCollector.stop()

        collapseJob?.cancel()
        collapseJob = scope.launch {
            delay(200L)
            detachDualPanelWindow()
            edgeHandleView?.visibility = View.VISIBLE
            afterCollapsed?.invoke()
            if (::touchOverlayManager.isInitialized) {
                touchOverlayManager.setSidebarExpanded(false)
            }
        }
    }

    private fun attachDualPanelWindow(): Boolean {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            TouchOverlayManager.resolveOverlayWindowType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val backInterceptWrapper = object : FrameLayout(this) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    collapseSidebar()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isFocusableInTouchMode = true
            setViewTreeLifecycleOwner(this@FloatingOverlayService)
            setViewTreeSavedStateRegistryOwner(this@FloatingOverlayService)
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
                        onToggleMappingTargetPreview = remember { ::handleToggleMappingTargetPreview }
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
            dualPanelComposeView = composePanel
            dualPanelContainer = backInterceptWrapper
            isDualPanelAttached = true
            backInterceptWrapper.requestFocus()
            true
        } catch (e: Exception) {
            composePanel.disposeComposition()
            dualPanelComposeView = null
            dualPanelContainer = null
            isDualPanelAttached = false
            Log.e(TAG, "Failed attaching dual-panel overlay: ${e.message}")
            false
        }
    }

    private fun detachDualPanelWindow() {
        dualPanelComposeView?.disposeComposition()
        dualPanelComposeView = null
        if (isDualPanelAttached && dualPanelContainer != null) {
            try {
                windowManager.removeView(dualPanelContainer)
            } catch (ignored: Exception) {}
            dualPanelContainer = null
            isDualPanelAttached = false
        }
    }

    private fun resolveActiveGamePackage(context: Context = applicationContext): String? {
        val liveDetectorPkg = GameDetectorService.activeGamePackage?.trim()?.takeIf { it.isNotEmpty() }
        if (liveDetectorPkg != null) {
            boundGamePackage = liveDetectorPkg
            return liveDetectorPkg
        }
        val explicitPkg = boundGamePackage?.trim()?.takeIf { it.isNotEmpty() }
        if (explicitPkg != null) {
            return explicitPkg
        }
        return GameConfigManager.getActiveSessionPackage(context)
    }

    private fun refreshLiveControlStateAsync() {
        if (!isOverlayInitialized) return
        val appCtx = applicationContext
        refreshStateJob?.cancel()
        refreshStateJob = scope.launch(Dispatchers.IO) {
            try {
                val activePkg = resolveActiveGamePackage(appCtx)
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
                val mappingStore = JsonProfileManager.loadStore(appCtx, pkgForMap)
                val activeMapProf = mappingStore.activeProfile()

                withContext(Dispatchers.Main) {
                    if (!isOverlayInitialized || !::touchOverlayManager.isInitialized) {
                        return@withContext
                    }
                    brightnessFlow.value = toolsSnap.brightnessFraction
                    volumeFlow.value = toolsSnap.volumeFraction
                    controlState.value = controlState.value.copy(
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
                        mappingProfiles = mappingStore.profiles,
                        activeMappingProfileId = activeMapProf.id,
                        activeMappingProfileName = activeMapProf.name,
                        mappingNodeCount = touchOverlayManager.getNodesSnapshot().size,
                        isMappingEnabled = touchOverlayManager.isOverlayVisible(),
                        isMappingEditMode = touchOverlayManager.isInEditMode(),
                        isTargetPreviewEnabled = touchOverlayManager.isTargetPreviewEnabled()
                    )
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
                SidebarShortcutApp(packageName = pkg, label = label, icon = null)
            } catch (e: Exception) {
                null
            }
        }
    }

    private fun handlePerfLevelChange(level: String) {
        controlState.value = controlState.value.copy(perfLevel = level)
        val appCtx = applicationContext
        perfLevelJob?.cancel()
        perfLevelJob = scope.launch(Dispatchers.IO) {
            try {
                val activePkg = resolveActiveGamePackage(appCtx)
                if (activePkg != null) {
                    GameConfigManager.setGamePerfLevel(appCtx, activePkg, level)
                }
                val touchProfile = if (activePkg != null) {
                    GameConfigManager.getCustomTouchProfile(appCtx, activePkg)
                } else {
                    controlState.value.touchProfile
                }
                val bypass = if (activePkg != null) {
                    GameConfigManager.isAppBypassCharging(appCtx, activePkg)
                } else {
                    controlState.value.isBypassCharging
                }
                val gyroLock = if (activePkg != null) {
                    GameConfigManager.isAppGyroLockEnabled(appCtx, activePkg)
                } else {
                    controlState.value.isGyroLockActive
                }
                val fpsgoBypass = if (activePkg != null) {
                    GameConfigManager.isAppFpsgoDisabled(appCtx, activePkg)
                } else {
                    true
                }
                val refreshRate = if (activePkg != null) {
                    GameConfigManager.getGameRefreshRate(appCtx, activePkg)
                } else {
                    controlState.value.refreshRate
                }
                val thermalBypass = GameConfigManager.isThermalBypassEnabled(appCtx)

                kernelTuner.applyExtremeMode(
                    enableCpuLock = (level == "extreme"),
                    touchProfile = touchProfile,
                    enableBypassCharging = bypass,
                    enableGyroLock = gyroLock,
                    enableThermalBypass = thermalBypass,
                    enableFpsgoBypass = fpsgoBypass,
                    perfLevel = level,
                    refreshRate = refreshRate,
                    context = appCtx
                )
                val actualBypass = kernelTuner.power.isBypassActive()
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
        controlState.value = controlState.value.copy(refreshRate = hz)
        val appCtx = applicationContext
        refreshRateJob?.cancel()
        refreshRateJob = scope.launch(Dispatchers.IO) {
            try {
                resolveActiveGamePackage(appCtx)?.let {
                    GameConfigManager.setGameRefreshRate(appCtx, it, hz)
                }
                kernelTuner.setDisplayRefreshRate(hz, context = appCtx)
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
        touchCommitJob?.cancel()
        val appCtx = applicationContext
        touchCommitJob = scope.launch(Dispatchers.IO) {
            try {
                delay(40L)
                val activePkg = resolveActiveGamePackage(appCtx)
                if (activePkg != null) {
                    GameConfigManager.saveCustomTouchProfile(appCtx, activePkg, profile)
                    kernelTuner.touch.applyTouchProfile(profile, appCtx)
                } else {
                    GameConfigManager.saveGlobalTouchProfile(appCtx, profile)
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
        gyroToggleJob?.cancel()
        gyroToggleJob = scope.launch(Dispatchers.IO) {
            try {
                resolveActiveGamePackage(appCtx)?.let {
                    GameConfigManager.setAppGyroLockEnabled(appCtx, it, enable)
                }
                GyroBoostController.setGameSessionLock(appCtx, enable)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "handleGyroLockToggle error: ${e.message}")
            }
        }
    }

    private fun handleBypassToggle(enable: Boolean) {
        controlState.value = controlState.value.copy(isBypassCharging = enable)
        val appCtx = applicationContext
        bypassJob?.cancel()
        bypassJob = scope.launch(Dispatchers.IO) {
            try {
                if (enable) {
                    com.agate.gamebooster.kernel.KernelSnapshotManager.ensureSnapshot(appCtx)
                }
                resolveActiveGamePackage(appCtx)?.let {
                    GameConfigManager.setAppBypassCharging(appCtx, it, enable)
                }
                val floor = GameConfigManager.getBatteryProtectionFloor(appCtx)
                val maxBatTempC = GameConfigManager.getThermalThresholdBattery(appCtx) / 10.0f
                val actualActive = kernelTuner.power.setBypassCharging(
                    enable = enable,
                    floor = floor,
                    maxBatteryTempC = maxBatTempC
                )
                if (enable && actualActive) {
                    com.agate.gamebooster.kernel.KernelSnapshotManager.markTuningApplied(appCtx)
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
        dndToggleJob?.cancel()
        dndToggleJob = scope.launch(Dispatchers.IO) {
            try {
                SidebarToolsController.setDndEnabled(enable)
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
        val newVolume = SidebarToolsController.setMediaMuted(applicationContext, mute)
        volumeFlow.value = newVolume
        controlState.value = controlState.value.copy(isMuted = mute)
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
        brightnessJob?.cancel()
        brightnessJob = scope.launch(Dispatchers.IO) {
            try {
                delay(40L)
                SidebarToolsController.setBrightnessFraction(safeFraction)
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
        val nowMuted = safeFraction <= 0.01f
        if (controlState.value.isMuted != nowMuted) {
            controlState.value = controlState.value.copy(isMuted = nowMuted)
        }
        SidebarToolsController.setVolumeFraction(applicationContext, safeFraction)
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
        val pkg = currentMappingPackage()
        val targetProfileId = controlState.value.activeMappingProfileId
        val snapshotNodes = touchOverlayManager.getNodesSnapshot()
        val (baseW, baseH) = touchOverlayManager.getScreenBounds()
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
        JsonProfileManager.setMappingEnabledForGame(applicationContext, pkg, true)
        collapseSidebar {
            if (!isOverlayInitialized || !::touchOverlayManager.isInitialized) return@collapseSidebar
            touchOverlayManager.toggleEditMode(true)
        }
    }

    private fun handleAddMappingNode(mode: ActionMode) {
        val pkg = currentMappingPackage()
        JsonProfileManager.setMappingEnabledForGame(applicationContext, pkg, true)
        collapseSidebar {
            if (!isOverlayInitialized || !::touchOverlayManager.isInitialized) return@collapseSidebar
            touchOverlayManager.addNode(mode)
            touchOverlayManager.toggleEditMode(true)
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
                    val updated = JsonProfileManager.createProfile(appCtx, pkg, name, emptyList())
                    val created = updated.activeProfile()
                    withContext(Dispatchers.Main) {
                        if (!isOverlayInitialized || !::touchOverlayManager.isInitialized || pkg != currentMappingPackage()) {
                            return@withContext
                        }
                        touchOverlayManager.loadNodes(created.nodes, baseW, baseH)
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
        val (baseW, baseH) = touchOverlayManager.getScreenBounds()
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
                lp.gravity = Gravity.CENTER_VERTICAL or (if (isLeft) Gravity.START else Gravity.END)
                lp.marginStart = if (isLeft) marginPx else 0
                lp.marginEnd = if (isLeft) 0 else marginPx
                pill.layoutParams = lp
            }
        }
        edgeHandlePillBackground?.cornerRadii = buildEdgeHandleRadii(isLeft, outerRadius, innerRadius)
        val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
        val yFraction = GameConfigManager.getSidebarHandleYFraction(this)
        params.gravity = Gravity.TOP or (if (isLeft) Gravity.START else Gravity.END)
        params.x = 0
        params.y = (screenHeight * yFraction).toInt()
        try {
            windowManager.updateViewLayout(handle, params)
        } catch (ignored: Exception) {}
    }

    private fun createNotification(): Notification {
        val channelId = "overlay_game_sidebar"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "In-Game Floating Sidebar",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }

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
        if (activeInstance === this) {
            activeInstance = null
        }
        if (lifecycleRegistry.currentState != Lifecycle.State.INITIALIZED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        if (::telemetryCollector.isInitialized) {
            telemetryCollector.stop()
        }
        val shouldStopRecording = SidebarToolsController.isRecording.value
        val shouldRestoreCharging = GameDetectorService.activeGamePackage == null
        val appCtx = applicationContext
        val pendingEditSave = if (::touchOverlayManager.isInitialized && touchOverlayManager.isInEditMode()) {
            val pkg = loadedMappingPackage ?: currentMappingPackage()
            val nodesSnapshot = touchOverlayManager.getNodesSnapshot()
            val (baseW, baseH) = touchOverlayManager.getScreenBounds()
            Triple(pkg, nodesSnapshot, baseW to baseH)
        } else {
            null
        }
        if (GameDetectorService.activeGamePackage == null) {
            GyroBoostController.stopGameSession()
        }
        if (::touchOverlayManager.isInitialized) {
            touchOverlayManager.destroy()
        }
        if (::touchEngine.isInitialized) {
            touchEngine.destroy()
        }
        collapseJob?.cancel()
        brightnessJob?.cancel()
        touchCommitJob?.cancel()
        refreshStateJob?.cancel()
        reloadShortcutsJob?.cancel()
        loadMappingJob?.cancel()
        perfLevelJob?.cancel()
        bypassJob?.cancel()
        recordJob?.cancel()
        refreshRateJob?.cancel()
        gyroToggleJob?.cancel()
        dndToggleJob?.cancel()
        scope.cancel()
        detachDualPanelWindow()
        if (edgeHandleView != null && ::windowManager.isInitialized) {
            try {
                windowManager.removeView(edgeHandleView)
            } catch (ignored: Exception) {}
            edgeHandleView = null
            edgeHandlePill = null
            edgeHandlePillBackground = null
            edgeHandleBarBackground = null
        }
        if (pendingEditSave != null || shouldStopRecording || shouldRestoreCharging) {
            CoroutineScope(Dispatchers.IO).launch {
                if (pendingEditSave != null) {
                    try {
                        JsonProfileManager.saveNodesToActiveProfile(
                            appCtx,
                            pendingEditSave.first,
                            pendingEditSave.second,
                            pendingEditSave.third.first,
                            pendingEditSave.third.second
                        )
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
                if (shouldRestoreCharging) {
                    try {
                        kernelTuner.power.restoreNormalCharging()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "onDestroy restoreNormalCharging warning: ${e.message}")
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
