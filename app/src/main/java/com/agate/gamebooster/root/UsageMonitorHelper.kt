package com.agate.gamebooster.root

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log

object UsageMonitorHelper {
    private const val TAG = "UsageMonitorHelper"
    private const val LEGACY_SERVICE = "com.agate.gamebooster/com.agate.gamebooster.service.GameDetectorService"
    private const val SETUP_DEBOUNCE_MS = 60_000L

    private val setupLock = Any()

    @Volatile
    private var lastSetupUptimeMs: Long = -1L

    fun hasUsageStatsAccess(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    fun ensurePermissionsAndCleanLegacy(force: Boolean = false, context: Context? = null) {
        synchronized(setupLock) {
            val now = SystemClock.uptimeMillis()
            if (!force && lastSetupUptimeMs >= 0L && (now - lastSetupUptimeMs) < SETUP_DEBOUNCE_MS) {
                return
            }
            if (!RootManager.isRootGranted()) {
                Log.w(TAG, "Skipping permission setup: root not granted yet")
                return
            }

            val pkg = context?.packageName ?: "com.agate.gamebooster"
            val qPkg = RootManager.quoteShellArg(pkg)
            val cmds = """
                pkill -f 'agate_watchdog\.sh' 2>/dev/null || true
                rm -f /data/adb/agate/agate_watchdog.sh /data/adb/service.d/agate_watchdog.sh /data/local/tmp/agate_watchdog.sh 2>/dev/null

                CUR=${'$'}(settings get secure enabled_accessibility_services 2>/dev/null)
                case "${'$'}CUR" in
                    *"$LEGACY_SERVICE"*)
                        KEPT=""
                        OLD_IFS="${'$'}IFS"
                        IFS=":"
                        for svc in ${'$'}CUR; do
                            if [ -n "${'$'}svc" ] && [ "${'$'}svc" != "null" ] && [ "${'$'}svc" != "$LEGACY_SERVICE" ]; then
                                if [ -z "${'$'}KEPT" ]; then
                                    KEPT="${'$'}svc"
                                else
                                    KEPT="${'$'}KEPT:${'$'}svc"
                                fi
                            fi
                        done
                        IFS="${'$'}OLD_IFS"
                        if [ -n "${'$'}KEPT" ]; then
                            settings put secure enabled_accessibility_services "${'$'}KEPT"
                        else
                            settings put secure enabled_accessibility_services ""
                            settings put secure accessibility_enabled 0
                        fi
                        ;;
                esac

                CORE_OK=0
                cmd appops set $qPkg GET_USAGE_STATS allow 2>/dev/null || CORE_OK=1
                cmd appops set $qPkg SYSTEM_ALERT_WINDOW allow 2>/dev/null || CORE_OK=1
                cmd appops set $qPkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
                dumpsys deviceidle whitelist +$qPkg >/dev/null 2>&1 || true
                pm grant $qPkg android.permission.POST_NOTIFICATIONS 2>/dev/null || true
                [ "${'$'}CORE_OK" -eq 0 ]
            """.trimIndent()

            val ok = RootManager.execute(cmds)
            if (ok) {
                lastSetupUptimeMs = SystemClock.uptimeMillis()
                Log.i(TAG, "UsageStats/overlay permissions enforced cleanly; legacy Accessibility watchdog removed")
            } else {
                Log.w(TAG, "UsageStats/overlay permission setup failed; retry remains unlocked")
            }
        }
    }
}
