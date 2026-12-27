package com.agate.gamebooster.ui.screens.dashboard

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.service.LiveLogger
import com.agate.gamebooster.ui.theme.AppIcons
import com.agate.gamebooster.ui.theme.ColorPaletteMode
import com.agate.gamebooster.ui.theme.M3StatusAmber
import com.agate.gamebooster.ui.theme.ThemeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val SIDEBAR_EDGE_OPTIONS = listOf("left" to "Left Edge", "right" to "Right Edge")

@Immutable
private data class RamCleanerSlice(
    val availableRamMb: Long,
    val lastReclaimedMb: Long,
    val hasCleanedRam: Boolean,
    val isCleaning: Boolean,
    val isRootGranted: Boolean?
)

@Composable
internal fun SettingsTab(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    var showLegacyRepairDialog by remember { mutableStateOf(false) }

    if (showLegacyRepairDialog) {
        ConfirmActionDialog(
            title = "Restore Diagnostic Settings?",
            message = "Deletes modified diagnostic global/secure settings keys so Android restores default ROM behavior.",
            confirmLabel = "Restore Defaults",
            confirmColor = colorScheme.error,
            onConfirm = {
                showLegacyRepairDialog = false
                stateHolder.repairLegacyTelemetry()
            },
            onDismiss = { showLegacyRepairDialog = false }
        )
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Appearance & theme", color = colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            ColorPaletteCard()
            FloatingSidebarCard(stateHolder = stateHolder)
            LiveLogsCard()
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Kernel & system defaults", color = colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            SettingsRootWarningBanner(stateHolder = stateHolder)
            KernelSystemDefaultsCard(stateHolder = stateHolder)
            RamCleanerCard(stateHolder = stateHolder)
            DiagnosticsActionsRow(
                stateHolder = stateHolder,
                onRequestLegacyRepair = { showLegacyRepairDialog = true }
            )
        }
    }
}

