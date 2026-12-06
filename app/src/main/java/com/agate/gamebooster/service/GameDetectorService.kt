package com.agate.gamebooster.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.agate.gamebooster.kernel.DetachedGuardManager
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.PanelTouchController
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

internal class SessionTransitionCoordinator {
    private val mutex = Mutex()

    @Volatile
    var desiredPackage: String? = null
        private set

    suspend fun runStart(packageName: String, block: suspend () -> Unit): Boolean {
        desiredPackage = packageName
        return mutex.withLock {
            if (desiredPackage != packageName) {
                false
            } else {
                block()
                true
            }
        }
    }

    suspend fun runStop(expectedPackage: String?, block: suspend () -> Unit): Boolean {
        if (expectedPackage != null && desiredPackage != expectedPackage) {
            return false
        }
        desiredPackage = null
        return mutex.withLock {
            if (desiredPackage != null) {
                false
            } else {
                block()
                true
            }
        }
    }

    fun reset() {
        desiredPackage = null
    }
}

internal enum class ThermalSafetyDecision {
    NONE,
    TRIP_HOT,
    TRIP_UNREADABLE
}

internal class ThermalSafetyTracker(
    private val hotLimit: Int = 2,
    private val unreadableLimit: Int = 3
) {
    @Volatile
    var consecutiveHotReadings: Int = 0
        private set

    @Volatile
    var consecutiveUnreadableReadings: Int = 0
        private set

    fun reset() {
        consecutiveHotReadings = 0
        consecutiveUnreadableReadings = 0
    }

    fun recordReading(
        batTempC: Float,
        maxSocTempC: Float,
        batThreshC: Float,
        socThreshC: Float
    ): ThermalSafetyDecision {
        val isBatHot = GameDetectorService.isThermalThresholdExceeded(batTempC, batThreshC)
        val isSocHot = GameDetectorService.isThermalThresholdExceeded(maxSocTempC, socThreshC)
        if (isBatHot || isSocHot) {
            consecutiveUnreadableReadings = 0
            consecutiveHotReadings++
            return if (consecutiveHotReadings >= hotLimit) {
                ThermalSafetyDecision.TRIP_HOT
            } else {
                ThermalSafetyDecision.NONE
            }
        }

        val hasAnyValidTemp = GameDetectorService.isThermalReadingValid(batTempC) ||
            GameDetectorService.isThermalReadingValid(maxSocTempC)
        if (!hasAnyValidTemp) {
            consecutiveHotReadings = 0
            consecutiveUnreadableReadings++
            return if (consecutiveUnreadableReadings >= unreadableLimit) {
                ThermalSafetyDecision.TRIP_UNREADABLE
            } else {
                ThermalSafetyDecision.NONE
            }
        }

        reset()
        return ThermalSafetyDecision.NONE
    }
}

class GameDetectorService : Service() {

    private val kernelTuner = KernelTuner()
    private val sessionCoordinator = SessionTransitionCoordinator()
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var monitorJob: Job? = null
    private var exitJob: Job? = null
    private var safetyNetJob: Job? = null
    private var orientationSyncJob: Job? = null
    private var startupReconcileJob: Job? = null
    private var startupReconcileScheduled = false
    private var displayManager: DisplayManager? = null
    private var isDisplayListenerRegistered = false

    @Volatile
    private var lastAppliedPanelOrientation: Int = -1

    @Volatile
    private var currentGame: String? = null

    @Volatile
    private var manualSessionPackage: String? = null

    @Volatile
    private var isScreenInteractive: Boolean = true

    @Volatile
    private var isThermalBypassTripped = false

    private val thermalSafetyTracker = ThermalSafetyTracker()
    private val orientationHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastEventTimestampMs: Long = 0L

    @Volatile
    private var manualLaunchGraceUntilUptimeMs: Long = 0L

