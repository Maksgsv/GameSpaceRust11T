package com.agate.gamebooster.kernel

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import com.agate.gamebooster.root.RootManager
import java.io.File
import java.util.Locale

/**
 * Controller to silence platform and service telemetry daemons,
 * and optimize system resources by terminating non-essential background processes.
 */
class TelemetryAndBackgroundController {

    companion object {
        private const val TAG = "TelemetryController"

        var isTelemetryShieldEnabled: Boolean = false
        var isBackgroundKillerEnabled: Boolean = true

        private val TELEMETRY_SETTINGS_CMDS = """
            settings put global usage_and_diagnostics_enabled 0 2>/dev/null
            settings put global checkin_usage_logging_enabled 0 2>/dev/null
            settings put global google_telemetry_enabled 0 2>/dev/null
            settings put global upload_apk_enable 0 2>/dev/null
            settings put global send_action_app_error 0 2>/dev/null
            settings put secure send_action_app_error 0 2>/dev/null
            settings put global package_verifier_user_consent -1 2>/dev/null
            settings put global netstats_enabled 0 2>/dev/null
        """.trimIndent()

        private val TELEMETRY_DAEMONS = listOf(
            "com.google.android.apps.turbo",
            "com.google.android.apps.wellbeing",
            "com.google.android.as",
            "com.google.android.feedback",
            "com.android.devicediagnostics",
            "com.google.android.safetycore",
            "com.google.android.partnersetup",
            "com.google.android.apps.restore"
        )

        private val TELEMETRY_COMPONENTS = listOf(
            // Google Play Services (GMS) Measurement & Analytics
            "com.google.android.gms/.measurement.service.MeasurementBrokerService",
            "com.google.android.gms/.measurement.PackageMeasurementReceiver",
            "com.google.android.gms/.measurement.PackageMeasurementTaskService",
            "com.google.android.gms/.ads.measurement.GmpConversionTrackingBrokerService",
            // Google Play Services (GMS) Clearcut & Stats Uploaders
            "com.google.android.gms/.clearcut.uploader.QosUploaderService",
            "com.google.android.gms/.common.stats.StatsUploadService",
            "com.google.android.gms/.stats.PlatformStatsCollectorService",
            "com.google.android.gms/.stats.service.DropBoxEntryAddedService",
            "com.google.android.gms/.stats.service.DropBoxEntryAddedReceiver",
            // Google Play Services (GMS) Usage Reporting & Checkin
            "com.google.android.gms/.usagereporting.service.UsageReportingIntentService",
            "com.google.android.gms/.magictether.logging.DailyMetricsLoggerService",
            "com.google.android.gms/.checkin.CheckinService",
            "com.google.android.gms/.checkin.CheckinApiService",
            "com.google.android.gms/.checkin.CheckinServiceTriggerReceiver",
            "com.google.android.gms/.common.config.PhenotypeCheckinService",
            "com.google.android.gms/.phenotype.service.sync.PackageUpdateTaskService",
            // Google Play Services (GMS) Advertising ID
            "com.google.android.gms/.ads.identifier.service.AdvertisingIdService",
            "com.google.android.gms/.ads.identifier.service.AdvertisingIdNotificationService",
            "com.google.android.gms/.ads.AdRequestBrokerService",
            // Google Play Games Upload & Telemetry Proxy
            "com.google.android.gms/.games.chimera.GamesUploadServiceProxy",
            // Google Play Games Standalone App Telemetry (if installed)
            "com.google.android.play.games/com.google.android.apps.play.games.features.telemetry.TelemetryService",
            "com.google.android.play.games/com.google.android.apps.play.games.features.telemetry.TelemetryReceiver",
            "com.google.android.play.games/com.google.android.libraries.play.games.telemetry.PlayGamesTelemetryService",
            "com.google.android.play.games/com.google.android.gms.measurement.AppMeasurementReceiver",
            "com.google.android.play.games/com.google.android.gms.measurement.AppMeasurementService",
            // Google Play Store (Vending) Game Lifecycle & Crash Telemetry
            "com.android.vending/com.google.android.finsky.gameusage.data.receiver.GameLifecycleChangeBroadcastReceiver",
            "com.android.vending/com.google.android.finsky.recoverycrashlogger.RecoveryCrashReceiver",
            "com.android.vending/com.google.android.libraries.phenotype.client.stable.PhenotypeUpdateBackgroundBroadcastReceiver"
        )

        private val ESSENTIAL_WHITELIST = setOf(
            "com.agate.gamebooster",
            "com.google.android.inputmethod.latin",
            "com.android.systemui",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.android.dialer",
            "com.android.phone",
            "com.android.bluetooth",
            "dpdluu.kbofsg.hxpdvd",
            "com.treeteam.touchsampling"
        )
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

    /**
     * Completely disables platform and background service analytics/telemetry.
     */
    fun disableAllTelemetry() {
        Log.i(TAG, "Disabling all system and service telemetry")

        // 1. Disable framework global telemetry flags
        RootManager.execute(TELEMETRY_SETTINGS_CMDS)

        // 2. Disable specific telemetry components across GMS, Play Games, and Store
        val gmsCmds = StringBuilder()
        for (component in TELEMETRY_COMPONENTS) {
            gmsCmds.append("pm disable $component 2>/dev/null\n")
        }
        RootManager.execute(gmsCmds.toString())

        // 3. Freeze / stop / disable telemetry daemons
        val daemonCmds = StringBuilder()
        for (daemon in TELEMETRY_DAEMONS) {
            daemonCmds.append("pm disable $daemon 2>/dev/null\n")
            daemonCmds.append("am force-stop $daemon 2>/dev/null\n")
            daemonCmds.append("cmd appops set $daemon RUN_IN_BACKGROUND ignore 2>/dev/null\n")
            daemonCmds.append("killall -STOP $daemon 2>/dev/null\n")
        }
        RootManager.execute(daemonCmds.toString())

        // 4. Sinkhole telemetry DNS hosts
        val hostsScript = """
            echo "127.0.0.1 localhost" > /data/local/tmp/hosts_telemetry
            echo "::1 ip6-localhost" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 app-measurement.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 google-analytics.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 ssl.google-analytics.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 firebaselogging-pa.googleapis.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 firebaseinstallations.googleapis.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 crashlytics.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 reports.crashlytics.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 settings.crashlytics.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 mobileads.google.com" >> /data/local/tmp/hosts_telemetry
            echo "0.0.0.0 pagead2.googlesyndication.com" >> /data/local/tmp/hosts_telemetry
            mount --bind /data/local/tmp/hosts_telemetry /system/etc/hosts 2>/dev/null
        """.trimIndent()
        RootManager.execute(hostsScript)
    }

    /**
     * Performs a live audit of telemetry enforcements to verify whether telemetry is blocked.
     */
    fun runLiveVerification(): TelemetryVerificationReport {
        val items = mutableListOf<VerificationItem>()

        // 1. Check Global Telemetry Flags
        val checkSettings = listOf(
            "usage_and_diagnostics_enabled" to "Usage & Diagnostics",
            "checkin_usage_logging_enabled" to "Check-in Usage Logging",
            "google_telemetry_enabled" to "Google Telemetry Flag"
        )
        for ((key, label) in checkSettings) {
            val res = RootManager.readCommand("settings get global $key 2>/dev/null")
            val isZero = res == "0"
            items.add(
                VerificationItem(
                    category = "Global Framework",
                    target = label,
                    status = if (isZero) "Disabled (Value=0)" else "Active (Value=$res)",
                    isBlocked = isZero
                )
            )
        }

        // 2. Check Package States
        for (daemon in TELEMETRY_DAEMONS) {
            val res = RootManager.readCommand("dumpsys package $daemon 2>/dev/null | grep -E 'enabled=[0-9]' | head -n 1")
            val isDis = res.contains("enabled=2") || res.contains("enabled=3") || res.contains("enabled=4") || res.isEmpty()
            items.add(
                VerificationItem(
                    category = "Tracking Daemons",
                    target = daemon.substringAfterLast("."),
                    status = if (isDis) "Package Disabled" else "Active",
                    isBlocked = isDis
                )
            )
        }

        // 3. Check Key Component Enforcers
        val testComponents = listOf(
            "com.google.android.gms/.measurement.service.MeasurementBrokerService" to "GMS Measurement Service",
            "com.google.android.gms/.clearcut.uploader.QosUploaderService" to "GMS Clearcut Qos Uploader",
            "com.google.android.gms/.games.chimera.GamesUploadServiceProxy" to "Play Games Upload Proxy",
            "com.google.android.gms/.checkin.CheckinService" to "GMS Check-in Service",
            "com.google.android.gms/.ads.identifier.service.AdvertisingIdService" to "Advertising ID Service",
            "com.android.vending/com.google.android.finsky.gameusage.data.receiver.GameLifecycleChangeBroadcastReceiver" to "Play Store Game Tracker"
        )
        for ((comp, label) in testComponents) {
            val lines = RootManager.executeAndGetOutput("am startservice $comp 2>&1")
            val res = lines.joinToString(" ")
            val isBlocked = res.contains("Error: Not found") || res.contains("does not exist") || res.contains("disabled") || res.contains("not found")
            items.add(
                VerificationItem(
                    category = "Component Enforcers",
                    target = label,
                    status = if (isBlocked) "Blocked (Not Found / Disabled)" else "Accessible",
                    isBlocked = isBlocked
                )
            )
        }

        val totalBlocked = items.count { it.isBlocked }
        return TelemetryVerificationReport(items.size, totalBlocked, items)
    }

    /**
     * Restores telemetry services if requested.
     */
    fun restoreTelemetry() {
        Log.i(TAG, "Restoring telemetry services")
        val gmsCmds = StringBuilder()
        for (component in TELEMETRY_COMPONENTS) {
            gmsCmds.append("pm enable $component 2>/dev/null\n")
        }
        for (daemon in TELEMETRY_DAEMONS) {
            gmsCmds.append("pm enable $daemon 2>/dev/null\n")
            gmsCmds.append("cmd appops set $daemon RUN_IN_BACKGROUND default 2>/dev/null\n")
            gmsCmds.append("killall -CONT $daemon 2>/dev/null\n")
        }
        gmsCmds.append("umount /system/etc/hosts 2>/dev/null\n")
        RootManager.execute(gmsCmds.toString())
    }

    data class CleanResult(
        val freedMemMb: Long,
        val stoppedAppsCount: Int,
        val availableRamMb: Long
    )

    /**
     * Scans and force-stops background third-party applications,
     * trims page caches, and compacts zRAM to maximize gaming performance.
     */
    fun clearBackgroundProcesses(context: Context, excludePackage: String? = null): CleanResult {
        val initialFree = getAvailableRamMb()
        val pm = context.packageManager
        val installed = pm.getInstalledApplications(PackageManager.GET_META_DATA)

        var stoppedCount = 0
        val cmds = StringBuilder()

        for (app in installed) {
            val pkg = app.packageName
            val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0 ||
                           (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

            if (!isSystem && pkg != excludePackage && !ESSENTIAL_WHITELIST.contains(pkg)) {
                cmds.append("am force-stop $pkg 2>/dev/null\n")
                stoppedCount++
            }
        }

        cmds.append("am kill-all 2>/dev/null\n")
        cmds.append("echo 3 > /proc/sys/vm/drop_caches 2>/dev/null\n")
        cmds.append("echo 1 > /sys/block/zram0/compact 2>/dev/null\n")

        RootManager.execute(cmds.toString())

        val finalFree = getAvailableRamMb()
        val reclaimed = maxOf(0L, finalFree - initialFree)

        Log.i(TAG, "Cleaned $stoppedCount background apps, reclaimed $reclaimed MB (Free now: $finalFree MB)")
        return CleanResult(reclaimed, stoppedCount, finalFree)
    }

    /**
     * Reads current available RAM in MB from /proc/meminfo.
     */
    fun getAvailableRamMb(): Long {
        return try {
            val memInfo = File("/proc/meminfo")
            if (memInfo.exists()) {
                val lines = memInfo.readLines()
                for (line in lines) {
                    if (line.startsWith("MemAvailable:")) {
                        val parts = line.split("\\s+".toRegex())
                        val kb = parts[1].toLongOrNull() ?: 0L
                        return kb / 1024L
                    }
                }
            }
            0L
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * One-time legacy repair to reverse previous telemetry alterations:
     * - Re-enables all disabled GMS components and telemetry daemons.
     * - Deletes modified settings keys so Android safely reverts them to default ROM values.
     * - Unmounts /system/etc/hosts if mounted.
     */
    fun repairLegacyTelemetryChanges(context: Context): List<String> {
        val restoredActions = mutableListOf<String>()
        val cmds = StringBuilder()

        for (comp in TELEMETRY_COMPONENTS) {
            cmds.append("pm enable $comp 2>/dev/null\n")
            restoredActions.add("Re-enabled component: $comp")
        }

        for (pkg in TELEMETRY_DAEMONS) {
            cmds.append("pm enable $pkg 2>/dev/null\n")
            restoredActions.add("Re-enabled package: $pkg")
        }

        val globalKeys = listOf(
            "usage_and_diagnostics_enabled",
            "checkin_usage_logging_enabled",
            "google_telemetry_enabled",
            "upload_apk_enable",
            "send_action_app_error",
            "package_verifier_user_consent",
            "netstats_enabled"
        )
        for (k in globalKeys) {
            cmds.append("settings delete global $k 2>/dev/null\n")
            restoredActions.add("Deleted global setting: $k (reverted to ROM default)")
        }
        cmds.append("settings delete secure send_action_app_error 2>/dev/null\n")
        restoredActions.add("Deleted secure setting: send_action_app_error (reverted to ROM default)")

        cmds.append("umount /system/etc/hosts 2>/dev/null\n")
        restoredActions.add("Unmounted /system/etc/hosts if mounted")

        RootManager.execute(cmds.toString())
        Log.i(TAG, "Legacy telemetry repair executed successfully (${restoredActions.size} actions)")
        return restoredActions
    }
}

