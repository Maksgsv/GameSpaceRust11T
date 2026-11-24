package com.agate.gamebooster.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
fun GameBoosterTheme(
    themeMode: AppThemeMode = ThemeManager.currentTheme,
    colorMode: ColorPaletteMode = ThemeManager.currentColorMode,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val activePalette = remember(colorMode, ThemeManager.customColorArgb) {
        ThemeManager.getActivePalette(context)
    }

    val colorScheme = if (themeMode == AppThemeMode.LIQUID) {
        darkColorScheme(
            primary = activePalette.accent,
            onPrimary = AospBg,
            primaryContainer = activePalette.primary,
            onPrimaryContainer = AospTextPrimary,
            secondary = activePalette.primaryContainer,
            onSecondary = AospBg,
            background = AospBg,
            onBackground = AospTextPrimary,
            surface = AospSurfaceContainerLow,
            onSurface = AospTextPrimary,
            surfaceVariant = AospSurfaceContainer,
            onSurfaceVariant = AospTextSecondary,
            surfaceContainer = AospSurfaceContainer,
            surfaceContainerLow = AospSurfaceContainerLow,
            surfaceContainerHigh = AospSurfaceContainerHigh,
            surfaceContainerHighest = AospSurfaceContainerHighest,
            outline = activePalette.glassBorderTint,
            error = AospError,
            onError = AospOnError
        )
    } else {
        darkColorScheme(
            primary = activePalette.primaryContainer,
            onPrimary = activePalette.onPrimaryContainer,
            primaryContainer = activePalette.primary,
            onPrimaryContainer = AospTextPrimary,
            secondary = activePalette.secondary,
            onSecondary = activePalette.onSecondary,
            background = AospBg,
            onBackground = AospTextPrimary,
            surface = AospBg,
            onSurface = AospTextPrimary,
            surfaceVariant = AospSurfaceContainer,
            onSurfaceVariant = AospTextSecondary,
            surfaceContainer = AospSurfaceContainer,
            surfaceContainerLow = AospSurfaceContainerLow,
            surfaceContainerHigh = AospSurfaceContainerHigh,
            surfaceContainerHighest = AospSurfaceContainerHighest,
            outline = activePalette.primaryContainer.copy(alpha = 0.35f),
            error = AospError,
            onError = AospOnError
        )
    }

    CompositionLocalProvider(
        LocalAppTheme provides themeMode,
        LocalThemePalette provides activePalette
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AospTypography,
            shapes = AospShapes,
            content = content
        )
    }
}
