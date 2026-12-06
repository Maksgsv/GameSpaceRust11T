package com.agate.gamebooster.ui.screens.dashboard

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentEnforcement
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.components.AppIconView
import com.agate.gamebooster.ui.components.TouchTuningControls
import com.agate.gamebooster.ui.theme.AppIcons

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdvancedGameProfileDialog(
    app: AppEntry,
    onDismiss: () -> Unit,
    onLaunch: (perfLevel: String, refreshRate: Int, touchProfile: TouchProfile, touchModified: Boolean, bypass: Boolean, hud: Boolean, gyroLock: Boolean, fpsgoBypass: Boolean) -> Unit,
    onRemoveFromLibrary: () -> Unit,
    onSaveProfile: (perfLevel: String, refreshRate: Int, touchProfile: TouchProfile, touchModified: Boolean, bypass: Boolean, hud: Boolean, gyroLock: Boolean, fpsgoBypass: Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    var perfLevel by remember(app.packageName) { mutableStateOf(app.perfLevel) }
    var refreshRate by remember(app.packageName) { mutableIntStateOf(app.refreshRate) }
    var customTouchProfile by remember(app.packageName) { mutableStateOf(app.touchProfile) }
    var hasTouchEdits by remember(app.packageName) { mutableStateOf(false) }
    var isBypass by remember(app.packageName) { mutableStateOf(app.isBypassEnabled) }
    var isOverlay by remember(app.packageName) { mutableStateOf(app.isOverlayEnabled) }
    var isGyroLock by remember(app.packageName) { mutableStateOf(app.isGyroLockEnabled) }
    var isFpsgoBypass by remember(app.packageName) { mutableStateOf(app.isFpsgoDisabled) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentEnforcement provides false) {
            Surface(
                modifier = Modifier
                    .width(680.dp)
                    .fillMaxHeight(0.95f)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
                border = BorderStroke(1.dp, colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppIconView(
                                drawable = app.icon,
                                packageName = app.packageName,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(9.dp))
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = app.appName,
                                    color = colorScheme.onSurface,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                                Text(
                                    text = "Advanced Game Profile",
                                    color = colorScheme.primary,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 3.dp),
                        color = colorScheme.outlineVariant,
                        thickness = 0.5.dp
                    )

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "Performance Level",
                                    color = colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    listOf("powersave" to "Eco Saver", "balanced" to "Balanced", "extreme" to "Extreme 3.0G").forEach { (lvl, title) ->
                                        val isSelected = perfLevel == lvl
                                        Surface(
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                perfLevel = lvl
                                            },
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
                                            border = BorderStroke(
                                                width = if (isSelected) 1.dp else 0.5.dp,
                                                color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                            )
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(vertical = 5.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = title,
                                                    fontSize = 10.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurface
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "Display Refresh Rate",
                                    color = colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    listOf(60, 90, 120).forEach { hz ->
                                        val isSelected = refreshRate == hz
                                        Surface(
                                            onClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                refreshRate = hz
                                            },
                                            modifier = Modifier.weight(1f),
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
                                            border = BorderStroke(
                                                width = if (isSelected) 1.dp else 0.5.dp,
                                                color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                            )
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(vertical = 5.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "$hz Hz",
                                                    fontSize = 10.5.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurface
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "Touch Tuning",
                                    color = colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                TouchTuningControls(
                                    profile = customTouchProfile,
                                    compact = true,
                                    collapseWhenLocked = true,
                                    onProfileChange = {
                                        customTouchProfile = it
                                        hasTouchEdits = true
                                    }
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "Hardware Features",
                                color = colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )

                            val isEco = perfLevel == "powersave"
                            CompactProfileToggleCard(
                                title = "Charge-Stop Thermal Protection",
                                subtitle = if (isEco) "Inactive in Eco Saver mode" else "Stops charging to cut heat (floor protected)",
                                checked = isBypass && !isEco,
                                enabled = !isEco,
                                onCheckedChange = { isBypass = it }
                            )

                            CompactProfileToggleCard(
                                title = "FPSGO Frame Governor Bypass",
                                subtitle = if (isEco) "Inactive in Eco Saver mode" else "Unlocks kernel frame limiter & pacing",
                                checked = isFpsgoBypass && !isEco,
                                enabled = !isEco,
                                onCheckedChange = { isFpsgoBypass = it }
                            )

                            CompactProfileToggleCard(
                                title = "Gyro 400Hz Lock",
                                subtitle = if (isEco) "Inactive in Eco Saver mode" else "Zero-latency 400Hz IMU polling (0ms FIFO)",
                                checked = isGyroLock && !isEco,
                                enabled = !isEco,
                                onCheckedChange = { isGyroLock = it }
                            )

                            CompactProfileToggleCard(
                                title = "In-Game Floating Sidebar",
                                subtitle = "Dual-panel stats, controls & floating apps",
                                checked = isOverlay,
                                enabled = true,
                                onCheckedChange = { isOverlay = it }
                            )

                            TextButton(
                                onClick = onRemoveFromLibrary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(26.dp),
                                contentPadding = PaddingValues(0.dp),
                                colors = ButtonDefaults.textButtonColors(contentColor = colorScheme.error)
                            ) {
                                Icon(
                                    imageVector = AppIcons.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Remove from Game Space",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 3.dp),
                        color = colorScheme.outlineVariant,
                        thickness = 0.5.dp
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.height(34.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = colorScheme.onSurfaceVariant)
                        ) {
                            Text("Cancel", fontSize = 12.sp)
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        OutlinedButton(
                            onClick = {
                                onSaveProfile(perfLevel, refreshRate, customTouchProfile, hasTouchEdits, isBypass, isOverlay, isGyroLock, isFpsgoBypass)
                            },
                            modifier = Modifier.height(34.dp),
                            shape = CircleShape,
                            border = BorderStroke(1.dp, colorScheme.outline),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                        ) {
                            Text("Save Profile", fontSize = 12.sp, color = colorScheme.primary)
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Button(
                            onClick = {
                                onLaunch(perfLevel, refreshRate, customTouchProfile, hasTouchEdits, isBypass, isOverlay, isGyroLock, isFpsgoBypass)
                            },
                            modifier = Modifier.height(32.dp),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colorScheme.primary,
                                contentColor = colorScheme.onPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Launch Now", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactProfileToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val compactStyle = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false))

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (enabled) colorScheme.surfaceContainer else colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onCheckedChange(!checked)
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = compactStyle
                )
                Text(
                    text = subtitle,
                    fontSize = 9.sp,
                    color = if (enabled) colorScheme.onSurfaceVariant else colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = compactStyle
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(20.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            !enabled -> colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)
                            checked -> colorScheme.primary
                            else -> colorScheme.surfaceContainerHighest
                        }
                    )
                    .border(
                        width = if (checked && enabled) 0.dp else 1.dp,
                        color = if (checked && enabled) Color.Transparent else colorScheme.outline.copy(alpha = if (enabled) 1f else 0.4f),
                        shape = CircleShape
                    )
                    .padding(horizontal = 3.dp),
                contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
            ) {
                Box(
                    modifier = Modifier
                        .size(if (checked) 14.dp else 12.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                !enabled -> colorScheme.outline.copy(alpha = 0.45f)
                                checked -> colorScheme.onPrimary
                                else -> colorScheme.outline
                            }
                        )
                )
            }
        }
    }
}
