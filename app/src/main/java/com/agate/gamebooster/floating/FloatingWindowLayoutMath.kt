package com.agate.gamebooster.floating

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure, framework-independent geometry, DPI scaling, bounds clamping, and touch coordinate
 * mapping math for the Mi-Freeform-style VirtualDisplay floating window.
 */
object FloatingWindowLayoutMath {

    const val MIN_WINDOW_WIDTH_DP = 220f
    const val MIN_WINDOW_HEIGHT_DP = 320f
    const val HEADER_HEIGHT_DP = 38f
    const val WINDOW_CORNER_RADIUS_DP = 18f
    const val BUBBLE_SIZE_DP = 52f
    const val EDGE_MARGIN_DP = 12f

    const val MAX_SCREEN_WIDTH_FRACTION = 0.85f
    const val MAX_SCREEN_HEIGHT_FRACTION = 0.85f

    const val LANDSCAPE_WIDTH_FRACTION = 0.38f
    const val LANDSCAPE_HEIGHT_FRACTION = 0.82f
    const val LANDSCAPE_MAX_ASPECT_WIDTH_RATIO = 0.78f

    const val PORTRAIT_WIDTH_FRACTION = 0.78f
    const val PORTRAIT_HEIGHT_FRACTION = 0.62f

    const val TARGET_LOGICAL_WIDTH_DP = 360f
    const val MIN_VIRTUAL_DISPLAY_DPI = 160
    const val MAX_VIRTUAL_DISPLAY_DPI = 640
    const val MIN_VIRTUAL_DISPLAY_PX = 160
    const val MAX_VIRTUAL_DISPLAY_LONG_EDGE_PX = 1600

    data class WindowBounds(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int
    )

    data class VirtualDisplaySpec(
        val widthPx: Int,
        val heightPx: Int,
        val densityDpi: Int
    )

    data class TouchPoint(
        val x: Float,
        val y: Float
    )

    data class BubblePosition(
        val x: Int,
        val y: Int
    )

    fun dpToPx(dp: Float, density: Float): Int {
        val safeDensity = sanitizeDensity(density)
        val safeDp = if (dp.isFinite()) dp else 0f
        return (safeDp * safeDensity + 0.5f).toInt().coerceAtLeast(0)
    }

    fun headerHeightPx(density: Float): Int =
        dpToPx(HEADER_HEIGHT_DP, density).coerceAtLeast(1)

    fun bubbleSizePx(density: Float): Int =
        dpToPx(BUBBLE_SIZE_DP, density).coerceAtLeast(1)

    fun edgeMarginPx(density: Float): Int =
        dpToPx(EDGE_MARGIN_DP, density).coerceAtLeast(0)

