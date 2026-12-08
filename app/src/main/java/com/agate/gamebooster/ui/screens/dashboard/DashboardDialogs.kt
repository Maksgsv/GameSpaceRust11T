package com.agate.gamebooster.ui.screens.dashboard

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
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
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.ui.components.AppIconView
import com.agate.gamebooster.ui.theme.M3StatusError
import com.agate.gamebooster.ui.theme.M3StatusGreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.Locale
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
