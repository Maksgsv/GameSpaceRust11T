package com.agate.gamebooster.mapping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroScriptParserTest {

    @Test
    fun parsesAllValidCommandsAndReleasePhase() {
        val script = """
            # Header
            click 600 400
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
    fun rejectsInvalidLoopCountsAndUnclosedLoop() {
        val zeroLoop = MacroScriptParser.parse("loop 0\nclick 10 20\nendloop")
        assertTrue(zeroLoop.errors.isNotEmpty())

        val negThreeLoop = MacroScriptParser.parse("loop -3\nclick 10 20\nendloop")
        assertTrue(negThreeLoop.errors.isNotEmpty())

        val unclosed = MacroScriptParser.parse("loop -1\nclick 10 20\ndelay 40")
        assertTrue(unclosed.errors.any { it.contains("unclosed loop") })

        val holdLoops = MacroScriptParser.parse("loop -1\nclick 10 20\nendloop\nloop -2\nclick 30 40\nendloop")
        assertTrue(holdLoops.errors.isEmpty())
        assertEquals(2, holdLoops.pressOps.size)
    }

    @Test
    fun extractsVisualOverlayScaledToProfileResolution() {
        val script = """
            click 1200 540
            slide 600 270 1800 810 150
        """.trimIndent()
        val overlay = MacroScriptParser.extractVisualOverlay(script, 2400, 1080)
        assertEquals(1, overlay.points.size)
        assertEquals(0.5f, overlay.points[0].normX, 0.001f)
        assertEquals(0.5f, overlay.points[0].normY, 0.001f)
        assertEquals(1, overlay.swipes.size)
        assertEquals(0.25f, overlay.swipes[0].normX1, 0.001f)
        assertEquals(0.25f, overlay.swipes[0].normY1, 0.001f)
        assertEquals(0.75f, overlay.swipes[0].normX2, 0.001f)
        assertEquals(0.75f, overlay.swipes[0].normY2, 0.001f)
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
