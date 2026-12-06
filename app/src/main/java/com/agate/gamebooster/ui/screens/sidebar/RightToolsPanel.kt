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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.ui.components.AppIconView
import com.agate.gamebooster.ui.screens.SidebarControlState
import com.agate.gamebooster.ui.theme.AppIcons
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

@Composable
internal fun RightToolsPanel(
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
