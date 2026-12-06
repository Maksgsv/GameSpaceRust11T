package com.agate.gamebooster.kernel

import android.content.Context

class CpuPpmController {

    fun lockMaxFrequencies() {
        RustEngineBridge.execCliArgs("uclamp", "extreme")
        RustEngineBridge.execCliArgs("ppm", "extreme")
    }

    fun restoreDynamicScaling() {
        RustEngineBridge.execCliArgs("uclamp", "balanced")
        RustEngineBridge.execCliArgs("ppm", "balanced")
    }

    fun restoreDefaultGovernor(context: Context? = null) {
        RustEngineBridge.execCliArgs("uclamp", "restore", context = context)
        RustEngineBridge.execCliArgs("ppm", "restore", context = context)
    }
}
