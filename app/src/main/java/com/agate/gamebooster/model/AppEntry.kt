package com.agate.gamebooster.model

import android.graphics.drawable.Drawable

data class AppEntry(
    val packageName: String,
    val appName: String,
    val icon: Drawable? = null,
    val isAddedToLibrary: Boolean = false,
    val isCpuLockEnabled: Boolean = true,
    val touchProfile: TouchProfile = TouchProfile.defaultProfile(),
    val perfLevel: String = "extreme",
    val refreshRate: Int = 120,
    val isBypassEnabled: Boolean = true,
    val isOverlayEnabled: Boolean = true,
    val isGyroLockEnabled: Boolean = true,
    val isFpsgoDisabled: Boolean = true
)
