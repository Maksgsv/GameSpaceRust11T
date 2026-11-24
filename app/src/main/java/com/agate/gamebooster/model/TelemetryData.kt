package com.agate.gamebooster.model

data class TelemetryData(
    val fps: Int = 0,
    val frameTimeMs: Float = 0f,
    val cpuLittleMhz: Int = 0,      // Cluster 0 (Core 0-3 Cortex-A55)
    val cpuBigMhz: Int = 0,         // Cluster 1 (Core 4-6 Cortex-A78)
    val cpuPrimeMhz: Int = 0,       // Cluster 2 (Core 7 Cortex-A78 Ultra 3.0GHz)
    val cpuTemp: Float = 0f,        // CPU Temperature (°C)
    val gpuMhz: Int = 0,            // Mali-G77 GPU Frequency (MHz)
    val gpuLoadPct: Int = 0,        // Mali-G77 GPU Utilization Load (%)
    val tempSoc: Float = 0f,        // Legacy field for compatibility
    val tempBattery: Float = 0f,    // Battery Temperature (°C)
    val powerWatt: Float = 0f,      // Actual power consumption in Watts (V * A)
    val isBypassCharging: Boolean = false,
    val isThrottlingDisabled: Boolean = true
)
