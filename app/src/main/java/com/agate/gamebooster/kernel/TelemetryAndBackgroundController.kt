package com.agate.gamebooster.kernel

import android.util.Log
import com.agate.gamebooster.root.RootManager
import java.io.File

class TelemetryAndBackgroundController {

    companion object {
        private const val TAG = "TelemetryController"
        private val WHITESPACE_REGEX = Regex("\\s+")

        private val DIAGNOSTIC_OPT_OUT_KEYS = listOf(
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

    fun disableAllTelemetry() {
        Log.i(TAG, "Applying standard Android diagnostic opt-out settings")
        val cmds = DIAGNOSTIC_OPT_OUT_KEYS.joinToString("\n") { (ns, key) ->
            "settings put $ns $key 0 2>/dev/null"
        }
        RootManager.execute(cmds)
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

    fun restoreTelemetry() {
        Log.i(TAG, "Restoring default diagnostic settings")
        val cmds = DIAGNOSTIC_OPT_OUT_KEYS.joinToString("\n") { (ns, key) ->
            "settings delete $ns $key 2>/dev/null"
        }
        RootManager.execute(cmds)
    }

    data class CleanResult(
        val freedMemMb: Long,
        val stoppedAppsCount: Int,
        val availableRamMb: Long
    )

    fun clearBackgroundProcesses(): CleanResult {
        val initialFree = getAvailableRamMb()
        val cmds = """
            am kill-all 2>/dev/null
            [ -w /sys/block/zram0/compact ] && echo 1 > /sys/block/zram0/compact 2>/dev/null || true
        """.trimIndent()
        RootManager.execute(cmds)

        val finalFree = getAvailableRamMb()
        val reclaimed = maxOf(0L, finalFree - initialFree)
        Log.i(TAG, "Trimmed cached background processes, reclaimed $reclaimed MB (Free now: $finalFree MB)")
        return CleanResult(reclaimed, 0, finalFree)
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

    fun repairLegacyTelemetryChanges(): List<String> {
        val restoredActions = mutableListOf<String>()
        val cmds = StringBuilder()
        for ((ns, key) in DIAGNOSTIC_OPT_OUT_KEYS) {
            cmds.append("settings delete $ns $key 2>/dev/null\n")
            restoredActions.add("Deleted $ns setting: $key (reverted to ROM default)")
        }
        RootManager.execute(cmds.toString())
        Log.i(TAG, "Restored diagnostic settings (${restoredActions.size} actions)")
        return restoredActions
    }
}
