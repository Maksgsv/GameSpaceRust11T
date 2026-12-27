package com.agate.gamebooster.seams.telemetry

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val LAYER_META_MARKERS = arrayOf(" parentId=", " relativeParentId=", " z=")
private val WHITESPACE_REGEX = Regex("\\s+")
private val POSIX_ERE_META_REGEX = Regex("""([.^$*+?()\[\]{}|\\])""")
private val IGNORED_PKGS = setOf(
    "com.android.systemui",
    "android",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller",
    "com.android.gms",
    "com.android.vending",
    "com.android.webview",
    "com.google.android.webview",
    "com.android.inputmethod.latin"
)

fun escapePosixEre(literal: String): String {
    return POSIX_ERE_META_REGEX.replace(literal) { "\\${it.value}" }
}

fun buildPosixEreSurfacePattern(pkg: String?): String {
    val trimmed = pkg?.trim()
    if (trimmed.isNullOrEmpty()) return "SurfaceView"
    return "(${escapePosixEre(trimmed)}|SurfaceView)"
}

fun buildScopedFrameDumpPattern(cachedLayerName: String?, pkg: String?): String {
    val layer = cachedLayerName?.trim()
    if (!layer.isNullOrEmpty()) {
        return escapePosixEre(layer)
    }
    return buildPosixEreSurfacePattern(pkg)
}

fun unwrapLayerName(raw: String): String {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("RequestedLayerState{") || !trimmed.endsWith("}")) {
        return trimmed
    }
    val body = trimmed.removePrefix("RequestedLayerState{").removeSuffix("}").trim()
    var metaIdx = Int.MAX_VALUE
    for (marker in LAYER_META_MARKERS) {
        val idx = body.lastIndexOf(marker)
        if (idx in 1 until metaIdx) {
            metaIdx = idx
        }
    }
    return (if (metaIdx != Int.MAX_VALUE) body.substring(0, metaIdx) else body).trim()
}

fun isRenderableGameLayer(layer: String): Boolean {
    if (layer.isEmpty()) return false
    return !layer.startsWith("Background", ignoreCase = true) &&
        !layer.startsWith("ActivityRecord", ignoreCase = true) &&
        !layer.startsWith("Wallpaper", ignoreCase = true) &&
        !layer.startsWith("Splash Screen", ignoreCase = true) &&
        !layer.startsWith("SnapshotStartingWindow", ignoreCase = true)
}

fun parseLatencyOutput(lines: List<String>, nowNs: Long): List<Int> {
    if (lines.size <= 2) {
        return listOf(0, 1)
    }
    val windowStart = nowNs - 1_000_000_000L
    var countInWindow = 0
    var latestTs = 0L
    for (i in 1 until lines.size) {
        val trimmed = lines[i].trim()
        if (trimmed.isEmpty()) continue
        val parts = trimmed.split(WHITESPACE_REGEX)
        val actualNs = parts.getOrNull(1)?.toLongOrNull() ?: continue
        if (actualNs <= 0L || actualNs >= Long.MAX_VALUE) continue
        if (actualNs > latestTs) latestTs = actualNs
        if (actualNs in windowStart..nowNs) {
            countInWindow++
        }
    }
    if (latestTs == 0L) {
        return listOf(0, 1)
    }
    if ((nowNs - latestTs) <= 1_200_000_000L && countInWindow > 0) {
        return listOf(countInWindow.coerceIn(1, 144), 0)
    }
    return listOf(0, 0)
}

fun computeFrameDumpFps(
    currentMaxFrame: Long,
    nowMs: Long,
    lastFrameCount: Long,
    lastSampleTimeMs: Long,
    previousFps: Int
): List<Long> {
    if (currentMaxFrame > 0L && lastFrameCount > 0L && currentMaxFrame >= lastFrameCount) {
        val dtMs = nowMs - lastSampleTimeMs
        val dFrames = currentMaxFrame - lastFrameCount
        return when {
            dtMs in 400L..4000L -> {
                val calculated = ((dFrames * 1000f) / dtMs).roundToInt().coerceIn(0, 144)
                listOf(calculated.toLong(), currentMaxFrame, nowMs, calculated.toLong())
            }
            dtMs > 4000L -> {
                listOf(0L, currentMaxFrame, nowMs, 0L)
            }
            else -> {
                listOf(previousFps.toLong(), lastFrameCount, lastSampleTimeMs, previousFps.toLong())
            }
        }
    }
    if (currentMaxFrame > 0L) {
        return listOf(0L, currentMaxFrame, nowMs, 0L)
    }
    return listOf(0L, lastFrameCount, lastSampleTimeMs, 0L)
}

fun computePowerWatt(voltUv: Double, currUa: Double): Double {
    val safeVolt = if (voltUv.isFinite()) voltUv else 0.0
    val safeCurr = if (currUa.isFinite()) currUa else 0.0
    if (safeVolt <= 0.0) return 0.0
    val watt = abs((safeVolt / 1_000_000.0) * (safeCurr / 1_000_000.0)).toFloat()
    return if (watt.isFinite()) watt.toDouble() else 0.0
}

