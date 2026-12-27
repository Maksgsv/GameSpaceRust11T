package com.agate.gamebooster.crosshair

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure, pixel-space geometry metrics shared identically by both Android [AndroidCanvas]
 * (in-game overlay) and Jetpack Compose [DrawScope] (live preview).
 */
data class CrosshairGeometry(
    val style: CrosshairStyle,
    val foregroundColorArgb: Int,
    val outlineColorArgb: Int,
    val sizePx: Float,
    val outerRadiusPx: Float,
    val strokePx: Float,
    val outlineStrokePx: Float,
    val dotRadiusPx: Float,
    val dotOutlineRadiusPx: Float,
    val centerPinRadiusPx: Float,
    val centerPinOutlineRadiusPx: Float,
    val armInnerPx: Float,
    val armOuterPx: Float,
    val circleRadiusPx: Float,
    val circleStrokePx: Float,
    val circleOutlineStrokePx: Float,
    val circleTickInnerPx: Float,
    val circleTickOuterPx: Float
) {
    companion object {
        const val OUTLINE_EXTRA_DP: Float = 1.5f
        const val OUTLINE_BASE_ALPHA: Int = 0xAA
        const val WINDOW_PADDING_DP: Float = 8f
        const val MIN_WINDOW_SIZE_PX: Int = 16

        fun sanitizeDensity(density: Float): Float =
            if (density.isFinite() && density > 0f) density else 1f

        fun resolveForegroundColorArgb(config: CrosshairConfig): Int {
            val norm = config.normalized()
            val alpha = (norm.opacity * 255f).roundToInt().coerceIn(0, 255)
            return (norm.colorArgb and 0x00FFFFFF) or (alpha shl 24)
        }

        fun resolveOutlineColorArgb(config: CrosshairConfig): Int {
            val norm = config.normalized()
            val alpha = (OUTLINE_BASE_ALPHA * norm.opacity).roundToInt().coerceIn(0, 255)
            return alpha shl 24
        }

        fun compute(config: CrosshairConfig, density: Float): CrosshairGeometry {
            val norm = config.normalized()
            val d = sanitizeDensity(density)

            val sizePx = norm.sizeDp * d
            val outerRadiusPx = sizePx * 0.5f
            val strokePx = norm.thicknessDp * d
            val outlineExtraPx = OUTLINE_EXTRA_DP * d
            val outlineStrokePx = strokePx + outlineExtraPx
            val outlineHalfExtraPx = outlineExtraPx * 0.5f

            val dotRadiusDp = (norm.sizeDp * 0.10f + norm.thicknessDp * 0.45f)
                .coerceIn(1.5f, (norm.sizeDp * 0.42f).coerceAtLeast(1.5f))
            val dotRadiusPx = dotRadiusDp * d
            val dotOutlineRadiusPx = dotRadiusPx + outlineHalfExtraPx

            val pinRadiusDp = (norm.thicknessDp * 0.45f)
                .coerceIn(0.75f, (norm.sizeDp * 0.085f).coerceAtLeast(0.75f))
            val centerPinRadiusPx = pinRadiusDp * d
            val centerPinOutlineRadiusPx = centerPinRadiusPx + outlineHalfExtraPx

            val gapDp = (norm.sizeDp * 0.15f + norm.thicknessDp * 0.35f)
                .coerceIn(1.6f, (norm.sizeDp * 0.24f).coerceAtLeast(1.6f))
            val armOuterPx = outerRadiusPx
            val maxInnerPx = (armOuterPx - 1.5f * d).coerceAtLeast(0f)
            val armInnerPx = min(gapDp * d, maxInnerPx)

            val circleRadiusPx = outerRadiusPx * 0.66f
            val circleStrokePx = (strokePx * 0.85f).coerceAtLeast(1f * d)
            val circleOutlineStrokePx = circleStrokePx + outlineExtraPx
            val circleTickOuterPx = outerRadiusPx
            val circleTickInnerPx = min(outerRadiusPx * 0.48f, (circleTickOuterPx - 1.5f * d).coerceAtLeast(0f))

            return CrosshairGeometry(
                style = norm.style,
                foregroundColorArgb = resolveForegroundColorArgb(norm),
                outlineColorArgb = resolveOutlineColorArgb(norm),
                sizePx = sizePx,
                outerRadiusPx = outerRadiusPx,
                strokePx = strokePx,
                outlineStrokePx = outlineStrokePx,
                dotRadiusPx = dotRadiusPx,
                dotOutlineRadiusPx = dotOutlineRadiusPx,
                centerPinRadiusPx = centerPinRadiusPx,
                centerPinOutlineRadiusPx = centerPinOutlineRadiusPx,
                armInnerPx = armInnerPx,
                armOuterPx = armOuterPx,
                circleRadiusPx = circleRadiusPx,
                circleStrokePx = circleStrokePx,
                circleOutlineStrokePx = circleOutlineStrokePx,
                circleTickInnerPx = circleTickInnerPx,
                circleTickOuterPx = circleTickOuterPx
            )
        }

        /**
         * Compact square surface dimension in pixels guaranteed to enclose all strokes,
         * round caps, and dark contrast outlines with anti-aliasing safety margin,
         * keeping SurfaceFlinger overdraw minimal. Always returns an even integer >= [MIN_WINDOW_SIZE_PX].
         */
        fun computeOverlayWindowSizePx(config: CrosshairConfig, density: Float): Int {
            val norm = config.normalized()
            val d = sanitizeDensity(density)
            val requiredDp = norm.sizeDp + norm.thicknessDp + OUTLINE_EXTRA_DP + WINDOW_PADDING_DP
            val rawPx = ceil(requiredDp * d).toInt().coerceAtLeast(MIN_WINDOW_SIZE_PX)
            return if (rawPx % 2 == 0) rawPx else rawPx + 1
        }

        fun computeOffsetPx(offsetDp: Float, density: Float): Int {
            val d = sanitizeDensity(density)
            val safeOffset = if (offsetDp.isFinite()) {
                offsetDp.coerceIn(CrosshairConfig.MIN_OFFSET_DP, CrosshairConfig.MAX_OFFSET_DP)
            } else {
                0f
            }
            val rawPx = safeOffset * d
            return if (rawPx >= 0f) rawPx.roundToInt() else -(-rawPx).roundToInt()
        }
    }
}

