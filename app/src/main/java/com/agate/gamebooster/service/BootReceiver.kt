package com.agate.gamebooster.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import com.agate.gamebooster.model.GameConfigManager

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        try {
            val userManager = context.getSystemService(Context.USER_SERVICE) as? UserManager
            if (userManager != null && !userManager.isUserUnlocked) {
                return
            }
            val appCtx = context.applicationContext
            if (GameConfigManager.isAutoDetectEnabled(appCtx) &&
                GameConfigManager.getEnabledPackages(appCtx).isNotEmpty()
            ) {
                Log.i(TAG, "Restoring GameDetectorService monitor after $action")
                GameDetectorService.startMonitoring(appCtx)
            }
        } catch (e: Exception) {
            Log.w(TAG, "BootReceiver skipped start safely: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
