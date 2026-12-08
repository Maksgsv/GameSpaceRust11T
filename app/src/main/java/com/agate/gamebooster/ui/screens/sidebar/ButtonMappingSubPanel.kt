package com.agate.gamebooster.ui.screens.sidebar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.mapping.NamedMappingProfile
import com.agate.gamebooster.ui.screens.SidebarControlState
import kotlinx.coroutines.delay
import java.util.Locale

private val ADD_NODE_ROW_PRIMARY = listOf(ActionMode.TOUCH_REMAP, ActionMode.MULTIPLY, ActionMode.SWIPE)
private val ADD_NODE_ROW_SECONDARY = listOf(ActionMode.ORDER, ActionMode.MULTI_TOUCH_MACRO)

private fun formatCountNoun(count: Int, singular: String, plural: String): String =
    if (count == 1) "1 $singular" else String.format(Locale.US, "%d %s", count, plural)

@Composable
internal fun ButtonMappingSubPanel(
    state: SidebarControlState,
    onBack: () -> Unit,
    onRegisterBackHandler: ((() -> Boolean)?) -> Unit,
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

    LaunchedEffect(state.mappingProfiles) {
        val targetId = settingsProfileId
        if (targetId != null && state.mappingProfiles.none { it.id == targetId }) {
            settingsProfileId = null
        }
    }

    DisposableEffect(onRegisterBackHandler) {
        onRegisterBackHandler {
            when {
                settingsProfileId != null -> {
                    settingsProfileId = null
                    true
                }
                showNewProfileInput -> {
                    showNewProfileInput = false
                    true
                }
                else -> false
            }
        }
        onDispose { onRegisterBackHandler(null) }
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

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SidebarSubPanelHeader(
            backLabel = "Back",
            title = "Button Mapping",
            onBack = onBack,
            trailingText = String.format(Locale.US, "%d", state.mappingNodeCount)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val toggleMap = remember(onSetMappingEnabled, state.isMappingEnabled) {
                { onSetMappingEnabled(!state.isMappingEnabled) }
            }
            val editCanvas = remember(onEnterMappingEdit) {
                {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onEnterMappingEdit()
                }
            }
            SidebarSelectableChip(
                title = if (state.isMappingEnabled) "Map: ON" else "Map: OFF",
                selected = state.isMappingEnabled,
                isToggle = true,
                modifier = Modifier.weight(0.9f),
                onClick = toggleMap
            )
            Box(
                modifier = Modifier
                    .weight(1.3f)
                    .height(34.dp)
                    .clickable(role = Role.Button, onClick = editCanvas)
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier.fillMaxSize().clip(CircleShape).background(colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (state.isMappingEditMode) "Editing Canvas..." else "Edit on Screen",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = CompactTextStyle
                    )
                }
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
                        .heightIn(min = 30.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colorScheme.surfaceContainerHigh)
                        .border(0.6.dp, colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            newProfileDraft = String.format(Locale.US, "Profile %d", state.mappingProfiles.size + 1)
                            showNewProfileInput = !showNewProfileInput
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(13.dp))
                    Text("New", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = colorScheme.primary, style = CompactTextStyle)
                }
            }

            if (showNewProfileInput) {
                val trimmed = newProfileDraft.trim()
                val canCreate = trimmed.isNotEmpty()
                val submitNew = {
                    if (canCreate) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onCreateMappingProfile(trimmed)
                        showNewProfileInput = false
                    }
                }
                ProfileNameInputRow(
                    value = newProfileDraft,
                    onValueChange = { if (it.length <= 28) newProfileDraft = it },
                    focusedBorder = true,
                    onSubmit = submitNew
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .alpha(if (canCreate) 1f else 0.4f)
                            .clickable(enabled = canCreate, role = Role.Button, onClick = submitNew),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Check, contentDescription = "Create Profile", tint = colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { showNewProfileInput = false },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel", tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                    }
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
                        key(profile.id) {
                            val isActive = profile.id == state.activeMappingProfileId
                            val nodeCount = if (isActive) state.mappingNodeCount else profile.nodes.size
                            MappingProfileListRow(
                                profile = profile,
                                isActive = isActive,
                                nodeCount = nodeCount,
                                onSelect = onSelectMappingProfile,
                                onOpenSettings = { settingsProfileId = profile.id }
                            )
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SidebarSectionLabel("Add Button")
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                ADD_NODE_ROW_PRIMARY.forEach { mode ->
                    val onAdd = remember(onAddMappingNode, mode) { { onAddMappingNode(mode) } }
                    SidebarSelectableChip(
                        title = "+ ${mode.shortLabel}",
                        selected = false,
                        selectableMode = false,
                        modifier = Modifier.weight(1f),
                        onClick = onAdd
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ADD_NODE_ROW_SECONDARY.forEach { mode ->
                    val onAdd = remember(onAddMappingNode, mode) { { onAddMappingNode(mode) } }
                    SidebarSelectableChip(
                        title = "+ ${mode.shortLabel}",
                        selected = false,
                        selectableMode = false,
                        modifier = Modifier.weight(1f),
                        onClick = onAdd
                    )
                }
                TwoStepConfirmDangerButton(
                    idleLabel = "Clear",
                    confirmLabel = "Confirm?",
                    resetKey = state.activeMappingProfileId,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f).height(34.dp),
                    verticalInset = 4.dp,
                    onConfirm = onClearMappingNodes
                )
            }
        }
    }
}