/**
 * Reusable Android [Paint] pool to avoid per-frame allocations inside overlay [android.view.View.onDraw].
 */
internal class CrosshairPaintCache {
    val outlineStrokePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val outlineFillPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    val foregroundStrokePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val foregroundFillPaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
}

/**
 * Renders the configured crosshair onto an Android [AndroidCanvas] centered at ([centerX], [centerY]).
 * Draws a dark contrast outline (`0xAA000000`, `thickness + 1.5dp`) behind all foreground strokes so
 * the reticle remains razor-sharp across both bright outdoor skies and dark indoor scenes.
 */
fun drawCrosshairOnCanvas(
    canvas: AndroidCanvas,
    centerX: Float,
    centerY: Float,
    density: Float,
    config: CrosshairConfig
) {
    drawCrosshairOnCanvas(canvas, centerX, centerY, density, config, CrosshairPaintCache())
}

internal fun drawCrosshairOnCanvas(
    canvas: AndroidCanvas,
    centerX: Float,
    centerY: Float,
    density: Float,
    config: CrosshairConfig,
    paints: CrosshairPaintCache
) {
    val g = CrosshairGeometry.compute(config, density)

    paints.outlineStrokePaint.color = g.outlineColorArgb
    paints.outlineFillPaint.color = g.outlineColorArgb
    paints.foregroundStrokePaint.color = g.foregroundColorArgb
    paints.foregroundFillPaint.color = g.foregroundColorArgb

    when (g.style) {
        CrosshairStyle.DOT -> {
            canvas.drawCircle(centerX, centerY, g.dotOutlineRadiusPx, paints.outlineFillPaint)
            canvas.drawCircle(centerX, centerY, g.dotRadiusPx, paints.foregroundFillPaint)
        }

        CrosshairStyle.PLUS -> {
            // Pass 1: contrast outline
            paints.outlineStrokePaint.strokeWidth = g.outlineStrokePx
            drawFourArmsCanvas(canvas, centerX, centerY, g.armInnerPx, g.armOuterPx, paints.outlineStrokePaint)
            canvas.drawCircle(centerX, centerY, g.centerPinOutlineRadiusPx, paints.outlineFillPaint)

            // Pass 2: vibrant foreground
            paints.foregroundStrokePaint.strokeWidth = g.strokePx
            drawFourArmsCanvas(canvas, centerX, centerY, g.armInnerPx, g.armOuterPx, paints.foregroundStrokePaint)
            canvas.drawCircle(centerX, centerY, g.centerPinRadiusPx, paints.foregroundFillPaint)
        }

        CrosshairStyle.CIRCLE_CROSS -> {
            // Pass 1: contrast outline
            paints.outlineStrokePaint.strokeWidth = g.circleOutlineStrokePx
            canvas.drawCircle(centerX, centerY, g.circleRadiusPx, paints.outlineStrokePaint)
            paints.outlineStrokePaint.strokeWidth = g.outlineStrokePx
            drawFourArmsCanvas(canvas, centerX, centerY, g.circleTickInnerPx, g.circleTickOuterPx, paints.outlineStrokePaint)
            canvas.drawCircle(centerX, centerY, g.centerPinOutlineRadiusPx, paints.outlineFillPaint)

            // Pass 2: vibrant foreground
            paints.foregroundStrokePaint.strokeWidth = g.circleStrokePx
            canvas.drawCircle(centerX, centerY, g.circleRadiusPx, paints.foregroundStrokePaint)
            paints.foregroundStrokePaint.strokeWidth = g.strokePx
            drawFourArmsCanvas(canvas, centerX, centerY, g.circleTickInnerPx, g.circleTickOuterPx, paints.foregroundStrokePaint)
            canvas.drawCircle(centerX, centerY, g.centerPinRadiusPx, paints.foregroundFillPaint)
        }

        CrosshairStyle.T_CROSS -> {
            // Pass 1: contrast outline (left, right, bottom — open top for unobstructed headshots)
            paints.outlineStrokePaint.strokeWidth = g.outlineStrokePx
            drawTArmsCanvas(canvas, centerX, centerY, g.armInnerPx, g.armOuterPx, paints.outlineStrokePaint)
            canvas.drawCircle(centerX, centerY, g.centerPinOutlineRadiusPx, paints.outlineFillPaint)

            // Pass 2: vibrant foreground
            paints.foregroundStrokePaint.strokeWidth = g.strokePx
            drawTArmsCanvas(canvas, centerX, centerY, g.armInnerPx, g.armOuterPx, paints.foregroundStrokePaint)
            canvas.drawCircle(centerX, centerY, g.centerPinRadiusPx, paints.foregroundFillPaint)
        }
    }
}