    /**
     * Computes initial window size and ergonomic position for both landscape and portrait screens.
     *
     * - Landscape: crisp vertical phone card (~82% height, portrait-proportioned width up to ~38%
     *   screen width) placed cleanly on the right-center side so the game remains playable on the left.
     * - Portrait: centered upper-middle card (~78% width, ~62% height).
     */
    fun computeInitialWindowBounds(
        screenWidthPx: Int,
        screenHeightPx: Int,
        density: Float,
        topInsetPx: Int = 0
    ): WindowBounds {
        val safeW = screenWidthPx.coerceAtLeast(1)
        val safeH = screenHeightPx.coerceAtLeast(1)
        val safeDensity = sanitizeDensity(density)
        val margin = edgeMarginPx(safeDensity)
        val headerH = headerHeightPx(safeDensity)
        val safeTop = topInsetPx.coerceIn(0, (safeH - headerH).coerceAtLeast(0))

        val maxW = (safeW * MAX_SCREEN_WIDTH_FRACTION).roundToInt().coerceAtLeast(1)
        val maxH = (safeH * MAX_SCREEN_HEIGHT_FRACTION).roundToInt().coerceAtLeast(1)
        val minW = dpToPx(MIN_WINDOW_WIDTH_DP, safeDensity).coerceIn(1, maxW)
        val minH = dpToPx(MIN_WINDOW_HEIGHT_DP, safeDensity).coerceIn(1, maxH)

        val isLandscape = safeW > safeH
        val targetWidth: Int
        val targetHeight: Int
        val rawX: Int
        val rawY: Int

        if (isLandscape) {
            targetHeight = (safeH * LANDSCAPE_HEIGHT_FRACTION).roundToInt().coerceIn(minH, maxH)
            val widthByScreen = (safeW * LANDSCAPE_WIDTH_FRACTION).roundToInt()
            val widthByPortraitAspect = (targetHeight * LANDSCAPE_MAX_ASPECT_WIDTH_RATIO).roundToInt()
            targetWidth = minOf(widthByScreen, widthByPortraitAspect).coerceIn(minW, maxW)

            // Right-of-center placement keeps the center & left controls of the game unobstructed.
            val availableX = (safeW - targetWidth).coerceAtLeast(0)
            rawX = (availableX - margin).coerceAtLeast((availableX * 0.78f).roundToInt())
            rawY = ((safeH - targetHeight) / 2).coerceAtLeast(safeTop)
        } else {
            targetWidth = (safeW * PORTRAIT_WIDTH_FRACTION).roundToInt().coerceIn(minW, maxW)
            targetHeight = (safeH * PORTRAIT_HEIGHT_FRACTION).roundToInt().coerceIn(minH, maxH)

            rawX = (safeW - targetWidth) / 2
            rawY = ((safeH - targetHeight) * 0.42f).roundToInt().coerceAtLeast(safeTop)
        }

        val (clampedX, clampedY) = clampDragPosition(
            x = rawX,
            y = rawY,
            windowWidthPx = targetWidth,
            headerHeightPx = headerH,
            screenWidthPx = safeW,
            screenHeightPx = safeH,
            topInsetPx = safeTop
        )

        return WindowBounds(
            x = clampedX,
            y = clampedY,
            width = targetWidth,
            height = targetHeight
        )
    }

    /**
     * Clamps drag coordinates so the entire header bar (icon + Back/Minimize/Expand/Close buttons)
     * remains strictly on-screen and reachable at all times.
     */
    fun clampDragPosition(
        x: Int,
        y: Int,
        windowWidthPx: Int,
        headerHeightPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        topInsetPx: Int = 0
    ): Pair<Int, Int> {
        val safeScreenW = screenWidthPx.coerceAtLeast(1)
        val safeScreenH = screenHeightPx.coerceAtLeast(1)
        val safeWinW = windowWidthPx.coerceAtLeast(1)
        val safeHeaderH = headerHeightPx.coerceIn(1, safeScreenH)

        val minX = 0
        val maxX = (safeScreenW - safeWinW).coerceAtLeast(0)
        val minY = topInsetPx.coerceIn(0, (safeScreenH - safeHeaderH).coerceAtLeast(0))
        val maxY = (safeScreenH - safeHeaderH).coerceAtLeast(minY)

        return x.coerceIn(minX, maxX) to y.coerceIn(minY, maxY)
    }

