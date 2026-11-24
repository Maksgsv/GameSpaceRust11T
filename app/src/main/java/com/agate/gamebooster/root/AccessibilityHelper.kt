package com.agate.gamebooster.root

import android.content.Context
import android.provider.Settings
import android.util.Base64
import android.util.Log

object AccessibilityHelper {
    private const val TAG = "AccessibilityHelper"
    private const val SERVICE_NAME = "com.agate.gamebooster/com.agate.gamebooster.service.GameDetectorService"
    private const val SCRIPT_PATH = "/data/local/tmp/agate_watchdog.sh"
    private const val BOOT_SCRIPT_DIR = "/data/adb/service.d"

    fun ensureAccessibilityEnabled() {
        val cmds = """
            settings put secure accessibility_enabled 1
            CUR=${'$'}(settings get secure enabled_accessibility_services 2>/dev/null)
            case "${'$'}CUR" in
                *"$SERVICE_NAME"*) ;;
                "null"|"") settings put secure enabled_accessibility_services "$SERVICE_NAME" ;;
                *) settings put secure enabled_accessibility_services "${'$'}CUR:$SERVICE_NAME" ;;
            esac
            appops set com.agate.gamebooster SYSTEM_ALERT_WINDOW allow 2>/dev/null
            pm grant com.agate.gamebooster android.permission.POST_NOTIFICATIONS 2>/dev/null
        """.trimIndent()
        RootManager.execute(cmds)
        Log.i(TAG, "Accessibility service enforced via root")
    }

    fun installAndStartWatchdog() {
        val scriptContent = """
#!/system/bin/sh
TARGET="$SERVICE_NAME"
while true; do
    CUR=${'$'}(settings get secure enabled_accessibility_services 2>/dev/null)
    case "${'$'}CUR" in
        *"${'$'}TARGET"*) ;;
        *)
            settings put secure accessibility_enabled 1
            if [ -z "${'$'}CUR" ] || [ "${'$'}CUR" = "null" ]; then
                settings put secure enabled_accessibility_services "${'$'}TARGET"
            else
                settings put secure enabled_accessibility_services "${'$'}CUR:${'$'}TARGET"
            fi
            ;;
    esac
    sleep 3
done
        """.trimIndent()

        val base64Script = Base64.encodeToString(scriptContent.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        val cmds = """
            echo "$base64Script" | base64 -d > $SCRIPT_PATH
            chmod 755 $SCRIPT_PATH
            
            # Persist to Magisk/KernelSU service.d for boot persistence
            if [ -d $BOOT_SCRIPT_DIR ]; then
                cp $SCRIPT_PATH $BOOT_SCRIPT_DIR/agate_watchdog.sh 2>/dev/null
                chmod 755 $BOOT_SCRIPT_DIR/agate_watchdog.sh 2>/dev/null
            fi
            
            # Start background daemon if not already running
            if ! pgrep -f "$SCRIPT_PATH" >/dev/null 2>&1; then
                nohup $SCRIPT_PATH >/dev/null 2>&1 &
            fi
        """.trimIndent()

        RootManager.execute(cmds)
        ensureAccessibilityEnabled()
        Log.i(TAG, "Watchdog daemon installed and running")
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        return try {
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            enabledServices.contains(context.packageName)
        } catch (e: Exception) {
            false
        }
    }
}
