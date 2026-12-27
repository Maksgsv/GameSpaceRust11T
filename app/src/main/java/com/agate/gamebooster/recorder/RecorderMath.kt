package com.agate.gamebooster.recorder

import kotlin.math.max
import kotlin.math.min

/**
 * Physical/logical display parameters read from DisplayManagerGlobal.
 */
data class DisplayMetricsInfo(
    val width: Int,
    val height: Int,
    val rotation: Int = 0,
    val densityDpi: Int = DEFAULT_DENSITY_DPI,
    val layerStack: Int = 0
) {
    companion object {
        const val FALLBACK_WIDTH = 1080
        const val FALLBACK_HEIGHT = 2400
        const val DEFAULT_DENSITY_DPI = 400

        val FALLBACK = DisplayMetricsInfo(
            width = FALLBACK_WIDTH,
            height = FALLBACK_HEIGHT,
            rotation = 0,
            densityDpi = DEFAULT_DENSITY_DPI,
            layerStack = 0
        )
    }
}

/**
 * Aspect-preserving, 16-pixel-aligned encoder output dimensions.
 */
data class VideoDimensions(
    val width: Int,
    val height: Int
)

/**
 * Pure math helpers for display scaling, alignment, PTS normalization, and muxer readiness.
 */
object RecorderMath {
    const val ALIGNMENT_PX = 16
    const val MIN_VIDEO_DIM = 16

    /**
     * Computes output video dimensions preserving the aspect ratio of [displayWidth] x [displayHeight],
     * capping the longer edge at [maxDim] (never upscaling past the source display), and aligning both
     * width and height to multiples of 16 for hardware H.264 encoder compatibility.
     */
    fun computeAlignedDimensions(
        displayWidth: Int,
        displayHeight: Int,
        maxDim: Int
    ): VideoDimensions {
        val safeW = if (displayWidth > 0 && displayHeight > 0) displayWidth else DisplayMetricsInfo.FALLBACK_WIDTH
        val safeH = if (displayWidth > 0 && displayHeight > 0) displayHeight else DisplayMetricsInfo.FALLBACK_HEIGHT

        val clampedMax = RecorderConfig.clampMaxDim(maxDim)
        val maxCapAligned = alignDown16(clampedMax).coerceAtLeast(MIN_VIDEO_DIM)

        val longEdge = max(safeW, safeH)
        val scale = if (longEdge > maxCapAligned) {
            maxCapAligned.toDouble() / longEdge.toDouble()
        } else {
            1.0
        }

        val scaledW = safeW * scale
        val scaledH = safeH * scale

        val alignedW = alignNearest16(scaledW).coerceIn(MIN_VIDEO_DIM, maxCapAligned)
        val alignedH = alignNearest16(scaledH).coerceIn(MIN_VIDEO_DIM, maxCapAligned)

        return VideoDimensions(width = alignedW, height = alignedH)
    }

    /**
     * Rounds [value] to the nearest multiple of 16 (minimum 16).
     */
    fun alignNearest16(value: Double): Int {
        val rounded = (((value + (ALIGNMENT_PX / 2.0)) / ALIGNMENT_PX).toInt()) * ALIGNMENT_PX
        return max(MIN_VIDEO_DIM, rounded)
    }

    /**
     * Rounds [value] down to a multiple of 16 (minimum 16).
     */
    fun alignDown16(value: Int): Int {
        val floored = (value / ALIGNMENT_PX) * ALIGNMENT_PX
        return max(MIN_VIDEO_DIM, floored)
    }
}

/**
 * Thread-safe monotonic presentation timestamp (PTS) normalizer shared across video and audio tracks.
 *
 * Anchors all tracks to a common origin (either the earliest observed packet timestamp or an explicit
 * anchor) so video and audio stay tightly synchronized while guaranteeing strictly non-decreasing
 * per-track timestamps required by [android.media.MediaMuxer].
 */
