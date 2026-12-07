package com.agate.gamebooster.kernel

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.agate.gamebooster.root.RootManager
import java.io.File

class TelemetryAndBackgroundController {

    companion object {
        private const val TAG = "TelemetryController"
        private const val BACKUP_PREF_NAME = "agate_telemetry_settings_backup"
        private const val KEY_BACKUP_CAPTURED = "backup_captured"
        private const val UNSET_SENTINEL = "__UNSET__"
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val inMemoryBackup = LinkedHashMap<String, String>()
        private val backupLock = Any()

        internal val DIAGNOSTIC_OPT_OUT_KEYS = listOf(
            "global" to "usage_and_diagnostics_enabled",
            "global" to "checkin_usage_logging_enabled",
            "global" to "send_action_app_error",
            "secure" to "send_action_app_error"
        )

        internal fun parseMemAvailableMb(lines: Sequence<String>): Long {
            for (line in lines) {
                if (line.startsWith("MemAvailable:")) {
                    val parts = line.split(WHITESPACE_REGEX)
                    val kb = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                    return kb / 1024L
                }
            }
            return 0L
        }

        internal fun buildRestoreSettingCommand(namespace: String, key: String, backedUpValue: String?): String {
            return if (backedUpValue == null || backedUpValue == UNSET_SENTINEL || backedUpValue == "null" || backedUpValue.isBlank()) {
                "settings delete $namespace $key 2>/dev/null"
            } else {
                "settings put $namespace $key ${RootManager.quoteShellArg(backedUpValue)} 2>/dev/null"
            }
        }
    }

    data class VerificationItem(
        val category: String,
        val target: String,
        val status: String,
        val isBlocked: Boolean
    )

    data class TelemetryVerificationReport(
        val totalChecked: Int,
        val totalBlocked: Int,
        val items: List<VerificationItem>
    )

    private fun backupPrefs(context: Context?): SharedPreferences? {
        val ctx = (context ?: KernelTuner.getAppContextOrNull())?.applicationContext ?: return null
        return ctx.getSharedPreferences(BACKUP_PREF_NAME, Context.MODE_PRIVATE)
    }

    private fun backupKey(namespace: String, key: String): String = "${namespace}_${key}"

    private fun captureBackupIfAbsent(context: Context?) {
        synchronized(backupLock) {
            val sp = backupPrefs(context)
            val alreadyCaptured = try {
                sp?.getBoolean(KEY_BACKUP_CAPTURED, false) ?: inMemoryBackup.isNotEmpty()
            } catch (_: ClassCastException) {
                false
            }
            if (alreadyCaptured) return

            val captured = LinkedHashMap<String, String>()
            for ((ns, key) in DIAGNOSTIC_OPT_OUT_KEYS) {
                val cur = RootManager.readCommand("settings get $ns $key 2>/dev/null").trim()
                val stored = if (cur.isEmpty() || cur == "null") UNSET_SENTINEL else cur
                captured[backupKey(ns, key)] = stored
            }
            inMemoryBackup.clear()
            inMemoryBackup.putAll(captured)
            sp?.edit()?.apply {
                for ((k, v) in captured) {
                    putString(k, v)
                }
                putBoolean(KEY_BACKUP_CAPTURED, true)
                apply()
            }
        }
    }

    private fun readBackup(context: Context?): Map<String, String> {
        synchronized(backupLock) {
            val sp = backupPrefs(context)
            val hasSpBackup = try {
                sp != null && sp.getBoolean(KEY_BACKUP_CAPTURED, false)
            } catch (_: ClassCastException) {
                false
            }
            if (sp != null && hasSpBackup) {
                val map = LinkedHashMap<String, String>()
                for ((ns, key) in DIAGNOSTIC_OPT_OUT_KEYS) {
                    val bk = backupKey(ns, key)
                    val value = try {
                        sp.getString(bk, UNSET_SENTINEL)
                    } catch (_: ClassCastException) {
                        UNSET_SENTINEL
                    } ?: UNSET_SENTINEL
                    map[bk] = value
                }
                return map
            }
            return inMemoryBackup.toMap()
        }
    }

    private fun clearBackup(context: Context?) {
        synchronized(backupLock) {
            inMemoryBackup.clear()
            backupPrefs(context)?.edit()?.clear()?.apply()
        }
    }

    fun disableAllTelemetry(context: Context? = null): Boolean {
        if (!RootManager.isRootGranted()) return false
        Log.i(TAG, "Applying standard Android diagnostic opt-out settings")
        captureBackupIfAbsent(context)
        val cmds = DIAGNOSTIC_OPT_OUT_KEYS.joinToString(" && ") { (ns, key) ->
            "settings put $ns $key 0 2>/dev/null"
        }
        return RootManager.execute(cmds)
    }

