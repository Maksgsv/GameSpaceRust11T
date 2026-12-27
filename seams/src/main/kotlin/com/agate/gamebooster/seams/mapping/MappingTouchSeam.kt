package com.agate.gamebooster.seams.mapping

import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private const val MIN_BASE_DIM_PX = 100
private const val MAX_BASE_DIM_PX = 16_384
private const val MAX_ID_LENGTH = 64
private const val MAX_FILENAME_STEM_LENGTH = 180
private val UNSAFE_FILENAME_REGEX = Regex("[^A-Za-z0-9._-]")
private val WHITESPACE_REGEX = Regex("\\s+")
private val HEX_CHARS = "0123456789abcdef".toCharArray()
private val SHA256_K = intArrayOf(
    0x428a2f98, 0x71374491, -0x4a3f0431, -0x164a245b, 0x3956c25b, 0x59f111f1, -0x6dc07d5c, -0x54e3a12b,
    -0x27f85568, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, -0x7f214e02, -0x6423f959, -0x3e640e8c,
    -0x1b64963f, -0x1041b87a, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    -0x67c1aeae, -0x57ce3993, -0x4ffcd838, -0x40a68039, -0x391ff40d, -0x2a586eb9, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, -0x7e3d36d2, -0x6d8dd37b,
    -0x5d40175f, -0x57e599b5, -0x3db47490, -0x3893ae5d, -0x2e6d17e7, -0x2966f9dc, -0xbf1ca7b, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, -0x7b3787ec, -0x7338fdf8, -0x6f410006, -0x5baf9315, -0x41065c09, -0x398e870e
)

private fun rotr(x: Int, n: Int): Int = (x ushr n) or (x shl (32 - n))

private fun sha256First6Hex(input: String): String {
    val msg = input.toByteArray(Charsets.UTF_8)
    val bitLen = msg.size.toLong() * 8L
    val padLen = ((56 - ((msg.size + 1) % 64)) + 64) % 64
    val totalLen = msg.size + 1 + padLen + 8
    val buf = ByteArray(totalLen)
    System.arraycopy(msg, 0, buf, 0, msg.size)
    buf[msg.size] = 0x80.toByte()
    for (i in 0 until 8) {
        buf[totalLen - 8 + i] = ((bitLen ushr (56 - i * 8)) and 0xFFL).toByte()
    }
    var h0 = 0x6a09e667
    var h1 = -0x4498517b
    var h2 = 0x3c6ef372
    var h3 = -0x5ab00ac6
    var h4 = 0x510e527f
    var h5 = -0x64fa9774
    var h6 = 0x1f83d9ab
    var h7 = 0x5be0cd19
    val w = IntArray(64)
    var offset = 0
    while (offset < totalLen) {
        for (i in 0 until 16) {
            val j = offset + i * 4
            w[i] = ((buf[j].toInt() and 0xFF) shl 24) or
                ((buf[j + 1].toInt() and 0xFF) shl 16) or
                ((buf[j + 2].toInt() and 0xFF) shl 8) or
                (buf[j + 3].toInt() and 0xFF)
        }
        for (i in 16 until 64) {
            val s0 = rotr(w[i - 15], 7) xor rotr(w[i - 15], 18) xor (w[i - 15] ushr 3)
            val s1 = rotr(w[i - 2], 17) xor rotr(w[i - 2], 19) xor (w[i - 2] ushr 10)
            w[i] = w[i - 16] + s0 + w[i - 7] + s1
        }
        var a = h0; var b = h1; var c = h2; var d = h3
        var e = h4; var f = h5; var g = h6; var h = h7
        for (i in 0 until 64) {
            val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
            val ch = (e and f) xor (e.inv() and g)
            val temp1 = h + s1 + ch + SHA256_K[i] + w[i]
            val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
            val maj = (a and b) xor (a and c) xor (b and c)
            val temp2 = s0 + maj
            h = g; g = f; f = e; e = d + temp1
            d = c; c = b; b = a; a = temp1 + temp2
        }
        h0 += a; h1 += b; h2 += c; h3 += d
        h4 += e; h5 += f; h6 += g; h7 += h
        offset += 64
    }
    val digest6 = byteArrayOf(
        ((h0 ushr 24) and 0xFF).toByte(),
        ((h0 ushr 16) and 0xFF).toByte(),
        ((h0 ushr 8) and 0xFF).toByte(),
        (h0 and 0xFF).toByte(),
        ((h1 ushr 24) and 0xFF).toByte(),
        ((h1 ushr 16) and 0xFF).toByte()
    )
    val chars = CharArray(12)
    for (i in 0 until 6) {
        val v = digest6[i].toInt() and 0xFF
        chars[i * 2] = HEX_CHARS[v ushr 4]
        chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
    }
    return String(chars)
}

