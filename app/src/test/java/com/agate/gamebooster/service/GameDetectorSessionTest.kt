package com.agate.gamebooster.service

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDetectorSessionTest {

    @Test
    fun thermalReadingValidatorsRejectNonFiniteAndEnforceThresholds() {
        assertFalse(GameDetectorService.isThermalReadingValid(Float.NaN))
        assertFalse(GameDetectorService.isThermalReadingValid(Float.POSITIVE_INFINITY))
        assertFalse(GameDetectorService.isThermalReadingValid(Float.NEGATIVE_INFINITY))
        assertFalse(GameDetectorService.isThermalReadingValid(0.0f))
        assertFalse(GameDetectorService.isThermalReadingValid(-5.0f))
        assertTrue(GameDetectorService.isThermalReadingValid(42.5f))

        assertFalse(GameDetectorService.isThermalThresholdExceeded(Float.NaN, 48.0f))
        assertFalse(GameDetectorService.isThermalThresholdExceeded(50.0f, Float.NaN))
        assertFalse(GameDetectorService.isThermalThresholdExceeded(47.9f, 48.0f))
        assertTrue(GameDetectorService.isThermalThresholdExceeded(48.0f, 48.0f))
        assertTrue(GameDetectorService.isThermalThresholdExceeded(86.2f, 85.0f))
    }

    @Test
    fun manualLaunchPendingAndReconcileEventCounterTrackStateCleanly() {
        val targetPkg = "com.miHoYo.GenshinImpact"
        GameDetectorService.markManualLaunchPending(targetPkg)
        assertEquals(targetPkg, GameDetectorService.pendingManualLaunchPackage)

        // Clearing an unrelated package must not clear the pending launch package
        GameDetectorService.clearManualLaunchPending("com.other.app")
        assertEquals(targetPkg, GameDetectorService.pendingManualLaunchPackage)

        GameDetectorService.clearManualLaunchPending(targetPkg)
        assertNull(GameDetectorService.pendingManualLaunchPackage)

        val before = GameDetectorService.lastReconcileEvent.value
        GameDetectorService.notifyReconcileCompleted()
        assertEquals(before + 1L, GameDetectorService.lastReconcileEvent.value)
    }

    @Test
    fun usageEventsAndProcCheckCoordinateGameSwitchAndBackgroundExitGrace() = runTest {
        // 1. Game launches -> IME opens -> launcher returns: latest non-ignored event is launcher
        val (transition1, cursor1) = GameDetectorService.selectLatestForegroundEvent(
            events = sequenceOf(
                "com.tencent.ig" to 1_000L,
                "com.android.inputmethod.latin" to 1_500L,
                "com.miui.home" to 2_000L
            ),
            lastEventTimestampMs = 0L
        )
        assertEquals("com.miui.home", transition1)
        assertEquals(2_001L, cursor1)

        // 2. Game remains alive in background (oom_score_adj > 0, not top-app) -> proc-check returns alive=[pkg], foreground=null
        val (aliveExit, fgExit) = GameDetectorService.parseProcCheckResponse(
            listOf("""{"alive":["com.tencent.ig"],"foreground":null}""")
        )!!
        assertTrue("com.tencent.ig" in aliveExit)
        assertNull(fgExit)

        // 3. Game dies completely -> proc-check returns alive=[], foreground=null
        val (aliveDead, fgDead) = GameDetectorService.parseProcCheckResponse(
            listOf("""{"alive":[],"foreground":null}""")
        )!!
        assertTrue(aliveDead.isEmpty())
        assertNull(fgDead)
    }

    @Test
    fun usageEventWindowWithinOneSecondFutureSkewPreservesCursorOverlap() {
        val now = 10_000L
        // Skew <= 1000ms does not reset window back to now - 2000ms
        assertEquals(9_800L, GameDetectorService.computeUsageEventWindowStart(10_300L, now))
        // Skew > 1000ms resets back to (now - 2000)
        assertEquals(8_000L, GameDetectorService.computeUsageEventWindowStart(11_001L, now))
    }
}
