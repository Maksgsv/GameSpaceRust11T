package com.agate.gamebooster.recorder

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Active non-muting internal gameplay audio capture session backed by Android's
 * `AudioPolicy` (`ROUTE_FLAG_LOOP_BACK | ROUTE_FLAG_RENDER`) so game audio plays normally
 * on device speakers/headphones while simultaneously streaming PCM to our AAC encoder.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "NewApi")
class InternalAudioPipeline private constructor(
    private val audioManager: AudioManager,
    private val audioPolicy: Any,
    private val audioRecord: AudioRecord,
    private val aacCodec: MediaCodec,
    val sampleRateHz: Int,
    val strategyDescription: String
) : Closeable {

    private val closed = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null

    /**
     * Starts the dedicated audio capture + AAC-LC encoding thread.
     * Feeds frames continuously into [muxer] until [stopRequested] becomes true.
     */
    fun startEncodingThread(
        muxer: RecorderMuxer,
        stopRequested: AtomicBoolean
    ): Thread {
        val thread = Thread({
            runCaptureAndEncodeLoop(muxer, stopRequested)
        }, "GameSpaceRecAudio").apply {
            isDaemon = false
            start()
        }
        workerThread = thread
        return thread
    }

    private fun runCaptureAndEncodeLoop(
        muxer: RecorderMuxer,
        stopRequested: AtomicBoolean
    ) {
        val bufferInfo = MediaCodec.BufferInfo()
        val ptsTracker = AudioPtsTracker(
            sampleRateHz = sampleRateHz,
            bytesPerFrame = BYTES_PER_FRAME
        )
        val frameDurationUs = ptsTracker.frameDurationUs(AAC_SAMPLES_PER_FRAME)
        val frameBuffer = ByteArray(AAC_FRAME_BYTES)
        val silentFrame = ByteArray(AAC_FRAME_BYTES)
        var frameFill = 0
        var lastRealAudioUs = System.nanoTime() / 1000L
        var consecutiveReadErrors = 0

        try {
            // Prime AAC MediaCodec with a single 1024-sample silent frame so INFO_OUTPUT_FORMAT_CHANGED
            // (carrying csd-0 AudioSpecificConfig) fires immediately and MediaMuxer registers the audio
            // track even if gameplay starts silent or paused.
            val primePtsUs = ptsTracker.nextSilencePtsUs(AAC_SAMPLES_PER_FRAME, lastRealAudioUs)
            feedPcmFrame(silentFrame, AAC_FRAME_BYTES, primePtsUs, eos = false, stopRequested = stopRequested)
            drainAacOutput(muxer, bufferInfo, timeoutUs = 25_000L, waitForEos = false)

            while (!stopRequested.get()) {
                val nowUs = System.nanoTime() / 1000L
                val remaining = AAC_FRAME_BYTES - frameFill
                val readCount = audioRecord.read(
                    frameBuffer,
                    frameFill,
                    remaining,
                    AudioRecord.READ_NON_BLOCKING
                )

                when {
                    readCount > 0 -> {
                        consecutiveReadErrors = 0
                        frameFill += readCount
                        lastRealAudioUs = nowUs
                        if (frameFill >= AAC_FRAME_BYTES) {
                            val ptsUs = ptsTracker.nextChunkPtsUs(AAC_FRAME_BYTES, nowUs)
                            feedPcmFrame(frameBuffer, AAC_FRAME_BYTES, ptsUs, eos = false, stopRequested = stopRequested)
                            frameFill = 0
                            drainAacOutput(muxer, bufferInfo, timeoutUs = 0L, waitForEos = false)
                        }
                    }

                    readCount == 0 -> {
                        drainAacOutput(muxer, bufferInfo, timeoutUs = 0L, waitForEos = false)

                        // If no playback PCM has arrived for >= 60ms (silent menu / paused game),
                        // emit continuous silent AAC frames at real-time cadence so all mobile MP4
                        // players keep strict A/V sync without sparse timestamp gaps.
                        val silenceElapsedUs = nowUs - lastRealAudioUs
                        if (silenceElapsedUs >= SILENCE_FILL_DELAY_US) {
                            if (frameFill > 0) {
                                frameBuffer.fill(0, frameFill, AAC_FRAME_BYTES)
                                val ptsUs = ptsTracker.nextChunkPtsUs(AAC_FRAME_BYTES, nowUs)
                                feedPcmFrame(frameBuffer, AAC_FRAME_BYTES, ptsUs, eos = false, stopRequested = stopRequested)
                                frameFill = 0
                                drainAacOutput(muxer, bufferInfo, timeoutUs = 0L, waitForEos = false)
                            } else {
                                var emitted = 0
                                while (emitted < MAX_SILENCE_CATCHUP_FRAMES && !stopRequested.get()) {
                                    val expected = ptsTracker.expectedNextPtsUs()
                                    if (expected != null && nowUs - expected < frameDurationUs) {
                                        break
                                    }
                                    val ptsUs = ptsTracker.nextSilencePtsUs(AAC_SAMPLES_PER_FRAME, nowUs)
                                    feedPcmFrame(silentFrame, AAC_FRAME_BYTES, ptsUs, eos = false, stopRequested = stopRequested)
                                    drainAacOutput(muxer, bufferInfo, timeoutUs = 0L, waitForEos = false)
                                    emitted++
                                }
                            }
                        }
                        try {
                            Thread.sleep(POLL_SLEEP_MS)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }

                    else -> {
                        consecutiveReadErrors++
                        if (consecutiveReadErrors == 1) {
                            RecorderLog.warn("AudioRecord.read returned error code $readCount")
                        }
                        if (readCount == AudioRecord.ERROR_DEAD_OBJECT || consecutiveReadErrors >= MAX_CONSECUTIVE_READ_ERRORS) {
                            RecorderLog.warn("Stopping audio capture early after read error $readCount (count=$consecutiveReadErrors)")
                            break
                        }
                        try {
                            Thread.sleep(10L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            }

            // Flush any partial trailing PCM frame before EOS.
            if (frameFill > 0) {
                frameBuffer.fill(0, frameFill, AAC_FRAME_BYTES)
                val nowUs = System.nanoTime() / 1000L
                val ptsUs = ptsTracker.nextChunkPtsUs(AAC_FRAME_BYTES, nowUs)
                feedPcmFrame(frameBuffer, AAC_FRAME_BYTES, ptsUs, eos = false, stopRequested = AtomicBoolean(false))
            }

            // Signal AAC end-of-stream and drain remaining compressed frames cleanly.
            val eosPtsUs = ptsTracker.expectedNextPtsUs() ?: (System.nanoTime() / 1000L)
            feedPcmFrame(silentFrame, 0, eosPtsUs, eos = true, stopRequested = AtomicBoolean(false))
            drainAacOutput(muxer, bufferInfo, timeoutUs = 10_000L, waitForEos = true)
        } catch (t: Throwable) {
            RecorderLog.warn("Audio capture/encoding thread terminated with error: ${t.message}")
            muxer.onAudioUnavailable("audio runtime error: ${t.message}")
        } finally {
            muxer.onAudioEos()
        }
    }

    private fun feedPcmFrame(
        data: ByteArray,
        size: Int,
        ptsUs: Long,
        eos: Boolean,
        stopRequested: AtomicBoolean
    ): Boolean {
        val deadlineNs = System.nanoTime() + 400_000_000L
        while (System.nanoTime() < deadlineNs) {
            val inputIndex = aacCodec.dequeueInputBuffer(10_000L)
            if (inputIndex >= 0) {
                val inputBuffer: ByteBuffer? = aacCodec.getInputBuffer(inputIndex)
                if (inputBuffer != null && size > 0) {
                    inputBuffer.clear()
                    val toCopy = minOf(size, inputBuffer.remaining())
                    inputBuffer.put(data, 0, toCopy)
                    aacCodec.queueInputBuffer(
                        inputIndex,
                        0,
                        toCopy,
                        ptsUs,
                        if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    )
                } else {
                    aacCodec.queueInputBuffer(
                        inputIndex,
                        0,
                        0,
                        ptsUs,
                        if (eos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                    )
                }
                return true
            }
            if (!eos && stopRequested.get()) {
                return false
            }
        }
        return false
    }

    private fun drainAacOutput(
        muxer: RecorderMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        timeoutUs: Long,
        waitForEos: Boolean
    ) {
        val deadlineNs = System.nanoTime() + if (waitForEos) 800_000_000L else 50_000_000L
        while (true) {
            val outputIndex = aacCodec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!waitForEos || System.nanoTime() >= deadlineNs) {
                        return
                    }
                }

                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = aacCodec.outputFormat
                    RecorderLog.info("AAC output format ready: $format")
                    muxer.onAudioFormat(format)
                }

                outputIndex >= 0 -> {
                    try {
                        val outputBuffer = aacCodec.getOutputBuffer(outputIndex)
                        val isCodecConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (outputBuffer != null && !isCodecConfig && bufferInfo.size > 0) {
                            outputBuffer.position(bufferInfo.offset)
                            outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeAudioSample(outputBuffer, bufferInfo)
                        }
                    } finally {
                        aacCodec.releaseOutputBuffer(outputIndex, false)
                    }

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        return
                    }
                }

                else -> {
                    if (!waitForEos || System.nanoTime() >= deadlineNs) {
                        return
                    }
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return

        runCatching {
            if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                audioRecord.stop()
            }
        }
        runCatching { audioRecord.release() }

        // Always unregister AudioPolicy so speaker/headphone routing is never left altered.
        unregisterAudioPolicySafely(audioManager, audioPolicy)

        runCatching { aacCodec.stop() }
        runCatching { aacCodec.release() }
    }

    companion object {
        const val PRIMARY_SAMPLE_RATE = 48_000
        const val FALLBACK_SAMPLE_RATE = 44_100
        const val CHANNEL_COUNT = 2
        const val BYTES_PER_FRAME = CHANNEL_COUNT * 2 // 16-bit stereo = 4 bytes/frame
        const val AAC_BITRATE = 128_000
        const val AAC_SAMPLES_PER_FRAME = 1024
        const val AAC_FRAME_BYTES = AAC_SAMPLES_PER_FRAME * BYTES_PER_FRAME // 4096 bytes

        private const val AUDIO_MANAGER_SUCCESS = 0
        private const val ROUTE_FLAG_RENDER_FALLBACK = 0x1
        private const val ROUTE_FLAG_LOOP_BACK_FALLBACK = 0x2
        private const val RULE_MATCH_ATTRIBUTE_USAGE_FALLBACK = 0x1
        private const val MIX_ROLE_PLAYERS_FALLBACK = 0

        private const val POLL_SLEEP_MS = 4L
        private const val SILENCE_FILL_DELAY_US = 60_000L
        private const val MAX_SILENCE_CATCHUP_FRAMES = 2
        private const val MAX_CONSECUTIVE_READ_ERRORS = 10

        /**
         * Attempts to set up non-muting internal gameplay audio capture + AAC-LC encoder.
         *
         * Returns `null` (with detailed stderr diagnostics) if the device/ROM HAL rejects
         * loopback-render audio policy capture, so the caller can gracefully continue
         * video-only recording without ever crashing or muting device speakers.
         */
        fun tryStart(
            env: AppProcessEnvironment,
            activePackage: String?
        ): InternalAudioPipeline? {
            val contexts = env.candidateAudioContexts(activePackage)
            val sampleRates = intArrayOf(PRIMARY_SAMPLE_RATE, FALLBACK_SAMPLE_RATE)
            val errors = mutableListOf<String>()

            for (sampleRate in sampleRates) {
                for (fakeContext in contexts) {
                    // Try privileged playback capture first (captures games that opt out of
                    // normal MediaProjection playback capture), then standard loopback-render.
                    val privilegedOptions = booleanArrayOf(true, false)
                    for (allowPrivileged in privilegedOptions) {
                        val attemptLabel =
                            "AudioPolicy(LOOP_BACK|RENDER, ${sampleRate}Hz, priv=$allowPrivileged, ${fakeContext.describe()})"
                        val opened = tryOpenLoopbackRenderSession(
                            env = env,
                            fakeContext = fakeContext,
                            sampleRate = sampleRate,
                            allowPrivileged = allowPrivileged,
                            attemptLabel = attemptLabel,
                            errors = errors
                        )
                        if (opened != null) {
                            RecorderLog.info("Internal gameplay audio active via ${opened.strategyDescription}")
                            return opened
                        }
                    }
                }
            }

            RecorderLog.warn(
                "Internal gameplay audio unavailable; continuing video-only recording. Attempts: " +
                    errors.take(6).joinToString(" | ")
            )
            return null
        }

        private fun tryOpenLoopbackRenderSession(
            env: AppProcessEnvironment,
            fakeContext: AppProcessEnvironment.FakeContext,
            sampleRate: Int,
            allowPrivileged: Boolean,
            attemptLabel: String,
            errors: MutableList<String>
        ): InternalAudioPipeline? {
            var audioManager: AudioManager? = null
            var audioPolicy: Any? = null
            var policyRegistered = false
            var audioRecord: AudioRecord? = null
            var aacCodec: MediaCodec? = null

            try {
                audioManager = obtainAudioManager(fakeContext)
                    ?: throw IllegalStateException("AudioManager unavailable")

                val mixingRuleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
                val ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
                val audioMixClass = Class.forName("android.media.audiopolicy.AudioMix")
                val mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
                val policyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                val policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")

                val matchUsageRule = readStaticInt(
                    mixingRuleClass,
                    "RULE_MATCH_ATTRIBUTE_USAGE",
                    RULE_MATCH_ATTRIBUTE_USAGE_FALLBACK
                )
                val routeLoopBack = readStaticInt(audioMixClass, "ROUTE_FLAG_LOOP_BACK", ROUTE_FLAG_LOOP_BACK_FALLBACK)
                val routeRender = readStaticInt(audioMixClass, "ROUTE_FLAG_RENDER", ROUTE_FLAG_RENDER_FALLBACK)
                // Critical: combining LOOP_BACK | RENDER (0x3) duplicates gameplay audio to capture
                // WITHOUT muting device speakers or headphones!
                val routeLoopBackRender = routeLoopBack or routeRender

                val ruleBuilder = ruleBuilderClass.getConstructor().newInstance()

                // Explicitly mark as player playback mix if API exists (Android 13-16).
                runCatching {
                    val mixRolePlayers = readStaticInt(mixingRuleClass, "MIX_ROLE_PLAYERS", MIX_ROLE_PLAYERS_FALLBACK)
                    ruleBuilderClass
                        .getMethod("setTargetMixRole", Int::class.javaPrimitiveType)
                        .invoke(ruleBuilder, mixRolePlayers)
                }

                val targetUsages = intArrayOf(
                    AudioAttributes.USAGE_GAME,
                    AudioAttributes.USAGE_MEDIA,
                    AudioAttributes.USAGE_UNKNOWN
                )
                for (usage in targetUsages) {
                    val attrs = AudioAttributes.Builder().setUsage(usage).build()
                    addUsageRule(ruleBuilderClass, ruleBuilder, attrs, matchUsageRule)
                }

                if (allowPrivileged) {
                    runCatching {
                        ruleBuilderClass
                            .getMethod("allowPrivilegedPlaybackCapture", Boolean::class.javaPrimitiveType)
                            .invoke(ruleBuilder, true)
                    }
                }

                val mixingRule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder)

                // MIX_TYPE_PLAYERS AudioMix uses output channel mask (CHANNEL_OUT_STEREO).
                val mixFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()

                val mixBuilder = mixBuilderClass.getConstructor(mixingRuleClass).newInstance(mixingRule)
                mixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, mixFormat)
                mixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
                    .invoke(mixBuilder, routeLoopBackRender)
                val audioMix = mixBuilderClass.getMethod("build").invoke(mixBuilder)
                    ?: throw IllegalStateException("AudioMix.Builder.build() returned null")

                val policyBuilder = policyBuilderClass.getConstructor(Context::class.java).newInstance(fakeContext)
                policyBuilderClass.getMethod("addMix", audioMixClass).invoke(policyBuilder, audioMix)
                runCatching {
                    policyBuilderClass.getMethod("setLooper", android.os.Looper::class.java)
                        .invoke(policyBuilder, env.callbackLooper)
                }
                val builtPolicy = policyBuilderClass.getMethod("build").invoke(policyBuilder)
                    ?: throw IllegalStateException("AudioPolicy.Builder.build() returned null")
                audioPolicy = builtPolicy

                val registerMethod = AudioManager::class.java.getMethod("registerAudioPolicy", policyClass)
                val regStatus = registerMethod.invoke(audioManager, builtPolicy) as? Int ?: -1
                if (regStatus != AUDIO_MANAGER_SUCCESS) {
                    errors.add("$attemptLabel -> registerAudioPolicy returned $regStatus")
                    return null
                }
                policyRegistered = true

                // Strategy A: Official AudioPolicy.createAudioRecordSink(mix).
                // Strategy B: AudioRecord.Builder bound to the registered mix address with explicit
                // FakeContext + setPrivacySensitive(false) to avoid Android 15/16 EX_SECURITY!
                val sinkResult = createAudioRecordForRegisteredMix(
                    policyClass = policyClass,
                    audioPolicy = builtPolicy,
                    audioMixClass = audioMixClass,
                    audioMix = audioMix,
                    fakeContext = fakeContext,
                    sampleRate = sampleRate
                )
                audioRecord = sinkResult.first
                val sinkMethodName = sinkResult.second

                audioRecord.startRecording()
                if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IllegalStateException("AudioRecord failed to enter RECORDSTATE_RECORDING")
                }

                aacCodec = createAndStartAacEncoder(sampleRate)

                return InternalAudioPipeline(
                    audioManager = audioManager,
                    audioPolicy = builtPolicy,
                    audioRecord = audioRecord,
                    aacCodec = aacCodec,
                    sampleRateHz = sampleRate,
                    strategyDescription = "$attemptLabel [$sinkMethodName]"
                )
            } catch (t: Throwable) {
                val rootCause = t.cause ?: t
                errors.add("$attemptLabel -> ${rootCause.javaClass.simpleName}: ${rootCause.message}")

                runCatching { aacCodec?.stop() }
                runCatching { aacCodec?.release() }
                runCatching { audioRecord?.stop() }
                runCatching { audioRecord?.release() }
                if (policyRegistered && audioManager != null && audioPolicy != null) {
                    unregisterAudioPolicySafely(audioManager, audioPolicy)
                }
                return null
            }
        }

        private fun createAudioRecordForRegisteredMix(
            policyClass: Class<*>,
            audioPolicy: Any,
            audioMixClass: Class<*>,
            audioMix: Any,
            fakeContext: AppProcessEnvironment.FakeContext,
            sampleRate: Int
        ): Pair<AudioRecord, String> {
            val errors = mutableListOf<String>()

            // Sink Strategy A: policy.createAudioRecordSink(mix)
            try {
                val sink = policyClass
                    .getMethod("createAudioRecordSink", audioMixClass)
                    .invoke(audioPolicy, audioMix) as? AudioRecord
                if (sink != null && sink.state == AudioRecord.STATE_INITIALIZED) {
                    return sink to "createAudioRecordSink"
                }
                runCatching { sink?.release() }
                errors.add("createAudioRecordSink returned uninitialized/null")
            } catch (t: Throwable) {
                val cause = t.cause ?: t
                errors.add("createAudioRecordSink: ${cause.javaClass.simpleName}: ${cause.message}")
            }

            // Sink Strategy B: AudioRecord.Builder bound to the registered AudioMix address tag
            // with explicit FakeContext (AttributionSource) and setPrivacySensitive(false).
            val mixRegistration = runCatching {
                audioMixClass.getMethod("getRegistration").invoke(audioMix) as? String
            }.getOrNull()

            if (!mixRegistration.isNullOrBlank()) {
                val attrBuilder = AudioAttributes.Builder()
                attrBuilder.javaClass
                    .getMethod("setInternalCapturePreset", Int::class.javaPrimitiveType)
                    .invoke(attrBuilder, MediaRecorder.AudioSource.REMOTE_SUBMIX)
                attrBuilder.javaClass
                    .getMethod("addTag", String::class.java)
                    .invoke(attrBuilder, "addr=$mixRegistration")
                runCatching {
                    attrBuilder.javaClass
                        .getMethod("addTag", String::class.java)
                        .invoke(attrBuilder, "fixedVolume")
                }
                val captureAttrs = attrBuilder.build()

                val inFormat = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()

                val minBuf = AudioRecord.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(AAC_FRAME_BYTES * 2)
                val bufSize = maxOf(minBuf * 2, AAC_FRAME_BYTES * 4)

                val recordBuilder = AudioRecord.Builder()
                    .setAudioFormat(inFormat)
                    .setBufferSizeInBytes(bufSize)

                recordBuilder.javaClass
                    .getMethod("setAudioAttributes", AudioAttributes::class.java)
                    .invoke(recordBuilder, captureAttrs)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching {
                        recordBuilder.javaClass
                            .getMethod("setContext", Context::class.java)
                            .invoke(recordBuilder, fakeContext)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching {
                        recordBuilder.javaClass
                            .getMethod("setPrivacySensitive", Boolean::class.javaPrimitiveType)
                            .invoke(recordBuilder, false)
                    }
                }

                val built = try {
                    recordBuilder.build()
                } catch (denied: SecurityException) {
                    throw IllegalStateException("Internal audio capture permission denied", denied)
                }
                if (built.state == AudioRecord.STATE_INITIALIZED) {
                    return built to "AudioRecord.Builder(addr=$mixRegistration)"
                }
                runCatching { built.release() }
                errors.add("AudioRecord.Builder returned STATE_UNINITIALIZED")
            } else {
                errors.add("mix.getRegistration() was empty")
            }

            throw IllegalStateException(errors.joinToString("; "))
        }

        private fun createAndStartAacEncoder(sampleRate: Int): MediaCodec {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                sampleRate,
                CHANNEL_COUNT
            ).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, AAC_BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, AAC_FRAME_BYTES * 4)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                return codec
            } catch (t: Throwable) {
                runCatching { codec.release() }
                throw t
            }
        }

        private fun addUsageRule(
            ruleBuilderClass: Class<*>,
            ruleBuilder: Any,
            attrs: AudioAttributes,
            matchUsageRule: Int
        ) {
            val addRule = runCatching {
                ruleBuilderClass.getMethod("addRule", AudioAttributes::class.java, Int::class.javaPrimitiveType)
            }.getOrNull()
            if (addRule != null) {
                addRule.invoke(ruleBuilder, attrs, matchUsageRule)
                return
            }
            val addMixRule = ruleBuilderClass.getMethod("addMixRule", Int::class.javaPrimitiveType, Any::class.java)
            addMixRule.invoke(ruleBuilder, matchUsageRule, attrs)
        }

        private fun obtainAudioManager(context: Context): AudioManager? {
            val fromService = runCatching {
                context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            }.getOrNull()
            if (fromService != null) return fromService

            return runCatching {
                val ctor = AudioManager::class.java.getDeclaredConstructor(Context::class.java)
                ctor.isAccessible = true
                ctor.newInstance(context)
            }.getOrNull()
        }

        private fun unregisterAudioPolicySafely(audioManager: AudioManager, audioPolicy: Any) {
            val policyClass = audioPolicy.javaClass
            val syncSucceeded = runCatching {
                AudioManager::class.java
                    .getMethod("unregisterAudioPolicy", policyClass)
                    .invoke(audioManager, audioPolicy)
                true
            }.getOrDefault(false)

            if (!syncSucceeded) {
                runCatching {
                    AudioManager::class.java
                        .getMethod("unregisterAudioPolicyAsync", policyClass)
                        .invoke(audioManager, audioPolicy)
                }
            }
        }

        private fun readStaticInt(cls: Class<*>, fieldName: String, fallback: Int): Int {
            return runCatching { cls.getField(fieldName).getInt(null) }.getOrDefault(fallback)
        }
    }
}
