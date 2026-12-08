package com.agate.gamebooster.mapping

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class TouchEngineTest {

    private class RecordingInjector(override val maxSlots: Int = 10) : TouchInjector {
        val events = CopyOnWriteArrayList<String>()

        override fun prepare(): Boolean {
            events.add("PREPARE")
            return true
        }

        override fun dispatchDown(pointerId: Int, screenX: Float, screenY: Float) {
            events.add("DOWN:$pointerId:${screenX.toInt()}:${screenY.toInt()}")
        }

        override fun dispatchMove(pointerId: Int, screenX: Float, screenY: Float) {
            events.add("MOVE:$pointerId:${screenX.toInt()}:${screenY.toInt()}")
        }

        override fun dispatchUp(pointerId: Int) {
            events.add("UP:$pointerId")
        }

        override fun releaseAll() {
            events.add("RELEASE_ALL")
        }

        override fun shutdown() {
            events.add("SHUTDOWN")
        }
    }

    private fun waitUntil(timeoutMs: Long = 2000L, predicate: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (predicate()) return true
            Thread.sleep(10L)
        }
        return predicate()
    }

    @Test
    fun swipeDispatchesSingleUpEventWithoutDuplicateRelease() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 2400 to 1080 }
        )
        try {
            val node = MappingNodeConfig(
                id = "swipe1",
                mode = ActionMode.SWIPE,
                swipeDurationMs = 40L,
                targets = listOf(TargetPoint(x = 0.25f, y = 0.5f), TargetPoint(x = 0.75f, y = 0.5f))
            )
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.startsWith("UP:") } })
            Thread.sleep(40L)
            val downs = injector.events.count { it.startsWith("DOWN:") }
            val ups = injector.events.count { it.startsWith("UP:") }
            val moves = injector.events.count { it.startsWith("MOVE:") }
            assertEquals(1, downs)
            assertEquals(1, ups)
            assertTrue(moves >= 4)
            assertEquals(0, engine.activeSlotCount())
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun multiplyRepeatsBalancedDownUpWithoutDuplicateUpOnRelease() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 1000 to 1000 }
        )
        try {
            val node = MappingNodeConfig(
                id = "rapid1",
                mode = ActionMode.MULTIPLY,
                rapidFireIntervalMs = 40L,
                targets = listOf(TargetPoint(x = 0.5f, y = 0.5f))
            )
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.count { it.startsWith("UP:") } >= 2 })
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { engine.activeSlotCount() == 0 })
            Thread.sleep(60L)

            val downs = injector.events.count { it.startsWith("DOWN:") }
            val ups = injector.events.count { it.startsWith("UP:") }
            assertTrue(downs >= 2)
            assertEquals("Expected balanced DOWN/UP without duplicate UP", downs, ups)
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun rapidPreStartCancellationDoesNotLeakSlots() {
        val injector = RecordingInjector(maxSlots = 4)
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 1000 to 1000 }
        )
        try {
            val rapid = MappingNodeConfig(
                id = "rapid_leak",
                mode = ActionMode.MULTIPLY,
                rapidFireIntervalMs = 80L,
                targets = listOf(TargetPoint(x = 0.3f, y = 0.3f))
            )
            val swipe = MappingNodeConfig(
                id = "swipe_leak",
                mode = ActionMode.SWIPE,
                swipeDurationMs = 120L,
                targets = listOf(TargetPoint(x = 0.2f, y = 0.2f), TargetPoint(x = 0.8f, y = 0.8f))
            )
            repeat(40) {
                engine.onTriggerTouch(rapid, MotionEvent.ACTION_DOWN)
                engine.onTriggerTouch(rapid, MotionEvent.ACTION_UP)
                engine.onTriggerTouch(swipe, MotionEvent.ACTION_DOWN)
                engine.onTriggerTouch(swipe, MotionEvent.ACTION_CANCEL)
            }
            assertTrue(waitUntil { engine.activeSlotCount() == 0 })

            val remap = MappingNodeConfig(
                id = "remap_check",
                mode = ActionMode.TOUCH_REMAP,
                targets = listOf(TargetPoint(x = 0.5f, y = 0.5f))
            )
            injector.events.clear()
            engine.onTriggerTouch(remap, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.contains("DOWN:0:500:500") })
            engine.onTriggerTouch(remap, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { engine.activeSlotCount() == 0 })
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun cancelAllAndPauseInjectionCancelReleasedMacroPressJobs() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 2400 to 1080 }
        )
        try {
            val node = MappingNodeConfig(
                id = "orphan1",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = """
                    click 100 100
                    delay 120
                    click 200 200
                    delay 120
                    click 300 300
                """.trimIndent()
            )
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":100:100") } })
            // Release while pressOps is still running (previously orphaned the job!).
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            engine.pauseInjection()
            assertTrue(waitUntil { injector.events.contains("SHUTDOWN") })

            val shutdownIdx = injector.events.indexOfLast { it == "SHUTDOWN" }
            Thread.sleep(320L)
            val afterShutdown = injector.events.drop(shutdownIdx + 1)
            assertTrue("Ghost touches after pauseInjection: $afterShutdown", afterShutdown.none { it.startsWith("DOWN:") })
            assertTrue(injector.events.none { it.contains(":300:300") })
            assertEquals(0, engine.activeSlotCount())

            // Touches while paused must be ignored until prepareAsync() resumes injection.
            val beforeTapCount = injector.events.size
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            Thread.sleep(50L)
            assertEquals(beforeTapCount, injector.events.size)

            engine.prepareAsync()
            assertTrue(waitUntil { injector.events.contains("PREPARE") })
            assertFalse(engine.isPaused())
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun actionCancelAndStrayUpDoNotRunMacroReleaseOps() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 2400 to 1080 }
        )
        try {
            val node = MappingNodeConfig(
                id = "macro_rel",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = """
                    click 100 100
                    delay 200
                    release
                    click 900 900
                """.trimIndent()
            )
            // 1. Stray ACTION_UP with no prior ACTION_DOWN.
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            Thread.sleep(60L)
            assertTrue(injector.events.none { it.contains(":900:900") })

            // 2. ACTION_DOWN followed by ACTION_CANCEL must cancel press and skip releaseOps.
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":100:100") } })
            engine.onTriggerTouch(node, MotionEvent.ACTION_CANCEL)
            Thread.sleep(100L)
            assertTrue(injector.events.none { it.contains(":900:900") })

            // 3. ACTION_DOWN -> cancelAll() -> ACTION_UP must skip releaseOps.
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.count { it.contains(":100:100") } >= 2 })
            engine.cancelAll()
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            Thread.sleep(100L)
            assertTrue(injector.events.none { it.contains(":900:900") })
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun refusesToExecuteSyntacticallyInvalidMacroScript() {
        val injector = RecordingInjector()
        val reportedErrors = CopyOnWriteArrayList<String>()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 2400 to 1080 }
        ).apply {
            setErrorListener { reportedErrors.add(it) }
        }
        try {
            val broken = MappingNodeConfig(
                id = "bad_macro",
                label = "K9",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = """
                    dely 200
                    click 100 100
                    release
                    click 500 500
                """.trimIndent()
            )
            engine.onTriggerTouch(broken, MotionEvent.ACTION_DOWN)
            engine.onTriggerTouch(broken, MotionEvent.ACTION_UP)
            Thread.sleep(80L)
            assertTrue(injector.events.none { it.startsWith("DOWN:") })
            assertTrue(reportedErrors.any { it.contains("K9") })
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun macroLoopMinusOneCancelsImmediatelyAndRunsReleaseAfterCleanup() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 2400 to 1080 }
        )
        try {
            val node = MappingNodeConfig(
                id = "hold_imm",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = """
                    loop -1
                    click 120 120
                    delay 5000
                    endloop
                    release
                    click 880 880
                """.trimIndent()
            )
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":120:120") } })
            val releaseStartNs = System.nanoTime()
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { injector.events.any { it.contains(":880:880") } })
            val releaseElapsedMs = (System.nanoTime() - releaseStartNs) / 1_000_000L
            assertTrue("Expected loop -1 to cancel well before 5000ms delay, took ${releaseElapsedMs}ms", releaseElapsedMs < 1500L)

            val snapshot = injector.events.toList()
            val relIdx = snapshot.indexOfFirst { it.contains(":880:880") }
            val priorUpIdx = snapshot.subList(0, relIdx).indexOfLast { it.startsWith("UP:") }
            assertTrue("Release click must happen after press slot UP cleanup", priorUpIdx in 0 until relIdx)
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun macroFiniteLoopEmptyLoopSlideAndSlotExhaustion() {
        val injector = RecordingInjector(maxSlots = 1)
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 1000 to 1000 }
        )
        try {
            val finiteNode = MappingNodeConfig(
                id = "loop_n",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = "loop 3\nclick 150 150\nendloop"
            )
            engine.onTriggerTouch(finiteNode, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.count { it.startsWith("UP:") } == 3 })
            assertEquals(3, injector.events.count { it.contains(":150:150") })

            injector.events.clear()
            val emptyLoopNode = MappingNodeConfig(
                id = "loop_empty",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = "loop 1000\nendloop\nclick 300 300"
            )
            engine.onTriggerTouch(emptyLoopNode, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":300:300") } })
            assertTrue(waitUntil { engine.activeSlotCount() == 0 })

            injector.events.clear()
            val slideNode = MappingNodeConfig(
                id = "macro_slide",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = "slide 100 200 700 200 40"
            )
            engine.onTriggerTouch(slideNode, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.startsWith("UP:") } })
            assertEquals(1, injector.events.count { it.startsWith("DOWN:") })
            assertTrue(injector.events.count { it.startsWith("MOVE:") } >= 4)
            assertEquals(1, injector.events.count { it.startsWith("UP:") })

            // Hold the only slot with TOUCH_REMAP, run macro click loop -> yields cleanly without hanging.
            val blocker = MappingNodeConfig(
                id = "blocker",
                mode = ActionMode.TOUCH_REMAP,
                targets = listOf(TargetPoint(x = 0.1f, y = 0.1f))
            )
            engine.onTriggerTouch(blocker, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { engine.activeSlotCount() == 1 })
            val starved = MappingNodeConfig(
                id = "starved",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = "loop 4\nclick 400 400\nendloop"
            )
            engine.onTriggerTouch(starved, MotionEvent.ACTION_DOWN)
            Thread.sleep(50L)
            engine.onTriggerTouch(blocker, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { engine.activeSlotCount() == 0 })
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun macroLoopMinusTwoRunsReleaseOpsSequentiallyAfterPressCompletes() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 2400 to 1080 }
        )
        try {
            val node = MappingNodeConfig(
                id = "macro1",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = """
                    loop -2
                    click 100 100
                    delay 60
                    endloop
                    release
                    click 900 900
                """.trimIndent()
            )
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":100:100") } })
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { injector.events.any { it.contains(":900:900") } })
            Thread.sleep(50L)

            val snapshot = Collections.unmodifiableList(injector.events.toList())
            val firstReleaseDownIdx = snapshot.indexOfFirst { it.contains(":900:900") }
            assertTrue(firstReleaseDownIdx > 0)
            val lastPressUpIdx = snapshot.subList(0, firstReleaseDownIdx).indexOfLast { it.startsWith("UP:") }
            assertTrue(lastPressUpIdx in 0 until firstReleaseDownIdx)
            assertTrue(snapshot.drop(firstReleaseDownIdx).none { it.contains(":100:100") })
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun orderModeCyclesTargetsSequentiallyAndResetsOnCancelAll() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 1000 to 1000 }
        )
        try {
            val node = MappingNodeConfig(
                id = "order1",
                mode = ActionMode.ORDER,
                targets = listOf(TargetPoint(x = 0.2f, y = 0.2f), TargetPoint(x = 0.8f, y = 0.8f))
            )
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":200:200") } })
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { injector.events.count { it.startsWith("UP:") } == 1 })

            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":800:800") } })
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { injector.events.count { it.startsWith("UP:") } == 2 })

            // Press once (index advances to 1), then cancelAll() resets sequence back to index 0 (200:200).
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.count { it.contains(":200:200") } == 2 })
            engine.cancelAll()
            assertTrue(waitUntil { injector.events.contains("RELEASE_ALL") })
            injector.events.clear()

            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":200:200") } })
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { injector.events.count { it.startsWith("UP:") } == 1 })
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun clampPxScalesAcrossProfileAndScreenBounds() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 1200 to 540 },
            profileBoundsProvider = { 2400 to 1080 }
        )
        try {
            val (sx, sy) = engine.clampPx(1200f, 540f)
            assertEquals(600f, sx, 0.01f)
            assertEquals(270f, sy, 0.01f)

            val (clampedX, clampedY) = engine.clampPx(9999f, -50f)
            assertEquals(1199f, clampedX, 0.01f)
            assertEquals(0f, clampedY, 0.01f)

            val (nanX, nanY) = engine.clampPx(Float.NaN, Float.POSITIVE_INFINITY)
            assertEquals(0f, nanX, 0.01f)
            assertEquals(0f, nanY, 0.01f)
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun sanitizesNonFiniteTargetCoordinatesWithoutCrashing() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 2400 to 1080 }
        )
        try {
            val node = MappingNodeConfig(
                id = "nan1",
                mode = ActionMode.TOUCH_REMAP,
                targets = listOf(TargetPoint(x = Float.NaN, y = Float.POSITIVE_INFINITY))
            )
            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.startsWith("DOWN:") } })
            assertTrue(injector.events.any { it.endsWith(":0:0") })
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
            assertTrue(waitUntil { injector.events.any { it.startsWith("UP:") } })
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun ignoresTouchEventsAfterDestroy() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 2400 to 1080 }
        )
        engine.destroy()
        assertTrue(waitUntil { injector.events.contains("SHUTDOWN") })

        val node = MappingNodeConfig(
            id = "dead1",
            mode = ActionMode.TOUCH_REMAP,
            targets = listOf(TargetPoint(x = 0.5f, y = 0.5f))
        )
        engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
        engine.cancelAll()
        Thread.sleep(60L)
        assertTrue(injector.events.none { it.startsWith("DOWN:") || it == "RELEASE_ALL" })
    }

    @Test
    fun hasImmediateHoldLoopDetectsTopLevelAndNestedHoldLoops() {
        val injector = RecordingInjector()
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 1000 to 1000 }
        )
        try {
            val clickOp = MacroOp.Click(100f, 100f)
            assertTrue(engine.hasImmediateHoldLoop(listOf(MacroOp.Loop(-1, listOf(clickOp)))))
            assertTrue(
                engine.hasImmediateHoldLoop(
                    listOf(MacroOp.Loop(2, listOf(MacroOp.Loop(-1, listOf(clickOp)))))
                )
            )
            assertFalse(engine.hasImmediateHoldLoop(listOf(MacroOp.Loop(2, listOf(clickOp)))))
            assertFalse(engine.hasImmediateHoldLoop(listOf(MacroOp.Loop(-2, listOf(clickOp)))))
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun freesSlotsWhenInjectorThrowsOnUp() {
        val upFailures = AtomicInteger(0)
        val simUpFailures = AtomicInteger(0)
        val events = CopyOnWriteArrayList<String>()
        val flakyInjector = object : TouchInjector {
            override val maxSlots: Int = 2

            override fun prepare(): Boolean = true

            override fun dispatchDown(pointerId: Int, screenX: Float, screenY: Float) {
                events.add("DOWN:$pointerId")
            }

            override fun dispatchMove(pointerId: Int, screenX: Float, screenY: Float) {
                events.add("MOVE:$pointerId")
            }

            override fun dispatchUp(pointerId: Int) {
                upFailures.incrementAndGet()
                throw RuntimeException("simulated uinput failure")
            }

            override fun dispatchSimultaneousUp(pointerIds: List<Int>) {
                simUpFailures.incrementAndGet()
                throw RuntimeException("simulated uinput failure")
            }

            override fun dispatchSimultaneousDown(pointers: List<Pair<Int, Pair<Float, Float>>>) {
                events.add("SIMULTANEOUS_DOWN:${pointers.size}")
            }

            override fun releaseAll() {}

            override fun shutdown() {}
        }

        val engine = TouchEngine(
            injector = flakyInjector,
            screenBoundsProvider = { 1000 to 1000 }
        )
        try {
            val swipeNode = MappingNodeConfig(
                id = "swipe_flaky",
                mode = ActionMode.SWIPE,
                swipeDurationMs = 25L,
                targets = listOf(TargetPoint(x = 0.2f, y = 0.2f), TargetPoint(x = 0.8f, y = 0.8f))
            )
            repeat(4) { attempt ->
                engine.onTriggerTouch(swipeNode, MotionEvent.ACTION_DOWN)
                assertTrue(waitUntil { upFailures.get() >= attempt + 1 })
                Thread.sleep(25L)
            }
            assertEquals(4, events.count { it.startsWith("DOWN:") })

            val multiNode = MappingNodeConfig(
                id = "macro_flaky",
                mode = ActionMode.MULTI_TOUCH_MACRO,
                macroScript = "multiclick 100 100 200 200"
            )
            repeat(4) { attempt ->
                engine.onTriggerTouch(multiNode, MotionEvent.ACTION_DOWN)
                assertTrue(waitUntil { simUpFailures.get() >= attempt + 1 })
                Thread.sleep(25L)
            }
            assertEquals(4, events.count { it == "SIMULTANEOUS_DOWN:2" })
        } finally {
            engine.destroy()
        }
    }

    @Test
    fun missingTargetsAndRepeatedDestroyDoNotLeakSlotsOrThrow() {
        val injector = RecordingInjector(maxSlots = 2)
        val engine = TouchEngine(
            injector = injector,
            screenBoundsProvider = { 1080 to 2400 }
        )
        try {
            val emptyRemap = MappingNodeConfig(id = "er", mode = ActionMode.TOUCH_REMAP, targets = emptyList())
            val oneTargetSwipe = MappingNodeConfig(
                id = "es",
                mode = ActionMode.SWIPE,
                targets = listOf(TargetPoint(x = 0.2f, y = 0.2f))
            )
            val emptyOrder = MappingNodeConfig(id = "eo", mode = ActionMode.ORDER, targets = emptyList())

            for (n in listOf(emptyRemap, oneTargetSwipe, emptyOrder)) {
                engine.onTriggerTouch(n, MotionEvent.ACTION_DOWN)
                engine.onTriggerTouch(n, MotionEvent.ACTION_UP)
            }
            Thread.sleep(40L)
            assertEquals(0, engine.activeSlotCount())
            assertTrue(injector.events.none { it.startsWith("DOWN:") })
        } finally {
            engine.destroy()
            // Second destroy must be a clean no-op
            engine.destroy()
        }
    }
}
