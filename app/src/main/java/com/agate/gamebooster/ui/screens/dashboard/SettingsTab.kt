package com.agate.gamebooster.ui.screens.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.ui.theme.AppIcons
import com.agate.gamebooster.ui.theme.ColorPaletteMode
import com.agate.gamebooster.ui.theme.M3StatusAmber
import com.agate.gamebooster.ui.theme.ThemeManager
import java.util.Locale

private val SIDEBAR_EDGE_OPTIONS = listOf("left" to "Left Edge", "right" to "Right Edge")

@Composable
internal fun SettingsTab(
    isRootGranted: Boolean?,
    isGlobalCpuLockEnabled: Boolean,
    onToggleGlobalCpuLock: (Boolean) -> Unit,
    isGlobalBypassEnabled: Boolean,
    onToggleGlobalBypass: (Boolean) -> Unit,
    isGlobalHudEnabled: Boolean,
    onToggleGlobalHud: (Boolean) -> Unit,
    sidebarEdgeSide: String,
    onSelectSidebarEdge: (String) -> Unit,
    sidebarShortcutCount: Int,
    onCustomizeSidebarShortcuts: () -> Unit,
    isTelemetryShieldEnabled: Boolean,
    onToggleTelemetryShield: (Boolean) -> Unit,
    isThermalBypassEnabled: Boolean,
    onToggleThermalBypass: (Boolean) -> Unit,
    onRepairLegacyTelemetry: () -> Unit,
    availableRamMb: Long,
    lastReclaimedMb: Long,
    hasCleanedRam: Boolean,
    isCleaning: Boolean,
    onCleanBackgroundApps: () -> Unit,
    isAuditing: Boolean,
    onAuditTelemetry: () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val dynamicSupported = remember { ThemeManager.isDynamicColorSupported() }
    val rootAvailable = isRootGranted != false
    var showThermalBypassConfirm by remember { mutableStateOf(false) }

    if (showThermalBypassConfirm) {
        AlertDialog(
            onDismissRequest = { showThermalBypassConfirm = false },
            containerColor = colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    "Enable Thermal Throttling Bypass?",
                    color = colorScheme.onSurface,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    "Pauses userspace thermal daemons during active game sessions to sustain peak clocks. " +
                        "This increases SoC and battery heat. Configure safe cutoffs in the Tuning tab — " +
                        "the hardware watchdog still reverts tuning if cutoffs are exceeded.",
                    color = colorScheme.onSurfaceVariant,
                    fontSize = 12.5.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showThermalBypassConfirm = false
                    onToggleThermalBypass(true)
                }) {
                    Text("Enable Bypass", color = M3StatusAmber, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showThermalBypassConfirm = false }) {
                    Text("Cancel", color = colorScheme.onSurfaceVariant)
                }
            }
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
            Text(
                text = "Appearance & theme",
                color = colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Color Palette",
                        color = colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (dynamicSupported) {
                            "System dynamic color or Material 3 preset theme"
                        } else {
                            "Material 3 dark preset theme"
                        },
                        color = colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    val modes = remember(dynamicSupported) {
                        buildList {
                            if (dynamicSupported) add(ColorPaletteMode.SYSTEM to "System")
                            add(ColorPaletteMode.EMERALD to "Emerald")
                            add(ColorPaletteMode.CYAN to "Cyan")
                            add(ColorPaletteMode.CRIMSON to "Crimson")
                            add(ColorPaletteMode.AMETHYST to "Violet")
                            add(ColorPaletteMode.AMBER to "Amber")
                        }
                    }
                    val activeMode = remember(ThemeManager.currentColorMode, dynamicSupported) {
                        if (ThemeManager.currentColorMode == ColorPaletteMode.SYSTEM && !dynamicSupported) {
                            ColorPaletteMode.EMERALD
                        } else {
                            ThemeManager.currentColorMode
                        }
                    }
                    Column(
                        modifier = Modifier.selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        modes.chunked(3).forEach { rowModes ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowModes.forEach { (mode, name) ->
                                    val isSelected = activeMode == mode
                                    Surface(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 38.dp)
                                            .clip(MaterialTheme.shapes.small)
                                            .selectable(
                                                selected = isSelected,
                                                role = Role.RadioButton,
                                                onClick = {
                                                    ThemeManager.setColorMode(context, mode)
                                                    FloatingOverlayService.refreshTheme()
                                                }
                                            ),
                                        shape = MaterialTheme.shapes.small,
                                        color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh,
                                        border = BorderStroke(
                                            width = if (isSelected) 1.dp else 0.5.dp,
                                            color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                                Spacer(modifier = Modifier.width(3.dp))
                                            }
                                            Text(
                                                text = name,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                                repeat(3 - rowModes.size) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Floating Sidebar",
                        color = colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Edge trigger handle side & Right Panel floating apps",
                        color = colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SIDEBAR_EDGE_OPTIONS.forEach { (side, label) ->
                            val isSelected = sidebarEdgeSide == side
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 38.dp)
                                    .clip(MaterialTheme.shapes.small)
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = { onSelectSidebarEdge(side) }
                                    ),
                                shape = MaterialTheme.shapes.small,
                                color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    width = if (isSelected) 1.dp else 0.5.dp,
                                    color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                )
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = onCustomizeSidebarShortcuts,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp),
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, colorScheme.outline),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Apps,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = String.format(Locale.US, "Floating App Shortcuts (%d)", sidebarShortcutCount),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.primary
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Kernel & system defaults",
                color = colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            if (isRootGranted == false) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = colorScheme.errorContainer.copy(alpha = 0.7f),
                    border = BorderStroke(0.8.dp, colorScheme.error.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Root access unavailable — kernel bypasses, RAM cleaner, and OS diagnostic controls are disabled.",
                        color = colorScheme.onErrorContainer,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Column {
                    GroupedSettingRow(
                        title = "Default 3.0GHz Clockspeed Lock",
                        subtitle = "Fallback for games without a saved profile (locks Prime CPU core to 3.0GHz)",
                        isChecked = isGlobalCpuLockEnabled,
                        enabled = rootAvailable,
                        onCheckedChange = onToggleGlobalCpuLock
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Default Charge-Stop Protection",
                        subtitle = "Fallback for games without a saved profile (stops charging above battery floor)",
                        isChecked = isGlobalBypassEnabled,
                        enabled = rootAvailable,
                        onCheckedChange = onToggleGlobalBypass
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Thermal Throttling Bypass",
                        subtitle = if (isThermalBypassEnabled) {
                            "Caution: pauses thermal daemons during games (bounded by Tuning cutoffs)"
                        } else {
                            "Temporarily pauses userspace thermal daemons during game sessions"
                        },
                        subtitleColor = if (isThermalBypassEnabled && rootAvailable) M3StatusAmber else null,
                        isChecked = isThermalBypassEnabled,
                        enabled = rootAvailable,
                        onCheckedChange = { enable ->
                            if (enable) {
                                showThermalBypassConfirm = true
                            } else {
                                onToggleThermalBypass(false)
                            }
                        }
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "In-Game Floating Sidebar",
                        subtitle = "Dual-panel sidebar with live FPS, hardware controls & tools",
                        isChecked = isGlobalHudEnabled,
                        enabled = true,
                        onCheckedChange = onToggleGlobalHud
                    )
                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Diagnostics Opt-Out",
                        subtitle = "Turns off non-essential OS usage & crash diagnostic reporting",
                        isChecked = isTelemetryShieldEnabled,
                        enabled = isRootGranted == true,
                        onCheckedChange = onToggleTelemetryShield
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                val ramLabel = if (availableRamMb > 0L) "${availableRamMb}MB" else "--"
                val ramStatus = when {
                    lastReclaimedMb > 0L -> "Reclaimed ${lastReclaimedMb}MB · Available $ramLabel"
                    hasCleanedRam -> "Already optimal (0MB reclaimed) · Available $ramLabel"
                    else -> "Available RAM: $ramLabel"
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Background RAM Cleaner",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.onSurface
                        )
                        Text(
                            text = ramStatus,
                            fontSize = 11.sp,
                            color = colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onCleanBackgroundApps,
                        enabled = !isCleaning && isRootGranted == true,
                        shape = MaterialTheme.shapes.medium,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.primary,
                            contentColor = colorScheme.onPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        modifier = Modifier.heightIn(min = 40.dp)
                    ) {
                        Text(
                            if (isCleaning) "Cleaning..." else "Clean RAM",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            var showLegacyRepairDialog by remember { mutableStateOf(false) }
            if (showLegacyRepairDialog) {
                AlertDialog(
                    onDismissRequest = { showLegacyRepairDialog = false },
                    containerColor = colorScheme.surfaceContainerHigh,
                    title = { Text("Restore Diagnostic Settings?", color = colorScheme.onSurface, fontWeight = FontWeight.Bold) },
                    text = {
                        Text(
                            "Deletes modified diagnostic global/secure settings keys so Android restores default ROM behavior.",
                            color = colorScheme.onSurfaceVariant,
                            fontSize = 12.5.sp
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            showLegacyRepairDialog = false
                            onRepairLegacyTelemetry()
                        }) {
                            Text("Restore Defaults", color = colorScheme.error, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showLegacyRepairDialog = false }) {
                            Text("Cancel", color = colorScheme.onSurfaceVariant)
                        }
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onAuditTelemetry,
                    enabled = !isAuditing && isRootGranted == true,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(AppIcons.VerifiedUser, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isAuditing) "Auditing..." else "Verify Diagnostic Flags",
                        fontSize = 10.5.sp,
                        lineHeight = 12.sp,
                        color = colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2
                    )
                }

                OutlinedButton(
                    onClick = { showLegacyRepairDialog = true },
                    enabled = isRootGranted == true,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(AppIcons.Restore, contentDescription = null, tint = colorScheme.tertiary, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Restore Legacy System Settings",
                        fontSize = 10.5.sp,
                        lineHeight = 12.sp,
                        color = colorScheme.tertiary,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2
                    )
                }
            }
        }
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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .alpha(if (enabled) 1f else 0.52f)
            .toggleable(
                value = isChecked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onCheckedChange(next)
                }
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
