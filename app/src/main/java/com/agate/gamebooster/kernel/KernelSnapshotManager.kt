package com.agate.gamebooster.kernel

import android.content.Context
import android.os.Build
import android.util.Log
import com.agate.gamebooster.root.RootManager
import java.io.File

/**
 * Coordinates clean-boot baseline snapshots and recovery through the Rust kernel engine
 * (/data/adb/agate/gamespace_cli + baseline.json).
 */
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

    fun getKernelRelease(): String = System.getProperty("os.version") ?: "unknown"

    fun getBuildFingerprint(): String = Build.FINGERPRINT ?: "unknown"

    fun ensureSnapshot(context: Context) {
        RustEngineBridge.ensureBinariesReady(context)
        // Reconcile/ensure baseline.json via Rust status/snapshot initialization
        RustEngineBridge.execCli("reconcile 1", context)
    }

    fun markTuningApplied(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TUNING_APPLIED_BOOT_ID, getCurrentBootId())
            .apply()
    }

    fun hasTuningBeenAppliedThisBoot(context: Context): Boolean {
        val saved = context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TUNING_APPLIED_BOOT_ID, null)
        if (saved == getCurrentBootId()) return true

        val statusOut = RustEngineBridge.execCliOutput("status --json", context).joinToString("")
        return statusOut.contains("\"tuningActive\":true")
    }

    fun getNodeValue(context: Context, path: String, fallback: String): String {
        RustEngineBridge.ensureBinariesReady(context)
        return RootManager.executeAndGetOutput("cat \"$path\" 2>/dev/null")
            .firstOrNull()
            ?.trim()
            ?.ifEmpty { fallback }
            ?: fallback
    }

    fun getNodeMode(context: Context, path: String, fallback: String): String {
        return RootManager.executeAndGetOutput("stat -c '%a' \"$path\" 2>/dev/null")
            .firstOrNull()
            ?.trim()
            ?.ifEmpty { fallback }
            ?: fallback
    }

    fun getTouchSnapshot(context: Context): Map<Int, Int> {
        val touch = XiaomiTouchController()
        return touch.snapshotCurrentTouchModes()
    }

    fun restoreAllToStock(context: Context): Boolean {
        val ok = RustEngineBridge.execCli("restore", context)
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_TUNING_APPLIED_BOOT_ID)
            .apply()
        Log.i(TAG, "Restored all kernel subsystems to stock baseline via Rust engine: ok=$ok")
        return ok
    }

    fun generateEmergencyGuardSnapshotScript(context: Context) {
        // Emergency script /data/adb/agate/revert_emergency.sh is generated automatically by Rust snapshot module.
        ensureSnapshot(context)
    }
}
