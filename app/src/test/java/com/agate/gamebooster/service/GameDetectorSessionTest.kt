package com.agate.gamebooster.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

@OptIn(ExperimentalCoroutinesApi::class)
class GameDetectorSessionTest {

    @Test
    fun rapidStopThenStartSerializesWithoutOverlap() = runTest {
        val coordinator = SessionTransitionCoordinator()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val stopEntered = CompletableDeferred<Unit>()
        val releaseStop = CompletableDeferred<Unit>()

        coordinator.runStart("gameA") {
            events.add("INITIAL_START")
        }

        val stopDeferred = async {
            coordinator.runStop("gameA") {
                events.add("STOP_START")
                stopEntered.complete(Unit)
                releaseStop.await()
                events.add("STOP_END")
            }
        }

        stopEntered.await()

        val startDeferred = async {
            coordinator.runStart("gameA") {
                events.add("START_START")
                events.add("START_END")
            }
        }

        runCurrent()
        releaseStop.complete(Unit)

        assertTrue(stopDeferred.await())
        assertTrue(startDeferred.await())
        assertEquals("gameA", coordinator.desiredPackage)
        assertEquals(
            listOf("INITIAL_START", "STOP_START", "STOP_END", "START_START", "START_END"),
            events
        )
    }

    @Test
    fun staleQueuedStopIsSkippedAfterNewGameStarts() = runTest {
        val coordinator = SessionTransitionCoordinator()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val startAEntered = CompletableDeferred<Unit>()
        val releaseStartA = CompletableDeferred<Unit>()

        val startADeferred = async {
            coordinator.runStart("gameA") {
                events.add("START_A")
                startAEntered.complete(Unit)
                releaseStartA.await()
            }
        }

        startAEntered.await()

        val staleStopDeferred = async {
            coordinator.runStop("gameA") {
                events.add("STALE_STOP")
            }
        }

        val startBDeferred = async {
            coordinator.runStart("gameB") {
                events.add("START_B")
            }
        }

        runCurrent()
        releaseStartA.complete(Unit)

        assertTrue(startADeferred.await())
        assertFalse(staleStopDeferred.await())
        assertTrue(startBDeferred.await())
        assertEquals("gameB", coordinator.desiredPackage)
        assertEquals(listOf("START_A", "START_B"), events)
    }

    @Test
    fun rapidSuccessiveStartsSkipSupersededMiddleGame() = runTest {
        val coordinator = SessionTransitionCoordinator()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val startAEntered = CompletableDeferred<Unit>()
        val releaseStartA = CompletableDeferred<Unit>()

        val startADeferred = async {
            coordinator.runStart("gameA") {
                events.add("START_A")
                startAEntered.complete(Unit)
                releaseStartA.await()
            }
        }

        startAEntered.await()

        val startBDeferred = async {
            coordinator.runStart("gameB") {
                events.add("START_B")
            }
        }

        val startCDeferred = async {
            coordinator.runStart("gameC") {
                events.add("START_C")
            }
        }

        runCurrent()
        releaseStartA.complete(Unit)

        assertTrue(startADeferred.await())
        assertFalse(startBDeferred.await())
        assertTrue(startCDeferred.await())
        assertEquals("gameC", coordinator.desiredPackage)
        assertEquals(listOf("START_A", "START_C"), events)
    }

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
    fun latestWinsSerialRunnerCoalescesIntermediateUpdatesInStrictOrder() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runner = LatestWinsSerialRunner<String>(dispatcher = dispatcher)
        val executed = Collections.synchronizedList(mutableListOf<String>())
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()

        runner.submit(this, "extreme") { value ->
            executed.add("start:$value")
            firstEntered.complete(Unit)
            releaseFirst.await()
            executed.add("end:$value")
        }
        runCurrent()
        firstEntered.await()

        // Rapid toggles while "extreme" is blocked inside root shell must coalesce to "powersave".
        runner.submit(this, "balanced") { value ->
            executed.add("start:$value")
            executed.add("end:$value")
        }
        runner.submit(this, "powersave") { value ->
            executed.add("start:$value")
            executed.add("end:$value")
        }

        releaseFirst.complete(Unit)
        advanceUntilIdle()

        assertEquals(
            listOf("start:extreme", "end:extreme", "start:powersave", "end:powersave"),
            executed
        )
    }
}
