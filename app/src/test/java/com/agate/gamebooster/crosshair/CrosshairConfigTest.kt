package com.agate.gamebooster.crosshair

import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrosshairConfigTest {

    @Test
    fun defaultConfigMatchesSharedJsonContract() {
        val defaults = CrosshairConfig.defaultConfig()
        assertFalse(defaults.enabled)
        assertEquals(CrosshairStyle.CIRCLE_CROSS, defaults.style)
        assertEquals(0xFF00FF88.toInt(), defaults.colorArgb)
        assertEquals(22f, defaults.sizeDp, 0.0001f)
        assertEquals(2f, defaults.thicknessDp, 0.0001f)
        assertEquals(0.90f, defaults.opacity, 0.0001f)
        assertEquals(0f, defaults.offsetXDp, 0.0001f)
        assertEquals(0f, defaults.offsetYDp, 0.0001f)
    }

    @Test
    fun jsonRoundTripPreservesAllFieldsAndExactKeys() {
        for (style in CrosshairStyle.entries) {
            val original = CrosshairConfig(
                enabled = true,
                style = style,
                colorArgb = 0xFF00E5FF.toInt(),
                sizeDp = 38.5f,
                thicknessDp = 3.5f,
                opacity = 0.72f,
                offsetXDp = -14.5f,
                offsetYDp = 26.25f
            )

            val json = original.toJson()
            assertEquals(true, json.getBoolean("enabled"))
            assertEquals(style.id, json.getString("style"))
            assertEquals(0xFF00E5FF.toInt(), json.getInt("colorArgb"))
            assertEquals(38.5, json.getDouble("sizeDp"), 0.001)
            assertEquals(3.5, json.getDouble("thicknessDp"), 0.001)
            assertEquals(0.72, json.getDouble("opacity"), 0.001)
            assertEquals(-14.5, json.getDouble("offsetXDp"), 0.001)
            assertEquals(26.25, json.getDouble("offsetYDp"), 0.001)

            val decoded = CrosshairConfig.fromJson(json)
            assertEquals(original, decoded)
            assertEquals(original, CrosshairConfig.fromJsonString(json.toString()))
        }
    }

    @Test
    fun fromJsonAcceptsUnsignedRustU32SignedI32AndHexColors() {
        // Unsigned u32 representation from Rust: 0xFF00FF88 == 4278255496
        val unsignedJson = JSONObject("""{"colorArgb": 4278255496}""")
        assertEquals(0xFF00FF88.toInt(), CrosshairConfig.fromJson(unsignedJson).colorArgb)

        // Signed 32-bit int representation from Kotlin: 0xFF00FF88.toInt() == -16711800
        val signedJson = JSONObject("""{"colorArgb": -16711800}""")
        assertEquals(0xFF00FF88.toInt(), CrosshairConfig.fromJson(signedJson).colorArgb)

        // Pure white unsigned u32: 0xFFFFFFFF == 4294967295
        val whiteUnsignedJson = JSONObject("""{"colorArgb": 4294967295}""")
        assertEquals(0xFFFFFFFF.toInt(), CrosshairConfig.fromJson(whiteUnsignedJson).colorArgb)

        // Hex string fallbacks
        val hexHashJson = JSONObject("""{"colorArgb": "#FF00E5FF"}""")
        assertEquals(0xFF00E5FF.toInt(), CrosshairConfig.fromJson(hexHashJson).colorArgb)

        val hexPrefixJson = JSONObject("""{"colorArgb": "0xFFFF3B30"}""")
        assertEquals(0xFFFF3B30.toInt(), CrosshairConfig.fromJson(hexPrefixJson).colorArgb)

        // Null / invalid color falls back to default neon green
        val invalidColorJson = JSONObject("""{"colorArgb": "not-a-color"}""")
        assertEquals(CrosshairConfig.DEFAULT_COLOR_ARGB, CrosshairConfig.fromJson(invalidColorJson).colorArgb)
        val nullColorJson = JSONObject("""{"colorArgb": null}""")
        assertEquals(CrosshairConfig.DEFAULT_COLOR_ARGB, CrosshairConfig.fromJson(nullColorJson).colorArgb)
    }

    @Test
    fun normalizedAndJsonClampOutOfRangeAndGuardNonFiniteValues() {
        val nonFinite = CrosshairConfig(
            enabled = true,
            style = CrosshairStyle.T_CROSS,
            sizeDp = Float.NaN,
            thicknessDp = Float.POSITIVE_INFINITY,
            opacity = Float.NEGATIVE_INFINITY,
            offsetXDp = Float.NaN,
            offsetYDp = -0.0f
        )

        val cleaned = nonFinite.normalized()
        assertEquals(CrosshairConfig.DEFAULT_SIZE_DP, cleaned.sizeDp, 0.0001f)
        assertEquals(CrosshairConfig.DEFAULT_THICKNESS_DP, cleaned.thicknessDp, 0.0001f)
        assertEquals(CrosshairConfig.DEFAULT_OPACITY, cleaned.opacity, 0.0001f)
        assertEquals(CrosshairConfig.DEFAULT_OFFSET_DP, cleaned.offsetXDp, 0.0001f)
        assertEquals(0, java.lang.Float.compare(0f, cleaned.offsetYDp))

        // toJson must never throw JSONException on NaN / Infinity
        val serialized = nonFinite.toJson()
        assertEquals(cleaned, CrosshairConfig.fromJson(serialized))

        val tooLow = CrosshairConfig(
            sizeDp = -10f,
            thicknessDp = 0f,
            opacity = -0.5f,
            offsetXDp = -999f,
            offsetYDp = -48.5f
        ).normalized()
        assertEquals(CrosshairConfig.MIN_SIZE_DP, tooLow.sizeDp, 0.0001f)
        assertEquals(CrosshairConfig.MIN_THICKNESS_DP, tooLow.thicknessDp, 0.0001f)
        assertEquals(CrosshairConfig.MIN_OPACITY, tooLow.opacity, 0.0001f)
        assertEquals(CrosshairConfig.MIN_OFFSET_DP, tooLow.offsetXDp, 0.0001f)
        assertEquals(CrosshairConfig.MIN_OFFSET_DP, tooLow.offsetYDp, 0.0001f)

        val tooHigh = CrosshairConfig(
            sizeDp = 500f,
            thicknessDp = 99f,
            opacity = 4.2f,
            offsetXDp = 100f,
            offsetYDp = 49f
        ).normalized()
        assertEquals(CrosshairConfig.MAX_SIZE_DP, tooHigh.sizeDp, 0.0001f)
        assertEquals(CrosshairConfig.MAX_THICKNESS_DP, tooHigh.thicknessDp, 0.0001f)
        assertEquals(CrosshairConfig.MAX_OPACITY, tooHigh.opacity, 0.0001f)
        assertEquals(CrosshairConfig.MAX_OFFSET_DP, tooHigh.offsetXDp, 0.0001f)
        assertEquals(CrosshairConfig.MAX_OFFSET_DP, tooHigh.offsetYDp, 0.0001f)

        // Centered helper resets offsets cleanly
        val recentered = tooHigh.centered()
        assertEquals(0f, recentered.offsetXDp, 0.0001f)
        assertEquals(0f, recentered.offsetYDp, 0.0001f)
        assertEquals(CrosshairConfig.MAX_SIZE_DP, recentered.sizeDp, 0.0001f)
    }

    @Test
    fun styleFallbackAndInvalidJsonReturnSafeDefaults() {
        assertEquals(CrosshairStyle.DOT, CrosshairStyle.fromId("dot"))
        assertEquals(CrosshairStyle.DOT, CrosshairStyle.fromId("  DOT "))
        assertEquals(CrosshairStyle.PLUS, CrosshairStyle.fromId("plus"))
        assertEquals(CrosshairStyle.CIRCLE_CROSS, CrosshairStyle.fromId("circle_cross"))
        assertEquals(CrosshairStyle.T_CROSS, CrosshairStyle.fromId("T_Cross"))
        assertEquals(CrosshairStyle.CIRCLE_CROSS, CrosshairStyle.fromId("laser_beam"))
        assertEquals(CrosshairStyle.CIRCLE_CROSS, CrosshairStyle.fromId(""))
        assertEquals(CrosshairStyle.CIRCLE_CROSS, CrosshairStyle.fromId(null))

        val unknownStyleJson = JSONObject("""{"enabled": true, "style": "sniper_scope"}""")
        val parsed = CrosshairConfig.fromJson(unknownStyleJson)
        assertTrue(parsed.enabled)
        assertEquals(CrosshairStyle.CIRCLE_CROSS, parsed.style)

        assertEquals(CrosshairConfig.defaultConfig(), CrosshairConfig.fromJson(null))
        assertEquals(CrosshairConfig.defaultConfig(), CrosshairConfig.fromJsonString(null))
        assertEquals(CrosshairConfig.defaultConfig(), CrosshairConfig.fromJsonString("   "))
        assertEquals(CrosshairConfig.defaultConfig(), CrosshairConfig.fromJsonString("{broken json"))
    }

    @Test
    fun colorPresetsHaveExpectedSixHighVisibilityColors() {
        val presets = CrosshairConfig.COLOR_PRESETS
        assertEquals(6, presets.size)

        val expected = listOf(
            "Green" to 0xFF00FF88.toInt(),
            "Cyan" to 0xFF00E5FF.toInt(),
            "Red" to 0xFFFF3B30.toInt(),
            "Yellow" to 0xFFFFD60A.toInt(),
            "White" to 0xFFFFFFFF.toInt(),
            "Magenta" to 0xFFFF2DF1.toInt()
        )
        assertEquals(expected, presets)

        val uniqueLabels = presets.map { it.first }.toSet()
        val uniqueColors = presets.map { it.second }.toSet()
        assertEquals(6, uniqueLabels.size)
        assertEquals(6, uniqueColors.size)

        for ((label, argb) in presets) {
            assertTrue("Preset label must not be blank", label.isNotBlank())
            assertEquals("Preset $label must be fully opaque", 0xFF, argb ushr 24)
        }
    }

    @Test
    fun geometryCalculationsPreserveVisualInvariantsAndFitOverlayBounds() {
        val densities = listOf(1.0f, 2.0f, 2.75f, 3.5f)
        val configs = listOf(
            CrosshairConfig.defaultConfig(),
            CrosshairConfig(style = CrosshairStyle.DOT, sizeDp = 8f, thicknessDp = 1f, opacity = 0.15f),
            CrosshairConfig(style = CrosshairStyle.PLUS, sizeDp = 8f, thicknessDp = 6f, opacity = 1.0f),
            CrosshairConfig(style = CrosshairStyle.CIRCLE_CROSS, sizeDp = 64f, thicknessDp = 1f, opacity = 0.50f),
            CrosshairConfig(style = CrosshairStyle.T_CROSS, sizeDp = 64f, thicknessDp = 6f, opacity = 0.90f)
        )

        for (density in densities) {
            for (cfg in configs) {
                val g = CrosshairGeometry.compute(cfg, density)
                val windowSizePx = CrosshairGeometry.computeOverlayWindowSizePx(cfg, density)

                // Even pixel window >= minimum, enclosing outer reach + round cap outline without clipping
                assertTrue(windowSizePx >= CrosshairGeometry.MIN_WINDOW_SIZE_PX)
                assertEquals(0, windowSizePx % 2)
                val maxHalfExtentPx = g.outerRadiusPx + g.outlineStrokePx * 0.5f
                assertTrue(
                    "Crosshair extent $maxHalfExtentPx must fit inside half window ${windowSizePx * 0.5f}",
                    maxHalfExtentPx < windowSizePx * 0.5f
                )

                // Contrast outline strictly thicker by 1.5dp than foreground
                assertEquals(
                    g.strokePx + CrosshairGeometry.OUTLINE_EXTRA_DP * density,
                    g.outlineStrokePx,
                    0.001f
                )
                assertEquals(
                    g.circleStrokePx + CrosshairGeometry.OUTLINE_EXTRA_DP * density,
                    g.circleOutlineStrokePx,
                    0.001f
                )

                // Arm, tick, dot, and center pin invariants hold at all extremes
                assertTrue(g.armInnerPx >= 0f)
                assertTrue(g.armOuterPx > g.armInnerPx)
                assertTrue(g.circleTickInnerPx >= 0f)
                assertTrue(g.circleTickOuterPx > g.circleTickInnerPx)
                assertTrue(g.circleRadiusPx > 0f && g.circleRadiusPx < g.outerRadiusPx)
                assertTrue(g.dotRadiusPx > 0f && g.dotOutlineRadiusPx > g.dotRadiusPx)
                assertTrue(g.centerPinRadiusPx > 0f && g.centerPinOutlineRadiusPx > g.centerPinRadiusPx)
            }
        }
    }

    @Test
    fun geometryColorOpacityDensityAndOffsetHelpersHandleEdgeCases() {
        // Non-finite or non-positive density falls back safely to 1f
        assertEquals(1f, CrosshairGeometry.sanitizeDensity(Float.NaN), 0.0001f)
        assertEquals(1f, CrosshairGeometry.sanitizeDensity(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(1f, CrosshairGeometry.sanitizeDensity(0f), 0.0001f)
        assertEquals(1f, CrosshairGeometry.sanitizeDensity(-3f), 0.0001f)
        assertEquals(2.75f, CrosshairGeometry.sanitizeDensity(2.75f), 0.0001f)

        // Foreground color preserves RGB and applies opacity even if input colorArgb had 0 alpha
        val rgbOnlyConfig = CrosshairConfig(colorArgb = 0x0000FF88, opacity = 1.0f)
        assertEquals(0xFF00FF88.toInt(), CrosshairGeometry.resolveForegroundColorArgb(rgbOnlyConfig))
        assertEquals(0xAA000000.toInt(), CrosshairGeometry.resolveOutlineColorArgb(rgbOnlyConfig))

        val halfOpacityConfig = CrosshairConfig(colorArgb = 0xFFFF3B30.toInt(), opacity = 0.5f)
        val fgAlpha = CrosshairGeometry.resolveForegroundColorArgb(halfOpacityConfig) ushr 24
        val outlineAlpha = CrosshairGeometry.resolveOutlineColorArgb(halfOpacityConfig) ushr 24
        assertEquals(128, fgAlpha)
        assertEquals(85, outlineAlpha)
        assertEquals(0xFF3B30, CrosshairGeometry.resolveForegroundColorArgb(halfOpacityConfig) and 0x00FFFFFF)
        assertEquals(0x000000, CrosshairGeometry.resolveOutlineColorArgb(halfOpacityConfig) and 0x00FFFFFF)

        // Offset conversion & clamping
        assertEquals(0, CrosshairGeometry.computeOffsetPx(0f, 2.75f))
        assertEquals(28, CrosshairGeometry.computeOffsetPx(10f, 2.75f))
        assertEquals(-28, CrosshairGeometry.computeOffsetPx(-10f, 2.75f))
        assertEquals(132, CrosshairGeometry.computeOffsetPx(120f, 2.75f)) // clamped to +48dp * 2.75
        assertEquals(-132, CrosshairGeometry.computeOffsetPx(-120f, 2.75f)) // clamped to -48dp * 2.75
        assertEquals(0, CrosshairGeometry.computeOffsetPx(Float.NaN, 2.75f))
    }

    @Test
    fun overlayWindowSpecGuaranteesZeroTouchInterferenceAndCutoutCentering() {
        val cfg = CrosshairConfig(
            enabled = true,
            style = CrosshairStyle.CIRCLE_CROSS,
            sizeDp = 22f,
            thicknessDp = 2f,
            opacity = 0.90f,
            offsetXDp = 12f,
            offsetYDp = -8f
        )

        val spec = CrosshairOverlayManager.computeOverlayWindowSpec(
            config = cfg,
            density = 2.75f,
            maxSafeTouchOpacity = 0.80f
        )

        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, spec.windowType)
        assertEquals(PixelFormat.TRANSLUCENT, spec.format)
        assertEquals(Gravity.CENTER, spec.gravity)
        assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES, spec.cutoutMode)

        // Verify every required non-touchable / hardware-accelerated flag is set
        val requiredFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        assertEquals(requiredFlags, spec.flags and requiredFlags)

        // Compact square window & accurate offsets
        val expectedWindowPx = CrosshairGeometry.computeOverlayWindowSizePx(cfg, 2.75f)
        assertEquals(expectedWindowPx, spec.widthPx)
        assertEquals(expectedWindowPx, spec.heightPx)
        assertEquals(33, spec.offsetXPx)
        assertEquals(-22, spec.offsetYPx)

        // Android 12+ untrusted-touch opacity ceiling respected
        assertEquals(0.80f, spec.alpha, 0.0001f)
        assertEquals(0.45f, CrosshairOverlayManager.resolveWindowAlpha(0.45f, 0.80f), 0.0001f)
        assertEquals(0.90f, CrosshairOverlayManager.resolveWindowAlpha(0.90f, 1.00f), 0.0001f)
        assertEquals(0.80f, CrosshairOverlayManager.resolveWindowAlpha(Float.NaN, 0.80f), 0.0001f)
    }
}
