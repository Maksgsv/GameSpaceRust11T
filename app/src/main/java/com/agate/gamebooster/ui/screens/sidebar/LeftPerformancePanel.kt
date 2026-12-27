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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.model.TelemetryData
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.components.TouchTuningControls
import com.agate.gamebooster.ui.screens.SidebarControlState
import com.agate.gamebooster.ui.theme.AppIcons
import com.agate.gamebooster.ui.theme.M3StatusAmber
import com.agate.gamebooster.ui.theme.M3StatusCyan
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

private val SIDEBAR_PERF_MODES = listOf(
    "powersave" to "Eco",
    "balanced" to "Balanced",
    "extreme" to "Extreme"
)
private val SIDEBAR_REFRESH_RATES = listOf(60, 90, 120)
private val LEFT_LOCK_SHAPE = RoundedCornerShape(topStart = 23.dp, bottomStart = 23.dp, topEnd = 15.dp, bottomEnd = 15.dp)
private val RIGHT_LOCK_SHAPE = RoundedCornerShape(topStart = 15.dp, bottomStart = 15.dp, topEnd = 23.dp, bottomEnd = 23.dp)

@Composable
internal fun LeftPerformancePanel(
    telemetryFlow: StateFlow<TelemetryData>,
    gyroHzFlow: StateFlow<Int>,
    state: SidebarControlState,
    showTouchSubPanel: Boolean,
    onShowTouchSubPanelChange: (Boolean) -> Unit,
    onSelectPerfLevel: (String) -> Unit,
    onSelectRefreshRate: (Int) -> Unit,
    onSaturationChange: (Float) -> Unit = {},
    onSaturationCommit: (Float) -> Unit = {},
    onTouchProfileChange: (TouchProfile) -> Unit,
    onTouchProfileCommit: (TouchProfile) -> Unit,
    onToggleGyroLock: (Boolean) -> Unit,
    onToggleBypassCharging: (Boolean) -> Unit,
    onToggleThermalDisabled: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    useContainer: Boolean = true
) {
    val colorScheme = MaterialTheme.colorScheme
    val isEco = state.perfLevel == "powersave"

    SidebarPanelContainer(useContainer = useContainer, modifier = modifier) {
        if (showTouchSubPanel) {
            val closeTouch = remember(onShowTouchSubPanelChange) { { onShowTouchSubPanelChange(false) } }
            TouchTuningSubPanel(
                profile = state.touchProfile,
                onBack = closeTouch,
                onTouchProfileChange = onTouchProfileChange,
                onTouchProfileCommit = onTouchProfileCommit
            )
            return@SidebarPanelContainer
        }

        LiveTelemetryStrip(
            telemetryFlow = telemetryFlow,
            gyroHzFlow = gyroHzFlow,
            isGyroLockActive = state.isGyroLockActive && !isEco,
            isBypassState = state.isBypassCharging && !isEco
        )

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SidebarSectionLabel("Performance Mode")
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SIDEBAR_PERF_MODES.forEach { (id, title) ->
                    val onSelect = remember(onSelectPerfLevel, id) { { onSelectPerfLevel(id) } }
                    SidebarSelectableChip(
                        title = title,
                        selected = state.perfLevel == id,
                        modifier = Modifier.weight(1f),
                        onClick = onSelect
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SidebarSectionLabel("Display Refresh Rate")
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SIDEBAR_REFRESH_RATES.forEach { hz ->
                    val onSelect = remember(onSelectRefreshRate, hz) { { onSelectRefreshRate(hz) } }
                    SidebarSelectableChip(
                        title = String.format(Locale.US, "%d Hz", hz),
                        selected = state.refreshRate == hz,
                        modifier = Modifier.weight(1f),
                        onClick = onSelect
                    )
                }
            }
        }

        SidebarSaturationCard(
            saturation = state.saturationBoost,
            onSaturationChange = onSaturationChange,
            onSaturationCommit = onSaturationCommit
        )

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SidebarSectionLabel("Hardware Locks")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val toggleGyro = remember(onToggleGyroLock, state.isGyroLockActive) {
                    { onToggleGyroLock(!state.isGyroLockActive) }
                }
                val toggleBypass = remember(onToggleBypassCharging, state.isBypassCharging) {
                    { onToggleBypassCharging(!state.isBypassCharging) }
                }
                LiveGyroLockCard(
                    active = state.isGyroLockActive && !isEco,
                    enabled = !isEco,
                    gyroHzFlow = gyroHzFlow,
                    shape = LEFT_LOCK_SHAPE,
                    modifier = Modifier.weight(1f),
                    onClick = toggleGyro
                )
                SidebarLockCard(
                    icon = AppIcons.BatteryChargingFull,
                    label = "Bypass",
                    sublabel = when {
                        isEco -> "Eco off"
                        state.isBypassCharging -> "Active"
                        else -> "Off"
                    },
                    active = state.isBypassCharging && !isEco,
                    enabled = !isEco,
                    shape = RIGHT_LOCK_SHAPE,
                    modifier = Modifier.weight(1f),
                    onClick = toggleBypass
                )
            }
            val toggleThermal = remember(onToggleThermalDisabled, state.isThermalDisabled) {
                { onToggleThermalDisabled(!state.isThermalDisabled) }
            }
            SidebarLockCard(
                icon = AppIcons.Speed,
                label = "Disable Thermal",
                sublabel = when {
                    isEco -> "Eco off"
                    state.isThermalDisabled -> "Disabled (Off)"
                    else -> "Stock (On)"
                },
                active = state.isThermalDisabled && !isEco,
                enabled = !isEco,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
                onClick = toggleThermal
            )
        }

        val touchSummary = remember(state.touchProfile) {
            val eff = state.touchProfile.effective()
            if (state.touchProfile.isCustom) {
                String.format(
                    Locale.US,
                    "Custom · T%d F%d A%d S%d E%d",
                    eff.tapSensitivity,
                    eff.followPerformance,
                    eff.aimSensitivity,
                    eff.tapStability,
                    eff.edgeFilter
                )
            } else {
                "Default (3/3/3/3 · E0)"
            }
        }
        val openTouch = remember(onShowTouchSubPanelChange) { { onShowTouchSubPanelChange(true) } }
        SidebarNavActionRow(
            icon = AppIcons.Tune,
            title = "Touch Tuning",
            subtitle = touchSummary,
            active = state.touchProfile.isCustom,
            onBodyClick = openTouch
        ) {
            val accent = if (state.touchProfile.isCustom) colorScheme.onSecondaryContainer else colorScheme.primary
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Tune",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    style = CompactTextStyle
                )
                Icon(
                    imageVector = AppIcons.ChevronRight,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
private fun SidebarSaturationCard(
    saturation: Float,
    onSaturationChange: (Float) -> Unit,
    onSaturationCommit: (Float) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val snapped = snapSaturationLevel(saturation)
    val isBoosted = snapped > 1.005f
    val fraction = ((snapped - SATURATION_MIN) / (SATURATION_MAX - SATURATION_MIN)).coerceIn(0f, 1f)
    val valueText = formatSaturationLabel(snapped)
    val currentValue by rememberUpdatedState(snapped)
    val currentOnChange by rememberUpdatedState(onSaturationChange)
    val currentOnCommit by rememberUpdatedState(onSaturationCommit)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SidebarSectionLabel("Saturation Boost")
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (isBoosted) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colorScheme.surfaceContainerHigh)
                            .border(0.6.dp, colorScheme.outlineVariant, CircleShape)
                            .clickable(role = Role.Button) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                currentOnChange(SATURATION_MIN)
                                currentOnCommit(SATURATION_MIN)
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "1.0x",
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = colorScheme.primary,
                            style = CompactTextStyle
                        )
                    }
                }
                Text(
                    text = if (isBoosted) valueText else "$valueText Stock",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (isBoosted) colorScheme.primary else colorScheme.onSurfaceVariant,
                    style = CompactTextStyle.copy(fontFeatureSettings = "tnum")
                )
            }
        }

        Surface(
            shape = MaterialTheme.shapes.large,
            color = colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
            border = BorderStroke(
                width = if (isBoosted) 0.85.dp else 0.6.dp,
                color = if (isBoosted) colorScheme.primary.copy(alpha = 0.65f) else colorScheme.outlineVariant.copy(alpha = 0.65f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    contentDescription = "Saturation Boost"
                    stateDescription = valueText
                    progressBarRangeInfo = ProgressBarRangeInfo(current = snapped, range = SATURATION_RANGE, steps = 19)
                    setProgress { target ->
                        if (!target.isFinite()) return@setProgress false
                        val next = snapSaturationLevel(target)
                        currentOnChange(next)
                        currentOnCommit(next)
                        true
                    }
                }
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp)
                    .height(28.dp)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            val widthPx = size.width.toFloat().coerceAtLeast(1f)
                            var lastSnapped = currentValue
                            val first = snapSaturationLevel(computeSliderValue(down.position.x, widthPx, SATURATION_RANGE))
                            var latest = first
                            if (first != lastSnapped) {
                                lastSnapped = first
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            currentOnChange(first)
                            horizontalDrag(down.id) { change ->
                                change.consume()
                                val next = snapSaturationLevel(computeSliderValue(change.position.x, widthPx, SATURATION_RANGE))
                                latest = next
                                if (next != lastSnapped) {
                                    lastSnapped = next
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnChange(next)
                                }
                            }
                            currentOnCommit(latest)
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
        }
    }
}

