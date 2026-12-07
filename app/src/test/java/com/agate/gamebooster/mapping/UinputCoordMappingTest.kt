package com.agate.gamebooster.mapping

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class UinputCoordMappingTest {

    @Test
    fun mapsPortraitAndLandscapeRotationsAccurately() {
        val (p0x, p0y) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 540f,
            screenY = 1200f,
            screenW = 1080,
            screenH = 2400,
            displayRotation = Surface.ROTATION_0,
            panelW = 10800,
            panelH = 24000
        )
        assertEquals(5400, p0x)
        assertEquals(12000, p0y)

        val (r90x, r90y) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 0f,
            screenY = 0f,
            screenW = 2400,
            screenH = 1080,
            displayRotation = Surface.ROTATION_90,
            panelW = 10800,
            panelH = 24000
        )
        assertEquals(10799, r90x)
        assertEquals(0, r90y)

        val (r270x, r270y) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 0f,
            screenY = 0f,
            screenW = 2400,
            screenH = 1080,
            displayRotation = Surface.ROTATION_270,
            panelW = 10800,
            panelH = 24000
        )
        assertEquals(0, r270x)
        assertEquals(23999, r270y)

        val (r180x, r180y) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 0f,
            screenY = 0f,
            screenW = 1080,
            screenH = 2400,
            displayRotation = Surface.ROTATION_180,
            panelW = 10800,
            panelH = 24000
        )
        assertEquals(10799, r180x)
        assertEquals(23999, r180y)
    }

    @Test
    fun mapsOffDiagonalRotationsWithoutAxisSwap() {
        // Use panel dimensions 10001 x 20001 so (panel - 1) gives exact integers for nx=0.2, ny=0.7.
        val (r0x, r0y) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 200f,
            screenY = 1400f,
            screenW = 1000,
            screenH = 2000,
            displayRotation = Surface.ROTATION_0,
            panelW = 10001,
            panelH = 20001
        )
        assertEquals(2000, r0x)
        assertEquals(14000, r0y)

        // ROTATION_90: px = 1 - ny = 0.3, py = nx = 0.2
        val (r90x, r90y) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 400f,
            screenY = 700f,
            screenW = 2000,
            screenH = 1000,
            displayRotation = Surface.ROTATION_90,
            panelW = 10001,
            panelH = 20001
        )
        assertEquals(3000, r90x)
        assertEquals(4000, r90y)

        // ROTATION_180: px = 1 - nx = 0.8, py = 1 - ny = 0.3
        val (r180x, r180y) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 200f,
            screenY = 1400f,
            screenW = 1000,
            screenH = 2000,
            displayRotation = Surface.ROTATION_180,
            panelW = 10001,
            panelH = 20001
        )
        assertEquals(8000, r180x)
        assertEquals(6000, r180y)

        // ROTATION_270: px = ny = 0.7, py = 1 - nx = 0.8
        val (r270x, r270y) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 400f,
            screenY = 700f,
            screenW = 2000,
            screenH = 1000,
            displayRotation = Surface.ROTATION_270,
            panelW = 10001,
            panelH = 20001
        )
        assertEquals(7000, r270x)
        assertEquals(16000, r270y)
    }

    @Test
    fun clampsOutOfBoundsCoordinates() {
        val (rx, ry) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = 99999f,
            screenY = -100f,
            screenW = 1080,
            screenH = 2400,
            displayRotation = Surface.ROTATION_0,
            panelW = 10800,
            panelH = 24000
        )
        assertEquals(10799, rx)
        assertEquals(0, ry)
    }

    @Test
    fun sanitizesNonFiniteCoordinatesAndTinyPanelBounds() {
        val (nanX, nanY) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = Float.NaN,
            screenY = Float.POSITIVE_INFINITY,
            screenW = 1080,
            screenH = 2400,
            displayRotation = Surface.ROTATION_0,
            panelW = 10800,
            panelH = 24000
        )
        assertEquals(0, nanX)
        assertEquals(0, nanY)

        val (tinyX, tinyY) = UinputTouchInjector.screenToRawPanelCoords(
            screenX = Float.NEGATIVE_INFINITY,
            screenY = 1200f,
            screenW = 1080,
            screenH = 2400,
            displayRotation = Surface.ROTATION_0,
            panelW = 0,
            panelH = 1
        )
        assertEquals(0, tinyX)
        assertEquals(0, tinyY)
    }

    @Test
    fun parseReadyDimensionsValidatesBoundsAndMalformedLines() {
        assertEquals(10800 to 24000, UinputTouchInjector.parseReadyDimensionsOrNull("READY 10799 23999"))
        assertEquals(100 to 100, UinputTouchInjector.parseReadyDimensionsOrNull("READY 99 99"))
        assertEquals(1_000_001 to 1_000_001, UinputTouchInjector.parseReadyDimensionsOrNull("READY 1000000 1000000"))
        assertEquals(10800 to 24000, UinputTouchInjector.parseReadyDimensionsOrNull("READY   10799   23999"))

        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 98 99"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 99 98"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 1000001 1000000"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 1000000 1000001"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY -100 500"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 500 -100"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 10799"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 10799 23999 extra"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("OTHER 10799 23999"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 2147483647 23999"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 50 50"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("   "))
    }

    @Test
    fun readReadyLineWithTimeoutExitsImmediatelyOnRealPipeEof() {
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)
        pipeOut.close()

        val startNs = System.nanoTime()
        val result = UinputTouchInjector.readReadyLineWithTimeout(
            input = pipeIn,
            isAlive = { true },
            timeoutMs = 2500L
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

        assertNull(result)
        assertTrue("Expected quick EOF exit, took ${elapsedMs}ms", elapsedMs < 800L)
        pipeIn.close()
    }

    @Test
    fun readReadyLineWithTimeoutTimesOutOnPartialLineWithoutDeadlock() {
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)
        // Emit partial bytes without newline (would block readLine() indefinitely if unguarded).
        pipeOut.write("REA".toByteArray(Charsets.UTF_8))
        pipeOut.flush()

        val timedOutHookCalled = AtomicBoolean(false)
        val startNs = System.nanoTime()
        val result = UinputTouchInjector.readReadyLineWithTimeout(
            input = pipeIn,
            isAlive = { true },
            timeoutMs = 120L,
            onTimeout = {
                timedOutHookCalled.set(true)
                try {
                    pipeOut.close()
                } catch (_: Exception) {}
            }
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

        assertNull(result)
        assertTrue(timedOutHookCalled.get())
        assertTrue("Expected bounded timeout, took ${elapsedMs}ms", elapsedMs < 1200L)
        try {
            pipeIn.close()
        } catch (_: Exception) {}
    }

    @Test
    fun readReadyLineWithTimeoutDefaultOnTimeoutDoesNotDeadlockOnPartialLine() {
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)
        pipeOut.write("PARTIAL".toByteArray(Charsets.UTF_8))
        pipeOut.flush()

        val startNs = System.nanoTime()
        val result = UinputTouchInjector.readReadyLineWithTimeout(
            input = pipeIn,
            isAlive = { true },
            timeoutMs = 120L
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

        assertNull(result)
        assertTrue("Expected non-deadlocking default timeout, took ${elapsedMs}ms", elapsedMs < 1200L)
        try {
            pipeOut.close()
        } catch (_: Exception) {}
        try {
            pipeIn.close()
        } catch (_: Exception) {}
    }

    @Test
    fun readReadyLineWithTimeoutReadsAsyncReadyAfterNoiseOnRealPipe() {
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)
        val writerThread = Thread {
            try {
                pipeOut.write("booting...\n".toByteArray(Charsets.UTF_8))
                pipeOut.flush()
                Thread.sleep(25L)
                pipeOut.write("READY 10799 23999\n".toByteArray(Charsets.UTF_8))
                pipeOut.flush()
            } catch (_: Exception) {}
        }.apply {
            isDaemon = true
            start()
        }

        val ready = UinputTouchInjector.readReadyLineWithTimeout(
            input = pipeIn,
            isAlive = { true },
            timeoutMs = 1500L
        )
        assertEquals("READY 10799 23999", ready)
        writerThread.join(500L)
        pipeOut.close()
        pipeIn.close()

        val bareReady = UinputTouchInjector.readReadyLineWithTimeout(
            input = ByteArrayInputStream("READY\n".toByteArray(Charsets.UTF_8)),
            isAlive = { true },
            timeoutMs = 500L
        )
        assertEquals("READY", bareReady)
    }

    @Test
    fun readReadyLineWithTimeoutExitsEarlyWhenProcessDies() {
        val pipeOut = PipedOutputStream()
        val pipeIn = PipedInputStream(pipeOut)

        val startNs = System.nanoTime()
        val result = UinputTouchInjector.readReadyLineWithTimeout(
            input = pipeIn,
            isAlive = { false },
            timeoutMs = 2500L,
            onTimeout = {
                try {
                    pipeOut.close()
                } catch (_: Exception) {}
            }
        )
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)

        assertNull(result)
        assertTrue("Expected early exit for dead process, took ${elapsedMs}ms", elapsedMs < 800L)
        try {
            pipeIn.close()
        } catch (_: Exception) {}
    }

    @Test
    fun failureCooldownGatesRetriesUntilWindowExpires() {
        val failNs = 10_000_000_000L
        val cooldownMs = 3000L
        assertFalse(UinputTouchInjector.isInFailureCooldown(failNs, failNs, hasFailure = false, cooldownMs = cooldownMs))
        assertTrue(UinputTouchInjector.isInFailureCooldown(failNs, failNs, hasFailure = true, cooldownMs = cooldownMs))
        assertTrue(
            UinputTouchInjector.isInFailureCooldown(
                failNs + TimeUnit.MILLISECONDS.toNanos(2999L),
                failNs,
                hasFailure = true,
                cooldownMs = cooldownMs
            )
        )
        assertFalse(
            UinputTouchInjector.isInFailureCooldown(
                failNs + TimeUnit.MILLISECONDS.toNanos(3000L),
                failNs,
                hasFailure = true,
                cooldownMs = cooldownMs
            )
        )
        assertFalse(UinputTouchInjector.isInFailureCooldown(failNs - 1L, failNs, hasFailure = true, cooldownMs = cooldownMs))
    }
}
