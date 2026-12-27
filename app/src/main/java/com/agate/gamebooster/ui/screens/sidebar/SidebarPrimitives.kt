package com.agate.gamebooster.ui.screens.sidebar

import com.agate.gamebooster.nativecore.RustCore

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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.ui.theme.AppIcons
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.roundToInt

internal val CompactTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)

@Composable
internal fun SidebarPanelContainer(
    useContainer: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    if (useContainer) {
        val colorScheme = MaterialTheme.colorScheme
        Surface(
            modifier = modifier,
            shape = RoundedCornerShape(24.dp),
            color = colorScheme.surfaceContainer.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
            tonalElevation = 3.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content
            )
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

@Composable
internal fun SidebarSubPanelHeader(
    backLabel: String,
    title: String,
    onBack: () -> Unit,
    trailingText: String? = null,
    trailingColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    trailingContent: (@Composable () -> Unit)? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val onBackClick = remember(onBack) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onBack()
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = 32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colorScheme.surfaceContainerHigh)
                .border(0.6.dp, colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onBackClick)
                .padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
        ) {
            Icon(
                imageVector = AppIcons.ChevronLeft,
                contentDescription = null,
                tint = colorScheme.primary,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = backLabel,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = colorScheme.primary,
                style = CompactTextStyle
            )
        }
        Text(
            text = title,
            color = colorScheme.onSurface,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = CompactTextStyle
        )
        if (trailingContent != null) {
            trailingContent()
        } else if (trailingText != null) {
            Text(
                text = trailingText,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = trailingColor,
                style = CompactTextStyle
            )
        } else {
            Spacer(modifier = Modifier.width(34.dp))
        }
    }
}

@Composable
internal fun SidebarNavActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    onBodyClick: () -> Unit,
    trailing: @Composable RowScope.() -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val shape = RoundedCornerShape(15.dp)
    val onClick = remember(onBodyClick) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onBodyClick()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(
                if (active) colorScheme.secondaryContainer
                else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
            )
            .border(
                width = if (active) 1.dp else 0.6.dp,
                color = if (active) colorScheme.primary else colorScheme.outlineVariant,
                shape = shape
            )
            .padding(start = 11.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (active) colorScheme.onSecondaryContainer else colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (active) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                    style = CompactTextStyle
                )
                Text(
                    text = subtitle,
                    fontSize = 9.2.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (active) colorScheme.onSecondaryContainer.copy(alpha = 0.82f)
                    else colorScheme.onSurfaceVariant,
                    style = CompactTextStyle
                )
            }
        }
        Spacer(modifier = Modifier.width(6.dp))
        trailing()
    }
}

@Composable
internal fun TelemetryBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    val shape = remember { RoundedCornerShape(5.dp) }
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.18f), shape)
            .border(0.6.dp, color.copy(alpha = 0.6f), shape)
            .padding(horizontal = 5.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = CompactTextStyle
        )
    }
}

@Composable
internal fun MiniStatCell(
    label: String,
    value: String,
    sub: String,
    subColor: Color
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            fontSize = 9.sp,
            color = colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            style = CompactTextStyle
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                style = CompactTextStyle
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = sub,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                color = subColor,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                style = CompactTextStyle
            )
        }
    }
}

@Composable
internal fun SidebarSectionLabel(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        style = CompactTextStyle
    )
}

@Composable
internal fun SidebarSelectableChip(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectableMode: Boolean = true,
    isToggle: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val hapticClick = remember(onClick) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        }
    }
    val interactionModifier = when {
        isToggle -> Modifier.toggleable(value = selected, role = Role.Switch, onValueChange = { hapticClick() })
        selectableMode -> Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = hapticClick)
        else -> Modifier.clickable(role = Role.Button, onClick = hapticClick)
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .then(interactionModifier)
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    if (selected) colorScheme.secondaryContainer
                    else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
                )
                .border(
                    width = if (selected) 1.dp else 0.5.dp,
                    color = if (selected) colorScheme.primary else colorScheme.outlineVariant,
                    shape = CircleShape
                )
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = title,
                fontSize = 10.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
        }
    }
}

@Composable
internal fun SidebarLockCard(
    icon: ImageVector,
    label: String,
    sublabel: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(15.dp),
    enabled: Boolean = true
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val effectiveActive = active && enabled
    val hapticClick = remember(onClick) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        }
    }

    Row(
        modifier = modifier
            .height(46.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(
                if (effectiveActive) colorScheme.primaryContainer
                else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
            )
            .border(
                width = if (effectiveActive) 1.dp else 0.6.dp,
                color = if (effectiveActive) colorScheme.primary else colorScheme.outlineVariant,
                shape = shape
            )
            .toggleable(
                value = effectiveActive,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { hapticClick() }
            )
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = when {
                !enabled -> colorScheme.onSurfaceVariant
                effectiveActive -> colorScheme.onPrimaryContainer
                else -> colorScheme.primary
            },
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (effectiveActive) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
            Text(
                text = sublabel,
                fontSize = 9.5.sp,
                color = if (effectiveActive) colorScheme.onPrimaryContainer.copy(alpha = 0.82f)
                else colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
        }
    }
}

