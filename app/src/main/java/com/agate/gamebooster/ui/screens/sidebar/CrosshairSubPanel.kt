package com.agate.gamebooster.ui.screens.sidebar

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.crosshair.CrosshairPreviewBox
import com.agate.gamebooster.crosshair.CrosshairStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val CROSSHAIR_STYLE_ROW_TOP = listOf(CrosshairStyle.DOT, CrosshairStyle.PLUS)
private val CROSSHAIR_STYLE_ROW_BOTTOM = listOf(CrosshairStyle.CIRCLE_CROSS, CrosshairStyle.T_CROSS)

@Composable
internal fun CrosshairSubPanel(
    config: CrosshairConfig,
    onBack: () -> Unit,
    onUpdateConfig: (CrosshairConfig) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val normalized = remember(config) { config.normalized() }
    val currentConfig by rememberUpdatedState(normalized)

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SidebarSubPanelHeader(
            backLabel = "Back",
            title = "Crosshair",
            onBack = onBack,
            trailingText = if (normalized.enabled) "ON" else "OFF",
            trailingColor = if (normalized.enabled) colorScheme.primary else colorScheme.onSurfaceVariant
        )

        CrosshairPreviewBox(
            config = normalized,
            modifier = Modifier
                .fillMaxWidth()
                .height(108.dp)
        )

        val toggleCrosshair = remember(onUpdateConfig) {
            { onUpdateConfig(currentConfig.copy(enabled = !currentConfig.enabled)) }
        }
        SidebarSelectableChip(
            title = if (normalized.enabled) "Crosshair: ON" else "Crosshair: OFF",
            selected = normalized.enabled,
            isToggle = true,
            modifier = Modifier.fillMaxWidth(),
            onClick = toggleCrosshair
        )

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            SidebarSectionLabel("Style")
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                listOf(CROSSHAIR_STYLE_ROW_TOP, CROSSHAIR_STYLE_ROW_BOTTOM).forEach { rowStyles ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        rowStyles.forEach { style ->
                            val onSelect = remember(onUpdateConfig, style) {
                                { onUpdateConfig(currentConfig.copy(style = style)) }
                            }
                            SidebarSelectableChip(
                                title = style.label,
                                selected = normalized.style == style,
                                modifier = Modifier.weight(1f),
                                onClick = onSelect
                            )
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SidebarSectionLabel("Color")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CrosshairConfig.COLOR_PRESETS.forEach { (name, argb) ->
                    val selected = normalized.colorArgb == argb
                    val swatchColor = Color(argb)
                    val checkTint = if (swatchColor.luminance() > 0.5f) Color.Black else Color.White
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) colorScheme.onSurface else colorScheme.outlineVariant,
                                shape = CircleShape
                            )
                            .semantics { contentDescription = "Crosshair color $name" }
                            .clickable(role = Role.RadioButton) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onUpdateConfig(currentConfig.copy(colorArgb = argb))
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = checkTint,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }

        Surface(
            shape = MaterialTheme.shapes.large,
            color = colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
            border = BorderStroke(0.6.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                CompactStepSlider(
                    label = "Size",
                    value = normalized.sizeDp,
                    range = CrosshairConfig.MIN_SIZE_DP..CrosshairConfig.MAX_SIZE_DP,
                    step = 1f,
                    valueLabel = String.format(Locale.US, "%ddp", normalized.sizeDp.roundToInt()),
                    onValueChange = { onUpdateConfig(currentConfig.copy(sizeDp = it)) }
                )
                CompactStepSlider(
                    label = "Thickness",
                    value = normalized.thicknessDp,
                    range = CrosshairConfig.MIN_THICKNESS_DP..CrosshairConfig.MAX_THICKNESS_DP,
                    step = 0.5f,
                    valueLabel = String.format(Locale.US, "%.1fdp", normalized.thicknessDp),
                    onValueChange = { onUpdateConfig(currentConfig.copy(thicknessDp = it)) }
                )
                CompactStepSlider(
                    label = "Opacity",
                    value = normalized.opacity,
                    range = CrosshairConfig.MIN_OPACITY..CrosshairConfig.MAX_OPACITY,
                    step = 0.05f,
                    valueLabel = String.format(Locale.US, "%d%%", (normalized.opacity * 100f).roundToInt()),
                    onValueChange = { onUpdateConfig(currentConfig.copy(opacity = it)) }
                )
                val isOffset = abs(normalized.offsetXDp) > 0.25f || abs(normalized.offsetYDp) > 0.25f
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SidebarSectionLabel("Position Offset")
                    if (isOffset) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colorScheme.surfaceContainerHigh)
                                .border(0.6.dp, colorScheme.outlineVariant, CircleShape)
                                .clickable(role = Role.Button) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onUpdateConfig(currentConfig.centered())
                                }
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Center",
                                fontSize = 8.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = colorScheme.primary,
                                style = CompactTextStyle
                            )
                        }
                    }
                }
                CompactStepSlider(
                    label = "Offset X",
                    value = normalized.offsetXDp,
                    range = CrosshairConfig.MIN_OFFSET_DP..CrosshairConfig.MAX_OFFSET_DP,
                    step = 1f,
                    valueLabel = String.format(Locale.US, "%+ddp", normalized.offsetXDp.roundToInt()),
                    onValueChange = { onUpdateConfig(currentConfig.copy(offsetXDp = it)) }
                )
                CompactStepSlider(
                    label = "Offset Y",
                    value = normalized.offsetYDp,
                    range = CrosshairConfig.MIN_OFFSET_DP..CrosshairConfig.MAX_OFFSET_DP,
                    step = 1f,
                    valueLabel = String.format(Locale.US, "%+ddp", normalized.offsetYDp.roundToInt()),
                    onValueChange = { onUpdateConfig(currentConfig.copy(offsetYDp = it)) }
                )
            }
        }
    }
}

