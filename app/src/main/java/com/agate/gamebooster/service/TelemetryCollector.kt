package com.agate.gamebooster.service

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.model.TelemetryData
import com.agate.gamebooster.root.RootManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class TelemetryCollector(
    private val scope: CoroutineScope,
    context: Context? = null
) {
    private var customSampler: (() -> TelemetryData)? = null

    internal constructor(
        scope: CoroutineScope,
        sampleOverride: () -> TelemetryData
    ) : this(scope, null) {
        customSampler = sampleOverride
    }

    internal data class LatencyParseResult(
        val fps: Int,
        val markUnsupported: Boolean
    )

    internal data class FrameDumpResult(
        val fps: Int,
        val nextLastFrameCount: Long,
        val nextLastSampleTimeMs: Long,
        val nextCurrentFps: Int
    )

    companion object {
        private const val TAG = "TelemetryCollector"
        private val LAYER_META_MARKERS = arrayOf(" parentId=", " relativeParentId=", " z=")
        private val FRAME_REGEX = Regex("""frame=(\d+)""")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val POSIX_ERE_META_REGEX = Regex("""([.^$*+?()\[\]{}|\\])""")

        internal fun escapePosixEre(literal: String): String {
            return POSIX_ERE_META_REGEX.replace(literal) { "\\${it.value}" }
        }

        internal fun buildPosixEreSurfacePattern(pkg: String?): String {
            val trimmed = pkg?.trim()
            if (trimmed.isNullOrEmpty()) return "SurfaceView"
            return "(${escapePosixEre(trimmed)}|SurfaceView)"
        }

        internal fun buildScopedFrameDumpPattern(cachedLayerName: String?, pkg: String?): String {
            val layer = cachedLayerName?.trim()
            if (!layer.isNullOrEmpty()) {
                return escapePosixEre(layer)
            }
            return buildPosixEreSurfacePattern(pkg)
        }

        internal fun unwrapLayerName(raw: String): String {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("RequestedLayerState{") || !trimmed.endsWith("}")) {
                return trimmed
            }
            val body = trimmed.removePrefix("RequestedLayerState{").removeSuffix("}").trim()
            var metaIdx = Int.MAX_VALUE
            for (marker in LAYER_META_MARKERS) {
                val idx = body.lastIndexOf(marker)
                if (idx in 1 until metaIdx) {
                    metaIdx = idx
                }
            }
            return (if (metaIdx != Int.MAX_VALUE) body.substring(0, metaIdx) else body).trim()
        }

        internal fun isRenderableGameLayer(layer: String): Boolean {
            if (layer.isEmpty()) return false
            return !layer.startsWith("Background", ignoreCase = true) &&
                !layer.startsWith("ActivityRecord", ignoreCase = true) &&
                !layer.startsWith("Wallpaper", ignoreCase = true) &&
                !layer.startsWith("Splash Screen", ignoreCase = true) &&
                !layer.startsWith("SnapshotStartingWindow", ignoreCase = true)
        }

        internal fun sanitizeFiniteFloat(value: Double, fallback: Float = 0f): Float {
            val f = value.toFloat()
            return if (f.isFinite()) f else fallback
        }

        internal fun sanitizeFiniteDouble(value: Double, fallback: Double = 0.0): Double {
            return if (value.isFinite()) value else fallback
        }

        internal fun resolveThrottlingDisabled(
            statusJson: JSONObject?,
            sessionThermalBypassApplied: Boolean,
            isThermalBypassTripped: Boolean
        ): Boolean {
            val bypassActive = statusJson?.optBoolean("thermalBypassActive", false)
                ?: sessionThermalBypassApplied
            return bypassActive && !isThermalBypassTripped
        }

        /**
         * Parses `dumpsys SurfaceFlinger --latency <layer>` rows. Marks BLAST layers that return
         * empty or all-zero (`latestTs == 0L`) rows as unsupported so polling backs off.
         */
        internal fun parseLatencyOutput(lines: List<String>, nowNs: Long): LatencyParseResult {
            if (lines.size <= 2) {
                return LatencyParseResult(fps = 0, markUnsupported = true)
            }
            val windowStart = nowNs - 1_000_000_000L
            var countInWindow = 0
            var latestTs = 0L
            for (i in 1 until lines.size) {
                val trimmed = lines[i].trim()
                if (trimmed.isEmpty()) continue
                val parts = trimmed.split(WHITESPACE_REGEX)
                val actualNs = parts.getOrNull(1)?.toLongOrNull() ?: continue
                if (actualNs <= 0L || actualNs >= Long.MAX_VALUE) continue
                if (actualNs > latestTs) latestTs = actualNs
                if (actualNs in windowStart..nowNs) {
                    countInWindow++
                }
            }
            if (latestTs == 0L) {
                return LatencyParseResult(fps = 0, markUnsupported = true)
            }
            if ((nowNs - latestTs) <= 1_200_000_000L && countInWindow > 0) {
                return LatencyParseResult(fps = countInWindow.coerceIn(1, 144), markUnsupported = false)
            }
            return LatencyParseResult(fps = 0, markUnsupported = false)
        }

        /**
         * Computes FPS from SurfaceFlinger `frame=<n>` deltas while retaining [previousFps]
         * when `dtMs < 400ms` instead of flashing `0`.
         */
        internal fun computeFrameDumpFps(
            currentMaxFrame: Long,
            nowMs: Long,
            lastFrameCount: Long,
            lastSampleTimeMs: Long,
            previousFps: Int
        ): FrameDumpResult {
            if (currentMaxFrame > 0L && lastFrameCount > 0L && currentMaxFrame >= lastFrameCount) {
                val dtMs = nowMs - lastSampleTimeMs
                val dFrames = currentMaxFrame - lastFrameCount
                return when {
                    dtMs in 400L..4000L -> {
                        val calculated = ((dFrames * 1000f) / dtMs).roundToInt().coerceIn(0, 144)
                        FrameDumpResult(
                            fps = calculated,
                            nextLastFrameCount = currentMaxFrame,
                            nextLastSampleTimeMs = nowMs,
                            nextCurrentFps = calculated
                        )
                    }
                    dtMs > 4000L -> {
                        FrameDumpResult(
                            fps = 0,
                            nextLastFrameCount = currentMaxFrame,
                            nextLastSampleTimeMs = nowMs,
                            nextCurrentFps = 0
                        )
                    }
                    else -> {
                        FrameDumpResult(
                            fps = previousFps,
                            nextLastFrameCount = lastFrameCount,
                            nextLastSampleTimeMs = lastSampleTimeMs,
                            nextCurrentFps = previousFps
                        )
                    }
                }
            }
            if (currentMaxFrame > 0L) {
                return FrameDumpResult(
                    fps = 0,
                    nextLastFrameCount = currentMaxFrame,
                    nextLastSampleTimeMs = nowMs,
                    nextCurrentFps = 0
                )
            }
            return FrameDumpResult(
                fps = 0,
                nextLastFrameCount = lastFrameCount,
                nextLastSampleTimeMs = lastSampleTimeMs,
                nextCurrentFps = 0
            )
        }
    }

    private class SamplingState {
        val nativeBuf = LongArray(12)
        var lastFrameCount: Long = -1L
        var lastSampleTimeMs: Long = 0L
        var currentFps: Int = 0
        var cachedLayerName: String? = null
        var cachedLayerPkg: String? = null
        var unsupportedLatencyLayer: String? = null
        var layerRefreshCounter: Int = 0
        var latencyProbeTick: Int = 0
        var frameDumpTick: Int = 0
    }

    private val powerManager: PowerManager? =
        context?.applicationContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val _telemetry = MutableStateFlow(TelemetryData())
    val telemetry: StateFlow<TelemetryData> = _telemetry.asStateFlow()

    private var job: Job? = null

    fun start(intervalMs: Long = 1000L) {
        if (job?.isActive == true) return
        val safeIntervalMs = intervalMs.coerceAtLeast(20L)

        job = scope.launch(Dispatchers.IO) {
            val state = SamplingState()
            while (isActive) {
                if (powerManager?.isInteractive != false) {
                    try {
                        val data = customSampler?.invoke() ?: collectTelemetry(state)
                        _telemetry.value = data
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Log.w(TAG, "Telemetry sample error: ${e.message}")
                    }
                }
                delay(safeIntervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun readSysfsDirect(path: String): String {
        return try {
            File(path).bufferedReader().use { it.readLine()?.trim() ?: "" }
        } catch (_: Exception) {
            ""
        }
    }

    private fun collectTelemetry(state: SamplingState): TelemetryData {
        val nativeBuf = state.nativeBuf
        val jniAttempted = GameSpaceNative.canUseDirectJni()
        val jniOk = jniAttempted && GameSpaceNative.nativeReadTelemetry(nativeBuf)

        val cpuLittleJni = if (jniOk) nativeBuf[0].toInt() else -1
        val cpuBigJni = if (jniOk) nativeBuf[1].toInt() else -1
        val cpuPrimeJni = if (jniOk) nativeBuf[2].toInt() else -1
        val gpuMhzJni = if (jniOk) nativeBuf[3].toInt() else -1
        val gpuLoadJni = if (jniOk) nativeBuf[4].toInt() else -1
        val socMilliCJni = if (jniOk) nativeBuf[5] else -1L
        val batDeciCJni = if (jniOk) nativeBuf[6] else -1L
        val voltUvJni = if (jniOk) nativeBuf[7] else -1L
        val currUaJni = if (jniOk) nativeBuf[8] else Long.MIN_VALUE
        val chargeStopJni = if (jniOk) nativeBuf[10].toInt() else -1

        val coreSelinuxDenied = !jniOk ||
            socMilliCJni <= 0L ||
            batDeciCJni <= 0L ||
            chargeStopJni < 0 ||
            (gpuMhzJni < 0 && RootManager.isRootGranted())
        val needsCliFallback = coreSelinuxDenied || gpuMhzJni < 0

        if (jniAttempted) {
            if (coreSelinuxDenied) {
                GameSpaceNative.recordDirectJniFailure()
            } else {
                GameSpaceNative.recordDirectJniSuccess()
            }
        }

        val statusJson: JSONObject? = if (needsCliFallback) {
            RustEngineBridge.execStatusJson()
        } else {
            null
        }

        val cpuLittle = when {
            cpuLittleJni > 0 -> cpuLittleJni
            (statusJson?.optInt("cpuLittleMhz", 0) ?: 0) > 0 -> statusJson?.optInt("cpuLittleMhz", 0) ?: 0
            else -> readSysfsDirect("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq").toIntOrNull()?.div(1000) ?: 0
        }
        val cpuBig = when {
            cpuBigJni > 0 -> cpuBigJni
            (statusJson?.optInt("cpuBigMhz", 0) ?: 0) > 0 -> statusJson?.optInt("cpuBigMhz", 0) ?: 0
            else -> readSysfsDirect("/sys/devices/system/cpu/cpu4/cpufreq/scaling_cur_freq").toIntOrNull()?.div(1000) ?: 0
        }
        val cpuPrime = when {
            cpuPrimeJni > 0 -> cpuPrimeJni
            (statusJson?.optInt("cpuPrimeMhz", 0) ?: 0) > 0 -> statusJson?.optInt("cpuPrimeMhz", 0) ?: 0
            else -> readSysfsDirect("/sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq").toIntOrNull()?.div(1000)
                ?: if (cpuBig > 0) cpuBig else cpuLittle
        }

        val gpuFreqMhz = if (gpuMhzJni >= 0) gpuMhzJni else (statusJson?.optInt("gpuMhz", 0) ?: 0)
        val gpuLoadPct = if (gpuLoadJni >= 0) gpuLoadJni else (statusJson?.optInt("gpuLoadPct", 0) ?: 0)
        val tempCpu = if (socMilliCJni > 0L) {
            socMilliCJni / 1000.0f
        } else {
            sanitizeFiniteFloat(statusJson?.optDouble("socTempC", 0.0) ?: 0.0, 0f)
        }
        val tempBattery = if (batDeciCJni > 0L) {
            batDeciCJni / 10.0f
        } else {
            sanitizeFiniteFloat(statusJson?.optDouble("batTempC", 0.0) ?: 0.0, 0f)
        }

        val voltMicro = if (voltUvJni > 0L) {
            voltUvJni.toDouble()
        } else {
            sanitizeFiniteDouble(statusJson?.optDouble("voltageNowUv", 0.0) ?: 0.0, 0.0)
        }
        val currMicro = if (currUaJni != Long.MIN_VALUE) {
            currUaJni.toDouble()
        } else {
            sanitizeFiniteDouble(statusJson?.optDouble("currentNowUa", 0.0) ?: 0.0, 0.0)
        }
        val watt = if (voltMicro > 0.0) {
            abs((voltMicro / 1_000_000.0) * (currMicro / 1_000_000.0))
                .toFloat()
                .takeIf { it.isFinite() } ?: 0f
        } else {
            0f
        }
        val isBypass = when (chargeStopJni) {
            1 -> true
            0 -> false
            else -> statusJson?.optBoolean("chargeStop", false) ?: false
        }
        val isThrottlingDisabled = resolveThrottlingDisabled(
            statusJson = statusJson,
            sessionThermalBypassApplied = GameDetectorService.sessionThermalBypassApplied,
            isThermalBypassTripped = GameDetectorService.isThermalBypassTripped
        )

        val pkg = GameDetectorService.activeGamePackage
        val latencyFps = sampleFpsViaLatency(pkg, state)
        val finalFps = if (latencyFps > 0) {
            state.currentFps = latencyFps
            latencyFps
        } else {
            sampleFpsViaFrameDump(pkg, state)
        }

        val frameTimeMs = if (finalFps > 0) 1000f / finalFps else 0f

        return TelemetryData(
            fps = finalFps,
            frameTimeMs = frameTimeMs,
            cpuLittleMhz = cpuLittle,
            cpuBigMhz = cpuBig,
            cpuPrimeMhz = cpuPrime,
            cpuTemp = tempCpu,
            gpuMhz = gpuFreqMhz,
            gpuLoadPct = gpuLoadPct,
            tempSoc = tempCpu,
            tempBattery = tempBattery,
            powerWatt = watt,
            isBypassCharging = isBypass,
            isThrottlingDisabled = isThrottlingDisabled
        )
    }

    private fun resolveTargetLayer(pkg: String?, state: SamplingState): String? {
        if (pkg != state.cachedLayerPkg || state.layerRefreshCounter % 5 == 0) {
            if (pkg != state.cachedLayerPkg) {
                state.lastFrameCount = -1L
                state.lastSampleTimeMs = 0L
                state.currentFps = 0
            }
            val layers = RootManager.executeAndGetOutput("dumpsys SurfaceFlinger --list 2>/dev/null")
                .asSequence()
                .map(::unwrapLayerName)
                .filter(::isRenderableGameLayer)
                .toList()
            val resolved = if (!pkg.isNullOrEmpty()) {
                layers.firstOrNull { it.contains("SurfaceView", ignoreCase = true) && it.contains(pkg, ignoreCase = true) }
                    ?: layers.firstOrNull { it.contains(pkg, ignoreCase = true) }
            } else {
                layers.firstOrNull { it.contains("SurfaceView", ignoreCase = true) }
            }
            if (resolved != state.cachedLayerName || pkg != state.cachedLayerPkg) {
                state.unsupportedLatencyLayer = null
                if (resolved != state.cachedLayerName) {
                    state.lastFrameCount = -1L
                    state.lastSampleTimeMs = 0L
                }
            }
            state.cachedLayerName = resolved
            state.cachedLayerPkg = pkg
        }
        state.layerRefreshCounter++
        return state.cachedLayerName
    }

    private fun sampleFpsViaLatency(pkg: String?, state: SamplingState): Int {
        val layer = resolveTargetLayer(pkg, state) ?: return 0
        val tick = state.latencyProbeTick++
        if (layer == state.unsupportedLatencyLayer && tick % 5 != 0) {
            return 0
        }
        val lines = RootManager.executeAndGetOutput(
            "dumpsys SurfaceFlinger --latency ${RootManager.quoteShellArg(layer)} 2>/dev/null"
        )
        val parsed = parseLatencyOutput(lines, System.nanoTime())
        if (parsed.markUnsupported) {
            state.unsupportedLatencyLayer = layer
            return 0
        }
        if (parsed.fps > 0) {
            state.unsupportedLatencyLayer = null
        }
        return parsed.fps
    }

    private fun sampleFpsViaFrameDump(pkg: String?, state: SamplingState): Int {
        val now = SystemClock.uptimeMillis()
        val tick = state.frameDumpTick++
        if (tick % 2 != 0 && state.lastSampleTimeMs > 0L && (now - state.lastSampleTimeMs) <= 2500L) {
            return state.currentFps
        }
        val sfPattern = buildScopedFrameDumpPattern(state.cachedLayerName, pkg)
        val sfCmd = "dumpsys SurfaceFlinger 2>/dev/null | grep -A 2 -E -i ${RootManager.quoteShellArg(sfPattern)} | grep -oE 'frame=[0-9]+'"
        var frameLines = RootManager.executeAndGetOutput(sfCmd)
        if (frameLines.isEmpty() && !state.cachedLayerName.isNullOrEmpty() && !pkg.isNullOrEmpty()) {
            // Fallback to package-scoped SurfaceView pattern only if the exact layer header changed.
            val fallbackPattern = buildPosixEreSurfacePattern(pkg)
            val fallbackCmd = "dumpsys SurfaceFlinger 2>/dev/null | grep -A 2 -E -i ${RootManager.quoteShellArg(fallbackPattern)} | grep -oE 'frame=[0-9]+'"
            frameLines = RootManager.executeAndGetOutput(fallbackCmd)
        }
        val currentMaxFrame = frameLines.mapNotNull { line ->
            FRAME_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull()
        }.maxOrNull() ?: -1L

        val result = computeFrameDumpFps(
            currentMaxFrame = currentMaxFrame,
            nowMs = now,
            lastFrameCount = state.lastFrameCount,
            lastSampleTimeMs = state.lastSampleTimeMs,
            previousFps = state.currentFps
        )
        state.lastFrameCount = result.nextLastFrameCount
        state.lastSampleTimeMs = result.nextLastSampleTimeMs
        state.currentFps = result.nextCurrentFps
        return result.fps
    }
}
