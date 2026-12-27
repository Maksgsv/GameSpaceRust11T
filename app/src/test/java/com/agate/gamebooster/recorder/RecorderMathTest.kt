package com.agate.gamebooster.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

class RecorderMathTest {

    // ── Aspect-preserving 16-pixel alignment math ────────────────────────────

    @Test
    fun computeAlignedDimensions_agateLandscapeAndPortrait_exact20x9() {
        val landscape = RecorderMath.computeAlignedDimensions(2400, 1080, 1280)
        assertEquals(VideoDimensions(1280, 576), landscape)
        assertAlignedWithinCap(landscape, 1280)

        val portrait = RecorderMath.computeAlignedDimensions(1080, 2400, 1280)
        assertEquals(VideoDimensions(576, 1280), portrait)
        assertAlignedWithinCap(portrait, 1280)
    }

    @Test
    fun computeAlignedDimensions_16by9VariousMaxDims_preservesAspectAndAligns16() {
        val hd = RecorderMath.computeAlignedDimensions(1920, 1080, 1280)
        assertEquals(VideoDimensions(1280, 720), hd)
        assertAlignedWithinCap(hd, 1280)

        val portrait720 = RecorderMath.computeAlignedDimensions(1080, 1920, 720)
        assertEquals(VideoDimensions(400, 720), portrait720)
        assertAlignedWithinCap(portrait720, 720)
    }

    @Test
    fun computeAlignedDimensions_fullHdAlignsHeightToMultipleOf16() {
        // 1920x1080: 1080 / 16 = 67.5 -> alignNearest16 = 68 * 16 = 1088
        val fhd = RecorderMath.computeAlignedDimensions(1920, 1080, 1920)
        assertEquals(1920, fhd.width)
        assertEquals(1088, fhd.height)
        assertAlignedWithinCap(fhd, 1920)
    }

    @Test
    fun computeAlignedDimensions_oddAspectRatioAndNon16MaxDim_neverExceedsCap() {
        val phone195 = RecorderMath.computeAlignedDimensions(1080, 2340, 1280)
        assertEquals(VideoDimensions(592, 1280), phone195)
        assertAlignedWithinCap(phone195, 1280)

        val aspectSrc = 1080.0 / 2340.0
        val aspectOut = phone195.width.toDouble() / phone195.height.toDouble()
        assertTrue("Aspect ratio drift too high: $aspectSrc vs $aspectOut", abs(aspectSrc - aspectOut) < 0.01)

        val nonMultipleCap = RecorderMath.computeAlignedDimensions(2000, 2000, 1000)
        assertEquals(VideoDimensions(992, 992), nonMultipleCap)
        assertAlignedWithinCap(nonMultipleCap, 1000)
    }

    @Test
    fun computeAlignedDimensions_doesNotUpscaleSmallDisplay() {
        val small = RecorderMath.computeAlignedDimensions(720, 1280, 1920)
        assertEquals(VideoDimensions(720, 1280), small)
        assertAlignedWithinCap(small, 1920)
    }

    @Test
    fun computeAlignedDimensions_invalidSourceFallsBackTo1080x2400() {
        val invalid = RecorderMath.computeAlignedDimensions(0, -100, 1280)
        assertEquals(VideoDimensions(576, 1280), invalid)
        assertAlignedWithinCap(invalid, 1280)
    }

    // ── PTS normalization & audio PTS tracker ────────────────────────────────

    @Test
    fun ptsNormalizer_sharedClockDomain_preservesAvOffsetAndMonotonicity() {
        val normalizer = PtsNormalizer()
        val t0 = 5_000_000_000L

        assertEquals(0L, normalizer.normalize(trackKey = 0, rawPtsUs = t0, wallNowUs = t0))
        // Audio starts 45ms after video -> preserves exact 45_000us offset
        assertEquals(45_000L, normalizer.normalize(trackKey = 1, rawPtsUs = t0 + 45_000L, wallNowUs = t0 + 45_000L))
        // Video next frame at +16.667ms
        assertEquals(16_667L, normalizer.normalize(trackKey = 0, rawPtsUs = t0 + 16_667L, wallNowUs = t0 + 16_667L))
        // Duplicate or slightly backward video PTS gets strictly incremented by 1us
        assertEquals(16_668L, normalizer.normalize(trackKey = 0, rawPtsUs = t0 + 16_667L, wallNowUs = t0 + 17_000L))
        assertEquals(16_669L, normalizer.normalize(trackKey = 0, rawPtsUs = t0 + 10_000L, wallNowUs = t0 + 18_000L))
    }

    @Test
    fun ptsNormalizer_earlierThanBaseClampsToZeroThenMonotonic() {
        val normalizer = PtsNormalizer(initialBaseUs = 1_000_000L)
        assertEquals(0L, normalizer.normalize(trackKey = 1, rawPtsUs = 950_000L, wallNowUs = 1_000_000L))
        assertEquals(1L, normalizer.normalize(trackKey = 1, rawPtsUs = 980_000L, wallNowUs = 1_000_000L))
        assertEquals(20_000L, normalizer.normalize(trackKey = 1, rawPtsUs = 1_020_000L, wallNowUs = 1_020_000L))
    }

    @Test
    fun ptsNormalizer_differentClockDomain_reanchorsAudioUsingWallElapsed() {
        val normalizer = PtsNormalizer()
        val wallStart = 8_000_000_000L

        // Hardware video encoder outputs 0-based timestamps while audio uses CLOCK_MONOTONIC (~8000s)
        assertEquals(0L, normalizer.normalize(trackKey = 0, rawPtsUs = 0L, wallNowUs = wallStart))
        assertEquals(
            25_000L,
            normalizer.normalize(trackKey = 1, rawPtsUs = wallStart + 25_000L, wallNowUs = wallStart + 25_000L)
        )
        assertEquals(
            46_333L,
            normalizer.normalize(trackKey = 1, rawPtsUs = wallStart + 46_333L, wallNowUs = wallStart + 46_333L)
        )
    }

