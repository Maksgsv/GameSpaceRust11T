package com.agate.gamebooster.ui.screens.dashboard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.PanelTouchController
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.service.GameSpaceNative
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

data class DashboardMiniTelemetry(
    val availableRamMb: Long,
    val socTempC: Int?,
    val batTempC: Int?
)

data class DashboardGameProfileUpdate(
    val perfLevel: String,
    val refreshRate: Int,
    val touchProfile: TouchProfile,
    val touchModified: Boolean,
    val bypass: Boolean,
    val hud: Boolean,
    val gyroLock: Boolean,
    val fpsgoBypass: Boolean
)

data class DashboardInitialPrefs(
    val autoGameDetection: Boolean,
    val isGlobalCpuLockEnabled: Boolean,
    val isGlobalBypassEnabled: Boolean,
    val isTelemetryShieldEnabled: Boolean,
    val isThermalBypassEnabled: Boolean,
    val sidebarEdgeSide: String,
    val globalTouchProfile: TouchProfile = TouchProfile.defaultProfile(),
    val batteryFloorPct: Int = 20,
    val batteryCutoffDeciC: Int = 480,
    val socCutoffMilliC: Int = 85000
)

data class DashboardUiState(
    val selectedTab: Int = 0,
    val libraryApps: List<AppEntry> = emptyList(),
    val selectedGamePackage: String? = null,
    val selectedGameForOption: AppEntry? = null,
    val isAddGameDialogOpen: Boolean = false,
    val isShortcutsDialogOpen: Boolean = false,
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
    val socCutoffMilliC: Int = 85000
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
    fun getCustomTouchProfile(packageName: String): TouchProfile
    suspend fun saveAndApplyGlobalTouchProfile(profile: TouchProfile, orientation: Int) {}
    fun setBatteryProtectionFloor(floorPct: Int) {}
    fun setThermalThresholdBattery(deciC: Int) {}
    fun setThermalThresholdSoc(milliC: Int) {}
    fun setGameEnabled(packageName: String, enabled: Boolean) {}
    fun setSidebarShortcutPackages(packages: List<String>) {}
    fun saveGameProfile(packageName: String, update: DashboardGameProfileUpdate)
    fun removeGameFromLibrary(packageName: String)
    fun refreshSidebarShortcuts()
    suspend fun launchGame(app: AppEntry): Boolean

    companion object {
        private val DEFAULT_NULL_ROOT_FLOW: StateFlow<Boolean?> = MutableStateFlow(null)
        private val DEFAULT_RECONCILE_FLOW: StateFlow<Long> = MutableStateFlow(0L)
    }
}