fun parseMemAvailableMb(lines: List<String>): Long {
    for (line in lines) {
        if (line.startsWith("MemAvailable:")) {
            val parts = line.split(WHITESPACE_REGEX)
            val kb = parts.getOrNull(1)?.toLongOrNull() ?: 0L
            return kb / 1024L
        }
    }
    return 0L
}

fun isThermalReadingValid(tempC: Float): Boolean = tempC.isFinite() && tempC > 0f

fun isThermalThresholdExceeded(tempC: Float, thresholdC: Float): Boolean =
    isThermalReadingValid(tempC) && thresholdC.isFinite() && tempC >= thresholdC

fun computeUsageEventWindowStart(lastEventTimestampMs: Long, nowMs: Long): Long = when {
    nowMs <= 0L -> 0L
    lastEventTimestampMs <= 0L || lastEventTimestampMs > nowMs + 1_000L -> (nowMs - 2_000L).coerceAtLeast(0L)
    else -> (lastEventTimestampMs - 500L).coerceAtLeast((nowMs - 8_000L).coerceAtLeast(0L))
}

fun isIgnoredTransitionPackageName(packageName: String): Boolean {
    val l = packageName.lowercase(Locale.ROOT)
    val s = l.split('.')
    return l.startsWith("com.agate.gamebooster") ||
        packageName in IGNORED_PKGS ||
        "inputmethod" in l ||
        "keyboard" in l ||
        "ime" in s ||
        s.any { it == "login" || it == "auth" || it == "oauth" }
}

fun selectLatestForegroundEvent(
    packages: List<String>,
    timestamps: List<Long>,
    lastEventTimestampMs: Long
): List<String> {
    var pkg: String? = null
    var ts = lastEventTimestampMs
    val n = minOf(packages.size, timestamps.size)
    for (i in 0 until n) {
        val p = packages[i]
        val t = timestamps[i]
        if (p.isNotEmpty() && !isIgnoredTransitionPackageName(p) && t >= ts) {
            ts = t
            pkg = p
        }
    }
    val nextTs = if (pkg != null) ts + 1L else lastEventTimestampMs
    return listOf(pkg ?: "", nextTs.toString())
}

fun estimateGyroRateSeries(timestampsNs: List<Long>, windowNs: Long): List<Int> {
    val safeWindowNs = windowNs.coerceAtLeast(1L)
    var windowStartNs = 0L
    var sampleCount = 0L
    val out = mutableListOf<Int>()
    for (ts in timestampsNs) {
        if (ts <= 0L) {
            out.add(-1)
            continue
        }
        if (windowStartNs == 0L || ts < windowStartNs) {
            windowStartNs = ts
            sampleCount = 0L
            out.add(-1)
            continue
        }
        sampleCount++
        val elapsedNs = ts - windowStartNs
        if (elapsedNs >= safeWindowNs) {
            val hz = ((sampleCount * 1_000_000_000L) / elapsedNs).toInt().coerceAtLeast(0)
            windowStartNs = ts
            sampleCount = 0L
            out.add(hz)
        } else {
            out.add(-1)
        }
    }
    return out
}

fun sanitizeMaxBatteryTempC(maxBatteryTempC: Float): Float {
    return if (maxBatteryTempC.isFinite()) maxBatteryTempC.coerceIn(45.0f, 55.0f) else 48.0f
}

fun shouldTripChargeStopFailClosed(
    stopActive: Boolean,
    batteryPct: Int,
    floor: Int
): Boolean {
    if (!stopActive) return false
    val safeFloor = floor.coerceIn(10, 50)
    return batteryPct !in 0..100 || batteryPct <= safeFloor
}

fun exitReasonName(reason: Int): String = when (reason) {
    1 -> "EXIT_SELF"
    2 -> "SIGNALED"
    3 -> "LOW_MEMORY"
    4 -> "CRASH"
    5 -> "CRASH_NATIVE"
    6 -> "ANR"
    7 -> "INITIALIZATION_FAILURE"
    8 -> "PERMISSION_CHANGE"
    9 -> "EXCESSIVE_RESOURCE_USAGE"
    10 -> "USER_REQUESTED"
    11 -> "USER_STOPPED"
    12 -> "DEPENDENCY_DIED"
    13 -> "OTHER"
    14 -> "FREEZER"
    15 -> "PACKAGE_STATE_CHANGE"
    16 -> "PACKAGE_UPDATED"
    else -> "REASON_$reason"
}

fun resolveRustPerfLevel(perfLevel: String, enableCpuLock: Boolean): String {
    return when (perfLevel.trim().lowercase(Locale.ROOT)) {
        "extreme" -> if (enableCpuLock) "Extreme" else "Balanced"
        "powersave", "battery_saver" -> "BatterySaver"
        else -> "Balanced"
    }
}