@Composable
private fun ColorPaletteCard() {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val colorScheme = MaterialTheme.colorScheme
    val dynamicSupported = remember { ThemeManager.isDynamicColorSupported() }
    val modeRows = remember(dynamicSupported) {
        buildList {
            if (dynamicSupported) add(ColorPaletteMode.SYSTEM to "System")
            add(ColorPaletteMode.EMERALD to "Emerald")
            add(ColorPaletteMode.CYAN to "Cyan")
            add(ColorPaletteMode.CRIMSON to "Crimson")
            add(ColorPaletteMode.AMETHYST to "Violet")
            add(ColorPaletteMode.AMBER to "Amber")
        }.chunked(3)
    }
    val activeMode = if (ThemeManager.currentColorMode == ColorPaletteMode.SYSTEM && !dynamicSupported) {
        ColorPaletteMode.EMERALD
    } else {
        ThemeManager.currentColorMode
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text("Color Palette", color = colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (dynamicSupported) "System dynamic color or Material 3 preset theme"
                else "Material 3 dark preset theme",
                color = colorScheme.onSurfaceVariant,
                fontSize = 11.sp
            )
            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                modeRows.forEach { rowModes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowModes.forEach { (mode, name) ->
                            val onSelect = remember(appContext, mode) {
                                {
                                    if (ThemeManager.setColorMode(appContext, mode)) {
                                        FloatingOverlayService.refreshTheme()
                                    } else {
                                        Toast.makeText(appContext, "Could not save theme", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                            SelectableOptionChip(
                                label = name,
                                selected = activeMode == mode,
                                onClick = onSelect,
                                modifier = Modifier.weight(1f),
                                showCheckIcon = true
                            )
                        }
                        repeat(3 - rowModes.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FloatingSidebarCard(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val sidebarEdgeSide by stateHolder.collectSlice(DashboardUiState::sidebarEdgeSide)
    val sidebarShortcutCount by stateHolder.collectSlice(DashboardUiState::sidebarShortcutCount)
    val rightPanelTools by stateHolder.collectSlice(DashboardUiState::rightPanelTools)
    val crosshairConfig by stateHolder.collectSlice(DashboardUiState::crosshairConfig)
    val shortcutLabel = remember(sidebarShortcutCount) {
        String.format(Locale.US, "Floating App Shortcuts (%d)", sidebarShortcutCount)
    }
    val visibleToolsCount = remember(rightPanelTools) { rightPanelTools.count { it.visible } }
    val quickToolsLabel = remember(visibleToolsCount, rightPanelTools.size) {
        String.format(Locale.US, "Customize Right Panel Tools (%d/%d)", visibleToolsCount, rightPanelTools.size)
    }
    val crosshairLabel = remember(crosshairConfig.enabled, crosshairConfig.style) {
        if (crosshairConfig.enabled) {
            String.format(Locale.US, "Crosshair Overlay Settings · ON (%s)", crosshairConfig.style.label)
        } else {
            "Crosshair Overlay Settings · Off"
        }
    }
    val onOpenShortcuts = remember(stateHolder) { { stateHolder.setShortcutsDialogOpen(true) } }
    val onOpenQuickTools = remember(stateHolder) { { stateHolder.setQuickToolsDialogOpen(true) } }
    val onOpenCrosshair = remember(stateHolder) { { stateHolder.setCrosshairDialogOpen(true) } }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Floating Sidebar", color = colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "Edge handle side, Right Panel layout, Crosshair & floating apps",
                color = colorScheme.onSurfaceVariant,
                fontSize = 11.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SIDEBAR_EDGE_OPTIONS.forEach { (side, label) ->
                    val onSelect = remember(stateHolder, side) { { stateHolder.selectSidebarEdge(side) } }
                    SelectableOptionChip(
                        label = label,
                        selected = sidebarEdgeSide == side,
                        onClick = onSelect,
                        modifier = Modifier.weight(1f),
                        fontSize = 11.5.sp
                    )
                }
            }
            OutlinedButton(
                onClick = onOpenShortcuts,
                modifier = Modifier.fillMaxWidth().height(42.dp),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
            ) {
                Icon(AppIcons.Apps, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(shortcutLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onOpenQuickTools,
                modifier = Modifier.fillMaxWidth().height(42.dp),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, colorScheme.outline),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
            ) {
                Icon(AppIcons.DashboardCustomize, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(quickToolsLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = onOpenCrosshair,
                modifier = Modifier.fillMaxWidth().height(42.dp),
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(
                    width = if (crosshairConfig.enabled) 1.2.dp else 1.dp,
                    color = if (crosshairConfig.enabled) colorScheme.primary else colorScheme.outline
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
            ) {
                Icon(AppIcons.Crosshair, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(crosshairLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SettingsRootWarningBanner(stateHolder: DashboardStateHolder) {
    val isRootGranted by stateHolder.collectSlice(DashboardUiState::isRootGranted)
    if (isRootGranted == false) {
        RootWarningBanner(
            text = "Root access unavailable — kernel bypasses, RAM cleaner, and OS diagnostic controls are disabled."
        )
    }
}

@Composable
private fun KernelSystemDefaultsCard(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val isRootGranted by stateHolder.collectSlice(DashboardUiState::isRootGranted)
    val rootAvailable = isRootGranted != false
    val dividerColor = colorScheme.outlineVariant

    Surface(
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, dividerColor.copy(alpha = 0.5f))
    ) {
        Column {
            val isCpuLock by stateHolder.collectSlice(DashboardUiState::isGlobalCpuLockEnabled)
            GroupedSettingRow(
                title = "Default 3.0GHz Clockspeed Lock",
                subtitle = "Fallback for games without a saved profile (locks Prime CPU core to 3.0GHz)",
                isChecked = isCpuLock,
                enabled = rootAvailable,
                onCheckedChange = stateHolder::toggleGlobalCpuLock
            )
            SettingDivider(dividerColor)

            val isBypass by stateHolder.collectSlice(DashboardUiState::isGlobalBypassEnabled)
            GroupedSettingRow(
                title = "Default Charge-Stop Protection",
                subtitle = "Fallback for games without a saved profile (stops charging above battery floor)",
                isChecked = isBypass,
                enabled = rootAvailable,
                onCheckedChange = stateHolder::toggleGlobalBypass
            )
            SettingDivider(dividerColor)

            val isThermalBypass by stateHolder.collectSlice(DashboardUiState::isThermalBypassEnabled)
            GroupedSettingRow(
                title = "Disable Thermal",
                subtitle = if (isThermalBypass) {
                    "Thermal daemons & PPM throttle disabled during games (no auto heat cutoff)"
                } else {
                    "Toggle off to keep stock thermal throttling active"
                },
                subtitleColor = if (isThermalBypass && rootAvailable) M3StatusAmber else null,
                isChecked = isThermalBypass,
                enabled = rootAvailable,
                onCheckedChange = stateHolder::toggleThermalBypass
            )
            SettingDivider(dividerColor)

            FloatingSidebarToggleRow(stateHolder = stateHolder)
            SettingDivider(dividerColor)

            val isTelemetryShield by stateHolder.collectSlice(DashboardUiState::isTelemetryShieldEnabled)
            GroupedSettingRow(
                title = "Diagnostics Opt-Out",
                subtitle = "Turns off non-essential OS usage & crash diagnostic reporting",
                isChecked = isTelemetryShield,
                enabled = isRootGranted == true,
                onCheckedChange = stateHolder::toggleTelemetryShield
            )
        }
    }
}

@Composable
private fun LiveLogsCard() {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val colorScheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val enabled by LiveLogger.enabledFlow.collectAsState()
    val rev by LiveLogger.revisionFlow.collectAsState()
    var tailText by remember { mutableStateOf("") }
    var totalKb by remember { mutableStateOf(0L) }
    var capturing by remember { mutableStateOf(false) }
    var captureStatus by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(rev) {
        val (tail, kb) = withContext(Dispatchers.IO) {
            LiveLogger.readTail(8) to (LiveLogger.totalBytes() / 1024L)
        }
        tailText = tail
        totalKb = kb
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .toggleable(
                        value = enabled,
                        role = Role.Switch,
                        onValueChange = {
                            if (!LiveLogger.setEnabled(appContext, it)) {
                                Toast.makeText(appContext, "Could not save logging setting", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Live Logs & Capture", color = colorScheme.onSurface, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = captureStatus ?: "Android/data/com.agate.gamebooster/files/logs · ${totalKb} KB",
                        color = if (captureStatus != null) colorScheme.primary else colorScheme.onSurfaceVariant,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = enabled,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colorScheme.onPrimary,
                        checkedTrackColor = colorScheme.primary,
                        uncheckedThumbColor = colorScheme.outline,
                        uncheckedTrackColor = colorScheme.surfaceContainerHighest
                    )
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsActionButton(
                    icon = AppIcons.FiberManualRecord,
                    label = if (capturing) "Capturing..." else "Capture File",
                    tint = colorScheme.primary,
                    enabled = !capturing,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        capturing = true
                        scope.launch {
                            val file = withContext(Dispatchers.IO) { LiveLogger.captureBundle(appContext) }
                            captureStatus = if (file != null) "Saved: ${file.name}" else "Capture failed"
                            capturing = false
                        }
                    }
                )
                SettingsActionButton(
                    icon = AppIcons.DeleteOutline,
                    label = "Clear",
                    tint = colorScheme.onSurfaceVariant,
                    enabled = !capturing,
                    modifier = Modifier.weight(0.65f),
                    onClick = {
                        captureStatus = null
                        scope.launch(Dispatchers.IO) { LiveLogger.clearLogs() }
                    }
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = colorScheme.surfaceContainerLowest,
                border = BorderStroke(0.5.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Text(
                    text = tailText.ifEmpty { "No live logs yet." },
                    fontSize = 9.5.sp,
                    lineHeight = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(8.dp)
                )
            }
        }
    }
}

@Composable
private fun FloatingSidebarToggleRow(stateHolder: DashboardStateHolder) {
    val isGlobalHudEnabled by FloatingOverlayService.isRunningFlow.collectAsState()
    GroupedSettingRow(
        title = "In-Game Floating Sidebar",
        subtitle = "Dual-panel sidebar with live FPS, hardware controls & tools",
        isChecked = isGlobalHudEnabled,
        enabled = true,
        onCheckedChange = stateHolder::toggleGlobalHud
    )
}

@Composable
private fun SettingDivider(color: Color) {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = color,
        thickness = 0.5.dp
    )
}

@Composable
private fun RamCleanerCard(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val slice by stateHolder.collectSlice {
        RamCleanerSlice(it.availableRamMb, it.lastReclaimedMb, it.hasCleanedRam, it.isCleaning, it.isRootGranted)
    }

    val ramStatus = remember(slice.availableRamMb, slice.lastReclaimedMb, slice.hasCleanedRam) {
        val ramLabel = if (slice.availableRamMb > 0L) "${slice.availableRamMb}MB" else "--"
        when {
            slice.lastReclaimedMb > 0L -> "Reclaimed ${slice.lastReclaimedMb}MB · Available $ramLabel"
            slice.hasCleanedRam -> "Already optimal (0MB reclaimed) · Available $ramLabel"
            else -> "Available RAM: $ramLabel"
        }
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Background RAM Cleaner", fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = colorScheme.onSurface)
                Text(ramStatus, fontSize = 11.sp, color = colorScheme.primary)
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = stateHolder::cleanBackgroundApps,
                enabled = !slice.isCleaning && slice.isRootGranted == true,
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 40.dp)
            ) {
                Text(
                    text = if (slice.isCleaning) "Cleaning..." else "Clean RAM",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsActionsRow(
    stateHolder: DashboardStateHolder,
    onRequestLegacyRepair: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val isRootGranted by stateHolder.collectSlice(DashboardUiState::isRootGranted)
    val isAuditing by stateHolder.collectSlice(DashboardUiState::isAuditingTelemetry)
    val rootReady = isRootGranted == true

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SettingsActionButton(
            icon = AppIcons.VerifiedUser,
            label = if (isAuditing) "Auditing..." else "Verify Diagnostic Flags",
            tint = colorScheme.primary,
            enabled = !isAuditing && rootReady,
            modifier = Modifier.weight(1f),
            onClick = stateHolder::auditTelemetry
        )
        SettingsActionButton(
            icon = AppIcons.Restore,
            label = "Restore Legacy System Settings",
            tint = colorScheme.tertiary,
            enabled = rootReady,
            modifier = Modifier.weight(1f),
            onClick = onRequestLegacyRepair
        )
    }
}

@Composable
private fun SettingsActionButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(44.dp),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = label,
            fontSize = 10.5.sp,
            lineHeight = 12.sp,
            color = tint,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}

@Composable
private fun GroupedSettingRow(
    title: String,
    subtitle: String,
    isChecked: Boolean,
    enabled: Boolean = true,
    subtitleColor: Color? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val onValueChange = remember(onCheckedChange) {
        { next: Boolean ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onCheckedChange(next)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.52f)
            .toggleable(
                value = isChecked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onValueChange
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colorScheme.onSurface)
            Text(
                text = subtitle,
                fontSize = 10.5.sp,
                color = subtitleColor ?: colorScheme.onSurfaceVariant,
                lineHeight = 14.sp
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(
            checked = isChecked,
            enabled = enabled,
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
