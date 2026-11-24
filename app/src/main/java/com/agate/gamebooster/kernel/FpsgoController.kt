package com.agate.gamebooster.kernel

import android.content.Context

/**
 * Controls MediaTek FPSGO / FSTB / FBT frame pacing via the Rust engine.
 */
class FpsgoController {

    companion object {
        const val TAG = "FpsgoController"
    }

    fun disableFpsgoThrottling() {
        RustEngineBridge.execCli("fpsgo off")
    }

    fun restoreDefaults(context: Context? = null) {
        RustEngineBridge.execCli("fpsgo restore", context)
    }
}
