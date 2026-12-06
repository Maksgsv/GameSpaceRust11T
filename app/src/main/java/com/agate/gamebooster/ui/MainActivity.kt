package com.agate.gamebooster.ui

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.util.Log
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
import androidx.lifecycle.lifecycleScope
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.ui.screens.DashboardScreen
import com.agate.gamebooster.ui.theme.GameBoosterTheme
import com.agate.gamebooster.ui.theme.ThemeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var hasReconciledStartup = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        RootManager.init(isDebuggable)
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
                    color = androidx.compose.material3.MaterialTheme.colorScheme.background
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
        val appCtx = applicationContext
        if (RootManager.isRootGranted()) {
            onRootAvailable()
        } else {
            RootManager.requestRootAsync { granted ->
                if (granted) {
                    if (!isFinishing && !isDestroyed) {
                        onRootAvailable()
                    }
                } else if (GameConfigManager.isAutoDetectEnabled(appCtx) && !GameDetectorService.isRunning) {
                    GameDetectorService.startMonitoring(appCtx)
                }
            }
        }
    }

    private fun onRootAvailable() {
        val appCtx = applicationContext
        val shouldReconcile = !hasReconciledStartup
        hasReconciledStartup = true
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                UsageMonitorHelper.ensurePermissionsAndCleanLegacy(context = appCtx)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "ensurePermissionsAndCleanLegacy failed: ${e.message}")
            }
            if (shouldReconcile) {
                try {
                    KernelTuner().reconcileStartupState(appCtx)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "reconcileStartupState failed: ${e.message}")
                }
            }
        }
        if (GameConfigManager.isAutoDetectEnabled(appCtx) && !GameDetectorService.isRunning) {
            GameDetectorService.startMonitoring(appCtx)
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
