package com.agate.gamebooster.ui.screens

import android.graphics.drawable.Drawable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.mapping.NamedMappingProfile
import com.agate.gamebooster.model.TelemetryData
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.components.TouchTuningControls
import com.agate.gamebooster.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

private val CompactTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)

@Immutable
data class SidebarShortcutApp(
    val packageName: String,
    val label: String,
    val icon: Drawable?
)

@Immutable
data class SidebarControlState(
    val perfLevel: String = "extreme",
    val refreshRate: Int = 120,
    val touchProfile: TouchProfile = TouchProfile.defaultProfile(),
    val isBypassCharging: Boolean = false,
    val isGyroLockActive: Boolean = false,
    val isDndEnabled: Boolean = false,
    val isRecording: Boolean = false,
    val isMuted: Boolean = false,
    val isCleaningRam: Boolean = false,
    val availableRamMb: Long = 0L,
    val lastReclaimedMb: Long = 0L,
    val edgeSide: String = "left",
    val shortcutApps: List<SidebarShortcutApp> = emptyList(),
    val isMappingEnabled: Boolean = false,
    val isMappingEditMode: Boolean = false,
    val mappingNodeCount: Int = 0,
    val isTargetPreviewEnabled: Boolean = false,
    val mappingProfiles: List<NamedMappingProfile> = emptyList(),
    val activeMappingProfileId: String = "",
    val activeMappingProfileName: String = "Profile 1"
)

