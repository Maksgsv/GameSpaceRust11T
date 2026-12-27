package com.agate.gamebooster.kernel

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.agate.gamebooster.nativecore.RustCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class GyroHardwareInfo(
    val isAvailable: Boolean = false,
    val sensorName: String = "Unavailable",
    val minDelayUs: Int = 0,
    val maxRateHz: Int = 0
)

/**
 * Thin Android SensorManager wrapper driving 400Hz hardware gyroscope lock;
 * rate estimation runs in Rust (`RustCore.nativeGyroOnSample`).
 */
object GyroBoostController {
    private val stateLock = Any()

    @Volatile
    private var activeGeneration: Long = 0L
    private var isListenerRegistered = false
    private var manualLockRequested = false
    private var gameSessionLockRequested = false
    private var screenPaused = false

    private var sensorManager: SensorManager? = null
    private var sensorListener: SensorEventListener? = null
    private var handlerThread: HandlerThread? = null
    private var lastContext: Context? = null

    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _isManualLockEnabled = MutableStateFlow(false)
    val isManualLockEnabled: StateFlow<Boolean> = _isManualLockEnabled.asStateFlow()

    private val _measuredHz = MutableStateFlow(0)
    val measuredHz: StateFlow<Int> = _measuredHz.asStateFlow()

    private val _hardwareInfo = MutableStateFlow(GyroHardwareInfo())
    val hardwareInfo: StateFlow<GyroHardwareInfo> = _hardwareInfo.asStateFlow()

    fun inspectHardware(context: Context): GyroHardwareInfo {
        val appCtx = context.applicationContext ?: context
        lastContext = appCtx
        val mgr = appCtx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = mgr?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val info = if (sensor != null) {
            val minDelay = sensor.minDelay
            val maxHz = if (minDelay > 0) 1_000_000 / minDelay else 0
            GyroHardwareInfo(
                isAvailable = true,
                sensorName = sensor.name?.takeIf { it.isNotBlank() } ?: "Gyroscope",
                minDelayUs = minDelay,
                maxRateHz = maxHz
            )
        } else {
            GyroHardwareInfo()
        }
        _hardwareInfo.value = info
        return info
    }

    fun setManualLock(context: Context, enabled: Boolean): Boolean {
        val appCtx = context.applicationContext ?: context
        synchronized(stateLock) {
            lastContext = appCtx
            manualLockRequested = enabled
            _isManualLockEnabled.value = enabled
            if (enabled && screenPaused) return false
            val active = syncHardwareLocked(appCtx)
            if (enabled && !active) {
                manualLockRequested = false
                _isManualLockEnabled.value = false
            }
            return active
        }
    }

    fun startGameSession(context: Context): Boolean {
        val appCtx = context.applicationContext ?: context
        synchronized(stateLock) {
            lastContext = appCtx
            gameSessionLockRequested = true
            if (screenPaused) return false
            val active = syncHardwareLocked(appCtx)
            if (!active) {
                gameSessionLockRequested = false
            }
            return active
        }
    }

    fun setGameSessionLock(context: Context, enabled: Boolean): Boolean {
        val appCtx = context.applicationContext ?: context
        synchronized(stateLock) {
            lastContext = appCtx
            gameSessionLockRequested = enabled
            if (!enabled) {
                manualLockRequested = false
                _isManualLockEnabled.value = false
            }
            if (enabled && screenPaused) return false
            val active = syncHardwareLocked(appCtx)
            if (enabled && !active) {
                gameSessionLockRequested = false
            }
            return active
        }
    }

    fun stopGameSession() {
        synchronized(stateLock) {
            gameSessionLockRequested = false
            if (!manualLockRequested && !gameSessionLockRequested) {
                unregisterLocked()
            }
        }
    }

    fun setScreenInteractive(context: Context?, interactive: Boolean) {
        synchronized(stateLock) {
            if (context != null) lastContext = context.applicationContext ?: context
            if (!interactive) {
                screenPaused = true
                unregisterLocked()
            } else {
                screenPaused = false
                val ctx = lastContext
                if ((manualLockRequested || gameSessionLockRequested) && ctx != null) {
                    val active = syncHardwareLocked(ctx)
                    if (!active) {
                        manualLockRequested = false
                        gameSessionLockRequested = false
                        _isManualLockEnabled.value = false
                    }
                }
            }
        }
    }

    private fun syncHardwareLocked(appCtx: Context): Boolean {
        val shouldBeActive = (manualLockRequested || gameSessionLockRequested) && !screenPaused
        if (!shouldBeActive) {
            unregisterLocked()
            return false
        }
        if (isListenerRegistered) return true

        val mgr = appCtx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return false
        val sensor = mgr.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return false
        val minDelay = sensor.minDelay
        _hardwareInfo.value = GyroHardwareInfo(
            isAvailable = true,
            sensorName = sensor.name?.takeIf { it.isNotBlank() } ?: "Gyroscope",
            minDelayUs = minDelay,
            maxRateHz = if (minDelay > 0) 1_000_000 / minDelay else 0
        )

        if (RustCore.isLoaded) RustCore.nativeGyroResetEstimator()
        val gen = ++activeGeneration
        val thread = HandlerThread("AgateGyro400HzLock", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val handler = Handler(thread.looper)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (activeGeneration != gen) return
                val hz = if (RustCore.isLoaded) RustCore.nativeGyroOnSample(event.timestamp) else -1
                if (hz >= 0) {
                    synchronized(stateLock) {
                        if (isListenerRegistered && activeGeneration == gen) {
                            _measuredHz.value = hz
                        }
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        val ok = try {
            mgr.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST, 0, handler)
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            try { thread.quitSafely() } catch (_: Exception) {}
            _isLocked.value = false
            _measuredHz.value = 0
            return false
        }
        sensorManager = mgr
        sensorListener = listener
        handlerThread = thread
        isListenerRegistered = true
        _isLocked.value = true
        return true
    }

    private fun unregisterLocked() {
        activeGeneration++
        isListenerRegistered = false
        try {
            val l = sensorListener
            if (l != null) sensorManager?.unregisterListener(l)
        } catch (_: Exception) {}
        sensorListener = null
        sensorManager = null
        try { handlerThread?.quitSafely() } catch (_: Exception) {}
        handlerThread = null
        if (RustCore.isLoaded) RustCore.nativeGyroResetEstimator()
        _isLocked.value = false
        _measuredHz.value = 0
    }
}