    fun runLiveVerification(): TelemetryVerificationReport {
        val labels = mapOf(
            "usage_and_diagnostics_enabled" to "Usage & Diagnostics",
            "checkin_usage_logging_enabled" to "Check-in Usage Logging",
            "send_action_app_error" to "App Error Reporting"
        )
        val items = mutableListOf<VerificationItem>()
        for ((ns, key) in DIAGNOSTIC_OPT_OUT_KEYS) {
            val res = RootManager.readCommand("settings get $ns $key 2>/dev/null")
            val isZero = res == "0"
            val baseLabel = labels[key] ?: key
            val targetLabel = if (DIAGNOSTIC_OPT_OUT_KEYS.count { it.second == key } > 1) {
                "$baseLabel ($ns)"
            } else {
                baseLabel
            }
            items.add(
                VerificationItem(
                    category = "OS Diagnostics ($ns)",
                    target = targetLabel,
                    status = if (isZero) "Disabled (Value=0)" else "ROM Default (${res.ifEmpty { "unset" }})",
                    isBlocked = isZero
                )
            )
        }
        val totalBlocked = items.count { it.isBlocked }
        return TelemetryVerificationReport(items.size, totalBlocked, items)
    }

    fun restoreTelemetry(context: Context? = null): Boolean {
        if (!RootManager.isRootGranted()) return false
        Log.i(TAG, "Restoring prior diagnostic settings")
        val backup = readBackup(context)
        val cmds = DIAGNOSTIC_OPT_OUT_KEYS.joinToString("\n") { (ns, key) ->
            val prev = backup[backupKey(ns, key)]
            "${buildRestoreSettingCommand(ns, key, prev)} || ALL_OK=1"
        }
        val script = "ALL_OK=0\n$cmds\n[ \"\$ALL_OK\" -eq 0 ]"
        val ok = RootManager.execute(script)
        if (ok) {
            clearBackup(context)
        }
        return ok
    }

    data class CleanResult(
        val freedMemMb: Long,
        val stoppedAppsCount: Int,
        val availableRamMb: Long
    )

    fun clearBackgroundProcesses(): CleanResult {
        val initialFree = getAvailableRamMb()
        val beforeCount = readRunningProcessCount()
        val cmds = """
            am kill-all 2>/dev/null
            [ -w /sys/block/zram0/compact ] && echo 1 > /sys/block/zram0/compact 2>/dev/null || true
        """.trimIndent()
        RootManager.execute(cmds)

        val afterCount = readRunningProcessCount()
        val stoppedCount = if (beforeCount > 0 && afterCount >= 0) {
            maxOf(0, beforeCount - afterCount)
        } else {
            0
        }
        val finalFree = getAvailableRamMb()
        val reclaimed = maxOf(0L, finalFree - initialFree)
        Log.i(
            TAG,
            "Trimmed cached background processes (stopped~$stoppedCount), reclaimed $reclaimed MB (Free now: $finalFree MB)"
        )
        return CleanResult(reclaimed, stoppedCount, finalFree)
    }

    private fun readRunningProcessCount(): Int {
        val raw = RootManager.readCommand("ps -A -o PID= 2>/dev/null | wc -l")
        return raw.trim().toIntOrNull() ?: -1
    }

    fun getAvailableRamMb(): Long {
        return try {
            val memInfo = File("/proc/meminfo")
            if (!memInfo.exists()) return 0L
            memInfo.bufferedReader().useLines { lines ->
                parseMemAvailableMb(lines)
            }
        } catch (_: Exception) {
            0L
        }
    }

    private fun repairLegacyTelemetryInternal(context: Context? = null): Pair<Boolean, List<String>> {
        if (!RootManager.isRootGranted()) return false to emptyList()
        val backup = readBackup(context)
        val restoredActions = mutableListOf<String>()
        val cmds = StringBuilder("ALL_OK=0\n")
        for ((ns, key) in DIAGNOSTIC_OPT_OUT_KEYS) {
            val prev = backup[backupKey(ns, key)]
            cmds.append(buildRestoreSettingCommand(ns, key, prev)).append(" || ALL_OK=1\n")
            if (prev == null || prev == UNSET_SENTINEL || prev == "null" || prev.isBlank()) {
                restoredActions.add("Deleted $ns setting: $key (reverted to ROM default)")
            } else {
                restoredActions.add("Restored $ns setting: $key=$prev")
            }
        }
        cmds.append("[ \"\$ALL_OK\" -eq 0 ]")
        val ok = RootManager.execute(cmds.toString())
        if (ok) {
            clearBackup(context)
        }
        Log.i(TAG, "Restored diagnostic settings (${restoredActions.size} actions, ok=$ok)")
        return ok to restoredActions
    }

    fun repairLegacyTelemetry(context: Context? = null): Boolean {
        return repairLegacyTelemetryInternal(context).first
    }

    fun repairLegacyTelemetryChanges(context: Context? = null): List<String> {
        return repairLegacyTelemetryInternal(context).second
    }
}
