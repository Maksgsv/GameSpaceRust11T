package com.agate.gamebooster.ui.screens.dashboard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.PanelTouchController
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.QuickToolSlot
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.service.GameSpaceNative
import com.agate.gamebooster.service.LiveLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Immutable
data class DashboardMiniTelemetry(
    val availableRamMb: Long,
    val socTempC: Int?,
    val batTempC: Int?
)

typealias DashboardGameProfileUpdate = com.agate.gamebooster.model.GameProfileUpdate
typealias DashboardInitialPrefs = com.agate.gamebooster.model.GlobalPreferences

@Immutable
data class DashboardUiState(
    val selectedTab: Int = 0,
    val libraryApps: List<AppEntry> = emptyList(),
    val isLibraryLoading: Boolean = true,
    val isTelemetryLoaded: Boolean = false,
    val selectedGamePackage: String? = null,
    val selectedGameForOption: AppEntry? = null,
    val isAddGameDialogOpen: Boolean = false,
    val isShortcutsDialogOpen: Boolean = false,
    val isQuickToolsDialogOpen: Boolean = false,
    val isCrosshairDialogOpen: Boolean = false,
    val isAuditDialogOpen: Boolean = false,
    val autoGameDetection: Boolean = true,
    val isRootGranted: Boolean? = null,
    val socTempC: Int? = null,
    val batTempC: Int? = null,
    val isGlobalCpuLockEnabled: Boolean = true,
    val isGlobalBypassEnabled: Boolean = true,
    val isTelemetryShieldEnabled: Boolean = false,
    val isThermalBypassEnabled: Boolean = true,
    val availableRamMb: Long = 0L,
    val lastReclaimedMb: Long = 0L,
    val hasCleanedRam: Boolean = false,
    val isCleaning: Boolean = false,
    val isAuditingTelemetry: Boolean = false,
    val isLaunching: Boolean = false,
    val auditReport: TelemetryAndBackgroundController.TelemetryVerificationReport? = null,
    val sidebarEdgeSide: String = "left",
    val sidebarShortcutCount: Int = 0,
    val globalTouchProfile: TouchProfile = TouchProfile.defaultProfile(),
    val batteryFloorPct: Int = 20,
    val batteryCutoffDeciC: Int = 480,
    val socCutoffMilliC: Int = 85000,
    val crosshairConfig: CrosshairConfig = CrosshairConfig.defaultConfig(),
    val rightPanelTools: List<QuickToolSlot> = QuickToolSlot.defaultSlots()
)

interface DashboardDataSource {
    val rootStateFlow: StateFlow<Boolean?>
        get() = DEFAULT_NULL_ROOT_FLOW
    val reconcileEventFlow: StateFlow<Long>
        get() = DEFAULT_RECONCILE_FLOW

    fun readInitialPrefs(): DashboardInitialPrefs
    fun readAutoDetectEnabled(): Boolean
    suspend fun checkRootGranted(): Boolean?
    fun requestRootRetry() {}
    suspend fun requestRootRetryAwait(): Boolean? {
        requestRootRetry()
        return rootStateFlow.value
    }
    suspend fun inspectGyroHardware()
    suspend fun loadLibraryApps(): List<AppEntry>
    suspend fun getAvailableRamMb(): Long
    suspend fun getSidebarShortcutCount(): Int
    suspend fun readMiniTelemetry(): DashboardMiniTelemetry
    fun setAutoDetectEnabled(enabled: Boolean)
    fun setGlobalCpuLockDefault(enabled: Boolean)
    fun setGlobalBypassDefault(enabled: Boolean)
    suspend fun toggleGlobalHud(enabled: Boolean)
    fun setSidebarEdge(edge: String)
    suspend fun setTelemetryShield(enabled: Boolean): Boolean
    fun setThermalBypassEnabled(enabled: Boolean)
    suspend fun repairLegacyTelemetry(): Boolean
    suspend fun clearBackgroundProcesses(): TelemetryAndBackgroundController.CleanResult
    suspend fun runTelemetryVerification(): TelemetryAndBackgroundController.TelemetryVerificationReport
    suspend fun setManualGyroLock(enabled: Boolean)
    fun getTouchProfiles(packages: List<String>): Map<String, TouchProfile>
    suspend fun saveAndApplyGlobalTouchProfile(profile: TouchProfile, orientation: Int) {}
    fun setBatteryProtectionFloor(floorPct: Int) {}
    fun setThermalThresholdBattery(deciC: Int) {}
    fun setThermalThresholdSoc(milliC: Int) {}
    fun setGameEnabled(packageName: String, enabled: Boolean) {}
    fun setSidebarShortcutPackages(packages: List<String>) {}
    fun saveGameProfile(packageName: String, update: DashboardGameProfileUpdate)
    fun removeGameFromLibrary(packageName: String)
    fun refreshSidebarShortcuts()
    fun saveCrosshairConfig(config: CrosshairConfig) {}
    fun refreshOverlayCrosshair() {}
    fun saveRightPanelTools(tools: List<QuickToolSlot>) {}
    fun resetRightPanelTools(): List<QuickToolSlot> = QuickToolSlot.defaultSlots()
    fun refreshOverlayQuickTools() {}
    suspend fun launchGame(app: AppEntry): Boolean

    companion object {
        private val DEFAULT_NULL_ROOT_FLOW: StateFlow<Boolean?> = MutableStateFlow(null)
        private val DEFAULT_RECONCILE_FLOW: StateFlow<Long> = MutableStateFlow(0L)
    }
}

internal suspend fun executeLaunchWithRollback(
    markPending: () -> Unit,
    clearPending: () -> Unit,
    applyTuning: suspend () -> Boolean,
    startActivityOnMain: suspend () -> Unit,
    notifyManualLaunchOnMain: suspend () -> Boolean,
    stopManualLaunchIfActive: () -> Unit,
    isAnotherGameActive: () -> Boolean,
    restoreDefaultMode: suspend () -> Unit,
    onError: (Exception) -> Unit = {}
): Boolean {
    markPending()
    var activityStarted = false
    suspend fun rollback(stopSession: Boolean) {
        clearPending()
        if (stopSession) runCatching { stopManualLaunchIfActive() }
        if (!isAnotherGameActive()) runCatching { restoreDefaultMode() }
    }
    return try {
        check(applyTuning()) { "Game tuning or watchdog startup failed" }
        startActivityOnMain()
        activityStarted = true
        check(notifyManualLaunchOnMain()) { "Session monitor startup failed" }
        true
    } catch (ce: CancellationException) {
        withContext(NonCancellable) {
            // An activity that made it on screen still needs a monitor after UI disposal.
            val monitored = activityStarted && runCatching { notifyManualLaunchOnMain() }.getOrDefault(false)
            if (!monitored) rollback(stopSession = activityStarted)
        }
        throw ce
    } catch (e: Exception) {
        withContext(NonCancellable) { rollback(stopSession = true) }
        onError(e)
        false
    }
}