class PtsNormalizer(
    initialBaseUs: Long? = null,
    private val clockDomainThresholdUs: Long = DEFAULT_CLOCK_DOMAIN_THRESHOLD_US
) {
    private val lock = Any()
    private var primaryBaseUs: Long? = initialBaseUs
    private var primaryWallAnchorUs: Long? = null
    private val trackOriginUs = HashMap<Int, Long>(4)
    private val lastPtsByTrack = HashMap<Int, Long>(4)

    /**
     * Normalizes [rawPtsUs] for [trackKey] into monotonically increasing microseconds >= 0.
     *
     * When all tracks share the same clock domain (within [clockDomainThresholdUs]), they share
     * [primaryBaseUs] to preserve exact inter-track A/V offset. If a hardware encoder uses a
     * different clock domain (e.g., 0-based or CLOCK_BOOTTIME vs CLOCK_MONOTONIC), the track is
     * automatically re-anchored using [wallNowUs] elapsed since recording start so A/V stays synced.
     */
    fun normalize(
        trackKey: Int,
        rawPtsUs: Long,
        wallNowUs: Long = rawPtsUs
    ): Long = synchronized(lock) {
        if (primaryBaseUs == null) {
            primaryBaseUs = rawPtsUs
            primaryWallAnchorUs = wallNowUs
        } else if (primaryWallAnchorUs == null) {
            primaryWallAnchorUs = wallNowUs
        }

        val origin = trackOriginUs.getOrPut(trackKey) {
            val base = primaryBaseUs!!
            val delta = kotlin.math.abs(rawPtsUs - base)
            if (delta <= clockDomainThresholdUs) {
                base
            } else {
                // Separate clock domain detected: align this track's first sample with current
                // elapsed wall-clock offset since the primary track started.
                val wallElapsed = (wallNowUs - (primaryWallAnchorUs ?: wallNowUs)).coerceAtLeast(0L)
                rawPtsUs - wallElapsed
            }
        }

        var normalized = rawPtsUs - origin
        if (normalized < 0L) {
            normalized = 0L
        }
        val prev = lastPtsByTrack[trackKey]
        if (prev != null && normalized <= prev) {
            normalized = prev + 1L
        }
        lastPtsByTrack[trackKey] = normalized
        normalized
    }

    fun currentBaseUs(): Long? = synchronized(lock) { primaryBaseUs }

    fun lastPtsFor(trackKey: Int): Long? = synchronized(lock) { lastPtsByTrack[trackKey] }

    companion object {
        const val DEFAULT_CLOCK_DOMAIN_THRESHOLD_US = 5_000_000L
    }
}

/**
 * Computes jitter-free, wall-clock-anchored monotonic timestamps for PCM audio frames while
 * gracefully handling silent loopback pauses (gaps where AudioRecord delivers no data).
 */
class AudioPtsTracker(
    private val sampleRateHz: Int,
    private val bytesPerFrame: Int,
    private val gapThresholdUs: Long = DEFAULT_GAP_THRESHOLD_US,
    private val maxLeadUs: Long = DEFAULT_MAX_LEAD_US
) {
    private var expectedNextUs: Long = UNSET

    init {
        require(sampleRateHz > 0) { "sampleRateHz must be > 0" }
        require(bytesPerFrame > 0) { "bytesPerFrame must be > 0" }
    }

    /**
     * Returns the presentation timestamp (in monotonic microseconds) for a PCM chunk of [byteCount]
     * bytes whose capture completed at [nowMonotonicUs].
     */
    fun nextChunkPtsUs(byteCount: Int, nowMonotonicUs: Long): Long {
        val frameCount = (byteCount / bytesPerFrame).coerceAtLeast(1)
        val durationUs = (frameCount.toLong() * 1_000_000L) / sampleRateHz.toLong()
        val wallStartUs = (nowMonotonicUs - durationUs).coerceAtLeast(0L)

        val ptsUs = if (expectedNextUs == UNSET) {
            wallStartUs
        } else {
            val driftBehindWall = wallStartUs - expectedNextUs
            when {
                // Loopback paused while no audio played -> resync to wall clock so A/V stays locked.
                driftBehindWall > gapThresholdUs -> wallStartUs
                // Never drift significantly ahead of real wall clock.
                expectedNextUs > nowMonotonicUs + maxLeadUs -> wallStartUs.coerceAtLeast(expectedNextUs)
                else -> expectedNextUs
            }
        }

        expectedNextUs = ptsUs + durationUs
        return ptsUs
    }

    /**
     * Advances the tracker by one synthetic silence frame duration when filling a quiet gap.
     */
    fun nextSilencePtsUs(frameCount: Int, nowMonotonicUs: Long): Long {
        val durationUs = (frameCount.coerceAtLeast(1).toLong() * 1_000_000L) / sampleRateHz.toLong()
        val ptsUs = if (expectedNextUs == UNSET) {
            (nowMonotonicUs - durationUs).coerceAtLeast(0L)
        } else {
            expectedNextUs
        }
        expectedNextUs = ptsUs + durationUs
        return ptsUs
    }

    fun expectedNextPtsUs(): Long? = if (expectedNextUs == UNSET) null else expectedNextUs

    fun frameDurationUs(frameCount: Int): Long =
        (frameCount.coerceAtLeast(1).toLong() * 1_000_000L) / sampleRateHz.toLong()

    companion object {
        private const val UNSET = Long.MIN_VALUE
        const val DEFAULT_GAP_THRESHOLD_US = 80_000L
        const val DEFAULT_MAX_LEAD_US = 50_000L
    }
}

