package com.agate.gamebooster.mapping

import com.agate.gamebooster.nativecore.RustCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Thin Kotlin shell over Rust's native multi-slot `TouchEngine` + `UinputPipeInjector`
 * (`gamespace_core::touch_engine`). All slot allocation, generation fencing, macro loop timing,
 * swipe pacing, and uinput daemon IPC run natively in Rust with zero JVM GC/coroutine jitter.
 */
class TouchEngine(
    private val displayMetricsProvider: () -> Triple<Int, Int, Int>,
    private val profileBoundsProvider: () -> Pair<Int, Int>
) {
    @Volatile
    private var errorListener: ((String) -> Unit)? = null

    private val _errorFlow = MutableStateFlow<String?>(null)

    private fun syncBoundsToRust() {
        if (!RustCore.isLoaded) return
        val (sw, sh, rot) = displayMetricsProvider()
        val (pw, ph) = profileBoundsProvider()
        RustCore.nativeTouchEngineUpdateBounds(sw, sh, rot, pw, ph)
    }

    private fun pollError() {
        val err = if (RustCore.isLoaded) {
            RustCore.nativeTouchEngineLastError().takeIf { it.isNotBlank() }
        } else {
            "Native touch engine unavailable"
        }
        if (err != _errorFlow.value) {
            _errorFlow.value = err
            if (err != null) errorListener?.invoke(err)
        }
    }

    fun setErrorListener(listener: ((String) -> Unit)?) {
        errorListener = listener
    }

    fun getLastInjectorError(): String? {
        pollError()
        return _errorFlow.value
    }

    fun getInjectorErrorFlow(): StateFlow<String?>? = _errorFlow.asStateFlow()

    fun isPaused(): Boolean =
        if (RustCore.isLoaded) RustCore.nativeTouchEngineIsPaused() else true

    fun activeSlotCount(): Int =
        if (RustCore.isLoaded) RustCore.nativeTouchEngineActiveSlotCount() else 0

    fun prepareAsync() {
        syncBoundsToRust()
        if (RustCore.isLoaded) {
            RustCore.nativeTouchEnginePrepare()
            pollError()
        }
    }

    fun pauseInjection() {
        if (RustCore.isLoaded) {
            RustCore.nativeTouchEnginePause()
        }
    }

    fun onTriggerTouch(node: MappingNodeConfig, actionMasked: Int) {
        if (!RustCore.isLoaded) return
        syncBoundsToRust()
        RustCore.nativeTouchEngineOnTriggerTouch(node.toJson().toString(), actionMasked)
        pollError()
    }

    fun cancelAll() {
        if (RustCore.isLoaded) {
            RustCore.nativeTouchEngineCancelAll()
        }
    }

    fun destroy() {
        errorListener = null
        if (RustCore.isLoaded) {
            RustCore.nativeTouchEngineShutdown()
        }
        _errorFlow.value = null
    }
}
