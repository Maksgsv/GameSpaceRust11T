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
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class UinputTouchInjector(
    context: Context
) : TouchInjector {

    companion object {
        private const val TAG = "UinputTouchInjector"
        private const val PANEL_RAW_WIDTH = 10800
        private const val PANEL_RAW_HEIGHT = 24000
        private const val READY_TIMEOUT_MS = 2500L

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
            val parts = readyLine.trim().split(' ')
            if (parts.size < 3) return null
            val maxX = parts[1].toIntOrNull() ?: return null
            val maxY = parts[2].toIntOrNull() ?: return null
            if (maxX !in 99..1_000_000 || maxY !in 99..1_000_000) return null
            return (maxX + 1) to (maxY + 1)
        }

        internal fun readReadyLineWithTimeout(
            reader: BufferedReader,
            isAlive: () -> Boolean,
            timeoutMs: Long = READY_TIMEOUT_MS,
            nanoTimeProvider: () -> Long = System::nanoTime,
            sleepFn: (Long) -> Unit = Thread::sleep
        ): String? {
            val timeoutNs = TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(1L))
            val startNs = nanoTimeProvider()
            while (nanoTimeProvider() - startNs < timeoutNs && isAlive()) {
                if (reader.ready()) {
                    val rawLine = reader.readLine() ?: return null
                    val trimmed = rawLine.trim()
                    if (trimmed == "READY" || trimmed.startsWith("READY ")) {
                        return trimmed
                    }
                } else {
                    sleepFn(15L)
                }
            }
            if (isAlive() && reader.ready()) {
                val rawLine = reader.readLine() ?: return null
                val trimmed = rawLine.trim()
                if (trimmed == "READY" || trimmed.startsWith("READY ")) {
                    return trimmed
                }
            }
            return null
        }
    }

    override val maxSlots: Int = 10

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pipeLock = Any()

    @Volatile
    private var panelRawWidth: Int = PANEL_RAW_WIDTH

    @Volatile
    private var panelRawHeight: Int = PANEL_RAW_HEIGHT

    @Volatile
    private var cachedMetrics: Triple<Int, Int, Int>? = null

    @Volatile
    private var displayListenerRegistered = false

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

    override fun prepare(): Boolean {
        synchronized(pipeLock) {
            if (isAliveLocked()) return true
            if (daemonProcess != null || daemonWriter != null || displayListenerRegistered) {
                cleanupDeadDaemonLocked()
            }
            if (!RootManager.isRootGranted()) {
                Log.w(TAG, "Root permission unavailable; uinput-daemon skipped")
                return false
            }
            val cliPath = RustEngineBridge.resolveCliPath(appContext)
            if (cliPath == null) {
                Log.e(TAG, "libgamespace_cli.so not found in nativeLibraryDir")
                return false
            }

            var proc: Process? = null
            var reader: BufferedReader? = null
            var writer: BufferedWriter? = null
            return try {
                val cmd = "exec ${RootManager.quoteShellArg(cliPath)} uinput-daemon $PANEL_RAW_WIDTH $PANEL_RAW_HEIGHT"
                val startedProc = ProcessBuilder("su", "-c", cmd)
                    .redirectErrorStream(false)
                    .start()
                    .also { proc = it }

                val stdoutReader = BufferedReader(InputStreamReader(startedProc.inputStream))
                    .also { reader = it }
                val readyLine = readReadyLineWithTimeout(stdoutReader, { startedProc.isAlive })
                if (readyLine == null) {
                    val errText = try {
                        val errStream = startedProc.errorStream
                        val avail = errStream.available()
                        if (avail > 0) {
                            val buf = ByteArray(avail.coerceAtMost(240))
                            val read = errStream.read(buf)
                            if (read > 0) String(buf, 0, read, Charsets.UTF_8) else ""
                        } else {
                            ""
                        }
                    } catch (_: Exception) {
                        ""
                    }
                    Log.e(TAG, "uinput-daemon failed startup readiness check: $errText")
                    closeQuietly(stdoutReader)
                    destroyLocked(startedProc)
                    return false
                }

                parseReadyDimensions(readyLine)
                val startedWriter = BufferedWriter(OutputStreamWriter(startedProc.outputStream), 512)
                    .also { writer = it }
                startPipeDrainThreads(startedProc, stdoutReader)
                registerDisplayCacheListenerLocked()

                daemonProcess = startedProc
                daemonWriter = startedWriter
                Log.i(TAG, "Started Rust virtual touchscreen daemon (${panelRawWidth}x${panelRawHeight})")
                true
            } catch (e: Exception) {
                if (e is InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                unregisterDisplayCacheListenerLocked()
                closeQuietly(writer)
                closeQuietly(reader)
                proc?.let { destroyLocked(it) }
                Log.e(TAG, "Failed launching uinput-daemon: ${e.message}")
                false
            }
        }
    }

    override fun dispatchDown(pointerId: Int, screenX: Float, screenY: Float) {
        val slot = pointerId.coerceIn(0, maxSlots - 1)
        val (rx, ry) = toRaw(screenX, screenY)
        sendLine(String.format(Locale.US, "D %d %d %d", slot, rx, ry))
    }

    override fun dispatchMove(pointerId: Int, screenX: Float, screenY: Float) {
        val slot = pointerId.coerceIn(0, maxSlots - 1)
        val (rx, ry) = toRaw(screenX, screenY)
        sendLine(String.format(Locale.US, "M %d %d %d", slot, rx, ry))
    }

    override fun dispatchUp(pointerId: Int) {
        val slot = pointerId.coerceIn(0, maxSlots - 1)
        sendLine(String.format(Locale.US, "U %d", slot))
    }

    override fun dispatchSimultaneousDown(pointers: List<Pair<Int, Pair<Float, Float>>>) {
        if (pointers.isEmpty()) return
        val parts = pointers.joinToString(";") { (pointerId, coords) ->
            val slot = pointerId.coerceIn(0, maxSlots - 1)
            val (rx, ry) = toRaw(coords.first, coords.second)
            String.format(Locale.US, "D:%d:%d:%d", slot, rx, ry)
        }
        sendLine("B $parts")
    }

    override fun dispatchSimultaneousUp(pointerIds: List<Int>) {
        if (pointerIds.isEmpty()) return
        val parts = pointerIds.joinToString(";") { pointerId ->
            val slot = pointerId.coerceIn(0, maxSlots - 1)
            String.format(Locale.US, "U:%d", slot)
        }
        sendLine("B $parts")
    }

    override fun releaseAll() {
        sendLine("R", autoStart = false)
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
        }
    }

    private fun toRaw(screenX: Float, screenY: Float): Pair<Int, Int> {
        val (w, h, rotation) = cachedMetrics ?: resolveDisplayMetrics(windowManager, appContext).also {
            cachedMetrics = it
        }
        return screenToRawPanelCoords(
            screenX,
            screenY,
            w,
            h,
            rotation,
            panelW = panelRawWidth,
            panelH = panelRawHeight
        )
    }

    private fun parseReadyDimensions(readyLine: String) {
        val parsed = parseReadyDimensionsOrNull(readyLine)
        if (parsed != null) {
            panelRawWidth = parsed.first
            panelRawHeight = parsed.second
        } else {
            panelRawWidth = PANEL_RAW_WIDTH
            panelRawHeight = PANEL_RAW_HEIGHT
        }
    }

    private fun startPipeDrainThreads(proc: Process, stdoutReader: BufferedReader) {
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
        Thread({
            try {
                BufferedReader(InputStreamReader(proc.errorStream)).use { errReader ->
                    while (true) {
                        val line = errReader.readLine() ?: break
                        if (line.isNotBlank()) {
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
                displayManager?.registerDisplayListener(displayListener, mainHandler)
                displayListenerRegistered = true
            } catch (e: Exception) {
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

    private fun sendLine(line: String, autoStart: Boolean = true) {
        synchronized(pipeLock) {
            if (!isAliveLocked()) {
                if (daemonProcess != null || daemonWriter != null || displayListenerRegistered) {
                    cleanupDeadDaemonLocked()
                }
                if (!autoStart || !prepare()) return
            }
            val writer = daemonWriter ?: return
            try {
                writer.write(line)
                writer.write('\n'.code)
                writer.flush()
            } catch (e: Exception) {
                Log.w(TAG, "uinput pipe write broken (${e.message}), recycling daemon")
                cleanupDeadDaemonLocked()
            }
        }
    }

    private fun isAliveLocked(): Boolean {
        val proc = daemonProcess ?: return false
        return proc.isAlive && daemonWriter != null
    }

    private fun destroyLocked(proc: Process) {
        try {
            if (!proc.waitFor(120L, TimeUnit.MILLISECONDS)) {
                proc.destroy()
            }
            if (proc.isAlive) {
                proc.destroyForcibly()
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
        try {
            closeable?.close()
        } catch (_: Exception) {}
    }
}
