package com.agate.gamebooster.kernel

import android.content.Context

class CpuPpmController {

    fun restoreDefaultGovernor(context: Context? = null): Boolean {
        // Attempt both restores unconditionally so a uclamp failure never skips PPM restoration.
        val uclampOk = RustEngineBridge.execCliArgs("uclamp", "restore", context = context)
        val ppmOk = RustEngineBridge.execCliArgs("ppm", "restore", context = context)
        return uclampOk && ppmOk
    }
}