    /**
     * Clamps a corner-resize operation to safe min (`220dp x 320dp`) and max (`85%` screen) bounds,
     * and re-clamps `(x, y)` so the window header stays completely reachable on screen.
     */
    fun clampResizeBounds(
        currentX: Int,
        currentY: Int,
        proposedWidthPx: Int,
        proposedHeightPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        density: Float,
        topInsetPx: Int = 0
    ): WindowBounds {
        val safeW = screenWidthPx.coerceAtLeast(1)
        val safeH = screenHeightPx.coerceAtLeast(1)
        val safeDensity = sanitizeDensity(density)
        val headerH = headerHeightPx(safeDensity)

        val maxW = (safeW * MAX_SCREEN_WIDTH_FRACTION).roundToInt().coerceAtLeast(1)
        val maxH = (safeH * MAX_SCREEN_HEIGHT_FRACTION).roundToInt().coerceAtLeast(1)
        val minW = dpToPx(MIN_WINDOW_WIDTH_DP, safeDensity).coerceIn(1, maxW)
        val minH = dpToPx(MIN_WINDOW_HEIGHT_DP, safeDensity).coerceIn(1, maxH)

        val clampedW = proposedWidthPx.coerceIn(minW, maxW)
        val clampedH = proposedHeightPx.coerceIn(minH, maxH)
        val (clampedX, clampedY) = clampDragPosition(
            x = currentX,
            y = currentY,
            windowWidthPx = clampedW,
            headerHeightPx = headerH,
            screenWidthPx = safeW,
            screenHeightPx = safeH,
            topInsetPx = topInsetPx
        )

        return WindowBounds(
            x = clampedX,
            y = clampedY,
            width = clampedW,
            height = clampedH
        )
    }

    /**
     * Re-fits an existing window after screen rotation / configuration change while preserving
     * relative screen placement as cleanly as possible.
     */
    fun adaptBoundsForScreenChange(
        previous: WindowBounds,
        oldScreenWidthPx: Int,
        oldScreenHeightPx: Int,
        newScreenWidthPx: Int,
        newScreenHeightPx: Int,
        density: Float,
        topInsetPx: Int = 0
    ): WindowBounds {
        val oldIsLandscape = oldScreenWidthPx > oldScreenHeightPx
        val newIsLandscape = newScreenWidthPx > newScreenHeightPx
        if (oldIsLandscape != newIsLandscape) {
            return computeInitialWindowBounds(newScreenWidthPx, newScreenHeightPx, density, topInsetPx)
        }
        return clampResizeBounds(
            currentX = previous.x,
            currentY = previous.y,
            proposedWidthPx = previous.width,
            proposedHeightPx = previous.height,
            screenWidthPx = newScreenWidthPx,
            screenHeightPx = newScreenHeightPx,
            density = density,
            topInsetPx = topInsetPx
        )
    }

    /**
     * Computes crisp 1:1 physical pixel dimensions (even-aligned, bounded) and a readable logical
     * DPI for the VirtualDisplay so apps lay out cleanly (~360dp phone width) without blurry scaling.
     */
    fun computeVirtualDisplaySpec(
        contentWidthPx: Int,
        contentHeightPx: Int,
        deviceDensityDpi: Int
    ): VirtualDisplaySpec {
        val rawW = contentWidthPx.coerceAtLeast(MIN_VIRTUAL_DISPLAY_PX)
        val rawH = contentHeightPx.coerceAtLeast(MIN_VIRTUAL_DISPLAY_PX)

        val longEdge = maxOf(rawW, rawH)
        val scale = if (longEdge > MAX_VIRTUAL_DISPLAY_LONG_EDGE_PX) {
            MAX_VIRTUAL_DISPLAY_LONG_EDGE_PX.toFloat() / longEdge.toFloat()
        } else {
            1f
        }

        val scaledW = alignEven((rawW * scale).roundToInt().coerceAtLeast(MIN_VIRTUAL_DISPLAY_PX))
        val scaledH = alignEven((rawH * scale).roundToInt().coerceAtLeast(MIN_VIRTUAL_DISPLAY_PX))

        val maxDpi = deviceDensityDpi.coerceIn(MIN_VIRTUAL_DISPLAY_DPI, MAX_VIRTUAL_DISPLAY_DPI)
        val idealDpiForReadablePhoneWidth = ((scaledW * 160f) / TARGET_LOGICAL_WIDTH_DP).roundToInt()
        val crispDpi = idealDpiForReadablePhoneWidth.coerceIn(MIN_VIRTUAL_DISPLAY_DPI, maxDpi)

        return VirtualDisplaySpec(
            widthPx = scaledW,
            heightPx = scaledH,
            densityDpi = crispDpi
        )
    }

