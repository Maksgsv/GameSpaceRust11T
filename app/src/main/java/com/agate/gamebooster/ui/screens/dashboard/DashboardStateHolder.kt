package com.agate.gamebooster.ui.screens.dashboard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    val sidebarEdgeSide: String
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
    val isCleaning: Boolean = false,
    val isAuditingTelemetry: Boolean = false,
    val auditReport: TelemetryAndBackgroundController.TelemetryVerificationReport? = null,
    val sidebarEdgeSide: String = "left",
    val sidebarShortcutCount: Int = 0
)

interface DashboardDataSource {
    fun readInitialPrefs(): DashboardInitialPrefs
    fun readAutoDetectEnabled(): Boolean
    suspend fun checkRootGranted(): Boolean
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
    suspend fun setTelemetryShield(enabled: Boolean)
    fun setThermalBypassEnabled(enabled: Boolean)
    suspend fun repairLegacyTelemetry()
    suspend fun clearBackgroundProcesses(): TelemetryAndBackgroundController.CleanResult
    suspend fun runTelemetryVerification(): TelemetryAndBackgroundController.TelemetryVerificationReport
    suspend fun setManualGyroLock(enabled: Boolean)
    fun getCustomTouchProfile(packageName: String): TouchProfile
    fun saveGameProfile(packageName: String, update: DashboardGameProfileUpdate)
    fun removeGameFromLibrary(packageName: String)
    fun refreshSidebarShortcuts()
    suspend fun launchGame(app: AppEntry): Boolean
}

class AndroidDashboardDataSource(context: Context) : DashboardDataSource {
    private val appContext = context.applicationContext
    private val telemetryController = TelemetryAndBackgroundController()

    override fun readInitialPrefs(): DashboardInitialPrefs {
        return DashboardInitialPrefs(
            autoGameDetection = GameConfigManager.isAutoDetectEnabled(appContext),
            isGlobalCpuLockEnabled = GameConfigManager.isGlobalCpuLockDefault(appContext),
            isGlobalBypassEnabled = GameConfigManager.isGlobalBypassDefault(appContext),
            isTelemetryShieldEnabled = GameConfigManager.isTelemetryShieldEnabled(appContext),
            isThermalBypassEnabled = GameConfigManager.isThermalBypassEnabled(appContext),
            sidebarEdgeSide = GameConfigManager.getSidebarEdge(appContext)
        )
    }

    override fun readAutoDetectEnabled(): Boolean {
        return GameConfigManager.isAutoDetectEnabled(appContext)
    }

