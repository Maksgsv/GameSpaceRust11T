package com.agate.gamebooster.ui.screens.sidebar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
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
import com.agate.gamebooster.ui.theme.AppIcons
import kotlinx.coroutines.delay
import java.util.Locale

private val ADD_NODE_ROW_PRIMARY = listOf(ActionMode.TOUCH_REMAP, ActionMode.MULTIPLY, ActionMode.SWIPE)
private val ADD_NODE_ROW_SECONDARY = listOf(ActionMode.ORDER, ActionMode.MULTI_TOUCH_MACRO)

private fun formatMappedButtonCount(count: Int): String {
    return if (count == 1) "1 mapped button" else String.format(Locale.US, "%d mapped buttons", count)
}

private fun formatButtonWord(count: Int): String {
    return if (count == 1) "1 button" else String.format(Locale.US, "%d buttons", count)
}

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
    var confirmClearPending by remember { mutableStateOf(false) }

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
        onDispose {
            onRegisterBackHandler(null)
        }
    }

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

    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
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
                text = "Button Mapping",
                color = colorScheme.onSurface,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SidebarSelectableChip(
                title = if (state.isMappingEnabled) "Map: ON" else "Map: OFF",
                selected = state.isMappingEnabled,
                isToggle = true,
                modifier = Modifier.weight(0.9f),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onSetMappingEnabled(!state.isMappingEnabled)
                }
            )
            Box(
                modifier = Modifier
                    .weight(1.3f)
                    .height(34.dp)
                    .clickable(role = Role.Button) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onEnterMappingEdit()
                    }
                    .padding(vertical = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(colorScheme.primary),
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
                            newProfileDraft = String.format(
                                Locale.US,
                                "Profile %d",
                                state.mappingProfiles.size + 1
                            )
                            showNewProfileInput = !showNewProfileInput
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(13.dp)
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
                val trimmedNewName = newProfileDraft.trim()
                val canCreate = trimmedNewName.isNotEmpty()
                val submitNewProfile = {
                    if (canCreate) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onCreateMappingProfile(trimmedNewName)
                        showNewProfileInput = false
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(colorScheme.surfaceContainerLowest)
                        .border(0.8.dp, colorScheme.primary, RoundedCornerShape(11.dp))
                        .padding(start = 9.dp, end = 3.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (newProfileDraft.isEmpty()) {
                            Text(
                                text = "Profile name...",
                                color = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                fontSize = 10.5.sp,
                                style = CompactTextStyle
                            )
                        }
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
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { submitNewProfile() }),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .alpha(if (canCreate) 1f else 0.4f)
                            .clickable(enabled = canCreate, role = Role.Button, onClick = submitNewProfile),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Create Profile",
                            tint = colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { showNewProfileInput = false },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancel",
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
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
                        val isActive = profile.id == state.activeMappingProfileId
                        val nodeCount = if (isActive) state.mappingNodeCount else profile.nodes.size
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
                                    .selectable(
                                        selected = isActive,
                                        role = Role.RadioButton,
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            onSelectMappingProfile(profile.id)
                                        }
                                    )
                                    .padding(vertical = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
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
                                    text = formatMappedButtonCount(nodeCount),
                                    fontSize = 9.2.sp,
                                    color = if (isActive) colorScheme.onSecondaryContainer.copy(alpha = 0.82f) else colorScheme.onSurfaceVariant,
                                    style = CompactTextStyle
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        settingsProfileId = profile.id
                                    },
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
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SidebarSectionLabel("Add Button")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                ADD_NODE_ROW_PRIMARY.forEach { mode ->
                    SidebarSelectableChip(
                        title = "+ ${mode.shortLabel}",
                        selected = false,
                        selectableMode = false,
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
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ADD_NODE_ROW_SECONDARY.forEach { mode ->
                    SidebarSelectableChip(
                        title = "+ ${mode.shortLabel}",
                        selected = false,
                        selectableMode = false,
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
                        .height(34.dp)
                        .clickable(role = Role.Button) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            if (!confirmClearPending) {
                                confirmClearPending = true
                            } else {
                                confirmClearPending = false
                                onClearMappingNodes()
                            }
                        }
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(colorScheme.errorContainer)
                            .border(
                                width = if (confirmClearPending) 1.2.dp else 0.6.dp,
                                color = colorScheme.error,
                                shape = CircleShape
                            ),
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
    var confirmDeletePending by remember(profile.id) { mutableStateOf(false) }

    LaunchedEffect(confirmDeletePending) {
        if (confirmDeletePending) {
            delay(3000L)
            confirmDeletePending = false
        }
    }

    val trimmedRename = renameDraft.trim()
    val canRename = trimmedRename.isNotEmpty() && trimmedRename != profile.name.trim()
    val submitRename = {
        if (canRename) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onRenameProfile(profile.id, trimmedRename)
        }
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
                    text = "Profiles",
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
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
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
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(colorScheme.surfaceContainerLowest)
                    .border(0.6.dp, colorScheme.outlineVariant, RoundedCornerShape(11.dp))
                    .padding(start = 9.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (renameDraft.isEmpty()) {
                        Text(
                            text = "Profile name...",
                            color = colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            fontSize = 10.5.sp,
                            style = CompactTextStyle
                        )
                    }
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
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitRename() }),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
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
            val nodeSummary = when {
                isActiveProfile && state.mappingNodeCount != profile.nodes.size -> {
                    val liveText = formatButtonWord(state.mappingNodeCount)
                    val savedText = formatButtonWord(profile.nodes.size)
                    "$liveText on screen ($savedText saved — tap Save Layout)"
                }
                profile.nodes.isEmpty() -> "No buttons mapped yet"
                else -> profile.nodes.joinToString(", ") { "${it.label} (${it.mode.shortLabel})" }
            }
            Text(
                text = nodeSummary,
                fontSize = 9.5.sp,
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
                    selectableMode = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSaveProfileLayout(profile.id)
                    }
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            SidebarSectionLabel("Target Preview")
            SidebarSelectableChip(
                title = if (state.isTargetPreviewEnabled) "Play Targets: Visible" else "Play Targets: Hidden",
                selected = state.isTargetPreviewEnabled,
                isToggle = true,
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
                    .height(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(colorScheme.errorContainer)
                    .border(
                        width = if (confirmDeletePending) 1.2.dp else 0.6.dp,
                        color = colorScheme.error,
                        shape = RoundedCornerShape(11.dp)
                    )
                    .clickable(role = Role.Button) {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (!confirmDeletePending) {
                            confirmDeletePending = true
                        } else {
                            confirmDeletePending = false
                            onDeleteProfile(profile.id)
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = colorScheme.onErrorContainer,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = if (confirmDeletePending) "Tap again to delete" else "Delete Profile",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onErrorContainer,
                    style = CompactTextStyle
                )
            }
        }
    }
}
