package com.agate.gamebooster.kernel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
