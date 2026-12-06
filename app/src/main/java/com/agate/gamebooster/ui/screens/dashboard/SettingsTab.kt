package com.agate.gamebooster.ui.screens.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.ui.theme.AppIcons
import com.agate.gamebooster.ui.theme.ColorPaletteMode
import com.agate.gamebooster.ui.theme.ThemeManager
import java.util.Locale

@Composable
internal fun SettingsTab(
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
    isCleaning: Boolean,
    onCleanBackgroundApps: () -> Unit,
    isAuditing: Boolean,
    onAuditTelemetry: () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme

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
                        text = "System dynamic color or Material 3 preset theme",
                        color = colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    val modes = remember {
                        listOf(
                            ColorPaletteMode.SYSTEM to "System",
                            ColorPaletteMode.EMERALD to "Emerald",
                            ColorPaletteMode.CYAN to "Cyan",
                            ColorPaletteMode.CRIMSON to "Crimson",
                            ColorPaletteMode.AMETHYST to "Violet",
                            ColorPaletteMode.AMBER to "Amber"
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        modes.chunked(3).forEach { rowModes ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowModes.forEach { (mode, name) ->
                                    val isSelected = ThemeManager.currentColorMode == mode
                                    Surface(
                                        onClick = {
                                            ThemeManager.setColorMode(context, mode)
                                            FloatingOverlayService.refreshTheme()
                                        },
                                        modifier = Modifier.weight(1f),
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
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf("left" to "Left Edge", "right" to "Right Edge").forEach { (side, label) ->
                            val isSelected = sidebarEdgeSide == side
                            Surface(
                                onClick = { onSelectSidebarEdge(side) },
                                modifier = Modifier.weight(1f),
                                shape = MaterialTheme.shapes.small,
                                color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    width = if (isSelected) 1.dp else 0.5.dp,
                                    color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                )
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 7.dp),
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
                            .height(36.dp),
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
                text = "Kernel & system bypasses",
                color = colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Column {
                    GroupedSettingRow(
                        title = "Global 3.0GHz Clockspeed Lock",
                        subtitle = "Lock Prime CPU core to static 3.0GHz peak clock",
                        isChecked = isGlobalCpuLockEnabled,
                        onCheckedChange = onToggleGlobalCpuLock
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Charge-Stop Thermal Protection",
                        subtitle = "Stops charging to eliminate battery heat (runs on battery with floor)",
                        isChecked = isGlobalBypassEnabled,
                        onCheckedChange = onToggleGlobalBypass
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Thermal Throttling Bypass",
                        subtitle = "Temporarily pauses userspace thermal daemons during game sessions",
                        isChecked = isThermalBypassEnabled,
                        onCheckedChange = onToggleThermalBypass
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "In-Game Floating Sidebar",
                        subtitle = "Dual-panel sidebar with live FPS, hardware controls & tools",
                        isChecked = isGlobalHudEnabled,
                        onCheckedChange = onToggleGlobalHud
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Diagnostics Opt-Out",
                        subtitle = "Turns off non-essential OS usage & crash diagnostic reporting",
                        isChecked = isTelemetryShieldEnabled,
                        onCheckedChange = onToggleTelemetryShield
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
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
                            text = if (lastReclaimedMb > 0) "Reclaimed ${lastReclaimedMb}MB · Available ${availableRamMb}MB" else "Available RAM: ${availableRamMb}MB",
                            fontSize = 11.sp,
                            color = colorScheme.primary
                        )
                    }
                    Button(
                        onClick = onCleanBackgroundApps,
                        enabled = !isCleaning,
                        shape = MaterialTheme.shapes.medium,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.primary,
                            contentColor = colorScheme.onPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(if (isCleaning) "Cleaning..." else "Clean RAM", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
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
                    enabled = !isAuditing,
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
    onCheckedChange: (Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onCheckedChange(!isChecked)
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colorScheme.onSurface)
            Text(text = subtitle, fontSize = 10.5.sp, color = colorScheme.onSurfaceVariant, lineHeight = 14.sp)
        }
        Spacer(modifier = Modifier.width(8.dp))
        Switch(
            checked = isChecked,
            onCheckedChange = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onCheckedChange(it)
            },
            modifier = Modifier.height(24.dp),
            colors = SwitchDefaults.colors(
                checkedThumbColor = colorScheme.onPrimary,
                checkedTrackColor = colorScheme.primary,
                uncheckedThumbColor = colorScheme.outline,
                uncheckedTrackColor = colorScheme.surfaceContainerHighest
            )
        )
    }
}
