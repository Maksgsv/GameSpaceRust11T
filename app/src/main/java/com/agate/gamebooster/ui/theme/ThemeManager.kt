package com.agate.gamebooster.ui.theme

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class AppThemeMode {
    AOSP,
    LIQUID
}

enum class ColorPaletteMode(val displayName: String, val hexCode: String) {
    SYSTEM("System Dynamic", "#SYSTEM"),
    EMERALD("Sage Emerald", "#A8DAB5"),
    CYAN("Ocean Cyan", "#7CD3FF"),
    CRIMSON("Crimson Red", "#FF897D"),
    AMETHYST("Neon Violet", "#D0BCFF"),
    AMBER("Cyber Amber", "#FFBA38"),
    ORANGE("Sunset Orange", "#FFAB91"),
    LIME("Electric Lime", "#D4E157"),
    MAGENTA("Hot Magenta", "#F48FB1"),
    CUSTOM("Custom Color", "#CUSTOM")
}

data class ThemePalette(
    val primary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val accent: Color,
    val glassBorderTint: Color
)

val DefaultEmeraldPalette = ThemePalette(
    primary = Color(0xFF38523A),
    primaryContainer = Color(0xFFA8DAB5),
    onPrimaryContainer = Color(0xFF112716),
    secondary = Color(0xFF364E37),
    onSecondary = Color(0xFFD2E8D4),
    accent = Color(0xFF6DDC8A),
    glassBorderTint = Color(0x40A8DAB5)
)

val CyanPalette = ThemePalette(
    primary = Color(0xFF1B4D5C),
    primaryContainer = Color(0xFF7CD3FF),
    onPrimaryContainer = Color(0xFF001F2A),
    secondary = Color(0xFF193B47),
    onSecondary = Color(0xFFC7EEFF),
    accent = Color(0xFF00D2FF),
    glassBorderTint = Color(0x407CD3FF)
)

val CrimsonPalette = ThemePalette(
    primary = Color(0xFF602321),
    primaryContainer = Color(0xFFFF897D),
    onPrimaryContainer = Color(0xFF3B0909),
    secondary = Color(0xFF4C1D1B),
    onSecondary = Color(0xFFFFDAD4),
    accent = Color(0xFFFF5449),
    glassBorderTint = Color(0x40FF897D)
)

val AmethystPalette = ThemePalette(
    primary = Color(0xFF4A3469),
    primaryContainer = Color(0xFFD0BCFF),
    onPrimaryContainer = Color(0xFF1D004B),
    secondary = Color(0xFF3A2854),
    onSecondary = Color(0xFFE9DDFF),
    accent = Color(0xFFB3C5FF),
    glassBorderTint = Color(0x40D0BCFF)
)

val AmberPalette = ThemePalette(
    primary = Color(0xFF573E10),
    primaryContainer = Color(0xFFFFBA38),
    onPrimaryContainer = Color(0xFF2A1700),
    secondary = Color(0xFF45300B),
    onSecondary = Color(0xFFFFEED9),
    accent = Color(0xFFFFA200),
    glassBorderTint = Color(0x40FFBA38)
)

val OrangePalette = ThemePalette(
    primary = Color(0xFF632B10),
    primaryContainer = Color(0xFFFFAB91),
    onPrimaryContainer = Color(0xFF300D00),
    secondary = Color(0xFF4E2310),
    onSecondary = Color(0xFFFFDBD0),
    accent = Color(0xFFFF6D00),
    glassBorderTint = Color(0x40FFAB91)
)

val LimePalette = ThemePalette(
    primary = Color(0xFF485116),
    primaryContainer = Color(0xFFD4E157),
    onPrimaryContainer = Color(0xFF1B2100),
    secondary = Color(0xFF3A4112),
    onSecondary = Color(0xFFEEF6B0),
    accent = Color(0xFFAEEA00),
    glassBorderTint = Color(0x40D4E157)
)

val MagentaPalette = ThemePalette(
    primary = Color(0xFF63183E),
    primaryContainer = Color(0xFFF48FB1),
    onPrimaryContainer = Color(0xFF3A0021),
    secondary = Color(0xFF4B1630),
    onSecondary = Color(0xFFFFD8E6),
    accent = Color(0xFFFF4081),
    glassBorderTint = Color(0x40F48FB1)
)

