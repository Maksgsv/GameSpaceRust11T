package com.agate.gamebooster.service

import android.app.*
import android.app.usage.*
import android.content.*
import android.content.pm.*
import android.hardware.display.*
import android.os.*
import android.provider.*
import android.util.Log
import android.view.*
import androidx.core.app.*
import androidx.core.content.ContextCompat
import com.agate.gamebooster.kernel.*
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.nativecore.RustCore
import com.agate.gamebooster.root.*
import org.json.JSONArray
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.*

class GameDetectorService : Service(), DisplayManager.DisplayListener {
    private val kernelTuner = KernelTuner()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val transitionMutex = Mutex()
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    private var monitorJob: Job? = null; private var exitJob: Job? = null; private var safetyJob: Job? = null; private var orientJob: Job? = null; private var screenJob: Job? = null
    private var displayReg = false; private var receiverReg = false; private var reconciled = false; private var instGen = 0L
    @Volatile private var desiredPkg: String? = null; @Volatile private var lastRot = -1; @Volatile private var currentGame: String? = null; @Volatile private var manualPkg: String? = null
    @Volatile private var screenOn = true; @Volatile private var suspendedOff = false; @Volatile private var pendingRestore = false; @Volatile private var manualGraceUntilMs = 0L

    private val usageCursor = UsageEventCursor()

    internal class UsageEventCursor {
        @Volatile var nextMs = 0L

