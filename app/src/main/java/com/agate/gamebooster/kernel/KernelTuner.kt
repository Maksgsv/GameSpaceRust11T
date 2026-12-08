package com.agate.gamebooster.kernel

import android.content.Context
import android.util.Log
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.service.LiveLogger
import org.json.JSONObject
import java.util.Locale

class KernelTuner {

    val touch = PanelTouchController()
    val power = PowerController()

    companion object {
        private const val TAG = "KernelTuner"
        internal val tuningStateLock = Any()

        @Volatile
        private var appContext: Context? = null

        fun setAppContext(context: Context) {
            appContext = context.applicationContext
            RustEngineBridge.initContext(context)
        }

        internal fun getAppContextOrNull(): Context? = appContext

        private fun getValidContext(provided: Context?): Context? {
            return (provided ?: appContext)?.applicationContext
        }

        internal fun sanitizeRefreshRate(hz: Int): Int =
            if (hz == 60 || hz == 90 || hz == 120) hz else 120

        internal fun parseReconcileReverted(outputLines: List<String>): Boolean {
            val jsonLine = RustEngineBridge.extractLastJsonLine(outputLines) ?: return false
            return try {
                JSONObject(jsonLine).optBoolean("reverted", false)
            } catch (_: Exception) {
                false
            }
        }

        internal fun buildApplyJsonPayload(
            enableCpuLock: Boolean,
            touchProfile: TouchProfile,
            enableBypassCharging: Boolean,
            enableThermalBypass: Boolean,
            enableFpsgoBypass: Boolean,
            perfLevel: String,
            refreshRate: Int,
            panelOrientation: Int,
            batteryFloor: Int,
            maxBatTempC: Float
        ): JSONObject {
            val rustLevel = when (perfLevel.trim().lowercase(Locale.ROOT)) {
                "extreme" -> if (enableCpuLock) "Extreme" else "Balanced"
                "powersave", "battery_saver" -> "BatterySaver"
                else -> "Balanced"
            }
            val isBatterySaver = (rustLevel == "BatterySaver")
            val effTouch = touchProfile.effective()
            val safeFloor = batteryFloor.coerceIn(10, 50)
            val safeBatTempC = PowerController.sanitizeMaxBatteryTempC(maxBatTempC)
            val safeRefreshRate = sanitizeRefreshRate(refreshRate)

            val touchPresetJson = JSONObject().apply {
                put("name", effTouch.modeLabel)
                put("game_mode", effTouch.gameMode != 0)
                put("tap_sensitivity", effTouch.tapSensitivity)
                put("follow_response", effTouch.followPerformance)
                put("aim_sensitivity", effTouch.aimSensitivity)
                put("tap_stability", effTouch.tapStability)
                put("edge_filter", effTouch.edgeFilter)
                put("panel_orientation", panelOrientation.coerceIn(0, 3))
            }

            return JSONObject().apply {
                put("level", rustLevel)
                put("thermal_bypass", enableThermalBypass && !isBatterySaver)
                put("fpsgo_off", enableFpsgoBypass && !isBatterySaver)
                put("charge_stop", enableBypassCharging && !isBatterySaver)
                put("touch_boost", !isBatterySaver)
                put("touch_preset", touchPresetJson)
                put("target_refresh_rate", safeRefreshRate)
                put("battery_floor_percent", safeFloor)
                put("max_battery_temp_c", safeBatTempC.toDouble())
            }
        }

        fun ensureSnapshot(context: Context): Boolean {
            if (!RustEngineBridge.ensureBinariesReady(context)) return false
            val ok = RustEngineBridge.execCliArgs("snapshot", context = context)
            if (!ok) {
                Log.w(TAG, "Native kernel snapshot command returned false")
            }
            return ok
        }

        fun restoreAllToStock(context: Context): Boolean {
            val ok = RustEngineBridge.execCliArgs("restore", context = context)
            Log.i(TAG, "Restored all kernel subsystems to stock baseline via Rust engine: ok=$ok")
            return ok
        }
    }

    fun setDisplayRefreshRate(hz: Int, context: Context? = null): Boolean {
        val ctx = getValidContext(context)
        return synchronized(tuningStateLock) {
            if (hz > 0) {
                val safeHz = sanitizeRefreshRate(hz)
                RustEngineBridge.execCliArgs("refresh", safeHz.toString(), context = ctx)
            } else {
                RustEngineBridge.execCliArgs("refresh", "restore", context = ctx)
            }
        }
    }