fun createCustomPalette(colorArgb: Int): ThemePalette {
    val base = Color(colorArgb)
    val luminance = 0.299f * base.red + 0.587f * base.green + 0.114f * base.blue
    val onContainer = if (luminance > 0.5f) Color(0xFF0F1410) else Color.White
    return ThemePalette(
        primary = Color(
            red = (base.red * 0.35f).coerceIn(0f, 1f),
            green = (base.green * 0.35f).coerceIn(0f, 1f),
            blue = (base.blue * 0.35f).coerceIn(0f, 1f),
            alpha = 1f
        ),
        primaryContainer = base,
        onPrimaryContainer = onContainer,
        secondary = Color(
            red = (base.red * 0.25f).coerceIn(0f, 1f),
            green = (base.green * 0.25f).coerceIn(0f, 1f),
            blue = (base.blue * 0.25f).coerceIn(0f, 1f),
            alpha = 1f
        ),
        onSecondary = Color.White,
        accent = base,
        glassBorderTint = base.copy(alpha = 0.35f)
    )
}

fun createSystemPalette(context: Context): ThemePalette {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        try {
            val scheme = dynamicDarkColorScheme(context)
            return ThemePalette(
                primary = scheme.primaryContainer,
                primaryContainer = scheme.primary,
                onPrimaryContainer = scheme.onPrimary,
                secondary = scheme.secondaryContainer,
                onSecondary = scheme.onSecondaryContainer,
                accent = scheme.primary,
                glassBorderTint = scheme.primary.copy(alpha = 0.35f)
            )
        } catch (e: Throwable) {
            // fallback to default
        }
    }
    return DefaultEmeraldPalette
}

val LocalAppTheme = staticCompositionLocalOf { AppThemeMode.AOSP }
val LocalThemePalette = staticCompositionLocalOf { DefaultEmeraldPalette }

object ThemeManager {
    private const val PREFS_NAME = "agate_theme_prefs"
    private const val KEY_THEME_MODE = "active_theme_mode"
    private const val KEY_COLOR_MODE = "active_color_mode"
    private const val KEY_CUSTOM_ARGB = "active_custom_argb"

    var currentTheme by mutableStateOf(AppThemeMode.AOSP)
        private set

    var currentColorMode by mutableStateOf(ColorPaletteMode.SYSTEM)
        private set

    var customColorArgb by mutableIntStateOf(0xFF00E5FF.toInt())
        private set

    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedMode = prefs?.getString(KEY_THEME_MODE, AppThemeMode.AOSP.name) ?: AppThemeMode.AOSP.name
            currentTheme = try {
                AppThemeMode.valueOf(savedMode)
            } catch (e: Exception) {
                AppThemeMode.AOSP
            }

            val savedColor = prefs?.getString(KEY_COLOR_MODE, ColorPaletteMode.SYSTEM.name) ?: ColorPaletteMode.SYSTEM.name
            currentColorMode = try {
                ColorPaletteMode.valueOf(savedColor)
            } catch (e: Exception) {
                ColorPaletteMode.SYSTEM
            }

            customColorArgb = prefs?.getInt(KEY_CUSTOM_ARGB, 0xFF00E5FF.toInt()) ?: 0xFF00E5FF.toInt()
        }
    }

    fun setTheme(context: Context, mode: AppThemeMode) {
        currentTheme = mode
        val sp = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_THEME_MODE, mode.name).apply()
    }

    fun setColorMode(context: Context, mode: ColorPaletteMode) {
        currentColorMode = mode
        val sp = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_COLOR_MODE, mode.name).apply()
    }

    fun setCustomColor(context: Context, argb: Int) {
        customColorArgb = argb
        currentColorMode = ColorPaletteMode.CUSTOM
        val sp = prefs ?: context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putString(KEY_COLOR_MODE, ColorPaletteMode.CUSTOM.name)
            .putInt(KEY_CUSTOM_ARGB, argb)
            .apply()
    }

    fun getActivePalette(context: Context): ThemePalette {
        return when (currentColorMode) {
            ColorPaletteMode.SYSTEM -> createSystemPalette(context)
            ColorPaletteMode.EMERALD -> DefaultEmeraldPalette
            ColorPaletteMode.CYAN -> CyanPalette
            ColorPaletteMode.CRIMSON -> CrimsonPalette
            ColorPaletteMode.AMETHYST -> AmethystPalette
            ColorPaletteMode.AMBER -> AmberPalette
            ColorPaletteMode.ORANGE -> OrangePalette
            ColorPaletteMode.LIME -> LimePalette
            ColorPaletteMode.MAGENTA -> MagentaPalette
            ColorPaletteMode.CUSTOM -> createCustomPalette(customColorArgb)
        }
    }
}