internal suspend fun executeLaunchWithRollback(
    markPending: () -> Unit,
    clearPending: () -> Unit,
    applyTuning: suspend () -> Unit,
    startActivityOnMain: suspend () -> Unit,
    notifyManualLaunchOnMain: suspend () -> Unit,
    stopManualLaunchIfActive: () -> Unit,
    isAnotherGameActive: () -> Boolean,
    restoreDefaultMode: suspend () -> Unit,
    onError: (Exception) -> Unit = {}
): Boolean {
    markPending()
    var tuningApplied = false
    var activityStarted = false
    var manualLaunchNotified = false
    try {
        tuningApplied = true
        applyTuning()
        startActivityOnMain()
        activityStarted = true
        notifyManualLaunchOnMain()
        manualLaunchNotified = true
        return true
    } catch (ce: CancellationException) {
        withContext(NonCancellable) {
            if (activityStarted && !manualLaunchNotified) {
                runCatching { notifyManualLaunchOnMain() }
            } else if (!activityStarted) {
                clearPending()
                if (manualLaunchNotified) {
                    runCatching { stopManualLaunchIfActive() }
                } else if (tuningApplied && !isAnotherGameActive()) {
                    runCatching { restoreDefaultMode() }
                }
            }
            Unit
        }
        throw ce
    } catch (e: Exception) {
        withContext(NonCancellable) {
            clearPending()
            if (manualLaunchNotified || !activityStarted) {
                runCatching { stopManualLaunchIfActive() }
            }
            if (!activityStarted && tuningApplied && !isAnotherGameActive()) {
                runCatching { restoreDefaultMode() }
            }
            Unit
        }
        onError(e)
        return false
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

    override fun readInitialPrefs(): DashboardInitialPrefs {
        return DashboardInitialPrefs(
            autoGameDetection = GameConfigManager.isAutoDetectEnabled(appContext),
            isGlobalCpuLockEnabled = GameConfigManager.isGlobalCpuLockDefault(appContext),
            isGlobalBypassEnabled = GameConfigManager.isGlobalBypassDefault(appContext),
            isTelemetryShieldEnabled = GameConfigManager.isTelemetryShieldEnabled(appContext),
            isThermalBypassEnabled = GameConfigManager.isThermalBypassEnabled(appContext),
            sidebarEdgeSide = GameConfigManager.getSidebarEdge(appContext),
            globalTouchProfile = GameConfigManager.getGlobalTouchProfile(appContext),
            batteryFloorPct = GameConfigManager.getBatteryProtectionFloor(appContext),
            batteryCutoffDeciC = GameConfigManager.getThermalThresholdBattery(appContext),
            socCutoffMilliC = GameConfigManager.getThermalThresholdSoc(appContext)
        )
    }

    override fun readAutoDetectEnabled(): Boolean {
        return GameConfigManager.isAutoDetectEnabled(appContext)
    }

    override suspend fun checkRootGranted(): Boolean? {
        return RootManager.rootState.value
    }

    override fun requestRootRetry() {
        RootManager.requestRootAsync(null)
    }

    override suspend fun requestRootRetryAwait(): Boolean? {
        val deferred = CompletableDeferred<Boolean>()
        RootManager.requestRootAsync { granted ->
            deferred.complete(granted)
        }
        return deferred.await()
    }

    override suspend fun inspectGyroHardware() {
        GyroBoostController.inspectHardware(appContext)
    }

    override suspend fun loadLibraryApps(): List<AppEntry> {
        return GameConfigManager.loadLibraryApps(appContext)
    }

    override suspend fun getAvailableRamMb(): Long {
        return telemetryController.getAvailableRamMb()
    }

    override suspend fun getSidebarShortcutCount(): Int {
        return GameConfigManager.getSidebarShortcutPackages(appContext).size
    }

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
                if (soc != null && bat != null) {
                    GameSpaceNative.recordDirectJniSuccess()
                } else {
                    GameSpaceNative.recordDirectJniFailure()
                }
            } else {
                GameSpaceNative.recordDirectJniFailure()
            }
        }
        if (soc == null || bat == null) {
            val statusJson = RustEngineBridge.execStatusJson(appContext)
            if (statusJson != null) {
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
        if (enabled) {
            GameDetectorService.startMonitoring(appContext)
        } else {
            GameDetectorService.stopMonitoring(appContext)
        }
    }

    override fun setGlobalCpuLockDefault(enabled: Boolean) {
        GameConfigManager.setGlobalCpuLockDefault(appContext, enabled)
    }

    override fun setGlobalBypassDefault(enabled: Boolean) {
        GameConfigManager.setGlobalBypassDefault(appContext, enabled)
    }

    override suspend fun toggleGlobalHud(enabled: Boolean) {
        val intent = Intent(appContext, FloatingOverlayService::class.java)
        if (enabled) {
            if (!Settings.canDrawOverlays(appContext)) {
                val grantedViaRoot = withContext(Dispatchers.IO) {
                    if (RootManager.isRootGranted()) {
                        UsageMonitorHelper.ensurePermissionsAndCleanLegacy(
                            force = true,
                            context = appContext
                        )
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
                if (!FloatingOverlayService.isRunning) {
                    appContext.startForegroundService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "toggleGlobalHud failed: ${e.message}")
            }
        } else {
            try {
                if (FloatingOverlayService.isRunning) {
                    appContext.stopService(intent)
                }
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
        val ok = if (enabled) {
            telemetryController.disableAllTelemetry(appContext)
        } else {
            telemetryController.restoreTelemetry(appContext)
        }
        if (ok) {
            GameConfigManager.setTelemetryShieldEnabled(appContext, enabled)
        }
        return ok
    }

    override fun setThermalBypassEnabled(enabled: Boolean) {
        GameConfigManager.setThermalBypassEnabled(appContext, enabled)
    }

    override suspend fun repairLegacyTelemetry(): Boolean {
        if (!RootManager.isRootGranted()) return false
        val ok = telemetryController.repairLegacyTelemetry(appContext)
        if (ok) {
            GameConfigManager.setTelemetryShieldEnabled(appContext, false)
        }
        return ok
    }

    override suspend fun clearBackgroundProcesses(): TelemetryAndBackgroundController.CleanResult {
        return telemetryController.clearBackgroundProcesses()
    }

    override suspend fun runTelemetryVerification(): TelemetryAndBackgroundController.TelemetryVerificationReport {
        return telemetryController.runLiveVerification()
    }

    override suspend fun setManualGyroLock(enabled: Boolean) {
        GyroBoostController.setManualLock(appContext, enabled)
    }

    override fun getCustomTouchProfile(packageName: String): TouchProfile {
        return GameConfigManager.getCustomTouchProfile(appContext, packageName)
    }

    override suspend fun saveAndApplyGlobalTouchProfile(profile: TouchProfile, orientation: Int) {
        GameConfigManager.saveGlobalTouchProfile(appContext, profile)
        val runningGame = GameDetectorService.activeGamePackage
        if (runningGame != null) {
            val effectiveForRunning = GameConfigManager.getCustomTouchProfile(appContext, runningGame)
            delay(40L)
            touchController.applyTouchProfile(effectiveForRunning, appContext, orientationOverride = orientation)
        }
    }

    override fun setBatteryProtectionFloor(floorPct: Int) {
        GameConfigManager.setBatteryProtectionFloor(appContext, floorPct)
        GameDetectorService.notifyThresholdsUpdated(appContext)
    }

    override fun setThermalThresholdBattery(deciC: Int) {
        GameConfigManager.setThermalThresholdBattery(appContext, deciC)
        GameDetectorService.notifyThresholdsUpdated(appContext)
    }

    override fun setThermalThresholdSoc(milliC: Int) {
        GameConfigManager.setThermalThresholdSoc(appContext, milliC)
        GameDetectorService.notifyThresholdsUpdated(appContext)
    }

    override fun setGameEnabled(packageName: String, enabled: Boolean) {
        GameConfigManager.setGameEnabled(appContext, packageName, enabled)
        if (enabled && GameConfigManager.isAutoDetectEnabled(appContext)) {
            GameDetectorService.startMonitoring(appContext)
        }
    }

    override fun setSidebarShortcutPackages(packages: List<String>) {
        GameConfigManager.setSidebarShortcutPackages(appContext, packages)
    }

    override fun saveGameProfile(packageName: String, update: DashboardGameProfileUpdate) {
        GameConfigManager.setGamePerfLevel(appContext, packageName, update.perfLevel)
        GameConfigManager.setGameRefreshRate(appContext, packageName, update.refreshRate)
        if (update.touchModified) {
            GameConfigManager.saveCustomTouchProfile(appContext, packageName, update.touchProfile)
        }
        GameConfigManager.setAppBypassCharging(appContext, packageName, update.bypass)
        GameConfigManager.setAppOverlayEnabled(appContext, packageName, update.hud)
        GameConfigManager.setAppGyroLockEnabled(appContext, packageName, update.gyroLock)
        GameConfigManager.setAppFpsgoDisabled(appContext, packageName, update.fpsgoBypass)
    }

    override fun removeGameFromLibrary(packageName: String) {
        GameConfigManager.setGameEnabled(appContext, packageName, false)
    }

    override fun refreshSidebarShortcuts() {
        FloatingOverlayService.refreshShortcuts()
    }

    override suspend fun launchGame(app: AppEntry): Boolean {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(app.packageName)
        if (launchIntent == null) {
            GameDetectorService.clearManualLaunchPending(app.packageName)
            return false
        }
        val tuner = KernelTuner()
        return executeLaunchWithRollback(
            markPending = { GameDetectorService.markManualLaunchPending(app.packageName) },
            clearPending = { GameDetectorService.clearManualLaunchPending(app.packageName) },
            applyTuning = {
                GameDetectorService.sessionLifecycleMutex.withLock {
                    val customProfile = GameConfigManager.getCustomTouchProfile(appContext, app.packageName)
                    val perfLevel = GameConfigManager.getGamePerfLevel(appContext, app.packageName)
                    val enableCpuLock = (perfLevel == "extreme")
                    val enableBypass = GameConfigManager.isAppBypassCharging(appContext, app.packageName)
                    val enableGyroLock = GameConfigManager.isAppGyroLockEnabled(appContext, app.packageName)
                    val enableFpsgoBypass = GameConfigManager.isAppFpsgoDisabled(appContext, app.packageName)
                    val refreshRate = GameConfigManager.getGameRefreshRate(appContext, app.packageName)
                    val thermalBypass = GameConfigManager.isThermalBypassEnabled(appContext)
                    tuner.applyExtremeMode(
                        enableCpuLock = enableCpuLock,
                        touchProfile = customProfile,
                        enableBypassCharging = enableBypass,
                        enableGyroLock = enableGyroLock,
                        enableThermalBypass = thermalBypass,
                        enableFpsgoBypass = enableFpsgoBypass,
                        perfLevel = perfLevel,
                        refreshRate = refreshRate,
                        context = appContext
                    )
                }
            },
            startActivityOnMain = {
                withContext(Dispatchers.Main) {
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    appContext.startActivity(launchIntent)
                }
            },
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
            onError = { e ->
                Log.w(TAG, "Failed launching ${app.packageName}: ${e.message}")
            }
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
            socCutoffMilliC = initialPrefs.socCutoffMilliC
        )
    )
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private val _statusMessages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val statusMessages: SharedFlow<String> = _statusMessages.asSharedFlow()

    private var isInitialized = false
    private var rootObserverJob: Job? = null
    private var reconcileObserverJob: Job? = null
    private var refreshLibraryJob: Job? = null
    private var miniTelemetryJob: Job? = null
    private var telemetryShieldJob: Job? = null
    private var repairTelemetryJob: Job? = null
    private var touchProfilesJob: Job? = null
    private var globalTouchCommitJob: Job? = null
    private var globalHudJob: Job? = null
    private var launchJob: Job? = null

    private val telemetryShieldMutex = Mutex()
    private val telemetryShieldLock = Any()
    private var confirmedTelemetryShield: Boolean = initialPrefs.isTelemetryShieldEnabled
    private var pendingTelemetryShield: Boolean? = null
    private var telemetryShieldActive: Boolean = false
    private var telemetryShieldWorkerToken: Long = 0L

    private var lastLibrarySaveJob: Job? = null
    private val shortcutsLock = Any()
    private var pendingShortcuts: List<String>? = null
    private var shortcutsSaveActive: Boolean = false
    private var shortcutsSaveToken: Long = 0L
    private var shortcutsSaveJob: Job? = null

    private val thresholdPersistMutex = Mutex()
    private val thresholdLock = Any()
    private var dirtyBatteryFloor = false
    private var dirtyBatteryCutoff = false
    private var dirtySocCutoff = false
    private var thresholdPersistActive = false
    private var thresholdPersistToken = 0L
    private val globalTouchMutex = Mutex()

    private fun emitStatus(message: String) {
        _statusMessages.tryEmit(message)
    }

    private fun launchGuarded(
        dispatcher: CoroutineDispatcher = mainDispatcher,
        errorTag: String = "operation",
        errorMessage: String? = null,
        onError: () -> Unit = {},
        block: suspend () -> Unit
    ): Job {
        return scope.launch(dispatcher) {
            try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "$errorTag failed: ${e.message}")
                onError()
                if (errorMessage != null) {
                    emitStatus(errorMessage)
                }
            }
        }
    }

    fun initialize() {
        if (isInitialized) return
        isInitialized = true

        rootObserverJob = scope.launch(mainDispatcher) {
            dataSource.rootStateFlow.collect { granted ->
                val prev = _uiState.value.isRootGranted
                if (granted != null || prev == null) {
                    _uiState.update { it.copy(isRootGranted = granted) }
                }
                if (granted == true && prev != true) {
                    refreshPrefs()
                    readMiniTelemetry()
                }
            }
        }

        var lastHandledReconcile = initialReconcileEvent
        reconcileObserverJob = scope.launch(mainDispatcher) {
            dataSource.reconcileEventFlow.collect { event ->
                if (event > lastHandledReconcile) {
                    lastHandledReconcile = event
                    refreshPrefs()
                    if (_uiState.value.selectedTab == 0) {
                        readMiniTelemetry()
                    }
                }
            }
        }

        if (dataSource.rootStateFlow.value == null) {
            launchGuarded(
                errorTag = "checkRootGranted",
                onError = { _uiState.update { it.copy(isRootGranted = false) } }
            ) {
                val rootOk = withContext(ioDispatcher) { dataSource.checkRootGranted() }
                if (rootOk != null) {
                    _uiState.update { it.copy(isRootGranted = rootOk) }
                }
            }
        }

        refreshLibrary()
        if (_uiState.value.selectedTab == 0) {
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
            val result = withContext(ioDispatcher) { dataSource.requestRootRetryAwait() }
            if (result != null) {
                val prev = _uiState.value.isRootGranted
                _uiState.update { it.copy(isRootGranted = result) }
                if (result && prev != true) {
                    refreshPrefs()
                    readMiniTelemetry()
                }
            }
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
        val shieldBusy = telemetryShieldJob?.isActive == true || repairTelemetryJob?.isActive == true
        if (!shieldBusy) {
            confirmedTelemetryShield = prefs.isTelemetryShieldEnabled
        }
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
                socCutoffMilliC = prefs.socCutoffMilliC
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
            readMiniTelemetry()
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
            withContext(NonCancellable) {
                dataSource.setGameEnabled(packageName, enabled)
            }
        }
    }

    fun onAddGameDialogDismissed() {
        _uiState.update { it.copy(isAddGameDialogOpen = false) }
        val pending = lastLibrarySaveJob
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded(errorTag = "onAddGameDialogDismissed") {
            pending?.join()
            refreshLibraryInternal()
        }
    }

    fun setShortcutsDialogOpen(open: Boolean) {
        _uiState.update { it.copy(isShortcutsDialogOpen = open) }
    }

    fun saveSidebarShortcuts(packages: List<String>) {
        val workerToken = synchronized(shortcutsLock) {
            pendingShortcuts = packages.toList()
            if (shortcutsSaveActive) {
                -1L
            } else {
                shortcutsSaveActive = true
                ++shortcutsSaveToken
            }
        }
        if (workerToken < 0L) return
        shortcutsSaveJob = launchGuarded(
            dispatcher = ioDispatcher,
            errorTag = "saveSidebarShortcuts",
            errorMessage = "Failed to save sidebar shortcuts"
        ) {
            try {
                while (true) {
                    val snapshot = synchronized(shortcutsLock) {
                        val next = pendingShortcuts
                        if (next == null) {
                            if (shortcutsSaveToken == workerToken) {
                                shortcutsSaveActive = false
                            }
                            return@launchGuarded
                        }
                        pendingShortcuts = null
                        next
                    }
                    withContext(NonCancellable) {
                        dataSource.setSidebarShortcutPackages(snapshot)
                    }
                }
            } finally {
                synchronized(shortcutsLock) {
                    if (shortcutsSaveToken == workerToken) {
                        shortcutsSaveActive = false
                    }
                }
            }
        }
    }

    fun onShortcutsDialogDismissed() {
        _uiState.update { it.copy(isShortcutsDialogOpen = false) }
        val pending = shortcutsSaveJob
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded(errorTag = "onShortcutsDialogDismissed") {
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
        refreshLibraryJob = launchGuarded(errorTag = "refreshLibrary") {
            refreshLibraryInternal()
        }
    }

    private suspend fun refreshLibraryInternal() {
        val (added, ram, shortcutsCount) = withContext(ioDispatcher) {
            dataSource.inspectGyroHardware()
            val apps = dataSource.loadLibraryApps()
            val availRam = dataSource.getAvailableRamMb()
            val count = dataSource.getSidebarShortcutCount()
            Triple(apps, availRam, count)
        }
        _uiState.update { current ->
            val currentSelected = current.selectedGamePackage
            val resolvedSelected = if (currentSelected != null && added.any { it.packageName == currentSelected }) {
                currentSelected
            } else {
                added.firstOrNull()?.packageName
            }
            current.copy(
                libraryApps = added,
                selectedGamePackage = resolvedSelected,
                availableRamMb = ram,
                sidebarShortcutCount = shortcutsCount
            )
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
                    batTempC = mini.batTempC
                )
            }
        }
    }

    fun toggleAutoDetection(enabled: Boolean) {
        _uiState.update { it.copy(autoGameDetection = enabled) }
        try {
            dataSource.setAutoDetectEnabled(enabled)
        } catch (e: Exception) {
            Log.w(TAG, "toggleAutoDetection failed: ${e.message}")
            _uiState.update { it.copy(autoGameDetection = !enabled) }
            emitStatus("Failed to update auto-boost setting")
        }
    }

    fun toggleGlobalCpuLock(enabled: Boolean) {
        _uiState.update { it.copy(isGlobalCpuLockEnabled = enabled) }
        try {
            dataSource.setGlobalCpuLockDefault(enabled)
            refreshLibrary()
        } catch (e: Exception) {
            Log.w(TAG, "toggleGlobalCpuLock failed: ${e.message}")
            _uiState.update { it.copy(isGlobalCpuLockEnabled = !enabled) }
            emitStatus("Failed to update default CPU lock")
        }
    }

    fun toggleGlobalBypass(enabled: Boolean) {
        _uiState.update { it.copy(isGlobalBypassEnabled = enabled) }
        try {
            dataSource.setGlobalBypassDefault(enabled)
            refreshLibrary()
        } catch (e: Exception) {
            Log.w(TAG, "toggleGlobalBypass failed: ${e.message}")
            _uiState.update { it.copy(isGlobalBypassEnabled = !enabled) }
            emitStatus("Failed to update default charge-stop")
        }
    }

    fun toggleGlobalHud(enabled: Boolean) {
        if (globalHudJob?.isActive == true) return
        globalHudJob = launchGuarded(
            errorTag = "toggleGlobalHud",
            errorMessage = "Failed to toggle floating sidebar"
        ) {
            dataSource.toggleGlobalHud(enabled)
        }
    }

    fun selectSidebarEdge(edge: String) {
        _uiState.update { it.copy(sidebarEdgeSide = edge) }
        try {
            dataSource.setSidebarEdge(edge)
        } catch (e: Exception) {
            Log.w(TAG, "selectSidebarEdge failed: ${e.message}")
            emitStatus("Failed to update sidebar edge")
        }
    }

    fun toggleTelemetryShield(enabled: Boolean) {
        _uiState.update { it.copy(isTelemetryShieldEnabled = enabled) }
        val workerToken = synchronized(telemetryShieldLock) {
            pendingTelemetryShield = enabled
            if (telemetryShieldActive) {
                -1L
            } else {
                telemetryShieldActive = true
                ++telemetryShieldWorkerToken
            }
        }
        if (workerToken < 0L) return
        telemetryShieldJob = scope.launch(mainDispatcher) {
            try {
                telemetryShieldMutex.withLock {
                    while (true) {
                        val target = synchronized(telemetryShieldLock) {
                            val next = pendingTelemetryShield
                            if (next == null) {
                                if (telemetryShieldWorkerToken == workerToken) {
                                    telemetryShieldActive = false
                                }
                                return@withLock
                            }
                            pendingTelemetryShield = null
                            next
                        }
                        val succeeded = try {
                            withContext(ioDispatcher + NonCancellable) {
                                dataSource.setTelemetryShield(target)
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            Log.w(TAG, "toggleTelemetryShield($target) failed: ${e.message}")
                            false
                        }
                        if (succeeded) {
                            confirmedTelemetryShield = target
                        } else {
                            val hasNewer = synchronized(telemetryShieldLock) { pendingTelemetryShield != null }
                            if (!hasNewer) {
                                _uiState.update { it.copy(isTelemetryShieldEnabled = confirmedTelemetryShield) }
                                emitStatus("Root permission required to update diagnostic settings")
                            }
                        }
                    }
                }
            } finally {
                synchronized(telemetryShieldLock) {
                    if (telemetryShieldWorkerToken == workerToken) {
                        telemetryShieldActive = false
                    }
                }
            }
        }
    }

    fun toggleThermalBypass(enabled: Boolean) {
        _uiState.update { it.copy(isThermalBypassEnabled = enabled) }
        try {
            dataSource.setThermalBypassEnabled(enabled)
        } catch (e: Exception) {
            Log.w(TAG, "toggleThermalBypass failed: ${e.message}")
            _uiState.update { it.copy(isThermalBypassEnabled = !enabled) }
            emitStatus("Failed to update thermal bypass setting")
        }
    }

    fun repairLegacyTelemetry() {
        repairTelemetryJob = launchGuarded(
            errorTag = "repairLegacyTelemetry",
            errorMessage = "Failed to restore diagnostic settings"
        ) {
            telemetryShieldMutex.withLock {
                synchronized(telemetryShieldLock) {
                    pendingTelemetryShield = null
                }
                val ok = withContext(ioDispatcher + NonCancellable) {
                    dataSource.repairLegacyTelemetry()
                }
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
        globalTouchCommitJob = launchGuarded(
            errorTag = "commitGlobalTouchProfile",
            errorMessage = "Failed to save touch profile"
        ) {
            globalTouchMutex.withLock {
                withContext(ioDispatcher + NonCancellable) {
                    dataSource.saveAndApplyGlobalTouchProfile(profile, orientation)
                }
            }
            refreshTouchProfiles()
        }
    }

    private fun scheduleThresholdPersist(
        floor: Boolean = false,
        batCutoff: Boolean = false,
        socCutoff: Boolean = false
    ) {
        val workerToken = synchronized(thresholdLock) {
            if (floor) dirtyBatteryFloor = true
            if (batCutoff) dirtyBatteryCutoff = true
            if (socCutoff) dirtySocCutoff = true
            if (thresholdPersistActive) {
                -1L
            } else {
                thresholdPersistActive = true
                ++thresholdPersistToken
            }
        }
        if (workerToken < 0L) return
        launchGuarded(
            dispatcher = ioDispatcher,
            errorTag = "persistSafetyThresholds",
            errorMessage = "Failed to save safety guard limit"
        ) {
            try {
                thresholdPersistMutex.withLock {
                    while (true) {
                        val (doFloor, doBat, doSoc) = synchronized(thresholdLock) {
                            val flags = Triple(dirtyBatteryFloor, dirtyBatteryCutoff, dirtySocCutoff)
                            if (!flags.first && !flags.second && !flags.third) {
                                if (thresholdPersistToken == workerToken) {
                                    thresholdPersistActive = false
                                }
                                return@withLock
                            }
                            dirtyBatteryFloor = false
                            dirtyBatteryCutoff = false
                            dirtySocCutoff = false
                            flags
                        }
                        val snap = _uiState.value
                        withContext(NonCancellable) {
                            if (doFloor) dataSource.setBatteryProtectionFloor(snap.batteryFloorPct)
                            if (doBat) dataSource.setThermalThresholdBattery(snap.batteryCutoffDeciC)
                            if (doSoc) dataSource.setThermalThresholdSoc(snap.socCutoffMilliC)
                        }
                    }
                }
            } finally {
                synchronized(thresholdLock) {
                    if (thresholdPersistToken == workerToken) {
                        thresholdPersistActive = false
                    }
                }
            }
        }
    }

    fun updateBatteryFloorPct(floorPct: Int) {
        val clamped = floorPct.coerceIn(10, 50)
        _uiState.update { it.copy(batteryFloorPct = clamped) }
        scheduleThresholdPersist(floor = true)
    }

    fun updateBatteryCutoffDeciC(deciC: Int) {
        val clamped = deciC.coerceIn(450, 550)
        _uiState.update { it.copy(batteryCutoffDeciC = clamped) }
        scheduleThresholdPersist(batCutoff = true)
    }

    fun updateSocCutoffMilliC(milliC: Int) {
        val clamped = milliC.coerceIn(78000, 95000)
        _uiState.update { it.copy(socCutoffMilliC = clamped) }
        scheduleThresholdPersist(socCutoff = true)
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
                if (res.freedMemMb > 0L) {
                    emitStatus("Reclaimed ${res.freedMemMb} MB RAM")
                } else {
                    emitStatus("RAM already optimal (0 MB reclaimed)")
                }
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

    fun auditTelemetry() {
        if (_uiState.value.isAuditingTelemetry) return
        _uiState.update { it.copy(isAuditingTelemetry = true) }
        scope.launch(mainDispatcher) {
            try {
                val report = withContext(ioDispatcher) { dataSource.runTelemetryVerification() }
                _uiState.update {
                    it.copy(
                        auditReport = report,
                        isAuditingTelemetry = false,
                        isAuditDialogOpen = true
                    )
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isAuditingTelemetry = false) }
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "auditTelemetry failed: ${e.message}")
                _uiState.update { it.copy(isAuditingTelemetry = false) }
                emitStatus("Failed to verify diagnostic settings")
            }
        }
    }

    fun reAuditTelemetry() {
        if (_uiState.value.isAuditingTelemetry) return
        _uiState.update { it.copy(isAuditingTelemetry = true) }
        scope.launch(mainDispatcher) {
            try {
                val report = withContext(ioDispatcher) { dataSource.runTelemetryVerification() }
                _uiState.update {
                    it.copy(
                        auditReport = report,
                        isAuditingTelemetry = false
                    )
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isAuditingTelemetry = false) }
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "reAuditTelemetry failed: ${e.message}")
                _uiState.update { it.copy(isAuditingTelemetry = false) }
                emitStatus("Failed to re-verify diagnostic settings")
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
                packages.associateWith { pkg -> dataSource.getCustomTouchProfile(pkg) }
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

    fun saveGameProfile(app: AppEntry, update: DashboardGameProfileUpdate) {
        _uiState.update { it.copy(selectedGameForOption = null) }
        touchProfilesJob?.cancel()
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded(
            errorTag = "saveGameProfile(${app.packageName})",
            errorMessage = "Failed to save profile for ${app.appName}"
        ) {
            withContext(ioDispatcher + NonCancellable) {
                dataSource.saveGameProfile(app.packageName, update)
            }
            refreshLibraryInternal()
        }
    }

    fun saveAndLaunchGame(app: AppEntry, update: DashboardGameProfileUpdate) {
        if (launchJob?.isActive == true || _uiState.value.isLaunching) {
            saveGameProfile(app, update)
            emitStatus("Launch already in progress; saved profile for ${app.appName}")
            return
        }
        _uiState.update { it.copy(selectedGameForOption = null, isLaunching = true) }
        val updatedApp = app.copy(
            perfLevel = update.perfLevel,
            refreshRate = update.refreshRate,
            touchProfile = update.touchProfile,
            isBypassEnabled = update.bypass,
            isOverlayEnabled = update.hud,
            isGyroLockEnabled = update.gyroLock,
            isFpsgoDisabled = update.fpsgoBypass,
            isCpuLockEnabled = (update.perfLevel == "extreme")
        )
        touchProfilesJob?.cancel()
        launchJob = scope.launch(mainDispatcher) {
            try {
                withContext(ioDispatcher + NonCancellable) {
                    dataSource.saveGameProfile(app.packageName, update)
                }
                refreshLibraryJob?.cancel()
                val refreshJob = launchGuarded(errorTag = "saveAndLaunchRefresh") {
                    refreshLibraryInternal()
                }
                refreshLibraryJob = refreshJob
                refreshJob.join()
                val launched = withContext(ioDispatcher) {
                    dataSource.launchGame(updatedApp)
                }
                if (!launched) {
                    emitStatus("Unable to launch ${app.appName}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "saveAndLaunchGame(${app.packageName}) failed: ${e.message}")
                emitStatus("Failed to launch ${app.appName}")
            } finally {
                _uiState.update { it.copy(isLaunching = false) }
            }
        }
    }

    fun removeGameFromLibrary(app: AppEntry) {
        _uiState.update { it.copy(selectedGameForOption = null) }
        touchProfilesJob?.cancel()
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded(
            errorTag = "removeGameFromLibrary(${app.packageName})",
            errorMessage = "Failed to remove ${app.appName}"
        ) {
            withContext(ioDispatcher + NonCancellable) {
                dataSource.removeGameFromLibrary(app.packageName)
            }
            refreshLibraryInternal()
        }
    }

    fun launchGame(app: AppEntry) {
        if (launchJob?.isActive == true || _uiState.value.isLaunching) return
        _uiState.update { it.copy(isLaunching = true) }
        launchJob = scope.launch(mainDispatcher) {
            try {
                val launched = withContext(ioDispatcher) {
                    dataSource.launchGame(app)
                }
                if (!launched) {
                    emitStatus("Unable to launch ${app.appName}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "launchGame(${app.packageName}) failed: ${e.message}")
                emitStatus("Failed to launch ${app.appName}")
            } finally {
                _uiState.update { it.copy(isLaunching = false) }
            }
        }
    }

    companion object {
        private const val TAG = "DashboardStateHolder"
    }
}