fun sanitizePackageFilename(packageName: String): String {
    var safePkg = packageName.replace(UNSAFE_FILENAME_REGEX, "_")
    while (safePkg.contains("..")) safePkg = safePkg.replace("..", "_")
    safePkg = safePkg.trimStart('.')
    if (safePkg.isBlank()) return "global"
    if (safePkg.length > MAX_FILENAME_STEM_LENGTH) {
        val hash = sha256First6Hex(packageName)
        val prefixLen = (MAX_FILENAME_STEM_LENGTH - hash.length - 1).coerceAtLeast(1)
        safePkg = "${safePkg.take(prefixLen)}_$hash"
    }
    return safePkg
}

fun clampBaseDim(px: Int): Int = px.coerceIn(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX)

fun uniqueProfileId(candidate: String, seenIds: List<String>, fallback: String): String {
    val seen = seenIds.toMutableSet()
    val base = candidate.trim().take(MAX_ID_LENGTH).ifBlank { fallback.take(MAX_ID_LENGTH) }
    if (seen.add(base)) return base
    var suffix = 2
    while (true) {
        val tag = "_$suffix"
        val next = "${base.take((MAX_ID_LENGTH - tag.length).coerceAtLeast(1))}$tag"
        if (seen.add(next)) return next
        suffix++
    }
}

fun screenToRawPanelCoords(
    screenX: Float,
    screenY: Float,
    screenW: Int,
    screenH: Int,
    displayRotation: Int,
    panelW: Int,
    panelH: Int
): List<Int> {
    val safeX = if (screenX.isFinite()) screenX else 0f
    val safeY = if (screenY.isFinite()) screenY else 0f
    val safePanelW = panelW.coerceAtLeast(1)
    val safePanelH = panelH.coerceAtLeast(1)
    val nx = (safeX / screenW.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val ny = (safeY / screenH.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    val (px, py) = when (displayRotation) {
        1 -> (1f - ny) to nx
        2 -> (1f - nx) to (1f - ny)
        3 -> ny to (1f - nx)
        else -> nx to ny
    }
    val rawX = (px * (safePanelW - 1)).roundToInt().coerceIn(0, safePanelW - 1)
    val rawY = (py * (safePanelH - 1)).roundToInt().coerceIn(0, safePanelH - 1)
    return listOf(rawX, rawY)
}

fun parseReadyDimensions(readyLine: String): List<Int> {
    val trimmed = readyLine.trim()
    if (trimmed.isEmpty()) return emptyList()
    val parts = trimmed.split(WHITESPACE_REGEX)
    if (parts.size != 3 || parts[0] != "READY") return emptyList()
    val maxX = parts[1].toIntOrNull() ?: return emptyList()
    val maxY = parts[2].toIntOrNull() ?: return emptyList()
    if (maxX !in 99..1_000_000 || maxY !in 99..1_000_000) return emptyList()
    return listOf(maxX + 1, maxY + 1)
}

fun isInFailureCooldown(
    nowNs: Long,
    lastFailureNs: Long,
    hasFailure: Boolean,
    cooldownMs: Long
): Boolean {
    if (!hasFailure || cooldownMs <= 0L) return false
    val elapsedNs = nowNs - lastFailureNs
    return elapsedNs in 0L until TimeUnit.MILLISECONDS.toNanos(cooldownMs)
}

fun scaleMacroCoords(
    x: Float,
    y: Float,
    curW: Int,
    curH: Int,
    baseW: Int,
    baseH: Int
): List<Double> {
    val safeX = if (x.isFinite()) x else 0f
    val safeY = if (y.isFinite()) y else 0f
    val scaledX = if (baseW > 0 && baseW != curW) safeX * (curW.toFloat() / baseW.toFloat()) else safeX
    val scaledY = if (baseH > 0 && baseH != curH) safeY * (curH.toFloat() / baseH.toFloat()) else safeY
    val clampedX = scaledX.coerceIn(0f, (curW - 1).coerceAtLeast(0).toFloat())
    val clampedY = scaledY.coerceIn(0f, (curH - 1).coerceAtLeast(0).toFloat())
    return listOf(clampedX.toDouble(), clampedY.toDouble())
}

fun normToScreenPx(normX: Float, normY: Float, w: Int, h: Int): List<Double> {
    val safeX = if (normX.isFinite()) normX else 0f
    val safeY = if (normY.isFinite()) normY else 0f
    val outX = safeX.coerceIn(0f, 1f) * w.coerceAtLeast(1).toFloat()
    val outY = safeY.coerceIn(0f, 1f) * h.coerceAtLeast(1).toFloat()
    return listOf(outX.toDouble(), outY.toDouble())
}

fun formatOrientationLabel(orientation: Int): String {
    return when (orientation.coerceIn(0, 3)) {
        1 -> "Landscape 90 (Mode 8 = 1)"
        2 -> "Portrait 180 (Mode 8 = 2)"
        3 -> "Landscape 270 (Mode 8 = 3)"
        else -> "Portrait 0 (Mode 8 = 0)"
    }
}
