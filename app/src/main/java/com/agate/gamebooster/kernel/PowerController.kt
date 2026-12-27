package com.agate.gamebooster.kernel

import com.agate.gamebooster.nativecore.RustCore
import org.json.JSONObject

class PowerController {
    companion object {
        internal fun shouldTripFromStatusJson(
            status: JSONObject?,
            floor: Int = 20,
            maxBatteryTempC: Float = 48.0f
        ): Boolean {
            if (!RustCore.isLoaded) return status == null
            return RustCore.nativePowerShouldTripFromStatusJson(
                status?.toString() ?: "",
                floor,
                maxBatteryTempC
            )
        }
    }

    fun setBypassCharging(
        enable: Boolean,
        floor: Int = 20,
        maxBatteryTempC: Float = 48.0f
    ): Boolean {
        if (!RustCore.isLoaded) return false
        return RustCore.nativePowerSetBypassCharging(enable, floor, maxBatteryTempC)
    }

    fun restoreNormalCharging(): Boolean =
        RustCore.isLoaded && RustCore.nativePowerRestoreNormalCharging()

    fun checkAndEnforceFloor(
        floor: Int = 20,
        maxBatteryTempC: Float = 48.0f,
        prefetchedStatus: JSONObject? = null,
        hasPrefetchedStatus: Boolean = prefetchedStatus != null
    ): Boolean {
        if (!RustCore.isLoaded) return false
        return RustCore.nativePowerCheckAndEnforceFloor(
            floor,
            maxBatteryTempC,
            prefetchedStatus?.toString() ?: "",
            hasPrefetchedStatus
        )
    }

    fun isBypassActive(): Boolean =
        RustCore.isLoaded && RustCore.nativePowerIsBypassActive()

    fun getBatteryCapacity(): Int =
        if (RustCore.isLoaded) RustCore.nativePowerGetBatteryCapacity() else -1
}
