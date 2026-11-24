package com.agate.gamebooster

import android.app.Application
import android.util.Log
import com.agate.gamebooster.root.AccessibilityHelper
import com.agate.gamebooster.root.RootManager

class GameBoosterApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Initializing Agate Game Booster (Standalone APK)")
        RootManager.init()
        RootManager.requestRootAsync { granted ->
            if (granted) {
                com.agate.gamebooster.kernel.KernelTuner.setAppContext(this@GameBoosterApp)
                AccessibilityHelper.installAndStartWatchdog()
            }
        }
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