    @Test
    fun audioPtsTracker_continuousAndSilentGapResync() {
        val tracker = AudioPtsTracker(sampleRateHz = 48_000, bytesPerFrame = 4)
        val chunkBytes = 4096 // 1024 samples = 21_333 us
        val t0 = 10_000_000L

        val p0 = tracker.nextChunkPtsUs(chunkBytes, t0 + 21_333L)
        assertEquals(t0, p0)

        // Small jitter (+3ms) stays locked to exact sample cadence (zero jitter)
        val p1 = tracker.nextChunkPtsUs(chunkBytes, t0 + 45_000L)
        assertEquals(t0 + 21_333L, p1)

        // Long silent pause (+2.0s) resyncs to wall clock so audio stays locked to video
        val tAfterPause = t0 + 2_000_000L
        val p2 = tracker.nextChunkPtsUs(chunkBytes, tAfterPause + 21_333L)
        assertEquals(tAfterPause, p2)
    }

    // ── Muxer readiness & stop state machine ─────────────────────────────────

    @Test
    fun muxerStateMachine_videoOnly_startsImmediatelyOnVideoFormat() {
        val sm = MuxerStateMachine(audioExpected = false)
        assertFalse(sm.started)
        assertTrue(sm.audioDisabled)

        assertEquals(MuxerTransition.START_NOW, sm.onVideoFormatReady(nowMs = 100L))
        assertTrue(sm.started)
        assertEquals(MuxerTransition.ALREADY_STARTED, sm.onVideoFormatReady(nowMs = 120L))

        assertTrue(sm.requestStop())
        assertFalse(sm.requestStop())
        assertFalse(sm.isAllTracksEos())
        sm.onVideoEos()
        assertTrue(sm.isAllTracksEos())
        sm.markStopped()
        assertEquals(MuxerTransition.STOPPED, sm.onVideoFormatReady(nowMs = 200L))
    }

    @Test
    fun muxerStateMachine_videoAndAudio_waitsForBothInEitherOrder() {
        val videoFirst = MuxerStateMachine(audioExpected = true, audioWaitTimeoutMs = 1_500L)
        assertEquals(MuxerTransition.WAITING, videoFirst.onVideoFormatReady(nowMs = 1000L))
        assertFalse(videoFirst.started)
        assertEquals(MuxerTransition.START_NOW, videoFirst.onAudioFormatReady(nowMs = 1050L))
        assertTrue(videoFirst.started)
        assertFalse(videoFirst.audioDisabled)

        val audioFirst = MuxerStateMachine(audioExpected = true, audioWaitTimeoutMs = 1_500L)
        assertEquals(MuxerTransition.WAITING, audioFirst.onAudioFormatReady(nowMs = 1000L))
        assertFalse(audioFirst.started)
        assertEquals(MuxerTransition.START_NOW, audioFirst.onVideoFormatReady(nowMs = 1020L))
        assertTrue(audioFirst.started)

        audioFirst.onVideoEos()
        assertFalse(audioFirst.isAllTracksEos())
        audioFirst.onAudioEos()
        assertTrue(audioFirst.isAllTracksEos())
    }

    @Test
    fun muxerStateMachine_audioTimeout_startsVideoOnlyAndIgnoresLateAudio() {
        val sm = MuxerStateMachine(audioExpected = true, audioWaitTimeoutMs = 1_500L)
        assertEquals(MuxerTransition.WAITING, sm.onVideoFormatReady(nowMs = 1_000L))
        assertEquals(MuxerTransition.WAITING, sm.checkAudioTimeout(nowMs = 2_000L))
        assertEquals(500L, sm.remainingAudioWaitMs(nowMs = 2_000L))

        // At 1500ms elapsed, muxer transitions to START_NOW with audio disabled
        assertEquals(MuxerTransition.START_NOW, sm.checkAudioTimeout(nowMs = 2_500L))
        assertTrue(sm.started)
        assertTrue(sm.audioDisabled)
        assertTrue(sm.audioEos)

        // Late audio format does not crash or re-enable audio
        assertEquals(MuxerTransition.ALREADY_STARTED, sm.onAudioFormatReady(nowMs = 3_000L))
        assertTrue(sm.audioDisabled)
    }

    @Test
    fun muxerStateMachine_audioUnavailable_unblocksWaitingVideoImmediately() {
        val sm = MuxerStateMachine(audioExpected = true, audioWaitTimeoutMs = 1_500L)
        assertEquals(MuxerTransition.WAITING, sm.onVideoFormatReady(nowMs = 500L))
        assertEquals(MuxerTransition.START_NOW, sm.onAudioUnavailable(nowMs = 520L))
        assertTrue(sm.started)
        assertTrue(sm.audioDisabled)
    }

    private fun assertAlignedWithinCap(dims: VideoDimensions, maxDim: Int) {
        assertTrue("width must be >= 16: $dims", dims.width >= 16)
        assertTrue("height must be >= 16: $dims", dims.height >= 16)
        assertEquals("width must be multiple of 16: $dims", 0, dims.width % 16)
        assertEquals("height must be multiple of 16: $dims", 0, dims.height % 16)
        assertTrue(
            "long edge ${max(dims.width, dims.height)} exceeded maxDim $maxDim",
            max(dims.width, dims.height) <= RecorderConfig.clampMaxDim(maxDim)
        )
    }
}
