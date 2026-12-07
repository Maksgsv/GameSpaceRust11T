package com.agate.gamebooster.kernel

import android.content.Context

class ThermalController {

    fun restoreThermalDefaults(context: Context? = null): Boolean {
        return RustEngineBridge.execCliArgs("thermal", "off", context = context)
    }
}