class AndroidDashboardDataSource(context: Context) : DashboardDataSource {
    private val appContext = context.applicationContext
    private val telemetryController = TelemetryAndBackgroundController()
    private val touchController = PanelTouchController()

    override val rootStateFlow: StateFlow<Boolean?>
        get() = RootManager.rootState

    override val reconcileEventFlow: StateFlow<Long>
        get() = GameDetectorService.lastReconcileEvent

    override fun readInitialPrefs() = GameConfigManager.globalPreferences(appContext)

    override fun readAutoDetectEnabled(): Boolean = GameConfigManager.isAutoDetectEnabled(appContext)
    override suspend fun checkRootGranted(): Boolean? = RootManager.rootState.value
    override fun requestRootRetry() = RootManager.requestRootAsync(null)

    override suspend fun requestRootRetryAwait(): Boolean? {
        val deferred = CompletableDeferred<Boolean>()
        RootManager.requestRootAsync { granted -> deferred.complete(granted) }
        return deferred.await()
    }

    override suspend fun inspectGyroHardware() {
        GyroBoostController.inspectHardware(appContext)
    }
    override suspend fun loadLibraryApps(): List<AppEntry> {
        val apps = GameConfigManager.loadLibraryApps(appContext)
        if (apps.isEmpty()) GameDetectorService.onLibraryPruned()
        return apps
    }
    override suspend fun getAvailableRamMb(): Long = telemetryController.getAvailableRamMb()
    override suspend fun getSidebarShortcutCount(): Int =
        GameConfigManager.getSidebarShortcutPackages(appContext).size

    override suspend fun readMiniTelemetry(): DashboardMiniTelemetry {
        val ram = telemetryController.getAvailableRamMb()
        var soc: Int? = null
        var bat: Int? = null
        if (GameSpaceNative.canUseDirectJni()) {
            val nativeBuf = LongArray(12)
            val ok = try {
                GameSpaceNative.nativeReadTelemetry(nativeBuf)
            } catch (ule: UnsatisfiedLinkError) {
                GameSpaceNative.recordDirectJniFailure()
                Log.w(TAG, "JNI telemetry unavailable: ${ule.message}")
                false
            } catch (se: SecurityException) {
                GameSpaceNative.recordDirectJniFailure()
                Log.w(TAG, "JNI telemetry blocked by SELinux: ${se.message}")
                false
            }
            if (ok) {
                soc = if (nativeBuf[5] > 0L) (nativeBuf[5] / 1000L).toInt() else null
                bat = if (nativeBuf[6] > 0L) (nativeBuf[6] / 10L).toInt() else null
                if (soc != null && bat != null) GameSpaceNative.recordDirectJniSuccess()
                else GameSpaceNative.recordDirectJniFailure()
            } else {
                GameSpaceNative.recordDirectJniFailure()
            }
        }
        if (soc == null || bat == null) {
            RustEngineBridge.execStatusJson(appContext)?.let { statusJson ->
                if (soc == null) {
                    val s = statusJson.optDouble("socTempC", -1.0)
                    if (s.isFinite() && s > 0.0) soc = s.toInt()
                }
                if (bat == null) {
                    val b = statusJson.optDouble("batTempC", -1.0)
                    if (b.isFinite() && b > 0.0) bat = b.toInt()
                }
            }
        }
        return DashboardMiniTelemetry(availableRamMb = ram, socTempC = soc, batTempC = bat)
    }

    override fun setAutoDetectEnabled(enabled: Boolean) {
        GameConfigManager.setAutoDetectEnabled(appContext, enabled)
        if (enabled) GameDetectorService.startMonitoring(appContext)
        else GameDetectorService.stopMonitoring(appContext)
    }

    override fun setGlobalCpuLockDefault(enabled: Boolean) =
        GameConfigManager.setGlobalCpuLockDefault(appContext, enabled)

    override fun setGlobalBypassDefault(enabled: Boolean) =
        GameConfigManager.setGlobalBypassDefault(appContext, enabled)

