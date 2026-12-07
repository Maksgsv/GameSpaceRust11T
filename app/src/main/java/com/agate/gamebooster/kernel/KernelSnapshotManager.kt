package com.agate.gamebooster.kernel

import android.content.Context
import android.util.Log

object KernelSnapshotManager {

    private const val TAG = "KernelSnapshotManager"

    fun ensureSnapshot(context: Context): Boolean {
        if (!RustEngineBridge.ensureBinariesReady(context)) return false
        val ok = RustEngineBridge.execCliArgs("snapshot", context = context)
        if (!ok) {
            Log.w(TAG, "Native kernel snapshot command returned false")
        }
        return ok
    }

    fun restoreAllToStock(context: Context): Boolean {
        val ok = RustEngineBridge.execCliArgs("restore", context = context)
        Log.i(TAG, "Restored all kernel subsystems to stock baseline via Rust engine: ok=$ok")
        return ok
    }
}
