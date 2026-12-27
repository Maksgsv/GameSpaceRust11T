package com.agate.gamebooster.service

import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.*
import android.content.res.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.*
import android.provider.*
import android.util.Log
import android.view.*
import android.widget.FrameLayout
import android.widget.Toast
import android.window.*
import androidx.annotation.RequiresApi
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.*
import androidx.lifecycle.*
import androidx.savedstate.*
import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.crosshair.CrosshairOverlayManager
import com.agate.gamebooster.floating.FloatingAppWindowManager
import com.agate.gamebooster.kernel.*
import com.agate.gamebooster.mapping.*
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.model.*
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.recorder.RecordingCoordinator
import com.agate.gamebooster.ui.components.clearAppIconBitmapCache
import com.agate.gamebooster.ui.screens.*
import com.agate.gamebooster.ui.theme.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*
import java.lang.ref.WeakReference
import kotlin.math.abs

class FloatingOverlayService : Service(), LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    companion object {
        private const val TAG = "FloatingOverlayService"
        const val EXTRA_GAME_PACKAGE = "extra_game_package"
        private val _isRunningFlow = MutableStateFlow(false)
        val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()
        @Volatile var isRunning: Boolean = false; private set
        @Volatile var hasStandaloneTuningActive: Boolean = false; internal set
        private val mappingOpMutex = Mutex()
        private val drafts = MappingDrafts()
        private val recorder = RecordingCoordinator(SidebarToolsController.isRecording)
        private var activeRef: WeakReference<FloatingOverlayService>? = null
        fun clearStandaloneTuningFlag() { hasStandaloneTuningActive = false }
        fun refreshEdgePosition() { activeRef?.get()?.applyEdgeSide() }
        fun refreshShortcuts() { activeRef?.get()?.reloadShortcuts() }
        fun refreshCrosshair() { activeRef?.get()?.reloadCrosshairAsync() }
        fun refreshQuickTools() { activeRef?.get()?.reloadQuickToolsAsync() }
        fun refreshTheme() { activeRef?.get()?.let { s -> if (s.isInit) s.serviceScope.launch { if (s.isInit) { s.styleEdgeHandle(); s.floatingAppWindowManager?.refreshTheme() } } } }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var telemetryCollector: TelemetryCollector; private lateinit var windowManager: WindowManager
    private lateinit var touchEngine: TouchEngine; private lateinit var touchOverlayManager: TouchOverlayManager
    private var floatingAppWindowManager: FloatingAppWindowManager? = null
    private var crosshairOverlayManager: CrosshairOverlayManager? = null
    private val kernelTuner = KernelTuner(); private val telemetryBg = TelemetryAndBackgroundController()
    private var edgeHandleView: FrameLayout? = null; private var edgeHandleParams: WindowManager.LayoutParams? = null
    private var dualPanelContainer: FrameLayout? = null; private var dualPanelComposeView: ComposeView? = null
    private var sidebarBackHandler: (() -> Boolean)? = null; private var backCleanup: (() -> Unit)? = null
    private var collapseJob: Job? = null; private var refreshJob: Job? = null; private var recordJob: Job? = null
    private val recorderToken = Any()
    @Volatile private var recordingWanted = false
    private var mappingGeneration = 0L
    private val pendingCollapseCbs = mutableListOf<() -> Unit>(); private val tuningMutex = Mutex(); private val audioMutex = Mutex()
    private val lanes = HashMap<String, Pair<Long, Job?>>()
    @Volatile private var loadedMapPkg: String? = null; @Volatile private var boundGamePkg: String? = null; @Volatile private var isInit = false
    private val isLeftEdge = mutableStateOf(true); private val isExpanded = mutableStateOf(false)
    private val controlState = mutableStateOf(SidebarControlState()); private val brightnessFlow = MutableStateFlow(0.7f); private val volumeFlow = MutableStateFlow(0.5f)
    private val lifecycleReg = LifecycleRegistry(this); private val savedStateCtrl = SavedStateRegistryController.create(this); private val _vmStore = ViewModelStore()
    override val lifecycle: Lifecycle get() = lifecycleReg; override val savedStateRegistry: SavedStateRegistry get() = savedStateCtrl.savedStateRegistry; override val viewModelStore: ViewModelStore get() = _vmStore
    override fun onCreate() {
        super.onCreate()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("overlay_game_sidebar", "In-Game Floating Sidebar", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, 1001, NotificationCompat.Builder(this, "overlay_game_sidebar").setContentTitle("Game Space Sidebar Active").setContentText("Swipe edge handle for controls & quick tools").setSmallIcon(android.R.drawable.ic_menu_info_details).setOngoing(true).build(), fgsType)
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return }
        isRunning = true; _isRunningFlow.value = true; activeRef = WeakReference(this); boundGamePkg = GameDetectorService.activeGamePackage?.trim()?.takeIf { it.isNotEmpty() }; LiveLogger.i(TAG, "overlay onCreate pkg=$boundGamePkg")
        ThemeManager.init(this); savedStateCtrl.performRestore(null); lifecycleReg.handleLifecycleEvent(Lifecycle.Event.ON_CREATE); lifecycleReg.handleLifecycleEvent(Lifecycle.Event.ON_START)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager; telemetryCollector = TelemetryCollector(serviceScope, applicationContext)
        floatingAppWindowManager = FloatingAppWindowManager(applicationContext)
        crosshairOverlayManager = CrosshairOverlayManager(applicationContext)
        touchEngine = TouchEngine({ touchOverlayManager.getDisplayMetrics() }, { touchOverlayManager.getProfileBounds() })
        touchOverlayManager = TouchOverlayManager(applicationContext, touchEngine).apply { setListener(object : TouchOverlayManager.Listener { override fun onMappingStateChanged(nodeCount: Int, isEditing: Boolean, isVisible: Boolean, targetPreviewEnabled: Boolean) {
            val wasEd = controlState.value.isMappingEditMode; controlState.value = controlState.value.copy(mappingNodeCount = nodeCount, isMappingEditMode = isEditing, isMappingEnabled = isVisible, isTargetPreviewEnabled = targetPreviewEnabled); if (wasEd && !isEditing) persistActiveNodesAsync()
        } }) }
        val edge = GameConfigManager.getSidebarEdge(this); isLeftEdge.value = (edge != "right"); controlState.value = controlState.value.copy(edgeSide = edge)
        if (!attachEdgeHandleWindow()) { stopSelf(); return }
        isInit = true; loadInitialMappingAsync(); refreshLiveStateAsync()
        touchEngine.getInjectorErrorFlow()?.let { f -> serviceScope.launch { f.collect { if (isInit && ::touchOverlayManager.isInitialized) touchOverlayManager.onInjectorErrorChanged(it) } } }
        serviceScope.launch { GameDetectorService.activeGamePackageFlow.drop(1).collect { pkg -> boundGamePkg = pkg?.trim()?.takeIf { it.isNotEmpty() }; refreshLiveStateAsync(); if (::touchOverlayManager.isInitialized && curMapPkg() != loadedMapPkg) loadInitialMappingAsync() } }
        serviceScope.launch { SidebarToolsController.isRecording.collect { rec -> if (isInit) applyEdgeHandleRecordingAlpha(rec || recordingWanted) } }
        serviceScope.launch(Dispatchers.IO) {
            recorder.monitorStatus {
                try {
                    SidebarToolsController.checkRecordingStatus(applicationContext)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Recording status check failed", e)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (isInit) intent?.getStringExtra(EXTRA_GAME_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() && it != boundGamePkg }?.let { boundGamePkg = it; refreshLiveStateAsync(); if (::touchOverlayManager.isInitialized && curMapPkg() != loadedMapPkg) loadInitialMappingAsync() }
        return START_NOT_STICKY
    }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); if (isInit) { repositionEdgeHandle(); touchOverlayManager.onConfigurationChanged(); floatingAppWindowManager?.onConfigurationChanged(); crosshairOverlayManager?.onConfigurationChanged() } }
    override fun onBind(intent: Intent?): IBinder? = null
    private fun detachView(view: View?) { val v = view ?: return; if (::windowManager.isInitialized && v.isAttachedToWindow) try { windowManager.removeViewImmediate(v) } catch (_: IllegalArgumentException) {} }
    private fun unregisterBackCallback() { backCleanup?.invoke(); backCleanup = null; sidebarBackHandler = null }
    @SuppressLint("ClickableViewAccessibility", "RtlHardcoded")
    private fun attachEdgeHandleWindow(): Boolean {
        val dispH = resources.displayMetrics.heightPixels.coerceAtLeast(480); val isLeft = isLeftEdge.value; val d = resources.displayMetrics.density; fun dp(v: Float) = (v * d + 0.5f).toInt().coerceAtLeast(1)
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, TouchOverlayManager.resolveOverlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or (if (isLeft) Gravity.LEFT else Gravity.RIGHT); y = (dispH * GameConfigManager.getSidebarHandleYFraction(this@FloatingOverlayService)).toInt(); layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        val pill = FrameLayout(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE }; addView(View(this@FloatingOverlayService).apply { background = GradientDrawable().apply { shape = GradientDrawable.RECTANGLE } }, FrameLayout.LayoutParams(dp(2.5f), dp(28f), Gravity.CENTER)) }
        val handle = FrameLayout(this).apply {
            minimumWidth = dp(18f); minimumHeight = dp(92f); addView(pill, FrameLayout.LayoutParams(dp(7f), dp(64f)))
            val excl = Rect(); val list = listOf(excl); var lw = -1; var lh = -1
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> if (v.width > 0 && v.height > 0 && (v.width != lw || v.height != lh)) { lw = v.width; lh = v.height; excl.set(0, 0, lw, lh); v.systemGestureExclusionRects = list } }
        }
        var initY = 0; var downX = 0f; var downY = 0f; var drag = false; var opened = false
        handle.setOnTouchListener { _, ev ->
            val p = edgeHandleParams ?: return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { initY = p.y; downX = ev.rawX; downY = ev.rawY; drag = false; opened = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX; val dy = ev.rawY - downY; val inward = if (isLeftEdge.value) dx > 12f * d else dx < -12f * d
                    if (!opened && !drag && inward && abs(dx) > abs(dy)) { opened = true; expandSidebar(); return@setOnTouchListener true }
                    if (!opened && (drag || abs(dy) > 6f * d)) { drag = true; val h = resources.displayMetrics.heightPixels.coerceAtLeast(480); p.y = (initY + dy.toInt()).coerceIn((h * 0.02f).toInt(), (h * 0.82f).toInt()); runCatching { windowManager.updateViewLayout(edgeHandleView, p) } }; true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (drag) {
                        val fraction = (p.y.toFloat() / resources.displayMetrics.heightPixels.coerceAtLeast(480)).coerceIn(0.02f, 0.85f)
                        enqueue("handle") { ctx -> GameConfigManager.setSidebarHandleYFraction(ctx, fraction) }
                    } else if (!opened && ev.actionMasked == MotionEvent.ACTION_UP && abs(ev.rawX - downX) < 9f * d && abs(ev.rawY - downY) < 9f * d) {
                        expandSidebar()
                    }
                    true
                }
                else -> false
            }
        }
        return try { windowManager.addView(handle, params); edgeHandleView = handle; edgeHandleParams = params; styleEdgeHandle(); true } catch (e: Exception) { Log.e(TAG, "Edge handle failed: ${e.message}"); false }
    }

    private fun expandSidebar() {
        if (!isInit) return
        if (recordingWanted && recordJob?.isActive != true) {
            // Reopening cancels a pending start queued in the collapse callback.
            recordingWanted = false
            applyEdgeHandleRecordingAlpha(SidebarToolsController.isRecording.value)
        }
        collapseJob?.cancel(); collapseJob = null; pendingCollapseCbs.clear()
        if (dualPanelContainer == null && !attachDualPanelWindow()) { edgeHandleView?.visibility = View.VISIBLE; telemetryCollector.stop(); if (::touchOverlayManager.isInitialized) touchOverlayManager.setSidebarExpanded(false); isExpanded.value = false; return }
        if (::touchOverlayManager.isInitialized) touchOverlayManager.setSidebarExpanded(true); edgeHandleView?.visibility = View.GONE; telemetryCollector.start(1000L); refreshLiveStateAsync(); isExpanded.value = true; LiveLogger.i(TAG, "sidebar expanded pkg=$boundGamePkg")
    }
    private fun collapseSidebar(afterCollapsed: (() -> Unit)? = null) {
        if (!isInit) { afterCollapsed?.invoke(); return }
        if (dualPanelContainer == null && !isExpanded.value) { afterCollapsed?.invoke(); if (::touchOverlayManager.isInitialized) touchOverlayManager.setSidebarExpanded(false); return }
        if (afterCollapsed != null) pendingCollapseCbs.add(afterCollapsed); unregisterBackCallback(); isExpanded.value = false; telemetryCollector.stop()
        if (collapseJob?.isActive == true) return
        collapseJob = serviceScope.launch { try { delay(200L); detachDualPanelWindow(); edgeHandleView?.visibility = View.VISIBLE; pendingCollapseCbs.toList().also { pendingCollapseCbs.clear() }.forEach { it() }; if (::touchOverlayManager.isInitialized) touchOverlayManager.setSidebarExpanded(false) } finally { collapseJob = null } }
    }
    private fun handleBack(): Boolean = (sidebarBackHandler?.invoke() == true).also { if (!it) collapseSidebar() }.let { true }
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun installOnBackInvoked(target: View): () -> Unit {
        val cb = OnBackInvokedCallback { handleBack() }; var disp: OnBackInvokedDispatcher? = null
        val l = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.findOnBackInvokedDispatcher()?.let { runCatching { it.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb); disp = it } } }
            override fun onViewDetachedFromWindow(v: View) { runCatching { disp?.unregisterOnBackInvokedCallback(cb) }; disp = null }
        }
        target.addOnAttachStateChangeListener(l); return { target.removeOnAttachStateChangeListener(l); runCatching { disp?.unregisterOnBackInvokedCallback(cb) }; disp = null }
    }
    @SuppressLint("RtlHardcoded")
    private fun attachDualPanelWindow(): Boolean {
        @Suppress("DEPRECATION")
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, TouchOverlayManager.resolveOverlayWindowType(), WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT; softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        val wrapper = object : FrameLayout(this) { override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
            if (ev.keyCode == KeyEvent.KEYCODE_BACK) { if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) { keyDispatcherState?.startTracking(ev, this); return true }; if (ev.action == KeyEvent.ACTION_UP && !ev.isCanceled) return handleBack(); return true }
            return super.dispatchKeyEvent(ev)
        } }.apply { isFocusableInTouchMode = true; setViewTreeLifecycleOwner(this@FloatingOverlayService); setViewTreeSavedStateRegistryOwner(this@FloatingOverlayService); setViewTreeViewModelStoreOwner(this@FloatingOverlayService) }
        val cleanup = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) installOnBackInvoked(wrapper) else null
        val compose = ComposeView(this).apply {
            setViewTreeLifecycleOwner(this@FloatingOverlayService); setViewTreeSavedStateRegistryOwner(this@FloatingOverlayService); setViewTreeViewModelStoreOwner(this@FloatingOverlayService)
            setContent { GameBoosterTheme {
                val gyro by GyroBoostController.isLocked.collectAsState(); val rec by SidebarToolsController.isRecording.collectAsState()
                DualSidebarOverlay(
                    visible = isExpanded.value, telemetryFlow = telemetryCollector.telemetry, gyroHzFlow = GyroBoostController.measuredHz, brightnessFlow = brightnessFlow, volumeFlow = volumeFlow,
                    state = controlState.value.copy(isGyroLockActive = gyro, isRecording = rec), onDismiss = remember { { collapseSidebar() } },
                    onSelectPerfLevel = remember { ::handlePerfLevel }, onSelectRefreshRate = remember { ::handleRefreshRate },
                    onSaturationChange = remember { ::handleSaturationChange }, onSaturationCommit = remember { ::handleSaturationCommit },
                    onTouchProfileChange = remember { { p -> controlState.value = controlState.value.copy(touchProfile = p) } }, onTouchProfileCommit = remember { ::handleTouchCommit },
                    onToggleGyroLock = remember { { en -> enqueue("gyro") { ctx -> resolveActivePkg(ctx, true)?.let { GameConfigManager.setAppGyroLockEnabled(ctx, it, en) }; GyroBoostController.setGameSessionLock(ctx, en) } } },
                    onToggleBypassCharging = remember { ::handleBypass }, onToggleThermalDisabled = remember { ::handleThermalToggle }, onCleanRam = remember { ::handleCleanRam },
                    onToggleDnd = remember { { en -> controlState.value = controlState.value.copy(isDndEnabled = en); enqueue("dnd") { SidebarToolsController.setDndEnabled(en) } } },
                    onToggleRecord = remember { ::handleRecord }, onTakeScreenshot = remember { { collapseAndIo(120L) { SidebarToolsController.captureCleanScreenshot(it) } } },
                    onToggleMute = remember { { m -> controlState.value = controlState.value.copy(isMuted = m); enqueue("audio", audioMutex) { val nv = SidebarToolsController.setMediaMuted(it, m); withContext(Dispatchers.Main) { if (isInit) { volumeFlow.value = nv; controlState.value = controlState.value.copy(isMuted = m || nv <= 0f) } } } } },
                    onToggleCrosshair = remember { ::handleToggleCrosshair },
                    onUpdateCrosshairConfig = remember { ::handleUpdateCrosshairConfig },
                    onBrightnessChange = remember { { f -> val sf = if (f.isFinite()) f.coerceIn(0.05f, 1f) else brightnessFlow.value; brightnessFlow.value = sf; enqueue("bright", debounceMs = 40L) { SidebarToolsController.setBrightnessFraction(sf, it) } } },
                    onVolumeChange = remember { { f -> val sf = if (f.isFinite()) f.coerceIn(0f, 1f) else volumeFlow.value; volumeFlow.value = sf; enqueue("audio", audioMutex) { val m = SidebarToolsController.setVolumeFraction(it, sf); withContext(Dispatchers.Main) { if (isInit && controlState.value.isMuted != m) controlState.value = controlState.value.copy(isMuted = m) } } } },
                    onLaunchFloatingApp = remember { ::handleLaunchFloatingApp },
                    onSetMappingEnabled = remember { { en ->
                        runMapping({ c, p ->
                            JsonProfileManager.setMappingEnabledForGame(c, p, en)
                            JsonProfileManager.loadStore(c, p)
                        }) { s ->
                            touchOverlayManager.setOverlayVisibility(en)
                            applyMapStore(s)
                            if (en) collapseSidebar()
                        }
                    } },
                    onEnterMappingEdit = remember { { enterEdit(null) } }, onEditProfileOnScreen = remember { ::enterEditForProfile }, onAddMappingNode = remember { { enterEdit(it) } },
                    onSelectMappingProfile = remember { { id -> runMapping({ c, p -> JsonProfileManager.selectActiveProfile(c, p, id) }) { displayProfile(it) } } },
                    onCreateMappingProfile = remember { { name -> val (w, h) = touchOverlayManager.getScreenBounds(); runMapping({ c, p -> JsonProfileManager.createProfile(c, p, name, w, h) }) { displayProfile(it) } } },
                    onRenameMappingProfile = remember { { id, name -> runMapping({ c, p -> JsonProfileManager.renameProfile(c, p, id, name) }) } },
                    onSaveMappingProfile = remember { { id -> persistActiveNodesAsync(id, activate = true) } },
                    onDeleteMappingProfile = remember { { id ->
                        val pkg = curMapPkg()
                        runMapping({ c, p -> JsonProfileManager.deleteProfile(c, p, id) }, pkg) { store ->
                            if (store.profiles.none { it.id == id }) drafts.forget(pkg, id)
                            if (controlState.value.activeMappingProfileId == id) displayProfile(store) else applyMapStore(store)
                        }
                    } },
                    onClearMappingNodes = remember { { touchOverlayManager.clearAllNodes(); persistActiveNodesAsync() } }, onToggleMappingTargetPreview = remember { { touchOverlayManager.setTargetPreviewEnabled(it) } }, onRegisterBackHandler = remember { { h -> sidebarBackHandler = h } }
                )
            } }
        }
        wrapper.addView(compose, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        return try { windowManager.addView(wrapper, params); backCleanup = cleanup; dualPanelComposeView = compose; dualPanelContainer = wrapper; if (lifecycleReg.currentState == Lifecycle.State.STARTED) lifecycleReg.handleLifecycleEvent(Lifecycle.Event.ON_RESUME); wrapper.requestFocus(); true }
        catch (e: Exception) { cleanup?.invoke(); sidebarBackHandler = null; compose.disposeComposition(); Log.e(TAG, "Dual panel failed: ${e.message}"); false }
    }

    private fun detachDualPanelWindow() { unregisterBackCallback(); if (lifecycleReg.currentState == Lifecycle.State.RESUMED) lifecycleReg.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE); dualPanelComposeView?.disposeComposition(); dualPanelComposeView = null; detachView(dualPanelContainer); dualPanelContainer = null; if (isInit) _vmStore.clear(); clearAppIconBitmapCache() }
    private fun resolveActivePkg(ctx: Context = applicationContext, allowRoot: Boolean = false): String? {
        GameDetectorService.activeGamePackage?.trim()?.takeIf { it.isNotEmpty() }?.let { boundGamePkg = it; return it }; boundGamePkg?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val p = GameConfigManager.getActiveSessionPackage(ctx) ?: return null; if (GameDetectorService.isRunning) return p
        if (allowRoot && RootManager.isRootGranted()) { if (GameDetectorService.isPackageVisibleOrResumedTaskViaRoot(p)) return p; GameConfigManager.clearActiveSession(ctx) }; return null
    }
    private fun curMapPkg() = resolveActivePkg(applicationContext) ?: "global"
    private fun applyMapStore(s: GameMappingStore) { val a = s.activeProfile(); controlState.value = controlState.value.copy(mappingProfiles = s.profiles, activeMappingProfileId = a.id, activeMappingProfileName = a.name) }
    private fun guardPerf(ptb: Boolean, perf: String) = if (ptb && perf != "powersave") perf else if (ptb) "balanced" else "powersave"
    private fun enqueue(lane: String, mutex: Mutex? = null, debounceMs: Long = 0L, block: suspend (Context) -> Unit) {
        val appCtx = applicationContext
        val (gen, prev) = synchronized(lanes) {
            val previous = lanes[lane]
            val next = ((previous?.first ?: 0L) + 1L) to previous?.second
            lanes[lane] = next
            next
        }
        fun isLatest() = synchronized(lanes) { lanes[lane]?.first == gen }
        val job = serviceScope.launch(Dispatchers.IO) {
            try {
                if (debounceMs > 0L) delay(debounceMs)
                prev?.join()
                if (!isLatest()) return@launch
                if (mutex == null) block(appCtx)
                else mutex.withLock { if (isLatest()) block(appCtx) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Sidebar setting failed: $lane", e)
                withContext(Dispatchers.Main) {
                    if (!isInit || !isLatest()) return@withContext
                    Toast.makeText(appCtx, "Could not save sidebar setting", Toast.LENGTH_SHORT).show()
                    when (lane) {
                        "handle" -> repositionEdgeHandle()
                        "crosshair" -> reloadCrosshairAsync()
                        // Thermal changes are applied to the kernel before saving the preference.
                        "thermal" -> controlState.value = controlState.value.copy(
                            isThermalDisabled = GameDetectorService.sessionThermalBypassApplied
                        )
                        else -> refreshLiveStateAsync()
                    }
                }
            }
        }
        synchronized(lanes) { if (lanes[lane]?.first == gen) lanes[lane] = gen to job }
    }
    private fun syncStandaloneGuard(appCtx: Context, activePkg: String?, perf: String, bypass: Boolean, tb: Boolean): Boolean {
        val standalone = (activePkg == null && GameDetectorService.activeGamePackage == null)
        if (!isInit || activeRef?.get() !== this) {
            if (standalone) { hasStandaloneTuningActive = false; GameDetectorService.notifyStandaloneOverlayStopped(); GameDetectorService.processCleanupScope.launch { runCatching { GameDetectorService.sessionLifecycleMutex.withLock { if (GameDetectorService.activeGamePackage == null && GameDetectorService.pendingManualLaunchPackage == null && activeRef?.get() == null) { SidebarToolsController.restoreSessionToolOverrides(); KernelTuner().restoreDefaultMode(appCtx) } } } } }
            return true
        }
        if (standalone) hasStandaloneTuningActive = true; GameDetectorService.notifySidebarTuningApplied(appCtx, perf, bypass, tb); return false
    }
    private fun refreshLiveStateAsync() {
        if (!isInit) return; val appCtx = applicationContext; refreshJob?.cancel()
        refreshJob = serviceScope.launch(Dispatchers.IO) { runCatching {
            val pkg = resolveActivePkg(appCtx, true)
            val prefs = GameConfigManager.globalPreferences(appCtx)
            val profile = pkg?.let { GameConfigManager.resolveGameProfile(appCtx, it) }
            val bypass = kernelTuner.power.isBypassActive()
            val snap = SidebarToolsController.readSnapshot(appCtx)
            val ram = telemetryBg.getAvailableRamMb()
            val shortcuts = loadShortcutsSync(appCtx)
            withContext(Dispatchers.Main) {
                if (!isInit || (pkg ?: "global") != curMapPkg()) return@withContext
                brightnessFlow.value = snap.brightnessFraction
                volumeFlow.value = snap.volumeFraction
                val c = controlState.value
                crosshairOverlayManager?.updateConfig(prefs.crosshairConfig)
                controlState.value = c.copy(
                    perfLevel = profile?.perfLevel ?: if (prefs.isGlobalCpuLockEnabled) "extreme" else "balanced",
                    refreshRate = profile?.refreshRate ?: 120, saturationBoost = profile?.saturationBoost ?: c.saturationBoost,
                    touchProfile = profile?.touchProfile ?: prefs.globalTouchProfile, isBypassCharging = bypass,
                    isThermalDisabled = prefs.isThermalBypassEnabled, isDndEnabled = snap.isDndEnabled, isMuted = snap.isMuted,
                    isRecording = snap.isRecording, availableRamMb = ram, edgeSide = prefs.sidebarEdgeSide,
                    shortcutApps = shortcuts, crosshairConfig = prefs.crosshairConfig, rightPanelTools = prefs.rightPanelTools
                )
            }
        }.onFailure { if (it is CancellationException) throw it; Log.w(TAG, "refreshLiveState: ${it.message}") } }
    }
    private fun reloadShortcuts() { if (isInit) serviceScope.launch(Dispatchers.IO) { runCatching { val l = loadShortcutsSync(applicationContext); withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(shortcutApps = l) } } } }
    private fun reloadCrosshairAsync() { if (isInit) serviceScope.launch(Dispatchers.IO) { runCatching { val cfg = GameConfigManager.getCrosshairConfig(applicationContext); withContext(Dispatchers.Main) { if (isInit) { controlState.value = controlState.value.copy(crosshairConfig = cfg); crosshairOverlayManager?.updateConfig(cfg) } } } } }
    private fun reloadQuickToolsAsync() { if (isInit) serviceScope.launch(Dispatchers.IO) { runCatching { val tools = GameConfigManager.getRightPanelTools(applicationContext); withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(rightPanelTools = tools) } } } }
    private fun handleToggleCrosshair() {
        val next = controlState.value.crosshairConfig.let { it.copy(enabled = !it.enabled) }.normalized()
        controlState.value = controlState.value.copy(crosshairConfig = next)
        crosshairOverlayManager?.updateConfig(next)
        enqueue("crosshair") { ctx -> GameConfigManager.saveCrosshairConfig(ctx, next) }
    }
    private fun handleUpdateCrosshairConfig(config: CrosshairConfig) {
        val next = config.normalized()
        controlState.value = controlState.value.copy(crosshairConfig = next)
        crosshairOverlayManager?.updateConfig(next)
        enqueue("crosshair", debounceMs = 45L) { ctx -> GameConfigManager.saveCrosshairConfig(ctx, next) }
    }
    private fun loadShortcutsSync(ctx: Context) = GameConfigManager.getSidebarShortcutPackages(ctx).mapNotNull { p -> runCatching { SidebarShortcutApp(p, ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(p, 0)).toString()) }.getOrNull() }
    private fun handlePerfLevel(level: String) {
        val norm = GameConfigManager.normalizePerfLevel(level); val snap = controlState.value.copy(perfLevel = norm); controlState.value = snap
        enqueue("perf", tuningMutex) { ctx ->
            val pkg = resolveActivePkg(ctx, true)?.also { GameConfigManager.setGamePerfLevel(ctx, it, norm) }; val tb = GameConfigManager.isThermalBypassEnabled(ctx)
            kernelTuner.applyExtremeMode(
                enableCpuLock = norm == "extreme",
                touchProfile = if (pkg != null) GameConfigManager.getCustomTouchProfile(ctx, pkg) else snap.touchProfile,
                enableBypassCharging = if (pkg != null) GameConfigManager.isAppBypassCharging(ctx, pkg) else snap.isBypassCharging,
                enableThermalBypass = tb,
                enableFpsgoBypass = if (pkg != null) GameConfigManager.isAppFpsgoDisabled(ctx, pkg) else true,
                enableGyroLock = if (pkg != null) GameConfigManager.isAppGyroLockEnabled(ctx, pkg) else snap.isGyroLockActive,
                perfLevel = norm,
                refreshRate = if (pkg != null) GameConfigManager.getGameRefreshRate(ctx, pkg) else snap.refreshRate,
                context = ctx,
                saturationBoost = if (pkg != null) GameConfigManager.getGameSaturation(ctx, pkg) else snap.saturationBoost
            )
            val actual = kernelTuner.power.isBypassActive(); if (!syncStandaloneGuard(ctx, pkg, norm, actual, tb)) withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(isBypassCharging = actual) }
        }
    }
    private fun handleRefreshRate(hz: Int) { val safeHz = GameConfigManager.normalizeRefreshRate(hz); val pSnap = controlState.value.perfLevel; controlState.value = controlState.value.copy(refreshRate = safeHz); enqueue("hz", tuningMutex) { ctx -> val pkg = resolveActivePkg(ctx, true)?.also { GameConfigManager.setGameRefreshRate(ctx, it, safeHz) }; if (kernelTuner.setDisplayRefreshRate(safeHz, ctx) && pkg == null && GameDetectorService.activeGamePackage == null) { val ptb = GameDetectorService.sessionThermalBypassApplied; syncStandaloneGuard(ctx, null, guardPerf(ptb, pSnap), kernelTuner.power.isBypassActive(), ptb) } } }
    private fun handleSaturationChange(level: Float) {
        val safe = KernelTuner.sanitizeSaturation(level); val pSnap = controlState.value.perfLevel; controlState.value = controlState.value.copy(saturationBoost = safe)
        enqueue("sat", tuningMutex, 45L) { ctx ->
            if (kernelTuner.setDisplaySaturation(safe, ctx) && safe > 1.005f) {
                val pkg = resolveActivePkg(ctx, true)
                if (pkg == null && GameDetectorService.activeGamePackage == null) { val ptb = GameDetectorService.sessionThermalBypassApplied; syncStandaloneGuard(ctx, null, guardPerf(ptb, pSnap), kernelTuner.power.isBypassActive(), ptb) }
            }
        }
    }
    private fun handleSaturationCommit(level: Float) {
        val safe = KernelTuner.sanitizeSaturation(level); val pSnap = controlState.value.perfLevel; controlState.value = controlState.value.copy(saturationBoost = safe)
        enqueue("sat", tuningMutex) { ctx ->
            val pkg = resolveActivePkg(ctx, true)?.also { GameConfigManager.setGameSaturation(ctx, it, safe) }
            if (kernelTuner.setDisplaySaturation(safe, ctx) && safe > 1.005f && pkg == null && GameDetectorService.activeGamePackage == null) {
                val ptb = GameDetectorService.sessionThermalBypassApplied; syncStandaloneGuard(ctx, null, guardPerf(ptb, pSnap), kernelTuner.power.isBypassActive(), ptb)
            }
        }
    }
    private fun handleTouchCommit(profile: TouchProfile) { controlState.value = controlState.value.copy(touchProfile = profile); enqueue("touch", tuningMutex, 40L) { ctx -> val pkg = resolveActivePkg(ctx, true); if (pkg != null) { GameConfigManager.saveCustomTouchProfile(ctx, pkg, profile); kernelTuner.touch.applyTouchProfile(profile, ctx) } else GameConfigManager.saveGlobalTouchProfile(ctx, profile) } }
    private fun handleBypass(enable: Boolean) {
        val perfSnap = controlState.value.perfLevel; controlState.value = controlState.value.copy(isBypassCharging = enable)
        enqueue("bypass", tuningMutex) { ctx ->
            if (enable) KernelTuner.ensureSnapshot(ctx); val pkg = resolveActivePkg(ctx, true)?.also { GameConfigManager.setAppBypassCharging(ctx, it, enable) }
            val active = kernelTuner.power.setBypassCharging(enable, GameConfigManager.getBatteryProtectionFloor(ctx), GameConfigManager.getThermalThresholdBattery(ctx) / 10f)
            if (active && pkg == null && GameDetectorService.activeGamePackage == null) { val ptb = GameDetectorService.sessionThermalBypassApplied; if (syncStandaloneGuard(ctx, null, guardPerf(ptb, perfSnap), true, ptb)) return@enqueue }
            withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(isBypassCharging = active) }
        }
    }
    private fun handleThermalToggle(disable: Boolean) {
        val perfSnap = controlState.value.perfLevel; controlState.value = controlState.value.copy(isThermalDisabled = disable)
        enqueue("thermal", tuningMutex) { ctx ->
            val pkg = resolveActivePkg(ctx, true)
            if (!kernelTuner.setThermalDisabled(disable, ctx)) {
                withContext(Dispatchers.Main) {
                    if (isInit) controlState.value = controlState.value.copy(isThermalDisabled = !disable)
                }
                return@enqueue
            }
            GameDetectorService.sessionThermalBypassApplied = disable
            if (disable && pkg == null && GameDetectorService.activeGamePackage == null) {
                if (syncStandaloneGuard(ctx, null, guardPerf(true, perfSnap), kernelTuner.power.isBypassActive(), true)) return@enqueue
            }
            GameConfigManager.setThermalBypassEnabled(ctx, disable)
            LiveLogger.i(TAG, "thermal disabled=$disable pkg=$pkg")
        }
    }
    private fun handleCleanRam() { if (controlState.value.isCleaningRam) return; controlState.value = controlState.value.copy(isCleaningRam = true); serviceScope.launch(Dispatchers.IO) { runCatching { val r = telemetryBg.clearBackgroundProcesses(); withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(isCleaningRam = false, lastReclaimedMb = r.freedMemMb, availableRamMb = r.availableRamMb) } }.onFailure { if (it is CancellationException) throw it; withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(isCleaningRam = false) } } } }
    private fun collapseAndIo(delayMs: Long, block: suspend (Context) -> Unit) { val ctx = applicationContext; collapseSidebar { if (isInit) serviceScope.launch(Dispatchers.IO) { runCatching { delay(delayMs); block(ctx) }.onFailure { if (it is CancellationException) throw it } } } }
    private fun handleLaunchFloatingApp(pkg: String) {
        val label = controlState.value.shortcutApps.firstOrNull { it.packageName == pkg }?.label
            ?: runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
        collapseAndIo(80L) { appCtx ->
            val mgr = floatingAppWindowManager
            if (mgr != null) {
                mgr.openApp(pkg, label) { fallbackPkg -> SidebarToolsController.launchFloatingApp(appCtx, fallbackPkg) }
            } else {
                SidebarToolsController.launchFloatingApp(appCtx, pkg)
            }
        }
    }
    private fun handleRecord() {
        val ctx = applicationContext
        if (recordingWanted || SidebarToolsController.isRecording.value) {
            recordingWanted = false
            recordJob?.cancel()
            recordJob = serviceScope.launch(Dispatchers.IO) {
                try {
                    recorder.stop(recorderToken) { SidebarToolsController.stopScreenRecord(ctx) }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Could not stop screen recording", e)
                }
                withContext(Dispatchers.Main) {
                    val running = SidebarToolsController.isRecording.value
                    applyEdgeHandleRecordingAlpha(running)
                    if (running) Toast.makeText(ctx, "Could not stop recording. Try again.", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if (recordJob?.isActive == true) return
        recordingWanted = true
        applyEdgeHandleRecordingAlpha(true)
        collapseSidebar {
            if (!isInit || !recordingWanted || recordJob?.isActive == true) return@collapseSidebar
            recordJob = serviceScope.launch(Dispatchers.IO) {
                delay(120L)
                val started = try {
                    recorder.start(recorderToken, { isInit && recordingWanted },
                        { SidebarToolsController.startScreenRecord(ctx) != null },
                        { SidebarToolsController.stopScreenRecord(ctx) })
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Could not start screen recording", e)
                    false
                }
                withContext(Dispatchers.Main) {
                    recordingWanted = false
                    applyEdgeHandleRecordingAlpha(SidebarToolsController.isRecording.value)
                    if (!started) Toast.makeText(ctx, "Could not start recording", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun runMapping(
        io: (Context, String) -> GameMappingStore?,
        pkg: String = curMapPkg(),
        loading: Boolean = false,
        savedDraft: MappingDraft? = null,
        onMain: (GameMappingStore) -> Unit = { applyMapStore(it) }
    ) {
        if (!loading && loadedMapPkg != pkg) return
        val generation = mappingGeneration
        val ctx = applicationContext
        // Queue on Main before dispatching IO so that an outgoing draft precedes the next load.
        GameDetectorService.processCleanupScope.launch(Dispatchers.Main.immediate) {
            try {
                mappingOpMutex.withLock {
                    val store = withContext(Dispatchers.IO) { io(ctx, pkg) }
                    if (store != null && savedDraft != null) drafts.saved(savedDraft)
                    if (store != null && isInit && generation == mappingGeneration && pkg == curMapPkg()) onMain(store)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "mapping: ${e.message}")
                android.widget.Toast.makeText(ctx, "Mapping profile operation failed", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun displayProfile(store: GameMappingStore) {
        val active = store.activeProfile()
        val draft = drafts.find(store.packageName, active.id)
        touchOverlayManager.loadNodes(draft?.nodes ?: active.nodes, draft?.width ?: active.baseWidthPx, draft?.height ?: active.baseHeightPx)
        loadedMapPkg = store.packageName
        applyMapStore(store)
    }

    private fun loadInitialMappingAsync() {
        val pkg = curMapPkg()
        // Hiding commits the live editor and snapshots the old owner before detaching it.
        touchOverlayManager.setOverlayVisibility(false)
        loadedMapPkg = null
        mappingGeneration++
        controlState.value = controlState.value.copy(mappingProfiles = emptyList(), activeMappingProfileId = "", activeMappingProfileName = "")
        var enabled = false
        runMapping({ c, p ->
            enabled = JsonProfileManager.isMappingEnabledForGame(c, p)
            JsonProfileManager.loadStore(c, p)
        }, pkg, loading = true) { store ->
            displayProfile(store)
            touchOverlayManager.setOverlayVisibility(enabled)
        }
    }

    private fun persistActiveNodesAsync(id: String = controlState.value.activeMappingProfileId, activate: Boolean = false) {
        val pkg = loadedMapPkg ?: return
        if (id.isBlank() || (activate && pkg != curMapPkg())) return
        val (w, h) = touchOverlayManager.getProfileBounds()
        val draft = MappingDraft(pkg, id, touchOverlayManager.getNodesSnapshot(), w, h)
        drafts.remember(draft)
        runMapping({ c, p ->
            JsonProfileManager.saveNodesToProfile(c, p, id, draft.nodes, w, h, activate)
        }, pkg, savedDraft = draft)
    }

    private fun enterEdit(addMode: ActionMode?) {
        val pkg = curMapPkg()
        val id = controlState.value.activeMappingProfileId
        runMapping({ c, p ->
            JsonProfileManager.setMappingEnabledForGame(c, p, true)
            JsonProfileManager.loadStore(c, p)
        }, pkg) {
            collapseSidebar {
                if (isInit && loadedMapPkg == pkg && curMapPkg() == pkg && controlState.value.activeMappingProfileId == id) {
                    touchOverlayManager.toggleEditMode(true)
                    if (addMode != null) touchOverlayManager.addNode(addMode)
                }
            }
        }
    }

    private fun enterEditForProfile(profileId: String) {
        if (profileId.isBlank() || profileId == controlState.value.activeMappingProfileId) { enterEdit(null); return }
        val pkg = curMapPkg()
        runMapping({ c, p ->
            JsonProfileManager.setMappingEnabledForGame(c, p, true)
            JsonProfileManager.selectActiveProfile(c, p, profileId)
        }, pkg) { store ->
            displayProfile(store)
            touchOverlayManager.setOverlayVisibility(true)
            collapseSidebar {
                if (isInit && loadedMapPkg == pkg && curMapPkg() == pkg && controlState.value.activeMappingProfileId == profileId)
                    touchOverlayManager.toggleEditMode(true)
            }
        }
    }
    private fun applyEdgeSide() { if (isInit) serviceScope.launch { if (isInit) { val e = GameConfigManager.getSidebarEdge(this@FloatingOverlayService); isLeftEdge.value = (e != "right"); controlState.value = controlState.value.copy(edgeSide = e); repositionEdgeHandle() } } }
    @SuppressLint("RtlHardcoded")
    private fun styleEdgeHandle() {
        val h = edgeHandleView ?: return; val left = isLeftEdge.value; val d = resources.displayMetrics.density; val m = (2f * d + 0.5f).toInt().coerceAtLeast(1); val o = 10f * d + 0.5f; val i = 2f * d + 0.5f; val sc = ThemeManager.buildM3DarkColorScheme(this, ThemeManager.currentColorMode); val pill = h.getChildAt(0) as? FrameLayout
        (pill?.layoutParams as? FrameLayout.LayoutParams)?.let { it.gravity = Gravity.CENTER_VERTICAL or (if (left) Gravity.LEFT else Gravity.RIGHT); it.leftMargin = if (left) m else 0; it.rightMargin = if (left) 0 else m; pill.layoutParams = it }
        (pill?.background as? GradientDrawable)?.apply { setColor(sc.surfaceContainerLow.copy(alpha = 0.85f).toArgb()); setStroke((d + 0.5f).toInt().coerceAtLeast(1), sc.primary.copy(alpha = 0.75f).toArgb()); cornerRadii = if (left) floatArrayOf(i, i, o, o, o, o, i, i) else floatArrayOf(o, o, i, i, i, i, o, o) }
        (pill?.getChildAt(0)?.background as? GradientDrawable)?.apply { cornerRadius = i; setColor(sc.primary.toArgb()) }
        pill?.alpha = if (SidebarToolsController.isRecording.value) 0f else 1f
        h.invalidate()
    }
    private fun applyEdgeHandleRecordingAlpha(isRecording: Boolean) {
        val h = edgeHandleView ?: return
        h.getChildAt(0)?.alpha = if (isRecording) 0f else 1f
        h.invalidate()
    }
    @SuppressLint("RtlHardcoded")
    private fun repositionEdgeHandle() { val p = edgeHandleParams ?: return; val h = edgeHandleView ?: return; styleEdgeHandle(); p.gravity = Gravity.TOP or (if (isLeftEdge.value) Gravity.LEFT else Gravity.RIGHT); p.y = (resources.displayMetrics.heightPixels.coerceAtLeast(480) * GameConfigManager.getSidebarHandleYFraction(this)).toInt(); runCatching { windowManager.updateViewLayout(h, p) } }
    override fun onDestroy() {
        isInit = false; super.onDestroy(); isRunning = false; _isRunningFlow.value = false; if (activeRef?.get() === this) activeRef = null; if (::telemetryCollector.isInitialized) telemetryCollector.stop(); LiveLogger.i(TAG, "overlay onDestroy")
        recordingWanted = false
        val noGame = GameDetectorService.activeGamePackage == null && GameDetectorService.pendingManualLaunchPackage == null
        val restoreStandalone = hasStandaloneTuningActive && noGame; val destroyGen = GameDetectorService.sessionGeneration.get()
        if (restoreStandalone) GameDetectorService.standaloneRestorePending.set(true); if (hasStandaloneTuningActive) { hasStandaloneTuningActive = false; GameDetectorService.notifyStandaloneOverlayStopped() }
        val appCtx = applicationContext
        if (::touchOverlayManager.isInitialized && touchOverlayManager.isInEditMode()) persistActiveNodesAsync()
        if (noGame) GyroBoostController.stopGameSession(); if (::touchOverlayManager.isInitialized) { touchOverlayManager.setListener(null); touchOverlayManager.destroy() }; if (::touchEngine.isInitialized) touchEngine.destroy()
        floatingAppWindowManager?.destroy(); floatingAppWindowManager = null
        crosshairOverlayManager?.destroy(); crosshairOverlayManager = null
        pendingCollapseCbs.clear(); synchronized(lanes) { lanes.values.forEach { it.second?.cancel() }; lanes.clear() }; serviceScope.cancel()
        detachDualPanelWindow(); detachView(edgeHandleView); edgeHandleView = null; edgeHandleParams = null
        if (lifecycleReg.currentState.isAtLeast(Lifecycle.State.CREATED)) lifecycleReg.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY); _vmStore.clear()
        GameDetectorService.processCleanupScope.launch {
            runCatching { recorder.stop(recorderToken) { SidebarToolsController.stopScreenRecord(appCtx) } }
            if (restoreStandalone || noGame) try { GameDetectorService.sessionLifecycleMutex.withLock { if (GameDetectorService.sessionGeneration.get() == destroyGen && GameDetectorService.activeGamePackage == null && GameDetectorService.pendingManualLaunchPackage == null && activeRef?.get() == null) { SidebarToolsController.restoreSessionToolOverrides(); if (restoreStandalone) KernelTuner().restoreDefaultMode(appCtx) } } } finally { if (restoreStandalone) GameDetectorService.standaloneRestorePending.set(false) }
        }
    }
}
