package com.agate.gamebooster.model

import androidx.compose.runtime.Immutable
import org.json.JSONObject

@Immutable
data class AppEntry(
    val packageName: String,
    val appName: String,
    val isAddedToLibrary: Boolean = false,
    val isCpuLockEnabled: Boolean = true,
    val touchProfile: TouchProfile = TouchProfile.defaultProfile(),
    val perfLevel: String = "extreme",
    val refreshRate: Int = 120,
    val isBypassEnabled: Boolean = true,
    val isOverlayEnabled: Boolean = true,
    val isGyroLockEnabled: Boolean = true,
    val isFpsgoDisabled: Boolean = true,
    val saturationBoost: Float = 1.0f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("appName", appName)
        put("isAddedToLibrary", isAddedToLibrary)
        put("isCpuLockEnabled", isCpuLockEnabled)
        put("touchProfile", touchProfile.toJson())
        put("perfLevel", perfLevel)
        put("refreshRate", refreshRate)
        put("isBypassEnabled", isBypassEnabled)
        put("isOverlayEnabled", isOverlayEnabled)
        put("isGyroLockEnabled", isGyroLockEnabled)
        put("isFpsgoDisabled", isFpsgoDisabled)
        put("saturationBoost", saturationBoost.toDouble())
    }
}
