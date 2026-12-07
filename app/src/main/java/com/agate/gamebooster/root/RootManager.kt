package com.agate.gamebooster.root

import android.util.Log
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object RootManager {
    private const val TAG = "RootManager"
    private val shellLock = Any()

    @Volatile
    private var isInitialized = false

    @Volatile
    private var rootRequestInFlight = false
    private val pendingRootCallbacks = mutableListOf<(Boolean) -> Unit>()

    private val _rootState = MutableStateFlow<Boolean?>(null)
    val rootState: StateFlow<Boolean?> = _rootState.asStateFlow()

    fun init(isDebuggable: Boolean = false) {
        synchronized(shellLock) {
            if (isInitialized) return
            Shell.enableVerboseLogging = isDebuggable
            // Keep stdout and stderr separate so warnings/linker noise never corrupt CLI JSON output.
            Shell.setDefaultBuilder(
                Shell.Builder.create()
                    .setTimeout(10)
            )
            isInitialized = true
        }
    }

    /**
     * POSIX single-quotes [arg] and strips any embedded NUL bytes (`\u0000`) which cannot be
     * passed safely through C argv strings or POSIX shells.
     */
    fun quoteShellArg(arg: String): String {
        val sanitized = if (arg.indexOf('\u0000') >= 0) arg.replace("\u0000", "") else arg
        return "'" + sanitized.replace("'", "'\"'\"'") + "'"
    }

    fun requestRootAsync(callback: ((Boolean) -> Unit)? = null) {
        val shouldStart = synchronized(shellLock) {
            if (callback != null) {
                pendingRootCallbacks.add(callback)
            }
            if (rootRequestInFlight) {
                false
            } else {
                val cached = Shell.getCachedShell()
                if (cached != null && !cached.isRoot) {
                    try {
                        cached.close()
                    } catch (_: Exception) {}
                }
                rootRequestInFlight = true
                _rootState.value = null
                true
            }
        }
        if (!shouldStart) return

        try {
            Shell.getShell { shell ->
                val granted = shell.isRoot
                Log.i(TAG, "Shell obtained: isRoot=$granted")
                finishAsyncRootRequest(granted)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "requestRootAsync failed: ${t.message}")
            finishAsyncRootRequest(false)
        }
    }

    private fun finishAsyncRootRequest(granted: Boolean) {
        val callbacks = synchronized(shellLock) {
            rootRequestInFlight = false
            _rootState.value = granted
            val copy = pendingRootCallbacks.toList()
            pendingRootCallbacks.clear()
            copy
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
        return try {
            synchronized(shellLock) {
                val cached = Shell.getCachedShell()
                if (cached != null && !cached.isRoot) {
                    try {
                        cached.close()
                    } catch (_: Exception) {}
                }
            }
            val shell = Shell.getShell()
            val granted = shell.isRoot
            _rootState.value = granted
            Log.i(TAG, "Shell obtained synchronously: isRoot=$granted")
            granted
        } catch (e: Exception) {
            _rootState.value = false
            Log.w(TAG, "ensureRootGranted failed: ${e.message}")
            false
        }
    }

    fun isRootGranted(): Boolean {
        return try {
            val cached = Shell.getCachedShell()
            if (cached != null) {
                val granted = cached.isRoot
                if (!rootRequestInFlight) {
                    _rootState.value = granted
                }
                granted
            } else {
                val appGranted = Shell.isAppGrantedRoot()
                if (appGranted != null) {
                    if (!rootRequestInFlight) {
                        _rootState.value = appGranted
                    }
                    appGranted
                } else {
                    false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Root check error: ${e.message}")
            _rootState.value = false
            false
        }
    }

    fun execute(commands: String): Boolean {
        if (!isRootGranted()) return false
        return try {
            val result = Shell.cmd(commands).exec()
            result.isSuccess
        } catch (e: Exception) {
            Log.e(TAG, "Command execution failed: ${e.message}")
            false
        }
    }

    fun readCommand(cmd: String): String {
        if (!isRootGranted()) return ""
        return try {
            val out = Shell.cmd(cmd).exec().out
            out.firstOrNull()?.trim() ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    fun executeAndGetOutput(commands: String): List<String> {
        if (!isRootGranted()) return emptyList()
        return try {
            Shell.cmd(commands).exec().out
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Executes [commands] and returns both stdout and stderr lines (for tools like `am start`
     * that report diagnostics on stderr).
     */
    fun executeMerged(commands: String): List<String> {
        if (!isRootGranted()) return emptyList()
        return try {
            val out = ArrayList<String>()
            val err = ArrayList<String>()
            Shell.cmd(commands).to(out, err).exec()
            if (err.isEmpty()) out else out + err
        } catch (e: Exception) {
            emptyList()
        }
    }
}
