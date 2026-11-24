package com.agate.gamebooster.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring

/**
 * AOSP & Material 3 Expressive Motion and Easing Tokens.
 */
object AospMotion {
    // Emphasized Easing Curves
    val Emphasized = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val Standard = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)

    // Spring Physics Specs (M3 Expressive Organic Motion)
    fun <T> organicSpring(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioLowBouncy, // 0.75f - subtle organic rebound
        stiffness = Spring.StiffnessMediumLow       // 400f - smooth, agile motion
    )

    fun <T> responsiveSpring(): SpringSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,  // 1.0f - instant precision
        stiffness = Spring.StiffnessMedium
    )
}
