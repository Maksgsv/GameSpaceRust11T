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
import android.window.*
import androidx.annotation.RequiresApi
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.*
import androidx.lifecycle.*
import androidx.savedstate.*
import com.agate.gamebooster.kernel.*
import com.agate.gamebooster.mapping.*
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.model.*
import com.agate.gamebooster.root.RootManager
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
        private var activeRef: WeakReference<FloatingOverlayService>? = null
        fun clearStandaloneTuningFlag() { hasStandaloneTuningActive = false }
        fun refreshEdgePosition() { activeRef?.get()?.applyEdgeSide() }
        fun refreshShortcuts() { activeRef?.get()?.reloadShortcuts() }
        fun refreshTheme() { activeRef?.get()?.let { s -> if (s.isInit) s.serviceScope.launch { if (s.isInit) s.styleEdgeHandle() } } }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var telemetryCollector: TelemetryCollector; private lateinit var windowManager: WindowManager
    private lateinit var touchEngine: TouchEngine; private lateinit var touchOverlayManager: TouchOverlayManager
    private val kernelTuner = KernelTuner(); private val telemetryBg = TelemetryAndBackgroundController()
    private var edgeHandleView: FrameLayout? = null; private var edgeHandleParams: WindowManager.LayoutParams? = null
    private var dualPanelContainer: FrameLayout? = null; private var dualPanelComposeView: ComposeView? = null
    private var sidebarBackHandler: (() -> Boolean)? = null; private var backCleanup: (() -> Unit)? = null
    private var collapseJob: Job? = null; private var refreshJob: Job? = null; private var recordJob: Job? = null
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
        touchEngine = TouchEngine(UinputTouchInjector(applicationContext), { touchOverlayManager.getScreenBounds() }, { touchOverlayManager.getProfileBounds() })
        touchOverlayManager = TouchOverlayManager(applicationContext, touchEngine).apply { setListener(object : TouchOverlayManager.Listener { override fun onMappingStateChanged(nodeCount: Int, isEditing: Boolean, isVisible: Boolean, targetPreviewEnabled: Boolean) {
            val wasEd = controlState.value.isMappingEditMode; controlState.value = controlState.value.copy(mappingNodeCount = nodeCount, isMappingEditMode = isEditing, isMappingEnabled = isVisible, isTargetPreviewEnabled = targetPreviewEnabled); if (wasEd && !isEditing) persistActiveNodesAsync()
        } }) }
        val edge = GameConfigManager.getSidebarEdge(this); isLeftEdge.value = (edge != "right"); controlState.value = controlState.value.copy(edgeSide = edge)
        if (!attachEdgeHandleWindow()) { stopSelf(); return }
        isInit = true; loadInitialMappingAsync(); refreshLiveStateAsync()
        touchEngine.getInjectorErrorFlow()?.let { f -> serviceScope.launch { f.collect { if (isInit && ::touchOverlayManager.isInitialized) touchOverlayManager.onInjectorErrorChanged(it) } } }
        serviceScope.launch { GameDetectorService.activeGamePackageFlow.drop(1).collect { pkg -> boundGamePkg = pkg?.trim()?.takeIf { it.isNotEmpty() }; refreshLiveStateAsync(); if (::touchOverlayManager.isInitialized && curMapPkg() != loadedMapPkg) loadInitialMappingAsync() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (isInit) intent?.getStringExtra(EXTRA_GAME_PACKAGE)?.trim()?.takeIf { it.isNotEmpty() && it != boundGamePkg }?.let { boundGamePkg = it; refreshLiveStateAsync(); if (::touchOverlayManager.isInitialized && curMapPkg() != loadedMapPkg) loadInitialMappingAsync() }
        return START_NOT_STICKY
    }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); if (isInit) { repositionEdgeHandle(); touchOverlayManager.onConfigurationChanged() } }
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
                    if (drag) GameConfigManager.setSidebarHandleYFraction(this, (p.y.toFloat() / resources.displayMetrics.heightPixels.coerceAtLeast(480)).coerceIn(0.02f, 0.85f))
                    else if (!opened && ev.actionMasked == MotionEvent.ACTION_UP && abs(ev.rawX - downX) < 9f * d && abs(ev.rawY - downY) < 9f * d) expandSidebar(); true
                }
                else -> false
            }
        }
        return try { windowManager.addView(handle, params); edgeHandleView = handle; edgeHandleParams = params; styleEdgeHandle(); true } catch (e: Exception) { Log.e(TAG, "Edge handle failed: ${e.message}"); false }
    }

    private fun expandSidebar() {
        if (!isInit) return; collapseJob?.cancel(); collapseJob = null; pendingCollapseCbs.clear()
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
                    onTouchProfileChange = remember { { p -> controlState.value = controlState.value.copy(touchProfile = p) } }, onTouchProfileCommit = remember { ::handleTouchCommit },
                    onToggleGyroLock = remember { { en -> enqueue("gyro") { ctx -> resolveActivePkg(ctx, true)?.let { GameConfigManager.setAppGyroLockEnabled(ctx, it, en) }; GyroBoostController.setGameSessionLock(ctx, en) } } },
                    onToggleBypassCharging = remember { ::handleBypass }, onToggleThermalDisabled = remember { ::handleThermalToggle }, onCleanRam = remember { ::handleCleanRam },
                    onToggleDnd = remember { { en -> controlState.value = controlState.value.copy(isDndEnabled = en); enqueue("dnd") { SidebarToolsController.setDndEnabled(en) } } },
                    onToggleRecord = remember { ::handleRecord }, onTakeScreenshot = remember { { collapseAndIo(120L) { SidebarToolsController.captureCleanScreenshot(it) } } },
                    onToggleMute = remember { { m -> controlState.value = controlState.value.copy(isMuted = m); enqueue("audio", audioMutex) { val nv = SidebarToolsController.setMediaMuted(it, m); withContext(Dispatchers.Main) { if (isInit) { volumeFlow.value = nv; controlState.value = controlState.value.copy(isMuted = m || nv <= 0f) } } } } },
                    onBrightnessChange = remember { { f -> val sf = if (f.isFinite()) f.coerceIn(0.05f, 1f) else brightnessFlow.value; brightnessFlow.value = sf; enqueue("bright", debounceMs = 40L) { SidebarToolsController.setBrightnessFraction(sf, it) } } },
                    onVolumeChange = remember { { f -> val sf = if (f.isFinite()) f.coerceIn(0f, 1f) else volumeFlow.value; volumeFlow.value = sf; enqueue("audio", audioMutex) { val m = SidebarToolsController.setVolumeFraction(it, sf); withContext(Dispatchers.Main) { if (isInit && controlState.value.isMuted != m) controlState.value = controlState.value.copy(isMuted = m) } } } },
                    onLaunchFloatingApp = remember { { pkg -> collapseAndIo(80L) { SidebarToolsController.launchFloatingApp(it, pkg) } } },
                    onSetMappingEnabled = remember { { en -> runMapping({ c, p -> JsonProfileManager.setMappingEnabledForGame(c, p, en); JsonProfileManager.loadStore(c, p) }) { s -> val pr = s.activeProfile(); if (en && touchOverlayManager.getNodesSnapshot().isEmpty() && pr.nodes.isNotEmpty()) touchOverlayManager.loadNodes(pr.nodes, pr.baseWidthPx, pr.baseHeightPx); touchOverlayManager.setOverlayVisibility(en); applyMapStore(s); if (en) collapseSidebar() } } },
                    onEnterMappingEdit = remember { { enterEdit(null) } }, onAddMappingNode = remember { { enterEdit(it) } },
                    onSelectMappingProfile = remember { { id -> runMapping({ c, p -> JsonProfileManager.selectActiveProfile(c, p, id) }) { val a = it.activeProfile(); touchOverlayManager.loadNodes(a.nodes, a.baseWidthPx, a.baseHeightPx); applyMapStore(it) } } },
                    onCreateMappingProfile = remember { { name -> val (w, h) = touchOverlayManager.getScreenBounds(); runMapping({ c, p -> JsonProfileManager.createProfile(c, p, name, w, h) }) { val a = it.activeProfile(); touchOverlayManager.loadNodes(a.nodes, a.baseWidthPx, a.baseHeightPx); applyMapStore(it) } } },
                    onRenameMappingProfile = remember { { id, name -> runMapping({ c, p -> JsonProfileManager.renameProfile(c, p, id, name) }) } },
                    onSaveMappingProfile = remember { { id -> val n = touchOverlayManager.getNodesSnapshot(); val (w, h) = touchOverlayManager.getProfileBounds(); runMapping({ c, p -> JsonProfileManager.saveNodesToProfile(c, p, id, n, w, h, true) }) } },
                    onDeleteMappingProfile = remember { { id -> val wasAct = controlState.value.activeMappingProfileId == id; runMapping({ c, p -> JsonProfileManager.deleteProfile(c, p, id) }) { if (wasAct && it.profiles.none { pr -> pr.id == id }) { val a = it.activeProfile(); touchOverlayManager.loadNodes(a.nodes, a.baseWidthPx, a.baseHeightPx) }; applyMapStore(it) } } },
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
        val appCtx = applicationContext; val (gen, prev) = synchronized(lanes) { val n = (lanes[lane]?.first ?: 0L) + 1L; val old = lanes[lane]?.second; lanes[lane] = n to old; n to old }
        val job = serviceScope.launch(Dispatchers.IO) { try { if (debounceMs > 0L) delay(debounceMs); if (synchronized(lanes) { lanes[lane]?.first != gen }) return@launch; prev?.join(); if (synchronized(lanes) { lanes[lane]?.first != gen }) return@launch; if (mutex != null) mutex.withLock { block(appCtx) } else block(appCtx) } catch (ce: CancellationException) { throw ce } catch (e: Exception) { Log.w(TAG, "$lane: ${e.message}") } }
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
            val pkg = resolveActivePkg(appCtx, true); val perf = if (pkg != null) GameConfigManager.getGamePerfLevel(appCtx, pkg) else if (GameConfigManager.isGlobalCpuLockDefault(appCtx)) "extreme" else "balanced"
            val hz = if (pkg != null) GameConfigManager.getGameRefreshRate(appCtx, pkg) else 120; val tp = if (pkg != null) GameConfigManager.getCustomTouchProfile(appCtx, pkg) else GameConfigManager.getGlobalTouchProfile(appCtx)
            val bypass = kernelTuner.power.isBypassActive(); val thermalOff = GameConfigManager.isThermalBypassEnabled(appCtx); val snap = SidebarToolsController.readSnapshot(appCtx); val ram = telemetryBg.getAvailableRamMb()
            val edge = GameConfigManager.getSidebarEdge(appCtx); val shortcuts = loadShortcutsSync(appCtx); val mapPkg = pkg ?: "global"
            mappingOpMutex.withLock { val store = JsonProfileManager.loadStore(appCtx, mapPkg); val ap = store.activeProfile(); withContext(Dispatchers.Main) {
                if (!isInit || !::touchOverlayManager.isInitialized) return@withContext; brightnessFlow.value = snap.brightnessFraction; volumeFlow.value = snap.volumeFraction; val same = (mapPkg == curMapPkg()); val c = controlState.value
                controlState.value = c.copy(perfLevel = perf, refreshRate = hz, touchProfile = tp, isBypassCharging = bypass, isThermalDisabled = thermalOff, isDndEnabled = snap.isDndEnabled, isMuted = snap.isMuted, isRecording = snap.isRecording, availableRamMb = ram, edgeSide = edge, shortcutApps = shortcuts,
                    mappingProfiles = if (same) store.profiles else c.mappingProfiles, activeMappingProfileId = if (same) ap.id else c.activeMappingProfileId, activeMappingProfileName = if (same) ap.name else c.activeMappingProfileName,
                    mappingNodeCount = touchOverlayManager.getNodesSnapshot().size, isMappingEnabled = touchOverlayManager.isOverlayVisible(), isMappingEditMode = touchOverlayManager.isInEditMode(), isTargetPreviewEnabled = touchOverlayManager.isTargetPreviewEnabled())
            } }
        }.onFailure { if (it is CancellationException) throw it; Log.w(TAG, "refreshLiveState: ${it.message}") } }
    }
    private fun reloadShortcuts() { if (isInit) serviceScope.launch(Dispatchers.IO) { runCatching { val l = loadShortcutsSync(applicationContext); withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(shortcutApps = l) } } } }
    private fun loadShortcutsSync(ctx: Context) = GameConfigManager.getSidebarShortcutPackages(ctx).mapNotNull { p -> runCatching { SidebarShortcutApp(p, ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(p, 0)).toString()) }.getOrNull() }
    private fun handlePerfLevel(level: String) {
        val norm = GameConfigManager.normalizePerfLevel(level); val snap = controlState.value.copy(perfLevel = norm); controlState.value = snap
        enqueue("perf", tuningMutex) { ctx ->
            val pkg = resolveActivePkg(ctx, true)?.also { GameConfigManager.setGamePerfLevel(ctx, it, norm) }; val tb = GameConfigManager.isThermalBypassEnabled(ctx)
            kernelTuner.applyExtremeMode(norm == "extreme", if (pkg != null) GameConfigManager.getCustomTouchProfile(ctx, pkg) else snap.touchProfile, if (pkg != null) GameConfigManager.isAppBypassCharging(ctx, pkg) else snap.isBypassCharging, if (pkg != null) GameConfigManager.isAppGyroLockEnabled(ctx, pkg) else snap.isGyroLockActive, tb, if (pkg != null) GameConfigManager.isAppFpsgoDisabled(ctx, pkg) else true, norm, if (pkg != null) GameConfigManager.getGameRefreshRate(ctx, pkg) else snap.refreshRate, ctx)
            val actual = kernelTuner.power.isBypassActive(); if (!syncStandaloneGuard(ctx, pkg, norm, actual, tb)) withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(isBypassCharging = actual) }
        }
    }
    private fun handleRefreshRate(hz: Int) { val safeHz = GameConfigManager.normalizeRefreshRate(hz); val pSnap = controlState.value.perfLevel; controlState.value = controlState.value.copy(refreshRate = safeHz); enqueue("hz", tuningMutex) { ctx -> val pkg = resolveActivePkg(ctx, true)?.also { GameConfigManager.setGameRefreshRate(ctx, it, safeHz) }; if (kernelTuner.setDisplayRefreshRate(safeHz, ctx) && pkg == null && GameDetectorService.activeGamePackage == null) { val ptb = GameDetectorService.sessionThermalBypassApplied; syncStandaloneGuard(ctx, null, guardPerf(ptb, pSnap), kernelTuner.power.isBypassActive(), ptb) } } }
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
            GameConfigManager.setThermalBypassEnabled(ctx, disable)
            val ok = kernelTuner.setThermalDisabled(disable, ctx); val pkg = resolveActivePkg(ctx, true)
            if (ok) { GameDetectorService.sessionThermalBypassApplied = disable; LiveLogger.i(TAG, "thermal disabled=$disable pkg=$pkg") }
            if (disable && ok && pkg == null && GameDetectorService.activeGamePackage == null) { if (syncStandaloneGuard(ctx, null, guardPerf(true, perfSnap), kernelTuner.power.isBypassActive(), true)) return@enqueue }
            if (!ok) withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(isThermalDisabled = !disable) }
        }
    }
    private fun handleCleanRam() { if (controlState.value.isCleaningRam) return; controlState.value = controlState.value.copy(isCleaningRam = true); serviceScope.launch(Dispatchers.IO) { runCatching { val r = telemetryBg.clearBackgroundProcesses(); withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(isCleaningRam = false, lastReclaimedMb = r.freedMemMb, availableRamMb = r.availableRamMb) } }.onFailure { if (it is CancellationException) throw it; withContext(Dispatchers.Main) { if (isInit) controlState.value = controlState.value.copy(isCleaningRam = false) } } } }
    private fun collapseAndIo(delayMs: Long, block: suspend (Context) -> Unit) { val ctx = applicationContext; collapseSidebar { if (isInit) serviceScope.launch(Dispatchers.IO) { runCatching { delay(delayMs); block(ctx) }.onFailure { if (it is CancellationException) throw it } } } }
    private fun handleRecord() { if (recordJob?.isActive == true) return; val ctx = applicationContext; if (SidebarToolsController.isRecording.value) recordJob = serviceScope.launch(Dispatchers.IO) { runCatching { SidebarToolsController.stopScreenRecord(ctx) } } else collapseSidebar { if (isInit && recordJob?.isActive != true) recordJob = serviceScope.launch(Dispatchers.IO) { runCatching { delay(120L); SidebarToolsController.startScreenRecord() } } } }
    private fun runMapping(io: suspend (Context, String) -> GameMappingStore?, pkg: String = curMapPkg(), onMain: (GameMappingStore) -> Unit = { applyMapStore(it) }) { val ctx = applicationContext; serviceScope.launch(Dispatchers.IO) { try { mappingOpMutex.withLock { io(ctx, pkg)?.let { s -> withContext(Dispatchers.Main) { if (isInit && ::touchOverlayManager.isInitialized && pkg == curMapPkg()) onMain(s) } } } } catch (ce: CancellationException) { throw ce } catch (e: Exception) { Log.w(TAG, "mapping: ${e.message}") } } }
    private fun loadInitialMappingAsync() { val pkg = curMapPkg(); loadedMapPkg = pkg; var en = false; runMapping({ c, p -> en = JsonProfileManager.isMappingEnabledForGame(c, p); JsonProfileManager.loadStore(c, p) }, pkg) { s -> val pr = s.activeProfile(); touchOverlayManager.loadNodes(pr.nodes, pr.baseWidthPx, pr.baseHeightPx); touchOverlayManager.setOverlayVisibility(en); applyMapStore(s) } }
    private fun persistActiveNodesAsync() { val pkg = loadedMapPkg ?: curMapPkg(); val pid = controlState.value.activeMappingProfileId; val nodes = touchOverlayManager.getNodesSnapshot(); val (w, h) = touchOverlayManager.getProfileBounds(); runMapping({ c, p -> JsonProfileManager.saveNodesToProfile(c, p, pid, nodes, w, h, false) }, pkg) }
    private fun enterEdit(addMode: ActionMode?) { runMapping({ c, p -> JsonProfileManager.setMappingEnabledForGame(c, p, true); null }); collapseSidebar { if (isInit && ::touchOverlayManager.isInitialized) { touchOverlayManager.toggleEditMode(true); if (addMode != null) touchOverlayManager.addNode(addMode) } } }
    private fun applyEdgeSide() { if (isInit) serviceScope.launch { if (isInit) { val e = GameConfigManager.getSidebarEdge(this@FloatingOverlayService); isLeftEdge.value = (e != "right"); controlState.value = controlState.value.copy(edgeSide = e); repositionEdgeHandle() } } }
    @SuppressLint("RtlHardcoded")
    private fun styleEdgeHandle() {
        val h = edgeHandleView ?: return; val left = isLeftEdge.value; val d = resources.displayMetrics.density; val m = (2f * d + 0.5f).toInt().coerceAtLeast(1); val o = 10f * d + 0.5f; val i = 2f * d + 0.5f; val sc = ThemeManager.buildM3DarkColorScheme(this, ThemeManager.currentColorMode); val pill = h.getChildAt(0) as? FrameLayout
        (pill?.layoutParams as? FrameLayout.LayoutParams)?.let { it.gravity = Gravity.CENTER_VERTICAL or (if (left) Gravity.LEFT else Gravity.RIGHT); it.leftMargin = if (left) m else 0; it.rightMargin = if (left) 0 else m; pill.layoutParams = it }
        (pill?.background as? GradientDrawable)?.apply { setColor(sc.surfaceContainerLow.copy(alpha = 0.85f).toArgb()); setStroke((d + 0.5f).toInt().coerceAtLeast(1), sc.primary.copy(alpha = 0.75f).toArgb()); cornerRadii = if (left) floatArrayOf(i, i, o, o, o, o, i, i) else floatArrayOf(o, o, i, i, i, i, o, o) }
        (pill?.getChildAt(0)?.background as? GradientDrawable)?.apply { cornerRadius = i; setColor(sc.primary.toArgb()) }; h.invalidate()
    }
    @SuppressLint("RtlHardcoded")
    private fun repositionEdgeHandle() { val p = edgeHandleParams ?: return; val h = edgeHandleView ?: return; styleEdgeHandle(); p.gravity = Gravity.TOP or (if (isLeftEdge.value) Gravity.LEFT else Gravity.RIGHT); p.y = (resources.displayMetrics.heightPixels.coerceAtLeast(480) * GameConfigManager.getSidebarHandleYFraction(this)).toInt(); runCatching { windowManager.updateViewLayout(h, p) } }
    override fun onDestroy() {
        isInit = false; super.onDestroy(); isRunning = false; _isRunningFlow.value = false; if (activeRef?.get() === this) activeRef = null; if (::telemetryCollector.isInitialized) telemetryCollector.stop(); LiveLogger.i(TAG, "overlay onDestroy")
        val stopRec = SidebarToolsController.isRecording.value; val noGame = GameDetectorService.activeGamePackage == null && GameDetectorService.pendingManualLaunchPackage == null
        val restoreStandalone = hasStandaloneTuningActive && noGame; val destroyGen = GameDetectorService.sessionGeneration.get()
        if (restoreStandalone) GameDetectorService.standaloneRestorePending.set(true); if (hasStandaloneTuningActive) { hasStandaloneTuningActive = false; GameDetectorService.notifyStandaloneOverlayStopped() }
        val appCtx = applicationContext; val inEdit = ::touchOverlayManager.isInitialized && touchOverlayManager.isInEditMode()
        val editPkg = if (inEdit) (loadedMapPkg ?: curMapPkg()) else ""; val editProfId = if (inEdit) controlState.value.activeMappingProfileId else ""
        val editNodes = if (inEdit) touchOverlayManager.getNodesSnapshot() else emptyList(); val editBounds = if (inEdit) touchOverlayManager.getProfileBounds() else (0 to 0)
        if (noGame) GyroBoostController.stopGameSession(); if (::touchOverlayManager.isInitialized) { touchOverlayManager.setListener(null); touchOverlayManager.destroy() }; if (::touchEngine.isInitialized) touchEngine.destroy()
        pendingCollapseCbs.clear(); synchronized(lanes) { lanes.values.forEach { it.second?.cancel() }; lanes.clear() }; serviceScope.cancel()
        detachDualPanelWindow(); detachView(edgeHandleView); edgeHandleView = null; edgeHandleParams = null
        if (lifecycleReg.currentState.isAtLeast(Lifecycle.State.CREATED)) lifecycleReg.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY); _vmStore.clear()
        if (inEdit || stopRec || restoreStandalone || noGame) GameDetectorService.processCleanupScope.launch {
            if (inEdit) runCatching { mappingOpMutex.withLock { JsonProfileManager.saveNodesToProfile(appCtx, editPkg, editProfId, editNodes, editBounds.first, editBounds.second) } }
            if (stopRec) runCatching { SidebarToolsController.stopScreenRecord(appCtx) }
            if (restoreStandalone || noGame) try { GameDetectorService.sessionLifecycleMutex.withLock { if (GameDetectorService.sessionGeneration.get() == destroyGen && GameDetectorService.activeGamePackage == null && GameDetectorService.pendingManualLaunchPackage == null && activeRef?.get() == null) { SidebarToolsController.restoreSessionToolOverrides(); if (restoreStandalone) KernelTuner().restoreDefaultMode(appCtx) } } } finally { if (restoreStandalone) GameDetectorService.standaloneRestorePending.set(false) }
        }
    }
}
