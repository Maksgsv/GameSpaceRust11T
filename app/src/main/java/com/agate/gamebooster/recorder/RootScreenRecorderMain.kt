package com.agate.gamebooster.recorder

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Process
import android.view.Surface
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Root `app_process` entry point for low-lag App-Screen + Internal Gameplay Audio recording.
 *
 * Invoked via root:
 * `CLASSPATH=<apkPath> app_process / com.agate.gamebooster.recorder.RootScreenRecorderMain`
 * `--output <mp4Path> --stop-file <stopFilePath> --max-dim <1280> --bitrate <7000000>`
 * `--fps <60> --audio <internal|none> [--pkg <activePkg>]`
 */
object RootScreenRecorderMain {
    internal const val MAX_RECORDING_NS = 180_000_000_000L
    internal fun durationReached(startNs: Long, nowNs: Long) = nowNs - startNs >= MAX_RECORDING_NS

    private const val STOP_FILE_POLL_INTERVAL_MS = 100L
    private const val SHUTDOWN_HOOK_WAIT_MS = 2_800L
    private const val VIDEO_DRAIN_JOIN_MS = 1_500L
    private const val AUDIO_DRAIN_JOIN_MS = 1_000L
    private const val REPEAT_FRAME_AFTER_US = 100_000L
    private const val I_FRAME_INTERVAL_SEC = 2

    @JvmStatic
    fun main(args: Array<String>) {
        val config = try {
            RecorderConfig.parse(args)
        } catch (t: Throwable) {
            RecorderLog.error("Invalid arguments: ${t.message}")
            exitProcess(2)
        }

        val stopRequested = AtomicBoolean(false)
        val shutdownHookTriggered = AtomicBoolean(false)
        val finishedLatch = CountDownLatch(1)

        val shutdownHook = Thread({
            shutdownHookTriggered.set(true)
            if (stopRequested.compareAndSet(false, true)) {
                RecorderLog.info("Received termination signal; flushing MP4 cleanly")
            }
            runCatching {
                finishedLatch.await(SHUTDOWN_HOOK_WAIT_MS, TimeUnit.MILLISECONDS)
            }
        }, "GameSpaceRecShutdownHook")

        runCatching { Runtime.getRuntime().addShutdownHook(shutdownHook) }

        var exitCode = 0
        try {
            runRecordingSession(config, stopRequested)
        } catch (t: Throwable) {
            RecorderLog.error("Recording session failed", t)
            exitCode = 1
        } finally {
            deleteStopFileQuietly(config.stopFilePath)
            finishedLatch.countDown()
        }

        // Only call exitProcess when we are NOT already inside JVM shutdown hook teardown
        // (avoids deadlock during SIGINT/SIGTERM while still terminating stray Android Binder threads).
        if (!shutdownHookTriggered.get()) {
            runCatching { Runtime.getRuntime().removeShutdownHook(shutdownHook) }
            exitProcess(exitCode)
        }
    }

