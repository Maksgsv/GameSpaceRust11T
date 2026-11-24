package com.agate.gamebooster.model

/**
 * Touch Game Mode configuration connected directly to touchscreen kernel driver
 * (drivers/input/touchscreen/xiaomi_touch.c)
 */
data class TouchProfile(
    val name: String = "Custom",
    val gameMode: Int = 1,              // Mode 0: 0=Off, 1=On
    val tapSensitivity: Int = 5,        // Mode 2: 1..5 (Tap responsiveness)
    val followPerformance: Int = 5,     // Mode 3: 1..5 (Tracking speed)
    val aimSensitivity: Int = 5,        // Mode 4: 1..5 (Micro-aim precision)
    val tapStability: Int = 5,          // Mode 5: 1..5 (Rapid-fire stability)
    val edgeFilter: Int = 0,            // Mode 7: 0..3 (0=Zero Deadzone)
    val reportRate: Int = 480           // Mode 9: 120, 240, 480 Hz
) {
    companion object {
        val PRESET_FPS_EXTREME = TouchProfile(
            name = "FPS / Shooter Extreme",
            gameMode = 1,
            tapSensitivity = 5,
            followPerformance = 5,
            aimSensitivity = 5,
            tapStability = 4,
            edgeFilter = 0,
            reportRate = 480
        )

        val PRESET_MOBA = TouchProfile(
            name = "MOBA Balanced Edge",
            gameMode = 1,
            tapSensitivity = 5,
            followPerformance = 5,
            aimSensitivity = 3,
            tapStability = 5,
            edgeFilter = 2,
            reportRate = 480
        )

        val PRESET_RHYTHM = TouchProfile(
            name = "Rhythm / Zero Latency",
            gameMode = 1,
            tapSensitivity = 5,
            followPerformance = 4,
            aimSensitivity = 1,
            tapStability = 5,
            edgeFilter = 0,
            reportRate = 480
        )
    }
}
