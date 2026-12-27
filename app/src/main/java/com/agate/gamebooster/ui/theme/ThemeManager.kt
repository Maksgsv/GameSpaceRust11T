package com.agate.gamebooster.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.agate.gamebooster.nativecore.RustCore
import org.json.JSONObject

enum class ColorPaletteMode {
    SYSTEM,
    EMERALD,
    CYAN,
    CRIMSON,
    AMETHYST,
    AMBER
}

private data class M3PresetRoles(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiary: Color,
    val onTertiary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color
)

private val EmeraldPreset = M3PresetRoles(
    primary = Color(0xFF82D99A),
    onPrimary = Color(0xFF00391A),
    primaryContainer = Color(0xFF0F522B),
    onPrimaryContainer = Color(0xFF9EF6B4),
    secondary = Color(0xFFB5CCB9),
    onSecondary = Color(0xFF213527),
    secondaryContainer = Color(0xFF374B3C),
    onSecondaryContainer = Color(0xFFD1E8D5),
    tertiary = Color(0xFFA2CED9),
    onTertiary = Color(0xFF023640),
    tertiaryContainer = Color(0xFF204D57),
    onTertiaryContainer = Color(0xFFBEEAF6)
)

private val CyanPreset = M3PresetRoles(
    primary = Color(0xFF7ED0FF),
    onPrimary = Color(0xFF00344A),
    primaryContainer = Color(0xFF004C6A),
    onPrimaryContainer = Color(0xFFC4E7FF),
    secondary = Color(0xFFB4C9D8),
    onSecondary = Color(0xFF1F333F),
    secondaryContainer = Color(0xFF364956),
    onSecondaryContainer = Color(0xFFD0E6F5),
    tertiary = Color(0xFFC8C2EA),
    onTertiary = Color(0xFF302C4C),
    tertiaryContainer = Color(0xFF474364),
    onTertiaryContainer = Color(0xFFE5DEFF)
)

private val CrimsonPreset = M3PresetRoles(
    primary = Color(0xFFFFB3B4),
    onPrimary = Color(0xFF5F1219),
    primaryContainer = Color(0xFF7E292E),
    onPrimaryContainer = Color(0xFFFFDAD9),
    secondary = Color(0xFFE6BDBA),
    onSecondary = Color(0xFF442928),
    secondaryContainer = Color(0xFF5D3F3D),
    onSecondaryContainer = Color(0xFFFFDAD8),
    tertiary = Color(0xFFE5C18D),
    onTertiary = Color(0xFF422C05),
    tertiaryContainer = Color(0xFF5B421A),
    onTertiaryContainer = Color(0xFFFFDEA8)
)

private val AmethystPreset = M3PresetRoles(
    primary = Color(0xFFD0BCFF),
    onPrimary = Color(0xFF381E72),
    primaryContainer = Color(0xFF4F378B),
    onPrimaryContainer = Color(0xFFEADDFF),
    secondary = Color(0xFFCCC2DC),
    onSecondary = Color(0xFF332D41),
    secondaryContainer = Color(0xFF4A4458),
    onSecondaryContainer = Color(0xFFE8DEF8),
    tertiary = Color(0xFFEFB8C8),
    onTertiary = Color(0xFF492532),
    tertiaryContainer = Color(0xFF633B48),
    onTertiaryContainer = Color(0xFFFFD8E4)
)

private val AmberPreset = M3PresetRoles(
    primary = Color(0xFFF3BF48),
    onPrimary = Color(0xFF412D00),
    primaryContainer = Color(0xFF5D4200),
    onPrimaryContainer = Color(0xFFFFDF9B),
    secondary = Color(0xFFD7C5A0),
    onSecondary = Color(0xFF3A2F15),
    secondaryContainer = Color(0xFF52452A),
    onSecondaryContainer = Color(0xFFF4E0BB),
    tertiary = Color(0xFFAFCFA9),
    onTertiary = Color(0xFF1C361C),
    tertiaryContainer = Color(0xFF324D30),
    onTertiaryContainer = Color(0xFFCAEBC4)
)

