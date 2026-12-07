package com.agate.gamebooster.kernel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GyroRateEstimatorTest {

    @Test
    fun computes400HzAcrossHalfSecondWindow() {
        val estimator = GyroRateEstimator(windowNs = 500_000_000L)
        val startNs = 1_000_000_000L
        assertNull(estimator.onSample(startNs))

        var computedHz: Int? = null
        for (i in 1..200) {
            val res = estimator.onSample(startNs + i * 2_500_000L)
            if (i < 200) {
                assertNull(res)
            } else {
                computedHz = res
            }
        }
        assertEquals(400, computedHz)
    }

    @Test
    fun resetsCleanlyOnNonMonotonicTimestamp() {
        val estimator = GyroRateEstimator(windowNs = 500_000_000L)
        assertNull(estimator.onSample(5_000_000_000L))
        assertNull(estimator.onSample(5_100_000_000L))

        assertNull(estimator.onSample(2_000_000_000L))
        assertEquals(200, (1..100).mapNotNull { i ->
            estimator.onSample(2_000_000_000L + i * 5_000_000L)
        }.single())
    }

    @Test
    fun ignoresNonPositiveTimestamps() {
        val estimator = GyroRateEstimator(windowNs = 500_000_000L)
        assertNull(estimator.onSample(0L))
        assertNull(estimator.onSample(-100L))
        assertNull(estimator.onSample(1_000_000_000L))
        assertEquals(2, estimator.onSample(1_500_000_000L))
    }

    @Test
    fun resetClearsAccumulatedWindowState() {
        val estimator = GyroRateEstimator(windowNs = 500_000_000L)
        assertNull(estimator.onSample(1_000_000_000L))
        assertNull(estimator.onSample(1_100_000_000L))

        estimator.reset()

        assertNull(estimator.onSample(3_000_000_000L))
        assertEquals(2, estimator.onSample(3_500_000_000L))
    }

    @Test
    fun estimatorClampsNonPositiveWindowToSafePositive() {
        val estimator = GyroRateEstimator(windowNs = 0L)
        assertNull(estimator.onSample(1_000_000_000L))
        assertEquals(100, estimator.onSample(1_010_000_000L))
    }

    @Test
    fun lockRequestsRollsBackOnFailedHardwareRegistrationAndKeepsManualAcrossSessionStop() {
        val requests = GyroLockRequests()

        assertFalse(requests.setManual(true) { false })
        assertFalse(requests.manualLockRequested)
        assertFalse(requests.shouldBeActive)

        assertFalse(requests.startGameSession { false })
        assertFalse(requests.gameSessionLockRequested)

        assertFalse(requests.setGameSession(true) { false })
        assertFalse(requests.gameSessionLockRequested)

        assertTrue(requests.startGameSession { true })
        assertTrue(requests.setManual(true) { true })
        assertTrue(requests.manualLockRequested)
        assertTrue(requests.gameSessionLockRequested)

        var unregistered = false
        requests.stopGameSession { unregistered = true }
        assertFalse(unregistered)
        assertTrue(requests.manualLockRequested)
        assertTrue(requests.shouldBeActive)

        assertFalse(requests.setManual(false) {
            unregistered = true
            false
        })
        assertTrue(unregistered)
        assertFalse(requests.manualLockRequested)
        assertFalse(requests.shouldBeActive)
    }

    @Test
    fun setGameSessionFalseClearsManualLockRequested() {
        val requests = GyroLockRequests()
        assertTrue(requests.setManual(true) { true })
        assertTrue(requests.startGameSession { true })
        assertTrue(requests.manualLockRequested)
        assertTrue(requests.gameSessionLockRequested)

        var syncCalls = 0
        assertFalse(requests.setGameSession(false) {
            syncCalls++
            false
        })
        assertEquals(1, syncCalls)
        assertFalse(requests.gameSessionLockRequested)
        assertFalse(requests.manualLockRequested)
        assertFalse(requests.shouldBeActive)
    }

    @Test
    fun screenOffPausesRegistrationAndResumesOnScreenOn() {
        val requests = GyroLockRequests()
        var registered = false

        assertTrue(requests.startGameSession {
            registered = true
            true
        })
        assertTrue(registered)

        requests.setScreenInteractive(
            interactive = false,
            syncActive = { registered = true; true },
            unregister = { registered = false }
        )
        assertFalse(registered)
        assertTrue(requests.screenPaused)
        assertTrue(requests.gameSessionLockRequested)

        // Requesting manual lock while screen is off defers hardware registration without rolling back
        assertFalse(requests.setManual(true) {
            registered = true
            true
        })
        assertFalse(registered)
        assertTrue(requests.manualLockRequested)

        requests.setScreenInteractive(
            interactive = true,
            syncActive = { registered = true; true },
            unregister = { registered = false }
        )
        assertTrue(registered)
        assertFalse(requests.screenPaused)
        assertTrue(requests.shouldBeActive)

        // Failed resume rolls back flags cleanly
        requests.setScreenInteractive(false, { false }, { registered = false })
        requests.setScreenInteractive(true, { false }, { registered = false })
        assertFalse(requests.shouldBeActive)
        assertFalse(requests.manualLockRequested)
        assertFalse(requests.gameSessionLockRequested)
    }
}
