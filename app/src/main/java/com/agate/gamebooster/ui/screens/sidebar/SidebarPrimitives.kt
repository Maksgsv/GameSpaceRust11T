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
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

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
                verticalArrangement = Arrangement.spacedBy(9.dp),
                content = content
            )
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            content = content
        )
    }
}

@Composable
internal fun TelemetryBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.18f), RoundedCornerShape(5.dp))
            .border(0.6.dp, color.copy(alpha = 0.6f), RoundedCornerShape(5.dp))
            .padding(horizontal = 5.dp, vertical = 1.5.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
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
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            fontSize = 8.5.sp,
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
                style = CompactTextStyle
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = sub,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                color = subColor,
                fontFamily = FontFamily.Monospace,
                style = CompactTextStyle
            )
        }
    }
}

@Composable
internal fun SidebarSectionLabel(text: String) {
    val colorScheme = MaterialTheme.colorScheme
    Text(
        text = text,
        color = colorScheme.onSurfaceVariant,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        style = CompactTextStyle
    )
}

@Composable
internal fun SidebarSelectableChip(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val pillShape = CircleShape
    Box(
        modifier = modifier
            .height(24.dp)
            .clip(pillShape)
            .background(if (selected) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f))
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) colorScheme.primary else colorScheme.outlineVariant,
                shape = pillShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            fontSize = 10.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurface,
            maxLines = 1,
            style = CompactTextStyle
        )
    }
}

@Composable
internal fun SidebarLockCard(
    icon: ImageVector,
    label: String,
    sublabel: String,
    active: Boolean,
    shape: RoundedCornerShape = RoundedCornerShape(15.dp),
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .height(46.dp)
            .clip(shape)
            .background(if (active) colorScheme.primaryContainer else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f))
            .border(
                width = if (active) 1.dp else 0.6.dp,
                color = if (active) colorScheme.primary else colorScheme.outlineVariant,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) colorScheme.onPrimaryContainer else colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (active) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
            Text(
                text = sublabel,
                fontSize = 9.sp,
                color = if (active) colorScheme.onPrimaryContainer.copy(alpha = 0.82f) else colorScheme.onSurfaceVariant,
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
    shape: RoundedCornerShape = RoundedCornerShape(14.dp),
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .height(50.dp)
            .clip(shape)
            .background(if (active) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f))
            .border(
                width = if (active) 1.dp else 0.6.dp,
                color = if (active) colorScheme.primary else colorScheme.outlineVariant,
                shape = shape
            )
            .clickable(onClick = onClick)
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
            fontSize = 8.5.sp,
            color = if (active) colorScheme.onSecondaryContainer.copy(alpha = 0.82f) else colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = CompactTextStyle
        )
    }
}

internal fun computeSliderValue(
    posX: Float,
    widthPx: Float,
    range: ClosedFloatingPointRange<Float>
): Float {
    val span = (range.endInclusive - range.start).coerceAtLeast(0.001f)
    if (!posX.isFinite() || !widthPx.isFinite() || widthPx <= 0f) {
        return range.start
    }
    val fraction = (posX / widthPx).coerceIn(0f, 1f)
    return (range.start + fraction * span).coerceIn(range.start, range.endInclusive)
}

@Composable
internal fun SidebarSliderRow(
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
    val currentOnChange by rememberUpdatedState(onValueChange)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(15.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .height(15.dp)
                .pointerInput(valueRange) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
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
                    .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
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
            text = String.format(Locale.US, "%d%%", (clamped * 100f).toInt().coerceIn(0, 100)),
            fontSize = 9.5.sp,
            fontFamily = FontFamily.Monospace,
            color = colorScheme.onSurfaceVariant,
            modifier = Modifier.width(30.dp),
            textAlign = TextAlign.End,
            style = CompactTextStyle
        )
    }
}