@Composable
private fun CompactStepSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    valueLabel: String,
    onValueChange: (Float) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val span = (range.endInclusive - range.start).coerceAtLeast(0.001f)
    val clamped = if (value.isFinite()) value.coerceIn(range.start, range.endInclusive) else range.start
    val fraction = ((clamped - range.start) / span).coerceIn(0f, 1f)
    val currentVal by rememberUpdatedState(clamped)
    val currentOnChange by rememberUpdatedState(onValueChange)

    fun snap(raw: Float): Float {
        if (!raw.isFinite()) return range.start
        val safe = raw.coerceIn(range.start, range.endInclusive)
        if (step <= 0f) return safe
        val idx = ((safe - range.start) / step).roundToInt()
        return (range.start + idx * step).coerceIn(range.start, range.endInclusive)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = valueLabel
                progressBarRangeInfo = ProgressBarRangeInfo(current = clamped, range = range)
                setProgress { target ->
                    if (!target.isFinite()) return@setProgress false
                    currentOnChange(snap(target))
                    true
                }
            },
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 9.5.sp,
                color = colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium,
                style = CompactTextStyle
            )
            Text(
                text = valueLabel,
                fontSize = 9.5.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = colorScheme.primary,
                style = CompactTextStyle.copy(fontFeatureSettings = "tnum")
            )
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .pointerInput(range, step) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        var last = currentVal
                        val first = snap(computeSliderValue(down.position.x, widthPx, range))
                        if (first != last) {
                            last = first
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnChange(first)
                        }
                        horizontalDrag(down.id) { change ->
                            change.consume()
                            val next = snap(computeSliderValue(change.position.x, widthPx, range))
                            if (next != last) {
                                last = next
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnChange(next)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            val thumbSize = 11.dp
            val thumbSizePx = with(density) { thumbSize.toPx() }
            val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(thumbSizePx)
            val thumbOffsetDp = with(density) { ((maxWidthPx - thumbSizePx) * fraction).toDp() }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.5.dp)
                    .clip(CircleShape)
                    .background(colorScheme.surfaceContainerHighest)
            )
            Box(
                modifier = Modifier
                    .width(thumbOffsetDp + (thumbSize / 2))
                    .height(3.5.dp)
                    .clip(CircleShape)
                    .background(colorScheme.primary)
            )
            Box(
                modifier = Modifier
                    .offset(x = thumbOffsetDp)
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(colorScheme.primary)
            )
        }
    }
}
