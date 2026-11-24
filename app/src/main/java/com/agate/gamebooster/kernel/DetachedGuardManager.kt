package com.agate.gamebooster.kernel

import android.content.Context
import android.os.Process

/**
 * Manages the detached Rust watchdog binary (/data/adb/agate/gamespace_guard)
 * that protects thermal ceilings, battery floor, and auto-reverts if the app dies.
 */
object DetachedGuardManager {

    fun installGuardScript(context: Context? = null) {
        RustEngineBridge.ensureBinariesReady(context)
    }

    fun startGuard(
        appPid: Int = Process.myPid(),
        batteryFloor: Int = 20,
        batTempLimit: Int = 480,
        socTempLimit: Int = 85000,
        context: Context? = null
    ) {
        val _unused = appPid
        val batLimitC = if (batTempLimit > 150) batTempLimit / 10.0f else batTempLimit.toFloat()
        val socLimitC = if (socTempLimit > 1000) socTempLimit / 1000.0f else socTempLimit.toFloat()
        RustEngineBridge.startGuardDaemon(
            context = context,
            batteryFloorPercent = batteryFloor,
            maxBatteryTempC = batLimitC,
            maxSocTempC = socLimitC
        )
    }

    fun updateHeartbeat(context: Context? = null) {
        RustEngineBridge.touchHeartbeat(context)
    }

    fun stopGuard() {
        RustEngineBridge.stopGuardDaemon()
    }
}