    override suspend fun checkRootGranted(): Boolean {
        return RootManager.isRootGranted()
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
        val nativeBuf = LongArray(12)
        val ok = GameSpaceNative.isLoaded && GameSpaceNative.nativeReadTelemetry(nativeBuf)
        var soc = if (ok && nativeBuf[5] > 0L) (nativeBuf[5] / 1000L).toInt() else null
        var bat = if (ok && nativeBuf[6] > 0L) (nativeBuf[6] / 10L).toInt() else null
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
                    } catch (_: Exception) {
                    }
                    return
                }
            }
            try {
                if (!FloatingOverlayService.isRunning) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appContext.startForegroundService(intent)
                    } else {
                        appContext.startService(intent)
                    }
                }
            } catch (e: Exception) {
                Log.w("DashboardDataSource", "toggleGlobalHud failed: ${e.message}")
            }
        } else {
            try {
                if (FloatingOverlayService.isRunning) {
                    appContext.stopService(intent)
                }
            } catch (e: Exception) {
                Log.w("DashboardDataSource", "toggleGlobalHud stop failed: ${e.message}")
            }
        }
    }

    override fun setSidebarEdge(edge: String) {
        GameConfigManager.setSidebarEdge(appContext, edge)
        FloatingOverlayService.refreshEdgePosition()
    }

    override suspend fun setTelemetryShield(enabled: Boolean) {
        GameConfigManager.setTelemetryShieldEnabled(appContext, enabled)
        if (enabled) {
            telemetryController.disableAllTelemetry()
        } else {
            telemetryController.restoreTelemetry()
        }
    }

    override fun setThermalBypassEnabled(enabled: Boolean) {
        GameConfigManager.setThermalBypassEnabled(appContext, enabled)
    }

    override suspend fun repairLegacyTelemetry() {
        telemetryController.repairLegacyTelemetryChanges()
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
        GameDetectorService.markManualLaunchPending(app.packageName)
        val tuner = KernelTuner()
        var tuningApplied = false
        try {
            val customProfile = GameConfigManager.getCustomTouchProfile(appContext, app.packageName)
            val perfLevel = GameConfigManager.getGamePerfLevel(appContext, app.packageName)
            val enableCpuLock = (perfLevel == "extreme")
            val enableBypass = GameConfigManager.isAppBypassCharging(appContext, app.packageName)
            val enableGyroLock = GameConfigManager.isAppGyroLockEnabled(appContext, app.packageName)
            val enableFpsgoBypass = GameConfigManager.isAppFpsgoDisabled(appContext, app.packageName)
            val refreshRate = GameConfigManager.getGameRefreshRate(appContext, app.packageName)
            val thermalBypass = GameConfigManager.isThermalBypassEnabled(appContext)
            tuningApplied = true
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

            withContext(Dispatchers.Main) {
                GameDetectorService.notifyManualLaunch(appContext, app.packageName)
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(launchIntent)
            }
            return true
        } catch (ce: CancellationException) {
            GameDetectorService.clearManualLaunchPending(app.packageName)
            throw ce
        } catch (e: Exception) {
            GameDetectorService.clearManualLaunchPending(app.packageName)
            if (tuningApplied && GameDetectorService.activeGamePackage == null) {
                runCatching { tuner.restoreDefaultMode(appContext) }
            }
            Log.w("DashboardDataSource", "Failed launching ${app.packageName}: ${e.message}")
            return false
        }
    }
}

