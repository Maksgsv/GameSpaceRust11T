package com.agate.gamebooster.model

import android.graphics.drawable.Drawable

data class AppEntry(
    val packageName: String,
    val appName: String,
    val icon: Drawable? = null,
    val isAddedToLibrary: Boolean = false,
    val isCpuLockEnabled: Boolean = true,
    val touchProfileName: String = TouchProfile.PRESET_FPS_EXTREME.name,
    val perfLevel: String = "extreme", // "extreme", "balanced", "powersave"
    val refreshRate: Int = 120, // 120, 90, 60
    val isBypassEnabled: Boolean = true,
    val isOverlayEnabled: Boolean = true,
    val isGyroLockEnabled: Boolean = true,
    val isFpsgoDisabled: Boolean = true,
    val isBoostEnabled: Boolean = isAddedToLibrary
)