    fun reconcileStartupState(context: Context): Boolean {
        setAppContext(context)
        val appCtx = context.applicationContext
        try {
            synchronized(tuningStateLock) {
                val activeGame = GameDetectorService.activeGamePackage
                val pendingLaunch = GameDetectorService.pendingManualLaunchPackage
                var persistedSession = GameConfigManager.getActiveSessionPackage(appCtx)
                val standaloneActive = FloatingOverlayService.hasStandaloneTuningActive
                if (activeGame == null &&
                    pendingLaunch == null &&
                    !standaloneActive &&
                    persistedSession != null &&
                    !GameDetectorService.isRunning
                ) {
                    val stillVisible = RootManager.isRootGranted() &&
                        GameDetectorService.isPackageVisibleOrResumedTaskViaRoot(persistedSession)
                    if (!stillVisible) {
                        Log.i(
                            TAG,
                            "Clearing stale persisted session '$persistedSession' (detector stopped and task not visible)"
                        )
                        GameConfigManager.clearActiveSession(appCtx)
                        persistedSession = null
                    }
                }
                if (activeGame != null || pendingLaunch != null || persistedSession != null || standaloneActive) {
                    Log.i(
                        TAG,
                        "Session active/launching/persisted (active=$activeGame, pending=$pendingLaunch, persisted=$persistedSession, standalone=$standaloneActive); skipping startup reconcile."
                    )
                    return false
                }

                val out = RustEngineBridge.execCliArgsOutput("reconcile", "0", context = appCtx)
                val reverted = parseReconcileReverted(out)
                if (reverted) {
                    // Rust restore_default_mode() does not alter Android diagnostic settings keys,
                    // so telemetryShieldEnabled preference must stay intact.
                    Log.w(TAG, "Reconciled prior dirty state back to stock defaults via Rust engine")
                    LiveLogger.i(TAG, "reconcileStartupState reverted dirty kernel state")
                } else {
                    Log.d(TAG, "Startup state is clean. No reconcile needed.")
                }
                return reverted
            }
        } finally {
            GameDetectorService.notifyReconcileCompleted()
        }
    }

    fun applyExtremeMode(
        enableCpuLock: Boolean = true,
        touchProfile: TouchProfile = TouchProfile.defaultProfile(),
        enableBypassCharging: Boolean = true,
        enableGyroLock: Boolean = true,
        enableThermalBypass: Boolean = true,
        enableFpsgoBypass: Boolean = true,
        perfLevel: String = if (enableCpuLock) "extreme" else "balanced",
        refreshRate: Int = 120,
        context: Context? = null
    ): Boolean {
        val ctx = getValidContext(context)
        if (ctx != null) {
            setAppContext(ctx)
        }

        val panelOrientation = PanelTouchController.resolvePanelOrientation(ctx)
        val batteryFloor = ctx?.let { GameConfigManager.getBatteryProtectionFloor(it) } ?: 20
        val maxBatTempC = ctx?.let { GameConfigManager.getThermalThresholdBattery(it) / 10.0f } ?: 48.0f

        val tuningJson = buildApplyJsonPayload(
            enableCpuLock = enableCpuLock,
            touchProfile = touchProfile,
            enableBypassCharging = enableBypassCharging,
            enableThermalBypass = enableThermalBypass,
            enableFpsgoBypass = enableFpsgoBypass,
            perfLevel = perfLevel,
            refreshRate = refreshRate,
            panelOrientation = panelOrientation,
            batteryFloor = batteryFloor,
            maxBatTempC = maxBatTempC
        )
        val rustLevel = tuningJson.optString("level", "Balanced")
        val isBatterySaver = (rustLevel == "BatterySaver")

        val applied = synchronized(tuningStateLock) {
            val ok = RustEngineBridge.execCliArgs("apply-json", tuningJson.toString(), context = ctx)
            if (!ok) {
                Log.w(TAG, "apply-json returned false for level=$rustLevel")
            }
            ok
        }
        LiveLogger.i(TAG, "applyExtremeMode level=$rustLevel thermalOff=$enableThermalBypass ok=$applied")

        if (enableGyroLock && !isBatterySaver && ctx != null) {
            GyroBoostController.startGameSession(ctx)
        } else {
            GyroBoostController.stopGameSession()
        }
        return applied
    }

    fun restoreDefaultMode(context: Context? = null): Boolean {
        val ctx = getValidContext(context)
        GyroBoostController.stopGameSession()
        return synchronized(tuningStateLock) {
            val restored = if (ctx != null) {
                restoreAllToStock(ctx)
            } else {
                RustEngineBridge.execCliArgs("restore")
            }
            if (restored) {
                RustEngineBridge.stopGuardDaemon()
            } else {
                Log.w(TAG, "Stock restore failed; keeping guard daemon armed for safety fallback")
            }
            LiveLogger.i(TAG, "restoreDefaultMode restored=$restored")
            restored
        }
    }

    fun restoreDefaultGovernor(context: Context? = null): Boolean {
        val ctx = getValidContext(context)
        // Attempt both restores unconditionally so a uclamp failure never skips PPM restoration.
        val uclampOk = RustEngineBridge.execCliArgs("uclamp", "restore", context = ctx)
        val ppmOk = RustEngineBridge.execCliArgs("ppm", "restore", context = ctx)
        return uclampOk && ppmOk
    }

    fun setThermalDisabled(disabled: Boolean, context: Context? = null): Boolean {
        val ctx = getValidContext(context)
        val ok = synchronized(tuningStateLock) {
            RustEngineBridge.execCliArgs("thermal", if (disabled) "on" else "off", context = ctx)
        }
        LiveLogger.i(TAG, "setThermalDisabled($disabled) -> $ok")
        return ok
    }

    fun restoreThermalDefaults(context: Context? = null): Boolean {
        return RustEngineBridge.execCliArgs("thermal", "off", context = getValidContext(context))
    }
}
