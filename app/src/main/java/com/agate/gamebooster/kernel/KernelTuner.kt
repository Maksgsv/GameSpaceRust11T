package com.agate.gamebooster.kernel

import android.content.Context
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.nativecore.RustCore
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.service.LiveLogger
import org.json.JSONObject

class KernelTuner {
    val touch = PanelTouchController()
    val power = PowerController()

    companion object {
        private const val TAG = "KernelTuner"
        internal val tuningStateLock = Any()

        @Volatile
        private var appContext: Context? = null

        fun setAppContext(context: Context?) {
            val ctx = context?.applicationContext ?: context ?: return
            appContext = ctx
            RustEngineBridge.initContext(ctx)
        }

        internal fun getAppContextOrNull(): Context? = appContext

        fun sanitizeRefreshRate(hz: Int): Int =
            if (RustCore.isLoaded) RustCore.nativeConfigNormalizeRefreshRate(hz)
            else if (hz == 60 || hz == 90 || hz == 120) hz else 120

        fun sanitizeSaturation(level: Float): Float =
            if (RustCore.isLoaded) RustCore.nativeConfigNormalizeSaturation(level)
            else if (level.isFinite()) level.coerceIn(1.0f, 2.0f) else 1.0f

        fun buildApplyJsonPayload(
            enableCpuLock: Boolean = true,
            touchProfile: TouchProfile = TouchProfile.defaultProfile(),
            enableBypassCharging: Boolean = true,
            enableThermalBypass: Boolean = true,
            enableFpsgoBypass: Boolean = true,
            perfLevel: String = "extreme",
            refreshRate: Int = 120,
            panelOrientation: Int = 1,
            batteryFloor: Int = 20,
            maxBatTempC: Float = 48.0f,
            saturationBoost: Float = 1.0f
        ): JSONObject {
            val req = buildApplyRequest(
                enableCpuLock, touchProfile, enableBypassCharging, enableThermalBypass, enableFpsgoBypass,
                perfLevel, refreshRate, panelOrientation, batteryFloor, maxBatTempC, saturationBoost
            )
            val built = RustCore.nativeEngineBuildApplyJson(req.toString())
            return RustCore.parseJsonObjectOrNull(built) ?: JSONObject()
        }

        private fun buildApplyRequest(
            enableCpuLock: Boolean,
            touchProfile: TouchProfile,
            enableBypassCharging: Boolean,
            enableThermalBypass: Boolean,
            enableFpsgoBypass: Boolean,
            perfLevel: String,
            refreshRate: Int,
            panelOrientation: Int,
            batteryFloor: Int,
            maxBatTempC: Float,
            saturationBoost: Float
        ) = JSONObject().apply {
            put("enableCpuLock", enableCpuLock)
            put("touchProfile", touchProfile.toJson())
            put("enableBypassCharging", enableBypassCharging)
            put("enableThermalBypass", enableThermalBypass)
            put("enableFpsgoBypass", enableFpsgoBypass)
            put("perfLevel", perfLevel)
            put("refreshRate", refreshRate)
            put("panelOrientation", panelOrientation)
            put("batteryFloor", batteryFloor)
            put("maxBatTempC", if (maxBatTempC.isFinite()) maxBatTempC.toDouble() else 48.0)
            put("saturationBoost", sanitizeSaturation(saturationBoost).toDouble())
        }

        fun ensureSnapshot(context: Context? = null): Boolean {
            setAppContext(context)
            return RustCore.isLoaded && RustCore.nativeEngineEnsureSnapshot()
        }

        fun restoreAllToStock(context: Context? = null): Boolean {
            setAppContext(context)
            return RustCore.isLoaded && RustCore.nativeEngineRestoreAllToStock()
        }
    }

    fun setDisplayRefreshRate(hz: Int, context: Context? = null): Boolean {
        setAppContext(context)
        return RustCore.isLoaded && RustCore.nativeEngineSetRefreshRate(hz)
    }

    fun setDisplaySaturation(level: Float, context: Context? = null): Boolean {
        setAppContext(context)
        val safe = sanitizeSaturation(level)
        val ok = synchronized(tuningStateLock) {
            RustCore.isLoaded && RustCore.nativeKernelSetDisplaySaturation(safe)
        }
        LiveLogger.i(TAG, "setDisplaySaturation($safe) ok=$ok")
        return ok
    }

