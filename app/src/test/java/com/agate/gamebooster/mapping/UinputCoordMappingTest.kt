package com.agate.gamebooster.mapping

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
    fun parseReadyDimensionsRejectsOverflowAndMalformedLines() {
        assertEquals(10800 to 24000, UinputTouchInjector.parseReadyDimensionsOrNull("READY 10799 23999"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 2147483647 23999"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY 50 50"))
        assertNull(UinputTouchInjector.parseReadyDimensionsOrNull("READY"))
    }

    @Test
    fun readReadyLineWithTimeoutExitsImmediatelyOnEofWithoutSpinning() {
        val sleepCount = AtomicInteger(0)
        val eofReader = BufferedReader(StringReader(""))
        val result = UinputTouchInjector.readReadyLineWithTimeout(
            reader = eofReader,
            isAlive = { true },
            timeoutMs = 2500L,
            sleepFn = { sleepCount.incrementAndGet() }
        )
        assertNull(result)
        assertEquals(0, sleepCount.get())
    }

    @Test
    fun readReadyLineWithTimeoutUsesMonotonicClockAndReadsReadyAfterNoise() {
        val fakeClockNs = AtomicLong(1_000_000_000L)
        val noiseThenReadyReader = BufferedReader(StringReader("booting...\nREADY 10799 23999\n"))
        val ready = UinputTouchInjector.readReadyLineWithTimeout(
            reader = noiseThenReadyReader,
            isAlive = { true },
            timeoutMs = 100L,
            nanoTimeProvider = { fakeClockNs.addAndGet(1_000_000L) },
            sleepFn = {}
        )
        assertEquals("READY 10799 23999", ready)

        val neverReadyReader = object : BufferedReader(StringReader("")) {
            override fun ready(): Boolean = false
        }
        val sleepCount = AtomicInteger(0)
        val timedOutClockNs = AtomicLong(0L)
        val timedOut = UinputTouchInjector.readReadyLineWithTimeout(
            reader = neverReadyReader,
            isAlive = { true },
            timeoutMs = 50L,
            nanoTimeProvider = { timedOutClockNs.get() },
            sleepFn = {
                sleepCount.incrementAndGet()
                timedOutClockNs.addAndGet(TimeUnit.MILLISECONDS.toNanos(30L))
            }
        )
        assertNull(timedOut)
        assertEquals(2, sleepCount.get())
    }
}