    private val screenWakeSignal = Channel<Unit>(Channel.CONFLATED)

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || currentGame == null) return
            syncPanelOrientationDebounced()
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    screenWakeSignal.trySend(Unit)
                    if (currentGame != null) {
                        syncPanelOrientationDebounced(force = true)
                    }
                }
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                }
            }
        }
    }

    companion object {
        private const val TAG = "GameDetectorService"
        private const val CHANNEL_MONITOR = "agate_session_monitor"
        private const val CHANNEL_SAFETY = "agate_thermal_safety"
        private const val NOTIF_MONITOR_ID = 1002
        private const val POLL_INTERVAL_MS = 1200L
        private const val EXIT_GRACE_MS = 2500L

        const val ACTION_START_MONITOR = "com.agate.gamebooster.action.START_MONITOR"
        const val ACTION_MANUAL_LAUNCH = "com.agate.gamebooster.action.MANUAL_LAUNCH"
        const val EXTRA_PACKAGE = "extra_package"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var directJniBlockedBySelinux: Boolean = false

        @Volatile
        var pendingManualLaunchPackage: String? = null
            private set

        private val _activeGamePackageFlow = MutableStateFlow<String?>(null)
        val activeGamePackageFlow: StateFlow<String?> = _activeGamePackageFlow.asStateFlow()

        val activeGamePackage: String?
            get() = _activeGamePackageFlow.value

        private val FOCUS_PKG_REGEX = Regex("""u\d+\s+([a-zA-Z0-9._]+)/""")
        private val WHITESPACE_REGEX = Regex("\\s+")

        private val IGNORED_PACKAGES = setOf(
            "com.android.systemui",
            "android",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.google.android.gms",
            "com.android.vending",
            "com.android.webview",
            "com.google.android.webview",
            "com.google.android.inputmethod.latin"
        )

        internal fun isThermalReadingValid(tempC: Float): Boolean =
            tempC.isFinite() && tempC > 0.0f

        internal fun isThermalThresholdExceeded(tempC: Float, thresholdC: Float): Boolean =
            isThermalReadingValid(tempC) && thresholdC.isFinite() && tempC >= thresholdC

        internal fun computeUsageEventWindowStart(lastEventTimestampMs: Long, nowMs: Long): Long {
            if (nowMs <= 0L) return 0L
            if (lastEventTimestampMs <= 0L || lastEventTimestampMs > nowMs + 1_000L) {
                return (nowMs - 2_000L).coerceAtLeast(0L)
            }
            return (lastEventTimestampMs - 500L).coerceAtLeast((nowMs - 8_000L).coerceAtLeast(0L))
        }

        internal fun isIgnoredTransitionPackageName(packageName: String): Boolean {
            val lower = packageName.lowercase(Locale.US)
            return lower.startsWith("com.agate.gamebooster") ||
                IGNORED_PACKAGES.contains(packageName) ||
                lower.contains("inputmethod") ||
                lower.contains("keyboard") ||
                lower.contains(".ime") ||
                lower.contains("login") ||
                lower.contains("auth")
        }

        internal fun parseForegroundWindowState(
            focusOutput: String,
            selfPackageName: String,
            isIgnored: (String) -> Boolean = ::isIgnoredTransitionPackageName
        ): Pair<String?, Boolean> {
            if (focusOutput.isBlank()) return null to false
            val lines = focusOutput.lineSequence().map { it.trim() }.toList()
            var selfInFocusedApp = false
            for (line in lines) {
                if (!line.contains("mCurrentFocus")) continue
                val pkg = FOCUS_PKG_REGEX.find(line)?.groupValues?.getOrNull(1) ?: continue
                if (pkg == selfPackageName) {
                    selfInFocusedApp = true
                }
                if (!isIgnored(pkg)) return pkg to false
            }
            for (line in lines) {
                if (!line.contains("mFocusedApp")) continue
                val pkg = FOCUS_PKG_REGEX.find(line)?.groupValues?.getOrNull(1) ?: continue
                if (pkg == selfPackageName) {
                    selfInFocusedApp = true
                }
                if (!isIgnored(pkg)) return pkg to false
            }
            return null to selfInFocusedApp
        }

        fun startMonitoring(context: Context) {
            if (!GameConfigManager.isAutoDetectEnabled(context)) return
            if (GameConfigManager.getEnabledPackages(context).isEmpty()) return
            val intent = Intent(context, GameDetectorService::class.java).apply {
                action = ACTION_START_MONITOR
            }
            startForegroundCompat(context, intent)
        }

        fun stopMonitoring(context: Context) {
            if (isRunning) {
                try {
                    context.stopService(Intent(context, GameDetectorService::class.java))
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to stop GameDetectorService: ${e.message}")
                }
            }
        }

        fun markManualLaunchPending(packageName: String) {
            pendingManualLaunchPackage = packageName
        }

        fun clearManualLaunchPending(packageName: String) {
            if (pendingManualLaunchPackage == packageName) {
                pendingManualLaunchPackage = null
            }
        }

        fun notifyManualLaunch(context: Context, packageName: String) {
            pendingManualLaunchPackage = packageName
            val intent = Intent(context, GameDetectorService::class.java).apply {
                action = ACTION_MANUAL_LAUNCH
                putExtra(EXTRA_PACKAGE, packageName)
            }
            startForegroundCompat(context, intent)
        }

        private fun startForegroundCompat(context: Context, intent: Intent) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start GameDetectorService: ${e.message}")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannels()
        startForeground(NOTIF_MONITOR_ID, createMonitorNotification())

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenInteractive = pm?.isInteractive ?: true
        lastEventTimestampMs = System.currentTimeMillis()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_MANUAL_LAUNCH -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE)
                if (!pkg.isNullOrEmpty()) {
                    manualSessionPackage = pkg
                    exitJob?.cancel()
                    exitJob = null
                    serviceScope.launch {
                        attachPreTunedSession(pkg)
                    }
                }
                startMonitorLoop(null)
            }
            ACTION_START_MONITOR, null -> {
                if (currentGame == null && manualSessionPackage == null && pendingManualLaunchPackage == null) {
                    if (!startupReconcileScheduled) {
                        startupReconcileScheduled = true
                        startupReconcileJob = serviceScope.launch(Dispatchers.IO) {
                            try {
                                recoverOrReconcileStartup()
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                Log.w(TAG, "Startup reconcile failed: ${e.message}")
                            }
                        }
                    }
                }
                startMonitorLoop(startupReconcileJob)
            }
            else -> {
                startMonitorLoop(null)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val monitorChannel = NotificationChannel(
                CHANNEL_MONITOR,
                "Game Session Monitor",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Monitors active game launches for tuning and thermal protection"
                setShowBadge(false)
            }
            val safetyChannel = NotificationChannel(
                CHANNEL_SAFETY,
                "Thermal Safety Net",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alerts when thermal safety thresholds are reached"
            }
            manager.createNotificationChannel(monitorChannel)
            manager.createNotificationChannel(safetyChannel)
        }
    }

    private fun createMonitorNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_MONITOR)
            .setContentTitle("Game Space Monitor")
            .setContentText("Ready for automatic game boost & hardware protection")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    private fun startMonitorLoop(reconcileJob: Job? = null) {
        if (monitorJob?.isActive == true) return
        val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager

        monitorJob = serviceScope.launch(Dispatchers.IO) {
            try {
                reconcileJob?.join()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Startup reconcile join error: ${e.message}")
            }
            if (currentGame == null && manualSessionPackage == null) {
                delay(350L)
                val initialPkg = try {
                    detectCurrentForegroundPackage(usageStatsManager)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Initial foreground probe error: ${e.message}")
                    null
                }
                if (!initialPkg.isNullOrEmpty() && currentGame == null) {
                    withContext(Dispatchers.Main) {
                        handleForegroundTransition(initialPkg)
                    }
                }
            }

            while (isActive) {
                try {
                    if (!isScreenInteractive) {
                        if (screenWakeSignal.receiveCatching().isClosed) break
                        lastEventTimestampMs = System.currentTimeMillis() - 2_000L
                        val wakePkg = detectCurrentForegroundPackage(usageStatsManager)
                        if (!wakePkg.isNullOrEmpty()) {
                            withContext(Dispatchers.Main) {
                                handleForegroundTransition(wakePkg)
                            }
                        }
                        continue
                    }

                    val nextPkg = if (UsageMonitorHelper.hasUsageStatsAccess(applicationContext)) {
                        queryLatestForegroundEvent(usageStatsManager)
                    } else if (RootManager.isRootGranted()) {
                        getForegroundAppPackageViaRoot()
                    } else {
                        null
                    }
                    if (!nextPkg.isNullOrEmpty()) {
                        withContext(Dispatchers.Main) {
                            handleForegroundTransition(nextPkg)
                        }
                    }
                    delay(POLL_INTERVAL_MS)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Monitor loop iteration error: ${e.message}")
                    delay(POLL_INTERVAL_MS)
                }
            }
        }
    }

    private fun queryLatestForegroundEvent(usageStatsManager: UsageStatsManager?): String? {
        if (usageStatsManager == null) return null
        val now = System.currentTimeMillis()
        if (lastEventTimestampMs > now + 1_000L) {
            lastEventTimestampMs = (now - 2_000L).coerceAtLeast(0L)
        }
        val windowStart = computeUsageEventWindowStart(lastEventTimestampMs, now)
        if (windowStart >= now) return null

        return try {
            val events = usageStatsManager.queryEvents(windowStart, now) ?: return null
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            var latestTs = lastEventTimestampMs

            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val type = event.eventType
                val isForeground = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    type == UsageEvents.Event.ACTIVITY_RESUMED
                } else {
                    @Suppress("DEPRECATION")
                    type == UsageEvents.Event.MOVE_TO_FOREGROUND
                }
                if (isForeground && !event.packageName.isNullOrEmpty() && event.timeStamp >= latestTs) {
                    latestTs = event.timeStamp
                    latestPkg = event.packageName
                }
            }
            if (latestTs > lastEventTimestampMs) {
                lastEventTimestampMs = latestTs + 1L
            }
            latestPkg
        } catch (e: Exception) {
            Log.w(TAG, "UsageEvents query error: ${e.message}")
            null
        }
    }

    private fun queryRecentForegroundViaUsageStats(
        usageStatsManager: UsageStatsManager?,
        lookbackMs: Long
    ): String? {
        if (usageStatsManager == null) return null
        val now = System.currentTimeMillis()
        return try {
            val stats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - lookbackMs,
                now
            ) ?: return null

            val topPkg = stats
                .filter { it.lastTimeUsed >= now - lookbackMs }
                .maxByOrNull { it.lastTimeUsed }
                ?.packageName ?: return null
            if (isIgnoredTransitionPackage(topPkg)) null else topPkg
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun recoverOrReconcileStartup() {
        val appCtx = applicationContext
        val hasRoot = RootManager.ensureRootGranted()
        if (hasRoot) {
            UsageMonitorHelper.ensurePermissionsAndCleanLegacy(context = appCtx)
        }

        if (currentGame != null || manualSessionPackage != null || pendingManualLaunchPackage != null) {
            return
        }

        val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        val persistedPkg = GameConfigManager.getActiveSessionPackage(appCtx)
        val wasManual = GameConfigManager.wasActiveSessionManual(appCtx)
        val (rootFg, isSelfFocused) = if (hasRoot) {
            getForegroundWindowStateViaRoot()
        } else {
            null to false
        }
        val detectedFg = when {
            !rootFg.isNullOrEmpty() -> rootFg
            isSelfFocused -> null
            else -> queryRecentForegroundViaUsageStats(usageStatsManager, lookbackMs = 120_000L)
        }

        val recoveryPkg: String? = when {
            !detectedFg.isNullOrEmpty() &&
                (GameConfigManager.isGameEnabled(appCtx, detectedFg) ||
                    (wasManual && detectedFg == persistedPkg)) -> detectedFg
            detectedFg.isNullOrEmpty() && !isSelfFocused && !persistedPkg.isNullOrEmpty() && hasRoot &&
                isPackageProcessRunningViaRoot(persistedPkg) &&
                (GameConfigManager.isGameEnabled(appCtx, persistedPkg) || wasManual) -> persistedPkg
            else -> null
        }

        if (recoveryPkg != null) {
            Log.i(
                TAG,
                "Recovering active game session after restart: $recoveryPkg (wasManual=$wasManual)"
            )
            if (wasManual && recoveryPkg == persistedPkg) {
                manualSessionPackage = recoveryPkg
            }
            withContext(Dispatchers.Main) {
                startGameSession(recoveryPkg)
            }
            return
        }

        if (!persistedPkg.isNullOrEmpty()) {
            GameConfigManager.clearActiveSession(appCtx)
        }

        if (currentGame == null &&
            manualSessionPackage == null &&
            pendingManualLaunchPackage == null
        ) {
            kernelTuner.reconcileStartupState(appCtx)
        }
    }

    private fun detectCurrentForegroundPackage(usageStatsManager: UsageStatsManager?): String? {
        if (RootManager.ensureRootGranted()) {
            val (viaRoot, isSelfFocused) = getForegroundWindowStateViaRoot()
            if (!viaRoot.isNullOrEmpty()) return viaRoot
            if (isSelfFocused) return null
        }
        return queryRecentForegroundViaUsageStats(usageStatsManager, lookbackMs = 120_000L)
    }

    private fun getForegroundWindowStateViaRoot(): Pair<String?, Boolean> {
        val focusOutput = RootManager.executeAndGetOutput(
            "dumpsys window 2>/dev/null | grep -E \"mCurrentFocus|mFocusedApp\""
        ).joinToString("\n")
        return parseForegroundWindowState(focusOutput, packageName)
    }

    private fun getForegroundAppPackageViaRoot(): String? {
        return getForegroundWindowStateViaRoot().first
    }

    private fun isPackageProcessRunningViaRoot(packageName: String): Boolean {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return false
        val out = RootManager.readCommand(
            "pidof ${RootManager.quoteShellArg(trimmed)} 2>/dev/null"
        ).trim()
        return out.split(WHITESPACE_REGEX).any { it.toIntOrNull() != null }
    }

    private fun isIgnoredTransitionPackage(packageName: String): Boolean {
        return isIgnoredTransitionPackageName(packageName)
    }

    private fun handleForegroundTransition(packageName: String) {
        if (GameConfigManager.isGameEnabled(this, packageName) || packageName == manualSessionPackage) {
            exitJob?.cancel()
            exitJob = null

            if (sessionCoordinator.desiredPackage != packageName || currentGame != packageName) {
                serviceScope.launch {
                    startGameSession(packageName)
                }
            }
        } else if (!isIgnoredTransitionPackage(packageName)) {
            if (SystemClock.uptimeMillis() < manualLaunchGraceUntilUptimeMs) {
                return
            }
            val active = currentGame
            if (active != null && exitJob == null) {
                val departingGame = active
                Log.i(TAG, "Potential exit detected to $packageName. Starting 2.5s grace period for $departingGame")
                exitJob = serviceScope.launch {
                    val selfJob = currentCoroutineContext()[Job]
                    try {
                        delay(EXIT_GRACE_MS)
                        if (currentGame == departingGame) {
                            Log.i(TAG, "Confirmed exit from game session: $departingGame (active: $packageName)")
                            stopGameSession(expectedPackage = departingGame)
                        }
                    } finally {
                        if (exitJob === selfJob) {
                            exitJob = null
                        }
                    }
                }
            }
        }
    }

    private suspend fun attachPreTunedSession(packageName: String) {
        sessionCoordinator.runStart(packageName) {
            lastEventTimestampMs = System.currentTimeMillis()
            manualLaunchGraceUntilUptimeMs = SystemClock.uptimeMillis() + 3_000L
            currentGame = packageName
            _activeGamePackageFlow.value = packageName
            pendingManualLaunchPackage = null
            lastAppliedPanelOrientation = PanelTouchController.resolvePanelOrientation(applicationContext)
            startOrientationSync()
            syncPanelOrientationDebounced(force = true, delayMs = 350L)
            withContext(Dispatchers.IO) {
                GameConfigManager.setActiveSession(applicationContext, packageName, isManual = true)
            }
            if (sessionCoordinator.desiredPackage != packageName) return@runStart
            Log.i(TAG, "Manual game launch session registered: $packageName")
            startSafetyNetWatchdog()
            startOverlayIfEnabled(packageName)
        }
    }

    private suspend fun startGameSession(packageName: String) {
        sessionCoordinator.runStart(packageName) {
            currentGame = packageName
            _activeGamePackageFlow.value = packageName
            pendingManualLaunchPackage = null
            Log.i(TAG, "Game session started: $packageName")

            val appCtx = applicationContext
            withContext(Dispatchers.IO) {
                val assignedTouchProfile = GameConfigManager.getCustomTouchProfile(appCtx, packageName)
                val bypass = GameConfigManager.isAppBypassCharging(appCtx, packageName)
                val isGyroLock = GameConfigManager.isAppGyroLockEnabled(appCtx, packageName)
                val perfLevel = GameConfigManager.getGamePerfLevel(appCtx, packageName)
                val isCpuLock = (perfLevel == "extreme")
                val refreshRate = GameConfigManager.getGameRefreshRate(appCtx, packageName)
                val thermalBypass = GameConfigManager.isThermalBypassEnabled(appCtx)
                val fpsgoBypass = GameConfigManager.isAppFpsgoDisabled(appCtx, packageName)
                lastAppliedPanelOrientation = PanelTouchController.resolvePanelOrientation(appCtx)

                GameConfigManager.setActiveSession(
                    appCtx,
                    packageName,
                    isManual = (manualSessionPackage == packageName)
                )

                kernelTuner.applyExtremeMode(
                    enableCpuLock = isCpuLock,
                    touchProfile = assignedTouchProfile,
                    enableBypassCharging = bypass,
                    enableGyroLock = isGyroLock,
                    enableThermalBypass = thermalBypass,
                    enableFpsgoBypass = fpsgoBypass,
                    perfLevel = perfLevel,
                    refreshRate = refreshRate,
                    context = appCtx
                )
            }

            if (currentGame != packageName || sessionCoordinator.desiredPackage != packageName) return@runStart

            startOrientationSync()
            syncPanelOrientationDebounced(force = false, delayMs = 450L)
            startSafetyNetWatchdog()
            startOverlayIfEnabled(packageName)
        }
    }

    private fun startOverlayIfEnabled(packageName: String) {
        if (!GameConfigManager.isAppOverlayEnabled(applicationContext, packageName)) return
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission unavailable; skipping FloatingOverlayService launch")
            return
        }
        try {
            val overlayIntent = Intent(this, FloatingOverlayService::class.java).apply {
                putExtra(FloatingOverlayService.EXTRA_GAME_PACKAGE, packageName)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(overlayIntent)
            } else {
                startService(overlayIntent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start FloatingOverlayService: ${e.message}")
        }
    }

    private suspend fun stopGameSession(expectedPackage: String? = null) {
        sessionCoordinator.runStop(expectedPackage) {
            stopOrientationSync()
            safetyNetJob?.cancel()
            safetyNetJob = null

            currentGame = null
            _activeGamePackageFlow.value = null
            pendingManualLaunchPackage = null
            val wasManualOnly = (manualSessionPackage != null) && !GameConfigManager.isAutoDetectEnabled(applicationContext)
            manualSessionPackage = null

            stopOverlayServiceSafely()

            val appCtx = applicationContext
            withContext(Dispatchers.IO) {
                GameConfigManager.clearActiveSession(appCtx)
                kernelTuner.restoreDefaultMode(appCtx)
            }

            if (wasManualOnly) {
                stopSelf()
            }
        }
    }

    private fun stopOverlayServiceSafely() {
        try {
            stopService(Intent(this, FloatingOverlayService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "stopOverlayServiceSafely warning: ${e.message}")
        }
    }

    private fun revertBypassTuningForSafety(appCtx: Context, restoreCharging: Boolean) {
        kernelTuner.thermal.restoreThermalDefaults(appCtx)
        kernelTuner.cpuPpm.restoreDefaultGovernor(appCtx)
        RustEngineBridge.execCliArgs("fpsgo", "restore", context = appCtx)
        if (restoreCharging) {
            kernelTuner.power.restoreNormalCharging()
        }
        isThermalBypassTripped = true
    }

    private fun startSafetyNetWatchdog() {
        safetyNetJob?.cancel()
        isThermalBypassTripped = false
        thermalSafetyTracker.reset()

        val appCtx = applicationContext
        val myPid = Process.myPid()

        safetyNetJob = serviceScope.launch(Dispatchers.IO) {
            try {
                val initFloor = GameConfigManager.getBatteryProtectionFloor(appCtx)
                val initBatThresh = GameConfigManager.getThermalThresholdBattery(appCtx)
                val initSocThresh = GameConfigManager.getThermalThresholdSoc(appCtx)
                val guardedPkg = currentGame ?: manualSessionPackage
                DetachedGuardManager.startGuard(
                    appPid = myPid,
                    batteryFloor = initFloor,
                    batTempLimit = initBatThresh,
                    socTempLimit = initSocThresh,
                    context = appCtx,
                    gamePackage = guardedPkg,
                    appDeathGraceSecs = 90
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "DetachedGuardManager start warning: ${e.message}")
            }

            while (isActive && currentGame != null) {
                try {
                    val batteryFloor = GameConfigManager.getBatteryProtectionFloor(appCtx)
                    val batThreshC = GameConfigManager.getThermalThresholdBattery(appCtx) / 10.0f
                    val socThreshC = GameConfigManager.getThermalThresholdSoc(appCtx) / 1000.0f

                    DetachedGuardManager.updateHeartbeat(appCtx)
                    kernelTuner.power.checkAndEnforceFloor(batteryFloor, batThreshC)

                    if (!isThermalBypassTripped && GameConfigManager.isThermalBypassEnabled(appCtx)) {
                        var batTempC = -1.0f
                        var maxSocTempC = -1.0f

                        if (!directJniBlockedBySelinux && GameSpaceNative.isLoaded) {
                            batTempC = GameSpaceNative.nativeReadBatteryTemp()
                            maxSocTempC = GameSpaceNative.nativeReadMaxSocTemp()
                        }
                        if (!isThermalReadingValid(batTempC) || !isThermalReadingValid(maxSocTempC)) {
                            directJniBlockedBySelinux = true
                            val statusJson = RustEngineBridge.execStatusJson(appCtx)
                            if (statusJson != null) {
                                if (!isThermalReadingValid(batTempC)) {
                                    batTempC = statusJson.optDouble("batTempC", -1.0).toFloat()
                                }
                                if (!isThermalReadingValid(maxSocTempC)) {
                                    maxSocTempC = statusJson.optDouble("socTempC", -1.0).toFloat()
                                }
                            }
                        }

                        val isBatHot = isThermalThresholdExceeded(batTempC, batThreshC)
                        val safeBatLog = (if (batTempC.isFinite()) batTempC else 0.0f).coerceAtLeast(0.0f)
                        val safeSocLog = (if (maxSocTempC.isFinite()) maxSocTempC else 0.0f).coerceAtLeast(0.0f)

                        when (thermalSafetyTracker.recordReading(batTempC, maxSocTempC, batThreshC, socThreshC)) {
                            ThermalSafetyDecision.TRIP_HOT -> {
                                Log.w(
                                    TAG,
                                    String.format(
                                        Locale.US,
                                        "Thermal Safety Net TRIPPED (#%d): Bat=%.1f°C, SoC=%.1f°C. Restoring stock limits.",
                                        thermalSafetyTracker.consecutiveHotReadings,
                                        safeBatLog,
                                        safeSocLog
                                    )
                                )
                                revertBypassTuningForSafety(appCtx, restoreCharging = isBatHot)
                                val peakC = maxOf(safeBatLog, safeSocLog).toInt()
                                withContext(Dispatchers.Main) {
                                    showThermalSafetyNotification(peakC)
                                }
                            }
                            ThermalSafetyDecision.TRIP_UNREADABLE -> {
                                Log.w(
                                    TAG,
                                    "Thermal Safety Net TRIPPED (fail-closed): sensors unreadable for ${thermalSafetyTracker.consecutiveUnreadableReadings} consecutive readings; restoring stock limits."
                                )
                                revertBypassTuningForSafety(appCtx, restoreCharging = true)
                            }
                            ThermalSafetyDecision.NONE -> {
                                if (thermalSafetyTracker.consecutiveHotReadings > 0) {
                                    Log.w(
                                        TAG,
                                        String.format(
                                            Locale.US,
                                            "High temperature reading #%d: Bat=%.1f°C, SoC=%.1f°C",
                                            thermalSafetyTracker.consecutiveHotReadings,
                                            safeBatLog,
                                            safeSocLog
                                        )
                                    )
                                }
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Safety watchdog iteration error: ${e.message}")
                }
                delay(8000L)
            }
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
        try {
            manager.notify(2001, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification permission unavailable: ${e.message}")
        }
    }

    private fun startOrientationSync() {
        if (isDisplayListenerRegistered) return
        val dm = displayManager ?: (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.also { displayManager = it } ?: return
        dm.registerDisplayListener(displayListener, orientationHandler)
        isDisplayListenerRegistered = true
    }

    private fun stopOrientationSync() {
        orientationSyncJob?.cancel()
        orientationSyncJob = null
        lastAppliedPanelOrientation = -1
        if (isDisplayListenerRegistered) {
            try {
                displayManager?.unregisterDisplayListener(displayListener)
            } catch (_: Exception) {}
            isDisplayListenerRegistered = false
        }
        orientationHandler.removeCallbacksAndMessages(null)
    }

    private fun syncPanelOrientationDebounced(force: Boolean = false, delayMs: Long = 150L) {
        orientationSyncJob?.cancel()
        val appCtx = applicationContext
        orientationSyncJob = serviceScope.launch {
            delay(delayMs)
            if (currentGame == null || !isScreenInteractive) return@launch
            val rot = PanelTouchController.resolvePanelOrientation(appCtx)
            if (!force && rot == lastAppliedPanelOrientation) return@launch
            lastAppliedPanelOrientation = rot
            withContext(Dispatchers.IO) {
                kernelTuner.touch.setPanelOrientation(rot, appCtx)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        stopOrientationSync()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
        val hadActiveGame = currentGame != null
        val appCtx = applicationContext
        sessionCoordinator.reset()
        currentGame = null
        _activeGamePackageFlow.value = null
        pendingManualLaunchPackage = null
        monitorJob?.cancel()
        exitJob?.cancel()
        safetyNetJob?.cancel()
        startupReconcileJob?.cancel()
        screenWakeSignal.close()
        serviceScope.cancel()
        GyroBoostController.stopGameSession()
        stopOverlayServiceSafely()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                GameConfigManager.clearActiveSession(appCtx)
                if (hadActiveGame) {
                    kernelTuner.restoreDefaultMode(appCtx)
                } else {
                    DetachedGuardManager.stopGuard()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "onDestroy restore warning: ${e.message}")
            }
        }
    }
}
