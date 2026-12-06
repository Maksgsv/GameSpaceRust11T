package com.agate.gamebooster.root

import android.util.Log
import com.topjohnwu.superuser.Shell

object RootManager {
    private const val TAG = "RootManager"
    private val shellLock = Any()

    @Volatile
    private var isInitialized = false

    fun init(isDebuggable: Boolean = false) {
        synchronized(shellLock) {
            if (isInitialized) return
            Shell.enableVerboseLogging = isDebuggable
            Shell.setDefaultBuilder(
                Shell.Builder.create()
                    .setFlags(Shell.FLAG_REDIRECT_STDERR)
                    .setTimeout(10)
            )
            isInitialized = true
        }
    }

    fun quoteShellArg(arg: String): String {
        return "'" + arg.replace("'", "'\"'\"'") + "'"
    }

    fun requestRootAsync(callback: ((Boolean) -> Unit)?) {
        synchronized(shellLock) {
            val cached = Shell.getCachedShell()
            if (cached != null && !cached.isRoot) {
                try {
                    cached.close()
                } catch (_: Exception) {}
            }
        }
        Shell.getShell { shell ->
            Log.i(TAG, "Shell obtained: isRoot=${shell.isRoot}")
            callback?.invoke(shell.isRoot)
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
            Log.i(TAG, "Shell obtained synchronously: isRoot=${shell.isRoot}")
            shell.isRoot
        } catch (e: Exception) {
            Log.w(TAG, "ensureRootGranted failed: ${e.message}")
            false
        }
    }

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

    fun readSysfs(path: String): String {
        if (!isRootGranted()) return ""
        return try {
            val out = Shell.cmd("cat ${quoteShellArg(path)} 2>/dev/null").exec().out
            out.firstOrNull()?.trim() ?: ""
        } catch (e: Exception) {
            ""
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
}
