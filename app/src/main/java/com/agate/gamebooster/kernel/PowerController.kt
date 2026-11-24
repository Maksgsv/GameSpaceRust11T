package com.agate.gamebooster.kernel

import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.service.GameSpaceNative

/**
 * Controls Charge-Stop Thermal Protection (/sys/class/power_supply/battery/input_suspend)
 * and battery safety telemetry via Rust JNI & CLI.
 */
class PowerController {

    companion object {
        private const val INPUT_SUSPEND_NODE = "/sys/class/power_supply/battery/input_suspend"
        private const val BATTERY_STATUS = "/sys/class/power_supply/battery/status"
    }

    fun setBypassCharging(enable: Boolean, floor: Int = 20): Boolean {
        val action = if (enable) "on" else "off"
        if (enable && getBatteryCapacity() in 0..floor) {
            RustEngineBridge.execCli("charge-stop off")
            return false
        }
        val out = RustEngineBridge.execCliOutput("charge-stop $action").joinToString("")
        return if (enable) out.contains("\"engaged\":true") else isBypassActive()
    }

    fun restoreNormalCharging() {
        RustEngineBridge.execCli("charge-stop off")
    }

    fun checkAndEnforceFloor(floor: Int = 20): Boolean {
        val tripped = if (GameSpaceNative.isLoaded) {
            GameSpaceNative.nativeTickSafetyMonitor()
        } else {
            false
        }
        if (tripped) {
            restoreNormalCharging()
            return true
        }
        val cap = getBatteryCapacity()
        if (cap in 0..floor && isBypassActive()) {
            restoreNormalCharging()
            return true
        }
        return false
    }

    fun isBypassActive(): Boolean {
        val raw = RootManager.executeAndGetOutput("cat \"$INPUT_SUSPEND_NODE\" 2>/dev/null")
            .firstOrNull()
            ?.trim()
        return raw == "1"
    }

    fun getBatteryCapacity(): Int {
        if (GameSpaceNative.isLoaded) {
            val cap = GameSpaceNative.nativeReadBatteryCapacity()
            if (cap in 0..100) return cap
        }
        return RootManager.executeAndGetOutput("cat /sys/class/power_supply/battery/capacity 2>/dev/null")
            .firstOrNull()
            ?.trim()
            ?.toIntOrNull()
            ?: -1
    }

    fun getBatteryStatus(): String {
        return RootManager.executeAndGetOutput("cat \"$BATTERY_STATUS\" 2>/dev/null")
            .firstOrNull()
            ?.trim()
            ?: "Unknown"
    }
}