        fun select(events: Sequence<Pair<String, Long>>, peekFromMs: Long? = null): String? {
            // Exit and resume checks observe history. Only the monitor consumes transitions.
            if (peekFromMs != null) return selectLatestForegroundEvent(events, peekFromMs).first
            val (pkg, next) = selectLatestForegroundEvent(events, nextMs)
            if (pkg != null) nextMs = next
            return pkg
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    screenOn = true; screenJob?.cancel(); GyroBoostController.setScreenInteractive(applicationContext, true); wakeSignal.trySend(Unit); LiveLogger.i(TAG, "screen=ON action=${intent.action}")
                    if (intent.action == Intent.ACTION_USER_PRESENT || !isLocked()) { resumeAfterScreenOff(); if (currentGame != null) syncOrientation(true) }
                }
                Intent.ACTION_SCREEN_OFF -> { screenOn = false; screenJob?.cancel(); GyroBoostController.setScreenInteractive(applicationContext, false); wakeSignal.trySend(Unit); LiveLogger.i(TAG, "screen=OFF"); scheduleScreenOffSuspend() }
            }
        }
    }
        companion object {
        private const val TAG = "GameDetectorService"
        internal val sessionLifecycleMutex = Mutex(); internal val sessionGeneration = AtomicLong(0L); private val instCounter = AtomicLong(0L)
        internal val standaloneRestorePending = AtomicBoolean(false); internal val processCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var activeRef: WeakReference<GameDetectorService>? = null; private val reconcileCounter = AtomicLong(0L)
        @Volatile var isRunning: Boolean = false; private set; @Volatile var pendingManualLaunchPackage: String? = null; private set
        @Volatile var sessionThermalBypassApplied: Boolean = false; internal set; @Volatile var isThermalBypassTripped: Boolean = false; internal set
        @Volatile var standaloneTuningActive: Boolean = false; internal set
        private val _activeGamePackageFlow = MutableStateFlow<String?>(null); val activeGamePackageFlow: StateFlow<String?> = _activeGamePackageFlow.asStateFlow()
        val activeGamePackage: String? get() = _activeGamePackageFlow.value
        private val _lastReconcileEvent = MutableStateFlow(0L); val lastReconcileEvent: StateFlow<Long> = _lastReconcileEvent.asStateFlow()
        internal fun notifyReconcileCompleted() { _lastReconcileEvent.value = reconcileCounter.incrementAndGet() }

        internal fun isThermalReadingValid(tempC: Float): Boolean =
            RustCore.nativeDetectorIsThermalValid(tempC)
        internal fun isThermalThresholdExceeded(tempC: Float, thresholdC: Float): Boolean =
            RustCore.nativeDetectorIsThermalExceeded(tempC, thresholdC)
        internal fun computeUsageEventWindowStart(lastEventTimestampMs: Long, nowMs: Long): Long =
            RustCore.nativeDetectorComputeWindowStart(lastEventTimestampMs, nowMs)
        internal fun isIgnoredTransitionPackageName(packageName: String): Boolean =
            RustCore.nativeDetectorIsIgnoredPkg(packageName)
        internal fun selectLatestForegroundEvent(
            events: Sequence<Pair<String, Long>>,
            lastEventTimestampMs: Long,
            isIgnored: ((String) -> Boolean)? = null
        ): Pair<String?, Long> {
            val arr = JSONArray()
            for ((p, t) in events) {
                if (isIgnored?.invoke(p) == true) continue
                arr.put(JSONObject().put("packageName", p).put("timestampMs", t))
            }
            val obj = RustCore.parseJsonObjectOrNull(
                RustCore.nativeDetectorSelectLatestEventJson(arr.toString(), lastEventTimestampMs)
            ) ?: return null to lastEventTimestampMs
            val pkg = if (obj.isNull("packageName")) null else obj.optString("packageName", "").takeIf { it.isNotEmpty() }
            return pkg to obj.optLong("nextCursorMs", lastEventTimestampMs)
        }
        internal fun parseProcCheckResponse(lines: List<String>): Pair<Set<String>, String?>? {
            val obj = RustCore.parseJsonObjectOrNull(
                RustCore.nativeDetectorParseProcCheckJson(RustCore.stringListToJsonArray(lines))
            ) ?: return null
            val alive = buildSet {
                obj.optJSONArray("alive")?.let { a ->
                    for (i in 0 until a.length()) {
                        a.optString(i, "").trim().takeIf { it.isNotEmpty() && it != "null" }?.let(::add)
                    }
                }
            }
            val fg = if (obj.isNull("foreground")) null else obj.optString("foreground", "").trim().takeIf { it.isNotEmpty() && it != "null" }
            return alive to fg
        }
        fun isPackageVisibleOrResumedTaskViaRoot(packageName: String): Boolean {
            if (packageName.isBlank() || !RootManager.isRootGranted() || !RustCore.isLoaded) return false
            return RustCore.nativeDetectorIsPackageVisible(packageName)
        }
        fun startMonitoring(context: Context): Boolean =
            GameConfigManager.hasAutoTargets(context) && startFgs(context, Intent(context, GameDetectorService::class.java))

        fun onLibraryPruned() {
            val service = activeRef?.get() ?: return
            service.scope.launch {
                if (activeRef?.get() === service && isRunning) service.stopIfIdle()
            }
        }
        fun stopMonitoring(context: Context) { if (isRunning) runCatching { context.stopService(Intent(context, GameDetectorService::class.java)) } }
        fun markManualLaunchPending(packageName: String) { pendingManualLaunchPackage = packageName }
        fun clearManualLaunchPending(packageName: String) { if (pendingManualLaunchPackage == packageName) pendingManualLaunchPackage = null }
        fun notifyManualLaunch(context: Context, packageName: String): Boolean {
            pendingManualLaunchPackage = packageName
            sessionGeneration.incrementAndGet()
            val started = startFgs(context, Intent(context, GameDetectorService::class.java)
                .setAction("MANUAL").putExtra("pkg", packageName))
            if (!started) clearManualLaunchPending(packageName)
            return started
        }
        fun stopManualLaunchIfActive(context: Context, packageName: String) {
            val pkg = packageName.trim(); if (pkg.isEmpty()) return; val appCtx = context.applicationContext
            val wasPending = (pendingManualLaunchPackage == pkg).also { if (it) pendingManualLaunchPackage = null }
            activeRef?.get()?.takeIf { isRunning }?.let { s -> s.scope.launch { if (s.currentGame == pkg || s.manualPkg == pkg) { s.exitJob?.cancel(); s.exitJob = null; s.stopGameSession(s.currentGame) } }; return }
            if (wasPending || activeGamePackage == pkg || GameConfigManager.getActiveSessionPackage(appCtx) == pkg) { val gen = sessionGeneration.incrementAndGet(); processCleanupScope.launch { sessionLifecycleMutex.withLock { if (sessionGeneration.get() == gen && (activeGamePackage == null || activeGamePackage == pkg) && pendingManualLaunchPackage == null) { GameConfigManager.clearActiveSession(appCtx); KernelTuner().restoreDefaultMode(appCtx) } } } }
        }
        fun notifySidebarTuningApplied(context: Context, perfLevel: String, @Suppress("UNUSED_PARAMETER") bypassCharging: Boolean, thermalBypass: Boolean) {
            val appCtx = context.applicationContext; val norm = GameConfigManager.normalizePerfLevel(perfLevel)
            isThermalBypassTripped = false; sessionThermalBypassApplied = thermalBypass && norm != "powersave"
            if (activeGamePackage == null && pendingManualLaunchPackage == null) { standaloneTuningActive = true; sessionGeneration.incrementAndGet() }
            activeRef?.get()?.takeIf { isRunning }?.let { it.onSidebarTuning(norm, thermalBypass); return }
            if (!startFgs(appCtx, Intent(appCtx, GameDetectorService::class.java).setAction("TUNING").putExtra("perf", norm).putExtra("tb", thermalBypass)) && !isRunning) processCleanupScope.launch { launchGuard(appCtx, activeGamePackage) }
        }
        fun notifyThresholdsUpdated(@Suppress("UNUSED_PARAMETER") context: Context) { if (isRunning && (activeGamePackage != null || standaloneTuningActive)) activeRef?.get()?.let { s -> s.scope.launch(Dispatchers.IO) { launchGuard(s.applicationContext, s.currentGame ?: s.manualPkg) } } }
        internal fun notifyStandaloneOverlayStopped() { standaloneTuningActive = false; if (activeGamePackage == null && pendingManualLaunchPackage == null) { sessionThermalBypassApplied = false; isThermalBypassTripped = false }; activeRef?.get()?.let { s -> s.scope.launch { if (s.currentGame == null && s.manualPkg == null) { s.safetyJob?.cancel(); s.safetyJob = null; s.stopIfIdle() } } } }
        private fun launchGuard(ctx: Context, pkg: String?): Boolean = try {
            val prefs = GameConfigManager.globalPreferences(ctx)
            DetachedGuardManager.startGuard(Process.myPid(), prefs.batteryFloorPct,
                prefs.batteryCutoffDeciC, prefs.socCutoffMilliC, ctx, pkg, 90)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Guard startup failed", e)
            false
        }

        internal fun applyGuardedProfile(ctx: Context, tuner: KernelTuner, pkg: String): Boolean {
            val app = GameConfigManager.resolveGameProfile(ctx, pkg)
            if (!launchGuard(ctx, pkg)) return false
            return tuner.applyExtremeMode(
                enableCpuLock = app.isCpuLockEnabled,
                touchProfile = app.touchProfile,
                enableBypassCharging = app.isBypassEnabled,
                enableThermalBypass = GameConfigManager.isThermalBypassEnabled(ctx),
                enableFpsgoBypass = app.isFpsgoDisabled,
                enableGyroLock = app.isGyroLockEnabled,
                perfLevel = app.perfLevel,
                refreshRate = app.refreshRate,
                context = ctx,
                saturationBoost = app.saturationBoost
            )
        }

        internal fun shouldMonitor(hasTargets: Boolean, hasSession: Boolean): Boolean =
            hasTargets || hasSession

        private fun startFgs(ctx: Context, intent: Intent) = try {
            ctx.startForegroundService(intent) != null
        } catch (e: Exception) {
            Log.w(TAG, "FGS failed: ${e.message}")
            false
        }
    }
    override fun onCreate() {
        super.onCreate(); isRunning = true; activeRef = WeakReference(this); instGen = instCounter.incrementAndGet(); LiveLogger.i(TAG, "service onCreate")
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).apply { createNotificationChannel(NotificationChannel("agate_session_monitor", "Game Session Monitor", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false); setSound(null, null) }) }
        ServiceCompat.startForeground(this, 1002, buildNotif("agate_session_monitor", "Game Space Monitor", "Monitoring games & power floor", android.R.drawable.ic_media_play, true), if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        screenOn = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true; GyroBoostController.setScreenInteractive(applicationContext, screenOn); usageCursor.nextMs = System.currentTimeMillis()
        ContextCompat.registerReceiver(this, screenReceiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) }, ContextCompat.RECEIVER_NOT_EXPORTED); receiverReg = true
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "MANUAL" -> { intent.getStringExtra("pkg")?.trim()?.takeIf { it.isNotEmpty() }?.let { pkg -> reconciled = true; standaloneTuningActive = false; manualPkg = pkg; exitJob?.cancel(); exitJob = null; sessionGeneration.incrementAndGet(); scope.launch { activateSession(pkg, true) } }; startMonitorLoop() }
            "TUNING" -> onSidebarTuning(intent.getStringExtra("perf") ?: "extreme", intent.getBooleanExtra("tb", true))
            else -> startMonitorLoop()
        }
        return START_STICKY
    }
    override fun onBind(intent: Intent?): IBinder? = null; override fun onDisplayAdded(id: Int) {}; override fun onDisplayRemoved(id: Int) {}
    override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY && currentGame != null) syncOrientation() }
    private fun hasAutoTargets(ctx: Context) = GameConfigManager.hasAutoTargets(ctx)
    private fun isLocked() = runCatching { (getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager)?.isKeyguardLocked == true }.getOrDefault(false)
    private fun stopIfIdle() { if (currentGame == null && manualPkg == null && pendingManualLaunchPackage == null && !standaloneTuningActive && !hasAutoTargets(applicationContext)) stopSelf() }
    private fun buildNotif(ch: String, t: String, m: String, icon: Int, ongoing: Boolean = false) = NotificationCompat.Builder(this, ch).setContentTitle(t).setContentText(m).setSmallIcon(icon).setOngoing(ongoing).setSilent(ongoing).setAutoCancel(!ongoing).setPriority(if (ongoing) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH).build()
    private fun onSidebarTuning(perf: String, thermalBypass: Boolean) {
        if (currentGame == null && manualPkg == null && !FloatingOverlayService.isRunning) { standaloneTuningActive = false; sessionThermalBypassApplied = false; isThermalBypassTripped = false; stopIfIdle(); return }
        isThermalBypassTripped = false; sessionThermalBypassApplied = thermalBypass && GameConfigManager.normalizePerfLevel(perf) != "powersave"
        if (currentGame == null && manualPkg == null) { reconciled = true; standaloneTuningActive = true }
        startSafetyWatchdog(); if (hasAutoTargets(applicationContext) || currentGame != null) startMonitorLoop()
    }

    private fun startMonitorLoop() {
        if (monitorJob?.isActive == true) return
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager; val appCtx = applicationContext
        monitorJob = scope.launch(Dispatchers.IO) {
            if (!reconciled && currentGame == null && manualPkg == null && pendingManualLaunchPackage == null && !standaloneTuningActive) { reconciled = true; runCatching { recoverOrReconcileStartup(appCtx, usm) }.onFailure { if (it is CancellationException) throw it } }
            val hasSession = currentGame != null || manualPkg != null || pendingManualLaunchPackage != null || standaloneTuningActive
            if (!shouldMonitor(hasAutoTargets(appCtx), hasSession)) {
                withContext(Dispatchers.Main) { stopIfIdle() }
                return@launch
            }
            if (currentGame == null && manualPkg == null && hasAutoTargets(appCtx)) { delay(350L); if (screenOn && !isLocked()) queryForeground(appCtx, usm, 120_000L)?.let { if (currentGame == null) withContext(Dispatchers.Main) { handleTransition(it) } } }
            var idleTicks = 0
            while (isActive) {
                try {
                    if (!screenOn) { if (wakeSignal.receiveCatching().isClosed) break; if (!screenOn || isLocked()) continue; usageCursor.nextMs = System.currentTimeMillis() - 2_000L; idleTicks = 0; queryForeground(appCtx, usm, 120_000L)?.let { withContext(Dispatchers.Main) { handleTransition(it) } }; continue }
                    if (isLocked()) { withTimeoutOrNull(2500L) { wakeSignal.receive() }; continue }
                    val hasUsage = UsageMonitorHelper.hasUsageStatsAccess(appCtx); val evPkg = if (hasUsage) queryUsageEvents(usm) else null
                    if (!evPkg.isNullOrEmpty()) { idleTicks = 0; withContext(Dispatchers.Main) { handleTransition(evPkg) } } else {
                        idleTicks++; val active = currentGame
                        if (RootManager.isRootGranted() && (!hasUsage || (active != null && idleTicks % 6 == 0))) {
                            val pkgs = (GameConfigManager.getEnabledPackages(appCtx) + listOfNotNull(active, manualPkg)).distinct().toTypedArray()
                            if (pkgs.isNotEmpty()) {
                                val probe = parseProcCheckResponse(RustEngineBridge.execCliArgsOutput("proc-check", *pkgs, context = appCtx))
                                // A timeout or malformed reply is inconclusive. Retry on the next poll.
                                if (probe == null) idleTicks = 5
                                else {
                                    val (alive, fg) = probe
                                    if (fg != null && (fg != active || exitJob != null)) {
                                        idleTicks = 0
                                        withContext(Dispatchers.Main) { handleTransition(fg) }
                                    } else if (active != null && (active !in alive || (!hasUsage && fg == null))) {
                                        withContext(Dispatchers.Main) { scheduleExitGrace(active) }
                                    }
                                }
                            }
                        }
                    }
                    withTimeoutOrNull(if (currentGame != null || exitJob != null) 1200L else if (idleTicks >= 5) 2000L else 1000L) { wakeSignal.receive() }
                } catch (ce: CancellationException) { throw ce } catch (e: Exception) { Log.w(TAG, "Monitor error: ${e.message}"); delay(1200L) }
            }
        }
    }

    private fun queryUsageEvents(usm: UsageStatsManager?, windowMs: Long = 0L): String? {
        val mgr = usm ?: return null; val now = System.currentTimeMillis()
        val start = if (windowMs > 0L) (now - windowMs).coerceAtLeast(0L) else { if (usageCursor.nextMs > now + 1_000L) usageCursor.nextMs = (now - 2_000L).coerceAtLeast(0L); computeUsageEventWindowStart(usageCursor.nextMs, now) }
        if (start >= now) return null
        return runCatching {
            val events = mgr.queryEvents(start, now) ?: return null; val ev = UsageEvents.Event()
            val seq = sequence { while (events.hasNextEvent()) { events.getNextEvent(ev); @Suppress("DEPRECATION") if (ev.eventType == UsageEvents.Event.ACTIVITY_RESUMED || ev.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) ev.packageName?.takeIf { it.isNotEmpty() }?.let { yield(it to ev.timeStamp) } } }
            usageCursor.select(seq, peekFromMs = start.takeIf { windowMs > 0L })
        }.getOrNull()
    }
    private fun queryForeground(appCtx: Context, usm: UsageStatsManager?, windowMs: Long = 120_000L): String? {
        if (UsageMonitorHelper.hasUsageStatsAccess(appCtx)) queryUsageEvents(usm, windowMs)?.let { return it }
        if (!RootManager.isRootGranted()) return null
        val pkgs = (GameConfigManager.getEnabledPackages(appCtx) + listOfNotNull(currentGame, manualPkg, GameConfigManager.getActiveSessionPackage(appCtx))).distinct().toTypedArray()
        return if (pkgs.isEmpty()) null else parseProcCheckResponse(RustEngineBridge.execCliArgsOutput("proc-check", *pkgs, context = appCtx))?.second
    }
    private suspend fun recoverOrReconcileStartup(appCtx: Context, usm: UsageStatsManager?) {
        val hasRoot = RootManager.ensureRootGranted(); if (hasRoot) UsageMonitorHelper.ensurePermissionsAndCleanLegacy(context = appCtx)
        if (currentGame != null || manualPkg != null || pendingManualLaunchPackage != null || standaloneTuningActive) return
        val persisted = GameConfigManager.getActiveSessionPackage(appCtx); val wasManual = GameConfigManager.wasActiveSessionManual(appCtx)
        val interactive = screenOn && !isLocked(); val fg = if (interactive) queryForeground(appCtx, usm) else null
        val recovery = fg?.takeIf { GameConfigManager.shouldAutoActivate(appCtx, it) || (wasManual && it == persisted) } ?: persisted?.takeIf { fg == null && interactive && hasRoot && isPackageVisibleOrResumedTaskViaRoot(it) && (GameConfigManager.shouldAutoActivate(appCtx, it) || wasManual) }
        if (recovery != null) {
            if (hasRoot && !FloatingOverlayService.isRunning) RustCore.nativeSidebarRestoreMultiWindow()
            if (wasManual && recovery == persisted) manualPkg = recovery
            withContext(Dispatchers.Main) { activateSession(recovery, false) }
            return
        }
        if (!persisted.isNullOrEmpty()) GameConfigManager.clearActiveSession(appCtx)
        if (currentGame == null && manualPkg == null && pendingManualLaunchPackage == null && !standaloneTuningActive) kernelTuner.reconcileStartupState(appCtx)
    }
    private fun scheduleScreenOffSuspend() {
        if (currentGame == null && !standaloneTuningActive) return; val appCtx = applicationContext; screenJob?.cancel()
        screenJob = scope.launch {
            delay(5000L); if (screenOn || (currentGame == null && !standaloneTuningActive)) return@launch
            val gen = sessionGeneration.get(); val wasStandalone = (currentGame == null && standaloneTuningActive); var ok = false
            withContext(Dispatchers.IO + NonCancellable) { sessionLifecycleMutex.withLock { if (!screenOn && sessionGeneration.get() == gen && (currentGame != null || standaloneTuningActive) && kernelTuner.restoreDefaultMode(appCtx)) { ok = true; if (currentGame != null) suspendedOff = true else { standaloneTuningActive = false; sessionThermalBypassApplied = false; isThermalBypassTripped = false; FloatingOverlayService.clearStandaloneTuningFlag() } } } }
            if (ok && isRunning) { if (screenOn && !isLocked() && currentGame != null && suspendedOff) resumeAfterScreenOff() else { safetyJob?.cancel(); safetyJob = null; if (wasStandalone && !standaloneTuningActive) stopIfIdle() } }
        }
    }
    private fun resumeAfterScreenOff() {
        if (!suspendedOff) return; val active = currentGame ?: run { suspendedOff = false; return }; if (!screenOn || isLocked()) return
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager; screenJob?.cancel()
        screenJob = scope.launch { val stillIn = withContext(Dispatchers.IO) { val fg = queryForeground(applicationContext, usm); fg == active || (fg == null && isPackageVisibleOrResumedTaskViaRoot(active)) }; if (!screenOn || isLocked() || currentGame != active) { if (currentGame != active) suspendedOff = false; return@launch }; suspendedOff = false; if (stillIn) activateSession(active, false) else stopGameSession(active) }
    }
    private fun handleTransition(pkg: String) {
        if (pendingManualLaunchPackage != null) return
        if (pkg == manualPkg || GameConfigManager.shouldAutoActivate(this, pkg)) { exitJob?.cancel(); exitJob = null; if (desiredPkg != pkg || currentGame != pkg) scope.launch { activateSession(pkg, false) } }
        else if (!isIgnoredTransitionPackageName(pkg)) currentGame?.let { scheduleExitGrace(it) }
    }
    private fun scheduleExitGrace(departing: String) {
        if (exitJob?.isActive == true) return; val usm = getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager; val appCtx = applicationContext; val waitMs = maxOf(2500L, manualGraceUntilMs - SystemClock.uptimeMillis() + 150L)
        exitJob = scope.launch {
            try {
                delay(waitMs)
                if (currentGame != departing || !screenOn || isLocked()) return@launch
                val left = withContext(Dispatchers.IO) {
                    val fg = queryForeground(appCtx, usm, waitMs + 1500L)
                    if (fg != null) return@withContext fg != departing
                    if (!RootManager.isRootGranted()) return@withContext false
                    val probe = parseProcCheckResponse(RustEngineBridge.execCliArgsOutput("proc-check", departing, context = appCtx))
                    probe != null && probe.second != departing
                }
                if (left && currentGame == departing && screenOn && pendingManualLaunchPackage == null) stopGameSession(departing)
            } finally {
                if (exitJob == coroutineContext[Job]) exitJob = null
            }
        }
    }
    private suspend fun activateSession(pkg: String, preTuned: Boolean) {
        desiredPkg = pkg; transitionMutex.withLock {
            if (desiredPkg != pkg) return; val appCtx = applicationContext; if (screenJob != currentCoroutineContext()[Job]) screenJob?.cancel(); screenJob = null; suspendedOff = false; standaloneTuningActive = false; sessionGeneration.incrementAndGet()
            if (preTuned) { usageCursor.nextMs = System.currentTimeMillis(); manualGraceUntilMs = SystemClock.uptimeMillis() + 3000L }
            lastRot = PanelTouchController.resolvePanelOrientation(appCtx)
            val ready = withContext(Dispatchers.IO) {
                sessionLifecycleMutex.withLock session@{
                    if (desiredPkg != pkg || (!preTuned && pendingManualLaunchPackage != null)) return@session false
                    val rooted = RootManager.isRootGranted()
                    val applied = preTuned || (rooted && runCatching {
                        applyGuardedProfile(appCtx, kernelTuner, pkg)
                    }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false))
                    if (rooted && !applied) return@session false
                    if (!GameConfigManager.setActiveSession(appCtx, pkg, preTuned || manualPkg == pkg)) {
                        LiveLogger.w(TAG, "Could not save active session")
                        return@session false
                    }
                    val perf = GameConfigManager.getGamePerfLevel(appCtx, pkg)
                    sessionThermalBypassApplied = applied && perf != "powersave" && GameConfigManager.isThermalBypassEnabled(appCtx)
                    isThermalBypassTripped = false
                    LiveLogger.i(TAG, "activate $pkg perf=$perf applied=$applied")
                    true
                }
            }
            if (!ready) {
                if (desiredPkg == pkg && (pendingManualLaunchPackage == null || preTuned)) {
                    clearManualLaunchPending(pkg)
                    scope.launch { stopGameSession(pkg) }
                }
                return
            }
            if (desiredPkg != pkg) return
            currentGame = pkg
            _activeGamePackageFlow.value = pkg
            clearManualLaunchPending(pkg)
            if (!displayReg) (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.let { it.registerDisplayListener(this, null); displayReg = true }
            syncOrientation(preTuned, if (preTuned) 350L else 450L)
            startSafetyWatchdog(guardReady = true)
            if (GameConfigManager.isAppOverlayEnabled(appCtx, pkg) && Settings.canDrawOverlays(this)) runCatching { startForegroundService(Intent(this, FloatingOverlayService::class.java).putExtra(FloatingOverlayService.EXTRA_GAME_PACKAGE, pkg)) } else runCatching { stopService(Intent(this, FloatingOverlayService::class.java)) }
        }
    }
    private suspend fun stopGameSession(expectedPkg: String? = null) {
        if (expectedPkg != null && desiredPkg != expectedPkg) return; desiredPkg = null; transitionMutex.withLock {
            if (desiredPkg != null) return; LiveLogger.i(TAG, "stopSession ${currentGame ?: manualPkg}"); orientJob?.cancel(); lastRot = -1; if (displayReg) { runCatching { (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(this) }; displayReg = false }
            val caller = currentCoroutineContext()[Job]
            if (screenJob != caller) screenJob?.cancel()
            if (safetyJob != caller) safetyJob?.cancel()
            safetyJob = null; suspendedOff = false; pendingRestore = true
            currentGame = null; _activeGamePackageFlow.value = null; pendingManualLaunchPackage = null; standaloneTuningActive = false; sessionThermalBypassApplied = false; isThermalBypassTripped = false
            val appCtx = applicationContext; val wasManualOnly = manualPkg != null && !hasAutoTargets(appCtx); manualPkg = null
            runCatching { stopService(Intent(this, FloatingOverlayService::class.java)) }; val stopGen = sessionGeneration.incrementAndGet()
            withContext(Dispatchers.IO + NonCancellable) { sessionLifecycleMutex.withLock { try { if (sessionGeneration.get() == stopGen) { SidebarToolsController.restoreSessionToolOverrides(); GameConfigManager.clearActiveSession(appCtx); kernelTuner.restoreDefaultMode(appCtx) } } finally { pendingRestore = false } } }
            if (wasManualOnly || !hasAutoTargets(appCtx)) stopIfIdle()
        }
    }
    private fun startSafetyWatchdog(guardReady: Boolean = false) {
        safetyJob?.cancel(); isThermalBypassTripped = false; val appCtx = applicationContext
        safetyJob = scope.launch(Dispatchers.IO) {
            val watchdog = currentCoroutineContext()[Job]
            fun stopUnguardedSession() {
                scope.launch { if (safetyJob === watchdog) stopGameSession(currentGame) }
            }
            if (!guardReady && !launchGuard(appCtx, currentGame ?: manualPkg)) {
                stopUnguardedSession()
                return@launch
            }
            while (isActive && (currentGame != null || standaloneTuningActive)) {
                try {
                    val floor = GameConfigManager.getBatteryProtectionFloor(appCtx)
                    DetachedGuardManager.updateHeartbeat(appCtx)
                    val status = if (RootManager.isRootGranted()) RustEngineBridge.execStatusJson(appCtx) else null
                    kernelTuner.power.checkAndEnforceFloor(floor, prefetchedStatus = status, hasPrefetchedStatus = (status != null))
                    if (status != null && (status.isNull("guardPid") || status.optInt("guardPid", -1) <= 0) && RootManager.isRootGranted()) {
                        LiveLogger.w(TAG, "guard-daemon missing; relaunching")
                        if (!launchGuard(appCtx, currentGame ?: manualPkg)) {
                            stopUnguardedSession()
                            return@launch
                        }
                    }
                } catch (ce: CancellationException) { throw ce } catch (e: Exception) { Log.w(TAG, "Safety error: ${e.message}") }
                delay(8000L)
            }
        }
    }
    private fun syncOrientation(force: Boolean = false, delayMs: Long = 150L) { orientJob?.cancel(); val appCtx = applicationContext; orientJob = scope.launch { delay(delayMs); if (currentGame != null && screenOn) { val rot = PanelTouchController.resolvePanelOrientation(appCtx); if (force || rot != lastRot) { lastRot = rot; withContext(Dispatchers.IO) { kernelTuner.touch.setPanelOrientation(rot, appCtx) } } } } }
    override fun onDestroy() {
        super.onDestroy(); isRunning = false; if (activeRef?.get() === this) activeRef = null; LiveLogger.i(TAG, "service onDestroy")
        if (displayReg) { runCatching { (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(this) }; displayReg = false }
        if (receiverReg) { runCatching { unregisterReceiver(screenReceiver) }; receiverReg = false }
        val hadActive = desiredPkg != null || currentGame != null || manualPkg != null || pendingManualLaunchPackage != null || standaloneTuningActive || pendingRestore
        val destroyGen = sessionGeneration.get(); val destroyInstGen = instGen; val appCtx = applicationContext
        desiredPkg = null; currentGame = null; manualPkg = null; _activeGamePackageFlow.value = null; pendingManualLaunchPackage = null; standaloneTuningActive = false; sessionThermalBypassApplied = false; isThermalBypassTripped = false; suspendedOff = false
        wakeSignal.close(); scope.cancel(); GyroBoostController.stopGameSession(); runCatching { stopService(Intent(this, FloatingOverlayService::class.java)) }
        processCleanupScope.launch { runCatching { sessionLifecycleMutex.withLock {
            if (sessionGeneration.get() != destroyGen || instCounter.get() != destroyInstGen || isRunning) return@withLock
            SidebarToolsController.restoreSessionToolOverrides(); GameConfigManager.clearActiveSession(appCtx)
            if (hadActive) try { KernelTuner().restoreDefaultMode(appCtx) } finally { pendingRestore = false } else if (!standaloneRestorePending.get()) DetachedGuardManager.stopGuard()
        } }.onFailure { if (it is CancellationException) throw it } }
    }
}
