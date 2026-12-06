package com.agate.gamebooster.service

import com.agate.gamebooster.model.TelemetryData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TelemetryCollectorTest {

    @Test
    fun unwrapLayerNameStripsRequestedLayerStateMetadata() {
        assertEquals(
            "SurfaceView[com.example.game/Activity]#1",
            TelemetryCollector.unwrapLayerName(
                "RequestedLayerState{SurfaceView[com.example.game/Activity]#1 parentId=42 relativeParentId=-1 z=0}"
            )
        )
        assertEquals(
            "SurfaceView[com.tencent.ig/com.epicgames.ue4.SplashActivity]#0",
            TelemetryCollector.unwrapLayerName("  SurfaceView[com.tencent.ig/com.epicgames.ue4.SplashActivity]#0  ")
        )
        assertEquals("", TelemetryCollector.unwrapLayerName("   "))
    }

    @Test
    fun isRenderableGameLayerFiltersNonGameWindows() {
        assertFalse(TelemetryCollector.isRenderableGameLayer(""))
        assertFalse(TelemetryCollector.isRenderableGameLayer("Background for Window"))
        assertFalse(TelemetryCollector.isRenderableGameLayer("ActivityRecord{123 u0 pkg}"))
        assertFalse(TelemetryCollector.isRenderableGameLayer("Wallpaper BBQ wrapper#0"))
        assertFalse(TelemetryCollector.isRenderableGameLayer("Splash Screen com.game#0"))
        assertFalse(TelemetryCollector.isRenderableGameLayer("SnapshotStartingWindow for task"))
        assertTrue(TelemetryCollector.isRenderableGameLayer("SurfaceView[com.miHoYo.GenshinImpact/Activity]#0"))
    }

    @Test
    fun sanitizesNonFiniteFloatAndDoubleValues() {
        assertEquals(0f, TelemetryCollector.sanitizeFiniteFloat(Double.NaN), 0.0001f)
        assertEquals(12.5f, TelemetryCollector.sanitizeFiniteFloat(Double.POSITIVE_INFINITY, 12.5f), 0.0001f)
        assertEquals(0f, TelemetryCollector.sanitizeFiniteFloat(Double.NEGATIVE_INFINITY), 0.0001f)
        assertEquals(41.2f, TelemetryCollector.sanitizeFiniteFloat(41.2), 0.0001f)

        assertEquals(0.0, TelemetryCollector.sanitizeFiniteDouble(Double.NaN), 0.0001)
        assertEquals(-1.0, TelemetryCollector.sanitizeFiniteDouble(Double.POSITIVE_INFINITY, -1.0), 0.0001)
        assertEquals(3_850_000.0, TelemetryCollector.sanitizeFiniteDouble(3_850_000.0), 0.0001)
    }

    @Test
    fun pollingLoopSurvivesTransientSampleExceptionAndStopsCleanly() {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val calls = AtomicInteger(0)
        val collector = TelemetryCollector(scope) {
            val n = calls.incrementAndGet()
            if (n == 1) {
                throw IllegalStateException("Transient sysfs failure")
            }
            TelemetryData(fps = 60, frameTimeMs = 16.67f, cpuTemp = 45.5f)
        }

        try {
            collector.start(intervalMs = 25L)
            val deadline = System.currentTimeMillis() + 2500L
            while (System.currentTimeMillis() < deadline && collector.telemetry.value.fps != 60) {
                Thread.sleep(15L)
            }
            assertEquals(60, collector.telemetry.value.fps)
            assertTrue(calls.get() >= 2)
            collector.stop()
            val afterStopCalls = calls.get()
            Thread.sleep(60L)
            assertTrue(calls.get() <= afterStopCalls + 1)
        } finally {
            collector.stop()
            scope.cancel()
        }
    }

    @Test
    fun buildPosixEreSurfacePatternEscapesMetacharactersWithoutJavaQuotes() {
        assertEquals("SurfaceView", TelemetryCollector.buildPosixEreSurfacePattern(null))
        assertEquals("SurfaceView", TelemetryCollector.buildPosixEreSurfacePattern("   "))

        val genshin = TelemetryCollector.buildPosixEreSurfacePattern("com.miHoYo.GenshinImpact")
        assertEquals("""(com\.miHoYo\.GenshinImpact|SurfaceView)""", genshin)
        assertFalse(genshin.contains("\\Q"))
        assertFalse(genshin.contains("\\E"))

        val tricky = TelemetryCollector.buildPosixEreSurfacePattern("com.a\$b+c[0](x)")
        assertEquals("""(com\.a\${'$'}b\+c\[0\]\(x\)|SurfaceView)""", tricky)
    }
}