private fun drawFourArmsCanvas(
    canvas: AndroidCanvas,
    cx: Float,
    cy: Float,
    inner: Float,
    outer: Float,
    paint: Paint
) {
    canvas.drawLine(cx - outer, cy, cx - inner, cy, paint)
    canvas.drawLine(cx + inner, cy, cx + outer, cy, paint)
    canvas.drawLine(cx, cy - outer, cx, cy - inner, paint)
    canvas.drawLine(cx, cy + inner, cx, cy + outer, paint)
}

private fun drawTArmsCanvas(
    canvas: AndroidCanvas,
    cx: Float,
    cy: Float,
    inner: Float,
    outer: Float,
    paint: Paint
) {
    canvas.drawLine(cx - outer, cy, cx - inner, cy, paint)
    canvas.drawLine(cx + inner, cy, cx + outer, cy, paint)
    canvas.drawLine(cx, cy + inner, cx, cy + outer, paint)
}

/**
 * Renders the configured crosshair onto a Jetpack Compose [DrawScope] using the exact same
 * [CrosshairGeometry] math as [drawCrosshairOnCanvas].
 */
fun DrawScope.drawCrosshair(
    center: Offset,
    config: CrosshairConfig
) {
    val g = CrosshairGeometry.compute(config, density)
    val outlineColor = Color(g.outlineColorArgb)
    val foregroundColor = Color(g.foregroundColorArgb)

    when (g.style) {
        CrosshairStyle.DOT -> {
            drawCircle(color = outlineColor, radius = g.dotOutlineRadiusPx, center = center)
            drawCircle(color = foregroundColor, radius = g.dotRadiusPx, center = center)
        }

        CrosshairStyle.PLUS -> {
            drawFourArmsCompose(center, g.armInnerPx, g.armOuterPx, outlineColor, g.outlineStrokePx)
            drawCircle(color = outlineColor, radius = g.centerPinOutlineRadiusPx, center = center)

            drawFourArmsCompose(center, g.armInnerPx, g.armOuterPx, foregroundColor, g.strokePx)
            drawCircle(color = foregroundColor, radius = g.centerPinRadiusPx, center = center)
        }

        CrosshairStyle.CIRCLE_CROSS -> {
            drawCircle(
                color = outlineColor,
                radius = g.circleRadiusPx,
                center = center,
                style = Stroke(width = g.circleOutlineStrokePx)
            )
            drawFourArmsCompose(center, g.circleTickInnerPx, g.circleTickOuterPx, outlineColor, g.outlineStrokePx)
            drawCircle(color = outlineColor, radius = g.centerPinOutlineRadiusPx, center = center)

            drawCircle(
                color = foregroundColor,
                radius = g.circleRadiusPx,
                center = center,
                style = Stroke(width = g.circleStrokePx)
            )
            drawFourArmsCompose(center, g.circleTickInnerPx, g.circleTickOuterPx, foregroundColor, g.strokePx)
            drawCircle(color = foregroundColor, radius = g.centerPinRadiusPx, center = center)
        }

        CrosshairStyle.T_CROSS -> {
            drawTArmsCompose(center, g.armInnerPx, g.armOuterPx, outlineColor, g.outlineStrokePx)
            drawCircle(color = outlineColor, radius = g.centerPinOutlineRadiusPx, center = center)

            drawTArmsCompose(center, g.armInnerPx, g.armOuterPx, foregroundColor, g.strokePx)
            drawCircle(color = foregroundColor, radius = g.centerPinRadiusPx, center = center)
        }
    }
}

