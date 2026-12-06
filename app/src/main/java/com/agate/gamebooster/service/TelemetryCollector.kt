package com.agate.gamebooster.service

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.model.TelemetryData
import com.agate.gamebooster.root.RootManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class TelemetryCollector(
    private val scope: CoroutineScope,
    context: Context? = null
) {
    companion object {
        @Volatile
        private var directJniBlockedBySelinux: Boolean = false
    }

    private val powerManager: PowerManager? =
        context?.applicationContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val _telemetry = MutableStateFlow(TelemetryData())
    val telemetry: StateFlow<TelemetryData> = _telemetry.asStateFlow()

    private var job: Job? = null
    private val nativeBuf = LongArray(12)

    private var lastFrameCount: Long = -1L
    private var lastSampleTimeMs: Long = 0L
    private var currentFps: Int = 0
    private var cachedLayerName: String? = null
    private var cachedLayerPkg: String? = null
    private var unsupportedLatencyLayer: String? = null
    private var layerRefreshCounter: Int = 0
    private var latencyProbeTick: Int = 0
    private var frameDumpTick: Int = 0
    private val frameRegex = Regex("""frame=(\d+)""")
    private val whitespaceRegex = Regex("\\s+")

    fun start(intervalMs: Long = 1000L) {
        if (job?.isActive == true) return

        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                if (powerManager?.isInteractive != false) {
                    val data = collectTelemetry()
                    _telemetry.value = data
                }
                delay(intervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        lastFrameCount = -1L
        lastSampleTimeMs = 0L
        currentFps = 0
        cachedLayerName = null
        cachedLayerPkg = null
        unsupportedLatencyLayer = null
        layerRefreshCounter = 0
        latencyProbeTick = 0
        frameDumpTick = 0
    }

    private fun readSysfsDirect(path: String): String {
        return try {
            File(path).bufferedReader().use { it.readLine()?.trim() ?: "" }
        } catch (e: Exception) {
            ""
        }
    }

    private fun collectTelemetry(): TelemetryData {
        val jniOk = !directJniBlockedBySelinux &&
            GameSpaceNative.isLoaded &&
            GameSpaceNative.nativeReadTelemetry(nativeBuf)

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
            chargeStopJni < 0
        val needsCliFallback = coreSelinuxDenied ||
            socMilliCJni <= 0L ||
            batDeciCJni <= 0L ||
            chargeStopJni < 0 ||
            gpuMhzJni < 0

        if (coreSelinuxDenied && GameSpaceNative.isLoaded) {
            directJniBlockedBySelinux = true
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
        val tempCpu = if (socMilliCJni > 0L) (socMilliCJni / 1000.0f) else (statusJson?.optDouble("socTempC", 0.0)?.toFloat() ?: 0f)
        val tempBattery = if (batDeciCJni > 0L) (batDeciCJni / 10.0f) else (statusJson?.optDouble("batTempC", 0.0)?.toFloat() ?: 0f)

        val voltMicro = if (voltUvJni > 0L) voltUvJni.toDouble() else (statusJson?.optDouble("voltageNowUv", 0.0) ?: 0.0)
        val currMicro = if (currUaJni != Long.MIN_VALUE) currUaJni.toDouble() else (statusJson?.optDouble("currentNowUa", 0.0) ?: 0.0)
        val watt = if (voltMicro > 0.0) {
            abs((voltMicro / 1_000_000.0) * (currMicro / 1_000_000.0)).toFloat()
        } else {
            0f
        }
        val isBypass = when (chargeStopJni) {
            1 -> true
            0 -> false
            else -> statusJson?.optBoolean("chargeStop", false) ?: false
        }
        val isThrottlingDisabled = statusJson?.optBoolean("tuningActive", false)
            ?: (GameDetectorService.activeGamePackage != null)

        val pkg = GameDetectorService.activeGamePackage
        val latencyFps = sampleFpsViaLatency(pkg)
        val finalFps = if (latencyFps > 0) {
            currentFps = latencyFps
            latencyFps
        } else {
            sampleFpsViaFrameDump(pkg)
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

    private fun unwrapLayerName(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("RequestedLayerState{") || !trimmed.endsWith("}")) {
            return trimmed
        }
        val body = trimmed.removePrefix("RequestedLayerState{").removeSuffix("}").trim()
        val metaIdx = listOf(" parentId=", " relativeParentId=", " z=")
            .map { body.lastIndexOf(it) }
            .filter { it > 0 }
            .minOrNull()
        return (if (metaIdx != null) body.substring(0, metaIdx) else body).trim()
    }

    private fun isRenderableGameLayer(layer: String): Boolean {
        if (layer.isEmpty()) return false
        return !layer.startsWith("Background", ignoreCase = true) &&
            !layer.startsWith("ActivityRecord", ignoreCase = true) &&
            !layer.startsWith("Wallpaper", ignoreCase = true) &&
            !layer.startsWith("Splash Screen", ignoreCase = true) &&
            !layer.startsWith("SnapshotStartingWindow", ignoreCase = true)
    }

    private fun resolveTargetLayer(pkg: String?): String? {
        if (pkg != cachedLayerPkg || layerRefreshCounter % 5 == 0) {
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
            if (resolved != cachedLayerName || pkg != cachedLayerPkg) {
                unsupportedLatencyLayer = null
            }
            cachedLayerName = resolved
            cachedLayerPkg = pkg
        }
        layerRefreshCounter++
        return cachedLayerName
    }

    private fun sampleFpsViaLatency(pkg: String?): Int {
        val layer = resolveTargetLayer(pkg) ?: return 0
        val tick = latencyProbeTick++
        if (layer == unsupportedLatencyLayer && tick % 5 != 0) {
            return 0
        }
        val lines = RootManager.executeAndGetOutput(
            "dumpsys SurfaceFlinger --latency ${RootManager.quoteShellArg(layer)} 2>/dev/null"
        )
        if (lines.size <= 2) {
            unsupportedLatencyLayer = layer
            return 0
        }
        val nowNs = System.nanoTime()
        val windowStart = nowNs - 1_000_000_000L
        var countInWindow = 0
        var latestTs = 0L
        for (i in 1 until lines.size) {
            val trimmed = lines[i].trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.split(whitespaceRegex)
            val actualNs = parts.getOrNull(1)?.toLongOrNull() ?: continue
            if (actualNs <= 0L || actualNs >= Long.MAX_VALUE) continue
            if (actualNs > latestTs) latestTs = actualNs
            if (actualNs in windowStart..nowNs) {
                countInWindow++
            }
        }
        if (latestTs > 0L && (nowNs - latestTs) <= 1_200_000_000L && countInWindow > 0) {
            unsupportedLatencyLayer = null
            return countInWindow.coerceIn(1, 144)
        }
        return 0
    }

    private fun sampleFpsViaFrameDump(pkg: String?): Int {
        val now = SystemClock.uptimeMillis()
        val tick = frameDumpTick++
        if (tick % 2 != 0 && lastSampleTimeMs > 0L && (now - lastSampleTimeMs) <= 2500L) {
            return currentFps
        }
        val sfPattern = if (!pkg.isNullOrEmpty()) {
            "(${Regex.escape(pkg)}|SurfaceView)"
        } else {
            "SurfaceView"
        }
        val sfCmd = "dumpsys SurfaceFlinger 2>/dev/null | grep -A 2 -E -i ${RootManager.quoteShellArg(sfPattern)} | grep -oE 'frame=[0-9]+'"
        val frameLines = RootManager.executeAndGetOutput(sfCmd)
        val currentMaxFrame = frameLines.mapNotNull { line ->
            frameRegex.find(line)?.groupValues?.get(1)?.toLongOrNull()
        }.maxOrNull() ?: -1L

        var calculatedFps = 0
        if (currentMaxFrame > 0L && lastFrameCount > 0L && currentMaxFrame >= lastFrameCount) {
            val dtMs = now - lastSampleTimeMs
            val dFrames = currentMaxFrame - lastFrameCount
            if (dtMs in 400..4000) {
                val rawFps = ((dFrames * 1000f) / dtMs).roundToInt()
                calculatedFps = rawFps.coerceIn(0, 144)
                currentFps = calculatedFps
                lastFrameCount = currentMaxFrame
                lastSampleTimeMs = now
            } else if (dtMs > 4000L) {
                lastFrameCount = currentMaxFrame
                lastSampleTimeMs = now
                currentFps = 0
            }
        } else if (currentMaxFrame > 0L) {
            lastFrameCount = currentMaxFrame
            lastSampleTimeMs = now
            currentFps = 0
        } else {
            currentFps = 0
        }
        return calculatedFps
    }
}
