package com.agate.gamebooster.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalAnimationApi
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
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
    val label: String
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

@OptIn(ExperimentalMaterial3Api::class, ExperimentalAnimationApi::class)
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
    onToggleMappingTargetPreview: (Boolean) -> Unit,
    onRegisterBackHandler: ((() -> Boolean) -> Unit)? = null
) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var showTouchSubPanel by remember { mutableStateOf(false) }
    var showMappingSubPanel by remember { mutableStateOf(false) }
    var mappingInnerBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }

    LaunchedEffect(visible) {
        if (!visible) {
            showTouchSubPanel = false
            showMappingSubPanel = false
            mappingInnerBackHandler = null
        }
    }

    DisposableEffect(onRegisterBackHandler) {
        onRegisterBackHandler?.invoke {
            when {
                showMappingSubPanel -> {
                    if (mappingInnerBackHandler?.invoke() == true) {
                        true
                    } else {
                        showMappingSubPanel = false
                        true
                    }
                }
                showTouchSubPanel -> {
                    showTouchSubPanel = false
                    true
                }
                else -> false
            }
        }
        onDispose {
            onRegisterBackHandler?.invoke { false }
        }
    }

    CompositionLocalProvider(
        LocalMinimumInteractiveComponentEnforcement provides false
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(180))
        ) {
            val screenWidthDp = LocalConfiguration.current.screenWidthDp
            val density = LocalDensity.current
            val layoutDirection = LocalLayoutDirection.current
            val dismissThresholdPx = with(density) { 64.dp.toPx() }
            val rtlSign = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x59000000))
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .windowInsetsPadding(WindowInsets.systemBars)
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                val isPortrait = screenWidthDp < 600 || maxWidth < 512.dp

                if (isPortrait) {
                    val isLeftDock = state.edgeSide != "right"
                    val dockWidthDp = (maxWidth.value - 52f)
                        .coerceIn(220f, 316f)
                        .coerceAtMost((maxWidth.value - 36f).coerceAtLeast(180f))
                        .dp
                    val colorScheme = MaterialTheme.colorScheme
                    var dockDragAccum by remember { mutableFloatStateOf(0f) }

                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!isLeftDock) {
                            DockDismissArea(
                                onDismiss = { currentOnDismiss() },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Surface(
                            modifier = Modifier
                                .animateEnterExit(
                                    enter = slideInHorizontally(animationSpec = tween(220)) {
                                        val offset = if (isLeftDock) -it else it
                                        if (layoutDirection == LayoutDirection.Rtl) -offset else offset
                                    },
                                    exit = slideOutHorizontally(animationSpec = tween(180)) {
                                        val offset = if (isLeftDock) -it else it
                                        if (layoutDirection == LayoutDirection.Rtl) -offset else offset
                                    }
                                )
                                .width(dockWidthDp)
                                .fillMaxHeight()
                                .pointerInput(isLeftDock, dismissThresholdPx, rtlSign) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { dockDragAccum = 0f },
                                        onDragCancel = { dockDragAccum = 0f },
                                        onDragEnd = { dockDragAccum = 0f },
                                        onHorizontalDrag = { _, dragAmount ->
                                            dockDragAccum += dragAmount * rtlSign
                                            val shouldDismiss = if (isLeftDock) {
                                                dockDragAccum < -dismissThresholdPx
                                            } else {
                                                dockDragAccum > dismissThresholdPx
                                            }
                                            if (shouldDismiss) {
                                                dockDragAccum = 0f
                                                currentOnDismiss()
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
                                    showTouchSubPanel = showTouchSubPanel,
                                    onShowTouchSubPanelChange = { showTouchSubPanel = it },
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
                                    showMappingSubPanel = showMappingSubPanel,
                                    onShowMappingSubPanelChange = { showMappingSubPanel = it },
                                    onRegisterMappingBackHandler = { mappingInnerBackHandler = it },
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

                        if (isLeftDock) {
                            DockDismissArea(
                                onDismiss = { currentOnDismiss() },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else {
                    val panelWidthDp = ((maxWidth.value - 72f) / 2f).coerceIn(220f, 278f).dp
                    var leftDragAccum by remember { mutableFloatStateOf(0f) }
                    var rightDragAccum by remember { mutableFloatStateOf(0f) }

                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        LeftPerformancePanel(
                            telemetryFlow = telemetryFlow,
                            gyroHzFlow = gyroHzFlow,
                            state = state,
                            showTouchSubPanel = showTouchSubPanel,
                            onShowTouchSubPanelChange = { showTouchSubPanel = it },
                            onSelectPerfLevel = onSelectPerfLevel,
                            onSelectRefreshRate = onSelectRefreshRate,
                            onTouchProfileChange = onTouchProfileChange,
                            onTouchProfileCommit = onTouchProfileCommit,
                            onToggleGyroLock = onToggleGyroLock,
                            onToggleBypassCharging = onToggleBypassCharging,
                            modifier = Modifier
                                .animateEnterExit(
                                    enter = slideInHorizontally(animationSpec = tween(220)) {
                                        if (layoutDirection == LayoutDirection.Rtl) it else -it
                                    },
                                    exit = slideOutHorizontally(animationSpec = tween(180)) {
                                        if (layoutDirection == LayoutDirection.Rtl) it else -it
                                    }
                                )
                                .width(panelWidthDp)
                                .fillMaxHeight()
                                .pointerInput(dismissThresholdPx, rtlSign) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { leftDragAccum = 0f },
                                        onDragCancel = { leftDragAccum = 0f },
                                        onDragEnd = { leftDragAccum = 0f },
                                        onHorizontalDrag = { _, dragAmount ->
                                            leftDragAccum += dragAmount * rtlSign
                                            if (leftDragAccum < -dismissThresholdPx) {
                                                leftDragAccum = 0f
                                                currentOnDismiss()
                                            }
                                        }
                                    )
                                }
                        )

                        DockDismissArea(
                            onDismiss = { currentOnDismiss() },
                            modifier = Modifier.weight(1f)
                        )

                        RightToolsPanel(
                            state = state,
                            brightnessFlow = brightnessFlow,
                            volumeFlow = volumeFlow,
                            showMappingSubPanel = showMappingSubPanel,
                            onShowMappingSubPanelChange = { showMappingSubPanel = it },
                            onRegisterMappingBackHandler = { mappingInnerBackHandler = it },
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
                                .animateEnterExit(
                                    enter = slideInHorizontally(animationSpec = tween(220)) {
                                        if (layoutDirection == LayoutDirection.Rtl) -it else it
                                    },
                                    exit = slideOutHorizontally(animationSpec = tween(180)) {
                                        if (layoutDirection == LayoutDirection.Rtl) -it else it
                                    }
                                )
                                .width(panelWidthDp)
                                .fillMaxHeight()
                                .pointerInput(dismissThresholdPx, rtlSign) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { rightDragAccum = 0f },
                                        onDragCancel = { rightDragAccum = 0f },
                                        onDragEnd = { rightDragAccum = 0f },
                                        onHorizontalDrag = { _, dragAmount ->
                                            rightDragAccum += dragAmount * rtlSign
                                            if (rightDragAccum > dismissThresholdPx) {
                                                rightDragAccum = 0f
                                                currentOnDismiss()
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

@Composable
private fun DockDismissArea(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .semantics {
                contentDescription = "Dismiss sidebar"
                role = Role.Button
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
    )
}
