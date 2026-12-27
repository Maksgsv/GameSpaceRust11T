package com.agate.gamebooster.floating

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.service.LiveLogger
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import com.agate.gamebooster.nativecore.RustCore
import java.util.concurrent.atomic.AtomicLong

/**
 * Client-side controller managing the persistent root `app_process`
 * [RootVirtualDisplayInputDaemon] over an `su` stdin/stdout pipe, with clean fallback to
 * [RootManager] shell commands (`am start --display`, `input -d <id> keyevent`) if the daemon
 * restarts or cannot start.
 */
internal class RootVirtualDisplayBridge(context: Context) {

    companion object {
        private const val TAG = "FloatingDisplayBridge"
        private const val DAEMON_CLASS = "com.agate.gamebooster.floating.RootVirtualDisplayInputDaemon"
        private const val READY_TIMEOUT_MS = 2500L
        private const val LAUNCH_TIMEOUT_MS = 6500L
        private const val RESTART_COOLDOWN_MS = 1500L

    }

    private val appContext = context.applicationContext ?: context
    private val lifecycleLock = Any()
    private val writerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "FloatingInputPipe").apply { isDaemon = true }
    }

    @Volatile
    private var isDestroyed = false

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stdinWriter: BufferedWriter? = null

    @Volatile
    private var daemonReady = false

    private val readyQueue = LinkedBlockingQueue<String>(8)
    private val launchReplyQueue = LinkedBlockingQueue<String>(8)
    private val lastRestartAttemptMs = AtomicLong(0L)

    fun prepareVirtualDisplayEnvironment(): Boolean =
        !isDestroyed && RustCore.isLoaded && RustCore.nativeSidebarPrepareMultiWindow()

    fun restoreVirtualDisplayEnvironment() {
        if (RustCore.isLoaded && !RustCore.nativeSidebarRestoreMultiWindow()) {
            Log.w(TAG, "Multi-window restoration deferred until session cleanup")
        }
    }

    /**
     * Starts (or verifies) the persistent root `app_process` input daemon.
     * Safe to call from IO/worker threads.
     */
    fun ensureDaemonReady(): Boolean {
        if (isDestroyed) return false
        if (isDaemonAlive()) return true
        if (!RootManager.isRootGranted()) return false

        val apkPath = appContext.applicationInfo?.sourceDir?.trim().orEmpty()
        if (apkPath.isEmpty()) {
            Log.w(TAG, "APK sourceDir unavailable; cannot start input daemon")
            return false
        }

        synchronized(lifecycleLock) {
            if (isDestroyed) return false
            if (isDaemonAlive()) return true

            tearDownProcessLocked()
            readyQueue.clear()
            launchReplyQueue.clear()

            return try {
                val proc = ProcessBuilder("su").start()
                val writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))

                startStdoutReader(proc)
                startStderrDrainer(proc)

                val quotedApk = RootManager.quoteShellArg(apkPath)
                writer.write("CLASSPATH=$quotedApk exec /system/bin/app_process / $DAEMON_CLASS")
                writer.newLine()
                writer.flush()

                process = proc
                stdinWriter = writer

                val readyLine = readyQueue.poll(READY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                if (readyLine == FloatingDaemonProtocol.RESPONSE_READY && proc.isAlive) {
                    daemonReady = true
                    LiveLogger.i(TAG, "RootVirtualDisplayInputDaemon READY")
                    true
                } else {
                    Log.w(TAG, "Daemon did not report READY (got=$readyLine, alive=${proc.isAlive})")
                    tearDownProcessLocked()
                    false
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start RootVirtualDisplayInputDaemon: ${e.message}")
                tearDownProcessLocked()
                false
            }
        }
    }

    fun isDaemonAlive(): Boolean {
        val p = process ?: return false
        return daemonReady && p.isAlive
    }

    /**
     * Launches [componentName] onto [displayId] and verifies the output contains no launch or
     * security errors. Uses the persistent daemon first and falls back cleanly to [RootManager].
     */
    fun launchComponent(displayId: Int, componentName: String): FloatingDaemonProtocol.LaunchCheckResult {
        if (isDestroyed) {
            return FloatingDaemonProtocol.LaunchCheckResult(false, "bridge destroyed")
        }
        if (!FloatingDaemonProtocol.isValidComponentName(componentName)) {
            return FloatingDaemonProtocol.LaunchCheckResult(false, "invalid component: $componentName")
        }

        if (ensureDaemonReady()) {
            val daemonResult = sendLaunchViaDaemon(displayId, componentName)
            if (daemonResult != null) return daemonResult
        }

        return launchComponentViaRootShell(displayId, componentName)
    }

    /**
     * Sends a single-pointer touch event asynchronously over the persistent pipe (zero UI blocking).
     */
    fun sendSingleTouch(
        displayId: Int,
        action: Int,
        x: Float,
        y: Float,
        downTimeMs: Long,
        eventTimeMs: Long
    ) {
        if (isDestroyed) return
        val line = FloatingDaemonProtocol.formatTouch(
            displayId = displayId,
            action = action,
            x = x,
            y = y,
            downTimeMs = downTimeMs,
            eventTimeMs = eventTimeMs
        )
        enqueueInputLine(line, allowLazyRestart = (action == 0))
    }

    /**
     * Sends a multi-pointer touch event asynchronously over the persistent pipe.
     */
    fun sendMultiTouch(
        displayId: Int,
        action: Int,
        downTimeMs: Long,
        eventTimeMs: Long,
        pointers: List<FloatingDaemonProtocol.PointerSample>
    ) {
        if (isDestroyed || pointers.isEmpty()) return
        val line = FloatingDaemonProtocol.formatMultiTouch(
            displayId = displayId,
            action = action,
            downTimeMs = downTimeMs,
            eventTimeMs = eventTimeMs,
            pointers = pointers
        )
        enqueueInputLine(line, allowLazyRestart = ((action and 0xFF) == 0))
    }

    /**
     * Injects a key event (e.g. `KeyEvent.KEYCODE_BACK`) targeted at [displayId], falling back
     * to `input -d <displayId> keyevent <keyCode>` if the daemon is unavailable.
     */
    fun sendKey(displayId: Int, keyCode: Int) {
        if (isDestroyed) return
        val line = FloatingDaemonProtocol.formatKey(displayId, keyCode)
        runCatching {
            writerExecutor.execute {
                if (isDestroyed) return@execute
                val sent = writeLineToDaemon(line)
                if (!sent) {
                    val restarted = tryRateLimitedRestart()
                    if (!restarted || !writeLineToDaemon(line)) {
                        RootManager.execute("input -d $displayId keyevent $keyCode")
                    }
                }
            }
        }
    }

    /**
     * Stops the persistent daemon cleanly (sending `QUIT` before closing the pipe).
     * Can be started again later via [ensureDaemonReady] when another floating window opens.
     */
    fun stopDaemon() {
        synchronized(lifecycleLock) {
            val writer = stdinWriter
            val proc = process
            daemonReady = false
            if (writer != null && proc != null && proc.isAlive) {
                runCatching {
                    writer.write(FloatingDaemonProtocol.formatQuit())
                    writer.newLine()
                    writer.flush()
                }
                runCatching { proc.waitFor(250L, TimeUnit.MILLISECONDS) }
            }
            tearDownProcessLocked()
        }
    }

    fun destroy() {
        isDestroyed = true
        stopDaemon()
        runCatching { writerExecutor.shutdownNow() }
    }

    private fun enqueueInputLine(line: String, allowLazyRestart: Boolean) {
        runCatching {
            writerExecutor.execute {
                if (isDestroyed) return@execute
                if (!writeLineToDaemon(line) && allowLazyRestart) {
                    if (tryRateLimitedRestart()) {
                        writeLineToDaemon(line)
                    }
                }
            }
        }
    }

    private fun writeLineToDaemon(line: String): Boolean {
        val proc = process ?: return false
        val writer = stdinWriter ?: return false
        if (!daemonReady || !proc.isAlive) return false
        return try {
            synchronized(writer) {
                writer.write(line)
                writer.newLine()
                writer.flush()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Daemon pipe write failed: ${e.message}")
            synchronized(lifecycleLock) {
                if (process === proc) {
                    tearDownProcessLocked()
                }
            }
            false
        }
    }

    private fun tryRateLimitedRestart(): Boolean {
        if (isDestroyed) return false
        val now = SystemClock.uptimeMillis()
        val prev = lastRestartAttemptMs.get()
        if (now - prev < RESTART_COOLDOWN_MS) return false
        if (!lastRestartAttemptMs.compareAndSet(prev, now)) return false
        return ensureDaemonReady()
    }

    private fun sendLaunchViaDaemon(
        displayId: Int,
        componentName: String
    ): FloatingDaemonProtocol.LaunchCheckResult? {
        launchReplyQueue.clear()
        val cmd = FloatingDaemonProtocol.formatLaunch(displayId, componentName)
        if (!writeLineToDaemon(cmd)) return null
        val reply = runCatching {
            launchReplyQueue.poll(LAUNCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }.getOrNull() ?: return null
        return FloatingDaemonProtocol.parseLaunchResponse(reply)
    }

    private fun launchComponentViaRootShell(
        displayId: Int,
        componentName: String
    ): FloatingDaemonProtocol.LaunchCheckResult {
        if (!RootManager.isRootGranted()) {
            return FloatingDaemonProtocol.LaunchCheckResult(false, "root not granted")
        }
        val quotedComp = RootManager.quoteShellArg(componentName)
        val firstLines = RootManager.executeMerged(
            "am start --display $displayId --windowingMode 1 -n $quotedComp"
        )
        val firstOut = firstLines.joinToString("\n")
        val firstEval = FloatingDaemonProtocol.evaluateAmStartResult(0, firstOut)
        if (firstEval.success && firstOut.isNotBlank()) return firstEval

        if (firstOut.lowercase().contains("unknown option")) {
            val retryOut = RootManager.executeMerged(
                "am start --display $displayId -n $quotedComp"
            ).joinToString("\n")
            return FloatingDaemonProtocol.evaluateAmStartResult(0, retryOut)
        }
        return if (firstOut.isBlank()) {
            FloatingDaemonProtocol.LaunchCheckResult(false, "empty am start output")
        } else {
            firstEval
        }
    }

    private fun startStdoutReader(proc: Process) {
        Thread({
            runCatching {
                BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { br ->
                    var line: String?
                    while (br.readLine().also { line = it } != null) {
                        val trimmed = line?.trim().orEmpty()
                        when {
                            trimmed == FloatingDaemonProtocol.RESPONSE_READY ->
                                readyQueue.offer(trimmed)
                            trimmed.startsWith(FloatingDaemonProtocol.RESPONSE_LAUNCH_OK_PREFIX) ||
                                trimmed.startsWith(FloatingDaemonProtocol.RESPONSE_LAUNCH_ERR_PREFIX) ->
                                launchReplyQueue.offer(trimmed)
                        }
                    }
                }
            }
            synchronized(lifecycleLock) {
                if (process === proc) {
                    daemonReady = false
                }
            }
        }, "FloatingDaemon-Stdout").apply {
            isDaemon = true
            start()
        }
    }

    private fun startStderrDrainer(proc: Process) {
        Thread({
            runCatching {
                BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { br ->
                    var line: String?
                    while (br.readLine().also { line = it } != null) {
                        val trimmed = line?.trim().orEmpty()
                        if (trimmed.isNotEmpty()) {
                            Log.w(TAG, "daemon stderr: $trimmed")
                        }
                    }
                }
            }
        }, "FloatingDaemon-Stderr").apply {
            isDaemon = true
            start()
        }
    }

    private fun tearDownProcessLocked() {
        daemonReady = false
        runCatching { stdinWriter?.close() }
        stdinWriter = null
        val p = process
        process = null
        if (p != null) {
            runCatching { p.inputStream.close() }
            runCatching { p.errorStream.close() }
            runCatching { p.outputStream.close() }
            runCatching { p.destroy() }
            if (p.isAlive) {
                runCatching { p.destroyForcibly() }
            }
        }
    }
}
