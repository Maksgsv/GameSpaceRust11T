package com.agate.gamebooster.recorder

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.IBinder
import android.view.Display
import android.view.Surface
import java.io.Closeable
import java.lang.reflect.Method
import java.util.concurrent.Executor

/**
 * Active handle to a mirrored display (either [VirtualDisplay] or `SurfaceControl` token).
 */
interface MirroredDisplayHandle : Closeable {
    val strategyName: String
}

/**
 * Reads physical/logical display metrics and mirrors the primary display onto an encoder [Surface]
 * across Android 10-16 (API 29-36) using runtime reflection only (compiles cleanly on compileSdk 34).
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
object DisplayMirrorController {
    private const val DISPLAY_NAME = "GameSpaceRec"
    private const val VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR = 1 shl 4

    /**
     * Reads current logical display dimensions, rotation, DPI, and layerStack for display 0
     * via `DisplayManagerGlobal.getInstance().getDisplayInfo(0)`, falling back to 1080x2400.
     */
    fun readDisplayMetrics(displayId: Int = Display.DEFAULT_DISPLAY): DisplayMetricsInfo {
        return try {
            val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
            val dmg = dmgClass.getMethod("getInstance").invoke(null)
                ?: return DisplayMetricsInfo.FALLBACK
            val displayInfo = dmgClass
                .getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
                .invoke(dmg, displayId)
                ?: return DisplayMetricsInfo.FALLBACK

            val width = readIntField(displayInfo, "logicalWidth", 0)
            val height = readIntField(displayInfo, "logicalHeight", 0)
            if (width <= 0 || height <= 0) {
                RecorderLog.warn("DisplayInfo returned invalid dimensions ${width}x${height}; using fallback")
                return DisplayMetricsInfo.FALLBACK
            }

            val rotation = readIntField(displayInfo, "rotation", 0)
            val dpi = readIntField(displayInfo, "logicalDensityDpi", DisplayMetricsInfo.DEFAULT_DENSITY_DPI)
                .takeIf { it > 0 } ?: DisplayMetricsInfo.DEFAULT_DENSITY_DPI
            val layerStack = readIntField(displayInfo, "layerStack", 0)

            DisplayMetricsInfo(
                width = width,
                height = height,
                rotation = rotation,
                densityDpi = dpi,
                layerStack = layerStack
            )
        } catch (t: Throwable) {
            RecorderLog.warn("Failed to read DisplayInfo via DisplayManagerGlobal: ${t.message}; using 1080x2400 fallback")
            DisplayMetricsInfo.FALLBACK
        }
    }

    /**
     * Creates a non-secure auto-mirroring display attached to [surface].
     *
     * Strategy order:
     * 1. Android 14-16 PRIMARY: `DisplayManagerGlobal.getInstance().createVirtualDisplay(...)`
     *    using `VirtualDisplayConfig.Builder` + `VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR` (non-secure, non-trusted).
     * 2. Android 12-16 SECONDARY: static `DisplayManager.createVirtualDisplay(name, w, h, displayIdToMirror, surface)`.
     * 3. Android 10-13 FALLBACK: `SurfaceControl.createDisplay("GameSpaceRec", false)` + transaction APIs.
     */
    fun createDisplayMirror(
        env: AppProcessEnvironment,
        displayInfo: DisplayMetricsInfo,
        videoDims: VideoDimensions,
        surface: Surface
    ): MirroredDisplayHandle {
        val errors = mutableListOf<String>()

        // Strategy 1A: DisplayManagerGlobal.createVirtualDisplay(VirtualDisplayConfig)
        try {
            val handle = createViaDisplayManagerGlobal(env, displayInfo, videoDims, surface)
            if (handle != null) {
                RecorderLog.info("Display mirror active via ${handle.strategyName} (${videoDims.width}x${videoDims.height})")
                return handle
            }
            errors.add("DisplayManagerGlobal.createVirtualDisplay returned null")
        } catch (t: Throwable) {
            errors.add("DisplayManagerGlobal: ${unwrapThrowable(t)}")
            RecorderLog.warn("Strategy 1A (DisplayManagerGlobal) failed: ${unwrapThrowable(t)}")
        }

        // Strategy 1B: Static DisplayManager.createVirtualDisplay(String, int, int, int, Surface)
        try {
            val handle = createViaStaticDisplayManager(videoDims, surface)
            if (handle != null) {
                RecorderLog.info("Display mirror active via ${handle.strategyName} (${videoDims.width}x${videoDims.height})")
                return handle
            }
            errors.add("DisplayManager.createVirtualDisplay returned null")
        } catch (t: Throwable) {
            errors.add("DisplayManager.static: ${unwrapThrowable(t)}")
            RecorderLog.warn("Strategy 1B (DisplayManager static) failed: ${unwrapThrowable(t)}")
        }

        // Strategy 2: SurfaceControl.createDisplay (Android 10-13 fallback)
        try {
            val handle = createViaSurfaceControl(displayInfo, videoDims, surface)
            RecorderLog.info("Display mirror active via ${handle.strategyName} (${videoDims.width}x${videoDims.height})")
            return handle
        } catch (t: Throwable) {
            errors.add("SurfaceControl: ${unwrapThrowable(t)}")
            RecorderLog.warn("Strategy 2 (SurfaceControl) failed: ${unwrapThrowable(t)}")
        }

        throw IllegalStateException(
            "All display mirroring strategies failed: ${errors.joinToString(" | ")}"
        )
    }

    private fun createViaDisplayManagerGlobal(
        env: AppProcessEnvironment,
        displayInfo: DisplayMetricsInfo,
        videoDims: VideoDimensions,
        surface: Surface
    ): MirroredDisplayHandle? {
        val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val dmg = dmgClass.getMethod("getInstance").invoke(null) ?: return null

        val vdcClass = Class.forName("android.hardware.display.VirtualDisplayConfig")
        val builderClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")

        val builder = builderClass.getConstructor(
            String::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        ).newInstance(DISPLAY_NAME, videoDims.width, videoDims.height, displayInfo.densityDpi)

        builderClass.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
        builderClass.getMethod("setFlags", Int::class.javaPrimitiveType)
            .invoke(builder, VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR)

        // Android 13-16 hidden builder API specifying the display ID to mirror (default display 0).
        runCatching {
            builderClass.getMethod("setDisplayIdToMirror", Int::class.javaPrimitiveType)
                .invoke(builder, Display.DEFAULT_DISPLAY)
        }

        val config = builderClass.getMethod("build").invoke(builder)
            ?: throw IllegalStateException("VirtualDisplayConfig.Builder.build() returned null")

        // Dynamically inspect all createVirtualDisplay overloads accepting VirtualDisplayConfig
        // so Android 14, 15, and 16 signature variations are handled cleanly.
        val methods = (dmgClass.methods.asSequence() + dmgClass.declaredMethods.asSequence())
            .distinctBy { "${it.name}:${it.parameterTypes.joinToString(",") { p -> p.name }}" }
            .filter { m ->
                m.name == "createVirtualDisplay" &&
                    m.parameterTypes.any { it.name == vdcClass.name }
            }
            .sortedBy { it.parameterCount }
            .toList()

        if (methods.isEmpty()) {
            throw NoSuchMethodException("No DisplayManagerGlobal.createVirtualDisplay(VirtualDisplayConfig) overload found")
        }

        val executor = Executor { command -> env.callbackHandler.post(command) }
        val contexts = env.candidateAudioContexts()
        var lastError: Throwable? = null

        for (ctx in contexts) {
            for (method in methods) {
                val args = buildOverloadArgs(method, vdcClass, ctx, config, env.callbackHandler, executor)
                    ?: continue
                try {
                    method.isAccessible = true
                    val result = method.invoke(dmg, *args)
                    if (result is VirtualDisplay) {
                        return VirtualDisplayHandle(
                            virtualDisplay = result,
                            strategyName = "DisplayManagerGlobal.createVirtualDisplay(${method.parameterCount} args, ${ctx.describe()})"
                        )
                    }
                } catch (t: Throwable) {
                    lastError = t
                }
            }
        }

        if (lastError != null) throw lastError
        return null
    }

    private fun buildOverloadArgs(
        method: Method,
        vdcClass: Class<*>,
        context: Context,
        config: Any,
        handler: Handler,
        executor: Executor
    ): Array<Any?>? {
        val paramTypes = method.parameterTypes
        val args = arrayOfNulls<Any?>(paramTypes.size)
        var assignedContext = false

        for (i in paramTypes.indices) {
            val type = paramTypes[i]
            args[i] = when {
                type == vdcClass || type.name == vdcClass.name -> config
                Context::class.java.isAssignableFrom(type) -> {
                    if (!assignedContext) {
                        assignedContext = true
                        context
                    } else {
                        null
                    }
                }
                MediaProjection::class.java.isAssignableFrom(type) -> null
                VirtualDisplay.Callback::class.java.isAssignableFrom(type) -> null
                Executor::class.java.isAssignableFrom(type) -> executor
                Handler::class.java.isAssignableFrom(type) -> handler
                type == String::class.java -> context.packageName
                type.isPrimitive -> return null // Unknown primitive parameter; skip this overload safely.
                else -> null
            }
        }
        return args
    }

    private fun createViaStaticDisplayManager(
        videoDims: VideoDimensions,
        surface: Surface
    ): MirroredDisplayHandle? {
        val method = DisplayManager::class.java.getMethod(
            "createVirtualDisplay",
            String::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Surface::class.java
        )
        if (!java.lang.reflect.Modifier.isStatic(method.modifiers)) {
            return null
        }
        val vd = method.invoke(
            null,
            DISPLAY_NAME,
            videoDims.width,
            videoDims.height,
            Display.DEFAULT_DISPLAY,
            surface
        ) as? VirtualDisplay ?: return null
        return VirtualDisplayHandle(
            virtualDisplay = vd,
            strategyName = "DisplayManager.createVirtualDisplay(static)"
        )
    }

    private fun createViaSurfaceControl(
        displayInfo: DisplayMetricsInfo,
        videoDims: VideoDimensions,
        surface: Surface
    ): MirroredDisplayHandle {
        val scClass = Class.forName("android.view.SurfaceControl")
        val createDisplay = scClass.getMethod(
            "createDisplay",
            String::class.java,
            Boolean::class.javaPrimitiveType
        )
        val displayToken = createDisplay.invoke(null, DISPLAY_NAME, false) as? IBinder
            ?: throw IllegalStateException("SurfaceControl.createDisplay returned null token")

        val openTransaction = scClass.getMethod("openTransaction")
        val closeTransaction = scClass.getMethod("closeTransaction")
        val setDisplaySurface = scClass.getMethod(
            "setDisplaySurface",
            IBinder::class.java,
            Surface::class.java
        )
        val setDisplayProjection = scClass.getMethod(
            "setDisplayProjection",
            IBinder::class.java,
            Int::class.javaPrimitiveType,
            Rect::class.java,
            Rect::class.java
        )
        val setDisplayLayerStack = scClass.getMethod(
            "setDisplayLayerStack",
            IBinder::class.java,
            Int::class.javaPrimitiveType
        )

        val layerStackRect = Rect(0, 0, displayInfo.width, displayInfo.height)
        val displayRect = Rect(0, 0, videoDims.width, videoDims.height)

        openTransaction.invoke(null)
        try {
            setDisplaySurface.invoke(null, displayToken, surface)
            setDisplayProjection.invoke(null, displayToken, 0, layerStackRect, displayRect)
            setDisplayLayerStack.invoke(null, displayToken, displayInfo.layerStack)
        } catch (t: Throwable) {
            runCatching {
                scClass.getMethod("destroyDisplay", IBinder::class.java).invoke(null, displayToken)
            }
            throw t
        } finally {
            closeTransaction.invoke(null)
        }

        return SurfaceControlHandle(scClass, displayToken)
    }

    private fun readIntField(target: Any, name: String, fallback: Int): Int {
        return try {
            val field = runCatching { target.javaClass.getField(name) }.getOrNull()
                ?: target.javaClass.getDeclaredField(name).apply { isAccessible = true }
            field.getInt(target)
        } catch (_: Throwable) {
            fallback
        }
    }

    private fun unwrapThrowable(t: Throwable): String {
        val cause = t.cause ?: t
        return "${cause.javaClass.simpleName}: ${cause.message}"
    }

    private class VirtualDisplayHandle(
        private val virtualDisplay: VirtualDisplay,
        override val strategyName: String
    ) : MirroredDisplayHandle {
        override fun close() {
            runCatching { virtualDisplay.release() }
        }
    }

    private class SurfaceControlHandle(
        private val surfaceControlClass: Class<*>,
        private val displayToken: IBinder
    ) : MirroredDisplayHandle {
        override val strategyName: String = "SurfaceControl.createDisplay(non-secure)"

        override fun close() {
            runCatching {
                surfaceControlClass
                    .getMethod("destroyDisplay", IBinder::class.java)
                    .invoke(null, displayToken)
            }
        }
    }
}