class DashboardStateHolder(
    private val dataSource: DashboardDataSource,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main
) {
    private val _uiState = MutableStateFlow(
        dataSource.readInitialPrefs().let { prefs ->
            DashboardUiState(
                autoGameDetection = prefs.autoGameDetection,
                isGlobalCpuLockEnabled = prefs.isGlobalCpuLockEnabled,
                isGlobalBypassEnabled = prefs.isGlobalBypassEnabled,
                isTelemetryShieldEnabled = prefs.isTelemetryShieldEnabled,
                isThermalBypassEnabled = prefs.isThermalBypassEnabled,
                sidebarEdgeSide = prefs.sidebarEdgeSide
            )
        }
    )
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private var refreshLibraryJob: Job? = null
    private var miniTelemetryJob: Job? = null
    private var telemetryShieldJob: Job? = null
    private var touchProfilesJob: Job? = null
    private var launchJob: Job? = null

    private fun launchGuarded(
        dispatcher: CoroutineDispatcher = mainDispatcher,
        onError: () -> Unit = {},
        block: suspend () -> Unit
    ): Job {
        return scope.launch(dispatcher) {
            try {
                block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                onError()
            }
        }
    }

    fun initialize() {
        launchGuarded(
            onError = { _uiState.update { it.copy(isRootGranted = false) } }
        ) {
            val rootOk = withContext(ioDispatcher) { dataSource.checkRootGranted() }
            _uiState.update { it.copy(isRootGranted = rootOk) }
        }
        refreshLibrary()
        if (_uiState.value.selectedTab == 0) {
            readMiniTelemetry()
        }
    }

    fun onResume() {
        val autoDetect = dataSource.readAutoDetectEnabled()
        _uiState.update { it.copy(autoGameDetection = autoDetect) }
        refreshLibrary()
    }

    fun selectTab(tab: Int) {
        _uiState.update { it.copy(selectedTab = tab) }
        if (tab == 0) {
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

    fun onAddGameDialogDismissed() {
        _uiState.update { it.copy(isAddGameDialogOpen = false) }
        refreshLibrary()
    }

    fun setShortcutsDialogOpen(open: Boolean) {
        _uiState.update { it.copy(isShortcutsDialogOpen = open) }
    }

    fun onShortcutsDialogDismissed() {
        _uiState.update { it.copy(isShortcutsDialogOpen = false) }
        dataSource.refreshSidebarShortcuts()
        refreshLibrary()
    }

    fun dismissAuditDialog() {
        _uiState.update { it.copy(isAuditDialogOpen = false) }
    }

    fun refreshLibrary() {
        refreshLibraryJob?.cancel()
        refreshLibraryJob = launchGuarded {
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
        miniTelemetryJob = launchGuarded {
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
        dataSource.setAutoDetectEnabled(enabled)
    }

    fun toggleGlobalCpuLock(enabled: Boolean) {
        _uiState.update { it.copy(isGlobalCpuLockEnabled = enabled) }
        dataSource.setGlobalCpuLockDefault(enabled)
        refreshLibrary()
    }

    fun toggleGlobalBypass(enabled: Boolean) {
        _uiState.update { it.copy(isGlobalBypassEnabled = enabled) }
        dataSource.setGlobalBypassDefault(enabled)
        refreshLibrary()
    }

    fun toggleGlobalHud(enabled: Boolean) {
        launchGuarded {
            dataSource.toggleGlobalHud(enabled)
        }
    }

    fun selectSidebarEdge(edge: String) {
        _uiState.update { it.copy(sidebarEdgeSide = edge) }
        dataSource.setSidebarEdge(edge)
    }

    fun toggleTelemetryShield(enabled: Boolean) {
        _uiState.update { it.copy(isTelemetryShieldEnabled = enabled) }
        telemetryShieldJob?.cancel()
        telemetryShieldJob = launchGuarded(ioDispatcher) {
            dataSource.setTelemetryShield(enabled)
        }
    }

    fun toggleThermalBypass(enabled: Boolean) {
        _uiState.update { it.copy(isThermalBypassEnabled = enabled) }
        dataSource.setThermalBypassEnabled(enabled)
    }

    fun repairLegacyTelemetry() {
        launchGuarded(ioDispatcher) {
            dataSource.repairLegacyTelemetry()
        }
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
                        availableRamMb = res.availableRamMb,
                        isCleaning = false
                    )
                }
            } catch (ce: CancellationException) {
                _uiState.update { it.copy(isCleaning = false) }
                throw ce
            } catch (_: Exception) {
                _uiState.update { it.copy(isCleaning = false) }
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
            } catch (_: Exception) {
                _uiState.update { it.copy(isAuditingTelemetry = false) }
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
            } catch (_: Exception) {
                _uiState.update { it.copy(isAuditingTelemetry = false) }
            }
        }
    }

    fun toggleGyroLock(enabled: Boolean) {
        launchGuarded(ioDispatcher) {
            dataSource.setManualGyroLock(enabled)
        }
    }

    fun refreshTouchProfiles() {
        touchProfilesJob?.cancel()
        touchProfilesJob = launchGuarded {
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
        launchGuarded {
            withContext(ioDispatcher) {
                dataSource.saveGameProfile(app.packageName, update)
            }
            refreshLibraryJob?.cancel()
            refreshLibraryInternal()
        }
    }

    fun saveAndLaunchGame(app: AppEntry, update: DashboardGameProfileUpdate) {
        if (launchJob?.isActive == true) return
        _uiState.update { it.copy(selectedGameForOption = null) }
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
        launchJob = launchGuarded {
            withContext(ioDispatcher) {
                dataSource.saveGameProfile(app.packageName, update)
            }
            refreshLibraryJob?.cancel()
            refreshLibraryInternal()
            withContext(ioDispatcher) {
                dataSource.launchGame(updatedApp)
            }
        }
    }

    fun removeGameFromLibrary(app: AppEntry) {
        _uiState.update { it.copy(selectedGameForOption = null) }
        launchGuarded {
            withContext(ioDispatcher) {
                dataSource.removeGameFromLibrary(app.packageName)
            }
            refreshLibraryJob?.cancel()
            refreshLibraryInternal()
        }
    }

    fun launchGame(app: AppEntry) {
        if (launchJob?.isActive == true) return
        launchJob = launchGuarded(ioDispatcher) {
            dataSource.launchGame(app)
        }
    }
}
