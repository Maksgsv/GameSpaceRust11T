package com.agate.gamebooster.ui.screens.dashboard

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.crosshair.CrosshairPreviewBox
import com.agate.gamebooster.crosshair.CrosshairStyle
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.QuickToolSlot
import com.agate.gamebooster.model.computeQuickToolTileCorners
import com.agate.gamebooster.ui.components.AppIconView
import com.agate.gamebooster.ui.screens.sidebar.computeSliderValue
import com.agate.gamebooster.ui.theme.AppIcons
import com.agate.gamebooster.ui.theme.M3StatusError
import com.agate.gamebooster.ui.theme.M3StatusGreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.reflect.KProperty1

private const val DIALOG_TAG = "DashboardDialogs"

@Composable
internal fun <T> DashboardStateHolder.collectSlice(
    prop: KProperty1<DashboardUiState, T>
): State<T> {
    val flow = remember(this, prop) { uiState.map { prop.get(it) }.distinctUntilChanged() }
    return flow.collectAsState(initial = prop.get(uiState.value))
}

@Composable
internal fun RootWarningBanner(
    text: String,
    modifier: Modifier = Modifier,
    verticalPadding: Dp = 8.dp
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = colorScheme.errorContainer.copy(alpha = 0.7f),
        border = BorderStroke(0.8.dp, colorScheme.error.copy(alpha = 0.65f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            color = colorScheme.onErrorContainer,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = verticalPadding)
        )
    }
}

@Composable
internal fun ConfirmActionDialog(
    title: String,
    message: String,
    confirmLabel: String,
    confirmColor: Color,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colorScheme.surfaceContainerHigh,
        title = { Text(title, color = colorScheme.onSurface, fontWeight = FontWeight.Bold) },
        text = { Text(message, color = colorScheme.onSurfaceVariant, fontSize = 12.5.sp) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(confirmLabel, color = confirmColor, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = colorScheme.onSurfaceVariant)
            }
        }
    )
}

@Composable
internal fun SelectableOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.small,
    unselectedColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    height: Dp = 38.dp,
    fontSize: TextUnit = 11.sp,
    showCheckIcon: Boolean = false,
    hapticOnSelect: Boolean = false
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    Surface(
        modifier = modifier
            .heightIn(min = height)
            .clip(shape)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = {
                    if (hapticOnSelect) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                }
            ),
        shape = shape,
        color = if (selected) colorScheme.secondaryContainer else unselectedColor,
        border = BorderStroke(
            width = if (selected) 1.dp else 0.5.dp,
            color = if (selected) colorScheme.primary else colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showCheckIcon && selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
            }
            Text(
                text = label,
                fontSize = fontSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colorScheme.onSecondaryContainer else colorScheme.onSurface
            )
        }
    }
}

@Composable
internal fun DashboardModalDialog(
    onDismiss: () -> Unit,
    maxWidth: Dp = 660.dp,
    heightModifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = maxWidth)
                .then(heightModifier)
                .imePadding()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
                content = content
            )
        }
    }
}

