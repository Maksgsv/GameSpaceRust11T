package com.agate.gamebooster.mapping

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.view.WindowManager

object UinputTouchInjector {
    fun resolveWindowManager(context: Context): Pair<Context, WindowManager> {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && display != null) {
            try {
                val winCtx = context.createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                val wm = winCtx.getSystemService(WindowManager::class.java)
                if (wm != null) return winCtx to wm
            } catch (_: Exception) {
            }
        }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return context to wm
    }

    @Suppress("DEPRECATION")
    fun resolveDisplayMetrics(windowManager: WindowManager, context: Context): Triple<Int, Int, Int> {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val rotation = try {
            dm?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        } catch (_: Exception) {
            Surface.ROTATION_0
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val b = windowManager.maximumWindowMetrics.bounds
                if (b.width() > 0 && b.height() > 0) {
                    return Triple(b.width(), b.height(), rotation)
                }
            } catch (_: Exception) {
            }
        }
        val metrics = DisplayMetrics()
        try {
            windowManager.defaultDisplay.getRealMetrics(metrics)
        } catch (_: Exception) {
        }
        return validatedMetrics(metrics.widthPixels, metrics.heightPixels, rotation)
    }

    internal fun validatedMetrics(width: Int, height: Int, rotation: Int): Triple<Int, Int, Int> {
        if (width > 0 && height > 0) return Triple(width, height, rotation)
        return when (rotation) {
            Surface.ROTATION_90, Surface.ROTATION_270 -> Triple(2400, 1080, rotation)
            else -> Triple(1080, 2400, rotation)
        }
    }
}