@Composable
private fun LiveTelemetryStrip(
    telemetryFlow: StateFlow<TelemetryData>,
    gyroHzFlow: StateFlow<Int>,
    isGyroLockActive: Boolean,
    isBypassState: Boolean
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
        border = BorderStroke(0.6.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                LiveFpsMetricRow(telemetryFlow = telemetryFlow, modifier = Modifier.weight(1f))
                LiveTelemetryBadgesRow(
                    telemetryFlow = telemetryFlow,
                    gyroHzFlow = gyroHzFlow,
                    isGyroLockActive = isGyroLockActive,
                    isBypassState = isBypassState
                )
            }
            LiveTelemetryStatsRow(telemetryFlow = telemetryFlow)
        }
    }
}

@Composable
private fun LiveFpsMetricRow(
    telemetryFlow: StateFlow<TelemetryData>,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val telemetry by telemetryFlow.collectAsState()
    val hasLiveFps = telemetry.fps > 0
    Row(verticalAlignment = Alignment.Bottom, modifier = modifier) {
        Text(
            text = if (hasLiveFps) String.format(Locale.US, "%d FPS", telemetry.fps) else "-- FPS",
            color = when {
                !hasLiveFps -> colorScheme.onSurfaceVariant
                telemetry.fps >= 90 -> colorScheme.primary
                telemetry.fps >= 55 -> M3StatusCyan
                telemetry.fps >= 30 -> M3StatusAmber
                else -> colorScheme.error
            },
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = CompactTextStyle
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = if (hasLiveFps) String.format(Locale.US, "%.1fms", telemetry.frameTimeMs) else "-- ms",
            color = colorScheme.onSurfaceVariant,
            fontSize = 9.5.sp,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = CompactTextStyle
        )
    }
}