@Composable
internal fun SidebarShortcutsDialog(
    onSaveShortcuts: (List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    var allApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isLoading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(reloadNonce) {
        isLoading = true
        loadFailed = false
        try {
            val (sorted, saved) = withContext(Dispatchers.IO) {
                val apps = GameConfigManager.loadLauncherCatalog(appContext)
                val savedSet = GameConfigManager.getSidebarShortcutPackages(appContext).toSet()
                val ordered = apps.sortedWith(
                    compareByDescending<AppEntry> { savedSet.contains(it.packageName) }
                        .thenBy { it.appName.lowercase() }
                )
                ordered to savedSet
            }
            allApps = sorted
            selectedPackages = saved
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(DIALOG_TAG, "Failed loading launcher catalog for shortcuts: ${e.message}")
            loadFailed = true
        } finally {
            isLoading = false
        }
    }

    val footerText = if (selectedPackages.size == 1) "1 shortcut selected"
    else String.format(Locale.US, "%d shortcuts selected", selectedPackages.size)

    val isSelected = remember { { app: AppEntry -> selectedPackages.contains(app.packageName) } }
    val onToggleApp = remember(onSaveShortcuts) {
        { app: AppEntry ->
            val updated = selectedPackages.toMutableSet().apply {
                if (!add(app.packageName)) remove(app.packageName)
            }
            selectedPackages = updated
            onSaveShortcuts(updated.toList())
        }
    }
    val onRetry = remember { { reloadNonce += 1 } }

    AppPickerDialog(
        title = "Floating App Shortcuts",
        apps = allApps,
        isLoading = isLoading,
        loadFailed = loadFailed,
        isSelected = isSelected,
        onToggleApp = onToggleApp,
        onRetryLoad = onRetry,
        footerLabel = footerText,
        onDismiss = onDismiss
    )
}

@Composable
internal fun AddGameDialog(
    onToggleGame: (packageName: String, enabled: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    var allApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(reloadNonce) {
        isLoading = true
        loadFailed = false
        try {
            allApps = withContext(Dispatchers.IO) { GameConfigManager.loadLauncherCatalog(appContext) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(DIALOG_TAG, "Failed loading launcher catalog for library: ${e.message}")
            loadFailed = true
        } finally {
            isLoading = false
        }
    }

    val addedCount = remember(allApps) { allApps.count { it.isAddedToLibrary } }
    val footerText = if (addedCount == 1) "1 game in library"
    else String.format(Locale.US, "%d games in library", addedCount)

    val isSelected = remember { { app: AppEntry -> app.isAddedToLibrary } }
    val onToggleApp = remember(onToggleGame) {
        { app: AppEntry ->
            val nextAdded = !app.isAddedToLibrary
            allApps = allApps.map {
                if (it.packageName == app.packageName) it.copy(isAddedToLibrary = nextAdded) else it
            }
            onToggleGame(app.packageName, nextAdded)
        }
    }
    val onRetry = remember { { reloadNonce += 1 } }

    AppPickerDialog(
        title = "Add to Game Space",
        apps = allApps,
        isLoading = isLoading,
        loadFailed = loadFailed,
        isSelected = isSelected,
        onToggleApp = onToggleApp,
        onRetryLoad = onRetry,
        footerLabel = footerText,
        onDismiss = onDismiss
    )
}

@Composable
private fun AppPickerDialog(
    title: String,
    apps: List<AppEntry>,
    isLoading: Boolean,
    loadFailed: Boolean,
    isSelected: (AppEntry) -> Boolean,
    onToggleApp: (AppEntry) -> Unit,
    onRetryLoad: () -> Unit,
    footerLabel: String?,
    onDismiss: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    var searchQuery by remember { mutableStateOf("") }

    val filteredApps = remember(apps, searchQuery) {
        if (searchQuery.isBlank()) apps
        else apps.filter {
            it.appName.contains(searchQuery, ignoreCase = true) ||
                it.packageName.contains(searchQuery, ignoreCase = true)
        }
    }

    DashboardModalDialog(
        onDismiss = onDismiss,
        maxWidth = 660.dp,
        heightModifier = Modifier.heightIn(max = 340.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            CompactSearchBar(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                cursorColor = colorScheme.primary,
                modifier = Modifier
                    .weight(0.9f, fill = false)
                    .widthIn(max = 250.dp)
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = colorScheme.onSurfaceVariant)
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 8.dp),
            color = colorScheme.outlineVariant,
            thickness = 0.5.dp
        )

        when {
            isLoading -> Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) { CircularProgressIndicator(color = colorScheme.primary) }

            loadFailed -> Column(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "Could not load installed apps.",
                    color = colorScheme.onSurfaceVariant,
                    fontSize = 12.5.sp,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onRetryLoad,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colorScheme.outline)
                ) { Text("Retry", fontSize = 12.sp, color = colorScheme.primary) }
            }

            filteredApps.isEmpty() -> Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (searchQuery.isBlank()) "No launchable apps found."
                    else "No apps match \"${searchQuery.trim()}\".",
                    color = colorScheme.onSurfaceVariant,
                    fontSize = 12.5.sp,
                    textAlign = TextAlign.Center
                )
            }

            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredApps, key = { it.packageName }) { app ->
                    AppPickerRow(
                        app = app,
                        selected = isSelected(app),
                        onToggleApp = onToggleApp
                    )
                }
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
            color = colorScheme.outlineVariant,
            thickness = 0.5.dp
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (footerLabel != null) Arrangement.SpaceBetween else Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (footerLabel != null) {
                Text(text = footerLabel, fontSize = 11.5.sp, color = colorScheme.onSurfaceVariant)
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 40.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp)
            ) { Text("Done", fontSize = 13.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun AppPickerRow(
    app: AppEntry,
    selected: Boolean,
    onToggleApp: (AppEntry) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .clip(MaterialTheme.shapes.medium)
            .toggleable(
                value = selected,
                role = Role.Checkbox,
                onValueChange = { onToggleApp(app) }
            ),
        shape = MaterialTheme.shapes.medium,
        color = colorScheme.surfaceContainer
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIconView(
                packageName = app.packageName,
                modifier = Modifier
                    .size(32.dp)
                    .clip(MaterialTheme.shapes.small)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = app.appName,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                modifier = Modifier.size(24.dp),
                colors = CheckboxDefaults.colors(
                    checkedColor = colorScheme.primary,
                    checkmarkColor = colorScheme.onPrimary
                )
            )
        }
    }
}

