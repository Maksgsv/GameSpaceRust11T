package com.agate.gamebooster.mapping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MacroScriptParserTest {

    @Test
    fun parsesAllValidCommandsAndReleasePhase() {
        val script = """
            # Header
            click 600 400 # inline comment
            multiclick 100 200 300 400
            slide 200 300 500 300 120
            delay 50
            loop 2
            click 700 500
            endloop
            release
            click 900 100
        """.trimIndent()

        val parsed = MacroScriptParser.parse(script)
        assertTrue(parsed.errors.isEmpty())
        assertEquals(5, parsed.pressOps.size)
        assertEquals(1, parsed.releaseOps.size)
        assertTrue(parsed.pressOps[0] is MacroOp.Click)
        assertTrue(parsed.pressOps[1] is MacroOp.MultiClick)
        assertTrue(parsed.pressOps[2] is MacroOp.Slide)
        assertTrue(parsed.pressOps[3] is MacroOp.Delay)
        val loop = parsed.pressOps[4] as MacroOp.Loop
        assertEquals(2, loop.count)
        assertEquals(1, loop.body.size)
        assertEquals(MacroOp.Click(900f, 100f), parsed.releaseOps[0])
    }

    @Test
    fun rejectsInvalidLoopCountsAndDoesNotAppendUnclosedLoop() {
        val zeroLoop = MacroScriptParser.parse("loop 0\nclick 10 20\nendloop")
        assertTrue(zeroLoop.errors.isNotEmpty())

        val negThreeLoop = MacroScriptParser.parse("loop -3\nclick 10 20\nendloop")
        assertTrue(negThreeLoop.errors.isNotEmpty())

        val unclosed = MacroScriptParser.parse("loop -1\nclick 10 20\ndelay 40")
        assertTrue(unclosed.errors.any { it.contains("unclosed loop") })
        assertTrue("Unclosed loop must not be appended to executable AST", unclosed.pressOps.isEmpty())

        val holdLoops = MacroScriptParser.parse("loop -1\nclick 10 20\nendloop\nloop -2\nclick 30 40\nendloop")
        assertTrue(holdLoops.errors.isEmpty())
        assertEquals(2, holdLoops.pressOps.size)
    }

    @Test
    fun rejectsNestedUnmatchedTrailingDuplicateAndReleaseHoldLoops() {
        val nested = MacroScriptParser.parse("loop 2\nloop 3\nclick 10 20\nendloop\nendloop")
        assertTrue(nested.errors.any { it.contains("nested") })

        val unmatched = MacroScriptParser.parse("click 10 20\nendloop")
        assertTrue(unmatched.errors.any { it.contains("without matching loop") })

        val releaseInLoop = MacroScriptParser.parse("loop 2\nrelease\nclick 10 20\nendloop")
        assertTrue(releaseInLoop.errors.any { it.contains("before release") })

        val duplicateRelease = MacroScriptParser.parse("click 10 20\nrelease\nclick 30 40\nrelease\nclick 50 60")
        assertTrue(duplicateRelease.errors.any { it.contains("duplicate release") })

        val trailingRelease = MacroScriptParser.parse("release click 100 200")
        assertTrue(trailingRelease.errors.any { it.contains("release") })

        val trailingEndloop = MacroScriptParser.parse("loop 2\nclick 10 20\nendloop extra")
        assertTrue(trailingEndloop.errors.any { it.contains("endloop") })

        val releaseHoldMinus1 = MacroScriptParser.parse("release\nloop -1\nclick 10 20\nendloop")
        assertTrue(releaseHoldMinus1.errors.any { it.contains("release phase") })

        val releaseHoldMinus2 = MacroScriptParser.parse("release\nloop -2\nclick 10 20\nendloop")
        assertTrue(releaseHoldMinus2.errors.any { it.contains("release phase") })

        val releaseFiniteLoop = MacroScriptParser.parse("release\nloop 2\nclick 10 20\nendloop")
        assertTrue(releaseFiniteLoop.errors.isEmpty())
        assertEquals(1, releaseFiniteLoop.releaseOps.size)
    }

    @Test
    fun validatesMulticlickPairsAndDurationClampingAndOverflow() {
        val oddArgs = MacroScriptParser.parse("multiclick 10 20 30")
        assertTrue(oddArgs.errors.isNotEmpty())

        val eightPairs = (1..8).joinToString(" ") { "${it * 10} ${it * 20}" }
        val validEight = MacroScriptParser.parse("multiclick $eightPairs")
        assertTrue(validEight.errors.isEmpty())
        assertEquals(8, (validEight.pressOps.single() as MacroOp.MultiClick).points.size)

        val ninePairs = (1..9).joinToString(" ") { "${it * 10} ${it * 20}" }
        val tooMany = MacroScriptParser.parse("multiclick $ninePairs")
        assertTrue(tooMany.errors.any { it.contains("at most 8") })
        assertTrue(tooMany.pressOps.isEmpty())

        val clamped = MacroScriptParser.parse(
            """
            delay 1
            delay 999999
            slide 0 0 100 100 5
            slide 0 0 100 100 999999
            """.trimIndent()
        )
        assertTrue(clamped.errors.isEmpty())
        assertEquals(10L, (clamped.pressOps[0] as MacroOp.Delay).durationMs)
        assertEquals(15000L, (clamped.pressOps[1] as MacroOp.Delay).durationMs)
        assertEquals(20L, (clamped.pressOps[2] as MacroOp.Slide).durationMs)
        assertEquals(5000L, (clamped.pressOps[3] as MacroOp.Slide).durationMs)

        val overflow = MacroScriptParser.parse(
            """
            delay 99999999999999999999
            slide 0 0 10 10 99999999999999999999
            """.trimIndent()
        )
        assertEquals(2, overflow.errors.size)
        assertTrue(overflow.pressOps.isEmpty())
    }

    @Test
    fun parsesUppercaseCommandsUnderTurkishLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val parsed = MacroScriptParser.parse(
                """
                CLICK 100 200
                MULTICLICK 10 20 30 40
                SLIDE 10 20 30 40 100
                DELAY 50
                LOOP 2
                CLICK 50 60
                ENDLOOP
                RELEASE
                CLICK 70 80
                """.trimIndent()
            )
            assertTrue("Turkish locale errors: ${parsed.errors}", parsed.errors.isEmpty())
            assertEquals(5, parsed.pressOps.size)
            assertEquals(1, parsed.releaseOps.size)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun rejectsOversizedLineTotalBytesAndExpandedBudgets() {
        val longLine = "click 10 20 # " + "a".repeat(MacroScriptParser.MAX_LINE_LENGTH)
        val longParsed = MacroScriptParser.parse(longLine)
        assertTrue(longParsed.errors.any { it.contains("maximum length") })
        assertTrue(longParsed.pressOps.isEmpty())

        val overBytes = "a".repeat(MacroScriptParser.MAX_SCRIPT_BYTES + 1)
        val byteParsed = MacroScriptParser.parse(overBytes)
        assertTrue(byteParsed.errors.any { it.contains("maximum size") })
        assertTrue(byteParsed.pressOps.isEmpty())

        // Multi-byte UTF-8 script whose char length is < MAX_SCRIPT_BYTES but UTF-8 bytes > MAX_SCRIPT_BYTES.
        val multiByteOver = "\u4E2D".repeat(MacroScriptParser.MAX_SCRIPT_BYTES / 3 + 10)
        assertTrue(multiByteOver.length < MacroScriptParser.MAX_SCRIPT_BYTES)
        val multiByteParsed = MacroScriptParser.parse(multiByteOver)
        assertTrue(multiByteParsed.errors.any { it.contains("maximum size") })

        // Expanded ops budget: 1000 * 11 = 11,000 > MAX_EXPANDED_OPS (10,000).
        val opsBody = List(11) { "click 10 20" }.joinToString("\n")
        val overOps = MacroScriptParser.parse("loop 1000\n$opsBody\nendloop")
        assertTrue(overOps.errors.any { it.contains("expanded operation budget") })

        // Expanded duration budget: 1000 * 1000ms = 1,000s > 300s.
        val overDuration = MacroScriptParser.parse("loop 1000\ndelay 1000\nendloop")
        assertTrue(overDuration.errors.any { it.contains("estimated duration") })
    }

    @Test
    fun extractsVisualOverlayScaledToProfileResolutionAndInterleavedOrder() {
        val script = """
            click 1200 540
            slide 600 270 1800 810 150
            multiclick 240 108 2160 972
            loop 2
            click 480 216
            endloop
            release
            click 2400 1080
        """.trimIndent()
        val parsed = MacroScriptParser.parse(script)
        assertTrue(parsed.errors.isEmpty())
        val overlay = MacroScriptParser.extractVisualOverlay(parsed, 2400, 1080)
        assertEquals(5, overlay.points.size)
        assertEquals(1, overlay.swipes.size)
        assertEquals(6, overlay.steps.size)

        assertTrue(overlay.steps[0] is MacroVisualStep.Point)
        assertTrue(overlay.steps[1] is MacroVisualStep.Swipe)
        assertTrue(overlay.steps[2] is MacroVisualStep.Point)
        assertTrue(overlay.steps[3] is MacroVisualStep.Point)
        assertTrue(overlay.steps[4] is MacroVisualStep.Point)
        assertTrue(overlay.steps[5] is MacroVisualStep.Point)

        assertEquals(0.5f, overlay.points[0].normX, 0.001f)
        assertEquals(0.5f, overlay.points[0].normY, 0.001f)
        assertEquals("M3.1", overlay.points[1].label)
        assertTrue(overlay.points[1].isMulti)
        assertEquals("M3.2", overlay.points[2].label)
        assertTrue(overlay.points[2].isMulti)
        assertEquals(0.25f, overlay.swipes[0].normX1, 0.001f)
        assertEquals(0.25f, overlay.swipes[0].normY1, 0.001f)
        assertEquals(0.75f, overlay.swipes[0].normX2, 0.001f)
        assertEquals(0.75f, overlay.swipes[0].normY2, 0.001f)

        // Zero bounds clamp cleanly without NaN/Infinity.
        val zeroBounds = MacroScriptParser.extractVisualOverlay("click 50 50", 0, 0)
        assertEquals(1, zeroBounds.points.size)
        assertEquals(1f, zeroBounds.points[0].normX, 0.001f)
        assertEquals(1f, zeroBounds.points[0].normY, 0.001f)
    }

    @Test
    fun rejectsNonFiniteCoordinatesInMacroCommands() {
        val parsed = MacroScriptParser.parse(
            """
            click NaN 100
            multiclick Infinity 100 200 300
            slide 0 0 NaN 100 50
            """.trimIndent()
        )
        assertEquals(3, parsed.errors.size)
        assertTrue(parsed.pressOps.isEmpty())
        assertTrue(parsed.releaseOps.isEmpty())
    }

    @Test
    fun rejectsExcessiveLoopCountAndLineOverflow() {
        val excessiveLoop = MacroScriptParser.parse("loop 1001\nclick 10 20\nendloop")
        assertTrue(excessiveLoop.errors.isNotEmpty())
        assertTrue(excessiveLoop.pressOps.none { it is MacroOp.Loop })

        val maxLoop = MacroScriptParser.parse("loop 1000\nclick 10 20\nendloop")
        assertTrue(maxLoop.errors.isEmpty())
        assertEquals(1, maxLoop.pressOps.size)
        assertEquals(1000, (maxLoop.pressOps[0] as MacroOp.Loop).count)

        val overflowScript = List(MacroScriptParser.MAX_SCRIPT_LINES + 25) { "click 10 20" }.joinToString("\n")
        val overflowParsed = MacroScriptParser.parse(overflowScript)
        assertTrue(overflowParsed.errors.any { it.contains("maximum") })
        assertEquals(MacroScriptParser.MAX_SCRIPT_LINES, overflowParsed.pressOps.size)

        val hugeScript = List(MacroScriptParser.MAX_SCRIPT_LINES + 2000) { "click 15 25" }.joinToString("\n")
        val hugeParsed = MacroScriptParser.parse(hugeScript)
        assertTrue(hugeParsed.errors.any { it.contains("maximum") })
        assertEquals(MacroScriptParser.MAX_SCRIPT_LINES, hugeParsed.pressOps.size)
    }
}