/**
 * Decision produced by [MuxerStateMachine] when state transitions occur.
 */
enum class MuxerTransition {
    WAITING,
    START_NOW,
    ALREADY_STARTED,
    STOPPED
}

/**
 * Pure, testable readiness and shutdown state machine for [RecorderMuxer].
 *
 * Ensures:
 * - Video format is always required before starting the muxer.
 * - If audio is expected, we wait until audio format arrives OR [audioWaitTimeoutMs] elapses
 *   after video format became ready OR audio is explicitly marked unavailable.
 * - Once started, audio cannot be added late; late audio is gracefully dropped.
 * - Clean tracking of stop requests and per-track EOS.
 */
class MuxerStateMachine(
    audioExpected: Boolean,
    private val audioWaitTimeoutMs: Long = DEFAULT_AUDIO_WAIT_TIMEOUT_MS
) {
    var audioExpected: Boolean = audioExpected
        private set
    var videoFormatReady: Boolean = false
        private set
    var audioFormatReady: Boolean = false
        private set
    var audioDisabled: Boolean = !audioExpected
        private set
    var started: Boolean = false
        private set
    var stopped: Boolean = false
        private set
    var stopRequested: Boolean = false
        private set
    var videoEos: Boolean = false
        private set
    var audioEos: Boolean = !audioExpected
        private set

    private var videoFormatReadyAtMs: Long? = null

    fun onVideoFormatReady(nowMs: Long): MuxerTransition {
        if (stopped) return MuxerTransition.STOPPED
        if (started) return MuxerTransition.ALREADY_STARTED
        if (!videoFormatReady) {
            videoFormatReady = true
            videoFormatReadyAtMs = nowMs
        }
        return evaluateStart(nowMs)
    }

    fun onAudioFormatReady(nowMs: Long): MuxerTransition {
        if (stopped) return MuxerTransition.STOPPED
        if (started) {
            // Muxer already started without audio (e.g. after timeout); ignore late audio track.
            audioDisabled = true
            audioEos = true
            return MuxerTransition.ALREADY_STARTED
        }
        if (audioDisabled) {
            return evaluateStart(nowMs)
        }
        audioFormatReady = true
        return evaluateStart(nowMs)
    }

    fun onAudioUnavailable(nowMs: Long): MuxerTransition {
        if (stopped) return MuxerTransition.STOPPED
        audioExpected = false
        audioDisabled = true
        audioEos = true
        if (started) return MuxerTransition.ALREADY_STARTED
        return evaluateStart(nowMs)
    }

    /**
     * Checks if the audio readiness grace period has elapsed after video became ready.
     */
    fun checkAudioTimeout(nowMs: Long): MuxerTransition {
        if (stopped) return MuxerTransition.STOPPED
        if (started) return MuxerTransition.ALREADY_STARTED
        if (!videoFormatReady) return MuxerTransition.WAITING

        if (!audioDisabled && !audioFormatReady) {
            val readyAt = videoFormatReadyAtMs ?: nowMs
            if (nowMs - readyAt >= audioWaitTimeoutMs) {
                audioDisabled = true
                audioExpected = false
                audioEos = true
                return evaluateStart(nowMs)
            }
        }
        return evaluateStart(nowMs)
    }

    fun requestStop(): Boolean {
        if (stopRequested) return false
        stopRequested = true
        return true
    }

    fun onVideoEos() {
        videoEos = true
    }

    fun onAudioEos() {
        audioEos = true
    }

    fun isAllTracksEos(): Boolean = videoEos && (audioDisabled || audioEos)

    fun markStopped() {
        stopped = true
        stopRequested = true
    }

    fun remainingAudioWaitMs(nowMs: Long): Long {
        if (started || stopped || audioDisabled || audioFormatReady) return 0L
        val readyAt = videoFormatReadyAtMs ?: return audioWaitTimeoutMs
        return (audioWaitTimeoutMs - (nowMs - readyAt)).coerceAtLeast(0L)
    }

    private fun evaluateStart(nowMs: Long): MuxerTransition {
        if (stopped) return MuxerTransition.STOPPED
        if (started) return MuxerTransition.ALREADY_STARTED
        if (!videoFormatReady) return MuxerTransition.WAITING

        val audioSatisfied = audioDisabled || audioFormatReady
        if (!audioSatisfied) {
            val readyAt = videoFormatReadyAtMs ?: nowMs
            if (nowMs - readyAt >= audioWaitTimeoutMs) {
                audioDisabled = true
                audioExpected = false
                audioEos = true
            } else {
                return MuxerTransition.WAITING
            }
        }

        started = true
        return MuxerTransition.START_NOW
    }

    companion object {
        const val DEFAULT_AUDIO_WAIT_TIMEOUT_MS = 1_500L
    }
}
