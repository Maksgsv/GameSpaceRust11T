package com.agate.gamebooster.model

import androidx.compose.runtime.Immutable

@Immutable
data class TelemetryData(
    val fps: Int = 0,
    val frameTimeMs: Float = 0f,
    val cpuLittleMhz: Int = 0,
    val cpuBigMhz: Int = 0,
    val cpuPrimeMhz: Int = 0,
    val cpuTemp: Float = 0f,
    val gpuMhz: Int = 0,
    val gpuLoadPct: Int = 0,
    val tempSoc: Float = 0f,
    val tempBattery: Float = 0f,
    val powerWatt: Float = 0f,
    val isBypassCharging: Boolean = false,
    val isThrottlingDisabled: Boolean = false
)