@Composable
private fun LiveTelemetryBadgesRow(
    telemetryFlow: StateFlow<TelemetryData>,
    gyroHzFlow: StateFlow<Int>,
    isGyroLockActive: Boolean,
    isBypassState: Boolean
) {
    val telemetry by telemetryFlow.collectAsState()
    val showBypass = isBypassState || telemetry.isBypassCharging
    if (!isGyroLockActive && !showBypass) return

    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (isGyroLockActive) {
            LiveGyroTelemetryBadge(gyroHzFlow = gyroHzFlow, color = MaterialTheme.colorScheme.primary)
        }
        if (showBypass) {
            TelemetryBadge(text = "BYPASS", color = M3StatusCyan)
        }
    }
}

@Composable
private fun LiveTelemetryStatsRow(telemetryFlow: StateFlow<TelemetryData>) {
    val colorScheme = MaterialTheme.colorScheme
    val telemetry by telemetryFlow.collectAsState()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        MiniStatCell(
            label = "CPU",
            value = if (telemetry.cpuPrimeMhz > 0) String.format(Locale.US, "%dM", telemetry.cpuPrimeMhz) else "--",
            sub = if (telemetry.cpuTemp > 0f) String.format(Locale.US, "%d°C", telemetry.cpuTemp.toInt()) else "--",
            subColor = when {
                telemetry.cpuTemp <= 0f -> colorScheme.onSurfaceVariant
                telemetry.cpuTemp > 75f -> colorScheme.error
                else -> M3StatusAmber
            }
        )
        MiniStatCell(
            label = "GPU",
            value = if (telemetry.gpuMhz > 0) String.format(Locale.US, "%dM", telemetry.gpuMhz) else "--",
            sub = if (telemetry.gpuMhz > 0 || telemetry.gpuLoadPct > 0) String.format(Locale.US, "%d%%", telemetry.gpuLoadPct) else "--",
            subColor = if (telemetry.gpuMhz > 0 || telemetry.gpuLoadPct > 0) M3StatusCyan else colorScheme.onSurfaceVariant
        )
        MiniStatCell(
            label = "BAT",
            value = if (telemetry.tempBattery > 0f) String.format(Locale.US, "%d°C", telemetry.tempBattery.toInt()) else "--",
            sub = if (telemetry.tempBattery > 0f || telemetry.powerWatt != 0f) String.format(Locale.US, "%.1fW", telemetry.powerWatt) else "--",
            subColor = colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LiveGyroTelemetryBadge(gyroHzFlow: StateFlow<Int>, color: Color) {
    val liveGyroHz by gyroHzFlow.collectAsState()
    TelemetryBadge(text = String.format(Locale.US, "GYRO %dHz", liveGyroHz), color = color)
}

@Composable
private fun LiveGyroLockCard(
    active: Boolean,
    enabled: Boolean,
    gyroHzFlow: StateFlow<Int>,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val gyroHardwareInfo by GyroBoostController.hardwareInfo.collectAsState()
    val label = remember(gyroHardwareInfo.isAvailable, gyroHardwareInfo.maxRateHz) {
        if (gyroHardwareInfo.isAvailable && gyroHardwareInfo.maxRateHz > 0) {
            String.format(Locale.US, "Gyro %dHz", gyroHardwareInfo.maxRateHz)
        } else {
            "Gyro 400Hz"
        }
    }

    if (active && enabled) {
        val liveGyroHz by gyroHzFlow.collectAsState()
        SidebarLockCard(
            icon = AppIcons.ScreenRotation,
            label = label,
            sublabel = String.format(Locale.US, "%d Hz", liveGyroHz),
            active = true,
            enabled = true,
            shape = shape,
            modifier = modifier,
            onClick = onClick
        )
    } else {
        SidebarLockCard(
            icon = AppIcons.ScreenRotation,
            label = label,
            sublabel = if (!enabled) "Eco off" else "Off",
            active = false,
            enabled = enabled,
            shape = shape,
            modifier = modifier,
            onClick = onClick
        )
    }
}

@Composable
private fun TouchTuningSubPanel(
    profile: TouchProfile,
    onBack: () -> Unit,
    onTouchProfileChange: (TouchProfile) -> Unit,
    onTouchProfileCommit: (TouchProfile) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SidebarSubPanelHeader(
            backLabel = "Back",
            title = "Touch Tuning",
            onBack = onBack,
            trailingText = if (profile.isCustom) "CUSTOM" else "LOCKED",
            trailingColor = if (profile.isCustom) colorScheme.primary else colorScheme.onSurfaceVariant
        )
        TouchTuningControls(
            profile = profile,
            compact = true,
            collapseWhenLocked = false,
            onProfileChange = onTouchProfileChange,
            onTuningCommitted = onTouchProfileCommit
        )
    }
}
