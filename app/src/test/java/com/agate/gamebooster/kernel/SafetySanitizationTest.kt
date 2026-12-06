package com.agate.gamebooster.kernel

import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.ui.components.snapToRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetySanitizationTest {

    @Test
    fun powerControllerSanitizesNonFiniteAndOutOfBoundsBatteryTemp() {
        assertEquals(48.0f, PowerController.sanitizeMaxBatteryTempC(Float.NaN), 0.01f)
        assertEquals(48.0f, PowerController.sanitizeMaxBatteryTempC(Float.POSITIVE_INFINITY), 0.01f)
        assertEquals(48.0f, PowerController.sanitizeMaxBatteryTempC(Float.NEGATIVE_INFINITY), 0.01f)
        assertEquals(45.0f, PowerController.sanitizeMaxBatteryTempC(30.0f), 0.01f)
        assertEquals(55.0f, PowerController.sanitizeMaxBatteryTempC(90.0f), 0.01f)
        assertEquals(50.5f, PowerController.sanitizeMaxBatteryTempC(50.5f), 0.01f)
    }

    @Test
    fun gameConfigManagerSanitizesHandleYFraction() {
        assertEquals(0.22f, GameConfigManager.sanitizeHandleYFraction(Float.NaN), 0.001f)
        assertEquals(0.22f, GameConfigManager.sanitizeHandleYFraction(Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(0.02f, GameConfigManager.sanitizeHandleYFraction(-1.0f), 0.001f)
        assertEquals(0.85f, GameConfigManager.sanitizeHandleYFraction(2.0f), 0.001f)
        assertEquals(0.35f, GameConfigManager.sanitizeHandleYFraction(0.35f), 0.001f)
    }

    @Test
    fun telemetryParserStreamsMemAvailableMbAndStopsEarly() {
        val lazySequence = sequence {
            yield("MemTotal:       12288000 kB")
            yield("MemFree:         1024000 kB")
            yield("MemAvailable:    5242880 kB")
            error("Sequence must stop immediately after finding MemAvailable:")
        }
        assertEquals(5120L, TelemetryAndBackgroundController.parseMemAvailableMb(lazySequence))

        assertEquals(
            2048L,
            TelemetryAndBackgroundController.parseMemAvailableMb(sequenceOf("MemAvailable:\t  2097152 kB"))
        )
        assertEquals(
            0L,
            TelemetryAndBackgroundController.parseMemAvailableMb(sequenceOf("MemTotal: 1000 kB", "MemAvailable: bad"))
        )
    }

    @Test
    fun powerControllerFailClosedTripsOnMissingOrOutOfBoundsReadingsWhenActive() {
        assertFalse(PowerController.shouldTripChargeStopFailClosed(false, -1, Float.NaN, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, -1, 35.0f, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, 105, 35.0f, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, 20, 35.0f, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, 60, Float.NaN, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, 60, 0.0f, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, 60, 48.0f, 20, 48.0f))
        assertFalse(PowerController.shouldTripChargeStopFailClosed(true, 60, 42.5f, 20, 48.0f))
    }

    @Test
    fun rustEngineBridgeGuardStopSnippetVerifiesNumericPidAndCmdline() {
        val snippet = RustEngineBridge.buildStopOldGuardPidSnippet("/data/adb/agate")
        assertTrue(snippet.contains("'/data/adb/agate/guard.pid'"))
        assertTrue(snippet.contains("''|*[!0-9]*"))
        assertTrue(snippet.contains("-gt 1"))
        assertTrue(snippet.contains("/proc/\$OLD_PID/cmdline"))
        assertTrue(snippet.contains("*gamespace_cli*guard-daemon*"))
        assertTrue(snippet.contains("kill -TERM"))
    }

    @Test
    fun touchTuningControlsSnapToRangeGuardsNonFiniteAndBounds() {
        val range = 1..5
        assertEquals(1, snapToRange(Float.NaN, range))
        assertEquals(1, snapToRange(Float.POSITIVE_INFINITY, range))
        assertEquals(1, snapToRange(Float.NEGATIVE_INFINITY, range))
        assertEquals(1, snapToRange(-0.5f, range))
        assertEquals(1, snapToRange(0f, range))
        assertEquals(3, snapToRange(0.5f, range))
        assertEquals(5, snapToRange(1f, range))
        assertEquals(5, snapToRange(2f, range))
    }
}
