package com.agate.gamebooster.model

import androidx.compose.runtime.Immutable
import org.json.JSONObject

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
) {
    companion object {
        fun fromJson(obj: JSONObject?): TelemetryData {
            if (obj == null) return TelemetryData()
            return TelemetryData(
                fps = obj.optInt("fps", 0),
                frameTimeMs = obj.optDouble("frameTimeMs", 0.0).toFloat(),
                cpuLittleMhz = obj.optInt("cpuLittleMhz", 0),
                cpuBigMhz = obj.optInt("cpuBigMhz", 0),
                cpuPrimeMhz = obj.optInt("cpuPrimeMhz", 0),
                cpuTemp = obj.optDouble("cpuTemp", 0.0).toFloat(),
                gpuMhz = obj.optInt("gpuMhz", 0),
                gpuLoadPct = obj.optInt("gpuLoadPct", 0),
                tempSoc = obj.optDouble("tempSoc", 0.0).toFloat(),
                tempBattery = obj.optDouble("tempBattery", 0.0).toFloat(),
                powerWatt = obj.optDouble("powerWatt", 0.0).toFloat(),
                isBypassCharging = obj.optBoolean("isBypassCharging", false),
                isThrottlingDisabled = obj.optBoolean("isThrottlingDisabled", false)
            )
        }
    }
}
