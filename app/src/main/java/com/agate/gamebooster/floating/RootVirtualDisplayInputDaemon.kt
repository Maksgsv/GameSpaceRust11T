package com.agate.gamebooster.floating

import android.hardware.input.InputManager
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.annotation.Keep
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

/**
 * Persistent root `app_process` daemon for zero-fork-latency VirtualDisplay input injection
 * and activity launching across Android 10–16 (API 29–36).
 *
 * Launched via `su`:
 * `CLASSPATH=<apkPath> exec /system/bin/app_process / com.agate.gamebooster.floating.RootVirtualDisplayInputDaemon`
 */
@Keep
object RootVirtualDisplayInputDaemon {

    private const val INJECT_INPUT_EVENT_MODE_ASYNC = 0
    private const val AM_LAUNCH_TIMEOUT_SECONDS = 5L
    private const val MAX_POINTERS = 10

    private data class InjectorTarget(
        val receiver: Any,
        val method: Method,
        val extraTargetUidArg: Boolean = false
    )

    private var setDisplayIdMethod: Method? = null
    private var injectorTarget: InjectorTarget? = null

    private val singleProps = arrayOf(
        MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
    )
    private val singleCoords = arrayOf(
        MotionEvent.PointerCoords().apply {
            pressure = 1.0f
            size = 0.05f
        }
    )
    private val multiPropsPool = Array(MAX_POINTERS) {
        MotionEvent.PointerProperties().apply {
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
    }
    private val multiCoordsPool = Array(MAX_POINTERS) {
        MotionEvent.PointerCoords().apply {
            pressure = 1.0f
            size = 0.05f
        }
    }

    @Keep
    @JvmStatic
    fun main(args: Array<String>) {
        @Suppress("DEPRECATION")
        runCatching {
            if (Looper.getMainLooper() == null) {
                Looper.prepareMainLooper()
            }
        }

        val out = BufferedWriter(OutputStreamWriter(System.out, Charsets.UTF_8))
        val err = System.err

        try {
            initReflection()
        } catch (t: Throwable) {
            err.println("[FloatingDaemon] reflection init failed: ${t.javaClass.simpleName}: ${t.message}")
            err.flush()
        }

        // Signal readiness to client bridge once stdin loop is ready to accept commands.
        out.write(FloatingDaemonProtocol.RESPONSE_READY)
        out.newLine()
        out.flush()

        val reader = BufferedReader(InputStreamReader(System.`in`, Charsets.UTF_8))
        try {
            while (true) {
                val rawLine = reader.readLine() ?: break
                val cmd = FloatingDaemonProtocol.parseCommand(rawLine) ?: continue
                try {
                    when (cmd) {
                        is FloatingDaemonProtocol.Command.Ping -> {
                            out.write(FloatingDaemonProtocol.RESPONSE_PONG)
                            out.newLine()
                            out.flush()
                        }
                        is FloatingDaemonProtocol.Command.Quit -> {
                            out.write(FloatingDaemonProtocol.RESPONSE_BYE)
                            out.newLine()
                            out.flush()
                            break
                        }
                        is FloatingDaemonProtocol.Command.Touch -> {
                            injectSingleTouch(cmd)
                        }
                        is FloatingDaemonProtocol.Command.MultiTouch -> {
                            injectMultiTouch(cmd)
                        }
                        is FloatingDaemonProtocol.Command.Key -> {
                            injectKey(cmd.displayId, cmd.keyCode)
                        }
                        is FloatingDaemonProtocol.Command.Launch -> {
                            val result = executeLaunch(cmd.displayId, cmd.componentName)
                            val response = if (result.success) {
                                FloatingDaemonProtocol.formatLaunchOk(cmd.displayId)
                            } else {
                                FloatingDaemonProtocol.formatLaunchErr(result.reason)
                            }
                            out.write(response)
                            out.newLine()
                            out.flush()
                        }
                    }
                } catch (t: Throwable) {
                    err.println("[FloatingDaemon] command error (${cmd.javaClass.simpleName}): ${t.message}")
                    err.flush()
                    if (cmd is FloatingDaemonProtocol.Command.Launch) {
                        out.write(FloatingDaemonProtocol.formatLaunchErr(t.message ?: "exception"))
                        out.newLine()
                        out.flush()
                    }
                }
            }
        } catch (t: Throwable) {
            err.println("[FloatingDaemon] fatal loop error: ${t.message}")
            err.flush()
        }
    }

    private fun initReflection() {
        setDisplayIdMethod = runCatching {
            InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
        }.getOrNull()

        injectorTarget = resolveInputManagerGlobal()
            ?: resolveLegacyInputManager()
            ?: resolveBinderIInputManager()

        if (injectorTarget == null) {
            System.err.println("[FloatingDaemon] WARNING: no InputManager injection target resolved")
            System.err.flush()
        }
    }

    /**
     * Strategy 1 (Android 14–16 / API 34–36): `android.hardware.input.InputManagerGlobal.getInstance().injectInputEvent(InputEvent, int)`.
     */
    private fun resolveInputManagerGlobal(): InjectorTarget? {
        return runCatching {
            val clazz = Class.forName("android.hardware.input.InputManagerGlobal")
            val getInstance = clazz.getMethod("getInstance")
            val instance = getInstance.invoke(null) ?: return null
            val injectMethod = clazz.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            InjectorTarget(instance, injectMethod)
        }.getOrNull()
    }

    /**
     * Strategy 2 (Android 10–13 / API 29–33): `InputManager.getInstance().injectInputEvent(InputEvent, int)`.
     */
    private fun resolveLegacyInputManager(): InjectorTarget? {
        return runCatching {
            val clazz = InputManager::class.java
            val getInstance = clazz.getMethod("getInstance")
            val instance = getInstance.invoke(null) ?: return null
            val injectMethod = clazz.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            InjectorTarget(instance, injectMethod)
        }.getOrNull()
    }

    /**
     * Strategy 3 (ROM-agnostic Binder fallback): `ServiceManager.getService("input")` -> `IInputManager.Stub.asInterface`.
     */
    private fun resolveBinderIInputManager(): InjectorTarget? {
        return runCatching {
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java)
                .invoke(null, "input") as? IBinder ?: return null
            val stubClass = Class.forName("android.hardware.input.IInputManager\$Stub")
            val iface = stubClass.getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder) ?: return null

            val direct = runCatching {
                iface.javaClass.getMethod(
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
            }.getOrNull()
            if (direct != null) {
                return InjectorTarget(iface, direct, extraTargetUidArg = false)
            }

            val withTarget = runCatching {
                iface.javaClass.getMethod(
                    "injectInputEventToTarget",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
            }.getOrNull()
            if (withTarget != null) {
                InjectorTarget(iface, withTarget, extraTargetUidArg = true)
            } else {
                null
            }
        }.getOrNull()
    }

    private fun applyDisplayId(event: InputEvent, displayId: Int) {
        val method = setDisplayIdMethod ?: return
        runCatching { method.invoke(event, displayId) }
    }

    private fun injectEvent(event: InputEvent): Boolean {
        val target = injectorTarget ?: run {
            initReflection()
            injectorTarget
        } ?: return false

        return runCatching {
            val res = if (target.extraTargetUidArg) {
                target.method.invoke(target.receiver, event, INJECT_INPUT_EVENT_MODE_ASYNC, -1)
            } else {
                target.method.invoke(target.receiver, event, INJECT_INPUT_EVENT_MODE_ASYNC)
            }
            (res as? Boolean) ?: true
        }.getOrDefault(false)
    }

    private fun injectSingleTouch(cmd: FloatingDaemonProtocol.Command.Touch) {
        val now = SystemClock.uptimeMillis()
        val downTime = if (cmd.downTimeMs > 0L) cmd.downTimeMs else now
        val eventTime = maxOf(downTime, if (cmd.eventTimeMs > 0L) cmd.eventTimeMs else now)

        val actionMasked = cmd.action and MotionEvent.ACTION_MASK
        val isUpOrCancel = actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL

        singleProps[0].id = 0
        singleProps[0].toolType = MotionEvent.TOOL_TYPE_FINGER
        singleCoords[0].clear()
        singleCoords[0].x = cmd.x
        singleCoords[0].y = cmd.y
        singleCoords[0].pressure = if (isUpOrCancel) 0.0f else 1.0f
        singleCoords[0].size = 0.05f

        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            cmd.action,
            1,
            singleProps,
            singleCoords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
        try {
            applyDisplayId(event, cmd.displayId)
            injectEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun injectMultiTouch(cmd: FloatingDaemonProtocol.Command.MultiTouch) {
        val count = cmd.pointers.size.coerceIn(1, MAX_POINTERS)
        val now = SystemClock.uptimeMillis()
        val downTime = if (cmd.downTimeMs > 0L) cmd.downTimeMs else now
        val eventTime = maxOf(downTime, if (cmd.eventTimeMs > 0L) cmd.eventTimeMs else now)

        val actionMasked = cmd.action and MotionEvent.ACTION_MASK
        val isAllUpOrCancel = actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL

        val props = Array(count) { i ->
            multiPropsPool[i].apply {
                id = cmd.pointers[i].id
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(count) { i ->
            multiCoordsPool[i].apply {
                clear()
                x = cmd.pointers[i].x
                y = cmd.pointers[i].y
                pressure = if (isAllUpOrCancel) 0.0f else 1.0f
                size = 0.05f
            }
        }

        val event = MotionEvent.obtain(
            downTime,
            eventTime,
            cmd.action,
            count,
            props,
            coords,
            0,
            0,
            1.0f,
            1.0f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
        try {
            applyDisplayId(event, cmd.displayId)
            injectEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun injectKey(displayId: Int, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(
            now,
            now,
            KeyEvent.ACTION_DOWN,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            InputDevice.SOURCE_KEYBOARD
        )
        applyDisplayId(down, displayId)
        injectEvent(down)

        val up = KeyEvent(
            now,
            now + 12L,
            KeyEvent.ACTION_UP,
            keyCode,
            0,
            0,
            KeyCharacterMap.VIRTUAL_KEYBOARD,
            0,
            0,
            InputDevice.SOURCE_KEYBOARD
        )
        applyDisplayId(up, displayId)
        injectEvent(up)
    }

    private fun executeLaunch(displayId: Int, componentName: String): FloatingDaemonProtocol.LaunchCheckResult {
        val first = runAmStart(
            listOf(
                "/system/bin/am",
                "start",
                "--display",
                displayId.toString(),
                "--windowingMode",
                "1",
                "-n",
                componentName
            )
        )
        if (first.success) return first

        // Some custom ROMs reject `--windowingMode` on `am start`; retry without it if that happened.
        if (first.reason.lowercase().contains("unknown option")) {
            return runAmStart(
                listOf(
                    "/system/bin/am",
                    "start",
                    "--display",
                    displayId.toString(),
                    "-n",
                    componentName
                )
            )
        }
        return first
    }

    private fun runAmStart(argv: List<String>): FloatingDaemonProtocol.LaunchCheckResult {
        return try {
            val proc = ProcessBuilder(argv)
                .redirectErrorStream(true)
                .start()
            val outputBuilder = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { br ->
                        var line: String?
                        while (br.readLine().also { line = it } != null) {
                            if (outputBuilder.length < 2048) {
                                if (outputBuilder.isNotEmpty()) outputBuilder.append('\n')
                                outputBuilder.append(line)
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            val finished = proc.waitFor(AM_LAUNCH_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return FloatingDaemonProtocol.LaunchCheckResult(
                    success = false,
                    reason = "am start timed out after ${AM_LAUNCH_TIMEOUT_SECONDS}s"
                )
            }
            readerThread.join(400L)
            FloatingDaemonProtocol.evaluateAmStartResult(proc.exitValue(), outputBuilder.toString())
        } catch (t: Throwable) {
            FloatingDaemonProtocol.LaunchCheckResult(
                success = false,
                reason = "${t.javaClass.simpleName}: ${t.message}"
            )
        }
    }
}
