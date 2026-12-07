package com.agate.gamebooster.mapping

import android.util.Log
import android.view.MotionEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

class TouchEngine(
    private val injector: TouchInjector,
    private val screenBoundsProvider: () -> Pair<Int, Int>,
    private val profileBoundsProvider: () -> Pair<Int, Int> = screenBoundsProvider
) {

    companion object {
        private const val TAG = "TouchEngine"
        private const val TAP_HOLD_MS = 24L
        private const val SWIPE_FRAME_INTERVAL_MS = 8L
        private const val MAX_MACRO_CACHE_ENTRIES = 64
        private val SLOT_BUSY_LOG_INTERVAL_NS = TimeUnit.SECONDS.toNanos(1L)
        private val BOUNDS_CACHE_TTL_NS = TimeUnit.MILLISECONDS.toNanos(250L)
    }

    private class HeldRemapSlot(
        val slot: Int,
        val gen: Long,
        val isDown: AtomicBoolean = AtomicBoolean(false)
    )

    private val serialExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TouchEngine-SerialIO").apply { isDaemon = true }
    }
    private val ioDispatcher = serialExecutor.asCoroutineDispatcher()
    private val engineLock = Any()
    private val rootJob = SupervisorJob()
    private val engineScope = CoroutineScope(Dispatchers.Default + rootJob)

    @Volatile
    private var runSupervisor: CompletableJob = SupervisorJob(rootJob)

    private val slotLock = Any()
    private val slotInUse = BooleanArray(injector.maxSlots.coerceIn(1, 10)) { false }
    private val slotGeneration = AtomicLong(0L)
    private val lastSlotBusyLogNs = AtomicLong(0L)
    private val hasLoggedSlotBusy = AtomicBoolean(false)
    private val isDestroyed = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)

    @Volatile
    private var errorListener: ((String) -> Unit)? = null

    private val activePressJobs = ConcurrentHashMap<String, Job>()
    private val activeReleaseJobs = ConcurrentHashMap<String, Job>()
    private val activeImmediateLoopJobs = ConcurrentHashMap<String, Job>()
    private val heldFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val heldRemapSlots = ConcurrentHashMap<String, HeldRemapSlot>()
    private val orderIndices = ConcurrentHashMap<String, Int>()
    private val macroProgramCache = ConcurrentHashMap<String, Pair<String, ParsedMacroProgram>>()

    fun setErrorListener(listener: ((String) -> Unit)?) {
        errorListener = listener
    }

    private fun reportInjectorErrorIfAny() {
        val err = injector.currentError()
        if (!err.isNullOrBlank()) {
            errorListener?.invoke(err)
        }
    }

    fun getLastInjectorError(): String? = injector.currentError()

    fun getInjectorErrorFlow(): StateFlow<String?>? = (injector as? UinputTouchInjector)?.daemonErrorFlow

    fun isPaused(): Boolean = paused.get()

    internal fun activeSlotCount(): Int = synchronized(slotLock) {
        var count = 0
        for (used in slotInUse) {
            if (used) count++
        }
        count
    }

    private fun launchActive(
        extraContext: CoroutineContext = EmptyCoroutineContext,
        block: suspend CoroutineScope.() -> Unit
    ): Job? {
        val parent = synchronized(engineLock) {
            if (isDestroyed.get() || paused.get()) return null
            runSupervisor
        }
        return engineScope.launch(parent + extraContext, block = block)
    }

    private fun registerPressJob(nodeId: String, block: suspend CoroutineScope.() -> Unit): Job? {
        val job = launchActive(block = block) ?: return null
        activePressJobs.put(nodeId, job)?.cancel()
        job.invokeOnCompletion { activePressJobs.remove(nodeId, job) }
        if (job.isCompleted) {
            activePressJobs.remove(nodeId, job)
        }
        return job
    }

    private fun registerReleaseJob(nodeId: String, block: suspend CoroutineScope.() -> Unit): Job? {
        val job = launchActive(block = block) ?: return null
        activeReleaseJobs.put(nodeId, job)?.cancel()
        job.invokeOnCompletion { activeReleaseJobs.remove(nodeId, job) }
        if (job.isCompleted) {
            activeReleaseJobs.remove(nodeId, job)
        }
        return job
    }

    private fun getParsedProgram(node: MappingNodeConfig): ParsedMacroProgram {
        val script = node.macroScript
        val cached = macroProgramCache[node.id]
        if (cached != null && cached.first == script) {
            return cached.second
        }
        val parsed = MacroScriptParser.parse(script)
        if (!macroProgramCache.containsKey(node.id) && macroProgramCache.size >= MAX_MACRO_CACHE_ENTRIES) {
            macroProgramCache.clear()
        }
        macroProgramCache[node.id] = script to parsed
        return parsed
    }

    fun prepareAsync() {
        if (isDestroyed.get()) return
        paused.set(false)
        engineScope.launch(ioDispatcher) {
            if (paused.get() || isDestroyed.get()) return@launch
            try {
                val ok = injector.prepare()
                if (!ok && !paused.get() && !isDestroyed.get()) {
                    injector.currentError()?.let { err ->
                        errorListener?.invoke(err)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "injector prepare failed: ${e.message}")
            }
        }
    }

    fun pauseInjection() {
        if (isDestroyed.get()) return
        val wasPaused = paused.getAndSet(true)
        val hadActive = cancelAllInternal(emitReleaseAll = !wasPaused)
        if (!wasPaused || hadActive) {
            engineScope.launch(ioDispatcher) {
                try {
                    injector.shutdown()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "injector shutdown failed: ${e.message}")
                }
            }
        }
    }

    fun onTriggerTouch(node: MappingNodeConfig, actionMasked: Int) {
        if (isDestroyed.get()) return
        when (actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (paused.get()) return
                handleTriggerDown(node)
            }
            MotionEvent.ACTION_UP -> handleTriggerRelease(node, isCancelled = false)
            MotionEvent.ACTION_CANCEL -> handleTriggerRelease(node, isCancelled = true)
        }
    }

    private fun handleTriggerDown(node: MappingNodeConfig) {
        if (paused.get() || isDestroyed.get()) return
        val pressHeld = AtomicBoolean(true)
        heldFlags.put(node.id, pressHeld)?.set(false)

        when (node.mode) {
            ActionMode.TOUCH_REMAP -> {
                val target = node.targets.firstOrNull()
                if (target == null) {
                    pressHeld.set(false)
                    heldFlags.remove(node.id, pressHeld)
                    return
                }
                launchRemapTargetDown(node.id, target)
            }

            ActionMode.MULTIPLY -> {
                cancelNodeJobs(node.id)
                val target = node.targets.firstOrNull()
                if (target == null) {
                    pressHeld.set(false)
                    heldFlags.remove(node.id, pressHeld)
                    return
                }
                val intervalMs = node.rapidFireIntervalMs.coerceIn(
                    MappingNodeConfig.MIN_RAPID_FIRE_INTERVAL_MS,
                    MappingNodeConfig.MAX_RAPID_FIRE_INTERVAL_MS
                )
                val holdMs = TAP_HOLD_MS.coerceAtMost(intervalMs / 2L).coerceAtLeast(10L)
                val gapMs = (intervalMs - holdMs).coerceAtLeast(10L)

                registerPressJob(node.id) {
                    val (slot, gen) = allocateSlot() ?: return@registerPressJob
                    val isDown = AtomicBoolean(false)
                    try {
                        var cachedBounds = screenBoundsProvider()
                        var lastBoundsNs = System.nanoTime()
                        while (isActive && !paused.get() && pressHeld.get()) {
                            val nowNs = System.nanoTime()
                            if (nowNs - lastBoundsNs >= BOUNDS_CACHE_TTL_NS) {
                                cachedBounds = screenBoundsProvider()
                                lastBoundsNs = nowNs
                            }
                            val (sx, sy) = toScreenPx(target.x, target.y, cachedBounds)
                            val sentDown = withContext(ioDispatcher) {
                                if (slotGeneration.get() == gen && !paused.get() && !isDestroyed.get()) {
                                    injector.dispatchDown(slot, sx, sy)
                                    reportInjectorErrorIfAny()
                                    isDown.set(true)
                                    true
                                } else {
                                    false
                                }
                            }
                            if (!sentDown) break
                            delay(holdMs)
                            withContext(ioDispatcher + NonCancellable) {
                                if (slotGeneration.get() == gen && isDown.getAndSet(false)) {
                                    try {
                                        injector.dispatchUp(slot)
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (e: Exception) {
                                        Log.w(TAG, "dispatchUp failed for slot $slot: ${e.message}")
                                    }
                                }
                            }
                            delay(gapMs)
                        }
                    } finally {
                        releaseSlotIfCurrent(slot, gen, needsUp = isDown.getAndSet(false))
                    }
                }
            }

            ActionMode.SWIPE -> {
                cancelNodeJobs(node.id)
                val start = node.targets.getOrNull(0)
                val end = node.targets.getOrNull(1)
                if (start == null || end == null) {
                    pressHeld.set(false)
                    heldFlags.remove(node.id, pressHeld)
                    return
                }
                val durationMs = node.swipeDurationMs.coerceIn(
                    MappingNodeConfig.MIN_SWIPE_DURATION_MS,
                    MappingNodeConfig.MAX_SWIPE_DURATION_MS
                )

                registerPressJob(node.id) {
                    val (slot, gen) = allocateSlot() ?: return@registerPressJob
                    val isDown = AtomicBoolean(false)
                    try {
                        val bounds = screenBoundsProvider()
                        val (x1, y1) = toScreenPx(start.x, start.y, bounds)
                        val (x2, y2) = toScreenPx(end.x, end.y, bounds)
                        executeRawSwipeOnSlot(slot, gen, x1, y1, x2, y2, durationMs, isDown)
                    } finally {
                        releaseSlotIfCurrent(slot, gen, needsUp = isDown.getAndSet(false))
                    }
                }
            }

            ActionMode.ORDER -> {
                if (node.targets.isEmpty()) {
                    pressHeld.set(false)
                    heldFlags.remove(node.id, pressHeld)
                    return
                }
                val nextIdx = orderIndices[node.id] ?: 0
                val target = node.targets[nextIdx % node.targets.size]
                orderIndices[node.id] = (nextIdx + 1) % node.targets.size
                launchRemapTargetDown(node.id, target)
            }

            ActionMode.MULTI_TOUCH_MACRO -> {
                cancelNodeJobs(node.id)
                val program = getParsedProgram(node)
                if (program.errors.isNotEmpty()) {
                    pressHeld.set(false)
                    heldFlags.remove(node.id, pressHeld)
                    val firstError = program.errors.first()
                    Log.w(TAG, "Refusing to execute invalid macro '${node.label}': $firstError")
                    errorListener?.invoke("Macro '${node.label}' invalid: $firstError")
                    return
                }
                if (program.pressOps.isEmpty() && program.releaseOps.isEmpty()) {
                    pressHeld.set(false)
                    heldFlags.remove(node.id, pressHeld)
                    return
                }
                if (program.pressOps.isNotEmpty()) {
                    registerPressJob(node.id) {
                        runMacroOps(node.id, program.pressOps, pressHeld)
                    }
                }
            }
        }
    }

    private fun handleTriggerRelease(node: MappingNodeConfig, isCancelled: Boolean) {
        val wasHeld = heldFlags.remove(node.id)?.getAndSet(false) == true

        when (node.mode) {
            ActionMode.TOUCH_REMAP, ActionMode.ORDER -> releaseRemapSlot(node.id)
            ActionMode.MULTIPLY -> cancelNodeJobs(node.id)
            ActionMode.SWIPE -> {
                if (isCancelled) {
                    cancelNodeJobs(node.id)
                }
            }
            ActionMode.MULTI_TOUCH_MACRO -> {
                activeImmediateLoopJobs.remove(node.id)?.cancel()
                if (isCancelled) {
                    cancelNodeJobs(node.id)
                    return
                }
                if (!wasHeld || paused.get() || isDestroyed.get()) {
                    return
                }
                val program = getParsedProgram(node)
                if (program.errors.isNotEmpty()) {
                    cancelNodeJobs(node.id)
                    return
                }
                val pendingPress = activePressJobs[node.id]
                if (program.releaseOps.isNotEmpty()) {
                    val releaseHeld = AtomicBoolean(false)
                    registerReleaseJob(node.id) {
                        pendingPress?.join()
                        currentCoroutineContext().ensureActive()
                        if (!paused.get() && !isDestroyed.get()) {
                            runMacroOps(node.id, program.releaseOps, releaseHeld)
                        }
                    }
                }
            }
        }
    }

    internal fun hasImmediateHoldLoop(ops: List<MacroOp>): Boolean {
        return ops.any { op ->
            op is MacroOp.Loop && (op.count == -1 || hasImmediateHoldLoop(op.body))
        }
    }

    private suspend fun runMacroOps(
        nodeId: String,
        ops: List<MacroOp>,
        heldFlag: AtomicBoolean
    ): Boolean {
        var didSuspend = false
        for (op in ops) {
            currentCoroutineContext().ensureActive()
            if (paused.get() || isDestroyed.get()) return didSuspend
            when (op) {
                is MacroOp.Click -> {
                    val allocated = allocateSlot()
                    if (allocated == null) {
                        didSuspend = true
                        delay(SWIPE_FRAME_INTERVAL_MS)
                        continue
                    }
                    val (slot, gen) = allocated
                    val isDown = AtomicBoolean(false)
                    didSuspend = true
                    try {
                        val (sx, sy) = clampPx(op.x, op.y)
                        val sentDown = withContext(ioDispatcher) {
                            if (slotGeneration.get() == gen && !paused.get() && !isDestroyed.get()) {
                                injector.dispatchDown(slot, sx, sy)
                                reportInjectorErrorIfAny()
                                isDown.set(true)
                                true
                            } else {
                                false
                            }
                        }
                        if (sentDown) {
                            delay(TAP_HOLD_MS)
                        }
                    } finally {
                        releaseSlotIfCurrent(slot, gen, needsUp = isDown.getAndSet(false))
                    }
                }

                is MacroOp.MultiClick -> {
                    val allocated = mutableListOf<Triple<Int, Long, Pair<Float, Float>>>()
                    val dispatchedDown = AtomicBoolean(false)
                    try {
                        for ((px, py) in op.points) {
                            val (slot, gen) = allocateSlot() ?: break
                            allocated.add(Triple(slot, gen, clampPx(px, py)))
                        }
                        if (allocated.isEmpty()) {
                            didSuspend = true
                            delay(SWIPE_FRAME_INTERVAL_MS)
                        } else {
                            didSuspend = true
                            val sentDown = withContext(ioDispatcher) {
                                if (paused.get() || isDestroyed.get()) {
                                    false
                                } else {
                                    val current = slotGeneration.get()
                                    val valid = allocated
                                        .filter { it.second == current }
                                        .map { it.first to it.third }
                                    if (valid.isNotEmpty()) {
                                        injector.dispatchSimultaneousDown(valid)
                                        reportInjectorErrorIfAny()
                                        dispatchedDown.set(true)
                                        true
                                    } else {
                                        false
                                    }
                                }
                            }
                            if (sentDown) {
                                delay(TAP_HOLD_MS)
                            }
                        }
                    } finally {
                        if (allocated.isNotEmpty()) {
                            if (dispatchedDown.getAndSet(false)) {
                                withContext(ioDispatcher + NonCancellable) {
                                    try {
                                        val current = slotGeneration.get()
                                        val validSlots = allocated
                                            .filter { it.second == current }
                                            .map { it.first }
                                        if (validSlots.isNotEmpty()) {
                                            injector.dispatchSimultaneousUp(validSlots)
                                        }
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (e: Exception) {
                                        Log.w(TAG, "dispatchSimultaneousUp failed: ${e.message}")
                                    } finally {
                                        allocated.forEach { (slot, gen, _) -> freeSlot(slot, gen) }
                                    }
                                    Unit
                                }
                            } else {
                                allocated.forEach { (slot, gen, _) -> freeSlot(slot, gen) }
                            }
                        }
                    }
                }

                is MacroOp.Slide -> {
                    val allocated = allocateSlot()
                    if (allocated == null) {
                        didSuspend = true
                        delay(SWIPE_FRAME_INTERVAL_MS)
                        continue
                    }
                    val (slot, gen) = allocated
                    val isDown = AtomicBoolean(false)
                    didSuspend = true
                    try {
                        val (sx1, sy1) = clampPx(op.x1, op.y1)
                        val (sx2, sy2) = clampPx(op.x2, op.y2)
                        executeRawSwipeOnSlot(slot, gen, sx1, sy1, sx2, sy2, op.durationMs, isDown)
                    } finally {
                        releaseSlotIfCurrent(slot, gen, needsUp = isDown.getAndSet(false))
                    }
                }

                is MacroOp.Delay -> {
                    didSuspend = true
                    delay(op.durationMs.coerceIn(1L, 15_000L))
                }

                is MacroOp.Loop -> {
                    if (op.body.isEmpty()) continue
                    when {
                        op.count > 0 -> {
                            repeat(op.count) {
                                currentCoroutineContext().ensureActive()
                                if (paused.get() || isDestroyed.get()) return didSuspend
                                val slept = runMacroOps(nodeId, op.body, heldFlag)
                                if (slept) {
                                    didSuspend = true
                                } else {
                                    didSuspend = true
                                    delay(SWIPE_FRAME_INTERVAL_MS)
                                }
                            }
                        }
                        op.count == -1 -> {
                            if (heldFlag.get() && currentCoroutineContext().isActive && !paused.get()) {
                                val loopRunner = CoroutineScope(currentCoroutineContext()).launch {
                                    while (heldFlag.get() && isActive && !paused.get() && !isDestroyed.get()) {
                                        val slept = runMacroOps(nodeId, op.body, heldFlag)
                                        if (!heldFlag.get() || paused.get() || isDestroyed.get()) break
                                        if (!slept) delay(SWIPE_FRAME_INTERVAL_MS)
                                    }
                                }
                                activeImmediateLoopJobs.put(nodeId, loopRunner)?.cancel()
                                loopRunner.invokeOnCompletion { activeImmediateLoopJobs.remove(nodeId, loopRunner) }
                                if (loopRunner.isCompleted) {
                                    activeImmediateLoopJobs.remove(nodeId, loopRunner)
                                } else if (!heldFlag.get() || paused.get() || isDestroyed.get()) {
                                    loopRunner.cancel()
                                }
                                didSuspend = true
                                try {
                                    loopRunner.join()
                                } finally {
                                    activeImmediateLoopJobs.remove(nodeId, loopRunner)
                                    loopRunner.cancel()
                                }
                            }
                        }
                        op.count == -2 -> {
                            while (heldFlag.get() && currentCoroutineContext().isActive && !paused.get() && !isDestroyed.get()) {
                                val slept = runMacroOps(nodeId, op.body, heldFlag)
                                if (slept) {
                                    didSuspend = true
                                } else {
                                    didSuspend = true
                                    delay(SWIPE_FRAME_INTERVAL_MS)
                                }
                            }
                        }
                    }
                }
            }
        }
        return didSuspend
    }

    private suspend fun executeRawSwipeOnSlot(
        slot: Int,
        gen: Long,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long,
        isDown: AtomicBoolean
    ) {
        val safeDurationMs = durationMs.coerceIn(20L, 5000L)
        val steps = (safeDurationMs / SWIPE_FRAME_INTERVAL_MS).toInt().coerceIn(4, 500)

        val sentDown = withContext(ioDispatcher) {
            if (slotGeneration.get() == gen && !paused.get() && !isDestroyed.get()) {
                injector.dispatchDown(slot, x1, y1)
                reportInjectorErrorIfAny()
                isDown.set(true)
                true
            } else {
                false
            }
        }
        if (!sentDown) return

        val startNs = System.nanoTime()
        val totalDurationNs = safeDurationMs * 1_000_000L
        for (i in 1..steps) {
            val targetElapsedNs = (totalDurationNs * i) / steps
            val remainingMs = (targetElapsedNs - (System.nanoTime() - startNs)) / 1_000_000L
            if (remainingMs > 0L) {
                delay(remainingMs)
            } else {
                currentCoroutineContext().ensureActive()
            }
            val t = i.toFloat() / steps.toFloat()
            val curX = x1 + (x2 - x1) * t
            val curY = y1 + (y2 - y1) * t
            withContext(ioDispatcher) {
                if (slotGeneration.get() == gen && !paused.get() && !isDestroyed.get()) {
                    injector.dispatchMove(slot, curX, curY)
                }
            }
        }
    }

    private suspend fun releaseSlotIfCurrent(slot: Int, gen: Long, needsUp: Boolean = true) {
        if (!needsUp) {
            freeSlot(slot, gen)
            return
        }
        withContext(ioDispatcher + NonCancellable) {
            try {
                if (slotGeneration.get() == gen) {
                    injector.dispatchUp(slot)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "dispatchUp failed for slot $slot: ${e.message}")
            } finally {
                freeSlot(slot, gen)
            }
            Unit
        }
    }

    internal fun clampPx(x: Float, y: Float): Pair<Float, Float> {
        val safeX = if (x.isFinite()) x else 0f
        val safeY = if (y.isFinite()) y else 0f
        val (curW, curH) = screenBoundsProvider()
        val (baseW, baseH) = profileBoundsProvider()
        val scaledX = if (baseW > 0 && baseW != curW) safeX * (curW.toFloat() / baseW.toFloat()) else safeX
        val scaledY = if (baseH > 0 && baseH != curH) safeY * (curH.toFloat() / baseH.toFloat()) else safeY
        return scaledX.coerceIn(0f, (curW - 1).coerceAtLeast(0).toFloat()) to
            scaledY.coerceIn(0f, (curH - 1).coerceAtLeast(0).toFloat())
    }

    private fun toScreenPx(
        normX: Float,
        normY: Float,
        bounds: Pair<Int, Int> = screenBoundsProvider()
    ): Pair<Float, Float> {
        val safeX = if (normX.isFinite()) normX else 0f
        val safeY = if (normY.isFinite()) normY else 0f
        val (w, h) = bounds
        return (safeX.coerceIn(0f, 1f) * w.coerceAtLeast(1).toFloat()) to
            (safeY.coerceIn(0f, 1f) * h.coerceAtLeast(1).toFloat())
    }

    private fun launchRemapTargetDown(nodeId: String, target: TargetPoint) {
        releaseRemapSlot(nodeId)
        val (slot, gen) = allocateSlot() ?: return
        val (sx, sy) = toScreenPx(target.x, target.y)
        val entry = HeldRemapSlot(slot, gen)
        heldRemapSlots.put(nodeId, entry)?.let { oldEntry ->
            releaseRemapEntryAsync(oldEntry)
        }
        val launched = launchActive(ioDispatcher) {
            try {
                if (slotGeneration.get() == gen && !paused.get() && !isDestroyed.get()) {
                    injector.dispatchDown(slot, sx, sy)
                    reportInjectorErrorIfAny()
                    entry.isDown.set(true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "dispatchDown failed for slot $slot: ${e.message}")
            }
        }
        if (launched == null) {
            heldRemapSlots.remove(nodeId, entry)
            freeSlot(slot, gen)
        }
    }

    private fun releaseRemapEntryAsync(entry: HeldRemapSlot) {
        engineScope.launch(ioDispatcher) {
            try {
                if (slotGeneration.get() == entry.gen && entry.isDown.getAndSet(false)) {
                    injector.dispatchUp(entry.slot)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "dispatchUp failed for slot ${entry.slot}: ${e.message}")
            } finally {
                freeSlot(entry.slot, entry.gen)
            }
        }
    }

    private fun releaseRemapSlot(nodeId: String) {
        val entry = heldRemapSlots.remove(nodeId) ?: return
        releaseRemapEntryAsync(entry)
    }

    private fun cancelNodeJobs(nodeId: String) {
        activeImmediateLoopJobs.remove(nodeId)?.cancel()
        activePressJobs.remove(nodeId)?.cancel()
        activeReleaseJobs.remove(nodeId)?.cancel()
    }

    private fun allocateSlot(): Pair<Int, Long>? {
        synchronized(slotLock) {
            if (paused.get() || isDestroyed.get()) return null
            val gen = slotGeneration.get()
            for (i in slotInUse.indices) {
                if (!slotInUse[i]) {
                    slotInUse[i] = true
                    return i to gen
                }
            }
        }
        val nowNs = System.nanoTime()
        val prevNs = lastSlotBusyLogNs.get()
        val shouldLog = if (hasLoggedSlotBusy.compareAndSet(false, true)) {
            lastSlotBusyLogNs.set(nowNs)
            true
        } else if (nowNs - prevNs >= SLOT_BUSY_LOG_INTERVAL_NS) {
            lastSlotBusyLogNs.compareAndSet(prevNs, nowNs)
        } else {
            false
        }
        if (shouldLog) {
            Log.w(TAG, "All ${slotInUse.size} virtual touch slots are currently busy")
        }
        return null
    }

    private fun freeSlot(slot: Int, expectedGen: Long) {
        synchronized(slotLock) {
            if (slot in slotInUse.indices && slotGeneration.get() == expectedGen) {
                slotInUse[slot] = false
            }
        }
    }

    private fun cancelAllInternal(emitReleaseAll: Boolean): Boolean {
        val oldRun = synchronized(engineLock) {
            val prev = runSupervisor
            runSupervisor = SupervisorJob(rootJob)
            prev
        }
        val hadHeld = heldFlags.isNotEmpty()
        val hadPress = activePressJobs.isNotEmpty()
        val hadRelease = activeReleaseJobs.isNotEmpty()
        val hadLoop = activeImmediateLoopJobs.isNotEmpty()
        val hadRemap = heldRemapSlots.isNotEmpty()

        heldFlags.values.forEach { it.set(false) }
        heldFlags.clear()
        activeImmediateLoopJobs.keys.toList().forEach { id -> activeImmediateLoopJobs.remove(id)?.cancel() }
        activePressJobs.keys.toList().forEach { id -> activePressJobs.remove(id)?.cancel() }
        activeReleaseJobs.keys.toList().forEach { id -> activeReleaseJobs.remove(id)?.cancel() }
        heldRemapSlots.clear()
        orderIndices.clear()
        oldRun.cancel()

        val hadBusySlot: Boolean
        synchronized(slotLock) {
            hadBusySlot = slotInUse.any { it }
            slotGeneration.incrementAndGet()
            slotInUse.fill(false)
        }
        val hadAnyActive = hadHeld || hadPress || hadRelease || hadLoop || hadRemap || hadBusySlot
        if (emitReleaseAll || hadAnyActive) {
            engineScope.launch(ioDispatcher) {
                try {
                    injector.releaseAll()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "injector releaseAll failed: ${e.message}")
                }
            }
        }
        return hadAnyActive
    }

    fun cancelAll() {
        if (isDestroyed.get()) return
        cancelAllInternal(emitReleaseAll = true)
    }

    fun destroy() {
        if (!isDestroyed.compareAndSet(false, true)) return
        paused.set(true)
        errorListener = null
        heldFlags.values.forEach { it.set(false) }
        heldFlags.clear()
        activeImmediateLoopJobs.keys.toList().forEach { id -> activeImmediateLoopJobs.remove(id)?.cancel() }
        activePressJobs.keys.toList().forEach { id -> activePressJobs.remove(id)?.cancel() }
        activeReleaseJobs.keys.toList().forEach { id -> activeReleaseJobs.remove(id)?.cancel() }
        heldRemapSlots.clear()
        orderIndices.clear()
        macroProgramCache.clear()
        synchronized(engineLock) {
            runSupervisor.cancel()
        }
        synchronized(slotLock) {
            slotGeneration.incrementAndGet()
            slotInUse.fill(false)
        }
        engineScope.cancel()
        try {
            serialExecutor.execute { injector.shutdown() }
        } catch (_: Exception) {}
        try {
            serialExecutor.shutdown()
        } catch (_: Exception) {}
    }
}
