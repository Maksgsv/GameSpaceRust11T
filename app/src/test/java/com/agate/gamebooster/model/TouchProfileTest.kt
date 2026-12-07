package com.agate.gamebooster.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchProfileTest {

    @Test
    fun defaultLockOverridesEffectiveValuesToBaseline() {
        val custom = TouchProfile(
            isCustom = false,
            tapSensitivity = 5,
            followPerformance = 5,
            aimSensitivity = 5,
            tapStability = 5,
            edgeFilter = 3
        )
        val eff = custom.effective()
        assertFalse(eff.isCustom)
        assertEquals(3, eff.tapSensitivity)
        assertEquals(3, eff.followPerformance)
        assertEquals(3, eff.aimSensitivity)
        assertEquals(3, eff.tapStability)
        assertEquals(0, eff.edgeFilter)
        assertEquals("Default", custom.modeLabel)
    }

    @Test
    fun customModeClampsOutOfRangeValues() {
        val raw = TouchProfile(
            isCustom = true,
            tapSensitivity = 99,
            followPerformance = -5,
            aimSensitivity = 0,
            tapStability = 7,
            edgeFilter = 12
        )
        val eff = raw.effective()
        assertTrue(eff.isCustom)
        assertEquals(5, eff.tapSensitivity)
        assertEquals(1, eff.followPerformance)
        assertEquals(1, eff.aimSensitivity)
        assertEquals(5, eff.tapStability)
        assertEquals(3, eff.edgeFilter)
        assertEquals("Custom · 5/1/1/5 · Edge 3", raw.summaryText())
    }

    @Test
    fun customModeNormalizesGameModeAndTelemetryDefaultsThrottlingDisabledFalse() {
        assertEquals(0, TouchProfile(isCustom = true, gameMode = 0).effective().gameMode)
        assertEquals(1, TouchProfile(isCustom = true, gameMode = 7).effective().gameMode)
        assertFalse(TelemetryData().isThrottlingDisabled)
    }
}