@Composable
private fun MappingProfileListRow(
    profile: NamedMappingProfile,
    isActive: Boolean,
    nodeCount: Int,
    onSelect: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val onSelectRow = remember(onSelect, profile.id) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onSelect(profile.id)
        }
    }
    val onSettingsClick = remember(onOpenSettings) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onOpenSettings()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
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
            .padding(start = 9.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .selectable(selected = isActive, role = Role.RadioButton, onClick = onSelectRow)
                .padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = profile.name,
                    fontSize = 10.5.sp,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                    color = if (isActive) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                    style = CompactTextStyle
                )
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colorScheme.primary)
                            .padding(horizontal = 4.dp, vertical = 1.5.dp)
                    ) {
                        Text(
                            text = "ACTIVE",
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.onPrimary,
                            maxLines = 1,
                            style = CompactTextStyle
                        )
                    }
                }
            }
            Text(
                text = formatCountNoun(nodeCount, "mapped button", "mapped buttons"),
                fontSize = 9.2.sp,
                color = if (isActive) colorScheme.onSecondaryContainer.copy(alpha = 0.82f)
                else colorScheme.onSurfaceVariant,
                style = CompactTextStyle
            )
        }

        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onSettingsClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                contentDescription = "Settings for ${profile.name}",
                tint = if (isActive) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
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

    val trimmedRename = renameDraft.trim()
    val canRename = trimmedRename.isNotEmpty() && trimmedRename != profile.name.trim()
    val submitRename = {
        if (canRename) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onRenameProfile(profile.id, trimmedRename)
        }
    }

    val nodeSummary = remember(profile.nodes, isActiveProfile, state.mappingNodeCount) {
        when {
            isActiveProfile && state.mappingNodeCount != profile.nodes.size -> {
                val liveText = formatCountNoun(state.mappingNodeCount, "button", "buttons")
                val savedText = formatCountNoun(profile.nodes.size, "button", "buttons")
                "$liveText on screen ($savedText saved — tap Save Layout)"
            }
            profile.nodes.isEmpty() -> "No buttons mapped yet"
            else -> profile.nodes.joinToString(", ") { "${it.label} (${it.mode.shortLabel})" }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SidebarSubPanelHeader(
            backLabel = "Profiles",
            title = "Profile Settings",
            onBack = onBack,
            trailingText = if (isActiveProfile) "ACTIVE" else null,
            trailingColor = colorScheme.primary
        )

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SidebarSectionLabel("Profile Name")
            ProfileNameInputRow(
                value = renameDraft,
                onValueChange = { if (it.length <= 28) renameDraft = it },
                focusedBorder = false,
                onSubmit = submitRename
            ) {
                Box(
                    modifier = Modifier
                        .heightIn(min = 30.dp)
                        .clip(MaterialTheme.shapes.small)
                        .alpha(if (canRename) 1f else 0.45f)
                        .background(colorScheme.primary)
                        .clickable(enabled = canRename, role = Role.Button, onClick = submitRename)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("Rename", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = colorScheme.onPrimary, style = CompactTextStyle)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SidebarSectionLabel("Button Layout")
            Text(
                text = nodeSummary,
                fontSize = 9.5.sp,
                color = colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                val applyProfile = remember(onSelectProfile, profile.id) { { onSelectProfile(profile.id) } }
                val saveLayout = remember(onSaveProfileLayout, profile.id) { { onSaveProfileLayout(profile.id) } }
                SidebarSelectableChip(
                    title = if (isActiveProfile) "Active" else "Apply",
                    selected = isActiveProfile,
                    modifier = Modifier.weight(1f),
                    onClick = applyProfile
                )
                SidebarSelectableChip(
                    title = "Save Layout",
                    selected = false,
                    selectableMode = false,
                    modifier = Modifier.weight(1f),
                    onClick = saveLayout
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            SidebarSectionLabel("Target Preview")
            val togglePreview = remember(onToggleTargetPreview, state.isTargetPreviewEnabled) {
                { onToggleTargetPreview(!state.isTargetPreviewEnabled) }
            }
            SidebarSelectableChip(
                title = if (state.isTargetPreviewEnabled) "Play Targets: Visible" else "Play Targets: Hidden",
                selected = state.isTargetPreviewEnabled,
                isToggle = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = togglePreview
            )
        }

        if (canDelete) {
            val deleteProfile = remember(onDeleteProfile, profile.id) { { onDeleteProfile(profile.id) } }
            TwoStepConfirmDangerButton(
                idleLabel = "Delete Profile",
                confirmLabel = "Tap again to delete",
                icon = Icons.Default.Delete,
                resetKey = profile.id,
                shape = RoundedCornerShape(11.dp),
                modifier = Modifier.fillMaxWidth().height(36.dp),
                onConfirm = deleteProfile
            )
        }
    }
}

@Composable
private fun ProfileNameInputRow(
    value: String,
    onValueChange: (String) -> Unit,
    focusedBorder: Boolean,
    onSubmit: () -> Unit,
    actions: @Composable RowScope.() -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(11.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .clip(shape)
            .background(colorScheme.surfaceContainerLowest)
            .border(
                width = if (focusedBorder) 0.8.dp else 0.6.dp,
                color = if (focusedBorder) colorScheme.primary else colorScheme.outlineVariant,
                shape = shape
            )
            .padding(start = 9.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(
                    text = "Profile name...",
                    color = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    fontSize = 10.5.sp,
                    style = CompactTextStyle
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = CompactTextStyle.copy(
                    color = colorScheme.onSurface,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                cursorBrush = SolidColor(colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSubmit() }),
                modifier = Modifier.fillMaxWidth()
            )
        }
        actions()
    }
}

@Composable
private fun TwoStepConfirmDangerButton(
    idleLabel: String,
    confirmLabel: String,
    resetKey: Any?,
    shape: androidx.compose.ui.graphics.Shape,
    modifier: Modifier = Modifier,
    verticalInset: androidx.compose.ui.unit.Dp = 0.dp,
    icon: ImageVector? = null,
    onConfirm: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var confirmPending by remember(resetKey) { mutableStateOf(false) }

    LaunchedEffect(confirmPending) {
        if (confirmPending) {
            delay(3000L)
            confirmPending = false
        }
    }

    Box(
        modifier = modifier
            .clickable(role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                if (!confirmPending) confirmPending = true
                else {
                    confirmPending = false
                    onConfirm()
                }
            }
            .padding(vertical = verticalInset),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(colorScheme.errorContainer)
                .border(
                    width = if (confirmPending) 1.2.dp else 0.6.dp,
                    color = colorScheme.error,
                    shape = shape
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = colorScheme.onErrorContainer, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(5.dp))
            }
            Text(
                text = if (confirmPending) confirmLabel else idleLabel,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onErrorContainer,
                maxLines = 1,
                style = CompactTextStyle
            )
        }
    }
}