    private fun runRecordingSession(
        config: RecorderConfig,
        stopRequested: AtomicBoolean
    ) {
        RecorderLog.info(
            "Starting root recorder: sdk=${Build.VERSION.SDK_INT}, uid=${Process.myUid()}, " +
                "output=${config.outputPath}, maxDim=${config.maxDim}, bitrate=${config.bitrate}, " +
                "fps=${config.fps}, audio=${config.audioMode.cliValue}, pkg=${config.activePackage ?: "-"}"
        )

        val env = AppProcessEnvironment.initialize()
        var videoCodec: MediaCodec? = null
        var inputSurface: Surface? = null
        var displayMirror: MirroredDisplayHandle? = null
        var audioPipeline: InternalAudioPipeline? = null
        var muxer: RecorderMuxer? = null
        val videoFatalError = AtomicBoolean(false)

        try {
            val displayInfo = DisplayMirrorController.readDisplayMetrics()
            val videoDims = RecorderMath.computeAlignedDimensions(
                displayWidth = displayInfo.width,
                displayHeight = displayInfo.height,
                maxDim = config.maxDim
            )
            RecorderLog.info(
                "Display=${displayInfo.width}x${displayInfo.height} (rot=${displayInfo.rotation}, " +
                    "dpi=${displayInfo.densityDpi}, stack=${displayInfo.layerStack}) -> " +
                    "Video=${videoDims.width}x${videoDims.height}"
            )

            // 1. Configure hardware H.264 encoder & input surface.
            val codecAndSurface = createAndStartVideoEncoder(videoDims, config)
            videoCodec = codecAndSurface.first
            inputSurface = codecAndSurface.second

            // 2. Mirror primary screen to encoder Surface (Android 14-16 VirtualDisplay -> Android 10-13 SurfaceControl).
            displayMirror = DisplayMirrorController.createDisplayMirror(
                env = env,
                displayInfo = displayInfo,
                videoDims = videoDims,
                surface = inputSurface
            )

            // 3. Optionally open non-muting internal gameplay audio pipeline (never fatal if unavailable).
            if (config.audioMode == RecorderAudioMode.INTERNAL) {
                audioPipeline = InternalAudioPipeline.tryStart(env, config.activePackage)
            } else {
                RecorderLog.info("Audio disabled by CLI (--audio none)")
            }

            // 4. Create synchronized MediaMuxer coordinator.
            val activeMuxer = RecorderMuxer(
                outputPath = config.outputPath,
                audioExpected = audioPipeline != null
            )
            muxer = activeMuxer

            // 5. Start video drain thread and optional audio capture+AAC thread.
            val activeVideoCodec = videoCodec
            val videoThread = Thread({
                drainVideoEncoderLoop(activeVideoCodec, activeMuxer, stopRequested, videoFatalError)
            }, "GameSpaceRecVideo").apply {
                isDaemon = false
                start()
            }

            val audioThread = audioPipeline?.startEncodingThread(activeMuxer, stopRequested)

            // 6. Main control loop: poll --stop-file every 100ms and guard muxer audio-readiness timeout.
            val startedNs = System.nanoTime()
            val stopFile = config.stopFilePath?.let { File(it) }
            while (!stopRequested.get()) {
                if (durationReached(startedNs, System.nanoTime())) {
                    stopRequested.set(true)
                    break
                }
                activeMuxer.pollReadinessTimeout()

                if (stopFile != null && stopFile.exists()) {
                    RecorderLog.info("Stop file detected: ${stopFile.absolutePath}")
                    stopRequested.set(true)
                    break
                }

                if (videoFatalError.get() || !videoThread.isAlive) {
                    RecorderLog.warn("Video encoder thread exited unexpectedly; stopping session")
                    stopRequested.set(true)
                    break
                }

                try {
                    Thread.sleep(STOP_FILE_POLL_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    stopRequested.set(true)
                    break
                }
            }

            // 7. Graceful EOS shutdown sequence.
            RecorderLog.info("Signaling EOS to video and audio encoders")
            runCatching { activeVideoCodec.signalEndOfInputStream() }

            runCatching { videoThread.join(VIDEO_DRAIN_JOIN_MS) }
            runCatching { audioThread?.join(AUDIO_DRAIN_JOIN_MS) }
            if (audioThread?.isAlive == true) {
                runCatching { audioThread.interrupt() }
            }

            if (videoFatalError.get() && activeMuxer.videoFrameCount() == 0L) {
                throw IllegalStateException("Video encoder failed before producing any frames")
            }
        } finally {
            // Release in strict dependency order: display mirror -> audio (unregisters AudioPolicy!) ->
            // encoders -> MediaMuxer (writes MP4 moov atom!) -> callback looper.
            runCatching { displayMirror?.close() }
            runCatching { audioPipeline?.close() }

            runCatching { videoCodec?.stop() }
            runCatching { videoCodec?.release() }
            runCatching { inputSurface?.release() }

            runCatching { muxer?.close() }
            runCatching { env.close() }
        }
    }

    private fun createAndStartVideoEncoder(
        videoDims: VideoDimensions,
        config: RecorderConfig
    ): Pair<MediaCodec, Surface> {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val primaryFormat = buildVideoFormat(videoDims, config, includeRepeatHint = true)
        try {
            try {
                codec.configure(primaryFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (t: Throwable) {
                RecorderLog.warn("Primary H.264 format rejected (${t.message}); retrying minimal format")
                val fallbackFormat = buildVideoFormat(videoDims, config, includeRepeatHint = false)
                codec.configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            val surface = codec.createInputSurface()
            codec.start()
            return codec to surface
        } catch (t: Throwable) {
            runCatching { codec.release() }
            throw t
        }
    }

    private fun buildVideoFormat(
        videoDims: VideoDimensions,
        config: RecorderConfig,
        includeRepeatHint: Boolean
    ): MediaFormat {
        return MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC,
            videoDims.width,
            videoDims.height
        ).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, config.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL_SEC)
            if (includeRepeatHint) {
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, REPEAT_FRAME_AFTER_US)
            }
        }
    }

    private fun drainVideoEncoderLoop(
        codec: MediaCodec,
        muxer: RecorderMuxer,
        stopRequested: AtomicBoolean,
        videoFatalError: AtomicBoolean
    ) {
        val bufferInfo = MediaCodec.BufferInfo()
        var stopDeadlineNs = 0L

        try {
            while (true) {
                if (stopRequested.get() && stopDeadlineNs == 0L) {
                    stopDeadlineNs = System.nanoTime() + 1_300_000_000L
                }

                val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 25_000L)
                when {
                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (stopDeadlineNs != 0L && System.nanoTime() >= stopDeadlineNs) {
                            RecorderLog.warn("Video EOS drain timeout reached; finishing cleanly")
                            break
                        }
                    }

                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = codec.outputFormat
                        RecorderLog.info("H.264 output format ready: $format")
                        muxer.onVideoFormat(format)
                    }

                    outputIndex >= 0 -> {
                        try {
                            val outputBuffer = codec.getOutputBuffer(outputIndex)
                            val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (outputBuffer != null && !isCodecConfig && bufferInfo.size > 0) {
                                outputBuffer.position(bufferInfo.offset)
                                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeVideoSample(outputBuffer, bufferInfo)
                            }
                        } finally {
                            codec.releaseOutputBuffer(outputIndex, false)
                        }

                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            RecorderLog.info("Video encoder reached EOS cleanly")
                            break
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            if (!stopRequested.get()) {
                videoFatalError.set(true)
                RecorderLog.error("Video encoder drain failed", t)
            } else {
                RecorderLog.warn("Video drain ended during shutdown: ${t.message}")
            }
        } finally {
            muxer.onVideoEos()
        }
    }

    private fun deleteStopFileQuietly(stopFilePath: String?) {
        if (stopFilePath.isNullOrBlank()) return
        runCatching {
            val f = File(stopFilePath)
            if (f.exists()) {
                f.delete()
            }
        }
    }
}
