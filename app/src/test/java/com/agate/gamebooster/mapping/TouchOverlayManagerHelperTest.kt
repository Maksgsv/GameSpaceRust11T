package com.agate.gamebooster.mapping

import android.view.WindowManager
import org.junit.Assert.assertEquals
import org.junit.Test

class TouchOverlayManagerHelperTest {

    @Test
    fun resolveOverlayWindowTypeUsesApplicationOverlay() {
        assertEquals(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            TouchOverlayManager.resolveOverlayWindowType()
        )
    }

    @Test
    fun safeNormToPxAndCoordPxGuardBoundsAndNonFiniteValues() {
        assertEquals(1200, TouchOverlayManager.safeNormToPx(0.5f, 2400))
        assertEquals(2400, TouchOverlayManager.safeNormToPx(1.0f, 2400))
        assertEquals(0, TouchOverlayManager.safeNormToPx(-0.5f, 2400))
        assertEquals(528, TouchOverlayManager.safeNormToPx(Float.NaN, 2400, fallbackNorm = 0.22f))
        assertEquals(0, TouchOverlayManager.safeNormToPx(0.5f, 0))
        assertEquals(0, TouchOverlayManager.safeNormToPx(0.5f, -50))

        assertEquals(1200, TouchOverlayManager.safeNormToCoordPx(0.5f, 2400))
        assertEquals(2399, TouchOverlayManager.safeNormToCoordPx(1.0f, 2400))
        assertEquals(0, TouchOverlayManager.safeNormToCoordPx(0.0f, 2400))
        assertEquals(0, TouchOverlayManager.safeNormToCoordPx(Float.NaN, 2400, fallbackNorm = 0f))
        assertEquals(0, TouchOverlayManager.safeNormToCoordPx(0.5f, 1))
        assertEquals(0, TouchOverlayManager.safeNormToCoordPx(0.5f, 0))
    }

    @Test
    fun screenNormToProfileCoordPxConvertsIntoProfileBoundsSpace() {
        // Landscape profile (2400x1080) edited regardless of current screen orientation.
        val profileBounds = 2400 to 1080
        assertEquals(1200 to 540, TouchOverlayManager.screenNormToProfileCoordPx(0.5f, 0.5f, profileBounds))
        assertEquals(1440 to 486, TouchOverlayManager.screenNormToProfileCoordPx(0.6f, 0.45f, profileBounds))
        assertEquals(2399 to 1079, TouchOverlayManager.screenNormToProfileCoordPx(1.0f, 1.0f, profileBounds))
        assertEquals(0 to 0, TouchOverlayManager.screenNormToProfileCoordPx(-0.2f, -0.1f, profileBounds))
    }

    @Test
    fun computeNextNodeCounterAvoidsDuplicateLabelsAfterDeleteAndReload() {
        assertEquals(1, TouchOverlayManager.computeNextNodeCounter(emptyList()))
        assertEquals(
            3,
            TouchOverlayManager.computeNextNodeCounter(listOf(MappingNodeConfig(label = "K2")))
        )
        assertEquals(
            6,
            TouchOverlayManager.computeNextNodeCounter(
                listOf(MappingNodeConfig(label = "K1"), MappingNodeConfig(label = "K5"))
            )
        )
        assertEquals(
            2,
            TouchOverlayManager.computeNextNodeCounter(listOf(MappingNodeConfig(label = "Fire")))
        )
    }

    @Test
    fun previewTargetSuffixMatchesEditLabels() {
        assertEquals("S", TouchOverlayManager.previewTargetSuffix(ActionMode.SWIPE, 0))
        assertEquals("E", TouchOverlayManager.previewTargetSuffix(ActionMode.SWIPE, 1))
        assertEquals("1", TouchOverlayManager.previewTargetSuffix(ActionMode.ORDER, 0))
        assertEquals("3", TouchOverlayManager.previewTargetSuffix(ActionMode.ORDER, 2))
        assertEquals("T", TouchOverlayManager.previewTargetSuffix(ActionMode.TOUCH_REMAP, 0))
        assertEquals("T", TouchOverlayManager.previewTargetSuffix(ActionMode.MULTIPLY, 0))
    }

    @Test
    fun mappingEditorUiSanitizesLoopCountAndClampsCoordinates() {
        assertEquals(-1, MappingEditorUi.sanitizeLoopCount(null))
        assertEquals(-1, MappingEditorUi.sanitizeLoopCount(""))
        assertEquals(-1, MappingEditorUi.sanitizeLoopCount("abc"))
        assertEquals(-1, MappingEditorUi.sanitizeLoopCount("-1"))
        assertEquals(-2, MappingEditorUi.sanitizeLoopCount("-2"))
        assertEquals(-2, MappingEditorUi.sanitizeLoopCount("-99"))
        assertEquals(1, MappingEditorUi.sanitizeLoopCount("0"))
        assertEquals(25, MappingEditorUi.sanitizeLoopCount(" 25 "))
        assertEquals(MacroScriptParser.MAX_LOOP_COUNT, MappingEditorUi.sanitizeLoopCount("99999"))

        assertEquals(0, MappingEditorUi.clampCoordPx(-20, 2400))
        assertEquals(2399, MappingEditorUi.clampCoordPx(2500, 2400))
        assertEquals(0, MappingEditorUi.clampCoordPx(10, 0))

        assertEquals(2399, MappingEditorUi.offsetCoordPx(2300, 160, 2400))
        assertEquals(2399, MappingEditorUi.offsetCoordPx(2300, 200, 2400))
        assertEquals(0, MappingEditorUi.offsetCoordPx(50, -120, 1080))
        assertEquals(2399, MappingEditorUi.offsetCoordPx(Int.MAX_VALUE, 200, 2400))
    }

    @Test
    fun screenNormToProfileCoordPxAndNodeCounterHandleEdgeInputs() {
        assertEquals(
            1200 to 540,
            TouchOverlayManager.screenNormToProfileCoordPx(Float.NaN, Float.POSITIVE_INFINITY, 2400 to 1080)
        )
        assertEquals(0 to 0, TouchOverlayManager.screenNormToProfileCoordPx(0.5f, 0.5f, 0 to 1))
        assertEquals(
            13,
            TouchOverlayManager.computeNextNodeCounter(
                listOf(
                    MappingNodeConfig(label = "K"),
                    MappingNodeConfig(label = "K-1"),
                    MappingNodeConfig(label = " K12 ")
                )
            )
        )
    }
}
