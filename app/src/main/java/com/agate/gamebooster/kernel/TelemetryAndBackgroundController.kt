package com.agate.gamebooster.kernel

import android.content.Context
import com.agate.gamebooster.nativecore.RustCore

class TelemetryAndBackgroundController {
    data class VerificationItem(
        val category: String,
        val target: String,
        val status: String,
        val isBlocked: Boolean
    )

    data class TelemetryVerificationReport(
        val items: List<VerificationItem>,
        val totalBlocked: Int,
        val totalChecked: Int
    )

    data class CleanResult(
        val freedMemMb: Long,
        val stoppedAppsCount: Int,
        val availableRamMb: Long
    )

    fun disableAllTelemetry(context: Context? = null): Boolean {
        if (context != null) RustCore.ensureBootstrapped(context)
        return RustCore.isLoaded && RustCore.nativeDiagnosticsDisableTelemetry()
    }

    fun restoreTelemetry(context: Context? = null): Boolean {
        if (context != null) RustCore.ensureBootstrapped(context)
        return RustCore.isLoaded && RustCore.nativeDiagnosticsRestoreTelemetry()
    }

    fun runLiveVerification(): TelemetryVerificationReport {
        if (!RustCore.isLoaded) return TelemetryVerificationReport(emptyList(), 0, 0)
        val obj = RustCore.parseJsonObjectOrNull(RustCore.nativeDiagnosticsVerifyJson())
            ?: return TelemetryVerificationReport(emptyList(), 0, 0)
        val arr = obj.optJSONArray("items")
        val items = mutableListOf<VerificationItem>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val it = arr.optJSONObject(i) ?: continue
                items.add(
                    VerificationItem(
                        category = it.optString("category", ""),
                        target = it.optString("name", ""),
                        status = it.optString("status", ""),
                        isBlocked = it.optBoolean("isBlocked", false)
                    )
                )
            }
        }
        return TelemetryVerificationReport(
            items = items,
            totalBlocked = obj.optInt("totalBlocked", 0),
            totalChecked = obj.optInt("totalChecked", items.size)
        )
    }

    fun clearBackgroundProcesses(): CleanResult {
        if (!RustCore.isLoaded) return CleanResult(0L, 0, 0L)
        val obj = RustCore.parseJsonObjectOrNull(RustCore.nativeDiagnosticsClearBackgroundJson())
            ?: return CleanResult(0L, 0, 0L)
        return CleanResult(
            freedMemMb = obj.optLong("reclaimedMb", 0L),
            stoppedAppsCount = obj.optInt("processesStopped", 0),
            availableRamMb = obj.optLong("availableRamMb", 0L)
        )
    }

    fun getAvailableRamMb(): Long =
        if (RustCore.isLoaded) RustCore.nativeDiagnosticsAvailableRamMb() else 0L

    fun repairLegacyTelemetry(context: Context? = null): Boolean {
        if (context != null) RustCore.ensureBootstrapped(context)
        if (!RustCore.isLoaded) return false
        val obj = RustCore.parseJsonObjectOrNull(RustCore.nativeDiagnosticsRepairLegacyJson())
        return obj?.optBoolean("ok", false) == true
    }

    fun repairLegacyTelemetryChanges(context: Context? = null): List<String> {
        if (context != null) RustCore.ensureBootstrapped(context)
        if (!RustCore.isLoaded) return emptyList()
        val obj = RustCore.parseJsonObjectOrNull(RustCore.nativeDiagnosticsRepairLegacyJson()) ?: return emptyList()
        val arr = obj.optJSONArray("changes") ?: return emptyList()
        return List(arr.length()) { i -> arr.optString(i, "") }
    }
}
