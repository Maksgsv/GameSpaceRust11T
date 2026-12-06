package com.agate.gamebooster.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

val M3ShapeExtraSmall = RoundedCornerShape(4.dp)
val M3ShapeSmall = RoundedCornerShape(8.dp)
val M3ShapeMedium = RoundedCornerShape(12.dp)
val M3ShapeLarge = RoundedCornerShape(16.dp)
val M3ShapeExtraLarge = RoundedCornerShape(28.dp)
val M3ShapeFull = CircleShape

val M3Shapes = Shapes(
    extraSmall = M3ShapeExtraSmall,
    small = M3ShapeSmall,
    medium = M3ShapeMedium,
    large = M3ShapeLarge,
    extraLarge = M3ShapeExtraLarge
)
