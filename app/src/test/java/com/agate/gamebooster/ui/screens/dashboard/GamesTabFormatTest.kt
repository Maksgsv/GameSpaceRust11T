package com.agate.gamebooster.ui.screens.dashboard

import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.TouchProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class GamesTabFormatTest {

    @Test
    fun formatActiveFeatureSummaryShowsEnabledFlagsInExtremeAndBalancedModes() {
        val fullExtreme = AppEntry(
            packageName = "com.game.one",
            appName = "Game One",
            perfLevel = "extreme",
            isBypassEnabled = true,
            isFpsgoDisabled = true,
            isGyroLockEnabled = true,
            isOverlayEnabled = true
        )
        assertEquals("Bypass · FPSGO off · Gyro · Sidebar", formatActiveFeatureSummary(fullExtreme))

        val partialBalanced = AppEntry(
            packageName = "com.game.two",
            appName = "Game Two",
            perfLevel = "balanced",
            isBypassEnabled = true,
            isFpsgoDisabled = false,
            isGyroLockEnabled = true,
            isOverlayEnabled = false
        )
        assertEquals("Bypass · Gyro", formatActiveFeatureSummary(partialBalanced))
    }

    @Test
    fun formatActiveFeatureSummarySuppressesBoostFlagsInEcoModeAndFallsBackToTouchMode() {
        val ecoWithSidebar = AppEntry(
            packageName = "com.game.eco",
            appName = "Eco Game",
            perfLevel = "powersave",
            isBypassEnabled = true,
            isFpsgoDisabled = true,
            isGyroLockEnabled = true,
            isOverlayEnabled = true
        )
        assertEquals("Sidebar", formatActiveFeatureSummary(ecoWithSidebar))

        val ecoAllOffCustomTouch = AppEntry(
            packageName = "com.game.quiet",
            appName = "Quiet Game",
            perfLevel = "powersave",
            isBypassEnabled = true,
            isFpsgoDisabled = true,
            isGyroLockEnabled = true,
            isOverlayEnabled = false,
            touchProfile = TouchProfile(isCustom = true)
        )
        assertEquals("Touch Custom", formatActiveFeatureSummary(ecoAllOffCustomTouch))

        val balancedDefaultTouch = AppEntry(
            packageName = "com.game.stock",
            appName = "Stock Game",
            perfLevel = "balanced",
            isBypassEnabled = false,
            isFpsgoDisabled = false,
            isGyroLockEnabled = false,
            isOverlayEnabled = false,
            touchProfile = TouchProfile(isCustom = false)
        )
        assertEquals("Touch Default", formatActiveFeatureSummary(balancedDefaultTouch))
    }

    @Test
    fun formatActiveFeatureSummaryHandlesUnknownAndEmptyPerfLevelFallback() {
        val unknownLevel = AppEntry(
            packageName = "com.game.unknown",
            appName = "Unknown Mode",
            perfLevel = "turbo_legacy",
            isBypassEnabled = true,
            isFpsgoDisabled = false,
            isGyroLockEnabled = true,
            isOverlayEnabled = true
        )
        assertEquals("Bypass · Gyro · Sidebar", formatActiveFeatureSummary(unknownLevel))

        val emptyLevelAllOff = AppEntry(
            packageName = "com.game.empty",
            appName = "Empty Mode",
            perfLevel = "",
            isBypassEnabled = false,
            isFpsgoDisabled = false,
            isGyroLockEnabled = false,
            isOverlayEnabled = false,
            touchProfile = TouchProfile(isCustom = false)
        )
        assertEquals("Touch Default", formatActiveFeatureSummary(emptyLevelAllOff))
    }

    @Test
    fun formatActiveFeatureSummaryAppendsSaturationWhenBoosted() {
        val vividGame = AppEntry(
            packageName = "com.game.vivid",
            appName = "Vivid Game",
            perfLevel = "extreme",
            isBypassEnabled = true,
            isFpsgoDisabled = false,
            isGyroLockEnabled = false,
            isOverlayEnabled = true,
            saturationBoost = 1.4f
        )
        assertEquals("Bypass · Sidebar · Sat 1.4x", formatActiveFeatureSummary(vividGame))

        val ecoFineStep = AppEntry(
            packageName = "com.game.ecovivid",
            appName = "Eco Vivid",
            perfLevel = "powersave",
            isBypassEnabled = true,
            isFpsgoDisabled = true,
            isGyroLockEnabled = true,
            isOverlayEnabled = false,
            saturationBoost = 1.45f
        )
        assertEquals("Sat 1.45x", formatActiveFeatureSummary(ecoFineStep))

        val stockSat = AppEntry(
            packageName = "com.game.stock2",
            appName = "Stock Sat",
            perfLevel = "balanced",
            isBypassEnabled = false,
            isFpsgoDisabled = false,
            isGyroLockEnabled = false,
            isOverlayEnabled = false,
            saturationBoost = 1.0f
        )
        assertEquals("Touch Default", formatActiveFeatureSummary(stockSat))
    }
}
