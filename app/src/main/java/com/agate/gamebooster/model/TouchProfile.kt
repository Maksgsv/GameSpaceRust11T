package com.agate.gamebooster.model

import androidx.compose.runtime.Immutable
import com.agate.gamebooster.nativecore.RustCore
import org.json.JSONObject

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
        if (RustCore.isLoaded) {
            val obj = RustCore.parseJsonObjectOrNull(RustCore.nativeConfigTouchProfileEffectiveJson(toJson().toString()))
            if (obj != null) return fromJson(obj)
        }
        return if (!isCustom) defaultProfile() else selectCustom()
    }

    fun summaryText(): String {
        if (RustCore.isLoaded) {
            val res = RustCore.nativeConfigTouchProfileSummary(toJson().toString())
            if (res.isNotEmpty()) return res
        }
        val e = effective()
        return "$modeLabel \u00B7 ${e.tapSensitivity}/${e.followPerformance}/${e.aimSensitivity}/${e.tapStability} \u00B7 Edge ${e.edgeFilter}"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("isCustom", isCustom)
        put("gameMode", gameMode)
        put("tapSensitivity", tapSensitivity)
        put("followPerformance", followPerformance)
        put("aimSensitivity", aimSensitivity)
        put("tapStability", tapStability)
        put("edgeFilter", edgeFilter)
    }

    companion object {
        const val MIN_TOUCH_LEVEL = 1
        const val MAX_TOUCH_LEVEL = 5
        const val DEFAULT_TOUCH_LEVEL = 3
        const val MIN_EDGE_FILTER = 0
        const val MAX_EDGE_FILTER = 3
        const val DEFAULT_EDGE_FILTER = 0

        fun defaultProfile(): TouchProfile = TouchProfile()

        fun fromJson(obj: JSONObject?): TouchProfile {
            if (obj == null) return defaultProfile()
            return TouchProfile(
                isCustom = obj.optBoolean("isCustom", false),
                gameMode = if (obj.optInt("gameMode", 1) != 0) 1 else 0,
                tapSensitivity = obj.optInt("tapSensitivity", DEFAULT_TOUCH_LEVEL).coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
                followPerformance = obj.optInt("followPerformance", DEFAULT_TOUCH_LEVEL).coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
                aimSensitivity = obj.optInt("aimSensitivity", DEFAULT_TOUCH_LEVEL).coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
                tapStability = obj.optInt("tapStability", DEFAULT_TOUCH_LEVEL).coerceIn(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
                edgeFilter = obj.optInt("edgeFilter", DEFAULT_EDGE_FILTER).coerceIn(MIN_EDGE_FILTER, MAX_EDGE_FILTER)
            )
        }
    }
}
