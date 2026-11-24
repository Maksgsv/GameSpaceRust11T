package com.agate.gamebooster.kernel

import android.content.Context

/**
 * Controls kernel thermal limiters (clbcct, clabcct, clabcct_lcmoff) and daemon signals
 * via the Rust engine.
 */
class ThermalController {

    companion object {
        const val TAG = "ThermalController"
    }

    fun disableAllThermalThrottling() {
        RustEngineBridge.execCli("thermal on")
    }

    fun restoreThermalDefaults(context: Context? = null) {
        RustEngineBridge.execCli("thermal off", context)
    }
}
