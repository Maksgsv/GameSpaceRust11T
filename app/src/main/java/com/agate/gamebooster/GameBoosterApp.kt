package com.agate.gamebooster

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.service.LiveLogger
import com.agate.gamebooster.ui.components.clearAppIconBitmapCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class GameBoosterApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        LiveLogger.init(this)
        Log.i(TAG, "Initializing Agate Game Booster")
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        KernelTuner.setAppContext(this)
        RootManager.init(isDebuggable)
        RootManager.requestRootAsync { granted ->
            if (granted) {
                appScope.launch {
                    try {
                        RustEngineBridge.ensureBinariesReady(this@GameBoosterApp)
                        UsageMonitorHelper.ensurePermissionsAndCleanLegacy(context = this@GameBoosterApp)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "Startup root initialization failed: ${e.message}")
                    }
                }
            }
            if (GameConfigManager.isAutoDetectEnabled(this@GameBoosterApp) && !GameDetectorService.isRunning) {
                GameDetectorService.startMonitoring(this@GameBoosterApp)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        LiveLogger.w(TAG, "onTrimMemory level=$level")
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            clearAppIconBitmapCache()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        LiveLogger.w(TAG, "onLowMemory")
        clearAppIconBitmapCache()
    }

    companion object {
        const val TAG = "AgateBooster"
    }
}
