package com.agate.gamebooster.mapping

import com.agate.gamebooster.nativecore.RustCore
import org.json.JSONArray
import org.json.JSONObject

sealed class MacroOp {
    data class Click(val x: Float, val y: Float) : MacroOp()
    data class MultiClick(val points: List<Pair<Float, Float>>) : MacroOp()
    data class Slide(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val durationMs: Long) : MacroOp()
    data class Delay(val durationMs: Long) : MacroOp()
    data class Loop(val count: Int, val body: List<MacroOp>) : MacroOp()
}

data class ParsedMacroProgram(
    val pressOps: List<MacroOp> = emptyList(),
    val releaseOps: List<MacroOp> = emptyList(),
    val errors: List<String> = emptyList(),
    internal val sourceScript: String = ""
)

data class MacroVisualPoint(
    val label: String,
    val normX: Float,
    val normY: Float,
    val isMulti: Boolean = false
)

data class MacroVisualSwipe(
    val label: String,
    val normX1: Float,
    val normY1: Float,
    val normX2: Float,
    val normY2: Float
)

sealed class MacroVisualStep {
    data class Point(val point: MacroVisualPoint) : MacroVisualStep()
    data class Swipe(val swipe: MacroVisualSwipe) : MacroVisualStep()
}

data class MacroVisualOverlay(
    val points: List<MacroVisualPoint> = emptyList(),
    val swipes: List<MacroVisualSwipe> = emptyList(),
    val steps: List<MacroVisualStep> = emptyList()
)

data class MacroPreview(
    val commandCount: Int,
    val errors: List<String>,
    val overlay: MacroVisualOverlay
)

/**
 * Thin facade delegating all Macro DSL parsing, validation, budget checks, and visual overlay
 * extraction to Rust (`gamespace_core::macro_dsl`).
 */
object MacroScriptParser {
    const val MAX_LOOP_COUNT = 1000

    fun preview(script: String, screenW: Int, screenH: Int): MacroPreview {
        val obj = if (RustCore.isLoaded) RustCore.parseJsonObjectOrNull(
            RustCore.nativeMacroParseWithOverlayJson(script, screenW, screenH)
        ) else null
        if (obj == null) return MacroPreview(0, listOf("Preview unavailable"), MacroVisualOverlay())
        return MacroPreview(obj.getInt("commandCount"), parseErrorsArray(obj.optJSONArray("errors")),
            parseVisualOverlay(obj.getJSONObject("overlay")))
    }

    fun parse(script: String): ParsedMacroProgram {
        if (!RustCore.isLoaded) return ParsedMacroProgram(sourceScript = script)
        val obj = RustCore.parseJsonObjectOrNull(RustCore.nativeMacroParseJson(script))
            ?: return ParsedMacroProgram(sourceScript = script)
        return ParsedMacroProgram(
            pressOps = parseOpsArray(obj.optJSONArray("pressOps")),
            releaseOps = parseOpsArray(obj.optJSONArray("releaseOps")),
            errors = parseErrorsArray(obj.optJSONArray("errors")),
            sourceScript = script
        )
    }

    fun extractVisualOverlay(script: String, screenW: Int, screenH: Int): MacroVisualOverlay {
        if (!RustCore.isLoaded) return MacroVisualOverlay()
        val obj = RustCore.parseJsonObjectOrNull(
            RustCore.nativeMacroExtractVisualOverlayJson(script, screenW, screenH)
        ) ?: return MacroVisualOverlay()
        return parseVisualOverlay(obj)
    }

    fun extractVisualOverlay(program: ParsedMacroProgram, screenW: Int, screenH: Int): MacroVisualOverlay =
        extractVisualOverlay(program.sourceScript, screenW, screenH)

    private fun parseErrorsArray(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i -> arr.optString(i, "") }
    }

    private fun parseOpsArray(arr: JSONArray?): List<MacroOp> {
        if (arr == null) return emptyList()
        val out = mutableListOf<MacroOp>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            when (o.optString("type")) {
                "click" -> out.add(MacroOp.Click(o.optDouble("x", 0.0).toFloat(), o.optDouble("y", 0.0).toFloat()))
                "multiClick" -> {
                    val ptsArr = o.optJSONArray("points")
                    val pts = buildList {
                        if (ptsArr != null) {
                            for (j in 0 until ptsArr.length()) {
                                val pair = ptsArr.optJSONArray(j) ?: continue
                                add(pair.optDouble(0, 0.0).toFloat() to pair.optDouble(1, 0.0).toFloat())
                            }
                        }
                    }
                    out.add(MacroOp.MultiClick(pts))
                }
                "slide" -> out.add(
                    MacroOp.Slide(
                        o.optDouble("x1", 0.0).toFloat(),
                        o.optDouble("y1", 0.0).toFloat(),
                        o.optDouble("x2", 0.0).toFloat(),
                        o.optDouble("y2", 0.0).toFloat(),
                        o.optLong("durationMs", 100L)
                    )
                )
                "delay" -> out.add(MacroOp.Delay(o.optLong("durationMs", 10L)))
                "loop" -> out.add(MacroOp.Loop(o.optInt("count", 1), parseOpsArray(o.optJSONArray("body"))))
            }
        }
        return out
    }

    private fun parseVisualOverlay(obj: JSONObject): MacroVisualOverlay {
        val points = buildList {
            val arr = obj.optJSONArray("points")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(parsePoint(it)) }
                }
            }
        }
        val swipes = buildList {
            val arr = obj.optJSONArray("swipes")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(parseSwipe(it)) }
                }
            }
        }
        val steps = buildList {
            val arr = obj.optJSONArray("steps")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val s = arr.optJSONObject(i) ?: continue
                    when (s.optString("kind")) {
                        "point" -> s.optJSONObject("point")?.let { add(MacroVisualStep.Point(parsePoint(it))) }
                        "swipe" -> s.optJSONObject("swipe")?.let { add(MacroVisualStep.Swipe(parseSwipe(it))) }
                    }
                }
            }
        }
        return MacroVisualOverlay(points, swipes, steps)
    }

    private fun parsePoint(o: JSONObject) = MacroVisualPoint(
        label = o.optString("label", ""),
        normX = o.optDouble("normX", 0.0).toFloat(),
        normY = o.optDouble("normY", 0.0).toFloat(),
        isMulti = o.optBoolean("isMulti", false)
    )

    private fun parseSwipe(o: JSONObject) = MacroVisualSwipe(
        label = o.optString("label", ""),
        normX1 = o.optDouble("normX1", 0.0).toFloat(),
        normY1 = o.optDouble("normY1", 0.0).toFloat(),
        normX2 = o.optDouble("normX2", 0.0).toFloat(),
        normY2 = o.optDouble("normY2", 0.0).toFloat()
    )
}
