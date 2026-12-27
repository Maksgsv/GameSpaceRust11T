package com.agate.gamebooster.seams.macro

import java.util.Locale

private const val MAX_SCRIPT_LINES = 500
private const val MAX_SCRIPT_BYTES = 32 * 1024
private const val MAX_LINE_LENGTH = 512
private const val MAX_LOOP_COUNT = 1000
private const val MAX_MULTICLICK_POINTS = 8
private const val MAX_EXPANDED_OPS = 10_000L
private const val MAX_EXPANDED_DURATION_MS = 300_000L
private const val ESTIMATED_TAP_HOLD_MS = 24L
private val WHITESPACE_REGEX = Regex("\\s+")

private sealed class SeamMacroOp {
    data class Click(val x: Float, val y: Float) : SeamMacroOp()
    data class MultiClick(val points: List<Pair<Float, Float>>) : SeamMacroOp()
    data class Slide(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val durationMs: Long) : SeamMacroOp()
    data class Delay(val durationMs: Long) : SeamMacroOp()
    data class Loop(val count: Int, val body: List<SeamMacroOp>) : SeamMacroOp()
}

private data class SeamParsedProgram(
    val pressOps: List<SeamMacroOp>,
    val releaseOps: List<SeamMacroOp>,
    val errors: List<String>
)

private fun parseFiniteFloat(token: String?): Float? =
    token?.toFloatOrNull()?.takeIf { it.isFinite() }

private fun finiteOrZero(value: Float): Float =
    if (value.isFinite()) value else 0f

private fun saturatingAdd(a: Long, b: Long): Long {
    val sum = a + b
    return if (((a xor sum) and (b xor sum)) < 0L) Long.MAX_VALUE else sum
}

private fun saturatingMul(a: Long, b: Long): Long {
    if (a <= 0L || b <= 0L) return 0L
    return if (a > Long.MAX_VALUE / b) Long.MAX_VALUE else a * b
}

private fun estimateBudget(ops: List<SeamMacroOp>): Pair<Long, Long> {
    var totalOps = 0L
    var totalDurationMs = 0L
    for (op in ops) {
        when (op) {
            is SeamMacroOp.Click, is SeamMacroOp.MultiClick -> {
                totalOps = saturatingAdd(totalOps, 1L)
                totalDurationMs = saturatingAdd(totalDurationMs, ESTIMATED_TAP_HOLD_MS)
            }
            is SeamMacroOp.Slide -> {
                totalOps = saturatingAdd(totalOps, 1L)
                totalDurationMs = saturatingAdd(totalDurationMs, op.durationMs.coerceAtLeast(0L))
            }
            is SeamMacroOp.Delay -> {
                totalOps = saturatingAdd(totalOps, 1L)
                totalDurationMs = saturatingAdd(totalDurationMs, op.durationMs.coerceAtLeast(0L))
            }
            is SeamMacroOp.Loop -> {
                val (bodyOps, bodyDur) = estimateBudget(op.body)
                val iterations = if (op.count > 0) op.count.toLong() else 1L
                totalOps = saturatingAdd(totalOps, saturatingMul(bodyOps, iterations))
                totalDurationMs = saturatingAdd(totalDurationMs, saturatingMul(bodyDur, iterations))
            }
        }
    }
    return totalOps to totalDurationMs
}

