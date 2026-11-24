package com.agate.gamebooster.service

import android.accessibilityservice.AccessibilityService
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.app.NotificationCompat
import com.agate.gamebooster.kernel.DetachedGuardManager
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.root.RootManager
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class GameDetectorService : AccessibilityService() {

    private val kernelTuner = KernelTuner()
    private var currentGame: String? = null
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var exitJob: Job? = null
    private var safetyNetJob: Job? = null
    private var isThermalBypassTripped = false
    private var consecutiveHotReadings = 0

    companion object {
        private const val TAG = "GameDetectorService"
        private const val CHANNEL_SAFETY = "agate_thermal_safety"
        var enableBypassCharging: Boolean = true
        var isOverlayEnabled: Boolean = true
        var activeGamePackage: String? = null
            private set

        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "android",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.google.android.gms",
            "com.android.vending",
            "com.google.android.webview",
            "com.android.webview",
            "com.google.android.inputmethod.latin",
            "com.touchtype.swiftkey",
            "com.samsung.android.honeyboard"
        )
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(TAG, "GameDetectorService connected")
        createNotificationChannel()
        checkForegroundAndReconcile()
    }

    private fun checkForegroundAndReconcile() {
        val fgPackage = getForegroundAppPackage()
        if (fgPackage != null && GameConfigManager.isGameEnabled(this, fgPackage)) {
            Log.i(TAG, "Game already in foreground on service connect: $fgPackage")
            startGameSession(fgPackage)
        } else {
            Log.i(TAG, "No game in foreground on service connect. Reconciling startup state.")
            kernelTuner.reconcileStartupState(this)
        }
    }

    private fun getForegroundAppPackage(): String? {
        // Primary: dumpsys window | grep mCurrentFocus
        val focusLine = RootManager.readCommand("dumpsys window 2>/dev/null | grep mCurrentFocus").trim()
        if (focusLine.isNotEmpty()) {
            val match = Regex("""u\d+\s+([a-zA-Z0-9._]+)/""").find(focusLine)
            if (match != null) {
                val pkg = match.groupValues[1]
                if (!pkg.startsWith("com.agate.gamebooster") && !IGNORED_PACKAGES.contains(pkg)) {
                    return pkg
                }
            }
        }

        // Fallback during transitions: dumpsys activity activities
        val resumeLine = RootManager.readCommand("dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity'").trim()
        if (resumeLine.isNotEmpty()) {
            val match = Regex("""([a-zA-Z0-9._]+)/""").find(resumeLine)
            if (match != null) {
                val pkg = match.groupValues[1]
                if (!pkg.startsWith("com.agate.gamebooster") && !IGNORED_PACKAGES.contains(pkg)) {
                    return pkg
                }
            }
        }
        return null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val packageName = event.packageName?.toString() ?: return

            if (GameConfigManager.isGameEnabled(this, packageName)) {
                exitJob?.cancel()
                exitJob = null

                if (currentGame != packageName) {
                    startGameSession(packageName)
                }
            } else {
                val isIgnored = packageName.startsWith("com.agate.gamebooster") ||
                        IGNORED_PACKAGES.contains(packageName) ||
                        packageName.contains("inputmethod") ||
                        packageName.contains("login") ||
                        packageName.contains("auth")

                if (isIgnored) return

                if (currentGame != null && exitJob == null) {
                    val departingGame = currentGame
                    Log.i(TAG, "Potential exit detected to $packageName. Starting 2.5s grace period for $departingGame")
                    exitJob = serviceScope.launch {
                        delay(2500L)
                        if (currentGame != null && currentGame == departingGame) {
                            Log.i(TAG, "Confirmed exit from game session: $departingGame (active: $packageName)")
                            stopGameSession()
                        }
                        exitJob = null
                    }
                }
            }
        }
    }

    private fun startGameSession(packageName: String) {
        currentGame = packageName
        activeGamePackage = packageName
        Log.i(TAG, "Game session started: $packageName")

        val pid = getPidForPackage(packageName)
        val isCpuLock = GameConfigManager.isAppCpuLockEnabled(this, packageName)
        val assignedTouchProfile = GameConfigManager.getCustomTouchProfile(this, packageName)
        val bypass = GameConfigManager.isAppBypassCharging(this, packageName)
        val showOverlay = GameConfigManager.isAppOverlayEnabled(this, packageName)
        val isGyroLock = GameConfigManager.isAppGyroLockEnabled(this, packageName)
        val perfLevel = GameConfigManager.getGamePerfLevel(this, packageName)
        val refreshRate = GameConfigManager.getGameRefreshRate(this, packageName)
        val thermalBypass = GameConfigManager.isThermalBypassEnabled(this)
        val fpsgoBypass = GameConfigManager.isAppFpsgoDisabled(this, packageName)

        kernelTuner.applyExtremeMode(
            gamePid = pid,
            enableCpuLock = isCpuLock,
            touchProfile = assignedTouchProfile,
            enableBypassCharging = bypass,
            enableGyroLock = isGyroLock,
            enableThermalBypass = thermalBypass,
            enableFpsgoBypass = fpsgoBypass,
            perfLevel = perfLevel,
            refreshRate = refreshRate,
            context = this,
            gamePackage = packageName
        )

        // 1. Start safety net watchdog and detached root guard immediately
        startSafetyNetWatchdog()

        // 2. Start floating HUD overlay service
        if (showOverlay) {
            try {
                val overlayIntent = Intent(this, FloatingOverlayService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(overlayIntent)
                } else {
                    startService(overlayIntent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cannot start FloatingOverlayService via context: ${e.message}. Using root start.")
                RootManager.execute("am start-foreground-service -n com.agate.gamebooster/.service.FloatingOverlayService 2>/dev/null")
            }
        }
    }

    private fun stopGameSession() {
        safetyNetJob?.cancel()
        safetyNetJob = null
        DetachedGuardManager.stopGuard()

        currentGame = null
        activeGamePackage = null

        kernelTuner.restoreDefaultMode(this)

        val overlayIntent = Intent(this, FloatingOverlayService::class.java)
        stopService(overlayIntent)
    }

    private fun startSafetyNetWatchdog() {
        safetyNetJob?.cancel()
        isThermalBypassTripped = false
        consecutiveHotReadings = 0

        val batteryFloor = GameConfigManager.getBatteryProtectionFloor(this)
        val batThresh = GameConfigManager.getThermalThresholdBattery(this)
        val socThresh = GameConfigManager.getThermalThresholdSoc(this)

        // Spawn detached root guard daemon
        DetachedGuardManager.startGuard(
            appPid = android.os.Process.myPid(),
            batteryFloor = batteryFloor,
            batTempLimit = batThresh,
            socTempLimit = socThresh
        )

        safetyNetJob = serviceScope.launch(Dispatchers.IO) {
            val tzSocPath = "/sys/class/thermal/thermal_zone1/temp"
            val tzCpuPath = "/sys/class/thermal/thermal_zone4/temp"

            while (currentGame != null) {
                DetachedGuardManager.updateHeartbeat()
                kernelTuner.power.checkAndEnforceFloor(batteryFloor)

                if (!isThermalBypassTripped && GameConfigManager.isThermalBypassEnabled(this@GameDetectorService)) {
                    val batTemp = RootManager.readSysfs("/sys/class/power_supply/battery/temp").toIntOrNull() ?: 0
                    val socTemp = RootManager.readSysfs(tzSocPath).toIntOrNull() ?: 0
                    val cpuTemp = RootManager.readSysfs(tzCpuPath).toIntOrNull() ?: 0
                    val maxSoc = maxOf(socTemp, cpuTemp)

                    if (batTemp >= batThresh || maxSoc >= socThresh) {
                        consecutiveHotReadings++
                        Log.w(TAG, "High temperature reading #$consecutiveHotReadings: Bat=${batTemp/10.0f}°C, SoC=${maxSoc/1000.0f}°C")
                        if (consecutiveHotReadings >= 2) {
                            Log.w(TAG, "Thermal Safety Net TRIPPED! Reverting thermal throttling daemons.")
                            kernelTuner.thermal.restoreThermalDefaults(this@GameDetectorService)
                            isThermalBypassTripped = true
                            showThermalSafetyNotification(maxOf(batTemp / 10, maxSoc / 1000))
                        }
                    } else {
                        consecutiveHotReadings = 0
                    }
                }
                delay(5000L)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_SAFETY,
                "Thermal Safety Net",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when thermal safety thresholds are reached"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun showThermalSafetyNotification(tempC: Int) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = NotificationCompat.Builder(this, CHANNEL_SAFETY)
            .setContentTitle("Thermal Protection Active")
            .setContentText("Device reached $tempC°C. Thermal limits restored to safeguard hardware.")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        manager.notify(2001, notification)
    }

    private fun getPidForPackage(pkg: String): Int {
        return try {
            val out = Shell.cmd("pidof $pkg").exec().out
            out.firstOrNull()?.split(" ")?.firstOrNull()?.toIntOrNull() ?: 0
        } catch (e: Exception) {
            0
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Accessibility service interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        safetyNetJob?.cancel()
        DetachedGuardManager.stopGuard()
        activeGamePackage = null
        GyroBoostController.stopGameSession()
        if (currentGame != null) {
            kernelTuner.restoreDefaultMode(this)
        }
    }
}