    override suspend fun toggleGlobalHud(enabled: Boolean) {
        val intent = Intent(appContext, FloatingOverlayService::class.java)
        if (enabled) {
            if (!Settings.canDrawOverlays(appContext)) {
                val grantedViaRoot = withContext(Dispatchers.IO) {
                    if (RootManager.isRootGranted()) {
                        UsageMonitorHelper.ensurePermissionsAndCleanLegacy(force = true, context = appContext)
                        Settings.canDrawOverlays(appContext)
                    } else {
                        false
                    }
                }
                if (!grantedViaRoot && !Settings.canDrawOverlays(appContext)) {
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${appContext.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        appContext.startActivity(permIntent)
                    } catch (e: Exception) {
                        Log.w(TAG, "Unable to open overlay permission settings: ${e.message}")
                    }
                    return
                }
            }
            try {
                if (!FloatingOverlayService.isRunning) appContext.startForegroundService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "toggleGlobalHud failed: ${e.message}")
            }
        } else {
            try {
                if (FloatingOverlayService.isRunning) appContext.stopService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "toggleGlobalHud stop failed: ${e.message}")
            }
        }
    }

    override fun setSidebarEdge(edge: String) {
        GameConfigManager.setSidebarEdge(appContext, edge)
        FloatingOverlayService.refreshEdgePosition()
    }

    override suspend fun setTelemetryShield(enabled: Boolean): Boolean {
        val ok = if (enabled) telemetryController.disableAllTelemetry(appContext)
        else telemetryController.restoreTelemetry(appContext)
        if (ok) GameConfigManager.setTelemetryShieldEnabled(appContext, enabled)
        return ok
    }

    override fun setThermalBypassEnabled(enabled: Boolean) {
        GameConfigManager.setThermalBypassEnabled(appContext, enabled)
        LiveLogger.i("Dashboard", "setThermalBypassEnabled($enabled)")
        val generation = GameDetectorService.sessionGeneration.get()
        GameDetectorService.processCleanupScope.launch {
            GameDetectorService.sessionLifecycleMutex.withLock {
                if (GameDetectorService.sessionGeneration.get() != generation) return@withLock
                val active = GameDetectorService.activeGamePackage != null || GameDetectorService.standaloneTuningActive
                if (!active && (enabled || !GameDetectorService.sessionThermalBypassApplied)) return@withLock
                if (RootManager.isRootGranted() && KernelTuner().setThermalDisabled(enabled, appContext)) {
                    GameDetectorService.sessionThermalBypassApplied = enabled && active
                }
            }
        }
    }

    override suspend fun repairLegacyTelemetry(): Boolean {
        if (!RootManager.isRootGranted()) return false
        val ok = telemetryController.repairLegacyTelemetry(appContext)
        if (ok) GameConfigManager.setTelemetryShieldEnabled(appContext, false)
        return ok
    }

    override suspend fun clearBackgroundProcesses(): TelemetryAndBackgroundController.CleanResult =
        telemetryController.clearBackgroundProcesses()

    override suspend fun runTelemetryVerification(): TelemetryAndBackgroundController.TelemetryVerificationReport =
        telemetryController.runLiveVerification()

    override suspend fun setManualGyroLock(enabled: Boolean) {
        GyroBoostController.setManualLock(appContext, enabled)
    }

    override fun getTouchProfiles(packages: List<String>): Map<String, TouchProfile> =
        GameConfigManager.getTouchProfiles(appContext, packages)

    override suspend fun saveAndApplyGlobalTouchProfile(profile: TouchProfile, orientation: Int) {
        GameConfigManager.saveGlobalTouchProfile(appContext, profile)
        val runningGame = GameDetectorService.activeGamePackage ?: return
        val effectiveForRunning = GameConfigManager.getCustomTouchProfile(appContext, runningGame)
        delay(40L)
        touchController.applyTouchProfile(effectiveForRunning, appContext, orientationOverride = orientation)
    }

    private inline fun updateThreshold(persist: () -> Unit) {
        persist()
        GameDetectorService.notifyThresholdsUpdated(appContext)
    }

    override fun setBatteryProtectionFloor(floorPct: Int) =
        updateThreshold { GameConfigManager.setBatteryProtectionFloor(appContext, floorPct) }

    override fun setThermalThresholdBattery(deciC: Int) =
        updateThreshold { GameConfigManager.setThermalThresholdBattery(appContext, deciC) }

    override fun setThermalThresholdSoc(milliC: Int) =
        updateThreshold { GameConfigManager.setThermalThresholdSoc(appContext, milliC) }

    override fun setGameEnabled(packageName: String, enabled: Boolean) {
        GameConfigManager.setGameEnabled(appContext, packageName, enabled)
        if (enabled) GameDetectorService.startMonitoring(appContext)
        else GameDetectorService.onLibraryPruned()
    }

    override fun setSidebarShortcutPackages(packages: List<String>) =
        GameConfigManager.setSidebarShortcutPackages(appContext, packages)

    override fun saveGameProfile(packageName: String, update: DashboardGameProfileUpdate) =
        GameConfigManager.saveGameProfile(appContext, packageName, update)

    override fun removeGameFromLibrary(packageName: String) = setGameEnabled(packageName, false)

    override fun refreshSidebarShortcuts() = FloatingOverlayService.refreshShortcuts()

    override fun saveCrosshairConfig(config: CrosshairConfig) =
        GameConfigManager.saveCrosshairConfig(appContext, config)

    override fun refreshOverlayCrosshair() = FloatingOverlayService.refreshCrosshair()

    override fun saveRightPanelTools(tools: List<QuickToolSlot>) =
        GameConfigManager.saveRightPanelTools(appContext, tools)

    override fun resetRightPanelTools(): List<QuickToolSlot> =
        GameConfigManager.resetRightPanelTools(appContext)

    override fun refreshOverlayQuickTools() = FloatingOverlayService.refreshQuickTools()

    override suspend fun launchGame(app: AppEntry): Boolean {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(app.packageName)
        if (launchIntent == null) {
            GameDetectorService.clearManualLaunchPending(app.packageName)
            return false
        }
        suspend fun startActivity() = withContext(Dispatchers.Main) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(launchIntent)
        }
        if (!RootManager.isRootGranted()) {
            // Ordinary launching stays available without claiming a tuned session.
            startActivity()
            return true
        }
        val tuner = KernelTuner()
        return executeLaunchWithRollback(
            markPending = { GameDetectorService.markManualLaunchPending(app.packageName) },
            clearPending = { GameDetectorService.clearManualLaunchPending(app.packageName) },
            applyTuning = {
                GameDetectorService.sessionLifecycleMutex.withLock {
                    GameDetectorService.applyGuardedProfile(appContext, tuner, app.packageName)
                }
            },
            startActivityOnMain = { startActivity() },
            notifyManualLaunchOnMain = {
                withContext(Dispatchers.Main) {
                    GameDetectorService.notifyManualLaunch(appContext, app.packageName)
                }
            },
            stopManualLaunchIfActive = {
                GameDetectorService.stopManualLaunchIfActive(appContext, app.packageName)
            },
            isAnotherGameActive = { GameDetectorService.activeGamePackage != null },
            restoreDefaultMode = {
                GameDetectorService.sessionLifecycleMutex.withLock {
                    if (GameDetectorService.activeGamePackage == null &&
                        GameDetectorService.pendingManualLaunchPackage == null
                    ) {
                        tuner.restoreDefaultMode(appContext)
                    }
                }
            },
            onError = { e -> Log.w(TAG, "Failed launching ${app.packageName}: ${e.message}") }
        )
    }

    companion object {
        private const val TAG = "DashboardDataSource"
    }
}

class DashboardViewModel(appContext: Context) : ViewModel() {
    private val holderScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val stateHolder = DashboardStateHolder(
        dataSource = AndroidDashboardDataSource(appContext.applicationContext),
        scope = holderScope
    )

    var hasReconciledStartup: Boolean = false
    var hasRequestedInitialRoot: Boolean = false

    override fun onCleared() {
        super.onCleared()
        holderScope.cancel()
    }