    /**
     * Maps view-local touch coordinates `(viewX, viewY)` inside the TextureView accurately to
     * clamped VirtualDisplay coordinates `(vdX, vdY)` in `[0, vdWidth - 1] x [0, vdHeight - 1]`.
     */
    fun mapViewTouchToVirtualDisplay(
        viewX: Float,
        viewY: Float,
        viewWidthPx: Int,
        viewHeightPx: Int,
        vdWidthPx: Int,
        vdHeightPx: Int
    ): TouchPoint {
        if (viewWidthPx <= 0 || viewHeightPx <= 0 || vdWidthPx <= 0 || vdHeightPx <= 0) {
            return TouchPoint(0f, 0f)
        }
        val safeX = if (viewX.isFinite()) viewX else 0f
        val safeY = if (viewY.isFinite()) viewY else 0f

        val normX = (safeX / viewWidthPx.toFloat()).coerceIn(0f, 1f)
        val normY = (safeY / viewHeightPx.toFloat()).coerceIn(0f, 1f)

        val maxVdX = (vdWidthPx - 1).coerceAtLeast(0).toFloat()
        val maxVdY = (vdHeightPx - 1).coerceAtLeast(0).toFloat()

        return TouchPoint(
            x = (normX * maxVdX).coerceIn(0f, maxVdX),
            y = (normY * maxVdY).coerceIn(0f, maxVdY)
        )
    }

    /**
     * Clamps the minimized 52dp circular Floating Bubble strictly inside the visible screen area.
     */
    fun clampBubblePosition(
        x: Int,
        y: Int,
        bubbleSizePx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        edgeMarginPx: Int,
        topInsetPx: Int = 0
    ): BubblePosition {
        val safeW = screenWidthPx.coerceAtLeast(1)
        val safeH = screenHeightPx.coerceAtLeast(1)
        val safeBubble = bubbleSizePx.coerceIn(1, minOf(safeW, safeH))
        val safeMargin = edgeMarginPx.coerceIn(0, ((minOf(safeW, safeH) - safeBubble) / 2).coerceAtLeast(0))

        val minX = safeMargin
        val maxX = (safeW - safeBubble - safeMargin).coerceAtLeast(minX)
        val minY = maxOf(safeMargin, topInsetPx).coerceAtMost((safeH - safeBubble).coerceAtLeast(0))
        val maxY = (safeH - safeBubble - safeMargin).coerceAtLeast(minY)

        return BubblePosition(
            x = x.coerceIn(minX, maxX),
            y = y.coerceIn(minY, maxY)
        )
    }

    /**
     * Snaps the minimized Floating Bubble to the nearest left or right screen edge.
     */
    fun snapBubbleToEdge(
        x: Int,
        y: Int,
        bubbleSizePx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        edgeMarginPx: Int,
        topInsetPx: Int = 0
    ): BubblePosition {
        val clamped = clampBubblePosition(x, y, bubbleSizePx, screenWidthPx, screenHeightPx, edgeMarginPx, topInsetPx)
        val centerX = clamped.x + bubbleSizePx / 2
        val leftX = edgeMarginPx.coerceAtLeast(0)
        val rightX = (screenWidthPx - bubbleSizePx - edgeMarginPx).coerceAtLeast(leftX)
        val snappedX = if (abs(centerX - leftX) <= abs(centerX - rightX)) leftX else rightX
        return clampBubblePosition(snappedX, clamped.y, bubbleSizePx, screenWidthPx, screenHeightPx, edgeMarginPx, topInsetPx)
    }

    private fun sanitizeDensity(density: Float): Float =
        if (density.isFinite() && density > 0f) density.coerceIn(0.5f, 6.0f) else 2.5f

    private fun alignEven(value: Int): Int = (value and 1.inv()).coerceAtLeast(2)
}