@Composable
internal fun SidebarCompactToolTile(
    icon: ImageVector,
    label: String,
    sublabel: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(14.dp),
    isToggle: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val hapticClick = remember(onClick) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        }
    }
    val interactionModifier = if (isToggle) {
        Modifier.toggleable(value = active, role = Role.Switch, onValueChange = { hapticClick() })
    } else {
        Modifier.clickable(role = Role.Button, onClick = hapticClick)
    }

    Column(
        modifier = modifier
            .height(50.dp)
            .clip(shape)
            .background(
                if (active) colorScheme.secondaryContainer
                else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
            )
            .border(
                width = if (active) 1.dp else 0.6.dp,
                color = if (active) colorScheme.primary else colorScheme.outlineVariant,
                shape = shape
            )
            .then(interactionModifier)
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) colorScheme.onSecondaryContainer else colorScheme.primary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) colorScheme.onSecondaryContainer else colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = CompactTextStyle
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = sublabel,
            fontSize = 9.sp,
            color = if (active) colorScheme.onSecondaryContainer.copy(alpha = 0.82f)
            else colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = CompactTextStyle
        )
    }
}

internal const val SATURATION_MIN = 1.0f
internal const val SATURATION_MAX = 2.0f
internal const val SATURATION_STEP = 0.05f
internal val SATURATION_RANGE = SATURATION_MIN..SATURATION_MAX

internal fun snapSaturationLevel(raw: Float): Float {
    if (!raw.isFinite()) return SATURATION_MIN
    val clamped = raw.coerceIn(SATURATION_MIN, SATURATION_MAX)
    val steps = ((clamped - SATURATION_MIN) / SATURATION_STEP).roundToInt().coerceIn(0, 20)
    return (SATURATION_MIN + steps * SATURATION_STEP).coerceIn(SATURATION_MIN, SATURATION_MAX)
}

internal fun formatSaturationLabel(level: Float): String =
    String.format(Locale.US, "%.2fx", snapSaturationLevel(level))

internal fun computeSliderValue(
    posX: Float,
    widthPx: Float,
    range: ClosedFloatingPointRange<Float>
): Float {
    if (RustCore.isLoaded) {
        return RustCore.nativeUiComputeSliderValue(posX, widthPx, range.start, range.endInclusive)
    }
    val span = (range.endInclusive - range.start).coerceAtLeast(0.001f)
    if (!posX.isFinite() || !widthPx.isFinite() || widthPx <= 0f) {
        return range.start
    }
    val fraction = (posX / widthPx).coerceIn(0f, 1f)
    return (range.start + fraction * span).coerceIn(range.start, range.endInclusive)
}

@Composable
internal fun SidebarSliderRow(
    label: String,
    valueFlow: StateFlow<Float>,
    valueRange: ClosedFloatingPointRange<Float>,
    iconProvider: (Float) -> ImageVector,
    onValueChange: (Float) -> Unit
) {
    val value by valueFlow.collectAsState()
    val icon = iconProvider(value)
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val safeValue = if (value.isFinite()) value else valueRange.start
    val clamped = safeValue.coerceIn(valueRange.start, valueRange.endInclusive)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
    val fraction = ((clamped - valueRange.start) / span).coerceIn(0f, 1f)
    val percent = (clamped * 100f).roundToInt().coerceIn(0, 100)
    val currentOnChange by rememberUpdatedState(onValueChange)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(30.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = "$percent%"
                progressBarRangeInfo = ProgressBarRangeInfo(current = clamped, range = valueRange)
                setProgress { target ->
                    if (!target.isFinite()) return@setProgress false
                    currentOnChange(target.coerceIn(valueRange.start, valueRange.endInclusive))
                    true
                }
            },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(8.dp))
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .height(30.dp)
                .pointerInput(valueRange) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        currentOnChange(computeSliderValue(down.position.x, widthPx, valueRange))

                        horizontalDrag(down.id) { change ->
                            change.consume()
                            currentOnChange(computeSliderValue(change.position.x, widthPx, valueRange))
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            val thumbSize = 12.dp
            val thumbSizePx = with(density) { thumbSize.toPx() }
            val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(thumbSizePx)
            val thumbOffsetDp = with(density) { ((maxWidthPx - thumbSizePx) * fraction).toDp() }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(colorScheme.surfaceContainerHighest)
            )
            Box(
                modifier = Modifier
                    .width(thumbOffsetDp + (thumbSize / 2))
                    .height(4.dp)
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
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = String.format(Locale.US, "%d%%", percent),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.width(32.dp),
            textAlign = TextAlign.End,
            style = CompactTextStyle
        )
    }
}
