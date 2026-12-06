package com.agate.gamebooster.kernel

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class GyroRateEstimator(private val windowNs: Long = 500_000_000L) {
    private var windowStartNs: Long = 0L
    private var sampleCount: Long = 0L

    fun reset() {
        windowStartNs = 0L
        sampleCount = 0L
    }

    fun onSample(timestampNs: Long): Int? {
        if (timestampNs <= 0L) return null
        if (windowStartNs == 0L || timestampNs < windowStartNs) {
            windowStartNs = timestampNs
            sampleCount = 0L
            return null
        }
        sampleCount++
        val elapsedNs = timestampNs - windowStartNs
        if (elapsedNs >= windowNs) {
            val hz = ((sampleCount * 1_000_000_000L) / elapsedNs).toInt().coerceAtLeast(0)
            windowStartNs = timestampNs
            sampleCount = 0L
            return hz
        }
        return null
    }
}

object GyroBoostController {

    private const val TAG = "GyroBoostController"
    private const val RATE_WINDOW_NS = 500_000_000L

    data class GyroHardwareInfo(
        val isAvailable: Boolean = false,
        val sensorName: String = "Unavailable",
        val minDelayUs: Int = 0,
        val maxRateHz: Int = 0
    )

    private val stateLock = Any()

    private var sensorManager: SensorManager? = null
    private var gyroSensor: Sensor? = null
    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null
    private var isListenerRegistered = false
    private var activeSensorListener: SensorEventListener? = null

    @Volatile
    private var activeGeneration: Long = 0L

    private var manualLockRequested = false
    private var gameSessionLockRequested = false

    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _isManualLockEnabled = MutableStateFlow(false)
    val isManualLockEnabled: StateFlow<Boolean> = _isManualLockEnabled.asStateFlow()

    private val _measuredHz = MutableStateFlow(0)
    val measuredHz: StateFlow<Int> = _measuredHz.asStateFlow()

    private val _hardwareInfo = MutableStateFlow(GyroHardwareInfo())
    val hardwareInfo: StateFlow<GyroHardwareInfo> = _hardwareInfo.asStateFlow()

    fun inspectHardware(context: Context): GyroHardwareInfo {
        synchronized(stateLock) {
            val appCtx = context.applicationContext
            val mgr = appCtx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val sensor = mgr?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
            val info = if (sensor != null) {
                val minDelay = sensor.minDelay
                val maxHz = if (minDelay > 0) (1_000_000 / minDelay) else 0
                GyroHardwareInfo(
                    isAvailable = true,
                    sensorName = sensor.name ?: "Gyroscope",
                    minDelayUs = minDelay,
                    maxRateHz = maxHz
                )
            } else {
                GyroHardwareInfo(isAvailable = false)
            }
            _hardwareInfo.value = info
            return info
        }
    }

    fun setManualLock(context: Context, enabled: Boolean): Boolean {
        synchronized(stateLock) {
            manualLockRequested = enabled
            _isManualLockEnabled.value = enabled
            return syncHardwareRegistrationLocked(context)
        }
    }

    fun startGameSession(context: Context): Boolean {
        synchronized(stateLock) {
            gameSessionLockRequested = true
            return syncHardwareRegistrationLocked(context)
        }
    }

    fun setGameSessionLock(context: Context, enabled: Boolean): Boolean {
        synchronized(stateLock) {
            gameSessionLockRequested = enabled
            if (!enabled && manualLockRequested) {
                manualLockRequested = false
                _isManualLockEnabled.value = false
            }
            return syncHardwareRegistrationLocked(context)
        }
    }

    fun stopGameSession() {
        synchronized(stateLock) {
            gameSessionLockRequested = false
            syncHardwareUnregistrationIfIdleLocked()
        }
    }

    private fun syncHardwareRegistrationLocked(context: Context): Boolean {
        val shouldBeActive = manualLockRequested || gameSessionLockRequested
        if (!shouldBeActive) {
            unregisterListenerLocked()
            return false
        }
        if (isListenerRegistered) {
            return true
        }

        val appCtx = context.applicationContext
        val mgr = appCtx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        if (mgr == null) {
            Log.w(TAG, "SensorManager unavailable; cannot engage gyro lock")
            return false
        }
        val sensor = mgr.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        if (sensor == null) {
            Log.w(TAG, "Hardware gyroscope sensor not found on device")
            _hardwareInfo.value = GyroHardwareInfo(isAvailable = false)
            return false
        }

        val minDelay = sensor.minDelay
        val maxHz = if (minDelay > 0) (1_000_000 / minDelay) else 0
        _hardwareInfo.value = GyroHardwareInfo(
            isAvailable = true,
            sensorName = sensor.name ?: "Gyroscope",
            minDelayUs = minDelay,
            maxRateHz = maxHz
        )

        val thread = HandlerThread("AgateGyro400HzLock", Process.THREAD_PRIORITY_BACKGROUND)
        thread.start()
        val handler = Handler(thread.looper)

        val generation = activeGeneration + 1L
        activeGeneration = generation
        val estimator = GyroRateEstimator(RATE_WINDOW_NS)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (activeGeneration != generation) return
                estimator.onSample(event.timestamp)?.let { hz ->
                    if (activeGeneration == generation) {
                        _measuredHz.value = hz
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        val registered = try {
            mgr.registerListener(
                listener,
                sensor,
                SensorManager.SENSOR_DELAY_FASTEST,
                0,
                handler
            )
        } catch (e: Exception) {
            Log.e(TAG, "Exception registering gyroscope listener: ${e.message}")
            false
        }

        if (registered) {
            sensorManager = mgr
            gyroSensor = sensor
            sensorThread = thread
            sensorHandler = handler
            activeSensorListener = listener
            isListenerRegistered = true
            _isLocked.value = true
            Log.i(TAG, "Gyro 400Hz zero-latency lock ACTIVE (${sensor.name}, minDelay=${minDelay}us, max=${maxHz}Hz)")
        } else {
            activeGeneration++
            handler.removeCallbacksAndMessages(null)
            thread.quitSafely()
            _isLocked.value = false
            _measuredHz.value = 0
            Log.e(TAG, "Failed to register gyroscope listener for ${sensor.name}")
        }
        return registered
    }

    private fun syncHardwareUnregistrationIfIdleLocked() {
        if (!manualLockRequested && !gameSessionLockRequested) {
            unregisterListenerLocked()
        }
    }

    private fun unregisterListenerLocked() {
        activeGeneration++
        if (isListenerRegistered) {
            try {
                activeSensorListener?.let { sensorManager?.unregisterListener(it) }
            } catch (e: Exception) {
                Log.w(TAG, "Error unregistering gyro listener: ${e.message}")
            }
            isListenerRegistered = false
        }
        activeSensorListener = null
        sensorHandler?.removeCallbacksAndMessages(null)
        sensorHandler = null
        sensorThread?.quitSafely()
        sensorThread = null
        gyroSensor = null
        _isLocked.value = false
        _measuredHz.value = 0
        Log.i(TAG, "Gyro 400Hz zero-latency lock RELEASED")
    }
}
