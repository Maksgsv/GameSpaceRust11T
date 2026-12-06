package com.agate.gamebooster.kernel

import android.content.Context
import android.util.Log
import java.io.File

object KernelSnapshotManager {

    private const val TAG = "KernelSnapshotManager"
    private const val PREF_NAME = "agate_kernel_snapshot"
    private const val KEY_TUNING_APPLIED_BOOT_ID = "tuning_applied_boot_id"

    fun getCurrentBootId(): String {
        return try {
            File("/proc/sys/kernel/random/boot_id").readText().trim()
        } catch (_: Exception) {
            "unknown-boot"
        }
    }

    fun ensureSnapshot(context: Context) {
        RustEngineBridge.ensureBinariesReady(context)
        RustEngineBridge.execCliArgs("reconcile", "1", context = context)
    }

    fun markTuningApplied(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TUNING_APPLIED_BOOT_ID, getCurrentBootId())
            .apply()
    }

    fun restoreAllToStock(context: Context): Boolean {
        val ok = RustEngineBridge.execCliArgs("restore", context = context)
        if (ok) {
            context.applicationContext
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_TUNING_APPLIED_BOOT_ID)
                .apply()
        }
        Log.i(TAG, "Restored all kernel subsystems to stock baseline via Rust engine: ok=$ok")
        return ok
    }
}
