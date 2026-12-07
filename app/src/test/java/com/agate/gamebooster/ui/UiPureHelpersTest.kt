package com.agate.gamebooster.ui

import com.agate.gamebooster.ui.components.computeCappedIconDimensions
import com.agate.gamebooster.ui.components.snapToRange
import com.agate.gamebooster.ui.screens.sidebar.computeSliderValue
import com.agate.gamebooster.ui.theme.ColorPaletteMode
import com.agate.gamebooster.ui.theme.ThemeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPureHelpersTest {

    @Test
    fun computeCappedIconDimensionsPreservesSmallAndScalesLargeIcons() {
        assertEquals(64 to 64, computeCappedIconDimensions(64, 64, maxPx = 128))
        assertEquals(128 to 128, computeCappedIconDimensions(128, 128, maxPx = 128))
        assertEquals(128 to 64, computeCappedIconDimensions(512, 256, maxPx = 128))
        assertEquals(64 to 128, computeCappedIconDimensions(256, 512, maxPx = 128))
        // Non-positive intrinsic dimensions default to cap
        assertEquals(128 to 128, computeCappedIconDimensions(-1, 0, maxPx = 128))
        // Degenerate aspect ratio never yields 0
        assertEquals(128 to 1, computeCappedIconDimensions(10000, 1, maxPx = 128))
        // Non-positive maxPx clamps to 1
        assertEquals(1 to 1, computeCappedIconDimensions(200, 200, maxPx = 0))
    }

    @Test
    fun snapToRangeHandlesBoundariesRoundingAndNonFiniteInput() {
        val touchRange = 1..5
        assertEquals(1, snapToRange(0f, touchRange))
        assertEquals(1, snapToRange(-0.5f, touchRange))
        assertEquals(3, snapToRange(0.5f, touchRange))
        assertEquals(4, snapToRange(0.74f, touchRange))
        assertEquals(5, snapToRange(1f, touchRange))
        assertEquals(5, snapToRange(2.5f, touchRange))
        assertEquals(1, snapToRange(Float.NaN, touchRange))
        assertEquals(1, snapToRange(Float.POSITIVE_INFINITY, touchRange))
        assertEquals(1, snapToRange(Float.NEGATIVE_INFINITY, touchRange))

        val edgeRange = 0..3
        assertEquals(0, snapToRange(0.1f, edgeRange))
        assertEquals(2, snapToRange(0.67f, edgeRange))
        assertEquals(3, snapToRange(0.95f, edgeRange))
    }

    @Test
    fun computeSliderValueInterpolatesClampsAndGuardsInvalidInputs() {
        val brightnessRange = 0.05f..1.0f
        assertEquals(0.05f, computeSliderValue(0f, 200f, brightnessRange), 0.0001f)
        assertEquals(1.0f, computeSliderValue(200f, 200f, brightnessRange), 0.0001f)
        assertEquals(0.525f, computeSliderValue(100f, 200f, brightnessRange), 0.0001f)
        assertEquals(0.05f, computeSliderValue(-50f, 200f, brightnessRange), 0.0001f)
        assertEquals(1.0f, computeSliderValue(300f, 200f, brightnessRange), 0.0001f)
        assertEquals(0.05f, computeSliderValue(50f, 0f, brightnessRange), 0.0001f)
        assertEquals(0.05f, computeSliderValue(Float.NaN, 200f, brightnessRange), 0.0001f)
        assertEquals(0.05f, computeSliderValue(50f, Float.POSITIVE_INFINITY, brightnessRange), 0.0001f)
    }

    @Test
    fun themeManagerParsesValidModesAndFallsBackOnInvalidOrUnsupportedSystem() {
        assertFalse(ThemeManager.isDynamicColorSupported(sdkInt = 29))
        assertFalse(ThemeManager.isDynamicColorSupported(sdkInt = 30))
        assertTrue(ThemeManager.isDynamicColorSupported(sdkInt = 31))
        assertTrue(ThemeManager.isDynamicColorSupported(sdkInt = 34))

        assertEquals(ColorPaletteMode.CYAN, ThemeManager.parseColorPaletteMode("CYAN", sdkInt = 30))
        assertEquals(ColorPaletteMode.AMBER, ThemeManager.parseColorPaletteMode(" AMBER ", sdkInt = 34))
        assertEquals(ColorPaletteMode.SYSTEM, ThemeManager.parseColorPaletteMode("SYSTEM", sdkInt = 31))
        assertEquals(ColorPaletteMode.EMERALD, ThemeManager.parseColorPaletteMode("SYSTEM", sdkInt = 30))

        // Invalid / null / blank / wrong-case strings safely fall back to EMERALD
        assertEquals(ColorPaletteMode.EMERALD, ThemeManager.parseColorPaletteMode(null, sdkInt = 34))
        assertEquals(ColorPaletteMode.EMERALD, ThemeManager.parseColorPaletteMode("", sdkInt = 34))
        assertEquals(ColorPaletteMode.EMERALD, ThemeManager.parseColorPaletteMode("   ", sdkInt = 34))
        assertEquals(ColorPaletteMode.EMERALD, ThemeManager.parseColorPaletteMode("NEON_INVALID", sdkInt = 34))
        assertEquals(ColorPaletteMode.EMERALD, ThemeManager.parseColorPaletteMode("emerald", sdkInt = 34))
    }
}
