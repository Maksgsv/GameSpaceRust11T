package com.agate.gamebooster.root

import android.app.AppOpsManager
import android.content.Context
import android.os.Process
import com.agate.gamebooster.nativecore.RustCore

object UsageMonitorHelper {
    internal fun resolveCurrentUserId(uid: Int = Process.myUid()): Int {
        return if (RustCore.isLoaded) {
            RustCore.nativeUsageResolveUserId(uid)
        } else if (uid >= 0) {
            uid / 100_000
        } else {
            0
        }
    }

    internal fun buildSetupCommand(packageName: String, userId: Int = 0): String {
        return RustCore.nativeUsageBuildSetupCmd(packageName, userId)
    }

    fun hasUsageStatsAccess(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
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

    fun ensurePermissionsAndCleanLegacy(force: Boolean = false, context: Context? = null): Boolean {
        if (!RustCore.isLoaded) return false
        val pkg = context?.packageName ?: "com.agate.gamebooster"
        val userId = resolveCurrentUserId()
        return RustCore.nativeUsageEnsurePermissions(pkg, userId, force)
    }
}
