package com.agate.gamebooster.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * AOSP & Google Pixel Material 3 Expressive Shape Tokens.
 * Features signature 28dp extraLarge curvature for grouped settings containers and dialogs.
 */
val PixelCardShape = RoundedCornerShape(28.dp)
val PixelSubCardShape = RoundedCornerShape(18.dp)
val PixelButtonShape = RoundedCornerShape(24.dp)
val PixelIconContainerShape = CircleShape
val PixelBadgeShape = RoundedCornerShape(12.dp)

val AospShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),   // Tooltips, micro-indicators
    small = RoundedCornerShape(8.dp),        // Chips, compact badges
    medium = RoundedCornerShape(16.dp),      // Sub-cards, segmented buttons
    large = RoundedCornerShape(24.dp),       // FABs, action buttons
    extraLarge = RoundedCornerShape(28.dp)   // Pixel Settings Cards & Sheets
)
