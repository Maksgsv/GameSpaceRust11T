package com.agate.gamebooster.root

import android.app.AppOpsManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log

object UsageMonitorHelper {
    private const val TAG = "UsageMonitorHelper"
    private const val LEGACY_SERVICE_CLASS = "com.agate.gamebooster.service.GameDetectorService"
    private const val SETUP_DEBOUNCE_MS = 60_000L
    private const val PER_USER_RANGE = 100_000

    private val setupLock = Any()

    @Volatile
    private var lastSetupUptimeMs: Long = -1L

    fun hasUsageStatsAccess(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            false
        }
    }

    internal fun resolveCurrentUserId(uid: Int = Process.myUid()): Int {
        return if (uid >= 0) uid / PER_USER_RANGE else 0
    }

    internal fun buildSetupCommand(packageName: String, userId: Int = 0): String {
        val safePkg = packageName.trim().ifEmpty { "com.agate.gamebooster" }
        val safeUserId = userId.coerceAtLeast(0)
        val qPkg = RootManager.quoteShellArg(safePkg)
        val legacyService = "$safePkg/$LEGACY_SERVICE_CLASS"
        val qLegacyService = RootManager.quoteShellArg(legacyService)
        return """
            pkill -f 'agate_watchdog\.sh' 2>/dev/null || true
            rm -f /data/adb/agate/agate_watchdog.sh /data/adb/service.d/agate_watchdog.sh /data/local/tmp/agate_watchdog.sh 2>/dev/null

            LEGACY_SVC=$qLegacyService
            CUR=${'$'}(settings --user $safeUserId get secure enabled_accessibility_services 2>/dev/null)
            case ":${'$'}CUR:" in
                *:"${'$'}LEGACY_SVC":*)
                    KEPT=""
                    OLD_IFS="${'$'}IFS"
                    set -f
                    IFS=":"
                    for svc in ${'$'}CUR; do
                        if [ -n "${'$'}svc" ] && [ "${'$'}svc" != "null" ] && [ "${'$'}svc" != "${'$'}LEGACY_SVC" ]; then
                            if [ -z "${'$'}KEPT" ]; then
                                KEPT="${'$'}svc"
                            else
                                KEPT="${'$'}KEPT:${'$'}svc"
                            fi
                        fi
                    done
                    IFS="${'$'}OLD_IFS"
                    set +f
                    if [ -n "${'$'}KEPT" ]; then
                        settings --user $safeUserId put secure enabled_accessibility_services "${'$'}KEPT"
                    else
                        settings --user $safeUserId put secure enabled_accessibility_services ""
                        settings --user $safeUserId put secure accessibility_enabled 0
                    fi
                    ;;
            esac

            CORE_OK=0
            cmd appops set --user $safeUserId $qPkg GET_USAGE_STATS allow 2>/dev/null || CORE_OK=1
            cmd appops set --user $safeUserId $qPkg SYSTEM_ALERT_WINDOW allow 2>/dev/null || CORE_OK=1
            cmd appops set --user $safeUserId $qPkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
            dumpsys deviceidle whitelist +$qPkg >/dev/null 2>&1 || true
            pm grant --user $safeUserId $qPkg android.permission.POST_NOTIFICATIONS 2>/dev/null || true
            [ "${'$'}CORE_OK" -eq 0 ]
        """.trimIndent()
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
            val userId = resolveCurrentUserId()
            val ok = RootManager.execute(buildSetupCommand(pkg, userId))
            if (ok) {
                lastSetupUptimeMs = SystemClock.uptimeMillis()
                Log.i(TAG, "UsageStats/overlay permissions enforced cleanly; legacy Accessibility watchdog removed")
            } else {
                Log.w(TAG, "UsageStats/overlay permission setup failed; retry remains unlocked")
            }
        }
    }
}
