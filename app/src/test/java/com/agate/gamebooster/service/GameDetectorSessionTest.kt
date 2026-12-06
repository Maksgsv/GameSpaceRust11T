package com.agate.gamebooster.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
}
