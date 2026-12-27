package com.agate.gamebooster.ui.screens.sidebar

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.model.QuickToolSlot
import com.agate.gamebooster.model.computeQuickToolTileCorners
import com.agate.gamebooster.ui.components.AppIconView
import com.agate.gamebooster.ui.screens.SidebarControlState
import com.agate.gamebooster.ui.screens.SidebarShortcutApp
import com.agate.gamebooster.ui.theme.AppIcons
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale
import kotlin.math.roundToInt

private val BRIGHTNESS_RANGE = 0.05f..1f
private val VOLUME_RANGE = 0f..1f

@Composable
internal fun RightToolsPanel(
    state: SidebarControlState,
    brightnessFlow: StateFlow<Float>,
    volumeFlow: StateFlow<Float>,
    showMappingSubPanel: Boolean,
    onShowMappingSubPanelChange: (Boolean) -> Unit,
    onRegisterMappingBackHandler: ((() -> Boolean)?) -> Unit,
    showCrosshairSubPanel: Boolean = false,
    onShowCrosshairSubPanelChange: (Boolean) -> Unit = {},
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
    modifier: Modifier = Modifier,
    useContainer: Boolean = true
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    SidebarPanelContainer(useContainer = useContainer, modifier = modifier) {
        if (showMappingSubPanel) {
            val closeMapping = remember(onShowMappingSubPanelChange) { { onShowMappingSubPanelChange(false) } }
            ButtonMappingSubPanel(
                state = state,
                onBack = closeMapping,
                onRegisterBackHandler = onRegisterMappingBackHandler,
                onSetMappingEnabled = onSetMappingEnabled,
                onEditProfileOnScreen = onEditProfileOnScreen,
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

        if (showCrosshairSubPanel) {
            val closeCrosshair = remember(onShowCrosshairSubPanelChange) { { onShowCrosshairSubPanelChange(false) } }
            CrosshairSubPanel(
                config = state.crosshairConfig,
                onBack = closeCrosshair,
                onUpdateConfig = onUpdateCrosshairConfig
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

        val brightnessIconProvider = remember { { _: Float -> AppIcons.Brightness6 } }
        val volumeIconProvider = remember(state.isMuted) {
            { v: Float ->
                if (state.isMuted || v <= 0.01f) AppIcons.VolumeOff else AppIcons.VolumeUp
            }
        }
        Surface(
            shape = MaterialTheme.shapes.large,
            color = colorScheme.surfaceContainerLowest.copy(alpha = 0.72f),
            border = BorderStroke(0.6.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                SidebarSliderRow(
                    label = "Brightness",
                    valueFlow = brightnessFlow,
                    valueRange = BRIGHTNESS_RANGE,
                    iconProvider = brightnessIconProvider,
                    onValueChange = onBrightnessChange
                )
                SidebarSliderRow(
                    label = "Volume",
                    valueFlow = volumeFlow,
                    valueRange = VOLUME_RANGE,
                    iconProvider = volumeIconProvider,
                    onValueChange = onVolumeChange
                )
            }
        }

        val toggleDnd = remember(onToggleDnd, state.isDndEnabled) { { onToggleDnd(!state.isDndEnabled) } }
        val toggleMute = remember(onToggleMute, state.isMuted) { { onToggleMute(!state.isMuted) } }
        val toggleMapping = remember(onSetMappingEnabled, state.isMappingEnabled) {
            { onSetMappingEnabled(!state.isMappingEnabled) }
        }
        val ramSublabel = remember(state.lastReclaimedMb, state.availableRamMb) {
            when {
                state.lastReclaimedMb > 0L -> String.format(Locale.US, "+%dMB", state.lastReclaimedMb)
                state.availableRamMb > 0L -> String.format(Locale.US, "%.1fG free", state.availableRamMb / 1024f)
                else -> "-- free"
            }
        }

        val visibleTools = remember(state.rightPanelTools) {
            val normalized = QuickToolSlot.normalize(state.rightPanelTools)
            normalized.filter { it.visible }.ifEmpty { listOf(QuickToolSlot(QuickToolSlot.ID_CLEAN_RAM, true)) }
        }
        val toolRows = remember(visibleTools) { visibleTools.chunked(3) }

        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            toolRows.forEachIndexed { rowIndex, rowSlots ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowSlots.forEachIndexed { colIndex, slot ->
                        val corners = computeQuickToolTileCorners(
                            rowIndex = rowIndex,
                            colIndex = colIndex,
                            totalRows = toolRows.size,
                            colsInRow = rowSlots.size
                        )
                        val tileShape = RoundedCornerShape(
                            topStart = corners.topStart.dp,
                            topEnd = corners.topEnd.dp,
                            bottomEnd = corners.bottomEnd.dp,
                            bottomStart = corners.bottomStart.dp
                        )
                        when (slot.id) {
                            QuickToolSlot.ID_CLEAN_RAM -> SidebarCompactToolTile(
                                icon = AppIcons.CleaningServices,
                                label = if (state.isCleaningRam) "Cleaning" else "Clean RAM",
                                sublabel = ramSublabel,
                                active = false,
                                shape = tileShape,
                                modifier = Modifier.weight(1f),
                                onClick = onCleanRam
                            )
                            QuickToolSlot.ID_DND -> SidebarCompactToolTile(
                                icon = AppIcons.DoNotDisturbOn,
                                label = "DND",
                                sublabel = if (state.isDndEnabled) "Active" else "Off",
                                active = state.isDndEnabled,
                                isToggle = true,
                                shape = tileShape,
                                modifier = Modifier.weight(1f),
                                onClick = toggleDnd
                            )
                            QuickToolSlot.ID_RECORD -> SidebarCompactToolTile(
                                icon = AppIcons.FiberManualRecord,
                                label = "Record",
                                sublabel = if (state.isRecording) "REC" else "Off",
                                active = state.isRecording,
                                isToggle = true,
                                shape = tileShape,
                                modifier = Modifier.weight(1f),
                                onClick = onToggleRecord
                            )
                            QuickToolSlot.ID_CAPTURE -> SidebarCompactToolTile(
                                icon = AppIcons.Screenshot,
                                label = "Capture",
                                sublabel = "PNG",
                                active = false,
                                shape = tileShape,
                                modifier = Modifier.weight(1f),
                                onClick = onTakeScreenshot
                            )
                            QuickToolSlot.ID_MUTE -> SidebarCompactToolTile(
                                icon = AppIcons.VolumeOff,
                                label = "Mute",
                                sublabel = if (state.isMuted) "Muted" else "Off",
                                active = state.isMuted,
                                isToggle = true,
                                shape = tileShape,
                                modifier = Modifier.weight(1f),
                                onClick = toggleMute
                            )
                            QuickToolSlot.ID_MAPPING -> SidebarCompactToolTile(
                                icon = AppIcons.Gamepad,
                                label = "Mapping",
                                sublabel = if (state.isMappingEnabled) "Active" else "Off",
                                active = state.isMappingEnabled,
                                isToggle = true,
                                shape = tileShape,
                                modifier = Modifier.weight(1f),
                                onClick = toggleMapping
                            )
                            QuickToolSlot.ID_CROSSHAIR -> SidebarCompactToolTile(
                                icon = AppIcons.Crosshair,
                                label = "Crosshair",
                                sublabel = if (state.crosshairConfig.enabled) "Active" else "Off",
                                active = state.crosshairConfig.enabled,
                                isToggle = true,
                                shape = tileShape,
                                modifier = Modifier.weight(1f),
                                onClick = onToggleCrosshair
                            )
                        }
                    }
                    repeat(3 - rowSlots.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        val mappingSubtitle = remember(state.activeMappingProfileName, state.mappingNodeCount) {
            val nodeCountLabel = if (state.mappingNodeCount == 1) "1 node"
            else String.format(Locale.US, "%d nodes", state.mappingNodeCount)
            String.format(Locale.US, "%s · %s", state.activeMappingProfileName.ifBlank { "Profile 1" }, nodeCountLabel)
        }
        val openMapping = remember(onShowMappingSubPanelChange) { { onShowMappingSubPanelChange(true) } }
        val onEditClick = remember(onEnterMappingEdit) {
            {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onEnterMappingEdit()
            }
        }
        SidebarNavActionRow(
            icon = AppIcons.Gamepad,
            title = "Button Mapping",
            subtitle = mappingSubtitle,
            active = state.isMappingEnabled,
            onBodyClick = openMapping
        ) {
            Box(
                modifier = Modifier
                    .heightIn(min = 32.dp)
                    .clip(CircleShape)
                    .background(colorScheme.primaryContainer)
                    .border(0.7.dp, colorScheme.primary, CircleShape)
                    .clickable(role = Role.Button, onClick = onEditClick)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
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

        val crosshairSubtitle = remember(state.crosshairConfig) {
            val c = state.crosshairConfig
            String.format(
                Locale.US,
                "%s · %ddp · %d%%",
                c.style.label,
                c.sizeDp.roundToInt(),
                (c.opacity * 100f).roundToInt()
            )
        }
        val openCrosshair = remember(onShowCrosshairSubPanelChange) { { onShowCrosshairSubPanelChange(true) } }
        val onCrosshairPillClick = remember(onToggleCrosshair) {
            {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onToggleCrosshair()
            }
        }
        SidebarNavActionRow(
            icon = AppIcons.Crosshair,
            title = "Crosshair",
            subtitle = crosshairSubtitle,
            active = state.crosshairConfig.enabled,
            onBodyClick = openCrosshair
        ) {
            Box(
                modifier = Modifier
                    .heightIn(min = 32.dp)
                    .clip(CircleShape)
                    .background(if (state.crosshairConfig.enabled) colorScheme.primary else colorScheme.primaryContainer)
                    .border(0.7.dp, colorScheme.primary, CircleShape)
                    .clickable(role = Role.Switch, onClick = onCrosshairPillClick)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (state.crosshairConfig.enabled) "ON" else "OFF",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (state.crosshairConfig.enabled) colorScheme.onPrimary else colorScheme.onPrimaryContainer,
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
                val appsCountText = remember(state.shortcutApps.size) {
                    if (state.shortcutApps.size == 1) "1 app"
                    else String.format(Locale.US, "%d apps", state.shortcutApps.size)
                }
                Text(
                    text = appsCountText,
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
                        ShortcutAppChip(app = app, onLaunchFloatingApp = onLaunchFloatingApp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutAppChip(
    app: SidebarShortcutApp,
    onLaunchFloatingApp: (String) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val onClick = remember(app.packageName, onLaunchFloatingApp) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onLaunchFloatingApp(app.packageName)
        }
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(52.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 3.dp, horizontal = 2.dp)
    ) {
        AppIconView(
            packageName = app.packageName,
            modifier = Modifier
                .size(36.dp)
                .clip(MaterialTheme.shapes.medium)
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = app.label,
            fontSize = 9.5.sp,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = CompactTextStyle
        )
    }
}
