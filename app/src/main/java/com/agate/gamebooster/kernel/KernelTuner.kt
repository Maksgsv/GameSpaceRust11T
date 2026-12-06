package com.agate.gamebooster.kernel

import android.content.Context
import android.util.Log
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.service.GameDetectorService
import org.json.JSONObject

class KernelTuner {

    val cpuPpm = CpuPpmController()
    val thermal = ThermalController()
    val touch = PanelTouchController()
    val power = PowerController()

    companion object {
        private const val TAG = "KernelTuner"

        @Volatile
        private var appContext: Context? = null

        fun setAppContext(context: Context) {
            appContext = context.applicationContext
            RustEngineBridge.initContext(context)
        }

        private fun getValidContext(provided: Context?): Context? {
            return (provided ?: appContext)?.applicationContext
        }

        internal fun sanitizeRefreshRate(hz: Int): Int =
            if (hz == 60 || hz == 90 || hz == 120) hz else 120
    }

    fun setDisplayRefreshRate(hz: Int, context: Context? = null) {
        val ctx = getValidContext(context)
        if (hz > 0) {
            val safeHz = sanitizeRefreshRate(hz)
            RustEngineBridge.execCliArgs("refresh", safeHz.toString(), context = ctx)
        } else {
            RustEngineBridge.execCliArgs("refresh", "restore", context = ctx)
        }
    }

    fun reconcileStartupState(context: Context) {
        setAppContext(context)
        val activeGame = GameDetectorService.activeGamePackage
        val pendingLaunch = GameDetectorService.pendingManualLaunchPackage
        if (activeGame != null || pendingLaunch != null) {
            Log.i(
                TAG,
                "Game session active or launching (active=$activeGame, pending=$pendingLaunch); skipping startup reconcile."
            )
            return
        }

        val out = RustEngineBridge.execCliArgsOutput("reconcile", "0", context = context).joinToString("").trim()
        val reverted = try {
            out.isNotEmpty() && JSONObject(out).optBoolean("reverted", false)
        } catch (_: Exception) {
            false
        }
        if (reverted) {
            GameConfigManager.setTelemetryShieldEnabled(context, false)
            Log.w(TAG, "Reconciled prior dirty state back to stock defaults via Rust engine")
        } else {
            Log.d(TAG, "Startup state is clean. No reconcile needed.")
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
    ) {
        val ctx = getValidContext(context)
        if (ctx != null) {
            setAppContext(ctx)
        }

        val rustLevel = when (perfLevel.lowercase()) {
            "extreme" -> if (enableCpuLock) "Extreme" else "Balanced"
            "powersave", "battery_saver" -> "BatterySaver"
            else -> "Balanced"
        }

        val isBatterySaver = (rustLevel == "BatterySaver")
        val effTouch = touchProfile.effective()
        val panelOrientation = PanelTouchController.resolvePanelOrientation(ctx)
        val batteryFloor = ctx?.let { GameConfigManager.getBatteryProtectionFloor(it) } ?: 20
        val maxBatTempC = ctx?.let { GameConfigManager.getThermalThresholdBattery(it) / 10.0f } ?: 48.0f

        val touchPresetJson = JSONObject().apply {
            put("name", effTouch.modeLabel)
            put("game_mode", effTouch.gameMode != 0)
            put("tap_sensitivity", effTouch.tapSensitivity)
            put("follow_response", effTouch.followPerformance)
            put("aim_sensitivity", effTouch.aimSensitivity)
            put("tap_stability", effTouch.tapStability)
            put("edge_filter", effTouch.edgeFilter)
            put("panel_orientation", panelOrientation)
        }

        val safeRefreshRate = sanitizeRefreshRate(refreshRate)
        val tuningJson = JSONObject().apply {
            put("level", rustLevel)
            put("thermal_bypass", enableThermalBypass && !isBatterySaver)
            put("fpsgo_off", enableFpsgoBypass && !isBatterySaver)
            put("charge_stop", enableBypassCharging && !isBatterySaver)
            put("touch_boost", !isBatterySaver)
            put("touch_preset", touchPresetJson)
            put("target_refresh_rate", safeRefreshRate)
            put("battery_floor_percent", batteryFloor)
            put("max_battery_temp_c", maxBatTempC.toDouble())
        }

        val applied = RustEngineBridge.execCliArgs("apply-json", tuningJson.toString(), context = ctx)
        if (applied) {
            if (ctx != null) {
                KernelSnapshotManager.markTuningApplied(ctx)
            }
        } else {
            Log.w(TAG, "apply-json returned false for level=$rustLevel")
        }

        if (enableGyroLock && !isBatterySaver && ctx != null) {
            GyroBoostController.startGameSession(ctx)
        } else {
            GyroBoostController.stopGameSession()
        }
    }

    fun restoreDefaultMode(context: Context? = null): Boolean {
        val ctx = getValidContext(context)
        GyroBoostController.stopGameSession()
        val restored = if (ctx != null) {
            KernelSnapshotManager.restoreAllToStock(ctx)
        } else {
            RustEngineBridge.execCliArgs("restore")
        }
        if (restored) {
            RustEngineBridge.stopGuardDaemon()
        } else {
            Log.w(TAG, "Stock restore failed; keeping guard daemon armed for safety fallback")
        }
        return restored
    }
}