private fun buildPresetDarkColorScheme(roles: M3PresetRoles): ColorScheme {
    return darkColorScheme(
        primary = roles.primary,
        onPrimary = roles.onPrimary,
        primaryContainer = roles.primaryContainer,
        onPrimaryContainer = roles.onPrimaryContainer,
        secondary = roles.secondary,
        onSecondary = roles.onSecondary,
        secondaryContainer = roles.secondaryContainer,
        onSecondaryContainer = roles.onSecondaryContainer,
        tertiary = roles.tertiary,
        onTertiary = roles.onTertiary,
        tertiaryContainer = roles.tertiaryContainer,
        onTertiaryContainer = roles.onTertiaryContainer,
        background = M3Bg,
        onBackground = M3OnSurface,
        surface = M3Bg,
        onSurface = M3OnSurface,
        surfaceVariant = M3SurfaceVariant,
        onSurfaceVariant = M3OnSurfaceVariant,
        surfaceContainerLowest = M3SurfaceContainerLowest,
        surfaceContainerLow = M3SurfaceContainerLow,
        surfaceContainer = M3SurfaceContainer,
        surfaceContainerHigh = M3SurfaceContainerHigh,
        surfaceContainerHighest = M3SurfaceContainerHighest,
        outline = M3Outline,
        outlineVariant = M3OutlineVariant,
        error = M3Error,
        onError = M3OnError,
        errorContainer = M3ErrorContainer,
        onErrorContainer = M3OnErrorContainer
    )
}

object ThemeManager {
    private const val PREFS_NAME = "agate_theme_prefs"
    private const val KEY_COLOR_MODE = "color_palette_mode"

    var currentColorMode by mutableStateOf(ColorPaletteMode.EMERALD)
        private set

    internal fun isDynamicColorSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        return sdkInt >= Build.VERSION_CODES.S
    }

    internal fun parseColorPaletteMode(
        raw: String?,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): ColorPaletteMode {
        if (RustCore.isLoaded) {
            val name = RustCore.nativeConfigParseColorPaletteMode(raw ?: "", sdkInt)
            return try { ColorPaletteMode.valueOf(name) } catch (_: Exception) { ColorPaletteMode.EMERALD }
        }
        val parsed = if (raw.isNullOrBlank()) {
            ColorPaletteMode.EMERALD
        } else {
            try { ColorPaletteMode.valueOf(raw.trim()) } catch (_: Exception) { ColorPaletteMode.EMERALD }
        }
        return if (parsed == ColorPaletteMode.SYSTEM && !isDynamicColorSupported(sdkInt)) {
            ColorPaletteMode.EMERALD
        } else {
            parsed
        }
    }

    fun init(context: Context) {
        RustCore.ensureBootstrapped(context)
        val snap = RustCore.parseJsonObjectOrNull(RustCore.nativeConfigSnapshotJson())
        val savedColor = snap?.optString("colorPaletteMode", ColorPaletteMode.EMERALD.name)
        currentColorMode = parseColorPaletteMode(savedColor)
    }

    fun setColorMode(context: Context, mode: ColorPaletteMode): Boolean {
        RustCore.ensureBootstrapped(context)
        val resolved = if (mode == ColorPaletteMode.SYSTEM && !isDynamicColorSupported()) {
            ColorPaletteMode.EMERALD
        } else {
            mode
        }
        val patch = JSONObject().put("colorPaletteMode", resolved.name).toString()
        if (!RustCore.isLoaded || !RustCore.nativeConfigUpdateJson(patch)) return false
        currentColorMode = resolved
        return true
    }

    fun buildM3DarkColorScheme(
        context: Context,
        mode: ColorPaletteMode = currentColorMode
    ): ColorScheme {
        return when (mode) {
            ColorPaletteMode.SYSTEM -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try {
                        dynamicDarkColorScheme(context)
                    } catch (_: Exception) {
                        buildPresetDarkColorScheme(EmeraldPreset)
                    }
                } else {
                    buildPresetDarkColorScheme(EmeraldPreset)
                }
            }
            ColorPaletteMode.EMERALD -> buildPresetDarkColorScheme(EmeraldPreset)
            ColorPaletteMode.CYAN -> buildPresetDarkColorScheme(CyanPreset)
            ColorPaletteMode.CRIMSON -> buildPresetDarkColorScheme(CrimsonPreset)
            ColorPaletteMode.AMETHYST -> buildPresetDarkColorScheme(AmethystPreset)
            ColorPaletteMode.AMBER -> buildPresetDarkColorScheme(AmberPreset)
        }
    }
}
