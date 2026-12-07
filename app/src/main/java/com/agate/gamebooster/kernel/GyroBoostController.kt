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

internal class GyroRateEstimator(windowNs: Long = 500_000_000L) {
    private val safeWindowNs = windowNs.coerceAtLeast(1L)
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
        if (elapsedNs >= safeWindowNs) {
            val hz = ((sampleCount * 1_000_000_000L) / elapsedNs).toInt().coerceAtLeast(0)
            windowStartNs = timestampNs
            sampleCount = 0L
            return hz
        }
        return null
    }
}

internal class GyroLockRequests {
    var manualLockRequested: Boolean = false
        private set
    var gameSessionLockRequested: Boolean = false
        private set
    var screenPaused: Boolean = false
        private set

    val shouldBeActive: Boolean
        get() = manualLockRequested || gameSessionLockRequested

    fun setManual(enabled: Boolean, syncActive: () -> Boolean): Boolean {
        manualLockRequested = enabled
        if (enabled && screenPaused) {
            return false
        }
        val active = syncActive()
        if (enabled && !active) {
            manualLockRequested = false
        }
        return active
    }

    fun startGameSession(syncActive: () -> Boolean): Boolean {
        gameSessionLockRequested = true
        if (screenPaused) {
            return false
        }
        val active = syncActive()
        if (!active) {
            gameSessionLockRequested = false
        }
        return active
    }

    fun setGameSession(enabled: Boolean, syncActive: () -> Boolean): Boolean {
        gameSessionLockRequested = enabled
        if (!enabled) {
            manualLockRequested = false
        }
        if (enabled && screenPaused) {
            return false
        }
        val active = syncActive()
        if (enabled && !active) {
            gameSessionLockRequested = false
        }
        return active
    }

    fun stopGameSession(unregisterIfIdle: () -> Unit) {
        gameSessionLockRequested = false
        if (!shouldBeActive) {
            unregisterIfIdle()
        }
    }

    fun setScreenInteractive(
        interactive: Boolean,
        syncActive: () -> Boolean,
        unregister: () -> Unit
    ) {
        if (!interactive) {
            screenPaused = true
            unregister()
        } else {
            screenPaused = false
            if (shouldBeActive) {
                val active = syncActive()
                if (!active) {
                    manualLockRequested = false
                    gameSessionLockRequested = false
                }
            }
        }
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

    private var savedAppContext: Context? = null
    private var sensorManager: SensorManager? = null
    private var sensorThread: HandlerThread? = null
    private var sensorHandler: Handler? = null
    private var isListenerRegistered = false
    private var activeSensorListener: SensorEventListener? = null

    @Volatile
    private var activeGeneration: Long = 0L

    private val lockRequests = GyroLockRequests()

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
            savedAppContext = appCtx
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
            savedAppContext = context.applicationContext
            val active = lockRequests.setManual(enabled) { syncHardwareRegistrationLocked(context) }
            _isManualLockEnabled.value = lockRequests.manualLockRequested
            return active
        }
    }

    fun startGameSession(context: Context): Boolean {
        synchronized(stateLock) {
            savedAppContext = context.applicationContext
            return lockRequests.startGameSession { syncHardwareRegistrationLocked(context) }
        }
    }

    fun setGameSessionLock(context: Context, enabled: Boolean): Boolean {
        synchronized(stateLock) {
            savedAppContext = context.applicationContext
            val active = lockRequests.setGameSession(enabled) { syncHardwareRegistrationLocked(context) }
            _isManualLockEnabled.value = lockRequests.manualLockRequested
            return active
        }
    }

    fun stopGameSession() {
        synchronized(stateLock) {
            lockRequests.stopGameSession { unregisterListenerLocked() }
        }
    }

    /**
     * Pauses high-rate gyroscope polling while the display is off and resumes active lock
     * requests when the screen turns back on.
     */
    fun setScreenInteractive(context: Context?, interactive: Boolean) {
        synchronized(stateLock) {
            if (context != null) {
                savedAppContext = context.applicationContext
            }
            val ctx = savedAppContext
            lockRequests.setScreenInteractive(
                interactive = interactive,
                syncActive = {
                    if (ctx != null) syncHardwareRegistrationLocked(ctx) else false
                },
                unregister = {
                    if (isListenerRegistered) {
                        unregisterListenerLocked()
                    }
                }
            )
            _isManualLockEnabled.value = lockRequests.manualLockRequested
        }
    }

    private fun syncHardwareRegistrationLocked(context: Context): Boolean {
        if (!lockRequests.shouldBeActive || lockRequests.screenPaused) {
            unregisterListenerLocked()
            return false
        }
        if (isListenerRegistered) {
            return true
        }

        val appCtx = context.applicationContext
        savedAppContext = appCtx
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
        val looper = thread.looper
        if (looper == null) {
            Log.e(TAG, "HandlerThread looper unavailable; cannot register gyroscope listener")
            thread.quitSafely()
            _isLocked.value = false
            _measuredHz.value = 0
            return false
        }
        val handler = Handler(looper)

        val generation = activeGeneration + 1L
        activeGeneration = generation
        val estimator = GyroRateEstimator(RATE_WINDOW_NS)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (activeGeneration != generation) return
                estimator.onSample(event.timestamp)?.let { hz ->
                    synchronized(stateLock) {
                        if (activeGeneration == generation && isListenerRegistered) {
                            _measuredHz.value = hz
                        }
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
            sensorThread = thread
            sensorHandler = handler
            activeSensorListener = listener
            isListenerRegistered = true
            _isLocked.value = true
            Log.i(TAG, "Gyro zero-latency lock ACTIVE (${sensor.name}, minDelay=${minDelay}us, max=${maxHz}Hz)")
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
        sensorManager = null
        _isLocked.value = false
        _measuredHz.value = 0
        Log.i(TAG, "Gyro zero-latency lock RELEASED")
    }
}
