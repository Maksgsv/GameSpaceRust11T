package com.agate.gamebooster.kernel

import android.content.Context
import android.os.Process

object DetachedGuardManager {

    fun startGuard(
        appPid: Int = Process.myPid(),
        batteryFloor: Int = 20,
        batTempLimit: Int = 480,
        socTempLimit: Int = 85000,
        context: Context? = null,
        gamePackage: String? = null,
        appDeathGraceSecs: Int = 90
    ) {
        val batLimitC = if (batTempLimit > 150) batTempLimit / 10.0f else batTempLimit.toFloat()
        val socLimitC = if (socTempLimit > 1000) socTempLimit / 1000.0f else socTempLimit.toFloat()
        RustEngineBridge.startGuardDaemon(
            context = context,
            appPid = appPid,
            batteryFloorPercent = batteryFloor,
            maxBatteryTempC = batLimitC,
            maxSocTempC = socLimitC,
            gamePackage = gamePackage,
            appDeathGraceSecs = appDeathGraceSecs
        )
    }

    fun updateHeartbeat(context: Context? = null) {
        RustEngineBridge.touchHeartbeat(context)
    }

    fun stopGuard() {
        RustEngineBridge.stopGuardDaemon()
    }
}
