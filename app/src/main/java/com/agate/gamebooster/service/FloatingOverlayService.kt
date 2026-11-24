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
import android.os.Build
import android.os.IBinder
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
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.screens.DualSidebarOverlay
import com.agate.gamebooster.ui.screens.SidebarControlState
import com.agate.gamebooster.ui.screens.SidebarEdgeHandle
import com.agate.gamebooster.ui.screens.SidebarShortcutApp
import com.agate.gamebooster.ui.theme.GameBoosterTheme
import com.agate.gamebooster.ui.theme.ThemeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class FloatingOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    companion object {
        private const val TAG = "FloatingOverlayService"
        var isRunning: Boolean = false
            private set

        @Volatile
        private var activeInstance: FloatingOverlayService? = null

        fun refreshEdgePosition() {
            activeInstance?.applyEdgeSideFromConfig()
        }

        fun refreshShortcuts() {
            activeInstance?.reloadShortcutsAsync()
        }
    }

    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Main + job)
    private lateinit var telemetryCollector: TelemetryCollector
    private lateinit var windowManager: WindowManager
    private val kernelTuner = KernelTuner()
    private val telemetryBgController = TelemetryAndBackgroundController()

    private var edgeHandleView: ComposeView? = null
    private var edgeHandleParams: WindowManager.LayoutParams? = null

    private var dualPanelContainer: FrameLayout? = null
    private var isDualPanelAttached = false
    private var collapseJob: Job? = null
    private var brightnessJob: Job? = null

    private val isLeftEdgeState = mutableStateOf(true)
    private val isExpandedVisibleState = mutableStateOf(false)
    private val controlState = mutableStateOf(SidebarControlState())

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeInstance = this
        ThemeManager.init(this)
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        telemetryCollector = TelemetryCollector(scope)
        // TelemetryCollector stays PAUSED while collapsed (0% background polling load)

        val savedEdge = GameConfigManager.getSidebarEdge(this)
        isLeftEdgeState.value = (savedEdge != "right")
        controlState.value = controlState.value.copy(edgeSide = savedEdge)

        startForeground(1001, createNotification())
        attachEdgeHandleWindow()
        reloadShortcutsAsync()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        repositionEdgeHandleForCurrentDisplay()
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachEdgeHandleWindow() {
        val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(480)
        val yFraction = GameConfigManager.getSidebarHandleYFraction(this)
        val isLeft = isLeftEdgeState.value

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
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

        edgeHandleView = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@FloatingOverlayService)
            setViewTreeSavedStateRegistryOwner(this@FloatingOverlayService)
            setContent {
                GameBoosterTheme {
                    SidebarEdgeHandle(isLeftEdge = isLeftEdgeState.value)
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
        collapseJob?.cancel()
        collapseJob = null

        edgeHandleView?.visibility = View.GONE
        telemetryCollector.start(intervalMs = 1000L)
        refreshLiveControlStateAsync()

        if (!isDualPanelAttached) {
            attachDualPanelWindow()
        }
        isExpandedVisibleState.value = true
    }

    private fun collapseSidebar(afterCollapsed: (() -> Unit)? = null) {
        if (!isDualPanelAttached && !isExpandedVisibleState.value) {
            afterCollapsed?.invoke()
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
        }
    }

    private fun attachDualPanelWindow() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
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
                    val telemetry by telemetryCollector.telemetry.collectAsState()
                    val gyroActive by GyroBoostController.isLocked.collectAsState()
                    val liveGyroHz by GyroBoostController.measuredHz.collectAsState()
                    val recordingActive by SidebarToolsController.isRecording.collectAsState()
                    val current = controlState.value.copy(
                        isGyroLockActive = gyroActive,
                        liveGyroHz = liveGyroHz,
                        isRecording = recordingActive
                    )

                    DualSidebarOverlay(
                        visible = isExpandedVisibleState.value,
                        telemetry = telemetry,
                        state = current,
                        onDismiss = { collapseSidebar() },
                        onSelectPerfLevel = { level -> handlePerfLevelChange(level) },
                        onSelectRefreshRate = { hz -> handleRefreshRateChange(hz) },
                        onSelectTouchProfile = { profileName -> handleTouchProfileChange(profileName) },
                        onToggleGyroLock = { enable -> handleGyroLockToggle(enable) },
                        onToggleBypassCharging = { enable -> handleBypassToggle(enable) },
                        onCleanRam = { handleCleanRam() },
                        onToggleDnd = { enable -> handleDndToggle(enable) },
                        onToggleRecord = { handleToggleRecord() },
                        onTakeScreenshot = { handleTakeScreenshot() },
                        onToggleEdgeSide = { handleToggleEdgeSide() },
                        onToggleMute = { mute -> handleToggleMute(mute) },
                        onBrightnessChange = { value -> handleBrightnessChange(value) },
                        onVolumeChange = { value -> handleVolumeChange(value) },
                        onLaunchFloatingApp = { pkg -> handleLaunchFloatingApp(pkg) }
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

        try {
            windowManager.addView(backInterceptWrapper, params)
            dualPanelContainer = backInterceptWrapper
            isDualPanelAttached = true
            backInterceptWrapper.requestFocus()
        } catch (e: Exception) {
            Log.e(TAG, "Failed attaching dual-panel overlay: ${e.message}")
        }
    }

    private fun detachDualPanelWindow() {
        if (isDualPanelAttached && dualPanelContainer != null) {
            try {
                windowManager.removeView(dualPanelContainer)
            } catch (ignored: Exception) {}
            dualPanelContainer = null
            isDualPanelAttached = false
        }
    }

    private fun refreshLiveControlStateAsync() {
        scope.launch(Dispatchers.IO) {
            val activePkg = GameDetectorService.activeGamePackage
            val perfLevel = if (activePkg != null) {
                GameConfigManager.getGamePerfLevel(this@FloatingOverlayService, activePkg)
            } else {
                controlState.value.perfLevel
            }
            val refreshRate = if (activePkg != null) {
                GameConfigManager.getGameRefreshRate(this@FloatingOverlayService, activePkg)
            } else {
                controlState.value.refreshRate
            }
            val touchName = if (activePkg != null) {
                GameConfigManager.getCustomTouchProfile(this@FloatingOverlayService, activePkg).name
            } else {
                controlState.value.touchProfileName
            }
            val isBypass = kernelTuner.power.isBypassActive()
            val toolsSnap = SidebarToolsController.readSnapshot(this@FloatingOverlayService)
            val availRam = telemetryBgController.getAvailableRamMb()
            val edge = GameConfigManager.getSidebarEdge(this@FloatingOverlayService)
            val shortcuts = loadShortcutAppsSync()

            withContext(Dispatchers.Main) {
                controlState.value = controlState.value.copy(
                    perfLevel = perfLevel,
                    refreshRate = refreshRate,
                    touchProfileName = touchName,
                    isBypassCharging = isBypass,
                    brightnessFraction = toolsSnap.brightnessFraction,
                    volumeFraction = toolsSnap.volumeFraction,
                    isDndEnabled = toolsSnap.isDndEnabled,
                    isMuted = toolsSnap.isMuted,
                    isRecording = toolsSnap.isRecording,
                    availableRamMb = availRam,
                    edgeSide = edge,
                    shortcutApps = shortcuts
                )
            }
        }
    }

    private fun reloadShortcutsAsync() {
        scope.launch(Dispatchers.IO) {
            val shortcuts = loadShortcutAppsSync()
            withContext(Dispatchers.Main) {
                controlState.value = controlState.value.copy(shortcutApps = shortcuts)
            }
        }
    }

    private fun loadShortcutAppsSync(): List<SidebarShortcutApp> {
        val pm = packageManager
        val pkgs = GameConfigManager.getSidebarShortcutPackages(this)
        return pkgs.mapNotNull { pkg ->
            try {
                val appInfo = pm.getApplicationInfo(pkg, 0)
                val label = pm.getApplicationLabel(appInfo).toString()
                val icon = pm.getApplicationIcon(appInfo)
                SidebarShortcutApp(packageName = pkg, label = label, icon = icon)
            } catch (e: Exception) {
                null
            }
        }
    }

    private fun handlePerfLevelChange(level: String) {
        controlState.value = controlState.value.copy(perfLevel = level)
        scope.launch(Dispatchers.IO) {
            com.agate.gamebooster.kernel.KernelSnapshotManager.ensureSnapshot(this@FloatingOverlayService)
            com.agate.gamebooster.kernel.KernelSnapshotManager.markTuningApplied(this@FloatingOverlayService)
            GameDetectorService.activeGamePackage?.let {
                GameConfigManager.setGamePerfLevel(this@FloatingOverlayService, it, level)
            }
            when (level) {
                "extreme" -> kernelTuner.cpuPpm.lockMaxFrequencies()
                "powersave" -> kernelTuner.cpuPpm.restoreDefaultGovernor(this@FloatingOverlayService)
                else -> kernelTuner.cpuPpm.restoreDynamicScaling()
            }
        }
    }

    private fun handleRefreshRateChange(hz: Int) {
        controlState.value = controlState.value.copy(refreshRate = hz)
        scope.launch(Dispatchers.IO) {
            GameDetectorService.activeGamePackage?.let {
                GameConfigManager.setGameRefreshRate(this@FloatingOverlayService, it, hz)
            }
            kernelTuner.setDisplayRefreshRate(hz)
        }
    }

    private fun handleTouchProfileChange(profileName: String) {
        controlState.value = controlState.value.copy(touchProfileName = profileName)
        scope.launch(Dispatchers.IO) {
            val profile = when (profileName) {
                TouchProfile.PRESET_MOBA.name -> TouchProfile.PRESET_MOBA
                TouchProfile.PRESET_RHYTHM.name -> TouchProfile.PRESET_RHYTHM
                else -> TouchProfile.PRESET_FPS_EXTREME
            }
            GameDetectorService.activeGamePackage?.let {
                GameConfigManager.setGameTouchProfile(this@FloatingOverlayService, it, profile.name)
            }
            kernelTuner.touch.applyTouchProfile(profile)
        }
    }

    private fun handleGyroLockToggle(enable: Boolean) {
        scope.launch(Dispatchers.IO) {
            GameDetectorService.activeGamePackage?.let {
                GameConfigManager.setAppGyroLockEnabled(this@FloatingOverlayService, it, enable)
            }
            if (enable) {
                GyroBoostController.setManualLock(this@FloatingOverlayService, true)
            } else {
                GyroBoostController.forceStopAll()
            }
        }
    }

    private fun handleBypassToggle(enable: Boolean) {
        controlState.value = controlState.value.copy(isBypassCharging = enable)
        scope.launch(Dispatchers.IO) {
            com.agate.gamebooster.kernel.KernelSnapshotManager.ensureSnapshot(this@FloatingOverlayService)
            com.agate.gamebooster.kernel.KernelSnapshotManager.markTuningApplied(this@FloatingOverlayService)
            GameDetectorService.activeGamePackage?.let {
                GameConfigManager.setAppBypassCharging(this@FloatingOverlayService, it, enable)
            }
            val floor = GameConfigManager.getBatteryProtectionFloor(this@FloatingOverlayService)
            kernelTuner.power.setBypassCharging(enable, floor = floor)
        }
    }

    private fun handleCleanRam() {
        if (controlState.value.isCleaningRam) return
        controlState.value = controlState.value.copy(isCleaningRam = true)
        scope.launch(Dispatchers.IO) {
            val res = telemetryBgController.clearBackgroundProcesses(
                this@FloatingOverlayService,
                GameDetectorService.activeGamePackage
            )
            withContext(Dispatchers.Main) {
                controlState.value = controlState.value.copy(
                    isCleaningRam = false,
                    lastReclaimedMb = res.freedMemMb,
                    availableRamMb = res.availableRamMb
                )
            }
        }
    }

    private fun handleDndToggle(enable: Boolean) {
        controlState.value = controlState.value.copy(isDndEnabled = enable)
        scope.launch(Dispatchers.IO) {
            SidebarToolsController.setDndEnabled(enable)
        }
    }

    private fun handleToggleRecord() {
        val currentlyRecording = SidebarToolsController.isRecording.value
        if (currentlyRecording) {
            scope.launch(Dispatchers.IO) {
                SidebarToolsController.stopScreenRecord(this@FloatingOverlayService)
            }
        } else {
            collapseSidebar {
                scope.launch(Dispatchers.IO) {
                    delay(120L)
                    SidebarToolsController.startScreenRecord()
                }
            }
        }
    }

    private fun handleToggleMute(mute: Boolean) {
        val newVolume = SidebarToolsController.setMediaMuted(this, mute)
        controlState.value = controlState.value.copy(
            isMuted = mute,
            volumeFraction = newVolume
        )
    }

    private fun handleTakeScreenshot() {
        collapseSidebar {
            scope.launch(Dispatchers.IO) {
                delay(120L)
                SidebarToolsController.captureCleanScreenshot(this@FloatingOverlayService)
            }
        }
    }

    private fun handleToggleEdgeSide() {
        val nextSide = if (controlState.value.edgeSide == "right") "left" else "right"
        GameConfigManager.setSidebarEdge(this, nextSide)
        applyEdgeSideFromConfig()
    }

    private fun handleBrightnessChange(fraction: Float) {
        controlState.value = controlState.value.copy(brightnessFraction = fraction)
        brightnessJob?.cancel()
        brightnessJob = scope.launch(Dispatchers.IO) {
            delay(40L)
            SidebarToolsController.setBrightnessFraction(fraction)
        }
    }

    private fun handleVolumeChange(fraction: Float) {
        controlState.value = controlState.value.copy(
            volumeFraction = fraction,
            isMuted = fraction <= 0.01f
        )
        SidebarToolsController.setVolumeFraction(this, fraction)
    }

    private fun handleLaunchFloatingApp(packageName: String) {
        collapseSidebar {
            scope.launch(Dispatchers.IO) {
                delay(80L)
                SidebarToolsController.launchFloatingApp(this@FloatingOverlayService, packageName)
            }
        }
    }

    private fun applyEdgeSideFromConfig() {
        scope.launch(Dispatchers.Main) {
            val edge = GameConfigManager.getSidebarEdge(this@FloatingOverlayService)
            val isLeft = (edge != "right")
            isLeftEdgeState.value = isLeft
            controlState.value = controlState.value.copy(edgeSide = edge)
            repositionEdgeHandleForCurrentDisplay()
        }
    }

    private fun repositionEdgeHandleForCurrentDisplay() {
        val params = edgeHandleParams ?: return
        val handle = edgeHandleView ?: return
        val isLeft = isLeftEdgeState.value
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
        super.onDestroy()
        isRunning = false
        if (activeInstance === this) {
            activeInstance = null
        }
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        telemetryCollector.stop()
        if (SidebarToolsController.isRecording.value) {
            SidebarToolsController.stopScreenRecord(this)
        }
        GyroBoostController.forceStopAll()
        collapseJob?.cancel()
        brightnessJob?.cancel()
        scope.cancel()
        detachDualPanelWindow()
        if (edgeHandleView != null) {
            try {
                windowManager.removeView(edgeHandleView)
            } catch (ignored: Exception) {}
            edgeHandleView = null
        }
        if (GameDetectorService.activeGamePackage == null) {
            kernelTuner.power.restoreNormalCharging()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
