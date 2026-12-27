package com.agate.gamebooster.service

import android.content.Context
import android.os.PowerManager
import com.agate.gamebooster.model.TelemetryData
import com.agate.gamebooster.nativecore.RustCore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Thin coroutine poller delegating all JNI + CLI + sysfs + SurfaceFlinger FPS telemetry
 * collection to Rust (`gamespace_core::bridge::EngineOrchestrator::collect_telemetry`).
 */
class TelemetryCollector(
    private val scope: CoroutineScope,
    context: Context? = null,
    private val samplerOverride: (() -> TelemetryData?)? = null
) {
    private val powerManager: PowerManager? =
        context?.applicationContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val _telemetry = MutableStateFlow(TelemetryData())
    val telemetry: StateFlow<TelemetryData> = _telemetry.asStateFlow()

    private var pollJob: Job? = null

    fun start(intervalMs: Long = 1000L) {
        stop()
        val safeInterval = intervalMs.coerceAtLeast(20L)
        pollJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    val sample = if (samplerOverride != null) {
                        samplerOverride.invoke()
                    } else {
                        collectFromRust()
                    }
                    if (sample != null) {
                        _telemetry.value = sample
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Survive transient sampling errors
                }
                delay(safeInterval)
            }
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun collectFromRust(): TelemetryData? {
        if (!RustCore.isLoaded) return null
        val interactive = powerManager?.isInteractive ?: true
        if (!interactive) return null
        val raw = RustCore.nativeTelemetryCollectJson(
            activePkg = GameDetectorService.activeGamePackage ?: "",
            sessionTbApplied = GameDetectorService.sessionThermalBypassApplied,
            tbTripped = GameDetectorService.isThermalBypassTripped,
            screenInteractive = true
        )
        if (raw.isBlank()) return null
        return TelemetryData.fromJson(RustCore.parseJsonObjectOrNull(raw))
    }
}
