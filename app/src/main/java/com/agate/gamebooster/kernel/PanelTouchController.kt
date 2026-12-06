package com.agate.gamebooster.kernel

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import android.view.Surface
import com.agate.gamebooster.model.TouchProfile

class PanelTouchController {

    companion object {
        private const val TAG = "PanelTouchController"

        fun resolvePanelOrientation(context: Context?): Int {
            if (context == null) return Surface.ROTATION_90
            return try {
                val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                when (dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation) {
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
            return when (orientation.coerceIn(0, 3)) {
                1 -> "Landscape 90 (Mode 8 = 1)"
                2 -> "Portrait 180 (Mode 8 = 2)"
                3 -> "Landscape 270 (Mode 8 = 3)"
                else -> "Portrait 0 (Mode 8 = 0)"
            }
        }
    }

    fun setPanelOrientation(orientation: Int, context: Context? = null): Boolean {
        val clamped = orientation.coerceIn(0, 3)
        val ok = RustEngineBridge.execCliArgs("touch", "orientation", clamped.toString(), context = context)
        Log.d(TAG, "Updated touch panel orientation (mode 8) = $clamped (ok=$ok)")
        return ok
    }

    fun applyTouchProfile(
        profile: TouchProfile,
        context: Context? = null,
        orientationOverride: Int? = null
    ) {
        val eff = profile.effective()
        val game = if (eff.gameMode != 0) 1 else 0
        val orientation = (orientationOverride ?: resolvePanelOrientation(context)).coerceIn(0, 3)

        val ok = RustEngineBridge.execCliArgs(
            "touch", "apply",
            game.toString(),
            eff.tapSensitivity.toString(),
            eff.followPerformance.toString(),
            eff.aimSensitivity.toString(),
            eff.tapStability.toString(),
            eff.edgeFilter.toString(),
            orientation.toString(),
            context = context
        )
        Log.i(
            TAG,
            "Applied touch profile '${eff.modeLabel}' via native ioctl (tap=${eff.tapSensitivity}, follow=${eff.followPerformance}, aim=${eff.aimSensitivity}, stab=${eff.tapStability}, edge=${eff.edgeFilter}, orient=$orientation): ok=$ok"
        )
    }
}
