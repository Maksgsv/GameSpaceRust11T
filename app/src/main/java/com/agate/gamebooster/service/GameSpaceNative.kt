package com.agate.gamebooster.service

import android.util.Log

object GameSpaceNative {
    private const val TAG = "GameSpaceNative"

    @Volatile
    var isLoaded: Boolean = false
        private set

    init {
        isLoaded = try {
            System.loadLibrary("gamespace_agate")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load libgamespace_agate.so", t)
            false
        }
    }

    @JvmStatic
    external fun nativeInit(): Boolean

    @JvmStatic
    external fun nativeReadBatteryTemp(): Float

    @JvmStatic
    external fun nativeReadMaxSocTemp(): Float

    @JvmStatic
    external fun nativeReadBatteryCapacity(): Int

    @JvmStatic
    external fun nativeTickSafetyMonitor(floorPercent: Int, maxBatTempC: Float): Boolean

    @JvmStatic
    external fun nativeReadTelemetry(outArray: LongArray): Boolean
}
