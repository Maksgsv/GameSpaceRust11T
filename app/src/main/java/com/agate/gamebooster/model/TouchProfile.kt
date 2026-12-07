package com.agate.gamebooster.model

import androidx.compose.runtime.Immutable
import java.util.Locale

@Immutable
data class TouchProfile(
    val isCustom: Boolean = false,
    val gameMode: Int = 1,
    val tapSensitivity: Int = DEFAULT_TOUCH_LEVEL,
    val followPerformance: Int = DEFAULT_TOUCH_LEVEL,
    val aimSensitivity: Int = DEFAULT_TOUCH_LEVEL,
    val tapStability: Int = DEFAULT_TOUCH_LEVEL,
    val edgeFilter: Int = DEFAULT_EDGE_FILTER
) {
    val modeLabel: String
        get() = if (isCustom) "Custom" else "Default"

    fun selectDefaultLock(): TouchProfile = copy(isCustom = false)

    fun selectCustom(): TouchProfile = copy(
        isCustom = true,
        gameMode = if (gameMode != 0) 1 else 0,
        tapSensitivity = tapSensitivity.coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        followPerformance = followPerformance.coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        aimSensitivity = aimSensitivity.coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        tapStability = tapStability.coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        edgeFilter = edgeFilter.coerceIn(MIN_EDGE_FILTER, MAX_EDGE_FILTER)
    )

    fun effective(): TouchProfile {
        return if (!isCustom) {
            defaultProfile()
        } else {
            selectCustom()
        }
    }

    fun summaryText(): String {
        val e = effective()
        return String.format(
            Locale.US,
            "%s · %d/%d/%d/%d · Edge %d",
            modeLabel,
            e.tapSensitivity,
            e.followPerformance,
            e.aimSensitivity,
            e.tapStability,
            e.edgeFilter
        )
    }

    companion object {
        const val MIN_TOUCH_LEVEL = 1
        const val MAX_TOUCH_LEVEL = 5
        const val DEFAULT_TOUCH_LEVEL = 3
        const val MIN_EDGE_FILTER = 0
        const val MAX_EDGE_FILTER = 3
        const val DEFAULT_EDGE_FILTER = 0

        fun defaultProfile(): TouchProfile = TouchProfile(
            isCustom = false,
            gameMode = 1,
            tapSensitivity = DEFAULT_TOUCH_LEVEL,
            followPerformance = DEFAULT_TOUCH_LEVEL,
            aimSensitivity = DEFAULT_TOUCH_LEVEL,
            tapStability = DEFAULT_TOUCH_LEVEL,
            edgeFilter = DEFAULT_EDGE_FILTER
        )
    }
}
