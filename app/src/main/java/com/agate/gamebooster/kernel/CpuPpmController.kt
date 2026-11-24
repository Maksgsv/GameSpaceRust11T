package com.agate.gamebooster.kernel

import android.content.Context

/**
 * Controls Dimensity 1200 PPM policies and EAS uclamp floors via the Rust engine.
 */
class CpuPpmController {

    companion object {
        const val LITTLE_MAX_FREQ = 2000000
        const val BIG_MAX_FREQ = 2600000
        const val PRIME_MAX_FREQ = 3000000
    }

    fun disableThrottlingPoliciesOnly() {
        RustEngineBridge.execCli("ppm unthrottle")
    }

    fun lockMaxFrequencies() {
        RustEngineBridge.execCli("uclamp extreme")
        RustEngineBridge.execCli("ppm extreme")
    }

    fun restoreDynamicScaling() {
        RustEngineBridge.execCli("uclamp balanced")
        RustEngineBridge.execCli("ppm balanced")
    }

    fun restoreDefaultGovernor(context: Context? = null) {
        RustEngineBridge.execCli("uclamp restore", context)
        RustEngineBridge.execCli("ppm restore", context)
    }
}
