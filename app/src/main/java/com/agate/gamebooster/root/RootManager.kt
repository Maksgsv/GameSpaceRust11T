package com.agate.gamebooster.root

import android.util.Log
import com.agate.gamebooster.nativecore.RustCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/**
 * Thin Kotlin facade over the pure-Rust persistent `su` root shell (`gamespace_core::root_shell`).
 * Replaces `com.github.topjohnwu.libsu` completely.
 */
object RootManager {
    private const val TAG = "RootManager"

    private val shellLock = Any()
    private val rootExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AgateRustRoot-Req").apply { isDaemon = true }
    }

    @Volatile
    private var isInitialized = false
    private var rootRequestInFlight = false
    private val pendingRootCallbacks = mutableListOf<(Boolean) -> Unit>()

    private val _rootState = MutableStateFlow<Boolean?>(null)
    val rootState: StateFlow<Boolean?> = _rootState.asStateFlow()

    fun init(isDebuggable: Boolean = false) {
        synchronized(shellLock) {
            if (isInitialized) return
            isInitialized = true
            if (isDebuggable) {
                Log.i(TAG, "Rust persistent root shell initialized (debuggable=true)")
            }
        }
    }

    fun quoteShellArg(arg: String): String {
        if (RustCore.isLoaded) {
            return RustCore.nativeRootQuoteArg(arg)
        }
        val clean = arg.replace("\u0000", "")
        return "'" + clean.replace("'", "'\"'\"'") + "'"
    }

    fun requestRootAsync(callback: ((Boolean) -> Unit)? = null) {
        val shouldStart = synchronized(shellLock) {
            if (callback != null) pendingRootCallbacks.add(callback)
            if (rootRequestInFlight) {
                false
            } else {
                rootRequestInFlight = true
                _rootState.value = null
                true
            }
        }
        if (!shouldStart) return

        rootExecutor.execute {
            val granted = try {
                RustCore.isLoaded && RustCore.nativeRootRequestSync()
            } catch (t: Throwable) {
                Log.w(TAG, "Rust root probe failed: ${t.message}")
                false
            }
            finishAsyncRootRequest(granted)
        }
    }

    private fun finishAsyncRootRequest(granted: Boolean) {
        val callbacks = synchronized(shellLock) {
            rootRequestInFlight = false
            _rootState.value = granted
            val snap = pendingRootCallbacks.toList()
            pendingRootCallbacks.clear()
            snap
        }
        for (cb in callbacks) {
            try {
                cb(granted)
            } catch (e: Exception) {
                Log.w(TAG, "Root callback threw: ${e.message}")
            }
        }
    }

    fun ensureRootGranted(): Boolean {
        if (isRootGranted()) return true
        return synchronized(shellLock) {
            val granted = try {
                RustCore.isLoaded && RustCore.nativeRootRequestSync()
            } catch (e: Exception) {
                Log.w(TAG, "ensureRootGranted failed: ${e.message}")
                false
            }
            _rootState.value = granted
            granted
        }
    }

    fun isRootGranted(): Boolean {
        if (!RustCore.isLoaded) return false
        return try {
            val code = RustCore.nativeRootStatusCode()
            val granted = code == 1
            synchronized(shellLock) {
                if (!rootRequestInFlight && code >= 0) {
                    _rootState.value = granted
                }
            }
            granted
        } catch (e: Exception) {
            Log.w(TAG, "isRootGranted error: ${e.message}")
            _rootState.value = false
            false
        }
    }

    fun execute(commands: String): Boolean {
        if (!isRootGranted()) return false
        return try {
            RustCore.nativeRootExecute(commands)
        } catch (_: Exception) {
            false
        }
    }

    fun readCommand(cmd: String): String {
        if (!isRootGranted()) return ""
        return try {
            RustCore.nativeRootReadCommand(cmd)
        } catch (_: Exception) {
            ""
        }
    }

    fun executeAndGetOutput(commands: String): List<String> {
        if (!isRootGranted()) return emptyList()
        return try {
            RustCore.jsonArrayToStringList(RustCore.nativeRootExecuteLinesJson(commands))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun executeMerged(commands: String): List<String> {
        if (!isRootGranted()) return emptyList()
        return try {
            RustCore.jsonArrayToStringList(RustCore.nativeRootExecuteMergedJson(commands))
        } catch (_: Exception) {
            emptyList()
        }
    }
}
