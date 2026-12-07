package com.agate.gamebooster.service

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

object GameSpaceNative {
    private const val TAG = "GameSpaceNative"
    internal const val JNI_FAIL_THRESHOLD = 3
    internal const val JNI_RETRY_COOLDOWN_MS = 60_000L

    @Volatile
    var isLoaded: Boolean = false
        private set

    private val consecutiveJniFailures = AtomicInteger(0)

    @Volatile
    private var jniBlockedUntilUptimeMs: Long = 0L

    init {
        isLoaded = try {
            System.loadLibrary("gamespace_agate")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load libgamespace_agate.so", t)
            false
        }
    }

    /**
     * Shared transient-safe gate for direct unprivileged JNI sysfs reads.
     * Tolerates brief single-sample glitches before backing off to root CLI for
     * [JNI_RETRY_COOLDOWN_MS], allowing automatic re-probe once cooldown elapses.
     */
    fun canUseDirectJni(nowUptimeMs: Long = SystemClock.uptimeMillis()): Boolean {
        if (!isLoaded) return false
        return isDirectJniAllowed(nowUptimeMs)
    }

    internal fun isDirectJniAllowed(nowUptimeMs: Long): Boolean {
        val blockedUntil = jniBlockedUntilUptimeMs
        if (blockedUntil == 0L) return true
        if (nowUptimeMs >= blockedUntil) {
            jniBlockedUntilUptimeMs = 0L
            consecutiveJniFailures.set(0)
            return true
        }
        return false
    }

    fun recordDirectJniSuccess() {
        consecutiveJniFailures.set(0)
        jniBlockedUntilUptimeMs = 0L
    }

    fun recordDirectJniFailure(nowUptimeMs: Long = SystemClock.uptimeMillis()) {
        if (consecutiveJniFailures.incrementAndGet() >= JNI_FAIL_THRESHOLD) {
            jniBlockedUntilUptimeMs = nowUptimeMs + JNI_RETRY_COOLDOWN_MS
        }
    }

    internal fun resetDirectJniStateForTest() {
        consecutiveJniFailures.set(0)
        jniBlockedUntilUptimeMs = 0L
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
