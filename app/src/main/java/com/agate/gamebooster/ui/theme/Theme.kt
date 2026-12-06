package com.agate.gamebooster.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
fun GameBoosterTheme(
    colorMode: ColorPaletteMode = ThemeManager.currentColorMode,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current

    val colorScheme = remember(colorMode, context) {
        ThemeManager.buildM3DarkColorScheme(
            context = context,
            mode = colorMode
        )
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = M3Typography,
        shapes = M3Shapes,
        content = content
    )
}
