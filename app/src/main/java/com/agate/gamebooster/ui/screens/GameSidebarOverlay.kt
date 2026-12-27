package com.agate.gamebooster.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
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
import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.mapping.NamedMappingProfile
import com.agate.gamebooster.model.QuickToolSlot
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
    val saturationBoost: Float = 1.0f,
    val touchProfile: TouchProfile = TouchProfile.defaultProfile(),
    val isBypassCharging: Boolean = false,
    val isThermalDisabled: Boolean = false,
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
    val activeMappingProfileName: String = "Profile 1",
    val crosshairConfig: CrosshairConfig = CrosshairConfig.defaultConfig(),
    val rightPanelTools: List<QuickToolSlot> = QuickToolSlot.defaultSlots()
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
    onSaturationChange: (Float) -> Unit = {},
    onSaturationCommit: (Float) -> Unit = {},
    onTouchProfileChange: (TouchProfile) -> Unit,
    onTouchProfileCommit: (TouchProfile) -> Unit,
    onToggleGyroLock: (Boolean) -> Unit,
    onToggleBypassCharging: (Boolean) -> Unit,
    onToggleThermalDisabled: (Boolean) -> Unit = {},
    onCleanRam: () -> Unit,
    onToggleDnd: (Boolean) -> Unit,
    onToggleRecord: () -> Unit,
    onTakeScreenshot: () -> Unit,
    onToggleMute: (Boolean) -> Unit,
    onToggleCrosshair: () -> Unit = {},
    onUpdateCrosshairConfig: (CrosshairConfig) -> Unit = {},
    onBrightnessChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onLaunchFloatingApp: (String) -> Unit,
    onSetMappingEnabled: (Boolean) -> Unit,
    onEnterMappingEdit: () -> Unit,
    onEditProfileOnScreen: (String) -> Unit,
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
    var showCrosshairSubPanel by remember { mutableStateOf(false) }
    var mappingInnerBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }

    val dismissAction = remember { { currentOnDismiss() } }
    val setShowTouchSubPanel = remember { { show: Boolean -> showTouchSubPanel = show } }
    val setShowMappingSubPanel = remember {
        { show: Boolean ->
            showMappingSubPanel = show
            if (show) showCrosshairSubPanel = false
        }
    }
    val setShowCrosshairSubPanel = remember {
        { show: Boolean ->
            showCrosshairSubPanel = show
            if (show) showMappingSubPanel = false
        }
    }
    val setMappingBackHandler = remember { { handler: (() -> Boolean)? -> mappingInnerBackHandler = handler } }

    LaunchedEffect(visible) {
        if (!visible) {
            showTouchSubPanel = false
            showMappingSubPanel = false
            showCrosshairSubPanel = false
            mappingInnerBackHandler = null
        }
    }

    DisposableEffect(onRegisterBackHandler) {
        onRegisterBackHandler?.invoke {
            when {
                showMappingSubPanel -> {
                    if (mappingInnerBackHandler?.invoke() == true) true
                    else {
                        showMappingSubPanel = false
                        true
                    }
                }
                showCrosshairSubPanel -> {
                    showCrosshairSubPanel = false
                    true
                }
                showTouchSubPanel -> {
                    showTouchSubPanel = false
                    true
                }
                else -> false
            }
        }
        onDispose { onRegisterBackHandler?.invoke { false } }
    }

    CompositionLocalProvider(LocalMinimumInteractiveComponentEnforcement provides false) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(180))
        ) {
            val animScope = this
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

                val renderLeft: @Composable (Modifier, Boolean) -> Unit = { panelModifier, useContainer ->
                    LeftPerformancePanel(
                        telemetryFlow = telemetryFlow,
                        gyroHzFlow = gyroHzFlow,
                        state = state,
                        showTouchSubPanel = showTouchSubPanel,
                        onShowTouchSubPanelChange = setShowTouchSubPanel,
                        onSelectPerfLevel = onSelectPerfLevel,
                        onSelectRefreshRate = onSelectRefreshRate,
                        onSaturationChange = onSaturationChange,
                        onSaturationCommit = onSaturationCommit,
                        onTouchProfileChange = onTouchProfileChange,
                        onTouchProfileCommit = onTouchProfileCommit,
                        onToggleGyroLock = onToggleGyroLock,
                        onToggleBypassCharging = onToggleBypassCharging,
                        onToggleThermalDisabled = onToggleThermalDisabled,
                        modifier = panelModifier,
                        useContainer = useContainer
                    )
                }

                val renderRight: @Composable (Modifier, Boolean) -> Unit = { panelModifier, useContainer ->
                    RightToolsPanel(
                        state = state,
                        brightnessFlow = brightnessFlow,
                        volumeFlow = volumeFlow,
                        showMappingSubPanel = showMappingSubPanel,
                        onShowMappingSubPanelChange = setShowMappingSubPanel,
                        onRegisterMappingBackHandler = setMappingBackHandler,
                        showCrosshairSubPanel = showCrosshairSubPanel,
                        onShowCrosshairSubPanelChange = setShowCrosshairSubPanel,
                        onCleanRam = onCleanRam,
                        onToggleDnd = onToggleDnd,
                        onToggleRecord = onToggleRecord,
                        onTakeScreenshot = onTakeScreenshot,
                        onToggleMute = onToggleMute,
                        onToggleCrosshair = onToggleCrosshair,
                        onUpdateCrosshairConfig = onUpdateCrosshairConfig,
                        onBrightnessChange = onBrightnessChange,
                        onVolumeChange = onVolumeChange,
                        onLaunchFloatingApp = onLaunchFloatingApp,
                        onSetMappingEnabled = onSetMappingEnabled,
                        onEnterMappingEdit = onEnterMappingEdit,
                        onEditProfileOnScreen = onEditProfileOnScreen,
                        onAddMappingNode = onAddMappingNode,
                        onSelectMappingProfile = onSelectMappingProfile,
                        onCreateMappingProfile = onCreateMappingProfile,
                        onRenameMappingProfile = onRenameMappingProfile,
                        onSaveMappingProfile = onSaveMappingProfile,
                        onDeleteMappingProfile = onDeleteMappingProfile,
                        onClearMappingNodes = onClearMappingNodes,
                        onToggleMappingTargetPreview = onToggleMappingTargetPreview,
                        modifier = panelModifier,
                        useContainer = useContainer
                    )
                }

                if (isPortrait) {
                    val isLeftDock = state.edgeSide != "right"
                    val dockWidthDp = (maxWidth.value - 52f)
                        .coerceIn(220f, 316f)
                        .coerceAtMost((maxWidth.value - 36f).coerceAtLeast(180f))
                        .dp
                    val colorScheme = MaterialTheme.colorScheme

                    Row(modifier = Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        if (!isLeftDock) {
                            DockDismissArea(onDismiss = dismissAction, modifier = Modifier.weight(1f))
                        }

                        Surface(
                            modifier = animScope.sidebarSlide(
                                modifier = Modifier,
                                fromLeft = isLeftDock,
                                layoutDirection = layoutDirection
                            )
                                .width(dockWidthDp)
                                .fillMaxHeight()
                                .swipeToDismissSidebar(dismissThresholdPx, rtlSign, isLeftDock, dismissAction),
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
                                renderLeft(Modifier, false)
                                HorizontalDivider(
                                    color = colorScheme.outlineVariant.copy(alpha = 0.65f),
                                    thickness = 0.8.dp
                                )
                                renderRight(Modifier, false)
                            }
                        }

                        if (isLeftDock) {
                            DockDismissArea(onDismiss = dismissAction, modifier = Modifier.weight(1f))
                        }
                    }
                } else {
                    val panelWidthDp = ((maxWidth.value - 72f) / 2f).coerceIn(220f, 278f).dp

                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        renderLeft(
                            animScope.sidebarSlide(
                                modifier = Modifier,
                                fromLeft = true,
                                layoutDirection = layoutDirection
                            )
                                .width(panelWidthDp)
                                .fillMaxHeight()
                                .swipeToDismissSidebar(dismissThresholdPx, rtlSign, dismissOnNegative = true, dismissAction),
                            true
                        )

                        DockDismissArea(onDismiss = dismissAction, modifier = Modifier.weight(1f))

                        renderRight(
                            animScope.sidebarSlide(
                                modifier = Modifier,
                                fromLeft = false,
                                layoutDirection = layoutDirection
                            )
                                .width(panelWidthDp)
                                .fillMaxHeight()
                                .swipeToDismissSidebar(dismissThresholdPx, rtlSign, dismissOnNegative = false, dismissAction),
                            true
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalAnimationApi::class)
@Composable
private fun AnimatedVisibilityScope.sidebarSlide(
    modifier: Modifier,
    fromLeft: Boolean,
    layoutDirection: LayoutDirection
): Modifier = modifier.animateEnterExit(
    enter = slideInHorizontally(animationSpec = tween(220)) { width ->
        val raw = if (fromLeft) -width else width
        if (layoutDirection == LayoutDirection.Rtl) -raw else raw
    },
    exit = slideOutHorizontally(animationSpec = tween(180)) { width ->
        val raw = if (fromLeft) -width else width
        if (layoutDirection == LayoutDirection.Rtl) -raw else raw
    }
)

@Composable
private fun Modifier.swipeToDismissSidebar(
    dismissThresholdPx: Float,
    rtlSign: Float,
    dismissOnNegative: Boolean,
    onDismiss: () -> Unit
): Modifier {
    var dragAccum by remember { mutableFloatStateOf(0f) }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    return pointerInput(dismissOnNegative, dismissThresholdPx, rtlSign) {
        detectHorizontalDragGestures(
            onDragStart = { dragAccum = 0f },
            onDragCancel = { dragAccum = 0f },
            onDragEnd = { dragAccum = 0f },
            onHorizontalDrag = { _, dragAmount ->
                dragAccum += dragAmount * rtlSign
                val triggered = if (dismissOnNegative) dragAccum < -dismissThresholdPx
                else dragAccum > dismissThresholdPx
                if (triggered) {
                    dragAccum = 0f
                    currentOnDismiss()
                }
            }
        )
    }
}

@Composable
private fun DockDismissArea(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxHeight()
            .semantics {
                contentDescription = "Dismiss sidebar"
                role = Role.Button
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onDismiss)
    )
}
