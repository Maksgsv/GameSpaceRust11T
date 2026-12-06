package com.agate.gamebooster.mapping

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

class TouchEngineTest {

    private class RecordingInjector : TouchInjector {
        override val maxSlots: Int = 10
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

    private fun waitUntil(timeoutMs: Long = 1500L, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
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
    fun orderModeCyclesTargetsSequentially() {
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
            assertTrue(waitUntil { injector.events.any { it.startsWith("UP:") } })

            engine.onTriggerTouch(node, MotionEvent.ACTION_DOWN)
            assertTrue(waitUntil { injector.events.any { it.contains(":800:800") } })
            engine.onTriggerTouch(node, MotionEvent.ACTION_UP)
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
}