@Composable
fun SidebarEdgeHandle(
    isLeftEdge: Boolean,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val pillShape = RoundedCornerShape(
        topStart = if (isLeftEdge) 2.dp else 10.dp,
        bottomStart = if (isLeftEdge) 2.dp else 10.dp,
        topEnd = if (isLeftEdge) 10.dp else 2.dp,
        bottomEnd = if (isLeftEdge) 10.dp else 2.dp
    )

    Box(
        modifier = modifier
            .width(18.dp)
            .height(92.dp),
        contentAlignment = if (isLeftEdge) Alignment.CenterStart else Alignment.CenterEnd
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = 2.dp)
                .width(7.dp)
                .height(64.dp)
                .clip(pillShape)
                .background(colorScheme.surfaceContainerLow.copy(alpha = 0.85f))
                .border(1.dp, colorScheme.primary.copy(alpha = 0.75f), pillShape),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(28.dp)
                    .clip(CircleShape)
                    .background(colorScheme.primary)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DualSidebarOverlay(
    visible: Boolean,
    telemetryFlow: StateFlow<TelemetryData>,
    gyroHzFlow: StateFlow<Int>,
    brightnessFlow: StateFlow<Float>,
    volumeFlow: StateFlow<Float>,
    state: SidebarControlState,
    onDismiss: () -> Unit,
    onSelectPerfLevel: (String) -> Unit,
    onSelectRefreshRate: (Int) -> Unit,
    onTouchProfileChange: (TouchProfile) -> Unit,
    onTouchProfileCommit: (TouchProfile) -> Unit,
    onToggleGyroLock: (Boolean) -> Unit,
    onToggleBypassCharging: (Boolean) -> Unit,
    onCleanRam: () -> Unit,
    onToggleDnd: (Boolean) -> Unit,
    onToggleRecord: () -> Unit,
    onTakeScreenshot: () -> Unit,
    onToggleMute: (Boolean) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onLaunchFloatingApp: (String) -> Unit,
    onSetMappingEnabled: (Boolean) -> Unit,
    onEnterMappingEdit: () -> Unit,
    onAddMappingNode: (ActionMode) -> Unit,
    onSelectMappingProfile: (String) -> Unit,
    onCreateMappingProfile: (String) -> Unit,
    onRenameMappingProfile: (String, String) -> Unit,
    onSaveMappingProfile: (String) -> Unit,
    onDeleteMappingProfile: (String) -> Unit,
    onClearMappingNodes: () -> Unit,
    onToggleMappingTargetPreview: (Boolean) -> Unit
) {
    CompositionLocalProvider(
        LocalMinimumInteractiveComponentEnforcement provides false
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(160))
        ) {
            val screenWidthDp = LocalConfiguration.current.screenWidthDp
            val isPortrait = screenWidthDp < 600
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x59000000))
            ) {
                if (isPortrait) {
                    val isLeftDock = state.edgeSide != "right"
                    val dockWidthDp = (screenWidthDp - 52).coerceIn(264, 316).dp
                    val colorScheme = MaterialTheme.colorScheme

                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 12.dp, end = 12.dp, top = 28.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!isLeftDock) {
                            DockDismissArea(onDismiss = onDismiss, modifier = Modifier.weight(1f))
                        }

                        AnimatedVisibility(
                            visible = visible,
                            enter = slideInHorizontally(animationSpec = tween(220)) { if (isLeftDock) -it else it },
                            exit = slideOutHorizontally(animationSpec = tween(180)) { if (isLeftDock) -it else it }
                        ) {
                            var dockDragAccum by remember { mutableFloatStateOf(0f) }
                            Surface(
                                modifier = Modifier
                                    .width(dockWidthDp)
                                    .fillMaxHeight()
                                    .pointerInput(isLeftDock) {
                                        detectHorizontalDragGestures(
                                            onDragStart = { dockDragAccum = 0f },
                                            onHorizontalDrag = { _, dragAmount ->
                                                dockDragAccum += dragAmount
                                                val shouldDismiss = if (isLeftDock) dockDragAccum < -70f else dockDragAccum > 70f
                                                if (shouldDismiss) {
                                                    dockDragAccum = 0f
                                                    onDismiss()
                                                }
                                            }
                                        )
                                    },
                                shape = RoundedCornerShape(24.dp),
                                color = colorScheme.surfaceContainer.copy(alpha = 0.94f),
                                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
                                tonalElevation = 3.dp
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    LeftPerformancePanel(
                                        telemetryFlow = telemetryFlow,
                                        gyroHzFlow = gyroHzFlow,
                                        state = state,
                                        onSelectPerfLevel = onSelectPerfLevel,
                                        onSelectRefreshRate = onSelectRefreshRate,
                                        onTouchProfileChange = onTouchProfileChange,
                                        onTouchProfileCommit = onTouchProfileCommit,
                                        onToggleGyroLock = onToggleGyroLock,
                                        onToggleBypassCharging = onToggleBypassCharging,
                                        useContainer = false
                                    )
                                    HorizontalDivider(
                                        color = colorScheme.outlineVariant.copy(alpha = 0.65f),
                                        thickness = 0.8.dp
                                    )
                                    RightToolsPanel(
                                        state = state,
                                        brightnessFlow = brightnessFlow,
                                        volumeFlow = volumeFlow,
                                        onCleanRam = onCleanRam,
                                        onToggleDnd = onToggleDnd,
                                        onToggleRecord = onToggleRecord,
                                        onTakeScreenshot = onTakeScreenshot,
                                        onToggleMute = onToggleMute,
                                        onBrightnessChange = onBrightnessChange,
                                        onVolumeChange = onVolumeChange,
                                        onLaunchFloatingApp = onLaunchFloatingApp,
                                        onSetMappingEnabled = onSetMappingEnabled,
                                        onEnterMappingEdit = onEnterMappingEdit,
                                        onAddMappingNode = onAddMappingNode,
                                        onSelectMappingProfile = onSelectMappingProfile,
                                        onCreateMappingProfile = onCreateMappingProfile,
                                        onRenameMappingProfile = onRenameMappingProfile,
                                        onSaveMappingProfile = onSaveMappingProfile,
                                        onDeleteMappingProfile = onDeleteMappingProfile,
                                        onClearMappingNodes = onClearMappingNodes,
                                        onToggleMappingTargetPreview = onToggleMappingTargetPreview,
                                        useContainer = false
                                    )
                                }
                            }
                        }

                        if (isLeftDock) {
                            DockDismissArea(onDismiss = onDismiss, modifier = Modifier.weight(1f))
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 12.dp, end = 12.dp, top = 22.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {

                        AnimatedVisibility(
                            visible = visible,
                            enter = slideInHorizontally(animationSpec = tween(220)) { -it },
                            exit = slideOutHorizontally(animationSpec = tween(180)) { -it }
                        ) {
                            var leftDragAccum by remember { mutableFloatStateOf(0f) }
                            LeftPerformancePanel(
                                telemetryFlow = telemetryFlow,
                                gyroHzFlow = gyroHzFlow,
                                state = state,
                                onSelectPerfLevel = onSelectPerfLevel,
                                onSelectRefreshRate = onSelectRefreshRate,
                                onTouchProfileChange = onTouchProfileChange,
                                onTouchProfileCommit = onTouchProfileCommit,
                                onToggleGyroLock = onToggleGyroLock,
                                onToggleBypassCharging = onToggleBypassCharging,
                                modifier = Modifier
                                    .width(278.dp)
                                    .fillMaxHeight()
                                    .pointerInput(Unit) {
                                        detectHorizontalDragGestures(
                                            onDragStart = { leftDragAccum = 0f },
                                            onHorizontalDrag = { _, dragAmount ->
                                                leftDragAccum += dragAmount
                                                if (leftDragAccum < -70f) {
                                                    leftDragAccum = 0f
                                                    onDismiss()
                                                }
                                            }
                                        )
                                    }
                            )
                        }

                        DockDismissArea(onDismiss = onDismiss, modifier = Modifier.weight(1f))

                        AnimatedVisibility(
                            visible = visible,
                            enter = slideInHorizontally(animationSpec = tween(220)) { it },
                            exit = slideOutHorizontally(animationSpec = tween(180)) { it }
                        ) {
                            var rightDragAccum by remember { mutableFloatStateOf(0f) }
                            RightToolsPanel(
                                state = state,
                                brightnessFlow = brightnessFlow,
                                volumeFlow = volumeFlow,
                                onCleanRam = onCleanRam,
                                onToggleDnd = onToggleDnd,
                                onToggleRecord = onToggleRecord,
                                onTakeScreenshot = onTakeScreenshot,
                                onToggleMute = onToggleMute,
                                onBrightnessChange = onBrightnessChange,
                                onVolumeChange = onVolumeChange,
                                onLaunchFloatingApp = onLaunchFloatingApp,
                                onSetMappingEnabled = onSetMappingEnabled,
                                onEnterMappingEdit = onEnterMappingEdit,
                                onAddMappingNode = onAddMappingNode,
                                onSelectMappingProfile = onSelectMappingProfile,
                                onCreateMappingProfile = onCreateMappingProfile,
                                onRenameMappingProfile = onRenameMappingProfile,
                                onSaveMappingProfile = onSaveMappingProfile,
                                onDeleteMappingProfile = onDeleteMappingProfile,
                                onClearMappingNodes = onClearMappingNodes,
                                onToggleMappingTargetPreview = onToggleMappingTargetPreview,
                                modifier = Modifier
                                    .width(278.dp)
                                    .fillMaxHeight()
                                    .pointerInput(Unit) {
                                        detectHorizontalDragGestures(
                                            onDragStart = { rightDragAccum = 0f },
                                            onHorizontalDrag = { _, dragAmount ->
                                                rightDragAccum += dragAmount
                                                if (rightDragAccum > 70f) {
                                                    rightDragAccum = 0f
                                                    onDismiss()
                                                }
                                            }
                                        )
                                    }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DockDismissArea(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
    )
}

@Composable
private fun SidebarPanelContainer(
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
private fun LiveTelemetryStrip(
    telemetryFlow: StateFlow<TelemetryData>,
    gyroHzFlow: StateFlow<Int>,
    isGyroLockActive: Boolean,
    isBypassState: Boolean
) {
    val colorScheme = MaterialTheme.colorScheme
    val telemetry by telemetryFlow.collectAsState()
    val liveGyroHz by gyroHzFlow.collectAsState()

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
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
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
                        style = CompactTextStyle
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (hasLiveFps) String.format(Locale.US, "%.1fms", telemetry.frameTimeMs) else "-- ms",
                        color = colorScheme.onSurfaceVariant,
                        fontSize = 9.5.sp,
                        fontFamily = FontFamily.Monospace,
                        style = CompactTextStyle
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (isGyroLockActive) {
                        TelemetryBadge(
                            text = String.format(Locale.US, "GYRO %dHz", liveGyroHz),
                            color = colorScheme.primary
                        )
                    }
                    if (isBypassState || telemetry.isBypassCharging) {
                        TelemetryBadge(text = "BYPASS", color = M3StatusCyan)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MiniStatCell(
                    label = "CPU",
                    value = String.format(Locale.US, "%dM", telemetry.cpuPrimeMhz),
                    sub = String.format(Locale.US, "%d°C", telemetry.cpuTemp.toInt()),
                    subColor = if (telemetry.cpuTemp > 75f) colorScheme.error else M3StatusAmber
                )
                MiniStatCell(
                    label = "GPU",
                    value = String.format(Locale.US, "%dM", telemetry.gpuMhz),
                    sub = String.format(Locale.US, "%d%%", telemetry.gpuLoadPct),
                    subColor = M3StatusCyan
                )
                MiniStatCell(
                    label = "BAT",
                    value = String.format(Locale.US, "%d°C", telemetry.tempBattery.toInt()),
                    sub = String.format(Locale.US, "%.1fW", telemetry.powerWatt),
                    subColor = colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun LiveGyroLockCard(
    active: Boolean,
    gyroHzFlow: StateFlow<Int>,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val liveGyroHz by gyroHzFlow.collectAsState()
    SidebarLockCard(
        icon = AppIcons.ScreenRotation,
        label = "Gyro 400Hz",
        sublabel = if (active) {
            String.format(Locale.US, "%d Hz", liveGyroHz)
        } else {
            "Off"
        },
        active = active,
        shape = shape,
        modifier = modifier,
        onClick = onClick
    )
}

@Composable
private fun LeftPerformancePanel(
    telemetryFlow: StateFlow<TelemetryData>,
    gyroHzFlow: StateFlow<Int>,
    state: SidebarControlState,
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
    var showTouchSubPanel by remember { mutableStateOf(false) }

    SidebarPanelContainer(
        useContainer = useContainer,
        modifier = modifier
    ) {
        if (showTouchSubPanel) {
            TouchTuningSubPanel(
                profile = state.touchProfile,
                onBack = { showTouchSubPanel = false },
                onTouchProfileChange = onTouchProfileChange,
                onTouchProfileCommit = onTouchProfileCommit
            )
            return@SidebarPanelContainer
        }

        LiveTelemetryStrip(
            telemetryFlow = telemetryFlow,
            gyroHzFlow = gyroHzFlow,
            isGyroLockActive = state.isGyroLockActive,
            isBypassState = state.isBypassCharging
        )

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SidebarSectionLabel("Performance Mode")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf("powersave" to "Eco", "balanced" to "Balanced", "extreme" to "Extreme").forEach { (id, title) ->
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

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SidebarSectionLabel("Display Refresh Rate")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf(60, 90, 120).forEach { hz ->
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
                    active = state.isGyroLockActive,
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
                    sublabel = if (state.isBypassCharging) "Active" else "Off",
                    active = state.isBypassCharging,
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
                "Custom · T%d F%d A%d S%d",
                effTouch.tapSensitivity,
                effTouch.followPerformance,
                effTouch.aimSensitivity,
                effTouch.tapStability
            )
        } else {
            "Default (3/3/3/3)"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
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
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showTouchSubPanel = true
                }
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = AppIcons.Tune,
                contentDescription = null,
                tint = if (state.touchProfile.isCustom) colorScheme.onSecondaryContainer else colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = "Touch Tuning",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (state.touchProfile.isCustom) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                    style = CompactTextStyle
                )
                Text(
                    text = touchSummary,
                    fontSize = 8.8.sp,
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
            Text(
                text = "Tune >",
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (state.touchProfile.isCustom) colorScheme.onSecondaryContainer else colorScheme.primary,
                style = CompactTextStyle
            )
        }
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
                    .clip(RoundedCornerShape(10.dp))
                    .background(colorScheme.surfaceContainerHigh)
                    .border(0.6.dp, colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onBack()
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "< Back",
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
                style = CompactTextStyle
            )
            Text(
                text = if (profile.isCustom) "CUSTOM" else "LOCKED",
                fontSize = 8.5.sp,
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

@Composable
private fun RightToolsPanel(
    state: SidebarControlState,
    brightnessFlow: StateFlow<Float>,
    volumeFlow: StateFlow<Float>,
    onCleanRam: () -> Unit,
    onToggleDnd: (Boolean) -> Unit,
    onToggleRecord: () -> Unit,
    onTakeScreenshot: () -> Unit,
    onToggleMute: (Boolean) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onLaunchFloatingApp: (String) -> Unit,
    onSetMappingEnabled: (Boolean) -> Unit,
    onEnterMappingEdit: () -> Unit,
    onAddMappingNode: (ActionMode) -> Unit,
    onSelectMappingProfile: (String) -> Unit,
    onCreateMappingProfile: (String) -> Unit,
    onRenameMappingProfile: (String, String) -> Unit,
    onSaveMappingProfile: (String) -> Unit,
    onDeleteMappingProfile: (String) -> Unit,
    onClearMappingNodes: () -> Unit,
    onToggleMappingTargetPreview: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    useContainer: Boolean = true
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var showMappingSubPanel by remember { mutableStateOf(false) }

    SidebarPanelContainer(
        useContainer = useContainer,
        modifier = modifier
    ) {
        if (showMappingSubPanel) {
            ButtonMappingSubPanel(
                state = state,
                onBack = { showMappingSubPanel = false },
                onSetMappingEnabled = onSetMappingEnabled,
                onEnterMappingEdit = onEnterMappingEdit,
                onAddMappingNode = onAddMappingNode,
                onSelectMappingProfile = onSelectMappingProfile,
                onCreateMappingProfile = onCreateMappingProfile,
                onRenameMappingProfile = onRenameMappingProfile,
                onSaveMappingProfile = onSaveMappingProfile,
                onDeleteMappingProfile = onDeleteMappingProfile,
                onClearMappingNodes = onClearMappingNodes,
                onToggleMappingTargetPreview = onToggleMappingTargetPreview
            )
            return@SidebarPanelContainer
        }

        Text(
            text = "Quick Tools",
            color = colorScheme.onSurface,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            style = CompactTextStyle
        )

        Surface(
            shape = MaterialTheme.shapes.large,
            color = colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
            border = BorderStroke(0.6.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SidebarSliderRow(
                    valueFlow = brightnessFlow,
                    valueRange = 0.05f..1f,
                    iconProvider = { AppIcons.Brightness6 },
                    onValueChange = onBrightnessChange
                )
                SidebarSliderRow(
                    valueFlow = volumeFlow,
                    valueRange = 0f..1f,
                    iconProvider = { v ->
                        if (state.isMuted || v <= 0.01f) {
                            AppIcons.VolumeOff
                        } else {
                            AppIcons.VolumeUp
                        }
                    },
                    onValueChange = onVolumeChange
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SidebarCompactToolTile(
                    icon = AppIcons.CleaningServices,
                    label = if (state.isCleaningRam) "Cleaning" else "Clean RAM",
                    sublabel = if (state.lastReclaimedMb > 0L) {
                        String.format(Locale.US, "+%dMB", state.lastReclaimedMb)
                    } else {
                        String.format(Locale.US, "%.1fG free", state.availableRamMb / 1024f)
                    },
                    active = false,
                    shape = RoundedCornerShape(topStart = 27.dp, topEnd = 14.dp, bottomEnd = 14.dp, bottomStart = 14.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onCleanRam()
                    }
                )
                SidebarCompactToolTile(
                    icon = AppIcons.DoNotDisturbOn,
                    label = "DND",
                    sublabel = if (state.isDndEnabled) "Active" else "Off",
                    active = state.isDndEnabled,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleDnd(!state.isDndEnabled)
                    }
                )
                SidebarCompactToolTile(
                    icon = AppIcons.FiberManualRecord,
                    label = "Record",
                    sublabel = if (state.isRecording) "REC" else "Off",
                    active = state.isRecording,
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 27.dp, bottomEnd = 14.dp, bottomStart = 14.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleRecord()
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SidebarCompactToolTile(
                    icon = AppIcons.Screenshot,
                    label = "Capture",
                    sublabel = "PNG",
                    active = false,
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomEnd = 14.dp, bottomStart = 27.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onTakeScreenshot()
                    }
                )
                SidebarCompactToolTile(
                    icon = AppIcons.VolumeOff,
                    label = "Mute",
                    sublabel = if (state.isMuted) "Muted" else "Off",
                    active = state.isMuted,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleMute(!state.isMuted)
                    }
                )
                SidebarCompactToolTile(
                    icon = AppIcons.Gamepad,
                    label = "Mapping",
                    sublabel = if (state.isMappingEnabled) "Active" else "Off",
                    active = state.isMappingEnabled,
                    shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomEnd = 27.dp, bottomStart = 14.dp),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSetMappingEnabled(!state.isMappingEnabled)
                    }
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(if (state.isMappingEnabled) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f))
                .border(
                    width = if (state.isMappingEnabled) 1.dp else 0.6.dp,
                    color = if (state.isMappingEnabled) colorScheme.primary else colorScheme.outlineVariant,
                    shape = RoundedCornerShape(15.dp)
                )
                .padding(start = 11.dp, end = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showMappingSubPanel = true
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = AppIcons.Gamepad,
                    contentDescription = null,
                    tint = if (state.isMappingEnabled) colorScheme.onSecondaryContainer else colorScheme.primary,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = "Button Mapping",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.isMappingEnabled) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                        style = CompactTextStyle
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "%s · %d nodes",
                            state.activeMappingProfileName.ifBlank { "Profile 1" },
                            state.mappingNodeCount
                        ),
                        fontSize = 8.8.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (state.isMappingEnabled) {
                            colorScheme.onSecondaryContainer.copy(alpha = 0.82f)
                        } else {
                            colorScheme.onSurfaceVariant
                        },
                        style = CompactTextStyle
                    )
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(colorScheme.primaryContainer)
                    .border(0.7.dp, colorScheme.primary, CircleShape)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onEnterMappingEdit()
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Edit",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onPrimaryContainer,
                    style = CompactTextStyle
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SidebarSectionLabel("Floating Apps")
                Text(
                    text = String.format(Locale.US, "%d apps", state.shortcutApps.size),
                    fontSize = 9.5.sp,
                    color = colorScheme.onSurfaceVariant,
                    style = CompactTextStyle
                )
            }

            if (state.shortcutApps.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Customize shortcuts in Settings",
                        fontSize = 10.5.sp,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        style = CompactTextStyle,
                        modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp)
                    )
                }
            } else {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(end = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(state.shortcutApps, key = { it.packageName }) { app ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .width(50.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onLaunchFloatingApp(app.packageName)
                                }
                                .padding(vertical = 2.dp, horizontal = 2.dp)
                        ) {
                            AppIconView(
                                drawable = app.icon,
                                packageName = app.packageName,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(MaterialTheme.shapes.medium)
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = app.label,
                                fontSize = 9.sp,
                                color = colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                style = CompactTextStyle
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ButtonMappingSubPanel(
    state: SidebarControlState,
    onBack: () -> Unit,
    onSetMappingEnabled: (Boolean) -> Unit,
    onEnterMappingEdit: () -> Unit,
    onAddMappingNode: (ActionMode) -> Unit,
    onSelectMappingProfile: (String) -> Unit,
    onCreateMappingProfile: (String) -> Unit,
    onRenameMappingProfile: (String, String) -> Unit,
    onSaveMappingProfile: (String) -> Unit,
    onDeleteMappingProfile: (String) -> Unit,
    onClearMappingNodes: () -> Unit,
    onToggleMappingTargetPreview: (Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var settingsProfileId by remember { mutableStateOf<String?>(null) }
    var showNewProfileInput by remember { mutableStateOf(false) }
    var newProfileDraft by remember { mutableStateOf("") }
    var confirmClearPending by remember { mutableStateOf(false) }

    LaunchedEffect(confirmClearPending) {
        if (confirmClearPending) {
            delay(3000L)
            confirmClearPending = false
        }
    }

    val selectedSettingsProfile = settingsProfileId?.let { targetId ->
        state.mappingProfiles.firstOrNull { it.id == targetId }
    }
    if (settingsProfileId != null && selectedSettingsProfile != null) {
        MappingProfileSettingsView(
            profile = selectedSettingsProfile,
            isActiveProfile = selectedSettingsProfile.id == state.activeMappingProfileId,
            canDelete = state.mappingProfiles.size > 1,
            state = state,
            onBack = { settingsProfileId = null },
            onSelectProfile = onSelectMappingProfile,
            onRenameProfile = onRenameMappingProfile,
            onSaveProfileLayout = onSaveMappingProfile,
            onDeleteProfile = { id ->
                onDeleteMappingProfile(id)
                settingsProfileId = null
            },
            onToggleTargetPreview = onToggleMappingTargetPreview
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(colorScheme.surfaceContainerHigh)
                    .border(0.6.dp, colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onBack()
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "< Back",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.primary,
                    style = CompactTextStyle
                )
            }
            Text(
                text = "Button Mapping",
                color = colorScheme.onSurface,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                style = CompactTextStyle
            )
            Text(
                text = String.format(Locale.US, "%d", state.mappingNodeCount),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurfaceVariant,
                style = CompactTextStyle
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SidebarSelectableChip(
                title = if (state.isMappingEnabled) "Map: ON" else "Map: OFF",
                selected = state.isMappingEnabled,
                modifier = Modifier.weight(0.9f),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSetMappingEnabled(!state.isMappingEnabled)
                }
            )
            Box(
                modifier = Modifier
                    .weight(1.3f)
                    .height(24.dp)
                    .clip(CircleShape)
                    .background(colorScheme.primary)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onEnterMappingEdit()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.isMappingEditMode) "Editing Canvas..." else "Edit on Screen",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onPrimary,
                    style = CompactTextStyle
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SidebarSectionLabel("Mapping Profiles")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(colorScheme.surfaceContainerHigh)
                        .border(0.6.dp, colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            newProfileDraft = String.format(
                                Locale.US,
                                "Profile %d",
                                state.mappingProfiles.size + 1
                            )
                            showNewProfileInput = !showNewProfileInput
                        }
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "New Profile",
                        tint = colorScheme.primary,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = "New",
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.primary,
                        style = CompactTextStyle
                    )
                }
            }

            if (showNewProfileInput) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(11.dp))
                        .background(colorScheme.surfaceContainerLowest)
                        .border(0.8.dp, colorScheme.primary, RoundedCornerShape(11.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    BasicTextField(
                        value = newProfileDraft,
                        onValueChange = { if (it.length <= 28) newProfileDraft = it },
                        singleLine = true,
                        textStyle = CompactTextStyle.copy(
                            color = colorScheme.onSurface,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        cursorBrush = SolidColor(colorScheme.primary),
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = "Create Profile",
                        tint = colorScheme.primary,
                        modifier = Modifier
                            .size(18.dp)
                            .clip(CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onCreateMappingProfile(newProfileDraft)
                                showNewProfileInput = false
                            }
                    )
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Cancel",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .clickable { showNewProfileInput = false }
                    )
                }
            }

            if (state.mappingProfiles.isEmpty()) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No mapping profiles saved yet",
                        fontSize = 10.sp,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        style = CompactTextStyle,
                        modifier = Modifier.padding(vertical = 10.dp)
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    state.mappingProfiles.forEach { profile ->
                        val isActive = profile.id == state.activeMappingProfileId
                        val nodeCount = if (isActive) state.mappingNodeCount else profile.nodes.size
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .background(
                                    if (isActive) colorScheme.secondaryContainer
                                    else colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)
                                )
                                .border(
                                    width = if (isActive) 1.dp else 0.5.dp,
                                    color = if (isActive) colorScheme.primary else colorScheme.outlineVariant,
                                    shape = MaterialTheme.shapes.medium
                                )
                                .padding(start = 9.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onSelectMappingProfile(profile.id)
                                    },
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = profile.name,
                                        fontSize = 10.5.sp,
                                        fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isActive) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = CompactTextStyle
                                    )
                                    if (isActive) {
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colorScheme.primary)
                                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                        ) {
                                            Text(
                                                text = "ACTIVE",
                                                fontSize = 7.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = colorScheme.onPrimary,
                                                style = CompactTextStyle
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = String.format(Locale.US, "%d mapped buttons", nodeCount),
                                    fontSize = 8.8.sp,
                                    color = if (isActive) colorScheme.onSecondaryContainer.copy(alpha = 0.82f) else colorScheme.onSurfaceVariant,
                                    style = CompactTextStyle
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        settingsProfileId = profile.id
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = "Profile & Touch Settings",
                                    tint = if (isActive) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SidebarSectionLabel("Add Button")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf(ActionMode.TOUCH_REMAP, ActionMode.MULTIPLY, ActionMode.SWIPE).forEach { mode ->
                    SidebarSelectableChip(
                        title = "+ ${mode.shortLabel}",
                        selected = false,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onAddMappingNode(mode)
                        }
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                listOf(ActionMode.ORDER, ActionMode.MULTI_TOUCH_MACRO).forEach { mode ->
                    SidebarSelectableChip(
                        title = "+ ${mode.shortLabel}",
                        selected = false,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onAddMappingNode(mode)
                        }
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(24.dp)
                        .clip(CircleShape)
                        .background(colorScheme.errorContainer)
                        .border(
                            width = if (confirmClearPending) 1.2.dp else 0.6.dp,
                            color = colorScheme.error,
                            shape = CircleShape
                        )
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (!confirmClearPending) {
                                confirmClearPending = true
                            } else {
                                confirmClearPending = false
                                onClearMappingNodes()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (confirmClearPending) "Confirm?" else "Clear",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onErrorContainer,
                        maxLines = 1,
                        style = CompactTextStyle
                    )
                }
            }
        }
    }
}

@Composable
private fun MappingProfileSettingsView(
    profile: NamedMappingProfile,
    isActiveProfile: Boolean,
    canDelete: Boolean,
    state: SidebarControlState,
    onBack: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onRenameProfile: (String, String) -> Unit,
    onSaveProfileLayout: (String) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onToggleTargetPreview: (Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var renameDraft by remember(profile.id, profile.name) { mutableStateOf(profile.name) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(colorScheme.surfaceContainerHigh)
                    .border(0.6.dp, colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onBack()
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "< Profiles",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.primary,
                    style = CompactTextStyle
                )
            }
            Text(
                text = "Profile Settings",
                color = colorScheme.onSurface,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                style = CompactTextStyle
            )
            if (isActiveProfile) {
                Text(
                    text = "ACTIVE",
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.primary,
                    style = CompactTextStyle
                )
            } else {
                Spacer(modifier = Modifier.width(34.dp))
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SidebarSectionLabel("Profile Name")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(colorScheme.surfaceContainerLowest)
                    .border(0.6.dp, colorScheme.outlineVariant, RoundedCornerShape(11.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                BasicTextField(
                    value = renameDraft,
                    onValueChange = { if (it.length <= 28) renameDraft = it },
                    singleLine = true,
                    textStyle = CompactTextStyle.copy(
                        color = colorScheme.onSurface,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    cursorBrush = SolidColor(colorScheme.primary),
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .background(colorScheme.primary)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onRenameProfile(profile.id, renameDraft)
                        }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "Rename",
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onPrimary,
                        style = CompactTextStyle
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SidebarSectionLabel("Button Layout")
            val displayedNodes = if (isActiveProfile) state.mappingNodeCount else profile.nodes.size
            val nodeSummary = if (profile.nodes.isEmpty() && (!isActiveProfile || state.mappingNodeCount == 0)) {
                "No buttons mapped yet"
            } else if (profile.nodes.isNotEmpty()) {
                profile.nodes.joinToString(", ") { "${it.label} (${it.mode.shortLabel})" }
            } else {
                String.format(Locale.US, "%d unsaved buttons on screen", displayedNodes)
            }
            Text(
                text = nodeSummary,
                fontSize = 9.2.sp,
                color = colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SidebarSelectableChip(
                    title = if (isActiveProfile) "Active" else "Apply",
                    selected = isActiveProfile,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSelectProfile(profile.id)
                    }
                )
                SidebarSelectableChip(
                    title = "Save Layout",
                    selected = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSaveProfileLayout(profile.id)
                    }
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            SidebarSectionLabel("Target Preview")
            SidebarSelectableChip(
                title = if (state.isTargetPreviewEnabled) "Play Targets: Visible" else "Play Targets: Hidden",
                selected = state.isTargetPreviewEnabled,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onToggleTargetPreview(!state.isTargetPreviewEnabled)
                }
            )
        }

        if (canDelete) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(colorScheme.errorContainer)
                    .border(0.6.dp, colorScheme.error, RoundedCornerShape(11.dp))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDeleteProfile(profile.id)
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete Profile",
                    tint = colorScheme.onErrorContainer,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = "Delete Profile",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onErrorContainer,
                    style = CompactTextStyle
                )
            }
        }
    }
}

@Composable
private fun TelemetryBadge(text: String, color: Color) {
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
private fun MiniStatCell(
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
private fun SidebarSectionLabel(text: String) {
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
private fun SidebarSelectableChip(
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
private fun SidebarLockCard(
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
private fun SidebarCompactToolTile(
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

@Composable
private fun SidebarSliderRow(
    valueFlow: StateFlow<Float>,
    valueRange: ClosedFloatingPointRange<Float>,
    iconProvider: (Float) -> ImageVector,
    onValueChange: (Float) -> Unit
) {
    val value by valueFlow.collectAsState()
    val icon = iconProvider(value)
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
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
                        currentOnChange(valueRange.start + (down.position.x / widthPx).coerceIn(0f, 1f) * span)

                        horizontalDrag(down.id) { change ->
                            change.consume()
                            currentOnChange(valueRange.start + (change.position.x / widthPx).coerceIn(0f, 1f) * span)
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
