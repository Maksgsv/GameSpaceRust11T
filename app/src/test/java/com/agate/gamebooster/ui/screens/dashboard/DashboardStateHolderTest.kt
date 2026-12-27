package com.agate.gamebooster.ui.screens.dashboard

import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.crosshair.CrosshairStyle
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.QuickToolSlot
import com.agate.gamebooster.model.TouchProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardStateHolderTest {

    private fun runHolderTest(
        block: suspend TestScope.(holderScope: CoroutineScope, dispatcher: TestDispatcher) -> Unit
    ) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holderScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            block(holderScope, dispatcher)
        } finally {
            holderScope.cancel()
        }
    }

    private class FakeDashboardDataSource : DashboardDataSource {
        val mutableRootState = MutableStateFlow<Boolean?>(null)
        val mutableReconcileEvent = MutableStateFlow(0L)

        override val rootStateFlow: StateFlow<Boolean?> get() = mutableRootState
        override val reconcileEventFlow: StateFlow<Long> get() = mutableReconcileEvent

        var initialPrefs = DashboardInitialPrefs(
            autoGameDetection = true,
            isGlobalCpuLockEnabled = true,
            isGlobalBypassEnabled = true,
            isTelemetryShieldEnabled = false,
            isThermalBypassEnabled = true,
            sidebarEdgeSide = "left",
            globalTouchProfile = TouchProfile.defaultProfile(),
            batteryFloorPct = 20,
            batteryCutoffDeciC = 480,
            socCutoffMilliC = 85000
        )
        var rootGranted: Boolean? = true
        var checkRootError: Throwable? = null
        var rootRetryCalls = 0
        var libraryApps = mutableListOf(
            AppEntry(packageName = "com.game.alpha", appName = "Alpha", isAddedToLibrary = true),
            AppEntry(packageName = "com.game.beta", appName = "Beta", isAddedToLibrary = true)
        )
        var loadLibraryHook: (suspend () -> List<AppEntry>)? = null
        var availableRamMb = 4096L
        var shortcutCount = 3
        var miniTelemetry = DashboardMiniTelemetry(availableRamMb = 4200L, socTempC = 44, batTempC = 33)
        var miniTelemetryHook: (suspend () -> DashboardMiniTelemetry)? = null
        var miniTelemetryCalls = 0
        var miniTelemetryError: Throwable? = null
        var cleanDeferred: CompletableDeferred<TelemetryAndBackgroundController.CleanResult>? = null
        var cleanError: Throwable? = null
        var cleanCalls = 0
        var cleanResult = TelemetryAndBackgroundController.CleanResult(
            freedMemMb = 512L,
            stoppedAppsCount = 4,
            availableRamMb = 4608L
        )
        var auditDeferred: CompletableDeferred<TelemetryAndBackgroundController.TelemetryVerificationReport>? = null
        var auditError: Throwable? = null
        var auditCalls = 0
        var auditReport = TelemetryAndBackgroundController.TelemetryVerificationReport(
            totalChecked = 4,
            totalBlocked = 4,
            items = listOf(
                TelemetryAndBackgroundController.VerificationItem("OS Diagnostics", "Usage", "Disabled", true)
            )
        )
        var savedProfiles = mutableListOf<Pair<String, DashboardGameProfileUpdate>>()
        var removedPackages = mutableListOf<String>()
        var launchedApps = mutableListOf<AppEntry>()
        var launchDeferred: CompletableDeferred<Boolean>? = null
        var launchReturnValue = true
        var customTouchOverrides = mutableMapOf<String, TouchProfile>()
        var savedGlobalTouch = mutableListOf<Pair<TouchProfile, Int>>()
        var savedBatteryFloors = mutableListOf<Int>()
        var savedBatteryCutoffs = mutableListOf<Int>()
        var savedSocCutoffs = mutableListOf<Int>()
        var gameEnabledEvents = mutableListOf<Pair<String, Boolean>>()
        var gameEnabledHook: ((String, Boolean) -> Unit)? = null
        var savedShortcuts = mutableListOf<List<String>>()
        var shortcutsRefreshed = 0
        var savedCrosshairConfigs = mutableListOf<CrosshairConfig>()
        var crosshairRefreshCalls = 0
        var savedQuickTools = mutableListOf<List<QuickToolSlot>>()
        var quickToolsRefreshCalls = 0
        var quickToolsResetCalls = 0
        var lastAutoDetect = true
        var lastGlobalCpuLock = true
        var lastGlobalBypass = true
        var lastSidebarEdge = "left"
        var hudCalls = mutableListOf<Boolean>()
        var hudDeferred: CompletableDeferred<Unit>? = null
        var telemetryShieldCalls = mutableListOf<Boolean>()
        var telemetryShieldHook: (suspend (Boolean) -> Boolean)? = null
        var telemetryShieldReturnValue = true
        var repairTelemetryReturnValue = true
        var repairTelemetryCalls = 0
        var lastThermalBypass = true
        var manualGyroLock: Boolean? = null

        override fun readInitialPrefs(): DashboardInitialPrefs = initialPrefs
        override fun readAutoDetectEnabled(): Boolean = lastAutoDetect
        override suspend fun checkRootGranted(): Boolean? {
            checkRootError?.let { throw it }
            return rootGranted
        }
        override fun requestRootRetry() {
            rootRetryCalls++
        }
        override suspend fun inspectGyroHardware() {}
        override suspend fun loadLibraryApps(): List<AppEntry> {
            loadLibraryHook?.let { return it.invoke() }
            return libraryApps.toList()
        }
        override suspend fun getAvailableRamMb(): Long = availableRamMb
        override suspend fun getSidebarShortcutCount(): Int = shortcutCount
        override suspend fun readMiniTelemetry(): DashboardMiniTelemetry {
            miniTelemetryCalls++
            miniTelemetryError?.let { throw it }
            miniTelemetryHook?.let { return it.invoke() }
            return miniTelemetry
        }

        override fun setAutoDetectEnabled(enabled: Boolean) {
            lastAutoDetect = enabled
            initialPrefs = initialPrefs.copy(autoGameDetection = enabled)
        }

        override fun setGlobalCpuLockDefault(enabled: Boolean) {
            lastGlobalCpuLock = enabled
            initialPrefs = initialPrefs.copy(isGlobalCpuLockEnabled = enabled)
        }

        override fun setGlobalBypassDefault(enabled: Boolean) {
            lastGlobalBypass = enabled
            initialPrefs = initialPrefs.copy(isGlobalBypassEnabled = enabled)
        }

        override suspend fun toggleGlobalHud(enabled: Boolean) {
            hudCalls.add(enabled)
            hudDeferred?.await()
        }

        override fun setSidebarEdge(edge: String) {
            lastSidebarEdge = edge
            initialPrefs = initialPrefs.copy(sidebarEdgeSide = edge)
        }

        override suspend fun setTelemetryShield(enabled: Boolean): Boolean {
            telemetryShieldCalls.add(enabled)
            telemetryShieldHook?.let { return it.invoke(enabled) }
            if (telemetryShieldReturnValue) {
                initialPrefs = initialPrefs.copy(isTelemetryShieldEnabled = enabled)
            }
            return telemetryShieldReturnValue
        }

        override fun setThermalBypassEnabled(enabled: Boolean) {
            lastThermalBypass = enabled
            initialPrefs = initialPrefs.copy(isThermalBypassEnabled = enabled)
        }

        override suspend fun repairLegacyTelemetry(): Boolean {
            repairTelemetryCalls++
            if (repairTelemetryReturnValue) {
                initialPrefs = initialPrefs.copy(isTelemetryShieldEnabled = false)
            }
            return repairTelemetryReturnValue
        }

        override suspend fun clearBackgroundProcesses(): TelemetryAndBackgroundController.CleanResult {
            cleanCalls++
            cleanError?.let { throw it }
            cleanDeferred?.let { return it.await() }
            return cleanResult
        }

        override suspend fun runTelemetryVerification(): TelemetryAndBackgroundController.TelemetryVerificationReport {
            auditCalls++
            auditError?.let { throw it }
            auditDeferred?.let { return it.await() }
            return auditReport
        }

        override suspend fun setManualGyroLock(enabled: Boolean) {
            manualGyroLock = enabled
        }

        val touchProfileRequests = mutableListOf<List<String>>()
        override fun getTouchProfiles(packages: List<String>): Map<String, TouchProfile> {
            touchProfileRequests.add(packages)
            return packages.associateWith { customTouchOverrides[it] ?: TouchProfile.defaultProfile() }
        }

        override suspend fun saveAndApplyGlobalTouchProfile(profile: TouchProfile, orientation: Int) {
            savedGlobalTouch.add(profile to orientation)
            initialPrefs = initialPrefs.copy(globalTouchProfile = profile)
        }

        override fun setBatteryProtectionFloor(floorPct: Int) {
            savedBatteryFloors.add(floorPct)
            initialPrefs = initialPrefs.copy(batteryFloorPct = floorPct)
        }

        override fun setThermalThresholdBattery(deciC: Int) {
            savedBatteryCutoffs.add(deciC)
            initialPrefs = initialPrefs.copy(batteryCutoffDeciC = deciC)
        }

        override fun setThermalThresholdSoc(milliC: Int) {
            savedSocCutoffs.add(milliC)
            initialPrefs = initialPrefs.copy(socCutoffMilliC = milliC)
        }

        override fun setGameEnabled(packageName: String, enabled: Boolean) {
            gameEnabledEvents.add(packageName to enabled)
            gameEnabledHook?.invoke(packageName, enabled)
            if (enabled) {
                if (libraryApps.none { it.packageName == packageName }) {
                    libraryApps.add(AppEntry(packageName = packageName, appName = packageName, isAddedToLibrary = true))
                }
            } else {
                libraryApps.removeAll { it.packageName == packageName }
            }
        }

        override fun setSidebarShortcutPackages(packages: List<String>) {
            savedShortcuts.add(packages)
            shortcutCount = packages.size
        }

        var failProfileSave = false
        override fun saveGameProfile(packageName: String, update: DashboardGameProfileUpdate) {
            check(!failProfileSave) { "simulated write error" }
            savedProfiles.add(packageName to update)
            val idx = libraryApps.indexOfFirst { it.packageName == packageName }
            if (idx >= 0) {
                libraryApps[idx] = libraryApps[idx].copy(
                    perfLevel = update.perfLevel,
                    refreshRate = update.refreshRate,
                    touchProfile = if (update.touchModified) update.touchProfile else libraryApps[idx].touchProfile,
                    isBypassEnabled = update.bypass,
                    isOverlayEnabled = update.hud,
                    isGyroLockEnabled = update.gyroLock,
                    isFpsgoDisabled = update.fpsgoBypass,
                    isCpuLockEnabled = (update.perfLevel == "extreme"),
                    saturationBoost = update.saturationBoost.coerceIn(1.0f, 2.0f)
                )
            }
        }

        override fun removeGameFromLibrary(packageName: String) {
            removedPackages.add(packageName)
            libraryApps.removeAll { it.packageName == packageName }
        }

        override fun refreshSidebarShortcuts() {
            shortcutsRefreshed++
        }

        override fun saveCrosshairConfig(config: CrosshairConfig) {
            savedCrosshairConfigs.add(config)
            initialPrefs = initialPrefs.copy(crosshairConfig = config)
        }

        override fun refreshOverlayCrosshair() {
            crosshairRefreshCalls++
        }

        override fun saveRightPanelTools(tools: List<QuickToolSlot>) {
            savedQuickTools.add(tools)
            initialPrefs = initialPrefs.copy(rightPanelTools = tools)
        }

        override fun resetRightPanelTools(): List<QuickToolSlot> {
            quickToolsResetCalls++
            val defaults = QuickToolSlot.defaultSlots()
            initialPrefs = initialPrefs.copy(rightPanelTools = defaults)
            return defaults
        }

        override fun refreshOverlayQuickTools() {
            quickToolsRefreshCalls++
        }

        override suspend fun launchGame(app: AppEntry): Boolean {
            launchedApps.add(app)
            launchDeferred?.let { return it.await() }
            return launchReturnValue
        }
    }

    @Test
    fun initializeLoadsRootLibraryShortcutsAndMiniTelemetry() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.initialize()
        advanceUntilIdle()

        val state = holder.uiState.value
        assertEquals(true, state.isRootGranted)
        assertEquals(2, state.libraryApps.size)
        assertEquals("com.game.alpha", state.selectedGamePackage)
        assertEquals(3, state.sidebarShortcutCount)
        assertEquals(4200L, state.availableRamMb)
        assertEquals(44, state.socTempC)
        assertEquals(33, state.batTempC)
    }

    @Test
    fun initializeHandlesRootErrorAndSkipsMiniTelemetryOnNonZeroTab() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        dataSource.checkRootError = IllegalStateException("su failure")
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.selectTab(1)
        holder.initialize()
        holder.initialize() // idempotent
        advanceUntilIdle()

        assertEquals(false, holder.uiState.value.isRootGranted)
        assertEquals(0, dataSource.miniTelemetryCalls)
    }

    @Test
    fun rootStateFlowAndReconcileEventUpdateUiStateReactively() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        dataSource.rootGranted = null // cold start handshake still pending
        dataSource.initialPrefs = dataSource.initialPrefs.copy(isTelemetryShieldEnabled = true)
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.initialize()
        advanceUntilIdle()
        assertNull(holder.uiState.value.isRootGranted)

        // Root resolves to granted on cold start
        dataSource.miniTelemetry = DashboardMiniTelemetry(5000L, socTempC = 49, batTempC = 36)
        dataSource.mutableRootState.value = true
        advanceUntilIdle()
        assertEquals(true, holder.uiState.value.isRootGranted)
        assertEquals(49, holder.uiState.value.socTempC)

        // Startup reconcile flips prefs
        dataSource.initialPrefs = dataSource.initialPrefs.copy(
            isTelemetryShieldEnabled = false,
            batteryFloorPct = 30
        )
        dataSource.mutableReconcileEvent.value = 1L
        advanceUntilIdle()
        assertFalse(holder.uiState.value.isTelemetryShieldEnabled)
        assertEquals(30, holder.uiState.value.batteryFloorPct)

        // Root denied + manual retry resets badge to null ("Checking")
        dataSource.mutableRootState.value = false
        advanceUntilIdle()
        assertEquals(false, holder.uiState.value.isRootGranted)
        holder.retryRootCheck()
        assertNull(holder.uiState.value.isRootGranted)
        advanceUntilIdle()
        assertEquals(1, dataSource.rootRetryCalls)
    }

    @Test
    fun onResumeRefreshesAllPrefsLibraryAndMiniTelemetry() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.initialize()
        advanceUntilIdle()

        val editedTouch = TouchProfile(isCustom = true, tapSensitivity = 5, edgeFilter = 2)
        dataSource.initialPrefs = DashboardInitialPrefs(
            autoGameDetection = false,
            isGlobalCpuLockEnabled = false,
            isGlobalBypassEnabled = false,
            isTelemetryShieldEnabled = true,
            isThermalBypassEnabled = false,
            sidebarEdgeSide = "right",
            globalTouchProfile = editedTouch,
            batteryFloorPct = 35,
            batteryCutoffDeciC = 510,
            socCutoffMilliC = 91000
        )
        dataSource.miniTelemetry = DashboardMiniTelemetry(3800L, socTempC = 52, batTempC = 39)
        holder.onResume()
        advanceUntilIdle()

        val state = holder.uiState.value
        assertFalse(state.autoGameDetection)
        assertFalse(state.isGlobalCpuLockEnabled)
        assertFalse(state.isGlobalBypassEnabled)
        assertTrue(state.isTelemetryShieldEnabled)
        assertFalse(state.isThermalBypassEnabled)
        assertEquals("right", state.sidebarEdgeSide)
        assertEquals(editedTouch, state.globalTouchProfile)
        assertEquals(35, state.batteryFloorPct)
        assertEquals(510, state.batteryCutoffDeciC)
        assertEquals(91000, state.socCutoffMilliC)
        assertEquals(52, state.socTempC)
        assertEquals(39, state.batTempC)
    }

    @Test
    fun selectTabClampsBoundsAndCancelsSupersededMiniTelemetry() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val slowTelemetry = CompletableDeferred<DashboardMiniTelemetry>()
        var attempts = 0
        dataSource.miniTelemetryHook = {
            attempts++
            if (attempts == 1) slowTelemetry.await()
            else DashboardMiniTelemetry(4800L, socTempC = 41, batTempC = 31)
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.selectTab(0)
        runCurrent()
        holder.selectTab(99)
        assertEquals(2, holder.uiState.value.selectedTab)
        holder.selectTab(-5)
        assertEquals(0, holder.uiState.value.selectedTab)
        advanceUntilIdle()

        assertEquals(41, holder.uiState.value.socTempC)
        slowTelemetry.complete(DashboardMiniTelemetry(1000L, socTempC = 99, batTempC = 99))
        advanceUntilIdle()
        assertEquals(41, holder.uiState.value.socTempC)
    }

    @Test
    fun settingsTogglesAndGlobalHudReentrancyWork() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val hudGate = CompletableDeferred<Unit>()
        dataSource.hudDeferred = hudGate
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.toggleAutoDetection(false)
        holder.toggleGlobalCpuLock(false)
        holder.toggleGlobalBypass(false)
        holder.selectSidebarEdge("right")
        holder.toggleThermalBypass(false)
        holder.toggleGyroLock(true)

        holder.toggleGlobalHud(true)
        holder.toggleGlobalHud(false) // dropped while previous call in flight
        runCurrent()
        assertEquals(listOf(true), dataSource.hudCalls)
        hudGate.complete(Unit)
        advanceUntilIdle()

        assertFalse(dataSource.lastAutoDetect)
        assertFalse(dataSource.lastGlobalCpuLock)
        assertFalse(dataSource.lastGlobalBypass)
        assertEquals("right", dataSource.lastSidebarEdge)
        assertFalse(dataSource.lastThermalBypass)
        assertEquals(true, dataSource.manualGyroLock)
    }

    @Test
    fun toggleTelemetryShieldSerializesRapidCallsAndRevertsOnFailure() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val firstGate = CompletableDeferred<Boolean>()
        var callCount = 0
        dataSource.telemetryShieldHook = { _ ->
            callCount++
            if (callCount == 1) firstGate.await() else true
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        // Rapid ON -> OFF while first root write is in-flight: must run sequentially (true then false)
        holder.toggleTelemetryShield(true)
        runCurrent()
        holder.toggleTelemetryShield(false)
        runCurrent()
        assertEquals(listOf(true), dataSource.telemetryShieldCalls)

        firstGate.complete(true)
        advanceUntilIdle()
        assertEquals(listOf(true, false), dataSource.telemetryShieldCalls)
        assertFalse(holder.uiState.value.isTelemetryShieldEnabled)

        // Failure reverts optimistic flag and emits status message
        val messages = mutableListOf<String>()
        val collectJob = holderScope.launch(dispatcher) {
            holder.statusMessages.collect { messages.add(it) }
        }
        runCurrent()

        dataSource.telemetryShieldHook = null
        dataSource.telemetryShieldReturnValue = false
        holder.toggleTelemetryShield(true)
        advanceUntilIdle()
        assertFalse(holder.uiState.value.isTelemetryShieldEnabled)
        assertTrue(messages.any { it.contains("Root", ignoreCase = true) })
        collectJob.cancel()
    }

    @Test
    fun repairLegacyTelemetryResetsShieldFlagAndReportsStatus() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        dataSource.initialPrefs = dataSource.initialPrefs.copy(isTelemetryShieldEnabled = true)
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        assertTrue(holder.uiState.value.isTelemetryShieldEnabled)

        holder.repairLegacyTelemetry()
        advanceUntilIdle()
        assertEquals(1, dataSource.repairTelemetryCalls)
        assertFalse(holder.uiState.value.isTelemetryShieldEnabled)
    }

    @Test
    fun dialogPersistenceIsSequentialAndAwaitedBeforeDismissRefresh() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.setAddGameDialogOpen(true)
        holder.setGameInLibrary("com.game.gamma", true)
        holder.setGameInLibrary("com.game.beta", false)
        holder.onAddGameDialogDismissed()
        advanceUntilIdle()

        assertFalse(holder.uiState.value.isAddGameDialogOpen)
        assertEquals(
            listOf("com.game.gamma" to true, "com.game.beta" to false),
            dataSource.gameEnabledEvents
        )
        assertEquals(
            listOf("com.game.alpha", "com.game.gamma"),
            holder.uiState.value.libraryApps.map { it.packageName }
        )

        holder.setShortcutsDialogOpen(true)
        holder.saveSidebarShortcuts(listOf("com.chat.one"))
        holder.saveSidebarShortcuts(listOf("com.chat.one", "com.browser.two"))
        holder.onShortcutsDialogDismissed()
        advanceUntilIdle()

        assertFalse(holder.uiState.value.isShortcutsDialogOpen)
        assertEquals(1, dataSource.shortcutsRefreshed)
        assertEquals(2, holder.uiState.value.sidebarShortcutCount)
    }

    @Test
    fun hardwareTuningClampsThresholdsAndRefreshesTouchProfiles() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.initialize()
        advanceUntilIdle()

        val customTouch = TouchProfile(isCustom = true, tapSensitivity = 5, edgeFilter = 3)
        dataSource.customTouchOverrides["com.game.alpha"] = customTouch
        holder.previewGlobalTouchProfile(customTouch)
        assertEquals(customTouch, holder.uiState.value.globalTouchProfile)

        holder.commitGlobalTouchProfile(customTouch, orientation = 3)
        holder.updateBatteryFloorPct(5) // clamped to 10
        holder.updateBatteryCutoffDeciC(600) // clamped to 550
        holder.updateSocCutoffMilliC(70000) // clamped to 78000
        advanceUntilIdle()

        assertEquals(listOf(customTouch to 3), dataSource.savedGlobalTouch)
        assertEquals(listOf(10), dataSource.savedBatteryFloors)
        assertEquals(listOf(550), dataSource.savedBatteryCutoffs)
        assertEquals(listOf(78000), dataSource.savedSocCutoffs)
        assertEquals(
            3,
            holder.uiState.value.libraryApps.first { it.packageName == "com.game.alpha" }.touchProfile.edgeFilter
        )
    }

    @Test
    fun refreshLibraryPreservesSelectedGameAndFallsBackWhenRemoved() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.initialize()
        advanceUntilIdle()

        holder.selectGame("com.game.beta")
        holder.refreshLibrary()
        advanceUntilIdle()
        assertEquals("com.game.beta", holder.uiState.value.selectedGamePackage)

        dataSource.libraryApps.removeAll { it.packageName == "com.game.beta" }
        holder.refreshLibrary()
        advanceUntilIdle()
        assertEquals("com.game.alpha", holder.uiState.value.selectedGamePackage)

        dataSource.libraryApps.clear()
        holder.refreshLibrary()
        advanceUntilIdle()
        assertNull(holder.uiState.value.selectedGamePackage)
    }

    @Test
    fun cleanBackgroundAppsUpdatesRamGuardsReentrantCallsAndHandlesZeroReclaimed() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val gate = CompletableDeferred<TelemetryAndBackgroundController.CleanResult>()
        dataSource.cleanDeferred = gate
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        val messages = mutableListOf<String>()
        val collectJob = holderScope.launch(dispatcher) {
            holder.statusMessages.collect { messages.add(it) }
        }
        runCurrent()

        holder.cleanBackgroundApps()
        assertTrue(holder.uiState.value.isCleaning)

        holder.cleanBackgroundApps()
        advanceUntilIdle()
        assertEquals(1, dataSource.cleanCalls)
        assertTrue(holder.uiState.value.isCleaning)

        gate.complete(TelemetryAndBackgroundController.CleanResult(freedMemMb = 768L, stoppedAppsCount = 5, availableRamMb = 5120L))
        advanceUntilIdle()

        val state = holder.uiState.value
        assertFalse(state.isCleaning)
        assertTrue(state.hasCleanedRam)
        assertEquals(768L, state.lastReclaimedMb)
        assertEquals(5120L, state.availableRamMb)

        // 0 MB reclaimed still emits confirmation feedback
        dataSource.cleanDeferred = null
        dataSource.cleanResult = TelemetryAndBackgroundController.CleanResult(0L, 0, 5120L)
        holder.cleanBackgroundApps()
        advanceUntilIdle()
        assertEquals(0L, holder.uiState.value.lastReclaimedMb)
        assertTrue(messages.any { it.contains("0 MB", ignoreCase = true) })
        collectJob.cancel()
    }

    @Test
    fun auditTelemetryOpensDialogReAuditsAndDismissesCleanly() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.auditTelemetry()
        advanceUntilIdle()

        assertTrue(holder.uiState.value.isAuditDialogOpen)
        assertFalse(holder.uiState.value.isAuditingTelemetry)
        assertNotNull(holder.uiState.value.auditReport)
        assertEquals(4, holder.uiState.value.auditReport?.totalBlocked)

        dataSource.auditReport = TelemetryAndBackgroundController.TelemetryVerificationReport(
            totalChecked = 4,
            totalBlocked = 3,
            items = emptyList()
        )
        holder.reAuditTelemetry()
        advanceUntilIdle()
        assertEquals(2, dataSource.auditCalls)
        assertEquals(3, holder.uiState.value.auditReport?.totalBlocked)

        holder.dismissAuditDialog()
        assertFalse(holder.uiState.value.isAuditDialogOpen)
    }

    @Test
    fun failedProfileWriteKeepsDraftOpenAndPreventsLaunch() = runHolderTest { holderScope, dispatcher ->
        val source = FakeDashboardDataSource().apply { failProfileSave = true }
        val holder = DashboardStateHolder(source, holderScope, dispatcher, dispatcher)
        holder.initialize()
        advanceUntilIdle()
        val game = holder.uiState.value.libraryApps.first()
        holder.openGameOptions(game)
        val update = DashboardGameProfileUpdate("balanced", 60, game.touchProfile, true, false, true, false, false)
        holder.saveGameProfile(game, update)
        advanceUntilIdle()
        assertEquals(game, holder.uiState.value.selectedGameForOption)
        holder.saveAndLaunchGame(game, update)
        advanceUntilIdle()
        assertEquals(game, holder.uiState.value.selectedGameForOption)
        assertTrue(source.launchedApps.isEmpty())
        assertFalse(holder.uiState.value.isLaunching)
    }

    @Test
    fun saveProfileSaveAndLaunchRemoveAndTouchRefreshWorkEndToEnd() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.initialize()
        advanceUntilIdle()

        val alpha = holder.uiState.value.libraryApps.first()
        holder.openGameOptions(alpha)
        assertEquals(alpha, holder.uiState.value.selectedGameForOption)

        val customTouch = TouchProfile(isCustom = true, tapSensitivity = 5, followPerformance = 4, aimSensitivity = 5, tapStability = 4, edgeFilter = 2)
        val update = DashboardGameProfileUpdate(
            perfLevel = "balanced",
            refreshRate = 90,
            touchProfile = customTouch,
            touchModified = true,
            bypass = false,
            hud = true,
            gyroLock = false,
            fpsgoBypass = false
        )
        holder.saveGameProfile(alpha, update)
        advanceUntilIdle()

        assertNull(holder.uiState.value.selectedGameForOption)
        assertEquals(1, dataSource.savedProfiles.size)
        val updatedAlpha = holder.uiState.value.libraryApps.first { it.packageName == alpha.packageName }
        assertEquals("balanced", updatedAlpha.perfLevel)
        assertEquals(90, updatedAlpha.refreshRate)
        assertTrue(updatedAlpha.touchProfile.isCustom)

        holder.saveAndLaunchGame(updatedAlpha, update.copy(perfLevel = "extreme", refreshRate = 120))
        advanceUntilIdle()
        assertFalse(holder.uiState.value.isLaunching)
        assertEquals(1, dataSource.launchedApps.size)
        assertEquals("extreme", dataSource.launchedApps.first().perfLevel)
        assertEquals(120, dataSource.launchedApps.first().refreshRate)

        val newTouch = TouchProfile(isCustom = true, tapSensitivity = 4)
        dataSource.customTouchOverrides["com.game.beta"] = newTouch
        holder.refreshTouchProfiles()
        advanceUntilIdle()
        assertEquals(
            4,
            holder.uiState.value.libraryApps.first { it.packageName == "com.game.beta" }.touchProfile.tapSensitivity
        )

        val messages = mutableListOf<String>()
        val collectJob = holderScope.launch(dispatcher) {
            holder.statusMessages.collect { messages.add(it) }
        }
        runCurrent()
        dataSource.launchReturnValue = false
        holder.launchGame(holder.uiState.value.libraryApps.first())
        advanceUntilIdle()
        assertEquals(2, dataSource.launchedApps.size)
        assertTrue(messages.any { it.contains("Unable to launch", ignoreCase = true) })
        collectJob.cancel()

        holder.removeGameFromLibrary(updatedAlpha)
        advanceUntilIdle()
        assertEquals(listOf("com.game.beta"), holder.uiState.value.libraryApps.map { it.packageName })
    }

    @Test
    fun launchGameGuardsReentrancyAndResetsFlagOnCompletion() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val gate = CompletableDeferred<Boolean>()
        dataSource.launchDeferred = gate
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        val alpha = dataSource.libraryApps.first()

        holder.launchGame(alpha)
        assertTrue(holder.uiState.value.isLaunching)
        holder.launchGame(alpha)
        runCurrent()
        assertEquals(1, dataSource.launchedApps.size)

        gate.complete(true)
        advanceUntilIdle()
        assertFalse(holder.uiState.value.isLaunching)
    }

    @Test
    fun saveProfileRefreshIsCancelledBySubsequentRefreshLibraryWithoutDroppingSave() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val slowGate = CompletableDeferred<List<AppEntry>>()
        var calls = 0
        dataSource.loadLibraryHook = {
            calls++
            if (calls == 1) slowGate.await() else dataSource.libraryApps.toList()
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        val alpha = dataSource.libraryApps.first()
        val update = DashboardGameProfileUpdate(
            perfLevel = "powersave",
            refreshRate = 60,
            touchProfile = TouchProfile.defaultProfile(),
            touchModified = false,
            bypass = false,
            hud = true,
            gyroLock = false,
            fpsgoBypass = false
        )

        holder.saveGameProfile(alpha, update)
        runCurrent()
        assertEquals(1, dataSource.savedProfiles.size)

        // Newer refresh cancels saveGameProfile's slow refresh
        holder.refreshLibrary()
        advanceUntilIdle()
        assertEquals("powersave", holder.uiState.value.libraryApps.first().perfLevel)

        slowGate.complete(listOf(AppEntry(packageName = "com.game.stale", appName = "Stale", isAddedToLibrary = true)))
        advanceUntilIdle()
        assertEquals(listOf("com.game.alpha", "com.game.beta"), holder.uiState.value.libraryApps.map { it.packageName })
    }

    @Test
    fun supersededRefreshLibraryCancelsStaleLoad() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        val slowGate = CompletableDeferred<List<AppEntry>>()
        var callIndex = 0
        dataSource.loadLibraryHook = {
            callIndex++
            if (callIndex == 1) {
                slowGate.await()
            } else {
                listOf(AppEntry(packageName = "com.game.beta", appName = "Beta", isAddedToLibrary = true))
            }
        }

        holder.refreshLibrary()
        runCurrent()

        holder.refreshLibrary()
        advanceUntilIdle()
        assertEquals(listOf("com.game.beta"), holder.uiState.value.libraryApps.map { it.packageName })

        slowGate.complete(listOf(AppEntry(packageName = "com.game.stale", appName = "Stale", isAddedToLibrary = true)))
        advanceUntilIdle()
        assertEquals(listOf("com.game.beta"), holder.uiState.value.libraryApps.map { it.packageName })
    }

    @Test
    fun auditTelemetryGuardsReentrantCallsAndRecoversFromException() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val gate = CompletableDeferred<TelemetryAndBackgroundController.TelemetryVerificationReport>()
        dataSource.auditDeferred = gate
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.auditTelemetry()
        assertTrue(holder.uiState.value.isAuditingTelemetry)

        holder.auditTelemetry()
        holder.reAuditTelemetry()
        advanceUntilIdle()
        assertEquals(1, dataSource.auditCalls)

        gate.complete(dataSource.auditReport)
        advanceUntilIdle()
        assertFalse(holder.uiState.value.isAuditingTelemetry)
        assertTrue(holder.uiState.value.isAuditDialogOpen)

        dataSource.auditDeferred = null
        dataSource.auditError = IllegalStateException("audit boom")
        holder.reAuditTelemetry()
        advanceUntilIdle()
        assertFalse(holder.uiState.value.isAuditingTelemetry)
    }

    @Test
    fun refreshTouchProfilesPreservesConcurrentLibraryMutations() = runHolderTest { holderScope, baseDispatcher ->
        val heldIo = ArrayDeque<Runnable>()
        var holdNextIo = false
        val controllableIo = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (holdNextIo) {
                    holdNextIo = false
                    heldIo.addLast(block)
                } else {
                    baseDispatcher.dispatch(context, block)
                }
            }
        }
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, controllableIo, baseDispatcher)

        holder.initialize()
        advanceUntilIdle()

        dataSource.customTouchOverrides["com.game.alpha"] = TouchProfile(isCustom = true, tapSensitivity = 5)
        holdNextIo = true
        holder.refreshTouchProfiles()
        runCurrent()
        assertEquals(1, heldIo.size)

        dataSource.libraryApps.add(AppEntry(packageName = "com.game.gamma", appName = "Gamma", isAddedToLibrary = true))
        holder.refreshLibrary()
        advanceUntilIdle()
        assertEquals(
            listOf("com.game.alpha", "com.game.beta", "com.game.gamma"),
            holder.uiState.value.libraryApps.map { it.packageName }
        )

        heldIo.removeFirst().run()
        advanceUntilIdle()

        val finalApps = holder.uiState.value.libraryApps
        assertEquals(listOf(listOf("com.game.alpha", "com.game.beta")), dataSource.touchProfileRequests)
        assertEquals(listOf("com.game.alpha", "com.game.beta", "com.game.gamma"), finalApps.map { it.packageName })
        assertEquals(5, finalApps.first { it.packageName == "com.game.alpha" }.touchProfile.tapSensitivity)
    }

    @Test
    fun cleanBackgroundAppsRecoversFromExceptionWithoutStuckLoadingFlag() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        dataSource.cleanError = IllegalStateException("root shell unavailable")
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.cleanBackgroundApps()
        advanceUntilIdle()

        assertFalse(holder.uiState.value.isCleaning)
        assertEquals(1, dataSource.cleanCalls)
    }

    @Test
    fun transientExceptionsDoNotCancelParentScopeForSubsequentOperations() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, this, dispatcher, dispatcher)

        var libraryAttempts = 0
        dataSource.loadLibraryHook = {
            libraryAttempts++
            if (libraryAttempts == 1) {
                throw IllegalStateException("transient package manager error")
            }
            dataSource.libraryApps.toList()
        }
        dataSource.miniTelemetryError = IllegalStateException("transient telemetry read error")

        holder.refreshLibrary()
        holder.readMiniTelemetry()
        advanceUntilIdle()
        assertTrue(holder.uiState.value.libraryApps.isEmpty())
        assertNull(holder.uiState.value.socTempC)

        // Parent non-Supervisor scope must still be alive so subsequent operations succeed.
        dataSource.miniTelemetryError = null
        holder.refreshLibrary()
        holder.readMiniTelemetry()
        advanceUntilIdle()
        assertEquals(2, holder.uiState.value.libraryApps.size)
        assertEquals(44, holder.uiState.value.socTempC)
    }

    @Test
    fun watchdogOrMonitorFailureRollsBackEvenIfActivityAlreadyStarted() = runTest {
        for (tuned in listOf(false, true)) {
            val events = mutableListOf<String>()
            val ok = executeLaunchWithRollback(
                markPending = { events.add("pending") },
                clearPending = { events.add("clear") },
                applyTuning = { tuned },
                startActivityOnMain = { events.add("activity") },
                notifyManualLaunchOnMain = { false },
                stopManualLaunchIfActive = { events.add("stop") },
                isAnotherGameActive = { false },
                restoreDefaultMode = { events.add("restore") }
            )
            assertFalse(ok)
            assertEquals(tuned, "activity" in events)
            assertEquals(listOf("clear", "stop", "restore"), events.takeLast(3))
        }
    }

    @Test
    fun executeLaunchWithRollbackStartsActivityBeforeNotifyAndRollsBackOnCancelOrError() = runTest {
        // Happy path ordering
        val events = mutableListOf<String>()
        val ok = executeLaunchWithRollback(
            markPending = { events.add("mark") },
            clearPending = { events.add("clear") },
            applyTuning = { events.add("tune") },
            startActivityOnMain = { events.add("start") },
            notifyManualLaunchOnMain = { events.add("notify") },
            stopManualLaunchIfActive = { events.add("stop") },
            isAnotherGameActive = { false },
            restoreDefaultMode = { events.add("restore") }
        )
        assertTrue(ok)
        assertEquals(listOf("mark", "tune", "start", "notify"), events)

        // Cancellation after tuning restores default mode under NonCancellable
        val cancelEvents = mutableListOf<String>()
        var caughtCancel = false
        try {
            executeLaunchWithRollback(
                markPending = { cancelEvents.add("mark") },
                clearPending = { cancelEvents.add("clear") },
                applyTuning = {
                    cancelEvents.add("tune")
                    throw CancellationException("caller disposed")
                },
                startActivityOnMain = { cancelEvents.add("start") },
                notifyManualLaunchOnMain = { cancelEvents.add("notify") },
                stopManualLaunchIfActive = { cancelEvents.add("stop") },
                isAnotherGameActive = { false },
                restoreDefaultMode = { cancelEvents.add("restore") }
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        assertEquals(listOf("mark", "tune", "clear", "restore"), cancelEvents)

        // startActivity failure stops manual launch & restores default mode without calling notify
        val errEvents = mutableListOf<String>()
        val failed = executeLaunchWithRollback(
            markPending = { errEvents.add("mark") },
            clearPending = { errEvents.add("clear") },
            applyTuning = { errEvents.add("tune") },
            startActivityOnMain = { throw SecurityException("cannot launch") },
            notifyManualLaunchOnMain = { errEvents.add("notify") },
            stopManualLaunchIfActive = { errEvents.add("stop") },
            isAnotherGameActive = { false },
            restoreDefaultMode = { errEvents.add("restore") }
        )
        assertFalse(failed)
        assertEquals(listOf("mark", "tune", "clear", "stop", "restore"), errEvents)

        // Cancellation right after startActivity still notifies manual launch so active game stays guarded
        val postStartCancelEvents = mutableListOf<String>()
        var postStartCaught = false
        try {
            executeLaunchWithRollback(
                markPending = { postStartCancelEvents.add("mark") },
                clearPending = { postStartCancelEvents.add("clear") },
                applyTuning = { postStartCancelEvents.add("tune") },
                startActivityOnMain = { postStartCancelEvents.add("start") },
                notifyManualLaunchOnMain = {
                    if (postStartCancelEvents.none { it == "notify-fail" }) {
                        postStartCancelEvents.add("notify-fail")
                        throw CancellationException("scope cancelled")
                    }
                    postStartCancelEvents.add("notify-ok")
                },
                stopManualLaunchIfActive = { postStartCancelEvents.add("stop") },
                isAnotherGameActive = { false },
                restoreDefaultMode = { postStartCancelEvents.add("restore") }
            )
        } catch (_: CancellationException) {
            postStartCaught = true
        }
        assertTrue(postStartCaught)
        assertEquals(listOf("mark", "tune", "start", "notify-fail", "notify-ok"), postStartCancelEvents)
    }

    @Test
    fun retryRootCheckWhenDeniedStaysFalseInsteadOfStickingOnChecking() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource().apply {
            mutableRootState.value = false
            rootGranted = false
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        holder.initialize()
        advanceUntilIdle()
        assertEquals(false, holder.uiState.value.isRootGranted)

        // Retry while root remains denied (rootStateFlow stays false): must settle back to false, not null.
        holder.retryRootCheck()
        advanceUntilIdle()
        assertEquals(1, dataSource.rootRetryCalls)
        assertEquals(false, holder.uiState.value.isRootGranted)
    }

    @Test
    fun rapidThresholdTapsPersistLatestValueWithoutStaleOverwrite() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.updateBatteryFloorPct(25)
        holder.updateBatteryFloorPct(30)
        holder.updateBatteryFloorPct(40)
        holder.updateBatteryCutoffDeciC(510)
        holder.updateBatteryCutoffDeciC(530)
        holder.updateSocCutoffMilliC(88000)
        holder.updateSocCutoffMilliC(92000)
        advanceUntilIdle()

        assertEquals(40, holder.uiState.value.batteryFloorPct)
        assertEquals(40, dataSource.savedBatteryFloors.last())
        assertEquals(530, dataSource.savedBatteryCutoffs.last())
        assertEquals(92000, dataSource.savedSocCutoffs.last())
    }

    @Test
    fun saveAndLaunchWhileLaunchingStillPersistsProfileEdits() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource().apply {
            launchDeferred = CompletableDeferred()
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        val alpha = dataSource.libraryApps.first()
        val beta = dataSource.libraryApps[1]
        val update = DashboardGameProfileUpdate(
            perfLevel = "balanced",
            refreshRate = 90,
            touchProfile = TouchProfile.defaultProfile(),
            touchModified = false,
            bypass = false,
            hud = true,
            gyroLock = false,
            fpsgoBypass = false
        )

        holder.launchGame(alpha)
        runCurrent()
        assertTrue(holder.uiState.value.isLaunching)

        holder.saveAndLaunchGame(beta, update)
        advanceUntilIdle()
        assertEquals(1, dataSource.savedProfiles.size)
        assertEquals(beta.packageName, dataSource.savedProfiles.first().first)
        assertEquals("balanced", dataSource.savedProfiles.first().second.perfLevel)

        dataSource.launchDeferred?.complete(true)
        advanceUntilIdle()
    }

    @Test
    fun reconcileCompletedBeforeInitializeStillRefreshesPrefs() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        // Simulate reconcile completing between ViewModel creation and initialize().
        dataSource.initialPrefs = dataSource.initialPrefs.copy(batteryFloorPct = 35)
        dataSource.mutableReconcileEvent.value = 1L

        holder.initialize()
        advanceUntilIdle()
        assertEquals(35, holder.uiState.value.batteryFloorPct)
    }

    @Test
    fun updatePrefRevertsOptimisticToggleAndEmitsStatusOnPersistenceFailure() = runHolderTest { holderScope, dispatcher ->
        val dataSource = object : DashboardDataSource by FakeDashboardDataSource() {
            override fun setAutoDetectEnabled(enabled: Boolean) {
                throw IllegalStateException("prefs write failed")
            }
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        val messages = mutableListOf<String>()
        val job = holderScope.launch(dispatcher) {
            holder.statusMessages.collect { messages.add(it) }
        }
        runCurrent()

        assertTrue(holder.uiState.value.autoGameDetection)
        holder.toggleAutoDetection(false)
        runCurrent()
        assertTrue(holder.uiState.value.autoGameDetection)
        assertTrue(messages.any { it.contains("auto-boost", ignoreCase = true) })
        job.cancel()
    }

    @Test
    fun failedSettingsReloadOnlyTheirOwnFieldsAndKeepProcessingWrites() = runHolderTest { holderScope, dispatcher ->
        val stored = FakeDashboardDataSource()
        val dataSource = object : DashboardDataSource by stored {
            override fun setSidebarEdge(edge: String) = error("disk full")
            override fun setBatteryProtectionFloor(floorPct: Int) = error("disk full")
            override fun saveCrosshairConfig(config: CrosshairConfig) = error("disk full")
            override fun saveRightPanelTools(tools: List<QuickToolSlot>) = error("disk full")
            override suspend fun saveAndApplyGlobalTouchProfile(profile: TouchProfile, orientation: Int) =
                error("disk full")
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        val before = holder.uiState.value
        holder.selectSidebarEdge("right")
        holder.updateBatteryFloorPct(29)
        holder.updateBatteryCutoffDeciC(505)
        holder.updateCrosshairConfig(before.crosshairConfig.copy(enabled = !before.crosshairConfig.enabled))
        holder.updateRightPanelTools(before.rightPanelTools.reversed())
        holder.commitGlobalTouchProfile(TouchProfile(isCustom = true, tapSensitivity = 5), 0)
        advanceUntilIdle()

        val after = holder.uiState.value
        assertEquals(before.sidebarEdgeSide, after.sidebarEdgeSide)
        assertEquals(before.batteryFloorPct, after.batteryFloorPct)
        assertEquals(before.crosshairConfig, after.crosshairConfig)
        assertEquals(before.rightPanelTools, after.rightPanelTools)
        assertEquals(before.globalTouchProfile, after.globalTouchProfile)
        assertEquals(505, after.batteryCutoffDeciC)
        assertEquals(listOf(505), stored.savedBatteryCutoffs)
    }

    @Test
    fun failedQueuedWriteDoesNotDiscardANewerEdit() = runHolderTest { holderScope, dispatcher ->
        val stored = FakeDashboardDataSource()
        lateinit var holder: DashboardStateHolder
        val newer = CrosshairConfig(enabled = true, sizeDp = 30f).normalized()
        val dataSource = object : DashboardDataSource by stored {
            override fun saveCrosshairConfig(config: CrosshairConfig) {
                if (config != newer) {
                    holder.updateCrosshairConfig(newer)
                    error("first write failed")
                }
                stored.saveCrosshairConfig(config)
            }
        }
        holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        holder.updateCrosshairConfig(newer.copy(sizeDp = 10f))
        advanceUntilIdle()
        assertEquals(newer, holder.uiState.value.crosshairConfig)
        assertEquals(listOf(newer), stored.savedCrosshairConfigs)
    }

    @Test
    fun coalescingQueueMergesAllThresholdFlagsAndLatestShortcutsCleanly() = runHolderTest { holderScope, baseDispatcher ->
        val heldIo = ArrayDeque<Runnable>()
        var holdIo = true
        val controllableIo = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (holdIo) heldIo.addLast(block) else baseDispatcher.dispatch(context, block)
            }
        }
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, controllableIo, baseDispatcher)

        // Rapidly update all 3 thresholds and multiple shortcut lists before IO executes
        holder.updateBatteryFloorPct(28)
        holder.updateBatteryCutoffDeciC(505)
        holder.updateSocCutoffMilliC(89000)
        holder.saveSidebarShortcuts(listOf("com.one"))
        holder.saveSidebarShortcuts(listOf("com.one", "com.two"))
        runCurrent()

        holdIo = false
        while (heldIo.isNotEmpty()) {
            heldIo.removeFirst().run()
        }
        advanceUntilIdle()

        assertEquals(28, dataSource.savedBatteryFloors.last())
        assertEquals(505, dataSource.savedBatteryCutoffs.last())
        assertEquals(89000, dataSource.savedSocCutoffs.last())
        assertEquals(listOf("com.one", "com.two"), dataSource.savedShortcuts.last())
    }

    @Test
    fun miniTelemetryPollingUpdatesEverySecondAndCancelsCleanlyOnTabSwitchAndPause() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        var tick = 0
        dataSource.miniTelemetryHook = {
            tick++
            DashboardMiniTelemetry(
                availableRamMb = 4000L + tick * 100L,
                socTempC = 40 + tick,
                batTempC = 30 + tick
            )
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        // Start polling on Home (tab 0): immediate read + 1-second periodic updates
        holder.startMiniTelemetryPolling()
        runCurrent()
        assertEquals(1, dataSource.miniTelemetryCalls)
        assertEquals(4100L, holder.uiState.value.availableRamMb)
        assertEquals(41, holder.uiState.value.socTempC)
        assertEquals(31, holder.uiState.value.batTempC)

        advanceTimeBy(1000L)
        runCurrent()
        assertEquals(2, dataSource.miniTelemetryCalls)
        assertEquals(4200L, holder.uiState.value.availableRamMb)
        assertEquals(42, holder.uiState.value.socTempC)
        assertEquals(32, holder.uiState.value.batTempC)

        advanceTimeBy(1000L)
        runCurrent()
        assertEquals(3, dataSource.miniTelemetryCalls)
        assertEquals(4300L, holder.uiState.value.availableRamMb)
        assertEquals(43, holder.uiState.value.socTempC)
        assertEquals(33, holder.uiState.value.batTempC)

        // Switching away from tab 0 cancels polling immediately (zero background ticks)
        holder.selectTab(1)
        advanceTimeBy(5000L)
        runCurrent()
        assertEquals(3, dataSource.miniTelemetryCalls)

        // Switching back to tab 0 while still resumed restarts polling immediately
        holder.selectTab(0)
        runCurrent()
        assertEquals(4, dataSource.miniTelemetryCalls)
        assertEquals(44, holder.uiState.value.socTempC)

        advanceTimeBy(1000L)
        runCurrent()
        assertEquals(5, dataSource.miniTelemetryCalls)
        assertEquals(45, holder.uiState.value.socTempC)

        // Pausing (ON_PAUSE) stops polling cleanly
        holder.stopMiniTelemetryPolling()
        advanceTimeBy(5000L)
        advanceUntilIdle()
        assertEquals(5, dataSource.miniTelemetryCalls)
    }

    @Test
    fun miniTelemetryPollingNeverOverlapsSlowReadsAndSurvivesTransientErrors() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val slowGate = CompletableDeferred<DashboardMiniTelemetry>()
        var calls = 0
        dataSource.miniTelemetryHook = {
            calls++
            when (calls) {
                1 -> slowGate.await()
                2 -> throw IllegalStateException("transient thermal sysfs read error")
                else -> DashboardMiniTelemetry(availableRamMb = 5120L, socTempC = 47, batTempC = 35)
            }
        }
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.startMiniTelemetryPolling()
        runCurrent()
        assertEquals(1, dataSource.miniTelemetryCalls)

        // Even if 3 seconds elapse while tick 1 is still in flight, no overlapping read starts
        advanceTimeBy(3000L)
        runCurrent()
        assertEquals(1, dataSource.miniTelemetryCalls)

        slowGate.complete(DashboardMiniTelemetry(availableRamMb = 4500L, socTempC = 44, batTempC = 33))
        runCurrent()
        assertEquals(44, holder.uiState.value.socTempC)

        // Tick 2 fails transiently, state stays intact, and tick 3 recovers 1s later
        advanceTimeBy(1000L)
        runCurrent()
        assertEquals(2, dataSource.miniTelemetryCalls)
        assertEquals(44, holder.uiState.value.socTempC)

        advanceTimeBy(1000L)
        runCurrent()
        assertEquals(3, dataSource.miniTelemetryCalls)
        assertEquals(5120L, holder.uiState.value.availableRamMb)
        assertEquals(47, holder.uiState.value.socTempC)
        assertEquals(35, holder.uiState.value.batTempC)

        holder.stopMiniTelemetryPolling()
        advanceUntilIdle()
    }

    @Test
    fun saveGameProfileAndLaunchPropagateSaturationBoost() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        holder.initialize()
        advanceUntilIdle()

        val alpha = holder.uiState.value.libraryApps.first()
        val update = DashboardGameProfileUpdate(
            perfLevel = "extreme",
            refreshRate = 120,
            touchProfile = TouchProfile.defaultProfile(),
            touchModified = false,
            bypass = true,
            hud = true,
            gyroLock = true,
            fpsgoBypass = true,
            saturationBoost = 1.55f
        )

        holder.saveGameProfile(alpha, update)
        advanceUntilIdle()
        assertEquals(1.55f, dataSource.savedProfiles.last().second.saturationBoost, 0.0001f)
        assertEquals(1.55f, holder.uiState.value.libraryApps.first().saturationBoost, 0.0001f)

        val launchUpdate = update.copy(saturationBoost = 1.75f)
        holder.saveAndLaunchGame(holder.uiState.value.libraryApps.first(), launchUpdate)
        advanceUntilIdle()
        assertEquals(1.75f, dataSource.launchedApps.last().saturationBoost, 0.0001f)
    }

    @Test
    fun libraryLoadingAndTelemetryLoadedFlagsTransitionCleanlyOnSuccessAndError() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val libraryGate = CompletableDeferred<List<AppEntry>>()
        val telemetryGate = CompletableDeferred<DashboardMiniTelemetry>()
        dataSource.loadLibraryHook = { libraryGate.await() }
        dataSource.miniTelemetryHook = { telemetryGate.await() }

        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)
        assertTrue(holder.uiState.value.isLibraryLoading)
        assertFalse(holder.uiState.value.isTelemetryLoaded)

        holder.initialize()
        runCurrent()
        assertTrue(holder.uiState.value.isLibraryLoading)
        assertFalse(holder.uiState.value.isTelemetryLoaded)

        libraryGate.complete(dataSource.libraryApps.toList())
        runCurrent()
        assertFalse(holder.uiState.value.isLibraryLoading)
        assertEquals(2, holder.uiState.value.libraryApps.size)
        assertFalse(holder.uiState.value.isTelemetryLoaded)

        telemetryGate.complete(DashboardMiniTelemetry(availableRamMb = 4400L, socTempC = 43, batTempC = 32))
        advanceUntilIdle()
        assertTrue(holder.uiState.value.isTelemetryLoaded)
        assertEquals(43, holder.uiState.value.socTempC)

        // Error path must never leave isLibraryLoading stuck true
        val failingSource = FakeDashboardDataSource().apply {
            loadLibraryHook = { throw IllegalStateException("pm boom") }
            miniTelemetryError = IllegalStateException("sysfs boom")
        }
        val failingHolder = DashboardStateHolder(failingSource, holderScope, dispatcher, dispatcher)
        assertTrue(failingHolder.uiState.value.isLibraryLoading)
        failingHolder.initialize()
        advanceUntilIdle()
        assertFalse(failingHolder.uiState.value.isLibraryLoading)
        assertFalse(failingHolder.uiState.value.isTelemetryLoaded)
    }

    @Test
    fun crosshairAndQuickToolsUpdatesNormalizePersistAndNotifyOverlay() = runHolderTest { holderScope, dispatcher ->
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, holderScope, dispatcher, dispatcher)

        holder.setCrosshairDialogOpen(true)
        assertTrue(holder.uiState.value.isCrosshairDialogOpen)
        holder.updateCrosshairConfig(
            CrosshairConfig(
                enabled = true,
                style = CrosshairStyle.T_CROSS,
                colorArgb = 0xFF00E5FF.toInt(),
                sizeDp = 999f, // clamps to 64f
                thicknessDp = 0.2f, // clamps to 1f
                opacity = 2.0f, // clamps to 1f
                offsetXDp = -100f, // clamps to -48f
                offsetYDp = 12f
            )
        )
        advanceUntilIdle()
        val savedCh = holder.uiState.value.crosshairConfig
        assertTrue(savedCh.enabled)
        assertEquals(CrosshairStyle.T_CROSS, savedCh.style)
        assertEquals(64f, savedCh.sizeDp, 0.001f)
        assertEquals(1f, savedCh.thicknessDp, 0.001f)
        assertEquals(1f, savedCh.opacity, 0.001f)
        assertEquals(-48f, savedCh.offsetXDp, 0.001f)
        assertEquals(1, dataSource.savedCrosshairConfigs.size)
        assertEquals(1, dataSource.crosshairRefreshCalls)

        holder.setQuickToolsDialogOpen(true)
        assertTrue(holder.uiState.value.isQuickToolsDialogOpen)
        // Attempting to hide every single tool must still keep at least 1 visible
        val allHidden = QuickToolSlot.defaultSlots().map { it.copy(visible = false) }
        holder.updateRightPanelTools(allHidden)
        advanceUntilIdle()
        assertTrue(holder.uiState.value.rightPanelTools.any { it.visible })
        assertEquals(1, dataSource.savedQuickTools.size)
        assertEquals(1, dataSource.quickToolsRefreshCalls)

        holder.resetRightPanelTools()
        advanceUntilIdle()
        assertEquals(QuickToolSlot.defaultSlots(), holder.uiState.value.rightPanelTools)
        assertEquals(1, dataSource.quickToolsResetCalls)
        assertEquals(2, dataSource.quickToolsRefreshCalls)
    }
}
