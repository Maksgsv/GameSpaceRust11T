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
            val nx = (screenX / screenW.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            val ny = (screenY / screenH.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
            val (px, py) = when (displayRotation) {
                Surface.ROTATION_90 -> (1f - ny) to nx
                Surface.ROTATION_180 -> (1f - nx) to (1f - ny)
                Surface.ROTATION_270 -> ny to (1f - nx)
                else -> nx to ny
            }
            val rawX = (px * (panelW - 1)).roundToInt().coerceIn(0, panelW - 1)
            val rawY = (py * (panelH - 1)).roundToInt().coerceIn(0, panelH - 1)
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
                @Suppress("DEPRECATION")
                windowManager.defaultDisplay.getRealMetrics(metrics)
                Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
            }
            return Triple(bounds.width().coerceAtLeast(1), bounds.height().coerceAtLeast(1), rotation)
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
            if (!RootManager.isRootGranted()) {
                Log.w(TAG, "Root permission unavailable; uinput-daemon skipped")
                return false
            }
            val cliPath = RustEngineBridge.resolveCliPath(appContext)
            if (cliPath == null) {
                Log.e(TAG, "libgamespace_cli.so not found in nativeLibraryDir")
                return false
            }

            return try {
                val cmd = "exec ${RootManager.quoteShellArg(cliPath)} uinput-daemon $PANEL_RAW_WIDTH $PANEL_RAW_HEIGHT"
                val proc = ProcessBuilder("su", "-c", cmd)
                    .redirectErrorStream(false)
                    .start()

                val reader = BufferedReader(InputStreamReader(proc.inputStream))
                val deadline = System.currentTimeMillis() + READY_TIMEOUT_MS
                var readyLine: String? = null
                while (System.currentTimeMillis() < deadline && proc.isAlive) {
                    if (reader.ready()) {
                        val line = reader.readLine()?.trim()
                        if (line != null && (line == "READY" || line.startsWith("READY "))) {
                            readyLine = line
                            break
                        }
                    } else {
                        Thread.sleep(15L)
                    }
                }
                if (readyLine == null && proc.isAlive && reader.ready()) {
                    val line = reader.readLine()?.trim()
                    if (line != null && (line == "READY" || line.startsWith("READY "))) {
                        readyLine = line
                    }
                }
                if (readyLine == null) {
                    val errText = try {
                        if (proc.errorStream.available() > 0) {
                            proc.errorStream.bufferedReader().readText().take(240)
                        } else {
                            ""
                        }
                    } catch (_: Exception) {
                        ""
                    }
                    Log.e(TAG, "uinput-daemon failed startup readiness check: $errText")
                    destroyLocked(proc)
                    return false
                }

                parseReadyDimensions(readyLine)
                startPipeDrainThreads(proc, reader)
                registerDisplayCacheListenerLocked()

                daemonProcess = proc
                daemonWriter = BufferedWriter(OutputStreamWriter(proc.outputStream), 512)
                Log.i(TAG, "Started Rust virtual touchscreen daemon (${panelRawWidth}x${panelRawHeight})")
                true
            } catch (e: Exception) {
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
            try {
                daemonWriter?.apply {
                    write("R\nQ\n")
                    flush()
                    close()
                }
            } catch (_: Exception) {}
            daemonWriter = null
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
        val parts = readyLine.split(' ')
        if (parts.size >= 3) {
            val maxX = parts[1].toIntOrNull()
            val maxY = parts[2].toIntOrNull()
            if (maxX != null && maxY != null && maxX >= 99 && maxY >= 99) {
                panelRawWidth = maxX + 1
                panelRawHeight = maxY + 1
                return
            }
        }
        panelRawWidth = PANEL_RAW_WIDTH
        panelRawHeight = PANEL_RAW_HEIGHT
    }

    private fun startPipeDrainThreads(proc: Process, stdoutReader: BufferedReader) {
        Thread({
            try {
                while (stdoutReader.readLine() != null) {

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
        cachedMetrics = null
    }

    private fun sendLine(line: String, autoStart: Boolean = true) {
        synchronized(pipeLock) {
            if (!isAliveLocked()) {
                if (!autoStart || !prepare()) return
            }
            val writer = daemonWriter ?: return
            try {
                writer.write(line)
                writer.write('\n'.code)
                writer.flush()
            } catch (e: Exception) {
                Log.w(TAG, "uinput pipe write broken (${e.message}), recycling daemon")
                daemonWriter = null
                daemonProcess?.let { destroyLocked(it) }
                daemonProcess = null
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
        } catch (_: Exception) {
            try {
                proc.destroyForcibly()
            } catch (_: Exception) {}
        }
    }
}
