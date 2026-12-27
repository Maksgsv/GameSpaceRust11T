package com.agate.gamebooster.mapping

import android.view.WindowManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun triggerSizeAndOpacityConstantsAndClampingSupport28To180Dp() {
        assertEquals(28f, MappingNodeConfig.MIN_TRIGGER_SIZE_DP, 0.0001f)
        assertEquals(180f, MappingNodeConfig.MAX_TRIGGER_SIZE_DP, 0.0001f)
        assertEquals(52f, MappingNodeConfig.DEFAULT_TRIGGER_SIZE_DP, 0.0001f)

        assertEquals(28f, MappingNodeConfig.clampTriggerSizeDp(28f), 0.0001f)
        assertEquals(52f, MappingNodeConfig.clampTriggerSizeDp(52f), 0.0001f)
        assertEquals(180f, MappingNodeConfig.clampTriggerSizeDp(180f), 0.0001f)
        assertEquals(28f, MappingNodeConfig.clampTriggerSizeDp(10f), 0.0001f)
        assertEquals(180f, MappingNodeConfig.clampTriggerSizeDp(240f), 0.0001f)
        assertEquals(52f, MappingNodeConfig.clampTriggerSizeDp(Float.NaN), 0.0001f)
        assertEquals(52f, MappingNodeConfig.clampTriggerSizeDp(Float.POSITIVE_INFINITY), 0.0001f)

        assertEquals(0.18f, MappingNodeConfig.clampTriggerOpacity(0.0f), 0.0001f)
        assertEquals(0.58f, MappingNodeConfig.clampTriggerOpacity(Float.NaN), 0.0001f)
        assertEquals(1.0f, MappingNodeConfig.clampTriggerOpacity(1.5f), 0.0001f)

        val largeNode = MappingNodeConfig(id = "big", label = "K1", triggerSizeDp = 180f, triggerOpacity = 0.85f)
        val roundTrippedLarge = MappingNodeConfig.fromJson(largeNode.toJson())
        assertEquals(180f, roundTrippedLarge.triggerSizeDp, 0.0001f)
        assertEquals(0.85f, roundTrippedLarge.triggerOpacity, 0.0001f)

        val smallNode = MappingNodeConfig(id = "tiny", label = "K2", triggerSizeDp = 28f, triggerOpacity = 0.18f)
        val roundTrippedSmall = MappingNodeConfig.fromJson(smallNode.toJson())
        assertEquals(28f, roundTrippedSmall.triggerSizeDp, 0.0001f)
        assertEquals(0.18f, roundTrippedSmall.triggerOpacity, 0.0001f)

        val clampedFromOutOfRangeJson = MappingNodeConfig.fromJson(
            JSONObject().put("triggerSizeDp", 300.0).put("triggerOpacity", 0.01)
        )
        assertEquals(180f, clampedFromOutOfRangeJson.triggerSizeDp, 0.0001f)
        assertEquals(0.18f, clampedFromOutOfRangeJson.triggerOpacity, 0.0001f)
    }

    @Test
    fun proportionalTriggerLabelBadgeAndStrokeScaleSmoothlyAcross28To180Dp() {
        assertEquals(9.0f, TouchOverlayManager.computeTriggerLabelTextSp(28f), 0.01f)
        assertEquals(13.0f, TouchOverlayManager.computeTriggerLabelTextSp(52f), 0.01f)
        assertEquals(25.0f, TouchOverlayManager.computeTriggerLabelTextSp(120f), 0.01f)
        assertEquals(32.0f, TouchOverlayManager.computeTriggerLabelTextSp(180f), 0.01f)

        assertEquals(7.0f, TouchOverlayManager.computeTriggerBadgeTextSp(28f), 0.01f)
        assertEquals(8.5f, TouchOverlayManager.computeTriggerBadgeTextSp(52f), 0.01f)
        assertEquals(12.5f, TouchOverlayManager.computeTriggerBadgeTextSp(120f), 0.01f)
        assertEquals(14.0f, TouchOverlayManager.computeTriggerBadgeTextSp(180f), 0.01f)

        assertEquals(1.2f, TouchOverlayManager.computeTriggerStrokeWidthDp(28f, emphasized = false), 0.01f)
        assertEquals(1.8f, TouchOverlayManager.computeTriggerStrokeWidthDp(28f, emphasized = true), 0.01f)
        assertEquals(3.2f, TouchOverlayManager.computeTriggerStrokeWidthDp(180f, emphasized = false), 0.01f)
        assertEquals(4.4f, TouchOverlayManager.computeTriggerStrokeWidthDp(180f, emphasized = true), 0.01f)

        // Clamping & non-finite safety
        assertEquals(
            TouchOverlayManager.computeTriggerLabelTextSp(28f),
            TouchOverlayManager.computeTriggerLabelTextSp(4f),
            0.001f
        )
        assertEquals(
            TouchOverlayManager.computeTriggerLabelTextSp(180f),
            TouchOverlayManager.computeTriggerLabelTextSp(300f),
            0.001f
        )
        assertEquals(
            TouchOverlayManager.computeTriggerLabelTextSp(52f),
            TouchOverlayManager.computeTriggerLabelTextSp(Float.NaN),
            0.001f
        )
        assertEquals(
            TouchOverlayManager.computeTriggerBadgeTextSp(52f),
            TouchOverlayManager.computeTriggerBadgeTextSp(Float.NEGATIVE_INFINITY),
            0.001f
        )

        // Strictly monotonic scaling across the full 28..180dp range
        var prevLabel = TouchOverlayManager.computeTriggerLabelTextSp(28f)
        var prevBadge = TouchOverlayManager.computeTriggerBadgeTextSp(28f)
        var prevStroke = TouchOverlayManager.computeTriggerStrokeWidthDp(28f, emphasized = false)
        var prevEmph = TouchOverlayManager.computeTriggerStrokeWidthDp(28f, emphasized = true)
        assertTrue(prevEmph > prevStroke)
        for (dp in 32..180 step 4) {
            val f = dp.toFloat()
            val lbl = TouchOverlayManager.computeTriggerLabelTextSp(f)
            val bdg = TouchOverlayManager.computeTriggerBadgeTextSp(f)
            val stk = TouchOverlayManager.computeTriggerStrokeWidthDp(f, emphasized = false)
            val emp = TouchOverlayManager.computeTriggerStrokeWidthDp(f, emphasized = true)
            assertTrue("label sp should grow at ${dp}dp", lbl > prevLabel)
            assertTrue("badge sp should grow at ${dp}dp", bdg > prevBadge)
            assertTrue("normal stroke should grow at ${dp}dp", stk > prevStroke)
            assertTrue("emphasized stroke should grow at ${dp}dp", emp > prevEmph)
            assertTrue("emphasized stroke should exceed normal at ${dp}dp", emp > stk)
            prevLabel = lbl
            prevBadge = bdg
            prevStroke = stk
            prevEmph = emp
        }
    }

    @Test
    fun seekBarAppearanceConversionsAndInPlaceUpdateDetection() {
        assertEquals(152, MappingEditorUi.TRIGGER_SIZE_SEEK_MAX)
        assertEquals(82, MappingEditorUi.TRIGGER_OPACITY_SEEK_MAX)

        assertEquals(0, MappingEditorUi.triggerSizeDpToSeekProgress(28f))
        assertEquals(24, MappingEditorUi.triggerSizeDpToSeekProgress(52f))
        assertEquals(152, MappingEditorUi.triggerSizeDpToSeekProgress(180f))
        assertEquals(0, MappingEditorUi.triggerSizeDpToSeekProgress(5f))
        assertEquals(152, MappingEditorUi.triggerSizeDpToSeekProgress(250f))

        assertEquals(28f, MappingEditorUi.seekProgressToTriggerSizeDp(0), 0.0001f)
        assertEquals(52f, MappingEditorUi.seekProgressToTriggerSizeDp(24), 0.0001f)
        assertEquals(180f, MappingEditorUi.seekProgressToTriggerSizeDp(152), 0.0001f)
        assertEquals(28f, MappingEditorUi.seekProgressToTriggerSizeDp(-10), 0.0001f)
        assertEquals(180f, MappingEditorUi.seekProgressToTriggerSizeDp(999), 0.0001f)

        assertEquals(18, MappingEditorUi.triggerOpacityToPercent(0.18f))
        assertEquals(58, MappingEditorUi.triggerOpacityToPercent(0.58f))
        assertEquals(100, MappingEditorUi.triggerOpacityToPercent(1.0f))
        assertEquals(0.18f, MappingEditorUi.triggerOpacityPercentToFloat(0), 0.0001f)
        assertEquals(0.58f, MappingEditorUi.triggerOpacityPercentToFloat(58), 0.0001f)
        assertEquals(1.0f, MappingEditorUi.triggerOpacityPercentToFloat(150), 0.0001f)

        val base = MappingNodeConfig(id = "n1", label = "K1", triggerSizeDp = 52f, triggerOpacity = 0.58f)
        assertTrue(TouchOverlayManager.isAppearanceOnlyChange(base, base.copy(triggerSizeDp = 160f)))
        assertTrue(TouchOverlayManager.isAppearanceOnlyChange(base, base.copy(triggerOpacity = 0.90f)))
        assertTrue(
            TouchOverlayManager.isAppearanceOnlyChange(base, base.copy(triggerSizeDp = 120f, triggerOpacity = 0.35f))
        )
        assertFalse(TouchOverlayManager.isAppearanceOnlyChange(base, base.copy(rapidFireIntervalMs = 40L)))
        assertFalse(TouchOverlayManager.isAppearanceOnlyChange(base, base.copy(swipeDurationMs = 300L)))
        assertFalse(TouchOverlayManager.isAppearanceOnlyChange(base, base.copy(triggerX = 0.7f)))
        assertFalse(TouchOverlayManager.isAppearanceOnlyChange(base, base.copy(label = "K2")))
    }

    @Test
    fun clampTriggerTopLeftPxHandlesLarge180DpBubblesWithoutClipping() {
        val largeSizePx = 495 // 180dp on 2.75x display (Xiaomi 11T)
        assertEquals(953, TouchOverlayManager.clampTriggerTopLeftPx(0.5f, 2400, largeSizePx, 0.22f))
        assertEquals(0, TouchOverlayManager.clampTriggerTopLeftPx(0.0f, 1080, largeSizePx, 0.22f))
        assertEquals(585, TouchOverlayManager.clampTriggerTopLeftPx(1.0f, 1080, largeSizePx, 0.22f))
        assertEquals(0, TouchOverlayManager.clampTriggerTopLeftPx(0.5f, 300, largeSizePx, 0.22f))
    }
}
