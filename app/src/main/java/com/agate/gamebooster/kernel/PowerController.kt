package com.agate.gamebooster.kernel

import com.agate.gamebooster.service.GameSpaceNative
import org.json.JSONObject
import java.util.Locale

class PowerController {

    fun setBypassCharging(
        enable: Boolean,
        floor: Int = 20,
        maxBatteryTempC: Float = 48.0f
    ): Boolean {
        val safeFloor = floor.coerceIn(10, 50)
        val safeBatMax = sanitizeMaxBatteryTempC(maxBatteryTempC)
        if (!enable) {
            RustEngineBridge.execCliArgs("charge-stop", "off")
            return isBypassActive()
        }
        val cap = getBatteryCapacity()
        if (cap !in 0..100 || cap <= safeFloor) {
            RustEngineBridge.execCliArgs("charge-stop", "off")
            return false
        }
        val batArg = String.format(Locale.US, "%.1f", safeBatMax)
        val out = RustEngineBridge.execCliArgsOutput(
            "charge-stop",
            "on",
            safeFloor.toString(),
            batArg
        ).joinToString("").trim()
        return try {
            out.isNotEmpty() && JSONObject(out).optBoolean("engaged", false)
        } catch (_: Exception) {
            false
        }
    }

    fun restoreNormalCharging() {
        RustEngineBridge.execCliArgs("charge-stop", "off")
    }

    private fun readNativeTelemetrySlot(slot: Int): Long? {
        if (directJniBlockedBySelinux || !GameSpaceNative.isLoaded) return null
        val buf = LongArray(12)
        val ok = GameSpaceNative.nativeReadTelemetry(buf)
        if (!ok || buf[6] <= 0L || buf[10] < 0L) {
            directJniBlockedBySelinux = true
            return null
        }
        return buf[slot]
    }

    fun checkAndEnforceFloor(
        floor: Int = 20,
        maxBatteryTempC: Float = 48.0f
    ): Boolean {
        val safeFloor = floor.coerceIn(10, 50)
        val safeBatMax = sanitizeMaxBatteryTempC(maxBatteryTempC)
        if (!directJniBlockedBySelinux && GameSpaceNative.isLoaded) {
            val batNative = GameSpaceNative.nativeReadBatteryCapacity()
            val batTempNative = GameSpaceNative.nativeReadBatteryTemp()
            if (batNative in 0..100 && batTempNative.isFinite() && batTempNative > 0.0f) {
                val tripped = GameSpaceNative.nativeTickSafetyMonitor(safeFloor, safeBatMax)
                if (tripped || shouldTripChargeStopFailClosed(isBypassActive(), batNative, batTempNative, safeFloor, safeBatMax)) {
                    restoreNormalCharging()
                    return true
                }
                return false
            }
            directJniBlockedBySelinux = true
        }
        val status = RustEngineBridge.execStatusJson()
        if (status == null) {
            restoreNormalCharging()
            return true
        }
        val cap = status.optInt("batteryPct", -1)
        val batTempC = status.optDouble("batTempC", -1.0).toFloat()
        val stopActive = status.optBoolean("chargeStop", false)
        if (shouldTripChargeStopFailClosed(stopActive, cap, batTempC, safeFloor, safeBatMax)) {
            restoreNormalCharging()
            return true
        }
        return false
    }

    fun isBypassActive(): Boolean {
        val nativeFlag = readNativeTelemetrySlot(10)
        if (nativeFlag == 1L) return true
        if (nativeFlag == 0L) return false
        return RustEngineBridge.execStatusJson()?.optBoolean("chargeStop", false) == true
    }

    fun getBatteryCapacity(): Int {
        if (!directJniBlockedBySelinux && GameSpaceNative.isLoaded) {
            val cap = GameSpaceNative.nativeReadBatteryCapacity()
            if (cap in 0..100) return cap
            directJniBlockedBySelinux = true
        }
        return RustEngineBridge.execStatusJson()?.optInt("batteryPct", -1) ?: -1
    }

    companion object {
        @Volatile
        private var directJniBlockedBySelinux = false

        internal fun sanitizeMaxBatteryTempC(maxBatteryTempC: Float): Float {
            return if (maxBatteryTempC.isFinite()) maxBatteryTempC.coerceIn(45.0f, 55.0f) else 48.0f
        }

        internal fun shouldTripChargeStopFailClosed(
            stopActive: Boolean,
            batteryPct: Int,
            batTempC: Float,
            floor: Int,
            maxBatteryTempC: Float
        ): Boolean {
            if (!stopActive) return false
            val safeFloor = floor.coerceIn(10, 50)
            val safeBatMax = sanitizeMaxBatteryTempC(maxBatteryTempC)
            val capInvalidOrLow = batteryPct !in 0..100 || batteryPct <= safeFloor
            val tempInvalidOrHot = !batTempC.isFinite() || batTempC <= 0.0f || batTempC >= safeBatMax
            return capInvalidOrLow || tempInvalidOrHot
        }
    }
}
