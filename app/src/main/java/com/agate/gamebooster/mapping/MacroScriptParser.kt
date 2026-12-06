package com.agate.gamebooster.mapping

sealed class MacroOp {
    data class Click(val x: Float, val y: Float) : MacroOp()
    data class MultiClick(val points: List<Pair<Float, Float>>) : MacroOp()
    data class Slide(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val durationMs: Long
    ) : MacroOp()

    data class Delay(val durationMs: Long) : MacroOp()
    data class Loop(val count: Int, val body: List<MacroOp>) : MacroOp()
}

data class ParsedMacroProgram(
    val pressOps: List<MacroOp>,
    val releaseOps: List<MacroOp>,
    val errors: List<String> = emptyList()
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

data class MacroVisualOverlay(
    val points: List<MacroVisualPoint>,
    val swipes: List<MacroVisualSwipe>
)

object MacroScriptParser {

    const val MAX_SCRIPT_LINES = 500
    const val MAX_LOOP_COUNT = 1000

    private val WHITESPACE_REGEX = Regex("\\s+")

    private fun parseFiniteFloat(token: String?): Float? =
        token?.toFloatOrNull()?.takeIf { it.isFinite() }

    private fun finiteOrZero(value: Float): Float =
        if (value.isFinite()) value else 0f

    fun parse(script: String): ParsedMacroProgram {
        val pressTop = mutableListOf<MacroOp>()
        val releaseTop = mutableListOf<MacroOp>()
        val errors = mutableListOf<String>()

        var inReleasePhase = false
        var activeLoopCount: Int? = null
        val loopBuffer = mutableListOf<MacroOp>()

        fun currentSink(): MutableList<MacroOp> = when {
            activeLoopCount != null -> loopBuffer
            inReleasePhase -> releaseTop
            else -> pressTop
        }

        val bounded = script.lineSequence().take(MAX_SCRIPT_LINES + 1).toList()
        val lines = if (bounded.size > MAX_SCRIPT_LINES) {
            errors.add("Script exceeds maximum of $MAX_SCRIPT_LINES lines (truncated)")
            bounded.take(MAX_SCRIPT_LINES)
        } else {
            bounded
        }
        for ((rawIdx, rawLine) in lines.withIndex()) {
            val lineNo = rawIdx + 1
            val stripped = rawLine.substringBefore('#').trim()
            if (stripped.isEmpty()) continue

            val parts = stripped.split(WHITESPACE_REGEX)
            when (parts[0].lowercase()) {
                "click" -> {
                    val x = parseFiniteFloat(parts.getOrNull(1))
                    val y = parseFiniteFloat(parts.getOrNull(2))
                    if (parts.size != 3 || x == null || y == null) {
                        errors.add("Line $lineNo: click expects 'click x y'")
                    } else {
                        currentSink().add(MacroOp.Click(x, y))
                    }
                }

                "multiclick" -> {
                    val coords = parts.drop(1).mapNotNull(::parseFiniteFloat)
                    if (parts.size < 3 || coords.size != parts.size - 1 || coords.size % 2 != 0) {
                        errors.add("Line $lineNo: multiclick expects pairs 'multiclick x1 y1 x2 y2 ...'")
                    } else {
                        val pts = coords.chunked(2).take(8).map { it[0] to it[1] }
                        currentSink().add(MacroOp.MultiClick(pts))
                    }
                }

                "slide" -> {
                    val x1 = parseFiniteFloat(parts.getOrNull(1))
                    val y1 = parseFiniteFloat(parts.getOrNull(2))
                    val x2 = parseFiniteFloat(parts.getOrNull(3))
                    val y2 = parseFiniteFloat(parts.getOrNull(4))
                    val ms = parts.getOrNull(5)?.toLongOrNull()
                    if (parts.size != 6 || x1 == null || y1 == null || x2 == null || y2 == null || ms == null) {
                        errors.add("Line $lineNo: slide expects 'slide x1 y1 x2 y2 ms'")
                    } else {
                        currentSink().add(MacroOp.Slide(x1, y1, x2, y2, ms.coerceIn(20L, 5000L)))
                    }
                }

                "delay" -> {
                    val ms = parts.getOrNull(1)?.toLongOrNull()
                    if (parts.size != 2 || ms == null) {
                        errors.add("Line $lineNo: delay expects 'delay ms'")
                    } else {
                        currentSink().add(MacroOp.Delay(ms.coerceIn(10L, 15000L)))
                    }
                }

                "loop" -> {
                    val count = parts.getOrNull(1)?.toIntOrNull()
                    if (activeLoopCount != null) {
                        errors.add("Line $lineNo: nested loops are not supported")
                    } else if (parts.size != 2 || count == null || count == 0 || count < -2 || count > MAX_LOOP_COUNT) {
                        errors.add("Line $lineNo: loop count must be 1..$MAX_LOOP_COUNT, -1 (hold), or -2 (hold-finish)")
                    } else {
                        activeLoopCount = count
                        loopBuffer.clear()
                    }
                }

                "endloop" -> {
                    val loopCount = activeLoopCount
                    if (loopCount == null) {
                        errors.add("Line $lineNo: endloop without matching loop")
                    } else {
                        val opsCopy = loopBuffer.toList()
                        loopBuffer.clear()
                        activeLoopCount = null
                        currentSink().add(MacroOp.Loop(loopCount, opsCopy))
                    }
                }

                "release" -> {
                    if (activeLoopCount != null) {
                        errors.add("Line $lineNo: close loop with endloop before release")
                    } else {
                        inReleasePhase = true
                    }
                }

                else -> errors.add("Line $lineNo: unknown command '${parts[0]}'")
            }
        }

        activeLoopCount?.let { count ->
            errors.add("Line ${lines.size}: unclosed loop (missing endloop)")
            val sink = if (inReleasePhase) releaseTop else pressTop
            sink.add(MacroOp.Loop(count, loopBuffer.toList()))
        }

        return ParsedMacroProgram(pressTop, releaseTop, errors)
    }

    fun extractVisualOverlay(
        script: String,
        screenW: Int,
        screenH: Int
    ): MacroVisualOverlay {
        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        val parsed = parse(script)
        val points = mutableListOf<MacroVisualPoint>()
        val swipes = mutableListOf<MacroVisualSwipe>()
        var idx = 1

        fun visitOps(ops: List<MacroOp>) {
            for (op in ops) {
                when (op) {
                    is MacroOp.Click -> {
                        points.add(
                            MacroVisualPoint(
                                label = "M$idx",
                                normX = (finiteOrZero(op.x) / w).coerceIn(0f, 1f),
                                normY = (finiteOrZero(op.y) / h).coerceIn(0f, 1f)
                            )
                        )
                        idx++
                    }
                    is MacroOp.MultiClick -> {
                        for ((pIdx, pt) in op.points.withIndex()) {
                            points.add(
                                MacroVisualPoint(
                                    label = "M$idx.${pIdx + 1}",
                                    normX = (finiteOrZero(pt.first) / w).coerceIn(0f, 1f),
                                    normY = (finiteOrZero(pt.second) / h).coerceIn(0f, 1f),
                                    isMulti = true
                                )
                            )
                        }
                        idx++
                    }
                    is MacroOp.Slide -> {
                        swipes.add(
                            MacroVisualSwipe(
                                label = "S$idx",
                                normX1 = (finiteOrZero(op.x1) / w).coerceIn(0f, 1f),
                                normY1 = (finiteOrZero(op.y1) / h).coerceIn(0f, 1f),
                                normX2 = (finiteOrZero(op.x2) / w).coerceIn(0f, 1f),
                                normY2 = (finiteOrZero(op.y2) / h).coerceIn(0f, 1f)
                            )
                        )
                        idx++
                    }
                    is MacroOp.Loop -> visitOps(op.body)
                    is MacroOp.Delay -> {}
                }
            }
        }

        visitOps(parsed.pressOps)
        visitOps(parsed.releaseOps)
        return MacroVisualOverlay(points, swipes)
    }
}
