package com.agate.gamebooster.mapping

import java.util.Locale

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

sealed class MacroVisualStep {
    data class Point(val point: MacroVisualPoint) : MacroVisualStep()
    data class Swipe(val swipe: MacroVisualSwipe) : MacroVisualStep()
}

data class MacroVisualOverlay(
    val points: List<MacroVisualPoint>,
    val swipes: List<MacroVisualSwipe>,
    val steps: List<MacroVisualStep> = emptyList()
)

object MacroScriptParser {

    const val MAX_SCRIPT_LINES = 500
    const val MAX_SCRIPT_BYTES = 32 * 1024
    const val MAX_LINE_LENGTH = 512
    const val MAX_LOOP_COUNT = 1000
    const val MAX_MULTICLICK_POINTS = 8
    const val MAX_EXPANDED_OPS = 10_000L
    const val MAX_EXPANDED_DURATION_MS = 300_000L

    private const val ESTIMATED_TAP_HOLD_MS = 24L
    private val WHITESPACE_REGEX = Regex("\\s+")

    private fun parseFiniteFloat(token: String?): Float? =
        token?.toFloatOrNull()?.takeIf { it.isFinite() }

    private fun finiteOrZero(value: Float): Float =
        if (value.isFinite()) value else 0f

    private fun exceedsUtf8ByteLimit(text: String, maxBytes: Int): Boolean {
        if (text.length > maxBytes) return true
        var bytes = 0
        var i = 0
        val len = text.length
        while (i < len) {
            val c = text[i].code
            bytes += when {
                c < 0x80 -> 1
                c < 0x800 -> 2
                c in 0xD800..0xDBFF && i + 1 < len && text[i + 1].code in 0xDC00..0xDFFF -> {
                    i++
                    4
                }
                else -> 3
            }
            if (bytes > maxBytes) return true
            i++
        }
        return false
    }

    private fun saturatingAdd(a: Long, b: Long): Long {
        val sum = a + b
        return if (((a xor sum) and (b xor sum)) < 0L) Long.MAX_VALUE else sum
    }