private fun DrawScope.drawFourArmsCompose(
    center: Offset,
    inner: Float,
    outer: Float,
    color: Color,
    strokeWidth: Float
) {
    drawLine(
        color = color,
        start = Offset(center.x - outer, center.y),
        end = Offset(center.x - inner, center.y),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(center.x + inner, center.y),
        end = Offset(center.x + outer, center.y),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(center.x, center.y - outer),
        end = Offset(center.x, center.y - inner),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(center.x, center.y + inner),
        end = Offset(center.x, center.y + outer),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
}

private fun DrawScope.drawTArmsCompose(
    center: Offset,
    inner: Float,
    outer: Float,
    color: Color,
    strokeWidth: Float
) {
    drawLine(
        color = color,
        start = Offset(center.x - outer, center.y),
        end = Offset(center.x - inner, center.y),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(center.x + inner, center.y),
        end = Offset(center.x + outer, center.y),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
    drawLine(
        color = color,
        start = Offset(center.x, center.y + inner),
        end = Offset(center.x, center.y + outer),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round
    )
}

/**
 * Interactive real-time scope preview card for Settings and the in-game Right Sidebar.
 * Renders a dark tactical grid/scope backdrop with live animated crosshair updates and offset visualization.
 */
@Composable
fun CrosshairPreviewBox(
    config: CrosshairConfig,
    modifier: Modifier = Modifier
) {
    val norm = config.normalized()
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)

    val animSizeDp by animateFloatAsState(
        targetValue = norm.sizeDp,
        animationSpec = tween(durationMillis = 80),
        label = "crosshairPreviewSize"
    )
    val animThicknessDp by animateFloatAsState(
        targetValue = norm.thicknessDp,
        animationSpec = tween(durationMillis = 80),
        label = "crosshairPreviewThickness"
    )
    val animOpacity by animateFloatAsState(
        targetValue = norm.opacity,
        animationSpec = tween(durationMillis = 80),
        label = "crosshairPreviewOpacity"
    )
    val animOffsetXDp by animateFloatAsState(
        targetValue = norm.offsetXDp,
        animationSpec = tween(durationMillis = 80),
        label = "crosshairPreviewOffsetX"
    )
    val animOffsetYDp by animateFloatAsState(
        targetValue = norm.offsetYDp,
        animationSpec = tween(durationMillis = 80),
        label = "crosshairPreviewOffsetY"
    )
    val animColor by animateColorAsState(
        targetValue = Color((norm.colorArgb and 0x00FFFFFF) or 0xFF000000.toInt()),
        animationSpec = tween(durationMillis = 110),
        label = "crosshairPreviewColor"
    )

    val liveConfig = norm.copy(
        colorArgb = animColor.toArgb(),
        sizeDp = animSizeDp,
        thicknessDp = animThicknessDp,
        opacity = 1.0f,
        offsetXDp = animOffsetXDp,
        offsetYDp = animOffsetYDp
    )

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 140.dp, minHeight = 132.dp)
            .clip(shape)
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF1C222D),
                        Color(0xFF12161E),
                        Color(0xFF0B0D12)
                    )
                )
            )
            .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.65f), shape)
    ) {
        // Layer 1: Dark tactical scope grid, center reference axes, range ring & corner brackets
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val gridStep = 16.dp.toPx()
            val gridColor = Color.White.copy(alpha = 0.055f)
            val axisColor = Color.White.copy(alpha = 0.12f)
            val scopeRingColor = Color.White.copy(alpha = 0.08f)
            val bracketColor = Color.White.copy(alpha = 0.18f)

            // Vertical grid lines centered symmetrically around cx
            var x = cx + gridStep
            while (x < size.width) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x += gridStep
            }
            x = cx - gridStep
            while (x > 0f) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
                x -= gridStep
            }

            // Horizontal grid lines centered symmetrically around cy
            var y = cy + gridStep
            while (y < size.height) {
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += gridStep
            }
            y = cy - gridStep
            while (y > 0f) {
                drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y -= gridStep
            }

            // Center axes so offset shifts are visually clear
            drawLine(axisColor, Offset(0f, cy), Offset(size.width, cy), strokeWidth = 1f)
            drawLine(axisColor, Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 1f)

            // Outer scope range ring
            val rangeRadius = min(size.width, size.height) * 0.36f
            drawCircle(
                color = scopeRingColor,
                radius = rangeRadius,
                center = Offset(cx, cy),
                style = Stroke(width = 1.dp.toPx())
            )

            // Four subtle viewfinder corner brackets
            val inset = 10.dp.toPx()
            val leg = 10.dp.toPx()
            val bw = 1.25.dp.toPx()
            // Top-left
            drawLine(bracketColor, Offset(inset, inset), Offset(inset + leg, inset), bw, StrokeCap.Round)
            drawLine(bracketColor, Offset(inset, inset), Offset(inset, inset + leg), bw, StrokeCap.Round)
            // Top-right
            drawLine(bracketColor, Offset(size.width - inset, inset), Offset(size.width - inset - leg, inset), bw, StrokeCap.Round)
            drawLine(bracketColor, Offset(size.width - inset, inset), Offset(size.width - inset, inset + leg), bw, StrokeCap.Round)
            // Bottom-left
            drawLine(bracketColor, Offset(inset, size.height - inset), Offset(inset + leg, size.height - inset), bw, StrokeCap.Round)
            drawLine(bracketColor, Offset(inset, size.height - inset), Offset(inset, size.height - inset - leg), bw, StrokeCap.Round)
            // Bottom-right
            drawLine(bracketColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset - leg, size.height - inset), bw, StrokeCap.Round)
            drawLine(bracketColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset, size.height - inset - leg), bw, StrokeCap.Round)

            // Subtle origin marker when crosshair is offset from center
            if (norm.offsetXDp != 0f || norm.offsetYDp != 0f) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.25f),
                    radius = 2.dp.toPx(),
                    center = Offset(cx, cy)
                )
            }
        }

        // Layer 2: Live crosshair with clean layer-level opacity (prevents dark outline bleeding through neon core)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = animOpacity }
        ) {
            val marginPx = 10.dp.toPx()
            val maxShiftX = (size.width * 0.5f - marginPx).coerceAtLeast(0f)
            val maxShiftY = (size.height * 0.5f - marginPx).coerceAtLeast(0f)
            val shiftX = (liveConfig.offsetXDp * density).coerceIn(-maxShiftX, maxShiftX)
            val shiftY = (liveConfig.offsetYDp * density).coerceIn(-maxShiftY, maxShiftY)

            drawCrosshair(
                center = Offset(size.width * 0.5f + shiftX, size.height * 0.5f + shiftY),
                config = liveConfig
            )
        }

        // Top-start status pill
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x990D1016))
                .padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (norm.enabled) Color(0xFF00FF88) else Color(0xFF6B7280))
            )
            Text(
                text = if (norm.enabled) "ACTIVE" else "PREVIEW",
                color = if (norm.enabled) Color(0xFFE4E5E9) else Color(0xFF9CA3AF),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
        }

        // Bottom-end compact spec pill
        val offsetSuffix = if (norm.offsetXDp != 0f || norm.offsetYDp != 0f) {
            " · ${formatSignedDp(norm.offsetXDp)},${formatSignedDp(norm.offsetYDp)}"
        } else {
            ""
        }
        Text(
            text = "${norm.style.label} · ${norm.sizeDp.roundToInt()}dp$offsetSuffix",
            color = Color(0xFFC4C6CE),
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x990D1016))
                .padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

private fun formatSignedDp(value: Float): String {
    val rounded = value.roundToInt()
    return if (rounded > 0) "+$rounded" else "$rounded"
}
