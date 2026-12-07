package com.agate.gamebooster.service

import android.app.KeyguardManager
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
import android.content.pm.ServiceInfo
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
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.agate.gamebooster.kernel.DetachedGuardManager
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.PanelTouchController
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.kernel.SidebarToolsController
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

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

/**
 * Tracks consecutive over-threshold and unreadable thermal samples per sensor.
 * When [requireSoc] is `true` (default when thermal bypass is active), losing either the SoC
 * sensor or the battery sensor for [unreadableLimit] consecutive ticks triggers fail-closed trip.
 */
internal class ThermalSafetyTracker(
    private val hotLimit: Int = 2,
    private val unreadableLimit: Int = 3
) {
    @Volatile
    var consecutiveHotReadings: Int = 0
        private set

    @Volatile
    var consecutiveBatUnreadable: Int = 0
        private set

    @Volatile
    var consecutiveSocUnreadable: Int = 0
        private set

    @Volatile
    var consecutiveBothUnreadable: Int = 0
        private set

    @Volatile
    var consecutiveUnreadableReadings: Int = 0
        private set

    fun reset() {
        consecutiveHotReadings = 0
        consecutiveBatUnreadable = 0
        consecutiveSocUnreadable = 0
        consecutiveBothUnreadable = 0
        consecutiveUnreadableReadings = 0
    }

    fun recordReading(
        batTempC: Float,
        maxSocTempC: Float,
        batThreshC: Float,
        socThreshC: Float,
        requireSoc: Boolean = true
    ): ThermalSafetyDecision {
        val isBatHot = GameDetectorService.isThermalThresholdExceeded(batTempC, batThreshC)
        val isSocHot = GameDetectorService.isThermalThresholdExceeded(maxSocTempC, socThreshC)
        if (isBatHot || isSocHot) {
            consecutiveBatUnreadable = 0
            consecutiveSocUnreadable = 0
            consecutiveBothUnreadable = 0
            consecutiveUnreadableReadings = 0
            consecutiveHotReadings++
            return if (consecutiveHotReadings >= hotLimit) {
                ThermalSafetyDecision.TRIP_HOT
            } else {
                ThermalSafetyDecision.NONE
            }
        }

        consecutiveHotReadings = 0
        val batValid = GameDetectorService.isThermalReadingValid(batTempC)
        val socValid = GameDetectorService.isThermalReadingValid(maxSocTempC)

        consecutiveBatUnreadable = if (batValid) 0 else consecutiveBatUnreadable + 1
        consecutiveSocUnreadable = if (socValid) 0 else consecutiveSocUnreadable + 1
        consecutiveBothUnreadable = if (!batValid && !socValid) consecutiveBothUnreadable + 1 else 0

        val effectiveUnreadable = if (requireSoc) {
            maxOf(consecutiveBatUnreadable, consecutiveSocUnreadable)
        } else {
            consecutiveBothUnreadable
        }
        consecutiveUnreadableReadings = effectiveUnreadable

        if (effectiveUnreadable >= unreadableLimit) {
            return ThermalSafetyDecision.TRIP_UNREADABLE
        }
        return ThermalSafetyDecision.NONE
    }
}

class GameDetectorService : Service() {

    private val kernelTuner = KernelTuner()
    private val sessionCoordinator = SessionTransitionCoordinator()
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var monitorJob: Job? = null
    private var exitJob: Job? = null
    private var manualGraceReprobeJob: Job? = null
    private var safetyNetJob: Job? = null
    private var guardReloadJob: Job? = null
    private var orientationSyncJob: Job? = null
    private var startupReconcileJob: Job? = null
    private var screenOffSuspendJob: Job? = null
    private var screenResumeJob: Job? = null
    private var startupReconcileScheduled = false
    private var displayManager: DisplayManager? = null
    private var isDisplayListenerRegistered = false
    private var instanceGen: Long = 0L

    @Volatile
    private var lastAppliedPanelOrientation: Int = -1

    @Volatile
    private var currentGame: String? = null

    @Volatile
    private var manualSessionPackage: String? = null

    @Volatile
    private var isScreenInteractive: Boolean = true

    @Volatile
    private var isTuningSuspendedForScreenOff: Boolean = false

    @Volatile
    private var pendingSessionRestore: Boolean = false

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
                    screenOffSuspendJob?.cancel()
                    screenOffSuspendJob = null
                    GyroBoostController.setScreenInteractive(applicationContext, true)
                    screenWakeSignal.trySend(Unit)
                    if (!isDeviceLocked()) {
                        resumeSessionAfterScreenOffIfNeeded()
                        if (currentGame != null) {
                            syncPanelOrientationDebounced(force = true)
                        }
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    isScreenInteractive = true
                    screenOffSuspendJob?.cancel()
                    screenOffSuspendJob = null
                    GyroBoostController.setScreenInteractive(applicationContext, true)
                    screenWakeSignal.trySend(Unit)
                    resumeSessionAfterScreenOffIfNeeded()
                    if (currentGame != null) {
                        syncPanelOrientationDebounced(force = true)
                    }
                }
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    screenResumeJob?.cancel()
                    screenResumeJob = null
                    GyroBoostController.setScreenInteractive(applicationContext, false)
                    scheduleScreenOffTuningSuspend()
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
        private const val MANUAL_LAUNCH_GRACE_MS = 3_000L
        private const val SCREEN_OFF_SUSPEND_DELAY_MS = 5_000L

