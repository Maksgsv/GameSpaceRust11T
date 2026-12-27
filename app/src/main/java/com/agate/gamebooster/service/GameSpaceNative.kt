package com.agate.gamebooster.service

import android.os.SystemClock
import com.agate.gamebooster.nativecore.RustCore
import java.util.concurrent.atomic.AtomicInteger

/**
 * Frozen 6-function JNI contract backed by `crates/gamespace-jni` (`libgamespace_agate.so`),
 * paired with a 3-failure / 60s direct-JNI backoff circuit breaker.
 */
object GameSpaceNative {
    const val JNI_FAIL_THRESHOLD = 3
    const val JNI_RETRY_COOLDOWN_MS = 60_000L

    private val consecutiveJniFailures = AtomicInteger(0)

    @Volatile
    private var jniBlockedUntilUptimeMs: Long = 0L

    val isLoaded: Boolean
        get() = RustCore.isLoaded

    fun canUseDirectJni(nowUptimeMs: Long = SystemClock.uptimeMillis()): Boolean =
        isLoaded && isDirectJniAllowed(nowUptimeMs)

    internal fun isDirectJniAllowed(nowUptimeMs: Long = SystemClock.uptimeMillis()): Boolean {
        val blockedUntil = jniBlockedUntilUptimeMs
        if (blockedUntil == 0L) return true
        return if (nowUptimeMs >= blockedUntil) {
            jniBlockedUntilUptimeMs = 0L
            consecutiveJniFailures.set(0)
            true
        } else {
            false
        }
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

    @JvmStatic external fun nativeInit(): Boolean
    @JvmStatic external fun nativeReadBatteryTemp(): Float
    @JvmStatic external fun nativeReadMaxSocTemp(): Float
    @JvmStatic external fun nativeReadBatteryCapacity(): Int
    @JvmStatic external fun nativeTickSafetyMonitor(floorPercent: Int, maxBatTempC: Float): Boolean
    @JvmStatic external fun nativeReadTelemetry(outArray: LongArray): Boolean
}
