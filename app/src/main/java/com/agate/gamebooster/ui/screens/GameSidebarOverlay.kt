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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalMinimumInteractiveComponentEnforcement
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.mapping.NamedMappingProfile
import com.agate.gamebooster.model.TelemetryData
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.screens.sidebar.LeftPerformancePanel
import com.agate.gamebooster.ui.screens.sidebar.RightToolsPanel
import kotlinx.coroutines.flow.StateFlow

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
