package com.agate.gamebooster.root

import android.util.Log
import com.topjohnwu.superuser.Shell

object RootManager {
    private const val TAG = "RootManager"
    private var isInitialized = false

    fun init() {
        if (isInitialized) return
        Shell.enableVerboseLogging = true
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setFlags(Shell.FLAG_REDIRECT_STDERR)
                .setTimeout(10)
        )
        isInitialized = true
        // Pre-warm root shell in background
        requestRootAsync(null)
    }

    fun requestRootAsync(callback: ((Boolean) -> Unit)?) {
        Shell.getShell { shell ->
            Log.i(TAG, "Shell obtained: isRoot=${shell.isRoot}")
            callback?.invoke(shell.isRoot)
        }
    }

    /**
     * Checks if the application currently has Superuser (Root) privileges.
     */
    fun isRootGranted(): Boolean {
        return try {
            val cached = Shell.getCachedShell()
            if (cached != null) {
                cached.isRoot
            } else {
                Shell.isAppGrantedRoot() == true
            }
        } catch (e: Exception) {
            Log.e(TAG, "Root check error: ${e.message}")
            false
        }
    }

    /**
     * Executes one or multiple shell commands as root.
     */
    fun execute(commands: String): Boolean {
        return try {
            val result = Shell.cmd(commands).exec()
            result.isSuccess
        } catch (e: Exception) {
            Log.e(TAG, "Command execution failed: ${e.message}")
            false
        }
    }

    /**
     * Reads output of a sysfs / procfs file as root.
     */
    fun readSysfs(path: String): String {
        return try {
            val out = Shell.cmd("cat $path 2>/dev/null").exec().out
            out.firstOrNull()?.trim() ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * Executes a shell command as root and returns the first output line.
     */
    fun readCommand(cmd: String): String {
        return try {
            val out = Shell.cmd(cmd).exec().out
            out.firstOrNull()?.trim() ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * Executes shell commands as root and returns the complete stdout lines.
     */
    fun executeAndGetOutput(commands: String): List<String> {
        return try {
            Shell.cmd(commands).exec().out
        } catch (e: Exception) {
            emptyList()
        }
    }
}
