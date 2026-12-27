package com.agate.gamebooster.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.nativecore.RustCore
import com.agate.gamebooster.ui.theme.AppIcons
import java.util.Locale
import kotlin.math.roundToInt

private data class TouchSliderSpec(
    val label: String,
    val value: Int,
    val range: IntRange,
    val valueText: String,
    val applyValue: (TouchProfile, Int) -> TouchProfile
)

@Composable
fun TouchTuningControls(
    profile: TouchProfile,
    compact: Boolean = false,
    collapseWhenLocked: Boolean = true,
    onProfileChange: (TouchProfile) -> Unit,
    onTuningCommitted: ((TouchProfile) -> Unit)? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val currentProfile by rememberUpdatedState(profile)
    val effectiveProfile = profile.effective()
    val isCustom = profile.isCustom

    val specs = remember(effectiveProfile) {
        listOf(
            TouchSliderSpec(
                label = "Tap Sensitivity",
                value = effectiveProfile.tapSensitivity,
                range = TouchProfile.MIN_TOUCH_LEVEL..TouchProfile.MAX_TOUCH_LEVEL,
                valueText = String.format(Locale.US, "%d", effectiveProfile.tapSensitivity),
                applyValue = { p, v -> p.selectCustom().copy(tapSensitivity = v) }
            ),
            TouchSliderSpec(
                label = "Follow Response",
                value = effectiveProfile.followPerformance,
                range = TouchProfile.MIN_TOUCH_LEVEL..TouchProfile.MAX_TOUCH_LEVEL,
                valueText = String.format(Locale.US, "%d", effectiveProfile.followPerformance),
                applyValue = { p, v -> p.selectCustom().copy(followPerformance = v) }
            ),
            TouchSliderSpec(
                label = "Aim Sensitivity",
                value = effectiveProfile.aimSensitivity,
                range = TouchProfile.MIN_TOUCH_LEVEL..TouchProfile.MAX_TOUCH_LEVEL,
                valueText = String.format(Locale.US, "%d", effectiveProfile.aimSensitivity),
                applyValue = { p, v -> p.selectCustom().copy(aimSensitivity = v) }
            ),
            TouchSliderSpec(
                label = "Tap Stability",
                value = effectiveProfile.tapStability,
                range = TouchProfile.MIN_TOUCH_LEVEL..TouchProfile.MAX_TOUCH_LEVEL,
                valueText = String.format(Locale.US, "%d", effectiveProfile.tapStability),
                applyValue = { p, v -> p.selectCustom().copy(tapStability = v) }
            ),
            TouchSliderSpec(
                label = "Edge Filter",
                value = effectiveProfile.edgeFilter,
                range = TouchProfile.MIN_EDGE_FILTER..TouchProfile.MAX_EDGE_FILTER,
                valueText = if (effectiveProfile.edgeFilter == 0) {
                    "0 (Off)"
                } else {
                    String.format(Locale.US, "%d", effectiveProfile.edgeFilter)
                },
                applyValue = { p, v -> p.selectCustom().copy(edgeFilter = v) }
            )
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TouchModePill(
                title = "Default Lock",
                icon = AppIcons.Lock,
                selected = !isCustom,
                compact = compact,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (!currentProfile.isCustom) return@TouchModePill
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val lockedProf = currentProfile.selectDefaultLock()
                    onProfileChange(lockedProf)
                    onTuningCommitted?.invoke(lockedProf)
                }
            )
            TouchModePill(
                title = "Custom",
                icon = AppIcons.Tune,
                selected = isCustom,
                compact = compact,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (currentProfile.isCustom) return@TouchModePill
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    val customProf = currentProfile.selectCustom()
                    onProfileChange(customProf)
                    onTuningCommitted?.invoke(customProf)
                }
            )
        }

        AnimatedVisibility(
            visible = !isCustom && collapseWhenLocked,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                shape = if (compact) MaterialTheme.shapes.medium else MaterialTheme.shapes.large,
                color = if (compact) colorScheme.surfaceContainerLowest.copy(alpha = 0.72f) else colorScheme.surfaceContainer,
                border = BorderStroke(0.6.dp, colorScheme.outlineVariant),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (compact) 8.dp else 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Lock,
                            contentDescription = null,
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(if (compact) 11.dp else 13.dp)
                        )
                        Text(
                            text = "Locked · Default (3/3/3/3 · Edge 0)",
                            fontSize = if (compact) 10.sp else 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Tap Custom to tune",
                        fontSize = if (compact) 9.5.sp else 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = isCustom || !collapseWhenLocked,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Surface(
                shape = if (compact) MaterialTheme.shapes.medium else MaterialTheme.shapes.large,
                color = if (compact) colorScheme.surfaceContainerLowest.copy(alpha = 0.72f) else colorScheme.surfaceContainer,
                border = BorderStroke(
                    width = if (isCustom) 1.dp else 0.6.dp,
                    color = if (isCustom) colorScheme.primary.copy(alpha = 0.55f) else colorScheme.outlineVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 6.dp else 10.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (isCustom) "Custom Sliders Active" else "Locked · Default (3 / Edge 0)",
                            fontSize = if (compact) 9.5.sp else 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isCustom) colorScheme.primary else colorScheme.onSurfaceVariant
                        )
                        if (!isCustom) {
                            Icon(
                                imageVector = AppIcons.Lock,
                                contentDescription = "Locked",
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(if (compact) 11.dp else 13.dp)
                            )
                        }
                    }

                    specs.forEach { spec ->
                        SteppedTouchSliderRow(
                            label = spec.label,
                            value = spec.value,
                            range = spec.range,
                            valueText = spec.valueText,
                            enabled = isCustom,
                            compact = compact,
                            onValueChange = { next ->
                                val updated = spec.applyValue(currentProfile, next)
                                onProfileChange(updated)
                            },
                            onChangeFinished = { finalVal ->
                                val committed = spec.applyValue(currentProfile, finalVal)
                                onTuningCommitted?.invoke(committed)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TouchModePill(
    title: String,
    icon: ImageVector,
    selected: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val radius = if (compact) 11.dp else 12.dp
    val shape = RoundedCornerShape(radius)
    Box(
        modifier = modifier
            .height(if (compact) 36.dp else 44.dp)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick
            )
            .padding(vertical = if (compact) 3.dp else 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 30.dp else 36.dp)
                .clip(shape)
                .background(if (selected) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh)
                .border(
                    width = if (selected) 1.dp else 0.6.dp,
                    color = if (selected) colorScheme.primary else colorScheme.outlineVariant,
                    shape = shape
                )
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant,
                modifier = Modifier.size(if (compact) 12.dp else 14.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = title,
                fontSize = if (compact) 10.sp else 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SteppedTouchSliderRow(
    label: String,
    value: Int,
    range: IntRange,
    valueText: String,
    enabled: Boolean,
    compact: Boolean,
    onValueChange: (Int) -> Unit,
    onChangeFinished: (Int) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    val clamped = value.coerceIn(range.first, range.last)
    val stepSpan = (range.last - range.first).coerceAtLeast(1)
    val fraction = ((clamped - range.first).toFloat() / stepSpan.toFloat()).coerceIn(0f, 1f)

    val currentClamped by rememberUpdatedState(clamped)
    val currentOnChange by rememberUpdatedState(onValueChange)
    val currentOnFinish by rememberUpdatedState(onChangeFinished)
    var isDragging by remember { mutableStateOf(false) }
    var lastDraft by remember { mutableIntStateOf(clamped) }
    LaunchedEffect(enabled) {
        if (!enabled) {
            isDragging = false
        }
    }
    LaunchedEffect(clamped, isDragging) {
        if (!isDragging) {
            lastDraft = clamped
        }
    }

    val stepsCount = (range.last - range.first - 1).coerceAtLeast(0)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.62f),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = if (compact) 10.sp else 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) colorScheme.onSurface else colorScheme.onSurfaceVariant
            )
            Text(
                text = valueText,
                fontSize = if (compact) 10.sp else 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = if (enabled) colorScheme.primary else colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (compact) 30.dp else 36.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = label
                    stateDescription = valueText
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = clamped.toFloat(),
                        range = range.first.toFloat()..range.last.toFloat(),
                        steps = stepsCount
                    )
                    if (!enabled) {
                        disabled()
                    }
                    setProgress { targetValue ->
                        if (!enabled || !targetValue.isFinite()) return@setProgress false
                        val snapped = targetValue.roundToInt().coerceIn(range.first, range.last)
                        if (snapped == currentClamped) return@setProgress false
                        lastDraft = snapped
                        currentOnChange(snapped)
                        currentOnFinish(snapped)
                        true
                    }
                }
                .pointerInput(enabled, range) {
                    if (!enabled) return@pointerInput
                    detectTapGestures { offset ->
                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        val tapSnap = snapToRange(offset.x / widthPx, range)
                        if (tapSnap != currentClamped) {
                            lastDraft = tapSnap
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnChange(tapSnap)
                            currentOnFinish(tapSnap)
                        }
                    }
                }
                .pointerInput(enabled, range) {
                    if (!enabled) return@pointerInput
                    var dragX = 0f
                    var preDragValue = currentClamped
                    try {
                        detectHorizontalDragGestures(
                            onDragStart = { startOffset ->
                                isDragging = true
                                preDragValue = currentClamped
                                val widthPx = size.width.toFloat().coerceAtLeast(1f)
                                dragX = if (startOffset.x.isFinite()) startOffset.x.coerceIn(0f, widthPx) else 0f
                                val startSnap = snapToRange(dragX / widthPx, range)
                                lastDraft = startSnap
                                if (startSnap != preDragValue) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnChange(startSnap)
                                }
                            },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                val widthPx = size.width.toFloat().coerceAtLeast(1f)
                                if (dragAmount.isFinite()) {
                                    dragX = (dragX + dragAmount).coerceIn(0f, widthPx)
                                }
                                val dragSnap = snapToRange(dragX / widthPx, range)
                                if (dragSnap != lastDraft) {
                                    lastDraft = dragSnap
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnChange(dragSnap)
                                }
                            },
                            onDragEnd = {
                                isDragging = false
                                currentOnFinish(lastDraft)
                            },
                            onDragCancel = {
                                isDragging = false
                                if (lastDraft != preDragValue) {
                                    lastDraft = preDragValue
                                    currentOnChange(preDragValue)
                                }
                            }
                        )
                    } finally {
                        isDragging = false
                    }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            val thumbSize = if (compact) 11.dp else 14.dp
            val dotSize = if (compact) 3.dp else 4.dp
            val trackHeight = if (compact) 4.dp else 5.dp
            val thumbSizePx = with(density) { thumbSize.toPx() }
            val dotHalfPx = with(density) { (dotSize / 2).toPx() }
            val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(thumbSizePx)
            val usablePx = (maxWidthPx - thumbSizePx).coerceAtLeast(0f)
            val thumbOffsetDp = with(density) { (usablePx * fraction).toDp() }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .clip(CircleShape)
                    .background(colorScheme.surfaceContainerHighest)
            )

            Box(
                modifier = Modifier
                    .width(thumbOffsetDp + (thumbSize / 2))
                    .height(trackHeight)
                    .clip(CircleShape)
                    .background(if (enabled) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
            )

            for (step in range.first..range.last) {
                val stepFrac = ((step - range.first).toFloat() / stepSpan.toFloat()).coerceIn(0f, 1f)
                val dotOffsetDp = with(density) { ((usablePx * stepFrac) + (thumbSizePx / 2f) - dotHalfPx).toDp() }
                Box(
                    modifier = Modifier
                        .offset(x = dotOffsetDp)
                        .size(dotSize)
                        .clip(CircleShape)
                        .background(
                            if (step <= clamped) {
                                colorScheme.onPrimary.copy(alpha = 0.55f)
                            } else {
                                colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                            }
                        )
                )
            }

            Box(
                modifier = Modifier
                    .offset(x = thumbOffsetDp)
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(if (enabled) colorScheme.primary else colorScheme.onSurfaceVariant)
                    .border(
                        width = 1.dp,
                        color = if (enabled) colorScheme.onPrimary.copy(alpha = 0.35f) else colorScheme.outlineVariant,
                        shape = CircleShape
                    )
            )
        }
    }
}

internal fun snapToRange(rawFraction: Float, range: IntRange): Int {
    if (RustCore.isLoaded) {
        return RustCore.nativeUiSnapToRange(rawFraction, range.first, range.last)
    }
    if (!rawFraction.isFinite()) return range.first
    val ratio = rawFraction.coerceIn(0f, 1f)
    val span = (range.last - range.first).coerceAtLeast(0)
    return (range.first + (ratio * span).roundToInt()).coerceIn(range.first, range.last)
}
