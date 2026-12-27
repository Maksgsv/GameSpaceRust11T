package com.agate.gamebooster.recorder

import org.junit.Assert.*
import org.junit.Test

class RecordingCoordinatorTest {
    @Test fun stopDuringNativeStartClosesLateRecordingExactlyOnce() {
        val recorder = RecordingCoordinator()
        val token = Any()
        var wanted = true
        var stops = 0
        assertFalse(recorder.start(token, { wanted }, { wanted = false; true }, { stops++ }))
        recorder.stop(token) { stops++ }
        assertEquals(1, stops)
        assertFalse(recorder.start(token, { wanted }, { error("unexpected start") }, { stops++ }))
    }

    @Test fun oldOverlayCleanupDoesNotStopNewOwner() {
        val recorder = RecordingCoordinator()
        val a = Any()
        val b = Any()
        assertTrue(recorder.start(a, { true }, { true }, {}))
        assertTrue(recorder.start(b, { true }, { true }, {}))
        recorder.stop(a) { error("stale cleanup") }
        var stops = 0
        recorder.stop(b) { stops++ }
        assertEquals(1, stops)
    }

    @Test fun rootRecorderHasThreeMinuteDeadline() {
        val start = 991L
        assertFalse(RootScreenRecorderMain.durationReached(start, start + 179_999_999_999L))
        assertTrue(RootScreenRecorderMain.durationReached(start, start + 180_000_000_000L))
    }
}
