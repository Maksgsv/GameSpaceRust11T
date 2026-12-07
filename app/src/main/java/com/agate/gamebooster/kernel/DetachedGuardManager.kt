package com.agate.gamebooster.kernel

import android.content.Context
import android.os.Process

object DetachedGuardManager {

    internal fun deciCToCelsius(deciC: Int): Float = deciC / 10.0f

    internal fun milliCToCelsius(milliC: Int): Float = milliC / 1000.0f

    /**
     * Starts or reloads the detached native guard daemon.
     *
     * @param batTempLimit Battery thermal cutoff in **deci-degrees Celsius** (e.g. `480` = `48.0°C`).
     * @param socTempLimit SoC thermal cutoff in **milli-degrees Celsius** (e.g. `85000` = `85.0°C`).
     * @return `true` when the newly spawned daemon passes liveness verification.
     */
    fun startGuard(
        appPid: Int = Process.myPid(),
        batteryFloor: Int = 20,
        batTempLimit: Int = 480,
        socTempLimit: Int = 85000,
        context: Context? = null,
        gamePackage: String? = null,
        appDeathGraceSecs: Int = 90
    ): Boolean {
        return startGuardCelsius(
            appPid = appPid,
            batteryFloor = batteryFloor,
            maxBatteryTempC = deciCToCelsius(batTempLimit),
            maxSocTempC = milliCToCelsius(socTempLimit),
            context = context,
            gamePackage = gamePackage,
            appDeathGraceSecs = appDeathGraceSecs
        )
    }

    fun startGuardCelsius(
        appPid: Int = Process.myPid(),
        batteryFloor: Int = 20,
        maxBatteryTempC: Float = 48.0f,
        maxSocTempC: Float = 85.0f,
        context: Context? = null,
        gamePackage: String? = null,
        appDeathGraceSecs: Int = 90
    ): Boolean {
        return RustEngineBridge.startGuardDaemon(
            context = context,
            appPid = appPid,
            batteryFloorPercent = batteryFloor,
            maxBatteryTempC = maxBatteryTempC,
            maxSocTempC = maxSocTempC,
            gamePackage = gamePackage,
            appDeathGraceSecs = appDeathGraceSecs
        )
    }

    fun updateHeartbeat(context: Context? = null): Boolean {
        return RustEngineBridge.touchHeartbeat(context)
    }

    fun stopGuard(): Boolean {
        return RustEngineBridge.stopGuardDaemon()
    }
}
