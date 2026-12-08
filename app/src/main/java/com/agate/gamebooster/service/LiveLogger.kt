package com.agate.gamebooster.service

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.root.RootManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

object LiveLogger {

    private const val TAG = "LiveLogger"
    private const val PREFS = "agate_booster_prefs"
    private const val KEY_ENABLED = "live_log_enabled"
    private const val KEY_LAST_EXIT_TS = "live_log_last_exit_ts"
    private const val MAX_BYTES = 512L * 1024L
    private const val LIVE_FILE = "gamespace_live.log"
    private const val BACKUP_FILE = "gamespace_live.log.1"

    private val lock = Any()
    private val handlerInstalled = AtomicBoolean(false)
    private val revCounter = AtomicLong(0L)
    @Volatile private var logDir: File? = null

    private val _enabledFlow = MutableStateFlow(true)
    val enabledFlow: StateFlow<Boolean> = _enabledFlow.asStateFlow()

    private val _revisionFlow = MutableStateFlow(0L)
    val revisionFlow: StateFlow<Long> = _revisionFlow.asStateFlow()

    private val lineFmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val fileFmt = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)

    fun init(context: Context) {
        val appCtx = context.applicationContext
        val dir = ensureDir(appCtx)
        val prefs = runCatching { appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }.getOrNull()
        _enabledFlow.value = prefs?.getBoolean(KEY_ENABLED, true) ?: true

        if (handlerInstalled.compareAndSet(false, true)) {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching {
                    val d = logDir ?: ensureDir(appCtx)
                    if (d != null) {
                        val stamp: String
                        val humanTs: String
                        synchronized(lock) {
                            val now = Date()
                            stamp = fileFmt.format(now)
                            humanTs = lineFmt.format(now)
                        }
                        val trace = Log.getStackTraceString(throwable)
                        File(d, "crash_$stamp.log").writeText(
                            "time=$humanTs pid=${Process.myPid()} thread=${thread.name}\n" +
                                "sdk=${Build.VERSION.SDK_INT} model=${Build.MODEL}\n\n$trace"
                        )
                        appendRawLocked(
                            "$humanTs E/Uncaught: thread=${thread.name} ${throwable.javaClass.simpleName}: ${throwable.message}\n$trace\n"
                        )
                    }
                }
                prev?.uncaughtException(thread, throwable)
            }
        }

        i(TAG, "init pid=${Process.myPid()} sdk=${Build.VERSION.SDK_INT} model=${Build.MODEL} dir=${dir?.absolutePath}")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && prefs != null) {
            runCatching {
                val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching
                val lastTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
                var maxTs = lastTs
                val recent = am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 5)
                for (info in recent.asReversed()) {
                    if (info.timestamp > lastTs) {
                        maxTs = maxOf(maxTs, info.timestamp)
                        w(
                            "ExitHistory",
                            "reason=${exitReasonName(info.reason)} pid=${info.pid} status=${info.status} " +
                                "imp=${info.importance} rss=${info.rss / 1024}MB pss=${info.pss / 1024}MB desc=${info.description.orEmpty()}"
                        )
                    }
                }
                if (maxTs > lastTs) prefs.edit().putLong(KEY_LAST_EXIT_TS, maxTs).apply()
            }
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val appCtx = context.applicationContext
        if (!enabled && _enabledFlow.value) i(TAG, "live logging disabled by user")
        runCatching {
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ENABLED, enabled)
                .apply()
        }
        _enabledFlow.value = enabled
        if (enabled) {
            ensureDir(appCtx)
            i(TAG, "live logging enabled by user")
        }
    }

    fun i(tag: String, msg: String) = write("I", tag, msg, null)

    fun w(tag: String, msg: String) = write("W", tag, msg, null)

    fun e(tag: String, msg: String, t: Throwable? = null) = write("E", tag, msg, t)

    fun readTail(maxLines: Int = 20): String {
        val dir = logDir ?: return ""
        val file = File(dir, LIVE_FILE)
        val limit = maxLines.coerceIn(1, 200)
        return synchronized(lock) {
            runCatching {
                if (!file.isFile) return@synchronized ""
                val ring = ArrayDeque<String>(limit)
                file.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (ring.size >= limit) ring.removeFirst()
                        ring.addLast(line)
                    }
                }
                ring.joinToString("\n")
            }.getOrDefault("")
        }
    }

    fun logDirPath(): String = logDir?.absolutePath ?: ""

    fun totalBytes(): Long {
        val dir = logDir ?: return 0L
        return runCatching { dir.listFiles()?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)
    }

    fun clearLogs() {
        val dir = logDir ?: return
        synchronized(lock) {
            runCatching { dir.listFiles()?.forEach { if (it.isFile) it.delete() } }
            _revisionFlow.value = revCounter.incrementAndGet()
        }
    }

    fun captureBundle(context: Context): File? {
        val appCtx = context.applicationContext
        val dir = ensureDir(appCtx) ?: return null
        return runCatching {
            val stamp: String
            val humanTs: String
            synchronized(lock) {
                val now = Date()
                stamp = fileFmt.format(now)
                humanTs = lineFmt.format(now)
            }
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
            val rootGranted = RootManager.isRootGranted()

            val sb = StringBuilder(8192)
            sb.appendLine("=== AGATE GAME SPACE CAPTURE ===")
            sb.appendLine("time=$humanTs pid=${Process.myPid()} sdk=${Build.VERSION.SDK_INT} model=${Build.MODEL}")
            sb.appendLine("rootGranted=$rootGranted availMemMb=${memInfo.availMem / (1024 * 1024)} totalMemMb=${memInfo.totalMem / (1024 * 1024)} lowMem=${memInfo.lowMemory}")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && am != null) {
                sb.appendLine("\n--- APPLICATION EXIT REASONS ---")
                runCatching {
                    am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 5).forEach { info ->
                        sb.appendLine(
                            "ts=${info.timestamp} reason=${exitReasonName(info.reason)} pid=${info.pid} " +
                                "status=${info.status} imp=${info.importance} rss=${info.rss / 1024}MB pss=${info.pss / 1024}MB desc=${info.description.orEmpty()}"
                        )
                    }
                }.onFailure { sb.appendLine("exitInfo error: ${it.message}") }
            }

            sb.appendLine("\n--- LIVE LOG TAIL (150) ---")
            sb.appendLine(readTail(150).ifEmpty { "(empty)" })

            if (rootGranted) {
                sb.appendLine("\n--- ENGINE STATUS ---")
                RustEngineBridge.execCliArgsOutput("status", "--json", context = appCtx).forEach { sb.appendLine(it) }
                val rootLines = RootManager.executeMerged(
                    "echo '--- PPM ---'; cat /proc/ppm/policy_status 2>&1; " +
                        "echo '--- CLABCCT ---'; head -n 1 /proc/driver/thermal/clabcct 2>&1; " +
                        "echo '--- LOGCAT ---'; logcat -d -v time -t 200 2>&1; " +
                        "echo '--- DMESG ---'; dmesg 2>&1 | tail -n 60"
                )
                rootLines.forEach { sb.appendLine(it) }
            } else {
                sb.appendLine("\n--- APP LOGCAT (150) ---")
                runCatching {
                    val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "150").redirectErrorStream(true).start()
                    proc.inputStream.bufferedReader().use { sb.append(it.readText()) }
                    if (!proc.waitFor(2, TimeUnit.SECONDS)) proc.destroyForcibly()
                }.onFailure { sb.appendLine("logcat error: ${it.message}") }
            }

            val outFile = File(dir, "capture_$stamp.log")
            synchronized(lock) {
                outFile.writeText(sb.toString())
                _revisionFlow.value = revCounter.incrementAndGet()
            }
            i(TAG, "captured ${outFile.name} (${outFile.length()}B)")
            outFile
        }.getOrNull()
    }

    private fun ensureDir(context: Context): File? {
        logDir?.let { if (it.isDirectory || it.mkdirs()) return it }
        return runCatching {
            val base = context.getExternalFilesDir(null) ?: context.filesDir
            File(base, "logs").apply { mkdirs() }.also { logDir = it }
        }.getOrNull()
    }

    private fun write(level: String, tag: String, msg: String, t: Throwable?) {
        if (!_enabledFlow.value || logDir == null) return
        val extra = if (t != null) "\n${Log.getStackTraceString(t)}" else ""
        synchronized(lock) {
            val ts = lineFmt.format(Date())
            appendRawLocked("$ts $level/$tag: $msg$extra\n")
        }
    }

    private fun appendRawLocked(text: String) {
        val dir = logDir ?: return
        runCatching {
            if (!dir.isDirectory) dir.mkdirs()
            val file = File(dir, LIVE_FILE)
            if (file.isFile && file.length() >= MAX_BYTES) {
                val backup = File(dir, BACKUP_FILE)
                if (backup.exists()) backup.delete()
                file.renameTo(backup)
            }
            file.appendText(text)
            _revisionFlow.value = revCounter.incrementAndGet()
        }
    }

    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "REASON_$reason"
    }
}
