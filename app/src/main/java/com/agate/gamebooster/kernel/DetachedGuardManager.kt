package com.agate.gamebooster.kernel

import android.content.Context
import android.os.Process

object DetachedGuardManager {
    internal fun deciCToCelsius(deciC: Int): Float = deciC / 10.0f
    internal fun milliCToCelsius(milliC: Int): Float = milliC / 1000.0f

    fun startGuard(
        appPid: Int = Process.myPid(),
        batteryFloor: Int = 20,
        batTempLimit: Int = 480,
        socTempLimit: Int = 85000,
        context: Context? = null,
        gamePackage: String? = null,
        appDeathGraceSecs: Int = 90
    ): Boolean = startGuardCelsius(
        appPid = appPid,
        batteryFloor = batteryFloor,
        batTempLimitC = deciCToCelsius(batTempLimit),
        socTempLimitC = milliCToCelsius(socTempLimit),
        context = context,
        gamePackage = gamePackage,
        appDeathGraceSecs = appDeathGraceSecs
    )

    fun startGuardCelsius(
        appPid: Int = Process.myPid(),
        batteryFloor: Int = 20,
        batTempLimitC: Float = 48.0f,
        socTempLimitC: Float = 85.0f,
        context: Context? = null,
        gamePackage: String? = null,
        appDeathGraceSecs: Int = 90
    ): Boolean = RustEngineBridge.startGuardDaemon(
        appPid = appPid,
        batteryFloorPercent = batteryFloor,
        maxBatteryTempC = batTempLimitC,
        maxSocTempC = socTempLimitC,
        context = context,
        gamePackage = gamePackage,
        appDeathGraceSecs = appDeathGraceSecs
    )

    fun updateHeartbeat(context: Context? = null): Boolean =
        RustEngineBridge.touchHeartbeat(context)

    fun stopGuard(): Boolean = RustEngineBridge.stopGuardDaemon()
}
