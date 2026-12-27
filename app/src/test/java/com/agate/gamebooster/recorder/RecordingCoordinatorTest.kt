package com.agate.gamebooster.recorder

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecordingCoordinatorTest {
    private val recording = MutableStateFlow(false)
    private val recorder = RecordingCoordinator(recording)

    @Test fun stopDuringNativeStartClosesLateRecordingExactlyOnce() {
        val token = Any()
        var wanted = true
        var stops = 0
        assertFalse(recorder.start(token, { wanted }, { wanted = false; true }, { stops++ }))
        recorder.stop(token) { stops++ }
        assertEquals(1, stops)
        assertFalse(recorder.start(token, { wanted }, { error("unexpected start") }, { stops++ }))
    }

    @Test fun oldOverlayCleanupDoesNotStopNewOwner() {
        val a = Any()
        val b = Any()
        assertTrue(recorder.start(a, { true }, { true }, {}))
        assertTrue(recorder.start(b, { true }, { true }, {}))
        recorder.stop(a) { error("stale cleanup") }
        var stops = 0
        recorder.stop(b) { stops++ }
        assertEquals(1, stops)
    }

    @Test fun earlyEncoderExitAllowsImmediateRestartAndPollingStopsWhenIdle() = runTest {
        var probes = 0
        val token = Any()
        fun start() = recorder.start(token, { true }, { recording.value = true; true }, {})
        backgroundScope.launch {
            recorder.monitorStatus {
                probes++
                if (probes == 1) recording.value = false
            }
        }
        runCurrent()
        advanceTimeBy(15_000)
        assertEquals(0, probes)

        assertTrue(start())
        advanceTimeBy(2_001)
        assertFalse(recording.value)
        assertEquals(1, probes)

        assertTrue(start())
        advanceTimeBy(7_001)
        assertTrue(recording.value)
        assertEquals(3, probes)

        // A sidebar refresh learns about an exit before the next scheduled probe.
        recording.value = false
        advanceTimeBy(30_000)
        assertEquals(3, probes)
        assertTrue(start())
        advanceTimeBy(2_001)
        assertEquals(4, probes)
        recorder.stop(token) { recording.value = false }
        advanceTimeBy(30_000)
        assertEquals(4, probes)
    }

    @Test fun failedNativeStopCanBeRetriedBySameOwner() {
        val token = Any()
        assertTrue(recorder.start(token, { true }, { recording.value = true; true }, {}))
        recorder.stop(token) { /* Native encoder still alive. */ }
        recorder.stop(token) { recording.value = false }
        assertFalse(recording.value)
        recorder.stop(token) { error("already stopped") }
    }

    @Test fun rootRecorderHasThreeMinuteDeadline() {
        val start = 991L
        assertFalse(RootScreenRecorderMain.durationReached(start, start + 179_999_999_999L))
        assertTrue(RootScreenRecorderMain.durationReached(start, start + 180_000_000_000L))
    }
}
