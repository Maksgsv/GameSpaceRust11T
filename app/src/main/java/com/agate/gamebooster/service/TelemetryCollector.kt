package com.agate.gamebooster.service

import android.os.SystemClock
import com.agate.gamebooster.model.TelemetryData
import com.agate.gamebooster.root.RootManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

class TelemetryCollector(
    private val scope: CoroutineScope
) {
    private val _telemetry = MutableStateFlow(TelemetryData())
    val telemetry: StateFlow<TelemetryData> = _telemetry.asStateFlow()

    private var job: Job? = null

    // Frame tracking state
    private var lastFrameCount: Long = -1L
    private var lastSampleTimeMs: Long = 0L
    private var currentFps: Int = 0
    private val frameRegex = Regex("""frame=(\d+)""")

    fun start(intervalMs: Long = 1000L) {
        if (job?.isActive == true) return

        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val data = collectTelemetry()
                _telemetry.value = data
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
    }

    private fun readSysfsDirect(path: String): String {
        return try {
            File(path).bufferedReader().use { it.readLine()?.trim() ?: "" }
        } catch (e: Exception) {
            ""
        }
    }

    private fun collectTelemetry(): TelemetryData {
        // 1. Direct Non-Root Reads for CPU Cluster Frequencies (KHz -> MHz)
        val cpuLittle = readSysfsDirect("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq").toIntOrNull()?.div(1000) ?: 0
        val cpuBig = readSysfsDirect("/sys/devices/system/cpu/cpu4/cpufreq/scaling_cur_freq").toIntOrNull()?.div(1000) ?: 0
        val cpuPrime = readSysfsDirect("/sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq").toIntOrNull()?.div(1000)
            ?: (if (cpuBig > 0) cpuBig else cpuLittle)

        // 2. Batched Root Execution for GPU, CPU Temp, Battery Telemetry, Bypass, and SurfaceFlinger Game Frames
        val pkg = GameDetectorService.activeGamePackage
        val batchCmd = if (!pkg.isNullOrEmpty()) {
            """
            cat /sys/kernel/ged/hal/current_freqency 2>/dev/null
            echo "@@@"
            cat /sys/kernel/ged/hal/gpu_utilization 2>/dev/null
            echo "@@@"
            cat /sys/module/ged/parameters/gpu_loading 2>/dev/null
            echo "@@@"
            cat /sys/class/thermal/thermal_zone1/temp 2>/dev/null
            echo "@@@"
            cat /sys/class/power_supply/battery/temp 2>/dev/null
            echo "@@@"
            cat /sys/class/power_supply/battery/voltage_now 2>/dev/null
            echo "@@@"
            cat /sys/class/power_supply/battery/current_now 2>/dev/null
            echo "@@@"
            cat /sys/class/power_supply/battery/input_suspend 2>/dev/null
            echo "@@@"
            dumpsys SurfaceFlinger | grep -A 2 -E -i "($pkg|SurfaceView)" | grep -oE "frame=[0-9]+"
            """.trimIndent()
        } else {
            """
            cat /sys/kernel/ged/hal/current_freqency 2>/dev/null
            echo "@@@"
            cat /sys/kernel/ged/hal/gpu_utilization 2>/dev/null
            echo "@@@"
            cat /sys/module/ged/parameters/gpu_loading 2>/dev/null
            echo "@@@"
            cat /sys/class/thermal/thermal_zone1/temp 2>/dev/null
            echo "@@@"
            cat /sys/class/power_supply/battery/temp 2>/dev/null
            echo "@@@"
            cat /sys/class/power_supply/battery/voltage_now 2>/dev/null
            echo "@@@"
            cat /sys/class/power_supply/battery/current_now 2>/dev/null
            echo "@@@"
            cat /sys/class/power_supply/battery/input_suspend 2>/dev/null
            echo "@@@"
            dumpsys SurfaceFlinger | grep -A 2 -i "SurfaceView" | grep -oE "frame=[0-9]+"
            """.trimIndent()
        }

        val outLines = RootManager.executeAndGetOutput(batchCmd)

        // Split output by section separator "@@@"
        val sections = mutableListOf<MutableList<String>>()
        var currentSection = mutableListOf<String>()
        for (line in outLines) {
            if (line.trim() == "@@@") {
                sections.add(currentSection)
                currentSection = mutableListOf()
            } else {
                currentSection.add(line)
            }
        }
        sections.add(currentSection)

        // Section 0: GPU Frequency (/sys/kernel/ged/hal/current_freqency)
        val gpuFreqParts = sections.getOrNull(0)?.firstOrNull()?.trim()?.split("\\s+".toRegex()) ?: emptyList()
        val gpuFreqMhz = if (gpuFreqParts.size >= 2) {
            gpuFreqParts[1].toIntOrNull()?.div(1000) ?: 0
        } else {
            gpuFreqParts.firstOrNull()?.toIntOrNull()?.div(1000) ?: 0
        }

        // Section 1: GPU Utilization (/sys/kernel/ged/hal/gpu_utilization)
        val gpuUtilParts = sections.getOrNull(1)?.firstOrNull()?.trim()?.split("\\s+".toRegex()) ?: emptyList()
        val halGpuLoad = gpuUtilParts.firstOrNull()?.toIntOrNull() ?: 0

        // Section 2: GPU Loading Module Parameter (/sys/module/ged/parameters/gpu_loading)
        val modGpuLoad = sections.getOrNull(2)?.firstOrNull()?.trim()?.toIntOrNull() ?: 0
        val gpuLoadPct = if (modGpuLoad > 0) modGpuLoad else halGpuLoad

        // Section 3: Dedicated CPU/AP Temperature (/sys/class/thermal/thermal_zone1/temp)
        val tempCpuRaw = sections.getOrNull(3)?.firstOrNull()?.trim()?.toFloatOrNull() ?: 0f
        val tempCpu = if (tempCpuRaw > 1000f) tempCpuRaw / 1000f else tempCpuRaw

        // Section 4: Battery Temperature (/sys/class/power_supply/battery/temp)
        val tempBattRaw = sections.getOrNull(4)?.firstOrNull()?.trim()?.toFloatOrNull() ?: 0f
        val tempBattery = if (tempBattRaw > 100f) tempBattRaw / 10f else tempBattRaw

        // Section 5: Battery Voltage Now
        val voltMicro = sections.getOrNull(5)?.firstOrNull()?.trim()?.toDoubleOrNull() ?: 0.0

        // Section 6: Battery Current Now
        val currMicro = sections.getOrNull(6)?.firstOrNull()?.trim()?.toDoubleOrNull() ?: 0.0
        val watt = abs((voltMicro / 1_000_000.0) * (currMicro / 1_000_000.0)).toFloat()

        // Section 7: Bypass Charging Status (/sys/class/power_supply/battery/input_suspend)
        val isBypass = sections.getOrNull(7)?.firstOrNull()?.trim() == "1"

        // Section 8: SurfaceFlinger Game Frames
        val frameLines = sections.getOrNull(8) ?: emptyList()
        val currentMaxFrame = frameLines.mapNotNull { line ->
            frameRegex.find(line)?.groupValues?.get(1)?.toLongOrNull()
        }.maxOrNull() ?: -1L

        // 3. Calculate Real-Time Rendered FPS
        val now = SystemClock.uptimeMillis()
        var calculatedFps = currentFps

        if (currentMaxFrame > 0L && lastFrameCount > 0L && currentMaxFrame >= lastFrameCount) {
            val dtMs = now - lastSampleTimeMs
            val dFrames = currentMaxFrame - lastFrameCount
            if (dtMs in 400..3000) {
                val rawFps = ((dFrames * 1000f) / dtMs).roundToInt()
                calculatedFps = rawFps.coerceIn(0, 144)
                currentFps = calculatedFps
                lastFrameCount = currentMaxFrame
                lastSampleTimeMs = now
            }
        } else if (currentMaxFrame > 0L) {
            lastFrameCount = currentMaxFrame
            lastSampleTimeMs = now
        }

        // If no game surface frames detected, fallback to display dynamic refresh rate
        val finalFps = if (calculatedFps > 0) {
            calculatedFps
        } else if (!pkg.isNullOrEmpty()) {
            currentFps.takeIf { it > 0 } ?: 60
        } else {
            readDisplayRefreshRate()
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
            isThrottlingDisabled = true
        )
    }

    private fun readDisplayRefreshRate(): Int {
        val dispFps = readSysfsDirect("/sys/devices/virtual/mi_display/disp_feature/disp-DSI-0/dynamic_fps").toIntOrNull()
        return dispFps ?: 120
    }
}