    private fun saturatingMul(a: Long, b: Long): Long {
        if (a <= 0L || b <= 0L) return 0L
        return if (a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b
    }

    private fun estimateBudget(ops: List<MacroOp>): Pair<Long, Long> {
        var totalOps = 0L
        var totalDurationMs = 0L
        for (op in ops) {
            when (op) {
                is MacroOp.Click, is MacroOp.MultiClick -> {
                    totalOps = saturatingAdd(totalOps, 1L)
                    totalDurationMs = saturatingAdd(totalDurationMs, ESTIMATED_TAP_HOLD_MS)
                }
                is MacroOp.Slide -> {
                    totalOps = saturatingAdd(totalOps, 1L)
                    totalDurationMs = saturatingAdd(totalDurationMs, op.durationMs.coerceAtLeast(0L))
                }
                is MacroOp.Delay -> {
                    totalOps = saturatingAdd(totalOps, 1L)
                    totalDurationMs = saturatingAdd(totalDurationMs, op.durationMs.coerceAtLeast(0L))
                }
                is MacroOp.Loop -> {
                    val (bodyOps, bodyDur) = estimateBudget(op.body)
                    val iterations = if (op.count > 0) op.count.toLong() else 1L
                    totalOps = saturatingAdd(totalOps, saturatingMul(bodyOps, iterations))
                    totalDurationMs = saturatingAdd(totalDurationMs, saturatingMul(bodyDur, iterations))
                }
            }
        }
        return totalOps to totalDurationMs
    }

    fun parse(script: String): ParsedMacroProgram {
        val errors = mutableListOf<String>()
        if (exceedsUtf8ByteLimit(script, MAX_SCRIPT_BYTES)) {
            errors.add("Script exceeds maximum size of ${MAX_SCRIPT_BYTES / 1024} KB")
            return ParsedMacroProgram(emptyList(), emptyList(), errors)
        }

        val pressTop = mutableListOf<MacroOp>()
        val releaseTop = mutableListOf<MacroOp>()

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
            if (rawLine.length > MAX_LINE_LENGTH) {
                errors.add("Line $lineNo: line exceeds maximum length of $MAX_LINE_LENGTH characters")
                continue
            }
            val stripped = rawLine.substringBefore('#').trim()
            if (stripped.isEmpty()) continue

            val parts = stripped.split(WHITESPACE_REGEX)
            when (parts[0].lowercase(Locale.ROOT)) {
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
                    } else if (coords.size / 2 > MAX_MULTICLICK_POINTS) {
                        errors.add("Line $lineNo: multiclick supports at most $MAX_MULTICLICK_POINTS coordinate pairs")
                    } else {
                        val pts = coords.chunked(2).map { it[0] to it[1] }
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
                    } else if (inReleasePhase && count < 0) {
                        errors.add("Line $lineNo: hold loops ($count) are not allowed in release phase")
                    } else {
                        activeLoopCount = count
                        loopBuffer.clear()
                    }
                }

                "endloop" -> {
                    val loopCount = activeLoopCount
                    if (parts.size != 1) {
                        errors.add("Line $lineNo: endloop does not accept arguments")
                    } else if (loopCount == null) {
                        errors.add("Line $lineNo: endloop without matching loop")
                    } else {
                        val opsCopy = loopBuffer.toList()
                        loopBuffer.clear()
                        activeLoopCount = null
                        currentSink().add(MacroOp.Loop(loopCount, opsCopy))
                    }
                }

                "release" -> {
                    if (parts.size != 1) {
                        errors.add("Line $lineNo: release does not accept arguments")
                    } else if (activeLoopCount != null) {
                        errors.add("Line $lineNo: close loop with endloop before release")
                    } else if (inReleasePhase) {
                        errors.add("Line $lineNo: duplicate release section")
                    } else {
                        inReleasePhase = true
                    }
                }

                else -> errors.add("Line $lineNo: unknown command '${parts[0]}'")
            }
        }

        if (activeLoopCount != null) {
            errors.add("Line ${lines.size}: unclosed loop (missing endloop)")
            loopBuffer.clear()
        }

        val (pressOpsCount, pressDurMs) = estimateBudget(pressTop)
        val (releaseOpsCount, releaseDurMs) = estimateBudget(releaseTop)
        val totalOps = saturatingAdd(pressOpsCount, releaseOpsCount)
        val totalDurationMs = saturatingAdd(pressDurMs, releaseDurMs)
        if (totalOps > MAX_EXPANDED_OPS) {
            errors.add("Script exceeds maximum expanded operation budget ($MAX_EXPANDED_OPS ops)")
        }
        if (totalDurationMs > MAX_EXPANDED_DURATION_MS) {
            errors.add("Script exceeds maximum estimated duration (${MAX_EXPANDED_DURATION_MS / 1000L}s)")
        }

        return ParsedMacroProgram(pressTop, releaseTop, errors)
    }

    fun extractVisualOverlay(
        script: String,
        screenW: Int,
        screenH: Int
    ): MacroVisualOverlay = extractVisualOverlay(parse(script), screenW, screenH)

    fun extractVisualOverlay(
        parsed: ParsedMacroProgram,
        screenW: Int,
        screenH: Int
    ): MacroVisualOverlay {
        val w = screenW.coerceAtLeast(1).toFloat()
        val h = screenH.coerceAtLeast(1).toFloat()
        val points = mutableListOf<MacroVisualPoint>()
        val swipes = mutableListOf<MacroVisualSwipe>()
        val steps = mutableListOf<MacroVisualStep>()
        var idx = 1

        fun visitOps(ops: List<MacroOp>) {
            for (op in ops) {
                when (op) {
                    is MacroOp.Click -> {
                        val pt = MacroVisualPoint(
                            label = "M$idx",
                            normX = (finiteOrZero(op.x) / w).coerceIn(0f, 1f),
                            normY = (finiteOrZero(op.y) / h).coerceIn(0f, 1f)
                        )
                        points.add(pt)
                        steps.add(MacroVisualStep.Point(pt))
                        idx++
                    }
                    is MacroOp.MultiClick -> {
                        for ((pIdx, coords) in op.points.withIndex()) {
                            val pt = MacroVisualPoint(
                                label = "M$idx.${pIdx + 1}",
                                normX = (finiteOrZero(coords.first) / w).coerceIn(0f, 1f),
                                normY = (finiteOrZero(coords.second) / h).coerceIn(0f, 1f),
                                isMulti = true
                            )
                            points.add(pt)
                            steps.add(MacroVisualStep.Point(pt))
                        }
                        idx++
                    }
                    is MacroOp.Slide -> {
                        val sw = MacroVisualSwipe(
                            label = "S$idx",
                            normX1 = (finiteOrZero(op.x1) / w).coerceIn(0f, 1f),
                            normY1 = (finiteOrZero(op.y1) / h).coerceIn(0f, 1f),
                            normX2 = (finiteOrZero(op.x2) / w).coerceIn(0f, 1f),
                            normY2 = (finiteOrZero(op.y2) / h).coerceIn(0f, 1f)
                        )
                        swipes.add(sw)
                        steps.add(MacroVisualStep.Swipe(sw))
                        idx++
                    }
                    is MacroOp.Loop -> visitOps(op.body)
                    is MacroOp.Delay -> {}
                }
            }
        }

        visitOps(parsed.pressOps)
        visitOps(parsed.releaseOps)
        return MacroVisualOverlay(points, swipes, steps)
    }
}