        const val ACTION_START_MONITOR = "com.agate.gamebooster.action.START_MONITOR"
        const val ACTION_MANUAL_LAUNCH = "com.agate.gamebooster.action.MANUAL_LAUNCH"
        const val ACTION_STOP_MANUAL_LAUNCH = "com.agate.gamebooster.action.STOP_MANUAL_LAUNCH"
        const val ACTION_SIDEBAR_TUNING_APPLIED = "com.agate.gamebooster.action.SIDEBAR_TUNING_APPLIED"
        const val ACTION_RELOAD_THRESHOLDS = "com.agate.gamebooster.action.RELOAD_THRESHOLDS"
        const val EXTRA_PACKAGE = "extra_package"
        const val EXTRA_PERF_LEVEL = "extra_perf_level"
        const val EXTRA_BYPASS_CHARGING = "extra_bypass_charging"
        const val EXTRA_THERMAL_BYPASS = "extra_thermal_bypass"

        // Process-wide lifecycle coordination so a dying service's async teardown cannot wipe
        // a newly started session, guard daemon, or charging override.
        internal val sessionLifecycleMutex = Mutex()
        internal val sessionGeneration = AtomicLong(0L)
        private val serviceInstanceGeneration = AtomicLong(0L)
        internal val standaloneRestorePending = AtomicBoolean(false)
        internal val processCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var activeInstanceRef: WeakReference<GameDetectorService>? = null

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isThermalBypassTripped: Boolean = false
            internal set

        @Volatile
        var sessionThermalBypassApplied: Boolean = false
            internal set

        @Volatile
        var standaloneTuningActive: Boolean = false
            internal set

        @Volatile
        var pendingManualLaunchPackage: String? = null
            private set

        private val _activeGamePackageFlow = MutableStateFlow<String?>(null)
        val activeGamePackageFlow: StateFlow<String?> = _activeGamePackageFlow.asStateFlow()

        val activeGamePackage: String?
            get() = _activeGamePackageFlow.value

        private val reconcileCounter = AtomicLong(0L)
        private val _lastReconcileEvent = MutableStateFlow(0L)
        val lastReconcileEvent: StateFlow<Long> = _lastReconcileEvent.asStateFlow()

        internal fun notifyReconcileCompleted() {
            _lastReconcileEvent.value = reconcileCounter.incrementAndGet()
        }