    class Factory(private val appContext: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            if (modelClass.isAssignableFrom(DashboardViewModel::class.java)) {
                return DashboardViewModel(appContext.applicationContext) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}

@Stable
class DashboardStateHolder(
    private val dataSource: DashboardDataSource,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main
) {
    private val initialReconcileEvent: Long = dataSource.reconcileEventFlow.value
    private val initialPrefs = dataSource.readInitialPrefs()
    private val _uiState = MutableStateFlow(
        DashboardUiState(
            autoGameDetection = initialPrefs.autoGameDetection,
            isRootGranted = dataSource.rootStateFlow.value,
            isGlobalCpuLockEnabled = initialPrefs.isGlobalCpuLockEnabled,
            isGlobalBypassEnabled = initialPrefs.isGlobalBypassEnabled,
            isTelemetryShieldEnabled = initialPrefs.isTelemetryShieldEnabled,
            isThermalBypassEnabled = initialPrefs.isThermalBypassEnabled,
            sidebarEdgeSide = initialPrefs.sidebarEdgeSide,
            globalTouchProfile = initialPrefs.globalTouchProfile,
            batteryFloorPct = initialPrefs.batteryFloorPct,
            batteryCutoffDeciC = initialPrefs.batteryCutoffDeciC,
            socCutoffMilliC = initialPrefs.socCutoffMilliC,
            crosshairConfig = initialPrefs.crosshairConfig.normalized(),
            rightPanelTools = QuickToolSlot.normalize(initialPrefs.rightPanelTools)
        )
    )
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private val _statusMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val statusMessages: SharedFlow<String> = _statusMessages.asSharedFlow()

    private var isInitialized = false
    private var refreshLibraryJob: Job? = null
    private var miniTelemetryJob: Job? = null
    private var miniTelemetryPollingJob: Job? = null
    private var isMiniTelemetryPollingActive = false
    private val telemetryShieldMutex = Mutex()
    private var confirmedTelemetryShield: Boolean = initialPrefs.isTelemetryShieldEnabled
    private val telemetryShieldQueue = CoalescingQueue<Boolean> { _, next -> next }

    private val shortcutsQueue = CoalescingQueue<List<String>> { _, next -> next }
    private val crosshairQueue = CoalescingQueue<CrosshairConfig> { _, next -> next }
    private data class QuickToolsWrite(val tools: List<QuickToolSlot>, val reset: Boolean)
    private val quickToolsQueue = CoalescingQueue<QuickToolsWrite> { _, next -> next }

    private val thresholdPersistMutex = Mutex()
    private val thresholdQueue = CoalescingQueue<Int> { prev, flag -> (prev ?: 0) or flag }

    private val globalTouchMutex = Mutex()

    private class CoalescingQueue<T>(
        private val merge: (T?, T) -> T
    ) {
        private val lock = Any()
        private var pending: T? = null
        private var nextToken = 0L
        private var activeToken = 0L
        var job: Job? = null

        fun enqueue(value: T): Long = synchronized(lock) {
            pending = merge(pending, value)
            if (activeToken != 0L) -1L else (++nextToken).also { activeToken = it }
        }

        fun pollOrFinish(token: Long): T? = synchronized(lock) {
            val next = pending
            if (next == null) {
                if (activeToken == token) activeToken = 0L
                null
            } else {
                pending = null
                next
            }
        }

        fun hasPending(): Boolean = synchronized(lock) { pending != null }

        fun clearPending() = synchronized(lock) { pending = null }

        fun finish(token: Long) = synchronized(lock) {
            if (activeToken == token) activeToken = 0L
        }
    }

    private var repairTelemetryJob: Job? = null
    private var touchProfilesJob: Job? = null
    private var globalHudJob: Job? = null
    private var launchJob: Job? = null
    private var lastLibrarySaveJob: Job? = null

    private fun applyRootUpdate(granted: Boolean?) {
        val prev = _uiState.value.isRootGranted
        if (granted != null || prev == null) {
            _uiState.update { it.copy(isRootGranted = granted) }
        }
        if (granted == true && prev != true) {
            refreshPrefs()
            readMiniTelemetry()
        }
    }

    private fun emitStatus(message: String) {
        _statusMessages.tryEmit(message)
    }

    // Handle failure inside a queue iteration so newer writes still run. Reload
    // only the failed field, preserving edits made while storage was busy.
    private inline fun persistSetting(
        message: String,
        noinline restore: ((DashboardUiState, DashboardInitialPrefs) -> DashboardUiState)? = null,
        write: () -> Unit
    ): Boolean {
        try {
            write()
            return true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, message, e)
            if (restore != null) {
                val saved = try {
                    dataSource.readInitialPrefs()
                } catch (readError: Exception) {
                    Log.w(TAG, "Could not reload preferences", readError)
                    null
                }
                if (saved != null) _uiState.update { restore(it, saved) }
            }
            emitStatus(message)
            return false
        }
    }

    private fun launchGuarded(
        dispatcher: CoroutineDispatcher = mainDispatcher,
        errorTag: String = "operation",
        errorMessage: String? = null,
        onError: () -> Unit = {},
        block: suspend () -> Unit
    ): Job = scope.launch(dispatcher) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "$errorTag failed: ${e.message}")
            onError()
            if (errorMessage != null) emitStatus(errorMessage)
        }
    }

    fun initialize() {
        if (isInitialized) return
        isInitialized = true

        scope.launch(mainDispatcher) {
            dataSource.rootStateFlow.collect { applyRootUpdate(it) }
        }

        var lastHandledReconcile = initialReconcileEvent
        scope.launch(mainDispatcher) {
            dataSource.reconcileEventFlow.collect { event ->
                if (event > lastHandledReconcile) {
                    lastHandledReconcile = event
                    refreshPrefs()
                    if (_uiState.value.selectedTab == 0) readMiniTelemetry()
                }
            }
        }

        if (dataSource.rootStateFlow.value == null) {
            launchGuarded(
                errorTag = "checkRootGranted",
                onError = { _uiState.update { it.copy(isRootGranted = false) } }
            ) {
                val rootOk = withContext(ioDispatcher) { dataSource.checkRootGranted() }
                if (rootOk != null) _uiState.update { it.copy(isRootGranted = rootOk) }
            }
        }

        refreshLibrary()
        if (_uiState.value.selectedTab == 0 && miniTelemetryPollingJob?.isActive != true) {
            readMiniTelemetry()
        }
    }

    fun retryRootCheck() {
        _uiState.update { it.copy(isRootGranted = null) }
        launchGuarded(
            errorTag = "retryRootCheck",
            errorMessage = "Root check failed",
            onError = { _uiState.update { it.copy(isRootGranted = false) } }
        ) {
            val result = withContext(ioDispatcher) { dataSource.requestRootRetryAwait() } ?: return@launchGuarded
            applyRootUpdate(result)
        }
    }

    fun refreshPrefs() {
        val prefs = try {
            dataSource.readInitialPrefs()
        } catch (e: Exception) {
            Log.w(TAG, "refreshPrefs failed: ${e.message}")
            return
        }
        val rootFromFlow = dataSource.rootStateFlow.value
        val shieldBusy = telemetryShieldQueue.job?.isActive == true || repairTelemetryJob?.isActive == true
        if (!shieldBusy) confirmedTelemetryShield = prefs.isTelemetryShieldEnabled
        _uiState.update { current ->
            current.copy(
                autoGameDetection = prefs.autoGameDetection,
                isRootGranted = rootFromFlow ?: current.isRootGranted,
                isGlobalCpuLockEnabled = prefs.isGlobalCpuLockEnabled,
                isGlobalBypassEnabled = prefs.isGlobalBypassEnabled,
                isTelemetryShieldEnabled = if (shieldBusy) current.isTelemetryShieldEnabled else prefs.isTelemetryShieldEnabled,
                isThermalBypassEnabled = prefs.isThermalBypassEnabled,
                sidebarEdgeSide = prefs.sidebarEdgeSide,
                globalTouchProfile = prefs.globalTouchProfile,
                batteryFloorPct = prefs.batteryFloorPct,
                batteryCutoffDeciC = prefs.batteryCutoffDeciC,
                socCutoffMilliC = prefs.socCutoffMilliC,
                crosshairConfig = if (crosshairQueue.job?.isActive == true) current.crosshairConfig else prefs.crosshairConfig.normalized(),
                rightPanelTools = if (quickToolsQueue.job?.isActive == true) current.rightPanelTools else QuickToolSlot.normalize(prefs.rightPanelTools)
            )
        }
    }

    fun onResume() {
        refreshPrefs()
        refreshLibrary()
        readMiniTelemetry()
    }

    fun selectTab(tab: Int) {
        val clamped = tab.coerceIn(0, 2)
        _uiState.update { it.copy(selectedTab = clamped) }
        if (clamped == 0) {
            if (isMiniTelemetryPollingActive) {
                miniTelemetryJob?.cancel()
                miniTelemetryJob = null
                launchMiniTelemetryPollingLoop(delayFirstTick = false)
            } else {
                readMiniTelemetry()
            }
        } else {
            miniTelemetryPollingJob?.cancel()
            miniTelemetryPollingJob = null
            miniTelemetryJob?.cancel()
            miniTelemetryJob = null
        }
    }

    fun selectGame(packageName: String) {
        _uiState.update { it.copy(selectedGamePackage = packageName) }
    }

    fun openGameOptions(app: AppEntry) {
        _uiState.update { it.copy(selectedGameForOption = app) }
    }

    fun dismissGameOptions() {
        _uiState.update { it.copy(selectedGameForOption = null) }
    }

    fun setAddGameDialogOpen(open: Boolean) {
        _uiState.update { it.copy(isAddGameDialogOpen = open) }
    }

    fun setGameInLibrary(packageName: String, enabled: Boolean) {
        val previous = lastLibrarySaveJob
        lastLibrarySaveJob = launchGuarded(
            dispatcher = ioDispatcher,
            errorTag = "setGameInLibrary($packageName)",
            errorMessage = "Failed to update game library"
        ) {
            previous?.join()
            withContext(NonCancellable) { dataSource.setGameEnabled(packageName, enabled) }
        }
    }

    fun onAddGameDialogDismissed() {
        _uiState.update { it.copy(isAddGameDialogOpen = false) }
        val pending = lastLibrarySaveJob
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded(
            errorTag = "onAddGameDialogDismissed",
            onError = { _uiState.update { it.copy(isLibraryLoading = false) } }
        ) {
            pending?.join()
            refreshLibraryInternal()
        }
    }

    fun setShortcutsDialogOpen(open: Boolean) {
        _uiState.update { it.copy(isShortcutsDialogOpen = open) }
    }

    fun setQuickToolsDialogOpen(open: Boolean) {
        _uiState.update { it.copy(isQuickToolsDialogOpen = open) }
    }

    fun setCrosshairDialogOpen(open: Boolean) {
        _uiState.update { it.copy(isCrosshairDialogOpen = open) }
    }

    fun updateCrosshairConfig(config: CrosshairConfig) {
        val normalized = config.normalized()
        _uiState.update { it.copy(crosshairConfig = normalized) }
        val token = crosshairQueue.enqueue(normalized)
        if (token < 0L) return
        crosshairQueue.job = launchGuarded(
            dispatcher = ioDispatcher,
            errorTag = "updateCrosshairConfig"
        ) {
            try {
                while (true) {
                    val snapshot = crosshairQueue.pollOrFinish(token) ?: return@launchGuarded
                    withContext(NonCancellable) {
                        persistSetting("Failed to save crosshair settings", { state, saved ->
                            if (state.crosshairConfig != snapshot) state
                            else state.copy(crosshairConfig = saved.crosshairConfig.normalized())
                        }) {
                            dataSource.saveCrosshairConfig(snapshot)
                            dataSource.refreshOverlayCrosshair()
                        }
                    }
                }
            } finally {
                crosshairQueue.finish(token)
            }
        }
    }

    fun updateRightPanelTools(tools: List<QuickToolSlot>) {
        val normalized = QuickToolSlot.normalize(tools)
        val safe = if (normalized.none { it.visible }) {
            normalized.mapIndexed { idx, slot -> if (idx == 0) slot.copy(visible = true) else slot }
        } else {
            normalized
        }
        queueQuickTools(safe, reset = false)
    }

    fun resetRightPanelTools() = queueQuickTools(QuickToolSlot.defaultSlots(), reset = true)

    private fun queueQuickTools(tools: List<QuickToolSlot>, reset: Boolean) {
        _uiState.update { it.copy(rightPanelTools = tools) }
        val token = quickToolsQueue.enqueue(QuickToolsWrite(tools, reset))
        if (token < 0L) return
        quickToolsQueue.job = launchGuarded(
            dispatcher = ioDispatcher,
            errorTag = "updateRightPanelTools"
        ) {
            try {
                while (true) {
                    val snapshot = quickToolsQueue.pollOrFinish(token) ?: return@launchGuarded
                    withContext(NonCancellable) {
                        persistSetting("Failed to save Quick Tools layout", { state, saved ->
                            if (state.rightPanelTools != snapshot.tools) state
                            else state.copy(rightPanelTools = QuickToolSlot.normalize(saved.rightPanelTools))
                        }) {
                            if (snapshot.reset) {
                                val persisted = QuickToolSlot.normalize(dataSource.resetRightPanelTools())
                                _uiState.update {
                                    if (it.rightPanelTools == snapshot.tools) it.copy(rightPanelTools = persisted) else it
                                }
                            } else {
                                dataSource.saveRightPanelTools(snapshot.tools)
                            }
                            dataSource.refreshOverlayQuickTools()
                        }
                    }
                }
            } finally {
                quickToolsQueue.finish(token)
            }
        }
    }

    fun saveSidebarShortcuts(packages: List<String>) {
        val token = shortcutsQueue.enqueue(packages.toList())
        if (token < 0L) return
        shortcutsQueue.job = launchGuarded(
            dispatcher = ioDispatcher,
            errorTag = "saveSidebarShortcuts"
        ) {
            try {
                while (true) {
                    val snapshot = shortcutsQueue.pollOrFinish(token) ?: return@launchGuarded
                    withContext(NonCancellable) {
                        persistSetting("Failed to save sidebar shortcuts") { dataSource.setSidebarShortcutPackages(snapshot) }
                    }
                }
            } finally {
                shortcutsQueue.finish(token)
            }
        }
    }

    fun onShortcutsDialogDismissed() {
        _uiState.update { it.copy(isShortcutsDialogOpen = false) }
        val pending = shortcutsQueue.job
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded(
            errorTag = "onShortcutsDialogDismissed",
            onError = { _uiState.update { it.copy(isLibraryLoading = false) } }
        ) {
            pending?.join()
            dataSource.refreshSidebarShortcuts()
            refreshLibraryInternal()
        }
    }

    fun dismissAuditDialog() {
        _uiState.update { it.copy(isAuditDialogOpen = false) }
    }

    fun refreshLibrary() {
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded(
            errorTag = "refreshLibrary",
            onError = { _uiState.update { it.copy(isLibraryLoading = false) } }
        ) { refreshLibraryInternal() }
    }

    private suspend fun refreshLibraryInternal() {
        val (added, ram, shortcutsCount) = withContext(ioDispatcher) {
            dataSource.inspectGyroHardware()
            Triple(
                dataSource.loadLibraryApps(),
                dataSource.getAvailableRamMb(),
                dataSource.getSidebarShortcutCount()
            )
        }
        _uiState.update { current ->
            val selected = current.selectedGamePackage?.takeIf { sel -> added.any { it.packageName == sel } }
                ?: added.firstOrNull()?.packageName
            current.copy(
                libraryApps = added,
                isLibraryLoading = false,
                selectedGamePackage = selected,
                availableRamMb = ram,
                sidebarShortcutCount = shortcutsCount
            )
        }
    }

    fun startMiniTelemetryPolling() {
        isMiniTelemetryPollingActive = true
        if (_uiState.value.selectedTab != 0) return
        launchMiniTelemetryPollingLoop(delayFirstTick = miniTelemetryJob?.isActive == true)
    }

    fun stopMiniTelemetryPolling() {
        isMiniTelemetryPollingActive = false
        miniTelemetryPollingJob?.cancel()
        miniTelemetryPollingJob = null
        miniTelemetryJob?.cancel()
        miniTelemetryJob = null
    }

    private fun launchMiniTelemetryPollingLoop(delayFirstTick: Boolean) {
        if (miniTelemetryPollingJob?.isActive == true) return
        miniTelemetryPollingJob = scope.launch(mainDispatcher) {
            var shouldDelay = delayFirstTick
            while (isMiniTelemetryPollingActive && _uiState.value.selectedTab == 0) {
                if (shouldDelay) {
                    delay(MINI_TELEMETRY_POLL_INTERVAL_MS)
                }
                shouldDelay = true
                if (!isMiniTelemetryPollingActive || _uiState.value.selectedTab != 0) break
                val inFlightOneShot = miniTelemetryJob
                if (inFlightOneShot?.isActive == true) {
                    inFlightOneShot.join()
                    continue
                }
                try {
                    val mini = withContext(ioDispatcher) { dataSource.readMiniTelemetry() }
                    if (!isMiniTelemetryPollingActive || _uiState.value.selectedTab != 0) break
                    _uiState.update {
                        it.copy(
                            availableRamMb = mini.availableRamMb,
                            socTempC = mini.socTempC,
                            batTempC = mini.batTempC,
                            isTelemetryLoaded = true
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "miniTelemetryPolling tick failed: ${e.message}")
                }
            }
        }
    }

    fun readMiniTelemetry() {
        miniTelemetryJob?.cancel()
        miniTelemetryJob = launchGuarded(errorTag = "readMiniTelemetry") {
            val mini = withContext(ioDispatcher) { dataSource.readMiniTelemetry() }
            _uiState.update {
                it.copy(
                    availableRamMb = mini.availableRamMb,
                    socTempC = mini.socTempC,
                    batTempC = mini.batTempC,
                    isTelemetryLoaded = true
                )
            }
        }
    }

    private var lastPrefWrite: Job? = null

    private fun updatePref(
        errorTag: String,
        errorMessage: String,
        optimistic: (DashboardUiState) -> DashboardUiState,
        revert: (DashboardUiState, DashboardInitialPrefs) -> DashboardUiState,
        refreshGames: Boolean = false,
        persist: () -> Unit
    ) {
        _uiState.update(optimistic)
        val previous = lastPrefWrite
        lastPrefWrite = launchGuarded(errorTag = errorTag) {
            previous?.join()
            val saved = withContext(ioDispatcher + NonCancellable) {
                persistSetting(errorMessage, { state, prefs ->
                    if (optimistic(state) == state) revert(state, prefs) else state
                }, persist)
            }
            if (saved && refreshGames) refreshLibrary()
        }
    }

    fun toggleAutoDetection(enabled: Boolean) = updatePref(
        errorTag = "toggleAutoDetection",
        errorMessage = "Failed to update auto-boost setting",
        optimistic = { it.copy(autoGameDetection = enabled) },
        revert = { state, saved -> state.copy(autoGameDetection = saved.autoGameDetection) },
        persist = { dataSource.setAutoDetectEnabled(enabled) }
    )

    fun toggleGlobalCpuLock(enabled: Boolean) = updatePref(
        errorTag = "toggleGlobalCpuLock",
        errorMessage = "Failed to update default CPU lock",
        optimistic = { it.copy(isGlobalCpuLockEnabled = enabled) },
        revert = { state, saved -> state.copy(isGlobalCpuLockEnabled = saved.isGlobalCpuLockEnabled) },
        refreshGames = true,
        persist = { dataSource.setGlobalCpuLockDefault(enabled) }
    )

    fun toggleGlobalBypass(enabled: Boolean) = updatePref(
        errorTag = "toggleGlobalBypass",
        errorMessage = "Failed to update default charge-stop",
        optimistic = { it.copy(isGlobalBypassEnabled = enabled) },
        revert = { state, saved -> state.copy(isGlobalBypassEnabled = saved.isGlobalBypassEnabled) },
        refreshGames = true,
        persist = { dataSource.setGlobalBypassDefault(enabled) }
    )

    fun toggleGlobalHud(enabled: Boolean) {
        if (globalHudJob?.isActive == true) return
        globalHudJob = launchGuarded(
            errorTag = "toggleGlobalHud",
            errorMessage = "Failed to toggle floating sidebar"
        ) {
            dataSource.toggleGlobalHud(enabled)
        }
    }

    fun selectSidebarEdge(edge: String) = updatePref(
        errorTag = "selectSidebarEdge",
        errorMessage = "Failed to update sidebar edge",
        optimistic = { it.copy(sidebarEdgeSide = edge) },
        revert = { state, saved -> state.copy(sidebarEdgeSide = saved.sidebarEdgeSide) },
        persist = { dataSource.setSidebarEdge(edge) }
    )

    fun toggleTelemetryShield(enabled: Boolean) {
        _uiState.update { it.copy(isTelemetryShieldEnabled = enabled) }
        val token = telemetryShieldQueue.enqueue(enabled)
        if (token < 0L) return
        telemetryShieldQueue.job = scope.launch(mainDispatcher) {
            try {
                telemetryShieldMutex.withLock {
                    while (true) {
                        val target = telemetryShieldQueue.pollOrFinish(token) ?: return@withLock
                        var failure = "Root permission required to update diagnostic settings"
                        val succeeded = try {
                            withContext(ioDispatcher + NonCancellable) { dataSource.setTelemetryShield(target) }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            Log.w(TAG, "toggleTelemetryShield($target) failed: ${e.message}")
                            failure = "Failed to save diagnostic settings"
                            false
                        }
                        if (succeeded) {
                            confirmedTelemetryShield = target
                        } else if (!telemetryShieldQueue.hasPending()) {
                            _uiState.update { it.copy(isTelemetryShieldEnabled = confirmedTelemetryShield) }
                            emitStatus(failure)
                        }
                    }
                }
            } finally {
                telemetryShieldQueue.finish(token)
            }
        }
    }

    fun toggleThermalBypass(enabled: Boolean) = updatePref(
        errorTag = "toggleThermalBypass",
        errorMessage = "Failed to update thermal bypass setting",
        optimistic = { it.copy(isThermalBypassEnabled = enabled) },
        revert = { state, saved -> state.copy(isThermalBypassEnabled = saved.isThermalBypassEnabled) },
        persist = { dataSource.setThermalBypassEnabled(enabled) }
    )

    fun repairLegacyTelemetry() {
        repairTelemetryJob = launchGuarded(
            errorTag = "repairLegacyTelemetry",
            errorMessage = "Failed to restore diagnostic settings"
        ) {
            telemetryShieldMutex.withLock {
                telemetryShieldQueue.clearPending()
                val ok = withContext(ioDispatcher + NonCancellable) { dataSource.repairLegacyTelemetry() }
                if (ok) {
                    confirmedTelemetryShield = false
                    _uiState.update { it.copy(isTelemetryShieldEnabled = false) }
                    emitStatus("Diagnostic settings restored to ROM defaults")
                } else {
                    emitStatus("Root permission required to restore diagnostic settings")
                }
            }
        }
    }

    fun previewGlobalTouchProfile(profile: TouchProfile) {
        _uiState.update { it.copy(globalTouchProfile = profile) }
    }

    fun commitGlobalTouchProfile(profile: TouchProfile, orientation: Int) {
        _uiState.update { it.copy(globalTouchProfile = profile) }
        launchGuarded(errorTag = "commitGlobalTouchProfile") {
            val saved = globalTouchMutex.withLock {
                withContext(ioDispatcher + NonCancellable) {
                    persistSetting("Failed to save touch profile", { state, prefs ->
                        if (state.globalTouchProfile != profile) state
                        else state.copy(globalTouchProfile = prefs.globalTouchProfile)
                    }) {
                        dataSource.saveAndApplyGlobalTouchProfile(profile, orientation)
                    }
                }
            }
            if (saved) refreshTouchProfiles()
        }
    }

    private fun scheduleThresholdPersist(flag: Int) {
        val token = thresholdQueue.enqueue(flag)
        if (token < 0L) return
        launchGuarded(
            dispatcher = ioDispatcher,
            errorTag = "persistSafetyThresholds"
        ) {
            try {
                thresholdPersistMutex.withLock {
                    while (true) {
                        val flags = thresholdQueue.pollOrFinish(token) ?: return@withLock
                        val snap = _uiState.value
                        withContext(NonCancellable) {
                            if ((flags and FLAG_FLOOR) != 0) {
                                persistSetting("Failed to save battery floor", { state, prefs ->
                                    if (state.batteryFloorPct != snap.batteryFloorPct) state
                                    else state.copy(batteryFloorPct = prefs.batteryFloorPct)
                                }) { dataSource.setBatteryProtectionFloor(snap.batteryFloorPct) }
                            }
                            if ((flags and FLAG_BAT) != 0) {
                                persistSetting("Failed to save battery temperature limit", { state, prefs ->
                                    if (state.batteryCutoffDeciC != snap.batteryCutoffDeciC) state
                                    else state.copy(batteryCutoffDeciC = prefs.batteryCutoffDeciC)
                                }) { dataSource.setThermalThresholdBattery(snap.batteryCutoffDeciC) }
                            }
                            if ((flags and FLAG_SOC) != 0) {
                                persistSetting("Failed to save SoC temperature limit", { state, prefs ->
                                    if (state.socCutoffMilliC != snap.socCutoffMilliC) state
                                    else state.copy(socCutoffMilliC = prefs.socCutoffMilliC)
                                }) { dataSource.setThermalThresholdSoc(snap.socCutoffMilliC) }
                            }
                        }
                    }
                }
            } finally {
                thresholdQueue.finish(token)
            }
        }
    }

    fun updateBatteryFloorPct(floorPct: Int) {
        _uiState.update { it.copy(batteryFloorPct = floorPct.coerceIn(10, 50)) }
        scheduleThresholdPersist(FLAG_FLOOR)
    }

    fun updateBatteryCutoffDeciC(deciC: Int) {
        _uiState.update { it.copy(batteryCutoffDeciC = deciC.coerceIn(450, 550)) }
        scheduleThresholdPersist(FLAG_BAT)
    }

    fun updateSocCutoffMilliC(milliC: Int) {
        _uiState.update { it.copy(socCutoffMilliC = milliC.coerceIn(78000, 95000)) }
        scheduleThresholdPersist(FLAG_SOC)
    }

    fun cleanBackgroundApps() {
        if (_uiState.value.isCleaning) return
        _uiState.update { it.copy(isCleaning = true) }
        scope.launch(mainDispatcher) {
            try {
                val res = withContext(ioDispatcher) { dataSource.clearBackgroundProcesses() }
                _uiState.update {
                    it.copy(
                        lastReclaimedMb = res.freedMemMb,
                        hasCleanedRam = true,
                        availableRamMb = res.availableRamMb,
                        isCleaning = false
                    )
                }
                emitStatus(
                    if (res.freedMemMb > 0L) "Reclaimed ${res.freedMemMb} MB RAM"
                    else "RAM already optimal (0 MB reclaimed)"
                )
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isCleaning = false) }
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "cleanBackgroundApps failed: ${e.message}")
                _uiState.update { it.copy(isCleaning = false) }
                emitStatus("Failed to clean background apps")
            }
        }
    }

    fun auditTelemetry() = runAudit(openDialog = true, errorTag = "auditTelemetry", errorMsg = "Failed to verify diagnostic settings")

    fun reAuditTelemetry() = runAudit(openDialog = false, errorTag = "reAuditTelemetry", errorMsg = "Failed to re-verify diagnostic settings")

    private fun runAudit(openDialog: Boolean, errorTag: String, errorMsg: String) {
        if (_uiState.value.isAuditingTelemetry) return
        _uiState.update { it.copy(isAuditingTelemetry = true) }
        scope.launch(mainDispatcher) {
            try {
                val report = withContext(ioDispatcher) { dataSource.runTelemetryVerification() }
                _uiState.update {
                    it.copy(
                        auditReport = report,
                        isAuditingTelemetry = false,
                        isAuditDialogOpen = if (openDialog) true else it.isAuditDialogOpen
                    )
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isAuditingTelemetry = false) }
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "$errorTag failed: ${e.message}")
                _uiState.update { it.copy(isAuditingTelemetry = false) }
                emitStatus(errorMsg)
            }
        }
    }

    fun toggleGyroLock(enabled: Boolean) {
        launchGuarded(
            dispatcher = ioDispatcher,
            errorTag = "toggleGyroLock",
            errorMessage = "Failed to toggle gyro lock"
        ) {
            dataSource.setManualGyroLock(enabled)
        }
    }

    fun refreshTouchProfiles() {
        touchProfilesJob?.cancel()
        touchProfilesJob = launchGuarded(errorTag = "refreshTouchProfiles") {
            val packages = _uiState.value.libraryApps.map { it.packageName }
            if (packages.isEmpty()) return@launchGuarded
            val updatedByPackage = withContext(ioDispatcher) {
                dataSource.getTouchProfiles(packages)
            }
            _uiState.update { current ->
                current.copy(
                    libraryApps = current.libraryApps.map { entry ->
                        updatedByPackage[entry.packageName]?.let { entry.copy(touchProfile = it) } ?: entry
                    }
                )
            }
        }
    }

    private fun dismissSavedOptions(pkg: String) {
        _uiState.update { state ->
            if (state.selectedGameForOption?.packageName == pkg) state.copy(selectedGameForOption = null)
            else state
        }
    }

    private fun mutateGameAndRefresh(pkg: String, errorTag: String, errorMessage: String, mutation: () -> Unit) {
        touchProfilesJob?.cancel()
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded(
            errorTag = errorTag,
            errorMessage = errorMessage,
            onError = { _uiState.update { it.copy(isLibraryLoading = false) } }
        ) {
            withContext(ioDispatcher + NonCancellable) { mutation() }
            dismissSavedOptions(pkg)
            refreshLibraryInternal()
        }
    }

    fun saveGameProfile(app: AppEntry, update: DashboardGameProfileUpdate) = mutateGameAndRefresh(
        pkg = app.packageName,
        errorTag = "saveGameProfile(${app.packageName})",
        errorMessage = "Failed to save profile for ${app.appName}",
        mutation = { dataSource.saveGameProfile(app.packageName, update) }
    )

    fun removeGameFromLibrary(app: AppEntry) = mutateGameAndRefresh(
        pkg = app.packageName,
        errorTag = "removeGameFromLibrary(${app.packageName})",
        errorMessage = "Failed to remove ${app.appName}",
        mutation = { dataSource.removeGameFromLibrary(app.packageName) }
    )

    fun saveAndLaunchGame(app: AppEntry, update: DashboardGameProfileUpdate) {
        if (launchJob?.isActive == true || _uiState.value.isLaunching) {
            saveGameProfile(app, update)
            emitStatus("Launch already in progress")
            return
        }
        val updatedApp = app.copy(
            perfLevel = update.perfLevel,
            refreshRate = update.refreshRate,
            touchProfile = update.touchProfile,
            isBypassEnabled = update.bypass,
            isOverlayEnabled = update.hud,
            isGyroLockEnabled = update.gyroLock,
            isFpsgoDisabled = update.fpsgoBypass,
            isCpuLockEnabled = (update.perfLevel == "extreme"),
            saturationBoost = update.saturationBoost.coerceIn(1.0f, 2.0f)
        )
        launchInternal(updatedApp, errorTag = "saveAndLaunchGame") {
            withContext(ioDispatcher + NonCancellable) {
                dataSource.saveGameProfile(app.packageName, update)
            }
            dismissSavedOptions(app.packageName)
            refreshLibraryJob?.cancel()
            val refreshJob = launchGuarded(
                errorTag = "saveAndLaunchRefresh",
                onError = { _uiState.update { it.copy(isLibraryLoading = false) } }
            ) { refreshLibraryInternal() }
            refreshLibraryJob = refreshJob
            refreshJob.join()
        }
    }

    fun launchGame(app: AppEntry) {
        if (launchJob?.isActive == true || _uiState.value.isLaunching) return
        launchInternal(app, errorTag = "launchGame")
    }

    private fun launchInternal(
        app: AppEntry,
        errorTag: String,
        preLaunch: (suspend () -> Unit)? = null
    ) {
        _uiState.update { it.copy(isLaunching = true) }
        touchProfilesJob?.cancel()
        launchJob = scope.launch(mainDispatcher) {
            var saving = preLaunch != null
            try {
                preLaunch?.invoke()
                saving = false
                val launched = withContext(ioDispatcher) { dataSource.launchGame(app) }
                if (!launched) emitStatus("Unable to launch ${app.appName}")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "$errorTag(${app.packageName}) failed: ${e.message}")
                emitStatus(if (saving) "Failed to save profile for ${app.appName}" else "Failed to launch ${app.appName}")
            } finally {
                _uiState.update { it.copy(isLaunching = false) }
            }
        }
    }

    companion object {
        private const val TAG = "DashboardStateHolder"
        internal const val MINI_TELEMETRY_POLL_INTERVAL_MS = 1000L
        private const val FLAG_FLOOR = 1
        private const val FLAG_BAT = 2
        private const val FLAG_SOC = 4
    }
}
