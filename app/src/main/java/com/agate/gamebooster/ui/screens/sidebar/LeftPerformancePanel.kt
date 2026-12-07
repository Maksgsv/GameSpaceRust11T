package com.agate.gamebooster.ui.screens.sidebar

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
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

@Composable
internal fun LeftPerformancePanel(
    telemetryFlow: StateFlow<TelemetryData>,
    gyroHzFlow: StateFlow<Int>,
    state: SidebarControlState,
    showTouchSubPanel: Boolean,
    onShowTouchSubPanelChange: (Boolean) -> Unit,
    onSelectPerfLevel: (String) -> Unit,
    onSelectRefreshRate: (Int) -> Unit,
    onTouchProfileChange: (TouchProfile) -> Unit,
    onTouchProfileCommit: (TouchProfile) -> Unit,
    onToggleGyroLock: (Boolean) -> Unit,
    onToggleBypassCharging: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    useContainer: Boolean = true
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val gyroHardwareInfo by GyroBoostController.hardwareInfo.collectAsState()
    val isEco = state.perfLevel == "powersave"
    val gyroLabel = if (gyroHardwareInfo.isAvailable && gyroHardwareInfo.maxRateHz > 0) {
        String.format(Locale.US, "Gyro %dHz", gyroHardwareInfo.maxRateHz)
    } else {
        "Gyro 400Hz"
    }

    SidebarPanelContainer(
        useContainer = useContainer,
        modifier = modifier
    ) {
        if (showTouchSubPanel) {
            TouchTuningSubPanel(
                profile = state.touchProfile,
                onBack = { onShowTouchSubPanelChange(false) },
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
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SIDEBAR_PERF_MODES.forEach { (id, title) ->
                    SidebarSelectableChip(
                        title = title,
                        selected = state.perfLevel == id,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSelectPerfLevel(id)
                        }
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SidebarSectionLabel("Display Refresh Rate")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SIDEBAR_REFRESH_RATES.forEach { hz ->
                    SidebarSelectableChip(
                        title = String.format(Locale.US, "%d Hz", hz),
                        selected = state.refreshRate == hz,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSelectRefreshRate(hz)
                        }
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SidebarSectionLabel("Hardware Locks")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LiveGyroLockCard(
                    label = gyroLabel,
                    active = state.isGyroLockActive && !isEco,
                    enabled = !isEco,
                    gyroHzFlow = gyroHzFlow,
                    shape = RoundedCornerShape(topStart = 23.dp, bottomStart = 23.dp, topEnd = 15.dp, bottomEnd = 15.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleGyroLock(!state.isGyroLockActive)
                    }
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
                    shape = RoundedCornerShape(topStart = 15.dp, bottomStart = 15.dp, topEnd = 23.dp, bottomEnd = 23.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleBypassCharging(!state.isBypassCharging)
                    }
                )
            }
        }

        val effTouch = state.touchProfile.effective()
        val touchSummary = if (state.touchProfile.isCustom) {
            String.format(
                Locale.US,
                "Custom · T%d F%d A%d S%d E%d",
                effTouch.tapSensitivity,
                effTouch.followPerformance,
                effTouch.aimSensitivity,
                effTouch.tapStability,
                effTouch.edgeFilter
            )
        } else {
            "Default (3/3/3/3 · E0)"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(
                    if (state.touchProfile.isCustom) colorScheme.secondaryContainer
                    else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
                )
                .border(
                    width = if (state.touchProfile.isCustom) 1.dp else 0.6.dp,
                    color = if (state.touchProfile.isCustom) colorScheme.primary else colorScheme.outlineVariant,
                    shape = RoundedCornerShape(15.dp)
                )
                .clickable(role = Role.Button) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onShowTouchSubPanelChange(true)
                }
                .padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = AppIcons.Tune,
                contentDescription = null,
                tint = if (state.touchProfile.isCustom) colorScheme.onSecondaryContainer else colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Touch Tuning",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (state.touchProfile.isCustom) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                    style = CompactTextStyle
                )
                Text(
                    text = touchSummary,
                    fontSize = 9.2.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (state.touchProfile.isCustom) {
                        colorScheme.onSecondaryContainer.copy(alpha = 0.82f)
                    } else {
                        colorScheme.onSurfaceVariant
                    },
                    style = CompactTextStyle
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Tune",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (state.touchProfile.isCustom) colorScheme.onSecondaryContainer else colorScheme.primary,
                    style = CompactTextStyle
                )
                Icon(
                    imageVector = AppIcons.ChevronRight,
                    contentDescription = null,
                    tint = if (state.touchProfile.isCustom) colorScheme.onSecondaryContainer else colorScheme.primary,
                    modifier = Modifier.size(14.dp)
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
    val telemetry by telemetryFlow.collectAsState()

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
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier.weight(1f)
                ) {
                    val hasLiveFps = telemetry.fps > 0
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

                if (isGyroLockActive || isBypassState || telemetry.isBypassCharging) {
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        if (isGyroLockActive) {
                            LiveGyroTelemetryBadge(
                                gyroHzFlow = gyroHzFlow,
                                color = colorScheme.primary
                            )
                        }
                        if (isBypassState || telemetry.isBypassCharging) {
                            TelemetryBadge(text = "BYPASS", color = M3StatusCyan)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val cpuFreqText = if (telemetry.cpuPrimeMhz > 0) {
                    String.format(Locale.US, "%dM", telemetry.cpuPrimeMhz)
                } else {
                    "--"
                }
                val cpuTempText = if (telemetry.cpuTemp > 0f) {
                    String.format(Locale.US, "%d°C", telemetry.cpuTemp.toInt())
                } else {
                    "--"
                }
                val gpuFreqText = if (telemetry.gpuMhz > 0) {
                    String.format(Locale.US, "%dM", telemetry.gpuMhz)
                } else {
                    "--"
                }
                val gpuLoadText = if (telemetry.gpuMhz > 0 || telemetry.gpuLoadPct > 0) {
                    String.format(Locale.US, "%d%%", telemetry.gpuLoadPct)
                } else {
                    "--"
                }
                val batTempText = if (telemetry.tempBattery > 0f) {
                    String.format(Locale.US, "%d°C", telemetry.tempBattery.toInt())
                } else {
                    "--"
                }
                val batPowerText = if (telemetry.tempBattery > 0f || telemetry.powerWatt != 0f) {
                    String.format(Locale.US, "%.1fW", telemetry.powerWatt)
                } else {
                    "--"
                }
                MiniStatCell(
                    label = "CPU",
                    value = cpuFreqText,
                    sub = cpuTempText,
                    subColor = when {
                        telemetry.cpuTemp <= 0f -> colorScheme.onSurfaceVariant
                        telemetry.cpuTemp > 75f -> colorScheme.error
                        else -> M3StatusAmber
                    }
                )
                MiniStatCell(
                    label = "GPU",
                    value = gpuFreqText,
                    sub = gpuLoadText,
                    subColor = if (telemetry.gpuMhz > 0 || telemetry.gpuLoadPct > 0) M3StatusCyan else colorScheme.onSurfaceVariant
                )
                MiniStatCell(
                    label = "BAT",
                    value = batTempText,
                    sub = batPowerText,
                    subColor = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun LiveGyroTelemetryBadge(
    gyroHzFlow: StateFlow<Int>,
    color: Color
) {
    val liveGyroHz by gyroHzFlow.collectAsState()
    TelemetryBadge(
        text = String.format(Locale.US, "GYRO %dHz", liveGyroHz),
        color = color
    )
}

@Composable
private fun LiveGyroLockCard(
    label: String,
    active: Boolean,
    enabled: Boolean,
    gyroHzFlow: StateFlow<Int>,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    if (active && enabled) {
        ActiveGyroLockCard(
            label = label,
            gyroHzFlow = gyroHzFlow,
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
private fun ActiveGyroLockCard(
    label: String,
    gyroHzFlow: StateFlow<Int>,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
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
}

@Composable
private fun TouchTuningSubPanel(
    profile: TouchProfile,
    onBack: () -> Unit,
    onTouchProfileChange: (TouchProfile) -> Unit,
    onTouchProfileCommit: (TouchProfile) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    .clickable(role = Role.Button) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onBack()
                    }
                    .padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
            ) {
                Icon(
                    imageVector = AppIcons.ChevronLeft,
                    contentDescription = null,
                    tint = colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Back",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.primary,
                    style = CompactTextStyle
                )
            }
            Text(
                text = "Touch Tuning",
                color = colorScheme.onSurface,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
            Text(
                text = if (profile.isCustom) "CUSTOM" else "LOCKED",
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = if (profile.isCustom) colorScheme.primary else colorScheme.onSurfaceVariant,
                style = CompactTextStyle
            )
        }

        TouchTuningControls(
            profile = profile,
            compact = true,
            collapseWhenLocked = false,
            onProfileChange = onTouchProfileChange,
            onTuningCommitted = onTouchProfileCommit
        )
    }
}