@Composable
private fun CompactSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    cursorColor: Color,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val interactionSource = remember { MutableInteractionSource() }
    val textStyle = remember(colorScheme.onSurface) {
        TextStyle(color = colorScheme.onSurface, fontSize = 12.sp)
    }
    val requestFocus = remember(focusRequester) { { focusRequester.requestFocus() } }

    Surface(
        shape = CircleShape,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(0.5.dp, colorScheme.outlineVariant),
        modifier = modifier
            .height(38.dp)
            .clickable(interactionSource = interactionSource, indication = null, onClick = requestFocus)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 12.dp, end = if (query.isNotEmpty()) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(interactionSource = interactionSource, indication = null, onClick = requestFocus),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text("Search apps...", color = colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    textStyle = textStyle,
                    cursorBrush = SolidColor(cursorColor),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            }
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Clear search",
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun AuditDialog(
    report: TelemetryAndBackgroundController.TelemetryVerificationReport,
    isAuditing: Boolean = false,
    onDismiss: () -> Unit,
    onReAudit: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme

    DashboardModalDialog(
        onDismiss = onDismiss,
        maxWidth = 660.dp,
        heightModifier = Modifier.heightIn(max = 330.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Diagnostic Settings Audit",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${report.totalBlocked}/${report.totalChecked} Android diagnostic settings disabled",
                    fontSize = 11.5.sp,
                    color = colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(onClick = onDismiss, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = colorScheme.onSurfaceVariant)
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 8.dp),
            color = colorScheme.outlineVariant,
            thickness = 0.5.dp
        )

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(items = report.items, key = { "${it.category}:${it.target}" }) { item ->
                AuditStatusItem(item.target, item.isBlocked, item.status)
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
            color = colorScheme.outlineVariant,
            thickness = 0.5.dp
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onReAudit,
                enabled = !isAuditing,
                modifier = Modifier.heightIn(min = 40.dp),
                shape = CircleShape,
                border = BorderStroke(1.dp, colorScheme.outline)
            ) {
                Text(
                    text = if (isAuditing) "Auditing..." else "Re-Audit",
                    fontSize = 12.sp,
                    color = colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 40.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary
                )
            ) { Text("Close", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun AuditStatusItem(title: String, isOk: Boolean, status: String = "") {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 11.5.sp,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (status.isNotEmpty()) {
                    Text(text = status, fontSize = 10.sp, color = colorScheme.onSurfaceVariant)
                }
            }
            Icon(
                imageVector = if (isOk) Icons.Default.Check else Icons.Default.Close,
                contentDescription = if (isOk) "Disabled" else "ROM default",
                tint = if (isOk) M3StatusGreen else M3StatusError,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

private fun quickToolIconFor(id: String): ImageVector = when (id) {
    QuickToolSlot.ID_CLEAN_RAM -> AppIcons.CleaningServices
    QuickToolSlot.ID_DND -> AppIcons.DoNotDisturbOn
    QuickToolSlot.ID_RECORD -> AppIcons.FiberManualRecord
    QuickToolSlot.ID_CAPTURE -> AppIcons.Screenshot
    QuickToolSlot.ID_MUTE -> AppIcons.VolumeOff
    QuickToolSlot.ID_MAPPING -> AppIcons.Gamepad
    QuickToolSlot.ID_CROSSHAIR -> AppIcons.Crosshair
    else -> AppIcons.Tune
}

@Composable
internal fun QuickToolsCustomizeDialog(
    tools: List<QuickToolSlot>,
    onUpdateTools: (List<QuickToolSlot>) -> Unit,
    onResetTools: () -> Unit,
    onDismiss: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val normalized = remember(tools) { QuickToolSlot.normalize(tools) }
    val visibleTools = remember(normalized) { normalized.filter { it.visible } }
    val visibleCount = visibleTools.size
    val previewRows = remember(visibleTools) {
        visibleTools.ifEmpty { listOf(QuickToolSlot(QuickToolSlot.ID_CLEAN_RAM, true)) }.chunked(3)
    }

    DashboardModalDialog(
        onDismiss = onDismiss,
        maxWidth = 680.dp,
        heightModifier = Modifier.fillMaxHeight(0.92f),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Customize Right Panel Tools",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Reorder or toggle Quick Tools tiles ($visibleCount of ${normalized.size} visible)",
                    fontSize = 11.sp,
                    color = colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(onClick = onDismiss, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
            color = colorScheme.outlineVariant,
            thickness = 0.5.dp
        )

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Left: Live 3-column Right Panel grid preview
            Column(
                modifier = Modifier
                    .weight(0.92f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Live Right Panel Preview",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = colorScheme.surfaceContainerLowest,
                    border = BorderStroke(0.8.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        previewRows.forEachIndexed { rowIndex, rowSlots ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                rowSlots.forEachIndexed { colIndex, slot ->
                                    val c = computeQuickToolTileCorners(rowIndex, colIndex, previewRows.size, rowSlots.size)
                                    val shape = RoundedCornerShape(
                                        topStart = (c.topStart * 0.78f).dp,
                                        topEnd = (c.topEnd * 0.78f).dp,
                                        bottomEnd = (c.bottomEnd * 0.78f).dp,
                                        bottomStart = (c.bottomStart * 0.78f).dp
                                    )
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(46.dp)
                                            .clip(shape)
                                            .background(colorScheme.surfaceContainerHigh)
                                            .border(0.6.dp, colorScheme.outlineVariant, shape)
                                            .padding(horizontal = 3.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Icon(
                                            imageVector = quickToolIconFor(slot.id),
                                            contentDescription = null,
                                            tint = colorScheme.primary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = QuickToolSlot.labelFor(slot.id),
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                                repeat(3 - rowSlots.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
                Text(
                    text = "At least 1 Quick Tool stays visible. Changes apply live to the in-game sidebar.",
                    fontSize = 10.sp,
                    lineHeight = 13.5.sp,
                    color = colorScheme.onSurfaceVariant
                )
            }

            // Right: Reorderable tool rows
            Column(
                modifier = Modifier
                    .weight(1.22f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                normalized.forEachIndexed { index, slot ->
                    val canMoveUp = index > 0
                    val canMoveDown = index < normalized.lastIndex
                    val canToggleOff = !slot.visible || visibleCount > 1

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (slot.visible) colorScheme.surfaceContainer else colorScheme.surfaceContainerLow,
                        border = BorderStroke(
                            width = if (slot.visible) 0.8.dp else 0.5.dp,
                            color = if (slot.visible) colorScheme.outlineVariant else colorScheme.outlineVariant.copy(alpha = 0.45f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = quickToolIconFor(slot.id),
                                contentDescription = null,
                                tint = if (slot.visible) colorScheme.primary else colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.size(17.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = QuickToolSlot.labelFor(slot.id),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (slot.visible) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = QuickToolSlot.subtitleFor(slot.id),
                                    fontSize = 9.5.sp,
                                    color = colorScheme.onSurfaceVariant.copy(alpha = if (slot.visible) 0.9f else 0.55f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .alpha(if (canMoveUp) 1f else 0.3f)
                                    .background(colorScheme.surfaceContainerHigh)
                                    .clickable(enabled = canMoveUp, role = Role.Button) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onUpdateTools(QuickToolSlot.moveSlot(normalized, index, -1))
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = AppIcons.ArrowUpward,
                                    contentDescription = "Move ${QuickToolSlot.labelFor(slot.id)} up",
                                    tint = colorScheme.onSurface,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .alpha(if (canMoveDown) 1f else 0.3f)
                                    .background(colorScheme.surfaceContainerHigh)
                                    .clickable(enabled = canMoveDown, role = Role.Button) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onUpdateTools(QuickToolSlot.moveSlot(normalized, index, +1))
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = AppIcons.ArrowDownward,
                                    contentDescription = "Move ${QuickToolSlot.labelFor(slot.id)} down",
                                    tint = colorScheme.onSurface,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Switch(
                                checked = slot.visible,
                                enabled = canToggleOff,
                                onCheckedChange = { next ->
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onUpdateTools(QuickToolSlot.toggleSlotVisible(normalized, slot.id, next))
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = colorScheme.onPrimary,
                                    checkedTrackColor = colorScheme.primary,
                                    uncheckedThumbColor = colorScheme.outline,
                                    uncheckedTrackColor = colorScheme.surfaceContainerHighest
                                )
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
            color = colorScheme.outlineVariant,
            thickness = 0.5.dp
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onResetTools()
                },
                modifier = Modifier.height(38.dp),
                shape = CircleShape,
                border = BorderStroke(1.dp, colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
            ) {
                Text("Reset Default", fontSize = 12.sp, color = colorScheme.primary)
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier.height(38.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp)
            ) {
                Text("Done", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun CrosshairSettingsDialog(
    config: CrosshairConfig,
    onUpdateConfig: (CrosshairConfig) -> Unit,
    onDismiss: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val normalized = remember(config) { config.normalized() }
    val currentConfig by rememberUpdatedState(normalized)

    DashboardModalDialog(
        onDismiss = onDismiss,
        maxWidth = 680.dp,
        heightModifier = Modifier.fillMaxHeight(0.94f),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Crosshair Overlay Settings",
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (normalized.enabled) {
                        "Active · ${normalized.style.label} · ${normalized.sizeDp.roundToInt()}dp · Zero-touch passthrough"
                    } else {
                        "Disabled · Toggle on to display center aim reticle in-game"
                    },
                    fontSize = 11.sp,
                    color = if (normalized.enabled) colorScheme.primary else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(onClick = onDismiss, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Close", tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
            color = colorScheme.outlineVariant,
            thickness = 0.5.dp
        )

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Left: Live Preview, Enable Switch, Style Chips, Color Swatches
            Column(
                modifier = Modifier
                    .weight(0.96f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CrosshairPreviewBox(
                    config = normalized,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(142.dp)
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colorScheme.surfaceContainer,
                    border = BorderStroke(
                        width = if (normalized.enabled) 1.dp else 0.6.dp,
                        color = if (normalized.enabled) colorScheme.primary else colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .toggleable(
                            value = normalized.enabled,
                            role = Role.Switch,
                            onValueChange = { next ->
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onUpdateConfig(currentConfig.copy(enabled = next))
                            }
                        )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Enable Crosshair Overlay",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onSurface
                        )
                        Switch(
                            checked = normalized.enabled,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = colorScheme.onPrimary,
                                checkedTrackColor = colorScheme.primary,
                                uncheckedThumbColor = colorScheme.outline,
                                uncheckedTrackColor = colorScheme.surfaceContainerHighest
                            )
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Style", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        CrosshairStyle.entries.forEach { style ->
                            SelectableOptionChip(
                                label = style.label,
                                selected = normalized.style == style,
                                onClick = { onUpdateConfig(currentConfig.copy(style = style)) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(9.dp),
                                unselectedColor = colorScheme.surfaceContainer,
                                height = 34.dp,
                                fontSize = 10.sp,
                                hapticOnSelect = true
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Reticle Color", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CrosshairConfig.COLOR_PRESETS.forEach { (name, argb) ->
                            val selected = normalized.colorArgb == argb
                            val swatch = Color(argb)
                            val checkTint = if (swatch.luminance() > 0.5f) Color.Black else Color.White
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) colorScheme.onSurface else colorScheme.outlineVariant,
                                        shape = CircleShape
                                    )
                                    .semantics { contentDescription = "Color $name" }
                                    .clickable(role = Role.RadioButton) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onUpdateConfig(currentConfig.copy(colorArgb = argb))
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = checkTint,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Right: Precision Sliders (Size, Thickness, Opacity, Offset X, Offset Y + Center)
            Column(
                modifier = Modifier
                    .weight(1.04f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colorScheme.surfaceContainer,
                    border = BorderStroke(0.6.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DialogStepSliderRow(
                            label = "Size",
                            value = normalized.sizeDp,
                            range = CrosshairConfig.MIN_SIZE_DP..CrosshairConfig.MAX_SIZE_DP,
                            step = 1f,
                            valueText = String.format(Locale.US, "%d dp", normalized.sizeDp.roundToInt()),
                            onValueChange = { onUpdateConfig(currentConfig.copy(sizeDp = it)) }
                        )
                        DialogStepSliderRow(
                            label = "Thickness",
                            value = normalized.thicknessDp,
                            range = CrosshairConfig.MIN_THICKNESS_DP..CrosshairConfig.MAX_THICKNESS_DP,
                            step = 0.5f,
                            valueText = String.format(Locale.US, "%.1f dp", normalized.thicknessDp),
                            onValueChange = { onUpdateConfig(currentConfig.copy(thicknessDp = it)) }
                        )
                        DialogStepSliderRow(
                            label = "Opacity",
                            value = normalized.opacity,
                            range = CrosshairConfig.MIN_OPACITY..CrosshairConfig.MAX_OPACITY,
                            step = 0.05f,
                            valueText = String.format(Locale.US, "%d%%", (normalized.opacity * 100f).roundToInt()),
                            onValueChange = { onUpdateConfig(currentConfig.copy(opacity = it)) }
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colorScheme.surfaceContainer,
                    border = BorderStroke(0.6.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val hasOffset = abs(normalized.offsetXDp) > 0.25f || abs(normalized.offsetYDp) > 0.25f
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Screen Center Offset",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onUpdateConfig(currentConfig.centered())
                                },
                                enabled = hasOffset,
                                modifier = Modifier.height(28.dp),
                                shape = CircleShape,
                                border = BorderStroke(0.8.dp, if (hasOffset) colorScheme.primary else colorScheme.outlineVariant),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                            ) {
                                Text("Center", fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        DialogStepSliderRow(
                            label = "Offset X",
                            value = normalized.offsetXDp,
                            range = CrosshairConfig.MIN_OFFSET_DP..CrosshairConfig.MAX_OFFSET_DP,
                            step = 1f,
                            valueText = String.format(Locale.US, "%+d dp", normalized.offsetXDp.roundToInt()),
                            onValueChange = { onUpdateConfig(currentConfig.copy(offsetXDp = it)) }
                        )
                        DialogStepSliderRow(
                            label = "Offset Y",
                            value = normalized.offsetYDp,
                            range = CrosshairConfig.MIN_OFFSET_DP..CrosshairConfig.MAX_OFFSET_DP,
                            step = 1f,
                            valueText = String.format(Locale.US, "%+d dp", normalized.offsetYDp.roundToInt()),
                            onValueChange = { onUpdateConfig(currentConfig.copy(offsetYDp = it)) }
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 6.dp),
            color = colorScheme.outlineVariant,
            thickness = 0.5.dp
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onUpdateConfig(CrosshairConfig.defaultConfig().copy(enabled = currentConfig.enabled))
                },
                modifier = Modifier.height(38.dp),
                shape = CircleShape,
                border = BorderStroke(1.dp, colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
            ) {
                Text("Reset Default", fontSize = 12.sp, color = colorScheme.primary)
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier.height(38.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp)
            ) {
                Text("Done", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun DialogStepSliderRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    valueText: String,
    onValueChange: (Float) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val span = (range.endInclusive - range.start).coerceAtLeast(0.001f)
    val clamped = if (value.isFinite()) value.coerceIn(range.start, range.endInclusive) else range.start
    val fraction = ((clamped - range.start) / span).coerceIn(0f, 1f)
    val currentVal by rememberUpdatedState(clamped)
    val currentOnChange by rememberUpdatedState(onValueChange)

    fun snap(raw: Float): Float {
        if (!raw.isFinite()) return range.start
        val safe = raw.coerceIn(range.start, range.endInclusive)
        if (step <= 0f) return safe
        val idx = ((safe - range.start) / step).roundToInt()
        return (range.start + idx * step).coerceIn(range.start, range.endInclusive)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = valueText
                progressBarRangeInfo = ProgressBarRangeInfo(current = clamped, range = range)
                setProgress { target ->
                    if (!target.isFinite()) return@setProgress false
                    currentOnChange(snap(target))
                    true
                }
            },
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = colorScheme.onSurface)
            Text(
                text = valueText,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = colorScheme.primary,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
                .pointerInput(range, step) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        var last = currentVal
                        val first = snap(computeSliderValue(down.position.x, widthPx, range))
                        if (first != last) {
                            last = first
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            currentOnChange(first)
                        }
                        horizontalDrag(down.id) { change ->
                            change.consume()
                            val next = snap(computeSliderValue(change.position.x, widthPx, range))
                            if (next != last) {
                                last = next
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnChange(next)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            val thumbSize = 14.dp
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
                    .width(thumbOffsetDp + (thumbSize / 2))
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
    }
}
