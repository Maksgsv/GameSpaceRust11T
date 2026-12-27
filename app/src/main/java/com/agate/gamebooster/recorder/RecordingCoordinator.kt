package com.agate.gamebooster.recorder

/** All calls run off the UI thread. Native start can outlive its overlay. */
internal class RecordingCoordinator {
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
        owner = null
    }
}
