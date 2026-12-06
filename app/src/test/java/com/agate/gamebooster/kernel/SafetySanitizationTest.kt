package com.agate.gamebooster.kernel

import com.agate.gamebooster.model.GameConfigManager
import org.junit.Assert.assertEquals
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
}
