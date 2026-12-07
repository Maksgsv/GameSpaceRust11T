package com.agate.gamebooster.mapping

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.root.RootManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

class UinputTouchInjector(
    context: Context
) : TouchInjector {

    companion object {
        private const val TAG = "UinputTouchInjector"
        private const val PANEL_RAW_WIDTH = 10800
        private const val PANEL_RAW_HEIGHT = 24000
        private const val READY_TIMEOUT_MS = 2500L
        private const val READY_POLL_SLICE_NS = 50_000_000L
        internal const val PREPARE_FAILURE_COOLDOWN_MS = 3000L
        private const val DESTROY_STDIN_EOF_WAIT_MS = 120L
        private const val DESTROY_SIGTERM_GRACE_MS = 120L
        private const val MAX_ERR_SNIPPET_CHARS = 240
        private const val MAX_READY_LINE_BYTES = 4096
        private val WHITESPACE_REGEX = Regex("\\s+")

        internal fun resolveWindowManager(context: Context): Pair<Context, WindowManager> {
            val appCtx = context.applicationContext
            val uiCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.isUiContext) {
                        context
                    } else {
                        val dm = appCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
                        if (display != null) {
                            appCtx.createDisplayContext(display)
                                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
                        } else {
                            appCtx
                        }
                    }
                } catch (_: Exception) {
                    appCtx
                }
            } else {
                appCtx
            }
            val wm = uiCtx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            return uiCtx to wm
        }

        fun screenToRawPanelCoords(
            screenX: Float,
            screenY: Float,
            screenW: Int,
            screenH: Int,
            displayRotation: Int,
            panelW: Int = PANEL_RAW_WIDTH,
            panelH: Int = PANEL_RAW_HEIGHT
        ): Pair<Int, Int> {
            val safeX = if (screenX.isFinite()) screenX else 0f
            val safeY = if (screenY.isFinite()) screenY else 0f
            val safePanelW = panelW.coerceAtLeast(1)
            val safePanelH = panelH.coerceAtLeast(1)
            val nx = (safeX / screenW.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            val ny = (safeY / screenH.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            val (px, py) = when (displayRotation) {
                Surface.ROTATION_90 -> (1f - ny) to nx
                Surface.ROTATION_180 -> (1f - nx) to (1f - ny)
                Surface.ROTATION_270 -> ny to (1f - nx)
                else -> nx to ny
            }
            val rawX = (px * (safePanelW - 1)).roundToInt().coerceIn(0, safePanelW - 1)
            val rawY = (py * (safePanelH - 1)).roundToInt().coerceIn(0, safePanelH - 1)
            return rawX to rawY
        }

        fun resolveDisplayMetrics(windowManager: WindowManager, context: Context): Triple<Int, Int, Int> {
            val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val defaultDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val rotation = defaultDisplay?.rotation ?: Surface.ROTATION_0
            val bounds: Rect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    windowManager.maximumWindowMetrics.bounds
                } catch (_: Exception) {
                    val metrics = DisplayMetrics()
                    @Suppress("DEPRECATION")
                    defaultDisplay?.getRealMetrics(metrics)
                    Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
                }
            } else {
                val metrics = DisplayMetrics()
                try {
                    if (defaultDisplay != null) {
                        @Suppress("DEPRECATION")
                        defaultDisplay.getRealMetrics(metrics)
                    } else {
                        @Suppress("DEPRECATION")
                        windowManager.defaultDisplay?.getRealMetrics(metrics)
                    }
                } catch (_: Exception) {}
                Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
            }
            return Triple(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1), rotation)
        }

        internal fun parseReadyDimensionsOrNull(readyLine: String): Pair<Int, Int>? {
            val trimmed = readyLine.trim()
            if (trimmed.isEmpty()) return null
            val parts = trimmed.split(WHITESPACE_REGEX)
            if (parts.size != 3 || parts[0] != "READY") return null
            val maxX = parts[1].toIntOrNull() ?: return null
            val maxY = parts[2].toIntOrNull() ?: return null
            if (maxX !in 99..1_000_000 || maxY !in 99..1_000_000) return null
            return (maxX + 1) to (maxY + 1)
        }

        internal fun isInFailureCooldown(
            nowNs: Long,
            lastFailureNs: Long,
            hasFailure: Boolean,
            cooldownMs: Long = PREPARE_FAILURE_COOLDOWN_MS
        ): Boolean {
            if (!hasFailure || cooldownMs <= 0L) return false
            val elapsedNs = nowNs - lastFailureNs
            return elapsedNs in 0L until TimeUnit.MILLISECONDS.toNanos(cooldownMs)
        }

        internal fun readReadyLineWithTimeout(
            input: InputStream,
            isAlive: () -> Boolean,
            timeoutMs: Long = READY_TIMEOUT_MS,
            onTimeout: () -> Unit = {}
        ): String? {
            val safeTimeoutMs = timeoutMs.coerceAtLeast(1L)
            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(safeTimeoutMs)
            val readyRef = AtomicReference<String?>(null)
            val doneLatch = CountDownLatch(1)
            val readerThread = Thread({
                val lineBuf = ByteArrayOutputStream(128)
                try {
                    while (!Thread.currentThread().isInterrupted) {
                        val b = input.read()
                        if (b == -1) {
                            if (lineBuf.size() > 0) {
                                val trimmed = String(lineBuf.toByteArray(), Charsets.UTF_8).trim()
                                if (trimmed == "READY" || trimmed.startsWith("READY ")) {
                                    readyRef.set(trimmed)
                                }
                            }
                            break
                        }
                        if (b == '\n'.code) {
                            val trimmed = String(lineBuf.toByteArray(), Charsets.UTF_8).trim()
                            lineBuf.reset()
                            if (trimmed == "READY" || trimmed.startsWith("READY ")) {
                                readyRef.set(trimmed)
                                break
                            }
                        } else if (lineBuf.size() < MAX_READY_LINE_BYTES) {
                            lineBuf.write(b)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    doneLatch.countDown()
                }
            }, "UinputDaemon-ReadyReader").apply {
                isDaemon = true
                start()
            }

            try {
                while (true) {
                    val remainingNs = deadlineNs - System.nanoTime()
                    if (remainingNs <= 0L) break
                    val sliceNs = remainingNs.coerceAtMost(READY_POLL_SLICE_NS)
                    if (doneLatch.await(sliceNs, TimeUnit.NANOSECONDS)) {
                        return readyRef.get()
                    }
                    if (!isAlive()) {
                        doneLatch.await(25L, TimeUnit.MILLISECONDS)
                        break
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }

            val found = readyRef.get()
            if (found != null) return found

            if (doneLatch.count > 0L) {
                // Interrupt the reader thread BEFORE running onTimeout (which tears down the
                // child process / closes the write end) so blocked reads unblock without ever
                // synchronizing on a reader lock held by readerThread.
                readerThread.interrupt()
                try {
                    onTimeout()
                } catch (_: Exception) {}
                try {
                    doneLatch.await(50L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            return readyRef.get()
        }

        private fun closeQuietlyStatic(closeable: Closeable?) {
            try {
                closeable?.close()
            } catch (_: Exception) {}
        }
    }

    override val maxSlots: Int = 10

    private val appContext = context.applicationContext
    private val resolvedWindowPair = resolveWindowManager(context)
    private val uiContext = resolvedWindowPair.first
    private val windowManager = resolvedWindowPair.second
    private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pipeLock = Any()
    private val commandBuffer = StringBuilder(64)
    private var commandChars = CharArray(128)

    private val _daemonErrorFlow = MutableStateFlow<String?>(null)
    val daemonErrorFlow: StateFlow<String?> = _daemonErrorFlow.asStateFlow()

    @Volatile
    private var panelRawSize: Pair<Int, Int> = PANEL_RAW_WIDTH to PANEL_RAW_HEIGHT

    @Volatile
    private var cachedMetrics: Triple<Int, Int, Int>? = null

    @Volatile
    private var displayListenerRegistered = false

    private var hasPrepareFailure = false
    private var lastPrepareFailureNs = 0L

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            cachedMetrics = null
        }

        override fun onDisplayRemoved(displayId: Int) {
            cachedMetrics = null
        }

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                cachedMetrics = null
            }
        }
    }

    @Volatile
    private var daemonProcess: Process? = null

    @Volatile
    private var daemonWriter: BufferedWriter? = null

    override fun currentError(): String? = _daemonErrorFlow.value

    private fun checkRootForPrepare(): Boolean {
        val mainLooper = Looper.getMainLooper()
        return if (mainLooper != null && Looper.myLooper() === mainLooper) {
            RootManager.isRootGranted()
        } else {
            RootManager.ensureRootGranted()
        }
    }

    private fun recordPrepareFailureLocked(message: String) {
        hasPrepareFailure = true
        lastPrepareFailureNs = System.nanoTime()
        _daemonErrorFlow.value = message
    }

    override fun prepare(): Boolean {
        synchronized(pipeLock) {
            if (isAliveLocked()) return true
            if (daemonProcess != null || daemonWriter != null || displayListenerRegistered) {
                cleanupDeadDaemonLocked()
            }
            if (isInFailureCooldown(System.nanoTime(), lastPrepareFailureNs, hasPrepareFailure)) {
                return false
            }
            if (!checkRootForPrepare()) {
                Log.w(TAG, "Root permission unavailable; uinput-daemon skipped")
                recordPrepareFailureLocked("Root permission required for touch mapping")
                return false
            }
            val cliPath = RustEngineBridge.resolveCliPath(appContext)
            if (cliPath == null) {
                Log.e(TAG, "libgamespace_cli.so not found in nativeLibraryDir")
                recordPrepareFailureLocked("Native touch engine binary missing")
                return false
            }

            var proc: Process? = null
            var writer: BufferedWriter? = null
            val procDestroyed = AtomicBoolean(false)
            fun destroyStartedProcOnce(target: Process) {
                if (procDestroyed.compareAndSet(false, true)) {
                    destroyLocked(target)
                }
            }
            return try {
                val cmd = "exec ${RootManager.quoteShellArg(cliPath)} uinput-daemon $PANEL_RAW_WIDTH $PANEL_RAW_HEIGHT"
                val startedProc = ProcessBuilder("su", "-c", cmd)
                    .redirectErrorStream(false)
                    .start()
                    .also { proc = it }

                val errSnippet = StringBuilder()
                val errLock = Any()
                val stderrThread = startStderrDrainThread(startedProc, errSnippet, errLock)

                val readyLine = readReadyLineWithTimeout(
                    input = startedProc.inputStream,
                    isAlive = { startedProc.isAlive },
                    onTimeout = { destroyStartedProcOnce(startedProc) }
                )
                if (readyLine == null) {
                    destroyStartedProcOnce(startedProc)
                    try {
                        stderrThread.join(40L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    val errText = synchronized(errLock) { errSnippet.toString().trim() }
                    Log.e(TAG, "uinput-daemon failed startup readiness check: $errText")
                    val uiMessage = if (errText.isNotEmpty()) {
                        "Touch daemon failed: $errText"
                    } else {
                        "Touch daemon failed startup check"
                    }
                    recordPrepareFailureLocked(uiMessage)
                    return false
                }

                parseReadyDimensions(readyLine)
                val startedWriter = BufferedWriter(OutputStreamWriter(startedProc.outputStream), 512)
                    .also { writer = it }
                val stdoutReader = BufferedReader(InputStreamReader(startedProc.inputStream, Charsets.UTF_8))
                startStdoutDrainThread(stdoutReader)
                registerDisplayCacheListenerLocked()

                daemonProcess = startedProc
                daemonWriter = startedWriter
                hasPrepareFailure = false
                _daemonErrorFlow.value = null
                val (pw, ph) = panelRawSize
                Log.i(TAG, "Started Rust virtual touchscreen daemon (${pw}x${ph})")
                true
            } catch (e: Exception) {
                if (e is InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                unregisterDisplayCacheListenerLocked()
                closeQuietly(writer)
                proc?.let { destroyStartedProcOnce(it) }
                Log.e(TAG, "Failed launching uinput-daemon: ${e.message}")
                recordPrepareFailureLocked("Failed to launch touch daemon")
                false
            }
        }
    }

    override fun dispatchDown(pointerId: Int, screenX: Float, screenY: Float) {
        val slot = pointerId.coerceIn(0, maxSlots - 1)
        sendCommand(autoStart = true) { buf ->
            val (rx, ry) = toRawLocked(screenX, screenY)
            buf.append("D ").append(slot).append(' ').append(rx).append(' ').append(ry)
        }
    }

    override fun dispatchMove(pointerId: Int, screenX: Float, screenY: Float) {
        val slot = pointerId.coerceIn(0, maxSlots - 1)
        sendCommand(autoStart = false) { buf ->
            val (rx, ry) = toRawLocked(screenX, screenY)
            buf.append("M ").append(slot).append(' ').append(rx).append(' ').append(ry)
        }
    }

    override fun dispatchUp(pointerId: Int) {
        val slot = pointerId.coerceIn(0, maxSlots - 1)
        sendCommand(autoStart = false) { buf ->
            buf.append("U ").append(slot)
        }
    }

    override fun dispatchSimultaneousDown(pointers: List<Pair<Int, Pair<Float, Float>>>) {
        if (pointers.isEmpty()) return
        sendCommand(autoStart = true) { buf ->
            buf.append("B ")
            for ((idx, entry) in pointers.withIndex()) {
                if (idx > 0) buf.append(';')
                val slot = entry.first.coerceIn(0, maxSlots - 1)
                val (rx, ry) = toRawLocked(entry.second.first, entry.second.second)
                buf.append("D:").append(slot).append(':').append(rx).append(':').append(ry)
            }
        }
    }

    override fun dispatchSimultaneousUp(pointerIds: List<Int>) {
        if (pointerIds.isEmpty()) return
        sendCommand(autoStart = false) { buf ->
            buf.append("B ")
            for ((idx, pointerId) in pointerIds.withIndex()) {
                if (idx > 0) buf.append(';')
                val slot = pointerId.coerceIn(0, maxSlots - 1)
                buf.append("U:").append(slot)
            }
        }
    }

    override fun releaseAll() {
        sendCommand(autoStart = false) { buf ->
            buf.append('R')
        }
    }

    override fun shutdown() {
        synchronized(pipeLock) {
            unregisterDisplayCacheListenerLocked()
            val writer = daemonWriter
            daemonWriter = null
            try {
                writer?.apply {
                    write("R\nQ\n")
                    flush()
                }
            } catch (_: Exception) {
            } finally {
                closeQuietly(writer)
            }
            daemonProcess?.let { destroyLocked(it) }
            daemonProcess = null
            hasPrepareFailure = false
            _daemonErrorFlow.value = null
        }
    }

    private fun toRawLocked(screenX: Float, screenY: Float): Pair<Int, Int> {
        val (w, h, rotation) = if (displayListenerRegistered) {
            cachedMetrics ?: resolveDisplayMetrics(windowManager, uiContext).also {
                cachedMetrics = it
            }
        } else {
            resolveDisplayMetrics(windowManager, uiContext)
        }
        val (panelW, panelH) = panelRawSize
        return screenToRawPanelCoords(
            screenX,
            screenY,
            w,
            h,
            rotation,
            panelW = panelW,
            panelH = panelH
        )
    }

    private fun parseReadyDimensions(readyLine: String) {
        panelRawSize = parseReadyDimensionsOrNull(readyLine)
            ?: (PANEL_RAW_WIDTH to PANEL_RAW_HEIGHT)
    }

    private fun startStdoutDrainThread(stdoutReader: BufferedReader) {
        Thread({
            try {
                stdoutReader.use { reader ->
                    while (reader.readLine() != null) {
                    }
                }
            } catch (_: Exception) {}
        }, "UinputDaemon-StdoutDrain").apply {
            isDaemon = true
            start()
        }
    }

    private fun startStderrDrainThread(
        proc: Process,
        snippet: StringBuilder,
        snippetLock: Any
    ): Thread {
        return Thread({
            try {
                BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { errReader ->
                    while (true) {
                        val line = errReader.readLine() ?: break
                        if (line.isNotBlank()) {
                            synchronized(snippetLock) {
                                if (snippet.length < MAX_ERR_SNIPPET_CHARS) {
                                    if (snippet.isNotEmpty()) snippet.append("; ")
                                    val remaining = MAX_ERR_SNIPPET_CHARS - snippet.length
                                    if (remaining > 0) {
                                        snippet.append(line.trim().take(remaining))
                                    }
                                }
                            }
                            Log.w(TAG, "uinput-daemon: $line")
                        }
                    }
                }
            } catch (_: Exception) {}
        }, "UinputDaemon-StderrDrain").apply {
            isDaemon = true
            start()
        }
    }

    private fun registerDisplayCacheListenerLocked() {
        if (!displayListenerRegistered) {
            cachedMetrics = null
            try {
                val dm = displayManager
                if (dm != null) {
                    dm.registerDisplayListener(displayListener, mainHandler)
                    displayListenerRegistered = true
                }
            } catch (e: Exception) {
                displayListenerRegistered = false
                Log.w(TAG, "Failed registering DisplayListener: ${e.message}")
            }
        }
    }

    private fun unregisterDisplayCacheListenerLocked() {
        if (displayListenerRegistered) {
            try {
                displayManager?.unregisterDisplayListener(displayListener)
            } catch (_: Exception) {}
            displayListenerRegistered = false
        }
        mainHandler.removeCallbacksAndMessages(null)
        cachedMetrics = null
    }

    private fun cleanupDeadDaemonLocked() {
        unregisterDisplayCacheListenerLocked()
        val writer = daemonWriter
        daemonWriter = null
        closeQuietly(writer)
        val proc = daemonProcess
        daemonProcess = null
        proc?.let { destroyLocked(it) }
    }

    private inline fun sendCommand(autoStart: Boolean, fill: (StringBuilder) -> Unit) {
        synchronized(pipeLock) {
            if (!isAliveLocked()) {
                if (daemonProcess != null || daemonWriter != null || displayListenerRegistered) {
                    cleanupDeadDaemonLocked()
                }
                if (!autoStart || !prepare()) return
            }
            val writer = daemonWriter ?: return
            commandBuffer.setLength(0)
            fill(commandBuffer)
            val len = commandBuffer.length
            if (len == 0) return
            try {
                if (commandChars.size < len) {
                    commandChars = CharArray(len.coerceAtLeast(commandChars.size * 2))
                }
                commandBuffer.getChars(0, len, commandChars, 0)
                writer.write(commandChars, 0, len)
                writer.write('\n'.code)
                writer.flush()
            } catch (e: Exception) {
                Log.w(TAG, "uinput pipe write broken (${e.message}), recycling daemon")
                cleanupDeadDaemonLocked()
                _daemonErrorFlow.value = "Touch daemon connection lost"
            }
        }
    }

    private fun isAliveLocked(): Boolean {
        val proc = daemonProcess ?: return false
        return proc.isAlive && daemonWriter != null
    }

    private fun destroyLocked(proc: Process) {
        try {
            closeQuietly(proc.outputStream)
            if (!proc.waitFor(DESTROY_STDIN_EOF_WAIT_MS, TimeUnit.MILLISECONDS)) {
                proc.destroy()
                if (!proc.waitFor(DESTROY_SIGTERM_GRACE_MS, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        } catch (e: Exception) {
            if (e is InterruptedException) {
                Thread.currentThread().interrupt()
            }
            try {
                proc.destroyForcibly()
            } catch (_: Exception) {}
        } finally {
            closeQuietly(proc.outputStream)
            closeQuietly(proc.inputStream)
            closeQuietly(proc.errorStream)
        }
    }

    private fun closeQuietly(closeable: Closeable?) {
        closeQuietlyStatic(closeable)
    }
}
