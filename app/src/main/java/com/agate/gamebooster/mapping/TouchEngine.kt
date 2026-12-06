package com.agate.gamebooster.mapping

import android.util.Log
import android.view.MotionEvent
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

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
    }

    private val serialExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TouchEngine-SerialIO").apply { isDaemon = true }
    }
    private val ioDispatcher = serialExecutor.asCoroutineDispatcher()
    private val engineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val slotLock = Any()
    private val slotInUse = BooleanArray(injector.maxSlots.coerceIn(1, 10)) { false }
    private val slotGeneration = AtomicLong(0L)
    private val isDestroyed = AtomicBoolean(false)

    private val activePressJobs = ConcurrentHashMap<String, Job>()
    private val activeReleaseJobs = ConcurrentHashMap<String, Job>()
    private val heldFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val heldRemapSlots = ConcurrentHashMap<String, Pair<Int, Long>>()
    private val orderIndices = ConcurrentHashMap<String, Int>()
    private val macroProgramCache = ConcurrentHashMap<String, Pair<String, ParsedMacroProgram>>()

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
        engineScope.launch(ioDispatcher) {
            try {
                injector.prepare()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "injector prepare failed: ${e.message}")
            }
        }
    }

    fun pauseInjection() {
        if (isDestroyed.get()) return
        cancelAll()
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

    fun onTriggerTouch(node: MappingNodeConfig, actionMasked: Int) {
        if (isDestroyed.get()) return
        when (actionMasked) {
            MotionEvent.ACTION_DOWN -> handleTriggerDown(node)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> handleTriggerRelease(node)
        }
    }

    private fun handleTriggerDown(node: MappingNodeConfig) {
        val pressHeld = AtomicBoolean(true)
        heldFlags.put(node.id, pressHeld)?.set(false)

        when (node.mode) {
            ActionMode.TOUCH_REMAP -> {
                val target = node.targets.firstOrNull() ?: return
                launchRemapTargetDown(node.id, target)
            }

            ActionMode.MULTIPLY -> {
                cancelNodeJobs(node.id)
                val target = node.targets.firstOrNull() ?: return
                val (slot, gen) = allocateSlot() ?: return
                val intervalMs = node.rapidFireIntervalMs.coerceIn(25L, 2000L)
                val holdMs = TAP_HOLD_MS.coerceAtMost(intervalMs / 2L).coerceAtLeast(10L)
                val gapMs = (intervalMs - holdMs).coerceAtLeast(10L)

                activePressJobs[node.id] = engineScope.launch {
                    try {
                        while (isActive) {
                            val (sx, sy) = toScreenPx(target.x, target.y)
                            withContext(ioDispatcher) {
                                if (slotGeneration.get() == gen) {
                                    injector.dispatchDown(slot, sx, sy)
                                }
                            }
                            delay(holdMs)
                            withContext(ioDispatcher + NonCancellable) {
                                if (slotGeneration.get() == gen) {
                                    injector.dispatchUp(slot)
                                }
                            }
                            delay(gapMs)
                        }
                    } finally {
                        releaseSlotIfCurrent(slot, gen)
                    }
                }
            }

            ActionMode.SWIPE -> {
                cancelNodeJobs(node.id)
                val start = node.targets.getOrNull(0) ?: return
                val end = node.targets.getOrNull(1) ?: return
                val (slot, gen) = allocateSlot() ?: return
                val durationMs = node.swipeDurationMs.coerceIn(40L, 2500L)

                activePressJobs[node.id] = engineScope.launch {
                    try {
                        val (x1, y1) = toScreenPx(start.x, start.y)
                        val (x2, y2) = toScreenPx(end.x, end.y)
                        executeRawSwipeOnSlot(slot, gen, x1, y1, x2, y2, durationMs)
                    } finally {
                        releaseSlotIfCurrent(slot, gen)
                    }
                }
            }

            ActionMode.ORDER -> {
                if (node.targets.isEmpty()) return
                val nextIdx = orderIndices[node.id] ?: 0
                val target = node.targets[nextIdx % node.targets.size]
                orderIndices[node.id] = (nextIdx + 1) % node.targets.size
                launchRemapTargetDown(node.id, target)
            }

            ActionMode.MULTI_TOUCH_MACRO -> {
                cancelNodeJobs(node.id)
                val program = getParsedProgram(node)
                if (program.pressOps.isEmpty() && program.releaseOps.isEmpty()) return

                activePressJobs[node.id] = engineScope.launch {
                    runMacroOps(program.pressOps, pressHeld)
                }
            }
        }
    }

    private fun handleTriggerRelease(node: MappingNodeConfig) {
        heldFlags[node.id]?.set(false)

        when (node.mode) {
            ActionMode.TOUCH_REMAP, ActionMode.ORDER -> releaseRemapSlot(node.id)
            ActionMode.MULTIPLY -> cancelNodeJobs(node.id)
            ActionMode.SWIPE -> {
            }
            ActionMode.MULTI_TOUCH_MACRO -> {
                val program = getParsedProgram(node)
                val pendingPress = if (hasImmediateHoldLoop(program.pressOps)) {
                    activePressJobs.remove(node.id)?.cancel()
                    null
                } else {
                    activePressJobs.remove(node.id)
                }
                if (program.releaseOps.isNotEmpty()) {
                    activeReleaseJobs.remove(node.id)?.cancel()
                    val releaseHeld = AtomicBoolean(false)
                    activeReleaseJobs[node.id] = engineScope.launch {
                        pendingPress?.join()
                        runMacroOps(program.releaseOps, releaseHeld)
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

    private suspend fun runMacroOps(ops: List<MacroOp>, heldFlag: AtomicBoolean): Boolean {
        var didSuspend = false
        for (op in ops) {
            currentCoroutineContext().ensureActive()
            when (op) {
                is MacroOp.Click -> {
                    val (slot, gen) = allocateSlot() ?: continue
                    didSuspend = true
                    try {
                        val (sx, sy) = clampPx(op.x, op.y)
                        withContext(ioDispatcher) {
                            if (slotGeneration.get() == gen) {
                                injector.dispatchDown(slot, sx, sy)
                            }
                        }
                        delay(TAP_HOLD_MS)
                    } finally {
                        releaseSlotIfCurrent(slot, gen)
                    }
                }

                is MacroOp.MultiClick -> {
                    val allocated = mutableListOf<Triple<Int, Long, Pair<Float, Float>>>()
                    try {
                        for ((px, py) in op.points) {
                            val (slot, gen) = allocateSlot() ?: break
                            allocated.add(Triple(slot, gen, clampPx(px, py)))
                        }
                        if (allocated.isNotEmpty()) {
                            didSuspend = true
                            val downBatch = allocated.map { (slot, gen, coords) ->
                                Triple(slot, gen, coords)
                            }
                            withContext(ioDispatcher) {
                                val current = slotGeneration.get()
                                val valid = downBatch.filter { it.second == current }
                                    .map { it.first to it.third }
                                if (valid.isNotEmpty()) {
                                    injector.dispatchSimultaneousDown(valid)
                                }
                            }
                            delay(TAP_HOLD_MS)
                        }
                    } finally {
                        if (allocated.isNotEmpty()) {
                            withContext(ioDispatcher + NonCancellable) {
                                try {
                                    val current = slotGeneration.get()
                                    val validSlots = allocated.filter { it.second == current }.map { it.first }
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
                        }
                    }
                }

                is MacroOp.Slide -> {
                    val (slot, gen) = allocateSlot() ?: continue
                    didSuspend = true
                    try {
                        val (sx1, sy1) = clampPx(op.x1, op.y1)
                        val (sx2, sy2) = clampPx(op.x2, op.y2)
                        executeRawSwipeOnSlot(slot, gen, sx1, sy1, sx2, sy2, op.durationMs)
                    } finally {
                        releaseSlotIfCurrent(slot, gen)
                    }
                }

                is MacroOp.Delay -> {
                    didSuspend = true
                    delay(op.durationMs.coerceIn(1L, 15_000L))
                }

                is MacroOp.Loop -> {
                    when {
                        op.count > 0 -> {
                            repeat(op.count) {
                                currentCoroutineContext().ensureActive()
                                if (runMacroOps(op.body, heldFlag)) {
                                    didSuspend = true
                                }
                            }
                        }
                        op.count == -1 -> {
                            while (heldFlag.get() && currentCoroutineContext().isActive) {
                                val slept = runMacroOps(op.body, heldFlag)
                                if (slept) didSuspend = true
                                if (!heldFlag.get()) break
                                if (!slept) delay(SWIPE_FRAME_INTERVAL_MS)
                            }
                        }
                        op.count == -2 -> {
                            while (heldFlag.get() && currentCoroutineContext().isActive) {
                                val slept = runMacroOps(op.body, heldFlag)
                                if (slept) didSuspend = true
                                if (!slept) delay(SWIPE_FRAME_INTERVAL_MS)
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
        durationMs: Long
    ) {
        val safeDurationMs = durationMs.coerceIn(20L, 5000L)
        val steps = (safeDurationMs / SWIPE_FRAME_INTERVAL_MS).toInt().coerceIn(4, 500)
        val stepDelay = (safeDurationMs.toFloat() / steps.toFloat()).roundToInt().toLong().coerceAtLeast(4L)

        withContext(ioDispatcher) {
            if (slotGeneration.get() == gen) {
                injector.dispatchDown(slot, x1, y1)
            }
        }
        for (i in 1..steps) {
            val t = i.toFloat() / steps.toFloat()
            val curX = x1 + (x2 - x1) * t
            val curY = y1 + (y2 - y1) * t
            delay(stepDelay)
            withContext(ioDispatcher) {
                if (slotGeneration.get() == gen) {
                    injector.dispatchMove(slot, curX, curY)
                }
            }
        }
    }

    private suspend fun releaseSlotIfCurrent(slot: Int, gen: Long) {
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

    private fun clampPx(x: Float, y: Float): Pair<Float, Float> {
        val safeX = if (x.isFinite()) x else 0f
        val safeY = if (y.isFinite()) y else 0f
        val (curW, curH) = screenBoundsProvider()
        val (baseW, baseH) = profileBoundsProvider()
        val scaledX = if (baseW > 0 && baseW != curW) safeX * (curW.toFloat() / baseW.toFloat()) else safeX
        val scaledY = if (baseH > 0 && baseH != curH) safeY * (curH.toFloat() / baseH.toFloat()) else safeY
        return scaledX.coerceIn(0f, (curW - 1).coerceAtLeast(1).toFloat()) to
            scaledY.coerceIn(0f, (curH - 1).coerceAtLeast(1).toFloat())
    }

    private fun toScreenPx(normX: Float, normY: Float): Pair<Float, Float> {
        val safeX = if (normX.isFinite()) normX else 0f
        val safeY = if (normY.isFinite()) normY else 0f
        val (w, h) = screenBoundsProvider()
        return (safeX.coerceIn(0f, 1f) * w.coerceAtLeast(1).toFloat()) to
            (safeY.coerceIn(0f, 1f) * h.coerceAtLeast(1).toFloat())
    }

    private fun launchRemapTargetDown(nodeId: String, target: TargetPoint) {
        releaseRemapSlot(nodeId)
        val (slot, gen) = allocateSlot() ?: return
        val (sx, sy) = toScreenPx(target.x, target.y)
        heldRemapSlots.put(nodeId, slot to gen)?.let { (oldSlot, oldGen) ->
            releaseSlotPairAsync(oldSlot, oldGen)
        }
        engineScope.launch(ioDispatcher) {
            try {
                if (slotGeneration.get() == gen) {
                    injector.dispatchDown(slot, sx, sy)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "dispatchDown failed for slot $slot: ${e.message}")
            }
        }
    }

    private fun releaseSlotPairAsync(slot: Int, gen: Long) {
        engineScope.launch(ioDispatcher) {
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
        }
    }

    private fun releaseRemapSlot(nodeId: String) {
        val (slot, gen) = heldRemapSlots.remove(nodeId) ?: return
        releaseSlotPairAsync(slot, gen)
    }

    private fun cancelNodeJobs(nodeId: String) {
        activePressJobs.remove(nodeId)?.cancel()
        activeReleaseJobs.remove(nodeId)?.cancel()
    }

    private fun allocateSlot(): Pair<Int, Long>? {
        synchronized(slotLock) {
            val gen = slotGeneration.get()
            for (i in slotInUse.indices) {
                if (!slotInUse[i]) {
                    slotInUse[i] = true
                    return i to gen
                }
            }
        }
        Log.w(TAG, "All ${slotInUse.size} virtual touch slots are currently busy")
        return null
    }

    private fun freeSlot(slot: Int, expectedGen: Long) {
        synchronized(slotLock) {
            if (slot in slotInUse.indices && slotGeneration.get() == expectedGen) {
                slotInUse[slot] = false
            }
        }
    }

    fun cancelAll() {
        if (isDestroyed.get()) return
        heldFlags.values.forEach { it.set(false) }
        heldFlags.clear()
        activePressJobs.keys.toList().forEach { id -> activePressJobs.remove(id)?.cancel() }
        activeReleaseJobs.keys.toList().forEach { id -> activeReleaseJobs.remove(id)?.cancel() }
        heldRemapSlots.clear()
        synchronized(slotLock) {
            slotGeneration.incrementAndGet()
            slotInUse.fill(false)
        }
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

    fun destroy() {
        if (!isDestroyed.compareAndSet(false, true)) return
        heldFlags.values.forEach { it.set(false) }
        heldFlags.clear()
        activePressJobs.keys.toList().forEach { id -> activePressJobs.remove(id)?.cancel() }
        activeReleaseJobs.keys.toList().forEach { id -> activeReleaseJobs.remove(id)?.cancel() }
        heldRemapSlots.clear()
        orderIndices.clear()
        macroProgramCache.clear()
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
