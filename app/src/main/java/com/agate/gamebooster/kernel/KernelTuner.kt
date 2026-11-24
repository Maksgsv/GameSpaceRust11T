package com.agate.gamebooster.kernel

import android.content.Context
import android.util.Log
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.service.GameSpaceNative

/**
 * Orchestrates Xiaomi 11T kernel tuning sessions through the 100% Rust engine
 * (/data/adb/agate/gamespace_cli + gamespace_guard + libgamespace_agate.so).
 */
class KernelTuner {

    val cpuPpm = CpuPpmController()
    val fpsgo = FpsgoController()
    val thermal = ThermalController()
    val touch = XiaomiTouchController()
    val power = PowerController()

    companion object {
        private const val TAG = "KernelTuner"

        @Volatile
        private var appContext: Context? = null

        fun setAppContext(context: Context) {
            appContext = context.applicationContext
            RustEngineBridge.initContext(context)
            RustEngineBridge.ensureBinariesReady(appContext)
        }

        private fun getValidContext(provided: Context?): Context? {
            return (provided ?: appContext)?.applicationContext
        }
    }

    fun setDisplayRefreshRate(hz: Int, context: Context? = null) {
        val ctx = getValidContext(context)
        if (hz > 0) {
            RustEngineBridge.execCli("refresh $hz", ctx)
        } else {
            RustEngineBridge.execCli("refresh restore", ctx)
        }
    }

    fun reconcileStartupState(context: Context) {
        setAppContext(context)
        if (GameDetectorService.activeGamePackage != null) {
            Log.i(TAG, "Game session currently active (${GameDetectorService.activeGamePackage}); skipping startup reconcile.")
            return
        }

        val activeArg = if (GameDetectorService.activeGamePackage != null) "1" else "0"
        val out = RustEngineBridge.execCliOutput("reconcile $activeArg", context).joinToString("")
        if (out.contains("\"reverted\":true")) {
            GameConfigManager.setTelemetryShieldEnabled(context, false)
            Log.w(TAG, "Reconciled prior dirty state back to stock defaults via Rust engine")
        } else {
            Log.d(TAG, "Startup state is clean. No reconcile needed.")
        }
    }

    fun applyExtremeMode(
        gamePid: Int = 0,
        enableCpuLock: Boolean = true,
        touchProfile: TouchProfile = TouchProfile.PRESET_FPS_EXTREME,
        enableBypassCharging: Boolean = true,
        enableGyroLock: Boolean = true,
        enableThermalBypass: Boolean = true,
        enableFpsgoBypass: Boolean = true,
        perfLevel: String = if (enableCpuLock) "extreme" else "balanced",
        refreshRate: Int = 120,
        context: Context? = null,
        gamePackage: String? = null
    ) {
        val _unused = (gamePid to gamePackage)
        val ctx = getValidContext(context)
        if (ctx != null) {
            setAppContext(ctx)
            KernelSnapshotManager.markTuningApplied(ctx)
        }

        val effectiveLevel = when (perfLevel.lowercase()) {
            "extreme" -> if (enableCpuLock) "extreme" else "balanced"
            "powersave", "battery_saver" -> "powersave"
            else -> "balanced"
        }

        val thermFlag = if (enableThermalBypass && effectiveLevel != "powersave") 1 else 0
        val fpsgoFlag = if (enableFpsgoBypass && effectiveLevel == "extreme") 1 else 0
        val chargeFlag = if (enableBypassCharging) 1 else 0
        val touchFlag = 1
        val hzArg = if (refreshRate > 0) refreshRate else 120

        // Single atomic Rust CLI call handles snapshot -> uclamp -> PPM -> FPSGO -> thermal -> charge-stop -> refresh
        RustEngineBridge.execCli(
            "apply $effectiveLevel $thermFlag $fpsgoFlag $chargeFlag $touchFlag $hzArg",
            ctx
        )

        // Apply exact custom touch profile sliders via /dev/xiaomi-touch ioctl in Rust
        touch.applyTouchProfile(touchProfile, ctx)

        if (enableGyroLock && ctx != null) {
            GyroBoostController.startGameSession(ctx)
        } else {
            GyroBoostController.stopGameSession()
        }

        if (GameSpaceNative.isLoaded) {
            Log.d(TAG, "Rust native telemetry status: ${GameSpaceNative.nativeGetStatusJson()}")
        }
    }

    fun restoreDefaultMode(context: Context? = null) {
        val ctx = getValidContext(context)
        GyroBoostController.stopGameSession()
        RustEngineBridge.stopGuardDaemon()
        RustEngineBridge.execCli("restore", ctx)
        if (ctx != null) {
            KernelSnapshotManager.restoreAllToStock(ctx)
        }
    }
}