private fun parseInternal(script: String): SeamParsedProgram {
    val errors = mutableListOf<String>()
    if (exceedsUtf8ByteLimit(script, MAX_SCRIPT_BYTES)) {
        errors.add("Script exceeds maximum size of ${MAX_SCRIPT_BYTES / 1024} KB")
        return SeamParsedProgram(emptyList(), emptyList(), errors)
    }

    val pressTop = mutableListOf<SeamMacroOp>()
    val releaseTop = mutableListOf<SeamMacroOp>()

    var inReleasePhase = false
    var activeLoopCount: Int? = null
    val loopBuffer = mutableListOf<SeamMacroOp>()

    fun currentSink(): MutableList<SeamMacroOp> = when {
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
                    currentSink().add(SeamMacroOp.Click(x, y))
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
                    currentSink().add(SeamMacroOp.MultiClick(pts))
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
                    currentSink().add(SeamMacroOp.Slide(x1, y1, x2, y2, ms.coerceIn(20L, 5000L)))
                }
            }
            "delay" -> {
                val ms = parts.getOrNull(1)?.toLongOrNull()
                if (parts.size != 2 || ms == null) {
                    errors.add("Line $lineNo: delay expects 'delay ms'")
                } else {
                    currentSink().add(SeamMacroOp.Delay(ms.coerceIn(10L, 15000L)))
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
                    currentSink().add(SeamMacroOp.Loop(loopCount, opsCopy))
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

    return SeamParsedProgram(pressTop, releaseTop, errors)
}

private fun formatF32(v: Float): String {
    val normalized = if (v == 0.0f) 0.0f else v
    return String.format(Locale.US, "%.4f", normalized)
}

private fun encodeOps(prefix: String, ops: List<SeamMacroOp>, out: MutableList<String>) {
    for (op in ops) {
        when (op) {
            is SeamMacroOp.Click -> out.add("$prefix:click:${formatF32(op.x)},${formatF32(op.y)}")
            is SeamMacroOp.MultiClick -> {
                val joined = op.points.joinToString(";") { "${formatF32(it.first)},${formatF32(it.second)}" }
                out.add("$prefix:multiclick:$joined")
            }
            is SeamMacroOp.Slide -> {
                out.add(
                    "$prefix:slide:${formatF32(op.x1)},${formatF32(op.y1)},${formatF32(op.x2)},${formatF32(op.y2)},${op.durationMs}"
                )
            }
            is SeamMacroOp.Delay -> out.add("$prefix:delay:${op.durationMs}")
            is SeamMacroOp.Loop -> {
                out.add("$prefix:loop:${op.count}")
                encodeOps("$prefix/L", op.body, out)
                out.add("$prefix:endloop")
            }
        }
    }
}

fun exceedsUtf8ByteLimit(text: String, maxBytes: Int): Boolean {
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

fun validateMacroScript(script: String): List<String> = parseInternal(script).errors

fun parseMacroSummary(script: String): List<String> {
    val parsed = parseInternal(script)
    val out = mutableListOf<String>()
    encodeOps("P", parsed.pressOps, out)
    encodeOps("R", parsed.releaseOps, out)
    for (err in parsed.errors) {
        out.add("E:$err")
    }
    return out
}

fun extractVisualOverlayLines(script: String, screenW: Int, screenH: Int): List<String> {
    val parsed = parseInternal(script)
    val w = screenW.coerceAtLeast(1).toFloat()
    val h = screenH.coerceAtLeast(1).toFloat()
    val out = mutableListOf<String>()
    var idx = 1

    fun visitOps(ops: List<SeamMacroOp>) {
        for (op in ops) {
            when (op) {
                is SeamMacroOp.Click -> {
                    val nx = (finiteOrZero(op.x) / w).coerceIn(0f, 1f)
                    val ny = (finiteOrZero(op.y) / h).coerceIn(0f, 1f)
                    out.add("PT|M$idx|${formatF32(nx)}|${formatF32(ny)}|0")
                    idx++
                }
                is SeamMacroOp.MultiClick -> {
                    for ((pIdx, coords) in op.points.withIndex()) {
                        val nx = (finiteOrZero(coords.first) / w).coerceIn(0f, 1f)
                        val ny = (finiteOrZero(coords.second) / h).coerceIn(0f, 1f)
                        out.add("PT|M$idx.${pIdx + 1}|${formatF32(nx)}|${formatF32(ny)}|1")
                    }
                    idx++
                }
                is SeamMacroOp.Slide -> {
                    val nx1 = (finiteOrZero(op.x1) / w).coerceIn(0f, 1f)
                    val ny1 = (finiteOrZero(op.y1) / h).coerceIn(0f, 1f)
                    val nx2 = (finiteOrZero(op.x2) / w).coerceIn(0f, 1f)
                    val ny2 = (finiteOrZero(op.y2) / h).coerceIn(0f, 1f)
                    out.add("SW|S$idx|${formatF32(nx1)}|${formatF32(ny1)}|${formatF32(nx2)}|${formatF32(ny2)}")
                    idx++
                }
                is SeamMacroOp.Loop -> visitOps(op.body)
                is SeamMacroOp.Delay -> {}
            }
        }
    }

    visitOps(parsed.pressOps)
    visitOps(parsed.releaseOps)
    return out
}
