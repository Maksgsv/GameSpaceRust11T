package com.agate.gamebooster.service

import com.agate.gamebooster.model.TelemetryData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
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

    @Test
    fun scopedFrameDumpPatternPrefersExactEscapedLayerName() {
        val layer = "SurfaceView[com.miHoYo.GenshinImpact/Activity]#0"
        assertEquals(
            """SurfaceView\[com\.miHoYo\.GenshinImpact/Activity\]#0""",
            TelemetryCollector.buildScopedFrameDumpPattern(layer, "com.miHoYo.GenshinImpact")
        )
        assertEquals(
            """(com\.miHoYo\.GenshinImpact|SurfaceView)""",
            TelemetryCollector.buildScopedFrameDumpPattern(null, "com.miHoYo.GenshinImpact")
        )
    }

    @Test
    fun parseLatencyOutputMarksAllZeroBlastRowsUnsupportedAndCountsValidFrames() {
        val nowNs = 10_000_000_000L
        val emptyResult = TelemetryCollector.parseLatencyOutput(listOf("8333333"), nowNs)
        assertEquals(0, emptyResult.fps)
        assertTrue(emptyResult.markUnsupported)

        // Android 12-14 BLAST layer emitting 128 lines of 0\t0\t0 must trigger backoff.
        val allZeroRows = listOf("8333333") + List(128) { "0\t0\t0" }
        val blastResult = TelemetryCollector.parseLatencyOutput(allZeroRows, nowNs)
        assertEquals(0, blastResult.fps)
        assertTrue(blastResult.markUnsupported)

        // 60 frames inside the trailing 1-second window.
        val validRows = listOf("16666666") + (1..60).map { i ->
            val ts = nowNs - i * 16_000_000L
            "${ts - 1_000_000L}\t$ts\t${ts + 1_000_000L}"
        }
        val validResult = TelemetryCollector.parseLatencyOutput(validRows, nowNs)
        assertEquals(60, validResult.fps)
        assertFalse(validResult.markUnsupported)

        // Valid but idle/stale frame older than 1.2s does NOT mark layer unsupported.
        val staleTs = nowNs - 2_000_000_000L
        val staleRows = listOf("16666666", "$staleTs\t$staleTs\t$staleTs", "0\t0\t0")
        val staleResult = TelemetryCollector.parseLatencyOutput(staleRows, nowNs)
        assertEquals(0, staleResult.fps)
        assertFalse(staleResult.markUnsupported)
    }

    @Test
    fun computeFrameDumpFpsRetainsPreviousFpsUnder400MsAndClampsValidDelta() {
        // dtMs < 400ms must retain previousFps instead of flashing 0.
        val shortDt = TelemetryCollector.computeFrameDumpFps(
            currentMaxFrame = 120L,
            nowMs = 1_250L,
            lastFrameCount = 100L,
            lastSampleTimeMs = 1_000L,
            previousFps = 90
        )
        assertEquals(90, shortDt.fps)
        assertEquals(90, shortDt.nextCurrentFps)
        assertEquals(100L, shortDt.nextLastFrameCount)
        assertEquals(1_000L, shortDt.nextLastSampleTimeMs)

        // Normal 1000ms delta with 60 frames -> 60 FPS.
        val normalDt = TelemetryCollector.computeFrameDumpFps(
            currentMaxFrame = 160L,
            nowMs = 2_000L,
            lastFrameCount = 100L,
            lastSampleTimeMs = 1_000L,
            previousFps = 90
        )
        assertEquals(60, normalDt.fps)
        assertEquals(60, normalDt.nextCurrentFps)
        assertEquals(160L, normalDt.nextLastFrameCount)

        // Stale > 4000ms resets baseline and returns 0.
        val staleDt = TelemetryCollector.computeFrameDumpFps(
            currentMaxFrame = 500L,
            nowMs = 8_000L,
            lastFrameCount = 160L,
            lastSampleTimeMs = 2_000L,
            previousFps = 60
        )
        assertEquals(0, staleDt.fps)
        assertEquals(500L, staleDt.nextLastFrameCount)
    }

    @Test
    fun resolveThrottlingDisabledUsesThermalBypassActiveAndRespectsTripFlag() {
        val tuningOnlyJson = JSONObject("""{"tuningActive":true,"thermalBypassActive":false}""")
        assertFalse(
            TelemetryCollector.resolveThrottlingDisabled(
                statusJson = tuningOnlyJson,
                sessionThermalBypassApplied = true,
                isThermalBypassTripped = false
            )
        )
        val bypassJson = JSONObject("""{"tuningActive":true,"thermalBypassActive":true}""")
        assertTrue(
            TelemetryCollector.resolveThrottlingDisabled(
                statusJson = bypassJson,
                sessionThermalBypassApplied = false,
                isThermalBypassTripped = false
            )
        )
        assertFalse(
            TelemetryCollector.resolveThrottlingDisabled(
                statusJson = bypassJson,
                sessionThermalBypassApplied = true,
                isThermalBypassTripped = true
            )
        )
        assertTrue(
            TelemetryCollector.resolveThrottlingDisabled(
                statusJson = null,
                sessionThermalBypassApplied = true,
                isThermalBypassTripped = false
            )
        )
        assertFalse(
            TelemetryCollector.resolveThrottlingDisabled(
                statusJson = null,
                sessionThermalBypassApplied = true,
                isThermalBypassTripped = true
            )
        )
    }
}
