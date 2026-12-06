package com.agate.gamebooster

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.ui.components.clearAppIconBitmapCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class GameBoosterApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Initializing Agate Game Booster")
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        RootManager.init(isDebuggable)
        RootManager.requestRootAsync { granted ->
            KernelTuner.setAppContext(this@GameBoosterApp)
            if (granted) {
                appScope.launch {
                    UsageMonitorHelper.ensurePermissionsAndCleanLegacy(context = this@GameBoosterApp)
                }
            }
            if (GameConfigManager.isAutoDetectEnabled(this@GameBoosterApp)) {
                GameDetectorService.startMonitoring(this@GameBoosterApp)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            clearAppIconBitmapCache()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        clearAppIconBitmapCache()
    }

    companion object {
        const val TAG = "AgateBooster"
        lateinit var instance: GameBoosterApp
            private set
    }

    init {
        instance = this
    }
}
