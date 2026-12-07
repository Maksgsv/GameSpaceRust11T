package com.agate.gamebooster.ui

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.ui.screens.DashboardScreen
import com.agate.gamebooster.ui.screens.dashboard.DashboardViewModel
import com.agate.gamebooster.ui.theme.GameBoosterTheme
import com.agate.gamebooster.ui.theme.ThemeManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var dashboardViewModel: DashboardViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        RootManager.init(isDebuggable)
        ThemeManager.init(this)

        dashboardViewModel = ViewModelProvider(
            this,
            DashboardViewModel.Factory(applicationContext)
        )[DashboardViewModel::class.java]

        if (savedInstanceState != null && savedInstanceState.containsKey(KEY_SELECTED_TAB)) {
            dashboardViewModel.stateHolder.selectTab(savedInstanceState.getInt(KEY_SELECTED_TAB, 0))
        }

        window.attributes.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

        applyFullscreenMode()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                RootManager.rootState.collect { granted ->
                    if (granted == true && !dashboardViewModel.hasReconciledStartup) {
                        onRootAvailable()
                    }
                }
            }
        }

        setContent {
            GameBoosterTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    DashboardScreen(stateHolder = dashboardViewModel.stateHolder)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::dashboardViewModel.isInitialized) {
            outState.putInt(KEY_SELECTED_TAB, dashboardViewModel.stateHolder.uiState.value.selectedTab)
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
        val rootState = RootManager.rootState.value
        when {
            rootState == true -> {
                if (!dashboardViewModel.hasReconciledStartup) {
                    onRootAvailable()
                }
            }
            rootState == null && !dashboardViewModel.hasRequestedInitialRoot -> {
                dashboardViewModel.hasRequestedInitialRoot = true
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
            rootState == false -> {
                if (GameConfigManager.isAutoDetectEnabled(appCtx) && !GameDetectorService.isRunning) {
                    GameDetectorService.startMonitoring(appCtx)
                }
            }
        }
    }

    private fun onRootAvailable() {
        val appCtx = applicationContext
        val shouldReconcile = !dashboardViewModel.hasReconciledStartup
        dashboardViewModel.hasReconciledStartup = true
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
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        dashboardViewModel.stateHolder.refreshPrefs()
                    }
                }
            }
        }
        if (GameConfigManager.isAutoDetectEnabled(appCtx) && !GameDetectorService.isRunning) {
            GameDetectorService.startMonitoring(appCtx)
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val KEY_SELECTED_TAB = "selected_tab"
    }
}
