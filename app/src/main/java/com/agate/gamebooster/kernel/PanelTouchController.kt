package com.agate.gamebooster.kernel

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.nativecore.RustCore

class PanelTouchController {
    companion object {
        fun resolvePanelOrientation(context: Context?): Int {
            if (context == null) return Surface.ROTATION_90
            return try {
                val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                val rot = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
                when (rot) {
                    Surface.ROTATION_0 -> 0
                    Surface.ROTATION_90 -> 1
                    Surface.ROTATION_180 -> 2
                    Surface.ROTATION_270 -> 3
                    else -> 1
                }
            } catch (_: Exception) {
                1
            }
        }

        fun formatOrientationLabel(orientation: Int): String {
            if (RustCore.isLoaded) {
                val s = RustCore.nativeEngineFormatOrientationLabel(orientation)
                if (s.isNotEmpty()) return s
            }
            return when (orientation.coerceIn(0, 3)) {
                0 -> "Portrait 0 (Mode 8 = 0)"
                1 -> "Landscape 90 (Mode 8 = 1)"
                2 -> "Portrait 180 (Mode 8 = 2)"
                else -> "Landscape 270 (Mode 8 = 3)"
            }
        }
    }

    fun setPanelOrientation(orientation: Int, context: Context? = null): Boolean {
        RustEngineBridge.initContext(context)
        return RustCore.isLoaded && RustCore.nativeEngineSetPanelOrientation(orientation)
    }

    fun applyTouchProfile(
        profile: TouchProfile,
        context: Context? = null,
        orientationOverride: Int? = null
    ): Boolean {
        RustEngineBridge.initContext(context)
        val orient = (orientationOverride ?: resolvePanelOrientation(context)).coerceIn(0, 3)
        return RustCore.isLoaded && RustCore.nativeEngineApplyTouchProfile(profile.toJson().toString(), orient)
    }
}
