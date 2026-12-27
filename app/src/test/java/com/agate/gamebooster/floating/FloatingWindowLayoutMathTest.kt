package com.agate.gamebooster.floating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingWindowLayoutMathTest {

    @Test
    fun computeInitialWindowBoundsLandscapeProducesCrispRightSidePhoneWindow() {
        // Xiaomi 11T landscape: 2400x1080 @ 2.75x density
        val bounds = FloatingWindowLayoutMath.computeInitialWindowBounds(
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            density = 2.75f
        )

        assertEquals(886, bounds.height) // ~82% of 1080
        assertTrue("Expected portrait-proportioned width, got ${bounds.width}", bounds.width in 605..912)
        assertTrue("Expected window height > width in landscape", bounds.height > bounds.width)
        assertTrue("Expected right-of-center placement", bounds.x > 2400 / 2)
        assertTrue("Window right edge must remain on screen", bounds.x + bounds.width <= 2400)
        assertTrue("Window top edge must remain on screen", bounds.y >= 0)
        assertTrue("Window bottom edge must remain on screen", bounds.y + bounds.height <= 1080)
    }

    @Test
    fun computeInitialWindowBoundsPortraitProducesCenteredCard() {
        // Xiaomi 11T portrait: 1080x2400 @ 2.75x density
        val bounds = FloatingWindowLayoutMath.computeInitialWindowBounds(
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            density = 2.75f
        )

        assertEquals(842, bounds.width) // 78% of 1080
        assertEquals(1488, bounds.height) // 62% of 2400
        assertEquals((1080 - 842) / 2, bounds.x)
        assertTrue("Portrait card should sit cleanly in upper-middle area", bounds.y in 200..500)
        assertTrue(bounds.x + bounds.width <= 1080)
        assertTrue(bounds.y + bounds.height <= 2400)
    }

    @Test
    fun computeInitialWindowBoundsHandlesHighDensityAndTinyScreensSafely() {
        // High display zoom where 320dp > 85% of screen height must never throw IllegalArgumentException
        val highZoom = FloatingWindowLayoutMath.computeInitialWindowBounds(
            screenWidthPx = 1280,
            screenHeightPx = 720,
            density = 4.0f
        )
        assertTrue(highZoom.width in 1..(1280 * 0.85f).toInt() + 1)
        assertTrue(highZoom.height in 1..(720 * 0.85f).toInt() + 1)
        assertTrue(highZoom.x >= 0 && highZoom.y >= 0)

        val degenerate = FloatingWindowLayoutMath.computeInitialWindowBounds(
            screenWidthPx = 0,
            screenHeightPx = -10,
            density = Float.NaN
        )
        assertEquals(1, degenerate.width)
        assertEquals(1, degenerate.height)
    }

    @Test
    fun clampDragPositionKeepsEntireHeaderBarOnScreen() {
        val headerH = FloatingWindowLayoutMath.headerHeightPx(2.75f) // 105px

        // Dragging past left/top edges clamps to (0, topInset)
        val topLeft = FloatingWindowLayoutMath.clampDragPosition(
            x = -400,
            y = -120,
            windowWidthPx = 690,
            headerHeightPx = headerH,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            topInsetPx = 24
        )
        assertEquals(0 to 24, topLeft)

        // Dragging past right/bottom edges keeps full header width + header height reachable
        val bottomRight = FloatingWindowLayoutMath.clampDragPosition(
            x = 2500,
            y = 1400,
            windowWidthPx = 690,
            headerHeightPx = headerH,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            topInsetPx = 24
        )
        assertEquals((2400 - 690) to (1080 - headerH), bottomRight)
    }

    @Test
    fun clampResizeBoundsEnforcesMinMaxAndReclampsOrigin() {
        val density = 2.0f
        // Below minimum -> clamps to 220dp x 320dp = 440px x 640px
        val tooSmall = FloatingWindowLayoutMath.clampResizeBounds(
            currentX = 100,
            currentY = 80,
            proposedWidthPx = 120,
            proposedHeightPx = 200,
            screenWidthPx = 1920,
            screenHeightPx = 1080,
            density = density
        )
        assertEquals(440, tooSmall.width)
        assertEquals(640, tooSmall.height)
        assertEquals(100, tooSmall.x)
        assertEquals(80, tooSmall.y)

        // Above maximum (85% of 1920x1080 = 1632x918) + origin near right edge pulls X back on screen
        val tooBig = FloatingWindowLayoutMath.clampResizeBounds(
            currentX = 1200,
            currentY = 50,
            proposedWidthPx = 3000,
            proposedHeightPx = 2000,
            screenWidthPx = 1920,
            screenHeightPx = 1080,
            density = density
        )
        assertEquals(1632, tooBig.width)
        assertEquals(918, tooBig.height)
        assertEquals(1920 - 1632, tooBig.x)
        assertEquals(50, tooBig.y)
    }

    @Test
    fun adaptBoundsForScreenChangeRefitsOnOrientationFlip() {
        val landscapeInitial = FloatingWindowLayoutMath.computeInitialWindowBounds(2400, 1080, 2.75f)
        val afterFlipToPortrait = FloatingWindowLayoutMath.adaptBoundsForScreenChange(
            previous = landscapeInitial,
            oldScreenWidthPx = 2400,
            oldScreenHeightPx = 1080,
            newScreenWidthPx = 1080,
            newScreenHeightPx = 2400,
            density = 2.75f
        )
        assertEquals(842, afterFlipToPortrait.width)
        assertEquals(1488, afterFlipToPortrait.height)
        assertTrue(afterFlipToPortrait.x + afterFlipToPortrait.width <= 1080)
    }

    @Test
    fun computeVirtualDisplaySpecProducesEvenAlignedSharpReadableDpi() {
        // Landscape floating window content area on Xiaomi 11T (440 dpi)
        val spec = FloatingWindowLayoutMath.computeVirtualDisplaySpec(
            contentWidthPx = 691,
            contentHeightPx = 781,
            deviceDensityDpi = 440
        )
        assertEquals(690, spec.widthPx)
        assertEquals(780, spec.heightPx)
        assertEquals(0, spec.widthPx % 2)
        assertEquals(0, spec.heightPx % 2)
        // Logical width should stay near ~360dp for sharp readable UI
        val logicalWidthDp = spec.widthPx * 160f / spec.densityDpi
        assertTrue("Expected ~360dp logical width, got $logicalWidthDp", logicalWidthDp in 340f..380f)
        assertTrue(spec.densityDpi in 160..440)

        // Very large window caps long edge cleanly while keeping aspect ratio and never exceeding device DPI
        val hugeSpec = FloatingWindowLayoutMath.computeVirtualDisplaySpec(
            contentWidthPx = 2400,
            contentHeightPx = 1200,
            deviceDensityDpi = 440
        )
        assertEquals(1600, hugeSpec.widthPx)
        assertEquals(800, hugeSpec.heightPx)
        assertEquals(440, hugeSpec.densityDpi)
    }

    @Test
    fun mapViewTouchToVirtualDisplayMapsAccuratelyAndClampsEdgesAndNonFinite() {
        val center = FloatingWindowLayoutMath.mapViewTouchToVirtualDisplay(
            viewX = 350f,
            viewY = 400f,
            viewWidthPx = 700,
            viewHeightPx = 800,
            vdWidthPx = 700,
            vdHeightPx = 800
        )
        assertEquals(349.5f, center.x, 0.01f)
        assertEquals(399.5f, center.y, 0.01f)

        // Scaled resolution mapping (view 500x1000 -> vd 750x1500)
        val scaled = FloatingWindowLayoutMath.mapViewTouchToVirtualDisplay(
            viewX = 250f,
            viewY = 500f,
            viewWidthPx = 500,
            viewHeightPx = 1000,
            vdWidthPx = 750,
            vdHeightPx = 1500
        )
        assertEquals(374.5f, scaled.x, 0.01f)
        assertEquals(749.5f, scaled.y, 0.01f)

        // Overflow and negative values clamp cleanly to [0, vd - 1]
        val overflow = FloatingWindowLayoutMath.mapViewTouchToVirtualDisplay(
            viewX = 9999f,
            viewY = -50f,
            viewWidthPx = 700,
            viewHeightPx = 800,
            vdWidthPx = 690,
            vdHeightPx = 780
        )
        assertEquals(689f, overflow.x, 0.001f)
        assertEquals(0f, overflow.y, 0.001f)

        // NaN / Infinity / zero bounds never crash or produce NaN
        val nonFinite = FloatingWindowLayoutMath.mapViewTouchToVirtualDisplay(
            viewX = Float.NaN,
            viewY = Float.POSITIVE_INFINITY,
            viewWidthPx = 700,
            viewHeightPx = 800,
            vdWidthPx = 690,
            vdHeightPx = 780
        )
        assertEquals(0f, nonFinite.x, 0.001f)
        assertEquals(0f, nonFinite.y, 0.001f)

        val zeroView = FloatingWindowLayoutMath.mapViewTouchToVirtualDisplay(
            viewX = 100f,
            viewY = 100f,
            viewWidthPx = 0,
            viewHeightPx = 800,
            vdWidthPx = 690,
            vdHeightPx = 780
        )
        assertEquals(0f, zeroView.x, 0.001f)
        assertEquals(0f, zeroView.y, 0.001f)
    }

    @Test
    fun bubbleClampAndSnapToNearestEdgeWorkCleanly() {
        val bubblePx = 143 // 52dp @ 2.75
        val marginPx = 33 // 12dp @ 2.75

        val leftSnap = FloatingWindowLayoutMath.snapBubbleToEdge(
            x = 300,
            y = 400,
            bubbleSizePx = bubblePx,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            edgeMarginPx = marginPx
        )
        assertEquals(marginPx, leftSnap.x)
        assertEquals(400, leftSnap.y)

        val rightSnap = FloatingWindowLayoutMath.snapBubbleToEdge(
            x = 1800,
            y = 1200, // beyond bottom -> clamps inside margin
            bubbleSizePx = bubblePx,
            screenWidthPx = 2400,
            screenHeightPx = 1080,
            edgeMarginPx = marginPx
        )
        assertEquals(2400 - bubblePx - marginPx, rightSnap.x)
        assertEquals(1080 - bubblePx - marginPx, rightSnap.y)
    }
}
