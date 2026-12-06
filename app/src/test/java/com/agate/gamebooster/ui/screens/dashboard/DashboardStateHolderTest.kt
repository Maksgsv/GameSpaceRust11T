package com.agate.gamebooster.ui.screens.dashboard

import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.TouchProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardStateHolderTest {

    private class FakeDashboardDataSource : DashboardDataSource {
        var initialPrefs = DashboardInitialPrefs(
            autoGameDetection = true,
            isGlobalCpuLockEnabled = true,
            isGlobalBypassEnabled = true,
            isTelemetryShieldEnabled = false,
            isThermalBypassEnabled = true,
            sidebarEdgeSide = "left"
        )
        var rootGranted = true
        var libraryApps = mutableListOf(
            AppEntry(packageName = "com.game.alpha", appName = "Alpha", isAddedToLibrary = true),
            AppEntry(packageName = "com.game.beta", appName = "Beta", isAddedToLibrary = true)
        )
        var availableRamMb = 4096L
        var shortcutCount = 3
        var miniTelemetry = DashboardMiniTelemetry(availableRamMb = 4200L, socTempC = 44, batTempC = 33)
        var cleanDeferred: CompletableDeferred<TelemetryAndBackgroundController.CleanResult>? = null
        var cleanCalls = 0
        var cleanResult = TelemetryAndBackgroundController.CleanResult(
            freedMemMb = 512L,
            stoppedAppsCount = 4,
            availableRamMb = 4608L
        )
        var auditCalls = 0
        var auditReport = TelemetryAndBackgroundController.TelemetryVerificationReport(
            totalChecked = 4,
            totalBlocked = 4,
            items = listOf(
                TelemetryAndBackgroundController.VerificationItem("OS Diagnostics", "Usage", "Disabled", true)
            )
        )
        var savedProfiles = mutableListOf<Pair<String, DashboardGameProfileUpdate>>()
        var launchedApps = mutableListOf<AppEntry>()
        var launchReturnValue = true
        var customTouchOverrides = mutableMapOf<String, TouchProfile>()
        var shortcutsRefreshed = 0
        var lastAutoDetect = true
        var lastGlobalCpuLock = true
        var lastGlobalBypass = true
        var lastSidebarEdge = "left"
        var lastTelemetryShield = false
        var lastThermalBypass = true
        var manualGyroLock: Boolean? = null

        override fun readInitialPrefs(): DashboardInitialPrefs = initialPrefs
        override fun readAutoDetectEnabled(): Boolean = lastAutoDetect
        override suspend fun checkRootGranted(): Boolean = rootGranted
        override suspend fun inspectGyroHardware() {}
        override suspend fun loadLibraryApps(): List<AppEntry> = libraryApps.toList()
        override suspend fun getAvailableRamMb(): Long = availableRamMb
        override suspend fun getSidebarShortcutCount(): Int = shortcutCount
        override suspend fun readMiniTelemetry(): DashboardMiniTelemetry = miniTelemetry

        override fun setAutoDetectEnabled(enabled: Boolean) {
            lastAutoDetect = enabled
        }

        override fun setGlobalCpuLockDefault(enabled: Boolean) {
            lastGlobalCpuLock = enabled
        }

        override fun setGlobalBypassDefault(enabled: Boolean) {
            lastGlobalBypass = enabled
        }

        override suspend fun toggleGlobalHud(enabled: Boolean) {}

        override fun setSidebarEdge(edge: String) {
            lastSidebarEdge = edge
        }

        override suspend fun setTelemetryShield(enabled: Boolean) {
            lastTelemetryShield = enabled
        }

        override fun setThermalBypassEnabled(enabled: Boolean) {
            lastThermalBypass = enabled
        }

        override suspend fun repairLegacyTelemetry() {}

        override suspend fun clearBackgroundProcesses(): TelemetryAndBackgroundController.CleanResult {
            cleanCalls++
            cleanDeferred?.let { return it.await() }
            return cleanResult
        }

        override suspend fun runTelemetryVerification(): TelemetryAndBackgroundController.TelemetryVerificationReport {
            auditCalls++
            return auditReport
        }

        override suspend fun setManualGyroLock(enabled: Boolean) {
            manualGyroLock = enabled
        }

        override fun getCustomTouchProfile(packageName: String): TouchProfile {
            return customTouchOverrides[packageName] ?: TouchProfile.defaultProfile()
        }

        override fun saveGameProfile(packageName: String, update: DashboardGameProfileUpdate) {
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
                    isCpuLockEnabled = (update.perfLevel == "extreme")
                )
            }
        }

        override fun removeGameFromLibrary(packageName: String) {
            libraryApps.removeAll { it.packageName == packageName }
        }

        override fun refreshSidebarShortcuts() {
            shortcutsRefreshed++
        }

        override suspend fun launchGame(app: AppEntry): Boolean {
            launchedApps.add(app)
            return launchReturnValue
        }
    }

    @Test
    fun initializeLoadsRootLibraryShortcutsAndMiniTelemetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, this, dispatcher, dispatcher)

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
    fun refreshLibraryPreservesSelectedGameAndFallsBackWhenRemoved() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, this, dispatcher, dispatcher)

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
    fun cleanBackgroundAppsUpdatesRamAndGuardsReentrantCalls() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dataSource = FakeDashboardDataSource()
        val gate = CompletableDeferred<TelemetryAndBackgroundController.CleanResult>()
        dataSource.cleanDeferred = gate
        val holder = DashboardStateHolder(dataSource, this, dispatcher, dispatcher)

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
        assertEquals(768L, state.lastReclaimedMb)
        assertEquals(5120L, state.availableRamMb)
    }

    @Test
    fun auditTelemetryOpensDialogReAuditsAndDismissesCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, this, dispatcher, dispatcher)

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
    fun saveProfileSaveAndLaunchRemoveAndTouchRefreshWorkEndToEnd() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dataSource = FakeDashboardDataSource()
        val holder = DashboardStateHolder(dataSource, this, dispatcher, dispatcher)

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

        dataSource.launchReturnValue = false
        holder.launchGame(holder.uiState.value.libraryApps.first())
        advanceUntilIdle()
        assertEquals(2, dataSource.launchedApps.size)

        holder.removeGameFromLibrary(updatedAlpha)
        advanceUntilIdle()
        assertEquals(listOf("com.game.beta"), holder.uiState.value.libraryApps.map { it.packageName })
    }
}
