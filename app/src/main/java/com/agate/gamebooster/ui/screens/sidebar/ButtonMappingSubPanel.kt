package com.agate.gamebooster.ui.screens.sidebar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.mapping.NamedMappingProfile
import com.agate.gamebooster.ui.screens.SidebarControlState
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
internal fun ButtonMappingSubPanel(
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
