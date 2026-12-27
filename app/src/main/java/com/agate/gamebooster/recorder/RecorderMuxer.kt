package com.agate.gamebooster.recorder

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer

/**
 * Thread-safe [MediaMuxer] coordinator synchronizing video + optional audio track registration,
 * pre-start IDR keyframe buffering, monotonic PTS normalization, and graceful MP4 finalization.
 */
class RecorderMuxer(
    outputPath: String,
    audioExpected: Boolean,
    audioWaitTimeoutMs: Long = MuxerStateMachine.DEFAULT_AUDIO_WAIT_TIMEOUT_MS
) : Closeable {

    private data class QueuedPacket(
        val isVideo: Boolean,
        val data: ByteArray,
        val rawPtsUs: Long,
        val wallNowUs: Long,
        val flags: Int
    )

    private val lock = Any()
    private val stateMachine = MuxerStateMachine(
        audioExpected = audioExpected,
        audioWaitTimeoutMs = audioWaitTimeoutMs
    )
    private val ptsNormalizer = PtsNormalizer()
    private val mediaMuxer: MediaMuxer

    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var videoTrackIndex: Int = UNASSIGNED_TRACK
    private var audioTrackIndex: Int = UNASSIGNED_TRACK
    private var videoFramesWritten: Long = 0L
    private var audioFramesWritten: Long = 0L
    private var released: Boolean = false

    private val pendingPackets = ArrayDeque<QueuedPacket>(64)
    private var pendingBytes: Long = 0L

    init {
        val outFile = File(outputPath)
        outFile.parentFile?.let { parent ->
            if (!parent.exists()) {
                parent.mkdirs()
            }
        }
        mediaMuxer = MediaMuxer(outputPath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    }

    fun onVideoFormat(format: MediaFormat) {
        synchronized(lock) {
            if (stateMachine.stopped || stateMachine.started) return
            videoFormat = format
            val transition = stateMachine.onVideoFormatReady(nowMs())
            if (transition == MuxerTransition.START_NOW) {
                startMuxerLocked()
            }
        }
    }

    fun onAudioFormat(format: MediaFormat) {
        synchronized(lock) {
            if (stateMachine.stopped) return
            if (stateMachine.started) {
                RecorderLog.warn("Audio format arrived after MediaMuxer already started; keeping video-only")
                stateMachine.onAudioFormatReady(nowMs())
                return
            }
            audioFormat = format
            val transition = stateMachine.onAudioFormatReady(nowMs())
            if (transition == MuxerTransition.START_NOW) {
                startMuxerLocked()
            }
        }
    }

    fun onAudioUnavailable(reason: String) {
        synchronized(lock) {
            if (stateMachine.audioDisabled && stateMachine.started) return
            if (!stateMachine.audioDisabled) {
                RecorderLog.warn("Audio track disabled ($reason)")
            }
            val transition = stateMachine.onAudioUnavailable(nowMs())
            if (transition == MuxerTransition.START_NOW) {
                startMuxerLocked()
            }
        }
    }

    /**
     * Periodically invoked by the watchdog/main loop so static screens still start the muxer
     * promptly if audio fails to emit its format within the grace window.
     */
    fun pollReadinessTimeout() {
        synchronized(lock) {
            if (stateMachine.stopped || stateMachine.started) return
            val transition = stateMachine.checkAudioTimeout(nowMs())
            if (transition == MuxerTransition.START_NOW) {
                RecorderLog.warn("Audio format readiness timed out; starting MediaMuxer in video-only mode")
                startMuxerLocked()
            }
        }
    }

    fun writeVideoSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        writeSample(isVideo = true, buffer = buffer, info = info)
    }

    fun writeAudioSample(buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        writeSample(isVideo = false, buffer = buffer, info = info)
    }

    fun onVideoEos() {
        synchronized(lock) {
            stateMachine.onVideoEos()
            // If video ended before audio became ready, flush whatever video frames were queued.
            if (!stateMachine.started && !stateMachine.stopped && stateMachine.videoFormatReady) {
                RecorderLog.warn("Video reached EOS before audio format ready; flushing video-only")
                val transition = stateMachine.onAudioUnavailable(nowMs())
                if (transition == MuxerTransition.START_NOW) {
                    startMuxerLocked()
                }
            }
        }
    }

    fun onAudioEos() {
        synchronized(lock) {
            stateMachine.onAudioEos()
            if (!stateMachine.started && !stateMachine.stopped && !stateMachine.audioFormatReady) {
                RecorderLog.warn("Audio reached EOS without format; starting video-only")
                val transition = stateMachine.onAudioUnavailable(nowMs())
                if (transition == MuxerTransition.START_NOW) {
                    startMuxerLocked()
                }
            }
        }
    }

    fun isStarted(): Boolean = synchronized(lock) { stateMachine.started }

    fun videoFrameCount(): Long = synchronized(lock) { videoFramesWritten }

    fun audioFrameCount(): Long = synchronized(lock) { audioFramesWritten }

    private fun writeSample(isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (info.size <= 0) return
        if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return
        val wallNowUs = System.nanoTime() / 1000L

        synchronized(lock) {
            if (stateMachine.stopped) return
            if (!isVideo && stateMachine.audioDisabled) return

            if (!stateMachine.started) {
                val transition = stateMachine.checkAudioTimeout(nowMs())
                if (transition == MuxerTransition.START_NOW) {
                    RecorderLog.warn("Audio format readiness timed out; starting MediaMuxer in video-only mode")
                    startMuxerLocked()
                }
            }

            if (!stateMachine.started) {
                enqueuePendingLocked(isVideo, buffer, info, wallNowUs)
                return
            }

            writeNormalizedLocked(
                isVideo = isVideo,
                buffer = buffer,
                offset = info.offset,
                size = info.size,
                rawPtsUs = info.presentationTimeUs,
                wallNowUs = wallNowUs,
                flags = sanitizeMuxerFlags(info.flags)
            )
        }
    }

    private fun enqueuePendingLocked(
        isVideo: Boolean,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        wallNowUs: Long
    ) {
        if (pendingPackets.size >= MAX_PENDING_PACKETS || pendingBytes + info.size > MAX_PENDING_BYTES) {
            // Bounded safety valve: force video-only start if video format is ready rather than
            // dropping the initial IDR keyframe.
            if (stateMachine.videoFormatReady && !stateMachine.started) {
                RecorderLog.warn("Pre-start buffer cap reached; starting muxer immediately")
                val transition = stateMachine.onAudioUnavailable(nowMs())
                if (transition == MuxerTransition.START_NOW) {
                    startMuxerLocked()
                    writeNormalizedLocked(
                        isVideo = isVideo,
                        buffer = buffer,
                        offset = info.offset,
                        size = info.size,
                        rawPtsUs = info.presentationTimeUs,
                        wallNowUs = wallNowUs,
                        flags = sanitizeMuxerFlags(info.flags)
                    )
                    return
                }
            }
            return
        }

        val dup = buffer.duplicate()
        dup.position(info.offset)
        dup.limit(info.offset + info.size)
        val bytes = ByteArray(info.size)
        dup.get(bytes)

        pendingPackets.addLast(
            QueuedPacket(
                isVideo = isVideo,
                data = bytes,
                rawPtsUs = info.presentationTimeUs,
                wallNowUs = wallNowUs,
                flags = sanitizeMuxerFlags(info.flags)
            )
        )
        pendingBytes += bytes.size.toLong()
    }

    private fun startMuxerLocked() {
        val vFmt = videoFormat ?: return
        videoTrackIndex = mediaMuxer.addTrack(vFmt)

        val aFmt = if (!stateMachine.audioDisabled) audioFormat else null
        if (aFmt != null) {
            audioTrackIndex = mediaMuxer.addTrack(aFmt)
        }

        mediaMuxer.start()
        RecorderLog.info(
            "MediaMuxer started (videoTrack=$videoTrackIndex, audioTrack=$audioTrackIndex, " +
                "queuedPackets=${pendingPackets.size})"
        )

        // Flush all buffered pre-start packets in arrival order so the initial IDR keyframe is preserved.
        while (pendingPackets.isNotEmpty()) {
            val pkt = pendingPackets.removeFirst()
            pendingBytes -= pkt.data.size.toLong()
            if (!pkt.isVideo && audioTrackIndex == UNASSIGNED_TRACK) {
                continue
            }
            val bb = ByteBuffer.wrap(pkt.data)
            writeNormalizedLocked(
                isVideo = pkt.isVideo,
                buffer = bb,
                offset = 0,
                size = pkt.data.size,
                rawPtsUs = pkt.rawPtsUs,
                wallNowUs = pkt.wallNowUs,
                flags = pkt.flags
            )
        }
        pendingBytes = 0L
    }

    private fun writeNormalizedLocked(
        isVideo: Boolean,
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        rawPtsUs: Long,
        wallNowUs: Long,
        flags: Int
    ) {
        val trackIndex = if (isVideo) videoTrackIndex else audioTrackIndex
        if (trackIndex == UNASSIGNED_TRACK) return

        val normalizedPtsUs = ptsNormalizer.normalize(
            trackKey = trackIndex,
            rawPtsUs = rawPtsUs,
            wallNowUs = wallNowUs
        )

        val writeInfo = MediaCodec.BufferInfo().apply {
            set(offset, size, normalizedPtsUs, flags)
        }
        val slice = buffer.duplicate()
        slice.position(offset)
        slice.limit(offset + size)

        mediaMuxer.writeSampleData(trackIndex, slice, writeInfo)
        if (isVideo) {
            videoFramesWritten++
        } else {
            audioFramesWritten++
        }
    }

    override fun close() {
        synchronized(lock) {
            if (released) return

            // If recording ended very quickly before audio format finished, flush queued video frames
            // so short clips still finalize into a valid MP4.
            if (!stateMachine.started && !stateMachine.stopped && stateMachine.videoFormatReady && pendingPackets.isNotEmpty()) {
                RecorderLog.warn("Finalizing before audio format ready; flushing queued video frames")
                val transition = stateMachine.onAudioUnavailable(nowMs())
                if (transition == MuxerTransition.START_NOW) {
                    runCatching { startMuxerLocked() }
                }
            }

            val wasStarted = stateMachine.started
            val totalFrames = videoFramesWritten + audioFramesWritten
            stateMachine.markStopped()
            pendingPackets.clear()
            pendingBytes = 0L

            if (wasStarted && totalFrames > 0L) {
                try {
                    mediaMuxer.stop()
                    RecorderLog.info(
                        "MediaMuxer stopped cleanly (videoFrames=$videoFramesWritten, audioFrames=$audioFramesWritten)"
                    )
                } catch (t: Throwable) {
                    RecorderLog.warn("MediaMuxer.stop() threw: ${t.message}")
                }
            } else {
                RecorderLog.warn(
                    "Skipping MediaMuxer.stop() (started=$wasStarted, videoFrames=$videoFramesWritten, audioFrames=$audioFramesWritten)"
                )
            }

            runCatching { mediaMuxer.release() }
            released = true
        }
    }

    private fun sanitizeMuxerFlags(flags: Int): Int {
        // Strip END_OF_STREAM / CODEC_CONFIG bits when writing real media packets to MediaMuxer.
        return flags and MediaCodec.BUFFER_FLAG_KEY_FRAME
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L

    companion object {
        private const val UNASSIGNED_TRACK = -1
        private const val MAX_PENDING_PACKETS = 180
        private const val MAX_PENDING_BYTES = 8L * 1024L * 1024L
    }
}
