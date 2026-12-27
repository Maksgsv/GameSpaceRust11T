package com.agate.gamebooster.recorder

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest

/** All calls run off the UI thread. Native start can outlive its overlay. */
internal class RecordingCoordinator(private val isRecording: StateFlow<Boolean>) {
    private var owner: Any? = null

    @Synchronized
    fun start(token: Any, wanted: () -> Boolean, start: () -> Boolean, stop: () -> Unit): Boolean {
        if (!wanted() || !start()) return false
        owner = token
        if (wanted()) return true
        stop(token, stop)
        return false
    }

    @Synchronized
    fun stop(token: Any, action: () -> Unit) {
        if (owner !== token) return
        action()
        // A failed native stop can leave the encoder alive. Allow another stop attempt.
        if (!isRecording.value) owner = null
    }

    /** Watch the actual recording, independently of the start and stop commands. */
    suspend fun monitorStatus(checkStatus: () -> Unit) {
        isRecording.collectLatest { running ->
            if (!running) return@collectLatest
            // Catch an encoder that failed shortly after launch, then poll less frequently.
            delay(2_000L)
            // collectLatest cancels this loop on stop. A rapid stop/start can be conflated
            // into a single true state, so a single probe result must not end the loop.
            while (true) {
                if (isRecording.value) checkStatus()
                delay(5_000L)
            }
        }
    }
}
