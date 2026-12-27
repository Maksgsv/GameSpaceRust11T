package com.agate.gamebooster.service

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import com.agate.gamebooster.nativecore.RustCore
import com.agate.gamebooster.root.RootManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thin Android lifecycle / UncaughtExceptionHandler / API 30+ ApplicationExitInfo adapter.
 * All file rotation (512 KiB), ring-buffer tail, crash log writing, and root diagnostic bundles
 * execute natively in Rust (`gamespace_core::logger`).
 */
object LiveLogger {
    private val handlerInstalled = AtomicBoolean(false)

    @Volatile
    private var logDir: File? = null

    private val _enabledFlow = MutableStateFlow(true)
    val enabledFlow: StateFlow<Boolean> = _enabledFlow.asStateFlow()

    private val _revisionFlow = MutableStateFlow(0L)
    val revisionFlow: StateFlow<Long> = _revisionFlow.asStateFlow()

    private fun syncFlows() {
        if (RustCore.isLoaded) {
            _enabledFlow.value = RustCore.nativeLoggerIsEnabled()
            _revisionFlow.value = RustCore.nativeLoggerRevision()
        }
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext ?: context
        RustCore.ensureBootstrapped(appCtx)
        val base = appCtx.getExternalFilesDir(null) ?: appCtx.filesDir
        val dir = File(base, "logs")
        logDir = dir
        val snap = RustCore.parseJsonObjectOrNull(RustCore.nativeConfigSnapshotJson())
        val enabled = snap?.optBoolean("liveLogEnabled", true) ?: true
        if (RustCore.isLoaded) {
            RustCore.nativeLoggerInit(dir.absolutePath, enabled)
        }
        syncFlows()
        installCrashHandler()
        recordRecentProcessExits(appCtx)
    }

    private fun installCrashHandler() {
        if (!handlerInstalled.compareAndSet(false, true)) return
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                val header = "time=$ts pid=${Process.myPid()} thread=${thread.name}\n" +
                    "sdk=${Build.VERSION.SDK_INT} model=${Build.MODEL}"
                if (RustCore.isLoaded) {
                    RustCore.nativeLoggerWriteCrash(header, sw.toString())
                    syncFlows()
                }
            } catch (_: Throwable) {
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun recordRecentProcessExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !RustCore.isLoaded) return
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            val snap = RustCore.parseJsonObjectOrNull(RustCore.nativeConfigSnapshotJson())
            var lastTs = snap?.optLong("liveLogLastExitTs", 0L) ?: 0L
            var maxTs = lastTs
            for (info in reasons.asReversed()) {
                if (info.timestamp > lastTs) {
                    val name = RustCore.nativeLoggerExitReasonName(info.reason)
                    val msg = "reason=$name pid=${info.pid} status=${info.status} imp=${info.importance} " +
                        "rss=${info.rss / 1024}MB pss=${info.pss / 1024}MB desc=${info.description ?: ""}"
                    RustCore.nativeLoggerAppend("W", "ExitHistory", msg, false)
                    if (info.timestamp > maxTs) maxTs = info.timestamp
                }
            }
            if (maxTs > lastTs) {
                if (!RustCore.nativeConfigUpdateJson(JSONObject().put("liveLogLastExitTs", maxTs).toString())) {
                    Log.w("LiveLogger", "Could not save the last recorded exit timestamp")
                }
                syncFlows()
            }
        } catch (_: Exception) {
        }
    }

    fun setEnabled(context: Context, enabled: Boolean): Boolean {
        RustCore.ensureBootstrapped(context)
        return setEnabled(enabled)
    }

    fun setEnabled(enabled: Boolean): Boolean {
        if (!RustCore.isLoaded || !RustCore.nativeLoggerSetEnabled(enabled)) return false
        syncFlows()
        return true
    }

    fun i(tag: String, msg: String) {
        Log.i(tag, msg)
        if (RustCore.isLoaded) {
            RustCore.nativeLoggerAppend("I", tag, msg, false)
            _revisionFlow.value = RustCore.nativeLoggerRevision()
        }
    }

    fun w(tag: String, msg: String) {
        Log.w(tag, msg)
        if (RustCore.isLoaded) {
            RustCore.nativeLoggerAppend("W", tag, msg, false)
            _revisionFlow.value = RustCore.nativeLoggerRevision()
        }
    }

    fun e(tag: String, msg: String, tr: Throwable? = null) {
        Log.e(tag, msg, tr)
        val full = if (tr != null) "$msg | ${tr.javaClass.simpleName}: ${tr.message}" else msg
        if (RustCore.isLoaded) {
            RustCore.nativeLoggerAppend("E", tag, full, false)
            _revisionFlow.value = RustCore.nativeLoggerRevision()
        }
    }

    fun readTail(maxLines: Int = 20): String {
        if (!RustCore.isLoaded) return ""
        return RustCore.jsonArrayToStringList(RustCore.nativeLoggerReadTailJson(maxLines))
            .joinToString("\n")
    }

    fun logDirPath(): String = logDir?.absolutePath ?: ""

    fun totalBytes(): Long = if (RustCore.isLoaded) RustCore.nativeLoggerTotalBytes() else 0L

    fun clearLogs() {
        if (RustCore.isLoaded) {
            RustCore.nativeLoggerClear()
            syncFlows()
        }
    }

    fun captureBundle(context: Context): File? {
        if (!RustCore.isLoaded) return null
        val appCtx = context.applicationContext ?: context
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val mi = ActivityManager.MemoryInfo()
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        am?.getMemoryInfo(mi)
        val header = buildString {
            appendLine("time=$ts pid=${Process.myPid()} sdk=${Build.VERSION.SDK_INT} model=${Build.MODEL}")
            appendLine("availMem=${mi.availMem / (1024 * 1024)}MB totalMem=${mi.totalMem / (1024 * 1024)}MB lowMem=${mi.lowMemory}")
        }
        val exits = buildString {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && am != null) {
                try {
                    for (info in am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 5)) {
                        val name = RustCore.nativeLoggerExitReasonName(info.reason)
                        appendLine("ts=${info.timestamp} reason=$name pid=${info.pid} status=${info.status} desc=${info.description ?: ""}")
                    }
                } catch (_: Exception) {
                }
            }
            if (!RootManager.isRootGranted()) {
                appendLine("\n=== APP LOGCAT (NON-ROOT) ===")
                appendLine(readBoundedNonRootLogcat())
            }
        }
        val savedPath = RustCore.nativeLoggerCaptureBundle(header, exits)
        syncFlows()
        return savedPath.takeIf { it.isNotBlank() }?.let { File(it) }
    }

    private fun readBoundedNonRootLogcat(): String {
        return try {
            val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "150")
                .redirectErrorStream(true)
                .start()
            val out = StringBuilder()
            val reader = Thread {
                try {
                    proc.inputStream.bufferedReader().forEachLine { out.appendLine(it) }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }
            val finished = proc.waitFor(2, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                reader.join(500L)
                out.appendLine("(logcat timed out after 2s)")
            } else {
                reader.join(500L)
            }
            out.toString()
        } catch (e: Exception) {
            "(logcat unavailable: ${e.message})"
        }
    }
}