    fun reconcileStartupState(context: Context): Boolean {
        val appCtx = context.applicationContext ?: context
        setAppContext(appCtx)
        return try {
            synchronized(tuningStateLock) {
                if (!FloatingOverlayService.isRunning && RustCore.isLoaded) {
                    RustCore.nativeSidebarRestoreMultiWindow()
                }
                val activeGame = GameDetectorService.activeGamePackage
                val pendingLaunch = GameDetectorService.pendingManualLaunchPackage
                var persistedSession = GameConfigManager.getActiveSessionPackage(appCtx)
                val standaloneActive = FloatingOverlayService.hasStandaloneTuningActive || GameDetectorService.standaloneTuningActive

                if (activeGame == null &&
                    pendingLaunch == null &&
                    !standaloneActive &&
                    persistedSession != null &&
                    !GameDetectorService.isRunning
                ) {
                    val stillVisible = RootManager.isRootGranted() &&
                        GameDetectorService.isPackageVisibleOrResumedTaskViaRoot(persistedSession)
                    if (!stillVisible) {
                        GameConfigManager.clearActiveSession(appCtx)
                        persistedSession = null
                    }
                }

                if (activeGame != null || pendingLaunch != null || persistedSession != null || standaloneActive) {
                    false
                } else {
                    val reverted = RustCore.isLoaded && RustCore.nativeEngineReconcileStartup(false)
                    if (reverted) {
                        LiveLogger.i(TAG, "Startup reconcile reverted leftover kernel state")
                    }
                    reverted
                }
            }
        } finally {
            GameDetectorService.notifyReconcileCompleted()
        }
    }

    fun applyExtremeMode(
        enableCpuLock: Boolean = true,
        touchProfile: TouchProfile = TouchProfile.defaultProfile(),
        enableBypassCharging: Boolean = true,
        enableThermalBypass: Boolean = true,
        enableFpsgoBypass: Boolean = true,
        enableGyroLock: Boolean = true,
        perfLevel: String = "extreme",
        refreshRate: Int = 120,
        context: Context? = null,
        saturationBoost: Float = 1.0f
    ): Boolean {
        val ctx = context?.applicationContext ?: context ?: appContext
        setAppContext(ctx)
        val orientation = PanelTouchController.resolvePanelOrientation(ctx)
        val prefs = ctx?.let { GameConfigManager.globalPreferences(it) }
        val floor = prefs?.batteryFloorPct ?: 20
        val maxBat = (prefs?.batteryCutoffDeciC ?: 480) / 10.0f
        val safeSat = sanitizeSaturation(saturationBoost)
        val req = buildApplyRequest(
            enableCpuLock, touchProfile, enableBypassCharging, enableThermalBypass, enableFpsgoBypass,
            perfLevel, refreshRate, orientation, floor, maxBat, safeSat
        )
        val ok = synchronized(tuningStateLock) {
            RustCore.isLoaded && RustCore.nativeEngineApplyProfile(req.toString())
        }
        val isEco = GameConfigManager.normalizePerfLevel(perfLevel) == "powersave"
        if (ok && enableGyroLock && !isEco && ctx != null) {
            GyroBoostController.startGameSession(ctx)
        } else {
            GyroBoostController.stopGameSession()
        }
        LiveLogger.i(TAG, "applyProfile level=$perfLevel hz=$refreshRate sat=$safeSat ok=$ok")
        return ok
    }

    fun restoreDefaultMode(context: Context? = null): Boolean {
        setAppContext(context)
        GyroBoostController.stopGameSession()
        val ok = synchronized(tuningStateLock) {
            RustCore.isLoaded && RustCore.nativeEngineRestoreDefaultMode()
        }
        LiveLogger.i(TAG, "restoreDefaultMode ok=$ok")
        return ok
    }

    fun restoreDefaultGovernor(context: Context? = null): Boolean {
        setAppContext(context)
        return RustCore.isLoaded && RustCore.nativeEngineRestoreDefaultGovernor()
    }

    fun setThermalDisabled(disabled: Boolean, context: Context? = null): Boolean {
        setAppContext(context)
        val ok = synchronized(tuningStateLock) {
            RustCore.isLoaded && RustCore.nativeEngineSetThermalDisabled(disabled)
        }
        LiveLogger.i(TAG, "setThermalDisabled($disabled) ok=$ok")
        return ok
    }

    fun restoreThermalDefaults(context: Context? = null): Boolean = setThermalDisabled(false, context)
}
