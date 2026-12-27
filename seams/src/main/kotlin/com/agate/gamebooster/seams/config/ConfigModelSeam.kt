package com.agate.gamebooster.seams.config

import java.util.Locale

private const val UNKNOWN_BOOT_ID = "unknown-boot"
private const val MIN_TOUCH_LEVEL = 1
private const val MAX_TOUCH_LEVEL = 5
private const val DEFAULT_TOUCH_LEVEL = 3
private const val MIN_EDGE_FILTER = 0
private const val MAX_EDGE_FILTER = 3
private const val DEFAULT_EDGE_FILTER = 0
private const val ANDROID_S_SDK = 31

fun normalizePerfLevel(raw: String?, fallback: String): String {
    val safeFallback = when (fallback.trim().lowercase(Locale.ROOT)) {
        "balanced" -> "balanced"
        "powersave", "battery_saver" -> "powersave"
        else -> "extreme"
    }
    return when (raw?.trim()?.lowercase(Locale.ROOT)) {
        "extreme" -> "extreme"
        "balanced" -> "balanced"
        "powersave", "battery_saver" -> "powersave"
        else -> safeFallback
    }
}

fun normalizeRefreshRate(hz: Int): Int {
    return if (hz == 60 || hz == 90 || hz == 120) hz else 120
}

fun normalizeSidebarEdge(raw: String?): String {
    return if (raw?.trim()?.lowercase(Locale.ROOT) == "right") "right" else "left"
}

fun sanitizeHandleYFraction(fraction: Float): Float {
    return if (fraction.isFinite()) fraction.coerceIn(0.02f, 0.85f) else 0.22f
}

fun isActiveSessionValid(
    savedBootId: String?,
    currentBootId: String,
    savedElapsedMs: Long,
    currentElapsedMs: Long,
    savedWallMs: Long,
    currentWallMs: Long,
    maxAgeMs: Long
): Boolean {
    if (maxAgeMs <= 0L) return false
    if (savedBootId.isNullOrBlank() ||
        currentBootId.isBlank() ||
        savedBootId == UNKNOWN_BOOT_ID ||
        currentBootId == UNKNOWN_BOOT_ID ||
        savedBootId != currentBootId
    ) {
        return false
    }
    if (savedElapsedMs <= 0L || currentElapsedMs < savedElapsedMs) {
        return false
    }
    if ((currentElapsedMs - savedElapsedMs) > maxAgeMs) {
        return false
    }
    if (savedWallMs <= 0L || currentWallMs < savedWallMs) {
        return false
    }
    if ((currentWallMs - savedWallMs) > maxAgeMs) {
        return false
    }
    return true
}

fun clampBatteryFloor(floor: Int): Int = floor.coerceIn(10, 50)

fun clampThermalThresholdBattery(deciC: Int): Int = deciC.coerceIn(450, 550)

fun clampThermalThresholdSoc(milliC: Int): Int = milliC.coerceIn(78000, 95000)

fun clampTouchProfile(
    isCustom: Boolean,
    gameMode: Int,
    tapSensitivity: Int,
    followPerformance: Int,
    aimSensitivity: Int,
    tapStability: Int,
    edgeFilter: Int
): List<Int> {
    if (!isCustom) {
        return listOf(
            0,
            1,
            DEFAULT_TOUCH_LEVEL,
            DEFAULT_TOUCH_LEVEL,
            DEFAULT_TOUCH_LEVEL,
            DEFAULT_TOUCH_LEVEL,
            DEFAULT_EDGE_FILTER
        )
    }
    return listOf(
        1,
        if (gameMode != 0) 1 else 0,
        tapSensitivity.coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        followPerformance.coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        aimSensitivity.coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        tapStability.coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        edgeFilter.coerceIn(MIN_EDGE_FILTER, MAX_EDGE_FILTER)
    )
}

fun touchProfileSummary(
    isCustom: Boolean,
    gameMode: Int,
    tapSensitivity: Int,
    followPerformance: Int,
    aimSensitivity: Int,
    tapStability: Int,
    edgeFilter: Int
): String {
    val eff = clampTouchProfile(
        isCustom,
        gameMode,
        tapSensitivity,
        followPerformance,
        aimSensitivity,
        tapStability,
        edgeFilter
    )
    val modeLabel = if (isCustom) "Custom" else "Default"
    return String.format(
        Locale.US,
        "%s \u00B7 %d/%d/%d/%d \u00B7 Edge %d",
        modeLabel,
        eff[2],
        eff[3],
        eff[4],
        eff[5],
        eff[6]
    )
}

fun parseColorPaletteMode(raw: String?, sdkInt: Int): String {
    val parsed = if (raw.isNullOrBlank()) {
        "EMERALD"
    } else {
        when (raw.trim()) {
            "SYSTEM" -> "SYSTEM"
            "EMERALD" -> "EMERALD"
            "CYAN" -> "CYAN"
            "CRIMSON" -> "CRIMSON"
            "AMETHYST" -> "AMETHYST"
            "AMBER" -> "AMBER"
            else -> "EMERALD"
        }
    }
    return if (parsed == "SYSTEM" && sdkInt < ANDROID_S_SDK) {
        "EMERALD"
    } else {
        parsed
    }
}

fun formatActiveFeatureSummary(
    perfLevel: String,
    isBypassEnabled: Boolean,
    isFpsgoDisabled: Boolean,
    isGyroLockEnabled: Boolean,
    isOverlayEnabled: Boolean,
    isTouchCustom: Boolean
): String {
    val isEco = perfLevel == "powersave"
    val enabled = buildList {
        if (isBypassEnabled && !isEco) add("Bypass")
        if (isFpsgoDisabled && !isEco) add("FPSGO off")
        if (isGyroLockEnabled && !isEco) add("Gyro")
        if (isOverlayEnabled) add("Sidebar")
    }
    val modeLabel = if (isTouchCustom) "Custom" else "Default"
    return if (enabled.isNotEmpty()) enabled.joinToString(" \u00B7 ") else "Touch $modeLabel"
}
