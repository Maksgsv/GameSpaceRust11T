package com.agate.gamebooster.ui

import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.root.AccessibilityHelper
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.ui.screens.DashboardScreen
import com.agate.gamebooster.ui.theme.AospBg
import com.agate.gamebooster.ui.theme.GameBoosterTheme
import com.agate.gamebooster.ui.theme.ThemeManager

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        // Lock display orientation to horizontal / landscape only
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        // Initialize root access on launch and ensure clean baseline snapshot
        RootManager.init()
        com.agate.gamebooster.kernel.KernelSnapshotManager.ensureSnapshot(this)
        KernelTuner().reconcileStartupState(this)
        ThemeManager.init(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        applyFullscreenMode()

        setContent {
            GameBoosterTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = AospBg
                ) {
                    DashboardScreen()
                }
            }
        }
    }

    private fun applyFullscreenMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullscreenMode()
        }
    }

    override fun onResume() {
        super.onResume()
        applyFullscreenMode()
        if (RootManager.isRootGranted()) {
            AccessibilityHelper.installAndStartWatchdog()
        }
    }
}
