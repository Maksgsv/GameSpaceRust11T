package com.agate.gamebooster

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.pm.ApplicationInfo
import android.util.Log
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.nativecore.RustCore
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

    companion object {
        const val TAG = "AgateBooster"
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        RustCore.ensureBootstrapped(this, isDebuggable)
        GameConfigManager.migrateLegacySharedPreferencesIfNeeded(this)
        LiveLogger.init(this)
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
                        Log.w(TAG, "Root bootstrap error: ${e.message}")
                    }
                }
            }
            if (GameConfigManager.isAutoDetectEnabled(this) && !GameDetectorService.isRunning) {
                GameDetectorService.startMonitoring(this)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        LiveLogger.w(TAG, "onTrimMemory level=$level")
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            clearAppIconBitmapCache()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        LiveLogger.w(TAG, "onLowMemory clearing icon cache")
        clearAppIconBitmapCache()
    }
}
