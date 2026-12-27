package com.agate.gamebooster.floating

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Surface
import com.agate.gamebooster.service.LiveLogger

/**
 * Android 10–16 (API 29–36) resilient [VirtualDisplay] creator using tiered capability flags.
 *
 * On Android 14–16, requesting `VIRTUAL_DISPLAY_FLAG_TRUSTED` or `VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH`
 * from a regular app process can throw `SecurityException` unless granted privileged display
 * permissions. This factory tries the richest compatible flag tier first and degrades gracefully
 * without ever mirroring the main display (`OWN_CONTENT_ONLY` is always preserved).
 */
internal object VirtualDisplayFactory {

    private const val TAG = "VirtualDisplayFactory"
    private const val DISPLAY_NAME = "GameSpaceFloatingVD"

    // Standard & hidden AOSP DisplayManager.VIRTUAL_DISPLAY_FLAG_* constants
    const val FLAG_PUBLIC = 1 shl 0                  // 1
    const val FLAG_PRESENTATION = 1 shl 1            // 2
    const val FLAG_OWN_CONTENT_ONLY = 1 shl 3        // 8
    const val FLAG_SUPPORTS_TOUCH = 1 shl 6          // 64
    const val FLAG_TRUSTED = 1 shl 10                // 1024

    data class FlagTier(
        val label: String,
        val flags: Int
    )

    data class CreatedVirtualDisplay(
        val virtualDisplay: VirtualDisplay,
        val displayId: Int,
        val tierLabel: String,
        val flagsUsed: Int
    )

    /**
     * Ordered from highest capability to widest compatibility across AOSP / custom ROMs.
     */
    val FLAG_TIERS: List<FlagTier> = listOf(
        FlagTier(
            label = "trusted-touch",
            flags = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH or FLAG_TRUSTED
        ),
        FlagTier(
            label = "public-touch",
            flags = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH
        ),
        FlagTier(
            label = "public-presentation",
            flags = FLAG_PUBLIC or FLAG_PRESENTATION or FLAG_OWN_CONTENT_ONLY
        ),
        FlagTier(
            label = "public-own",
            flags = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY
        )
    )

    fun create(
        context: Context,
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
        surface: Surface
    ): CreatedVirtualDisplay? {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: run {
            Log.e(TAG, "DisplayManager unavailable")
            return null
        }

        for (tier in FLAG_TIERS) {
            val vd = tryCreateWithFlags(dm, widthPx, heightPx, densityDpi, surface, tier.flags)
                ?: tryCreateViaConfigReflection(dm, widthPx, heightPx, densityDpi, surface, tier.flags)
                ?: continue

            val displayId = runCatching { vd.display?.displayId ?: Display.INVALID_DISPLAY }
                .getOrDefault(Display.INVALID_DISPLAY)

            if (displayId > Display.DEFAULT_DISPLAY) {
                LiveLogger.i(
                    TAG,
                    "created VirtualDisplay id=$displayId tier=${tier.label} flags=0x${tier.flags.toString(16)} " +
                        "size=${widthPx}x${heightPx}@${densityDpi}dpi"
                )
                return CreatedVirtualDisplay(
                    virtualDisplay = vd,
                    displayId = displayId,
                    tierLabel = tier.label,
                    flagsUsed = tier.flags
                )
            } else {
                Log.w(TAG, "tier=${tier.label} returned invalid displayId=$displayId; releasing")
                runCatching { vd.release() }
            }
        }

        LiveLogger.w(TAG, "all VirtualDisplay tiers failed (${widthPx}x${heightPx}@${densityDpi}dpi)")
        return null
    }

    private fun tryCreateWithFlags(
        dm: DisplayManager,
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
        surface: Surface,
        flags: Int
    ): VirtualDisplay? {
        return try {
            dm.createVirtualDisplay(
                DISPLAY_NAME,
                widthPx,
                heightPx,
                densityDpi,
                surface,
                flags
            )
        } catch (se: SecurityException) {
            Log.d(TAG, "createVirtualDisplay flags=0x${flags.toString(16)} denied: ${se.message}")
            null
        } catch (t: Throwable) {
            Log.w(TAG, "createVirtualDisplay flags=0x${flags.toString(16)} threw ${t.javaClass.simpleName}: ${t.message}")
            null
        }
    }

    /**
     * Reflection path for Android 13–16 `VirtualDisplayConfig.Builder` in case a ROM gates or alters
     * the legacy 6-arg `DisplayManager.createVirtualDisplay` overload.
     */
    private fun tryCreateViaConfigReflection(
        dm: DisplayManager,
        widthPx: Int,
        heightPx: Int,
        densityDpi: Int,
        surface: Surface,
        flags: Int
    ): VirtualDisplay? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        return try {
            val builderClass = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
            val ctor = builderClass.getConstructor(
                String::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            val builder = ctor.newInstance(DISPLAY_NAME, widthPx, heightPx, densityDpi)
            builderClass.getMethod("setSurface", Surface::class.java).invoke(builder, surface)
            builderClass.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, flags)
            val config = builderClass.getMethod("build").invoke(builder) ?: return null

            val configClass = Class.forName("android.hardware.display.VirtualDisplayConfig")
            val createMethod = dm.javaClass.getMethod("createVirtualDisplay", configClass)
            createMethod.invoke(dm, config) as? VirtualDisplay
        } catch (_: SecurityException) {
            null
        } catch (_: Throwable) {
            null
        }
    }
}