        private val FOCUS_PKG_REGEX = Regex("""u\d+\s+([a-zA-Z0-9._]+)/""")
        private val INVISIBLE_WINDOW_MARKERS = arrayOf(
            "visible=false",
            "mVisibleRequested=false",
            "isVisible=false",
            "mViewVisibility=0x8",
            "mViewVisibility=0x4",
            "state=STOPPED",
            "state=DESTROYED",
            "finishing=true"
        )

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
            "com.android.inputmethod.latin"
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
            val lower = packageName.lowercase(Locale.ROOT)
            val segments = lower.split('.')
            return lower.startsWith("com.agate.gamebooster") ||
                IGNORED_PACKAGES.contains(packageName) ||
                lower.contains("inputmethod") ||
                lower.contains("keyboard") ||
                segments.contains("ime") ||
                segments.any { it == "login" || it == "auth" || it == "oauth" }
        }

        /**
         * Selects the newest non-ignored foreground package event at or after [lastEventTimestampMs]
         * and returns `(selectedPackage, nextCursorTimestampMs)`.
         *
         * Skipping ignored packages inside the loop prevents transient SystemUI/IME/self events
         * from masking an earlier launcher exit event, and advancing whenever `latestPkg != null`
         * eliminates exact-timestamp replay loops.
         */
        internal fun selectLatestForegroundEvent(
            events: Sequence<Pair<String, Long>>,
            lastEventTimestampMs: Long,
            isIgnored: (String) -> Boolean = ::isIgnoredTransitionPackageName
        ): Pair<String?, Long> {
            var latestPkg: String? = null
            var latestTs = lastEventTimestampMs
            for ((pkg, ts) in events) {
                if (pkg.isEmpty() || isIgnored(pkg)) continue
                if (ts >= latestTs) {
                    latestTs = ts
                    latestPkg = pkg
                }
            }
            val nextCursor = if (latestPkg != null) latestTs + 1L else lastEventTimestampMs
            return latestPkg to nextCursor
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

        /**
         * Parses filtered output from `dumpsys window visible-apps` and `dumpsys activity activities`
         * to determine whether [packageName] currently has a visible or resumed activity/window
         * (unlike bare `pidof`, which falsely matches cached background or push processes).
         */
        internal fun isPackageVisibleInActivityDump(dumpOutput: String, packageName: String): Boolean {
            val target = packageName.trim()
            if (target.isEmpty() || dumpOutput.isBlank()) return false
            for (rawLine in dumpOutput.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                if (INVISIBLE_WINDOW_MARKERS.any { line.contains(it, ignoreCase = true) }) {
                    continue
                }
                val isCandidateLine = line.contains("Window{") ||
                    line.contains("ActivityRecord{") ||
                    line.contains("mResumedActivity") ||
                    line.contains("topResumedActivity") ||
                    line.contains("ResumedActivity")
                if (!isCandidateLine) continue
                val match = FOCUS_PKG_REGEX.find(line) ?: continue
                if (match.groupValues.getOrNull(1) == target) {
                    return true
                }
            }
            return false
        }

        internal fun isPackageVisibleOrResumedTaskViaRoot(packageName: String): Boolean {
            val trimmed = packageName.trim()
            if (trimmed.isEmpty() || !RootManager.isRootGranted()) return false
            val dump = RootManager.executeAndGetOutput(
                "(dumpsys window visible-apps 2>/dev/null | grep -E 'Window\\{|ActivityRecord\\{'; " +
                    "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity')"
            ).joinToString("\n")
            return isPackageVisibleInActivityDump(dump, trimmed)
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
            sessionGeneration.incrementAndGet()
            val intent = Intent(context, GameDetectorService::class.java).apply {
                action = ACTION_MANUAL_LAUNCH
                putExtra(EXTRA_PACKAGE, packageName)
            }
            startForegroundCompat(context, intent)
        }

        /**
         * Rolls back a pre-applied manual launch session if launching the target Activity failed.
         */
        fun stopManualLaunchIfActive(context: Context, packageName: String) {
            val trimmed = packageName.trim()
            if (trimmed.isEmpty()) return
            val appCtx = context.applicationContext
            val wasPending = (pendingManualLaunchPackage == trimmed)
            if (wasPending) {
                pendingManualLaunchPackage = null
            }
            val active = activeInstanceRef?.get()
            if (active != null && isRunning) {
                val intent = Intent(appCtx, GameDetectorService::class.java).apply {
                    action = ACTION_STOP_MANUAL_LAUNCH
                    putExtra(EXTRA_PACKAGE, trimmed)
                }
                startForegroundCompat(appCtx, intent)
                return
            }
            if (wasPending || activeGamePackage == trimmed || GameConfigManager.getActiveSessionPackage(appCtx) == trimmed) {
                val rollbackGen = sessionGeneration.incrementAndGet()
                processCleanupScope.launch {
                    sessionLifecycleMutex.withLock {
                        if (sessionGeneration.get() != rollbackGen) return@withLock
                        if (activeGamePackage != null && activeGamePackage != trimmed) return@withLock
                        if (pendingManualLaunchPackage != null) return@withLock
                        GameConfigManager.clearActiveSession(appCtx)
                        KernelTuner().restoreDefaultMode(appCtx)
                    }
                }
            }
        }

        /**
         * Re-arms the thermal safety net and restarts `guard-daemon` after sidebar tuning is
         * applied — both during an active game session and for standalone Global HUD mode
         * (`activeGamePackage == null`).
         */
        fun notifySidebarTuningApplied(
            context: Context,
            perfLevel: String,
            bypassCharging: Boolean,
            thermalBypass: Boolean
        ) {
            val appCtx = context.applicationContext
            val normalized = GameConfigManager.normalizePerfLevel(perfLevel)
            val isBatterySaver = (normalized == "powersave")
            val effectiveThermalBypass = thermalBypass && !isBatterySaver

            isThermalBypassTripped = false
            sessionThermalBypassApplied = effectiveThermalBypass
            if (activeGamePackage == null && pendingManualLaunchPackage == null) {
                standaloneTuningActive = true
                sessionGeneration.incrementAndGet()
            }

            val intent = Intent(appCtx, GameDetectorService::class.java).apply {
                action = ACTION_SIDEBAR_TUNING_APPLIED
                putExtra(EXTRA_PERF_LEVEL, normalized)
                putExtra(EXTRA_BYPASS_CHARGING, bypassCharging)
                putExtra(EXTRA_THERMAL_BYPASS, thermalBypass)
            }
            val started = startForegroundCompat(appCtx, intent)
            if (!started && !isRunning) {
                // Fallback: ensure native guard daemon still protects the device if FGS launch was blocked.
                val myPid = Process.myPid()
                processCleanupScope.launch {
                    try {
                        DetachedGuardManager.startGuard(
                            appPid = myPid,
                            batteryFloor = GameConfigManager.getBatteryProtectionFloor(appCtx),
                            batTempLimit = GameConfigManager.getThermalThresholdBattery(appCtx),
                            socTempLimit = GameConfigManager.getThermalThresholdSoc(appCtx),
                            context = appCtx,
                            gamePackage = activeGamePackage,
                            appDeathGraceSecs = 90
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "Fallback DetachedGuardManager start failed: ${e.message}")
                    }
                }
            }
        }

        /**
         * Reloads the running `guard-daemon` with updated battery floor / thermal cutoffs.
         */
        fun notifyThresholdsUpdated(context: Context) {
            if (!isRunning) return
            if (activeGamePackage == null && !standaloneTuningActive) return
            val active = activeInstanceRef?.get()
            if (active != null) {
                active.reloadGuardDaemonAsync()
                return
            }
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, GameDetectorService::class.java).apply {
                action = ACTION_RELOAD_THRESHOLDS
            }
            startForegroundCompat(appCtx, intent)
        }

        internal fun notifyStandaloneOverlayStopped() {
            standaloneTuningActive = false
            if (activeGamePackage == null && pendingManualLaunchPackage == null) {
                sessionThermalBypassApplied = false
                isThermalBypassTripped = false
            }
            activeInstanceRef?.get()?.onStandaloneOverlayStopped()
        }

        private fun startForegroundCompat(context: Context, intent: Intent): Boolean {
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start GameDetectorService: ${e.message}")
                false
            }
        }

        private fun resolveSpecialUseFgsType(): Int {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeInstanceRef = WeakReference(this)
        instanceGen = serviceInstanceGeneration.incrementAndGet()
        createNotificationChannels()
        ServiceCompat.startForeground(
            this,
            NOTIF_MONITOR_ID,
            createMonitorNotification(),
            resolveSpecialUseFgsType()
        )

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        isScreenInteractive = pm?.isInteractive ?: true
        GyroBoostController.setScreenInteractive(applicationContext, isScreenInteractive)
        lastEventTimestampMs = System.currentTimeMillis()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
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
                val pkg = intent.getStringExtra(EXTRA_PACKAGE)?.trim()
                if (!pkg.isNullOrEmpty()) {
                    startupReconcileJob?.cancel()
                    startupReconcileJob = null
                    standaloneTuningActive = false
                    manualSessionPackage = pkg
                    exitJob?.cancel()
                    exitJob = null
                    sessionGeneration.incrementAndGet()
                    serviceScope.launch {
                        attachPreTunedSession(pkg)
                    }
                }
                startMonitorLoop(null)
            }
            ACTION_STOP_MANUAL_LAUNCH -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE)?.trim()
                if (!pkg.isNullOrEmpty() &&
                    (currentGame == pkg || manualSessionPackage == pkg || pendingManualLaunchPackage == pkg)
                ) {
                    if (pendingManualLaunchPackage == pkg) {
                        pendingManualLaunchPackage = null
                    }
                    exitJob?.cancel()
                    exitJob = null
                    manualGraceReprobeJob?.cancel()
                    manualGraceReprobeJob = null
                    serviceScope.launch {
                        stopGameSession(expectedPackage = currentGame)
                    }
                }
            }
            ACTION_SIDEBAR_TUNING_APPLIED -> {
                if (currentGame == null && manualSessionPackage == null && !FloatingOverlayService.isRunning) {
                    standaloneTuningActive = false
                    sessionThermalBypassApplied = false
                    isThermalBypassTripped = false
                    stopSelfIfIdleAndMonitoringDisabled()
                    return START_STICKY
                }
                val perfLevel = GameConfigManager.normalizePerfLevel(intent.getStringExtra(EXTRA_PERF_LEVEL))
                val thermalBypass = intent.getBooleanExtra(EXTRA_THERMAL_BYPASS, true)
                val isBatterySaver = (perfLevel == "powersave")
                isThermalBypassTripped = false
                sessionThermalBypassApplied = thermalBypass && !isBatterySaver
                thermalSafetyTracker.reset()
                if (currentGame == null && manualSessionPackage == null) {
                    startupReconcileJob?.cancel()
                    startupReconcileJob = null
                    standaloneTuningActive = true
                }
                startSafetyNetWatchdog()
                if (shouldKeepAutoMonitorRunning(applicationContext) || currentGame != null) {
                    startMonitorLoop(null)
                }
            }
            ACTION_RELOAD_THRESHOLDS -> {
                if (currentGame != null || standaloneTuningActive) {
                    reloadGuardDaemonAsync()
                }
            }
            ACTION_START_MONITOR, null -> {
                val isNullRestart = (intent == null)
                if (currentGame == null &&
                    manualSessionPackage == null &&
                    pendingManualLaunchPackage == null &&
                    !standaloneTuningActive
                ) {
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
                            if (isNullRestart || !shouldKeepAutoMonitorRunning(applicationContext)) {
                                withContext(Dispatchers.Main) {
                                    stopSelfIfIdleAndMonitoringDisabled()
                                }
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

    private fun shouldKeepAutoMonitorRunning(context: Context): Boolean {
        return GameConfigManager.isAutoDetectEnabled(context) &&
            GameConfigManager.getEnabledPackages(context).isNotEmpty()
    }

    private fun stopSelfIfIdleAndMonitoringDisabled() {
        if (currentGame == null &&
            manualSessionPackage == null &&
            pendingManualLaunchPackage == null &&
            !standaloneTuningActive &&
            !shouldKeepAutoMonitorRunning(applicationContext)
        ) {
            Log.i(TAG, "No active session and auto-detection disabled; stopping GameDetectorService")
            stopSelf()
        }
    }

    private fun onStandaloneOverlayStopped() {
        serviceScope.launch(Dispatchers.Main) {
            if (currentGame == null && manualSessionPackage == null) {
                safetyNetJob?.cancel()
                safetyNetJob = null
                stopSelfIfIdleAndMonitoringDisabled()
            }
        }
    }

    private fun reloadGuardDaemonAsync() {
        val appCtx = applicationContext
        val myPid = Process.myPid()
        guardReloadJob?.cancel()
        guardReloadJob = serviceScope.launch(Dispatchers.IO) {
            try {
                if (currentGame == null && !standaloneTuningActive) return@launch
                val ok = DetachedGuardManager.startGuard(
                    appPid = myPid,
                    batteryFloor = GameConfigManager.getBatteryProtectionFloor(appCtx),
                    batTempLimit = GameConfigManager.getThermalThresholdBattery(appCtx),
                    socTempLimit = GameConfigManager.getThermalThresholdSoc(appCtx),
                    context = appCtx,
                    gamePackage = currentGame ?: manualSessionPackage,
                    appDeathGraceSecs = 90
                )
                Log.i(TAG, "Reloaded guard-daemon with updated thresholds (alive=$ok)")
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Failed reloading guard-daemon thresholds: ${e.message}")
            }
        }
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val monitorChannel = NotificationChannel(
            CHANNEL_MONITOR,
            "Game Session Monitor",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Monitors active game launches for tuning and thermal protection"
            setShowBadge(false)
            setSound(null, null)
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

    private fun createMonitorNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_MONITOR)
            .setContentTitle("Game Space Monitor")
            .setContentText("Ready for automatic game boost & hardware protection")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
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
            if (currentGame == null &&
                manualSessionPackage == null &&
                pendingManualLaunchPackage == null &&
                !standaloneTuningActive &&
                !shouldKeepAutoMonitorRunning(applicationContext)
            ) {
                withContext(Dispatchers.Main) {
                    stopSelfIfIdleAndMonitoringDisabled()
                }
                return@launch
            }
            if (currentGame == null && manualSessionPackage == null && shouldKeepAutoMonitorRunning(applicationContext)) {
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
                        if (!isScreenInteractive || isDeviceLocked()) {
                            continue
                        }
                        lastEventTimestampMs = System.currentTimeMillis() - 2_000L
                        val wakePkg = detectCurrentForegroundPackage(usageStatsManager)
                        if (!wakePkg.isNullOrEmpty()) {
                            withContext(Dispatchers.Main) {
                                handleForegroundTransition(wakePkg)
                            }
                        }
                        continue
                    }

                    if (isDeviceLocked()) {
                        delay(POLL_INTERVAL_MS)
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
            val foregroundEvents = sequence {
                while (events.hasNextEvent()) {
                    events.getNextEvent(event)
                    if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                        val pkg = event.packageName
                        if (!pkg.isNullOrEmpty()) {
                            yield(pkg to event.timeStamp)
                        }
                    }
                }
            }
            val (latestPkg, nextCursor) = selectLatestForegroundEvent(
                events = foregroundEvents,
                lastEventTimestampMs = lastEventTimestampMs,
                isIgnored = ::isIgnoredTransitionPackage
            )
            lastEventTimestampMs = nextCursor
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

            stats
                .asSequence()
                .filter { it.lastTimeUsed >= now - lookbackMs }
                .filter { !it.packageName.isNullOrEmpty() && !isIgnoredTransitionPackage(it.packageName) }
                .maxByOrNull { it.lastTimeUsed }
                ?.packageName
        } catch (_: Exception) {
            null
        }
    }

    private fun isDeviceLocked(): Boolean {
        return try {
            val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked == true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun recoverOrReconcileStartup() {
        val appCtx = applicationContext
        val hasRoot = RootManager.ensureRootGranted()
        if (hasRoot) {
            UsageMonitorHelper.ensurePermissionsAndCleanLegacy(context = appCtx)
        }

        if (currentGame != null ||
            manualSessionPackage != null ||
            pendingManualLaunchPackage != null ||
            standaloneTuningActive
        ) {
            return
        }

        val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        val persistedPkg = GameConfigManager.getActiveSessionPackage(appCtx)
        val wasManual = GameConfigManager.wasActiveSessionManual(appCtx)
        val screenUnlockedAndInteractive = isScreenInteractive && !isDeviceLocked()
        val (rootFg, isSelfFocused) = if (hasRoot && screenUnlockedAndInteractive) {
            getForegroundWindowStateViaRoot()
        } else {
            null to false
        }
        val detectedFg = when {
            !screenUnlockedAndInteractive -> null
            !rootFg.isNullOrEmpty() -> rootFg
            isSelfFocused -> null
            else -> queryRecentForegroundViaUsageStats(usageStatsManager, lookbackMs = 120_000L)
        }

        val recoveryPkg: String? = when {
            !detectedFg.isNullOrEmpty() &&
                (GameConfigManager.isGameEnabled(appCtx, detectedFg) ||
                    (wasManual && detectedFg == persistedPkg)) -> detectedFg
            detectedFg.isNullOrEmpty() &&
                screenUnlockedAndInteractive &&
                !isSelfFocused &&
                !persistedPkg.isNullOrEmpty() &&
                hasRoot &&
                isPackageVisibleOrResumedTaskViaRoot(persistedPkg) &&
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
            pendingManualLaunchPackage == null &&
            !standaloneTuningActive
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

    private fun scheduleScreenOffTuningSuspend() {
        if (currentGame == null && !standaloneTuningActive) return
        val appCtx = applicationContext
        screenOffSuspendJob?.cancel()
        screenOffSuspendJob = serviceScope.launch {
            delay(SCREEN_OFF_SUSPEND_DELAY_MS)
            if (isScreenInteractive) return@launch
            val activePkg = currentGame
            val wasStandaloneOnly = (activePkg == null && standaloneTuningActive)
            if (activePkg == null && !wasStandaloneOnly) return@launch

            val suspendGen = sessionGeneration.get()
            var suspendedOk = false
            withContext(Dispatchers.IO + NonCancellable) {
                sessionLifecycleMutex.withLock {
                    if (isScreenInteractive || sessionGeneration.get() != suspendGen) return@withLock
                    if (currentGame == null && !standaloneTuningActive) return@withLock
                    val restored = kernelTuner.restoreDefaultMode(appCtx)
                    if (restored) {
                        suspendedOk = true
                        if (currentGame != null) {
                            isTuningSuspendedForScreenOff = true
                        } else if (standaloneTuningActive) {
                            standaloneTuningActive = false
                            sessionThermalBypassApplied = false
                            isThermalBypassTripped = false
                            FloatingOverlayService.clearStandaloneTuningFlag()
                        }
                        Log.i(TAG, "Suspended active kernel tuning and watchdog polls while screen is off")
                    } else {
                        Log.w(TAG, "Screen-off stock restore failed; keeping watchdog active to protect device")
                    }
                }
                if (suspendedOk) {
                    withContext(Dispatchers.Main) {
                        if (!isRunning) return@withContext
                        if (isScreenInteractive && !isDeviceLocked() && currentGame != null && isTuningSuspendedForScreenOff) {
                            resumeSessionAfterScreenOffIfNeeded()
                        } else {
                            safetyNetJob?.cancel()
                            safetyNetJob = null
                            guardReloadJob?.cancel()
                            guardReloadJob = null
                            if (wasStandaloneOnly && !standaloneTuningActive) {
                                stopSelfIfIdleAndMonitoringDisabled()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resumeSessionAfterScreenOffIfNeeded() {
        if (!isTuningSuspendedForScreenOff) return
        val activePkg = currentGame
        if (activePkg == null) {
            isTuningSuspendedForScreenOff = false
            return
        }
        if (!isScreenInteractive || isDeviceLocked()) return
        val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        screenResumeJob?.cancel()
        screenResumeJob = serviceScope.launch {
            if (!isScreenInteractive || isDeviceLocked()) return@launch
            val stillInGame = withContext(Dispatchers.IO) {
                val fg = detectCurrentForegroundPackage(usageStatsManager)
                fg == activePkg || (fg == null && isPackageVisibleOrResumedTaskViaRoot(activePkg))
            }
            if (!isScreenInteractive || isDeviceLocked()) return@launch
            if (currentGame != activePkg) {
                isTuningSuspendedForScreenOff = false
                return@launch
            }
            isTuningSuspendedForScreenOff = false
            if (stillInGame) {
                Log.i(TAG, "Resuming game tuning after screen unlock: $activePkg")
                startGameSession(activePkg)
            } else {
                Log.i(TAG, "Game $activePkg no longer active after screen unlock; closing session")
                stopGameSession(expectedPackage = activePkg)
            }
        }
    }

    private fun isIgnoredTransitionPackage(packageName: String): Boolean {
        return isIgnoredTransitionPackageName(packageName)
    }

    private fun scheduleManualGraceReprobe() {
        val remainingMs = manualLaunchGraceUntilUptimeMs - SystemClock.uptimeMillis()
        if (remainingMs <= 0L) return
        if (manualGraceReprobeJob?.isActive == true) return
        val usageStatsManager = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
        manualGraceReprobeJob = serviceScope.launch {
            val selfJob = currentCoroutineContext()[Job]
            try {
                delay(remainingMs + 150L)
                val active = currentGame ?: return@launch
                if (!isScreenInteractive) return@launch
                val probedPkg = withContext(Dispatchers.IO) {
                    detectCurrentForegroundPackage(usageStatsManager)
                }
                if (!probedPkg.isNullOrEmpty() && probedPkg != active) {
                    handleForegroundTransition(probedPkg)
                } else if (probedPkg == null && RootManager.isRootGranted()) {
                    val stillVisible = withContext(Dispatchers.IO) {
                        isPackageVisibleOrResumedTaskViaRoot(active)
                    }
                    if (!stillVisible && currentGame == active) {
                        Log.i(TAG, "Manual launch grace expired and $active is not visible; stopping session")
                        stopGameSession(expectedPackage = active)
                    }
                }
            } finally {
                if (manualGraceReprobeJob === selfJob) {
                    manualGraceReprobeJob = null
                }
            }
        }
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
                scheduleManualGraceReprobe()
                return
            }
            val active = currentGame
            if (active != null && exitJob == null) {
                val departingGame = active
                Log.i(TAG, "Potential exit detected to $packageName. Starting 2.5s grace period for $departingGame")
                exitJob = serviceScope.launch {
                    val selfJob = currentCoroutineContext()[Job]
                    try {
                        while (isActive && currentGame == departingGame) {
                            delay(EXIT_GRACE_MS)
                            if (currentGame != departingGame) break
                            if (!isScreenInteractive || isDeviceLocked()) {
                                break
                            }
                            val (focusedPkg, stillVisibleBehindFloating) = withContext(Dispatchers.IO) {
                                val fg = if (RootManager.isRootGranted()) getForegroundWindowStateViaRoot().first else null
                                if (fg == departingGame) {
                                    fg to true
                                } else {
                                    fg to isPackageVisibleOrResumedTaskViaRoot(departingGame)
                                }
                            }
                            if (focusedPkg == departingGame) {
                                Log.d(TAG, "$departingGame regained foreground focus; cancelling exit grace loop")
                                break
                            }
                            if (stillVisibleBehindFloating) {
                                Log.d(TAG, "Keeping $departingGame active: still visible behind $packageName (freeform/multi-window)")
                                continue
                            }
                            Log.i(TAG, "Confirmed exit from game session: $departingGame (active: $packageName)")
                            stopGameSession(expectedPackage = departingGame)
                            break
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
            val appCtx = applicationContext
            screenOffSuspendJob?.cancel()
            screenOffSuspendJob = null
            screenResumeJob?.cancel()
            screenResumeJob = null
            isTuningSuspendedForScreenOff = false
            sessionGeneration.incrementAndGet()
            standaloneTuningActive = false
            lastEventTimestampMs = System.currentTimeMillis()
            manualLaunchGraceUntilUptimeMs = SystemClock.uptimeMillis() + MANUAL_LAUNCH_GRACE_MS
            currentGame = packageName
            _activeGamePackageFlow.value = packageName
            pendingManualLaunchPackage = null
            lastAppliedPanelOrientation = PanelTouchController.resolvePanelOrientation(appCtx)
            startOrientationSync()
            syncPanelOrientationDebounced(force = true, delayMs = 350L)
            withContext(Dispatchers.IO) {
                sessionLifecycleMutex.withLock {
                    if (currentGame != packageName || sessionCoordinator.desiredPackage != packageName) {
                        return@withLock
                    }
                    val perfLevel = GameConfigManager.getGamePerfLevel(appCtx, packageName)
                    val thermalBypass = GameConfigManager.isThermalBypassEnabled(appCtx)
                    sessionThermalBypassApplied = thermalBypass && perfLevel != "powersave"
                    isThermalBypassTripped = false
                    GameConfigManager.setActiveSession(appCtx, packageName, isManual = true)
                }
            }
            if (sessionCoordinator.desiredPackage != packageName) return@runStart
            Log.i(TAG, "Manual game launch session registered: $packageName")
            scheduleManualGraceReprobe()
            startSafetyNetWatchdog()
            startOverlayIfEnabled(packageName)
        }
    }

    private suspend fun startGameSession(packageName: String) {
        sessionCoordinator.runStart(packageName) {
            screenOffSuspendJob?.cancel()
            screenOffSuspendJob = null
            screenResumeJob?.cancel()
            screenResumeJob = null
            isTuningSuspendedForScreenOff = false
            sessionGeneration.incrementAndGet()
            standaloneTuningActive = false
            currentGame = packageName
            _activeGamePackageFlow.value = packageName
            pendingManualLaunchPackage = null
            Log.i(TAG, "Game session started: $packageName")

            val appCtx = applicationContext
            withContext(Dispatchers.IO) {
                sessionLifecycleMutex.withLock {
                    if (currentGame != packageName || sessionCoordinator.desiredPackage != packageName) {
                        return@withLock
                    }
                    val assignedTouchProfile = GameConfigManager.getCustomTouchProfile(appCtx, packageName)
                    val bypass = GameConfigManager.isAppBypassCharging(appCtx, packageName)
                    val isGyroLock = GameConfigManager.isAppGyroLockEnabled(appCtx, packageName)
                    val perfLevel = GameConfigManager.getGamePerfLevel(appCtx, packageName)
                    val isCpuLock = (perfLevel == "extreme")
                    val refreshRate = GameConfigManager.getGameRefreshRate(appCtx, packageName)
                    val thermalBypass = GameConfigManager.isThermalBypassEnabled(appCtx)
                    val fpsgoBypass = GameConfigManager.isAppFpsgoDisabled(appCtx, packageName)
                    lastAppliedPanelOrientation = PanelTouchController.resolvePanelOrientation(appCtx)

                    sessionThermalBypassApplied = thermalBypass && perfLevel != "powersave"
                    isThermalBypassTripped = false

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
            }

            if (currentGame != packageName || sessionCoordinator.desiredPackage != packageName) return@runStart

            startOrientationSync()
            syncPanelOrientationDebounced(force = false, delayMs = 450L)
            startSafetyNetWatchdog()
            startOverlayIfEnabled(packageName)
        }
    }

    private fun startOverlayIfEnabled(packageName: String) {
        if (!GameConfigManager.isAppOverlayEnabled(applicationContext, packageName)) {
            stopOverlayServiceSafely()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission unavailable; skipping FloatingOverlayService launch")
            stopOverlayServiceSafely()
            return
        }
        try {
            val overlayIntent = Intent(this, FloatingOverlayService::class.java).apply {
                putExtra(FloatingOverlayService.EXTRA_GAME_PACKAGE, packageName)
            }
            startForegroundService(overlayIntent)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start FloatingOverlayService: ${e.message}")
        }
    }

    private suspend fun stopGameSession(expectedPackage: String? = null) {
        sessionCoordinator.runStop(expectedPackage) {
            stopOrientationSync()
            screenOffSuspendJob?.cancel()
            screenOffSuspendJob = null
            screenResumeJob?.cancel()
            screenResumeJob = null
            isTuningSuspendedForScreenOff = false
            manualGraceReprobeJob?.cancel()
            manualGraceReprobeJob = null
            safetyNetJob?.cancel()
            safetyNetJob = null
            guardReloadJob?.cancel()
            guardReloadJob = null

            // Mark restore pending BEFORE clearing session fields so a concurrent onDestroy()
            // never treats the session as already clean and stops guard-daemon early.
            pendingSessionRestore = true
            currentGame = null
            _activeGamePackageFlow.value = null
            pendingManualLaunchPackage = null
            standaloneTuningActive = false
            sessionThermalBypassApplied = false
            isThermalBypassTripped = false
            val wasManualOnly = (manualSessionPackage != null) && !shouldKeepAutoMonitorRunning(applicationContext)
            manualSessionPackage = null

            stopOverlayServiceSafely()

            val appCtx = applicationContext
            val stopGen = sessionGeneration.incrementAndGet()
            withContext(Dispatchers.IO + NonCancellable) {
                sessionLifecycleMutex.withLock {
                    try {
                        if (sessionGeneration.get() != stopGen) return@withLock
                        SidebarToolsController.restoreSessionToolOverrides()
                        GameConfigManager.clearActiveSession(appCtx)
                        kernelTuner.restoreDefaultMode(appCtx)
                    } finally {
                        pendingSessionRestore = false
                    }
                }
            }

            if (wasManualOnly || !shouldKeepAutoMonitorRunning(appCtx)) {
                stopSelfIfIdleAndMonitoringDisabled()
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

    private fun revertBypassTuningForSafety(appCtx: Context, restoreCharging: Boolean): Boolean {
        val thermalOk = kernelTuner.thermal.restoreThermalDefaults(appCtx)
        val cpuOk = kernelTuner.cpuPpm.restoreDefaultGovernor(appCtx)
        val fpsgoOk = RustEngineBridge.execCliArgs("fpsgo", "restore", context = appCtx)
        val chargeOk = if (restoreCharging) kernelTuner.power.restoreNormalCharging() else true
        val allOk = thermalOk && cpuOk && fpsgoOk && chargeOk
        if (allOk) {
            isThermalBypassTripped = true
        } else {
            Log.e(
                TAG,
                "Emergency thermal restore incomplete (thermal=$thermalOk, cpu=$cpuOk, fpsgo=$fpsgoOk, charge=$chargeOk); will retry on next tick"
            )
        }
        return allOk
    }

    private fun startSafetyNetWatchdog() {
        safetyNetJob?.cancel()
        isThermalBypassTripped = false
        thermalSafetyTracker.reset()

        val appCtx = applicationContext
        val myPid = Process.myPid()

        safetyNetJob = serviceScope.launch(Dispatchers.IO) {
            var restoreFailureNotified = false
            try {
                val initFloor = GameConfigManager.getBatteryProtectionFloor(appCtx)
                val initBatThresh = GameConfigManager.getThermalThresholdBattery(appCtx)
                val initSocThresh = GameConfigManager.getThermalThresholdSoc(appCtx)
                val guardedPkg = currentGame ?: manualSessionPackage
                val started = DetachedGuardManager.startGuard(
                    appPid = myPid,
                    batteryFloor = initFloor,
                    batTempLimit = initBatThresh,
                    socTempLimit = initSocThresh,
                    context = appCtx,
                    gamePackage = guardedPkg,
                    appDeathGraceSecs = 90
                )
                if (!started) {
                    Log.w(TAG, "DetachedGuardManager failed to verify guard-daemon liveness")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "DetachedGuardManager start warning: ${e.message}")
            }

            while (isActive && (currentGame != null || standaloneTuningActive)) {
                try {
                    val batteryFloor = GameConfigManager.getBatteryProtectionFloor(appCtx)
                    val batThreshC = GameConfigManager.getThermalThresholdBattery(appCtx) / 10.0f
                    val socThreshC = GameConfigManager.getThermalThresholdSoc(appCtx) / 1000.0f
                    val checkThermal = !isThermalBypassTripped && sessionThermalBypassApplied

                    DetachedGuardManager.updateHeartbeat(appCtx)

                    var batTempC = -1.0f
                    var maxSocTempC = -1.0f
                    var jniBatteryValid = false
                    var jniSocValid = !checkThermal

                    if (GameSpaceNative.canUseDirectJni()) {
                        val batPctJni = GameSpaceNative.nativeReadBatteryCapacity()
                        batTempC = GameSpaceNative.nativeReadBatteryTemp()
                        jniBatteryValid = batPctJni in 0..100 && isThermalReadingValid(batTempC)
                        if (checkThermal) {
                            maxSocTempC = GameSpaceNative.nativeReadMaxSocTemp()
                            jniSocValid = isThermalReadingValid(maxSocTempC)
                        }
                        if (jniBatteryValid && jniSocValid) {
                            GameSpaceNative.recordDirectJniSuccess()
                        } else {
                            GameSpaceNative.recordDirectJniFailure()
                        }
                    }

                    // Perform at most ONE `status --json` root call per 8s tick when JNI is unavailable.
                    val sharedStatus: JSONObject? = if (!jniBatteryValid || !jniSocValid) {
                        RustEngineBridge.execStatusJson(appCtx)
                    } else {
                        null
                    }

                    kernelTuner.power.checkAndEnforceFloor(
                        floor = batteryFloor,
                        maxBatteryTempC = batThreshC,
                        prefetchedStatus = sharedStatus,
                        hasPrefetchedStatus = !jniBatteryValid
                    )

                    if (checkThermal) {
                        if (sharedStatus != null) {
                            if (!isThermalReadingValid(batTempC)) {
                                batTempC = sharedStatus.optDouble("batTempC", -1.0).toFloat()
                            }
                            if (!isThermalReadingValid(maxSocTempC)) {
                                maxSocTempC = sharedStatus.optDouble("socTempC", -1.0).toFloat()
                            }
                        }

                        val isBatHot = isThermalThresholdExceeded(batTempC, batThreshC)
                        val safeBatLog = (if (batTempC.isFinite()) batTempC else 0.0f).coerceAtLeast(0.0f)
                        val safeSocLog = (if (maxSocTempC.isFinite()) maxSocTempC else 0.0f).coerceAtLeast(0.0f)

                        when (thermalSafetyTracker.recordReading(batTempC, maxSocTempC, batThreshC, socThreshC, requireSoc = true)) {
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
                                val restoredOk = revertBypassTuningForSafety(appCtx, restoreCharging = isBatHot)
                                val peakC = maxOf(safeBatLog, safeSocLog).toInt()
                                if (restoredOk) {
                                    restoreFailureNotified = false
                                    withContext(Dispatchers.Main) {
                                        showThermalSafetyNotification(peakC, restored = true)
                                    }
                                } else if (!restoreFailureNotified) {
                                    restoreFailureNotified = true
                                    withContext(Dispatchers.Main) {
                                        showThermalSafetyNotification(peakC, restored = false)
                                    }
                                }
                            }
                            ThermalSafetyDecision.TRIP_UNREADABLE -> {
                                Log.w(
                                    TAG,
                                    "Thermal Safety Net TRIPPED (fail-closed): batBlind=${thermalSafetyTracker.consecutiveBatUnreadable}, socBlind=${thermalSafetyTracker.consecutiveSocUnreadable}; restoring stock limits."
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

    private fun showThermalSafetyNotification(tempC: Int, restored: Boolean) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val title = if (restored) "Thermal Protection Active" else "Thermal Warning — Retrying Restore"
        val text = if (restored) {
            "Device reached $tempC°C. Thermal limits restored to safeguard hardware."
        } else {
            "Device reached $tempC°C. Failed to restore all thermal limits; retrying automatically."
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_SAFETY)
            .setContentTitle(title)
            .setContentText(text)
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
        if (activeInstanceRef?.get() === this) {
            activeInstanceRef = null
        }
        stopOrientationSync()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {}
        val hadActiveSession = currentGame != null ||
            manualSessionPackage != null ||
            pendingManualLaunchPackage != null ||
            standaloneTuningActive ||
            pendingSessionRestore
        val destroyGen = sessionGeneration.get()
        val destroyInstanceGen = instanceGen
        val appCtx = applicationContext
        sessionCoordinator.reset()
        currentGame = null
        manualSessionPackage = null
        _activeGamePackageFlow.value = null
        pendingManualLaunchPackage = null
        standaloneTuningActive = false
        sessionThermalBypassApplied = false
        isThermalBypassTripped = false
        isTuningSuspendedForScreenOff = false
        monitorJob?.cancel()
        exitJob?.cancel()
        manualGraceReprobeJob?.cancel()
        safetyNetJob?.cancel()
        guardReloadJob?.cancel()
        startupReconcileJob?.cancel()
        screenOffSuspendJob?.cancel()
        screenResumeJob?.cancel()
        screenWakeSignal.close()
        serviceScope.cancel()
        GyroBoostController.stopGameSession()
        stopOverlayServiceSafely()
        processCleanupScope.launch {
            try {
                sessionLifecycleMutex.withLock {
                    if (sessionGeneration.get() != destroyGen ||
                        serviceInstanceGeneration.get() != destroyInstanceGen ||
                        isRunning
                    ) {
                        Log.d(TAG, "Skipping stale GameDetectorService onDestroy cleanup (newer instance/session active)")
                        return@withLock
                    }
                    SidebarToolsController.restoreSessionToolOverrides()
                    GameConfigManager.clearActiveSession(appCtx)
                    if (hadActiveSession) {
                        try {
                            kernelTuner.restoreDefaultMode(appCtx)
                        } finally {
                            pendingSessionRestore = false
                        }
                    } else if (!standaloneRestorePending.get()) {
                        DetachedGuardManager.stopGuard()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "onDestroy restore warning: ${e.message}")
            }
        }
    }
}
