package com.agate.gamebooster.ui.screens.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.components.AppIconView
import com.agate.gamebooster.ui.components.TouchTuningControls
import com.agate.gamebooster.ui.theme.AppIcons
import java.util.Locale

private val PERF_LEVEL_OPTIONS = listOf(
    "powersave" to "Eco Saver",
    "balanced" to "Balanced",
    "extreme" to "Extreme 3.0G"
)
private val REFRESH_RATE_OPTIONS = listOf(60, 90, 120)
private val CompactProfileTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)
private val TouchProfileSaver = listSaver<TouchProfile, Any>(
    save = {
        listOf(
            it.isCustom,
            it.gameMode,
            it.tapSensitivity,
            it.followPerformance,
            it.aimSensitivity,
            it.tapStability,
            it.edgeFilter
        )
    },
    restore = {
        TouchProfile(
            isCustom = it[0] as Boolean,
            gameMode = it[1] as Int,
            tapSensitivity = it[2] as Int,
            followPerformance = it[3] as Int,
            aimSensitivity = it[4] as Int,
            tapStability = it[5] as Int,
            edgeFilter = it[6] as Int
        )
    }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdvancedGameProfileDialog(
    app: AppEntry,
    gyroHardwareInfo: GyroBoostController.GyroHardwareInfo = GyroBoostController.GyroHardwareInfo(),
    isRootGranted: Boolean? = true,
    isLaunching: Boolean = false,
    onDismiss: () -> Unit,
    onLaunch: (perfLevel: String, refreshRate: Int, touchProfile: TouchProfile, touchModified: Boolean, bypass: Boolean, hud: Boolean, gyroLock: Boolean, fpsgoBypass: Boolean) -> Unit,
    onRemoveFromLibrary: () -> Unit,
    onSaveProfile: (perfLevel: String, refreshRate: Int, touchProfile: TouchProfile, touchModified: Boolean, bypass: Boolean, hud: Boolean, gyroLock: Boolean, fpsgoBypass: Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    var perfLevel by rememberSaveable(app.packageName) { mutableStateOf(app.perfLevel) }
    var refreshRate by rememberSaveable(app.packageName) { mutableIntStateOf(app.refreshRate) }
    var customTouchProfile by rememberSaveable(app.packageName, stateSaver = TouchProfileSaver) {
        mutableStateOf(app.touchProfile)
    }
    var hasTouchEdits by rememberSaveable(app.packageName) { mutableStateOf(false) }
    var isBypass by rememberSaveable(app.packageName) { mutableStateOf(app.isBypassEnabled) }
    var isOverlay by rememberSaveable(app.packageName) { mutableStateOf(app.isOverlayEnabled) }
    var isGyroLock by rememberSaveable(app.packageName) { mutableStateOf(app.isGyroLockEnabled) }
    var isFpsgoBypass by rememberSaveable(app.packageName) { mutableStateOf(app.isFpsgoDisabled) }
    var showRemoveConfirm by remember { mutableStateOf(false) }

    val gyroHzLabel = if (gyroHardwareInfo.isAvailable && gyroHardwareInfo.maxRateHz > 0) {
        String.format(Locale.US, "%dHz", gyroHardwareInfo.maxRateHz)
    } else {
        "400Hz"
    }

    if (showRemoveConfirm) {
        AlertDialog(
            onDismissRequest = { showRemoveConfirm = false },
            containerColor = colorScheme.surfaceContainerHigh,
            title = {
                Text(
                    text = "Remove from Game Space?",
                    color = colorScheme.onSurface,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "${app.appName} will no longer appear in your library or trigger automatic game boosting.",
                    color = colorScheme.onSurfaceVariant,
                    fontSize = 12.5.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showRemoveConfirm = false
                    onRemoveFromLibrary()
                }) {
                    Text("Remove", color = colorScheme.error, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveConfirm = false }) {
                    Text("Cancel", color = colorScheme.onSurfaceVariant)
                }
            }
        )
    }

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
                    .fillMaxWidth(0.92f)
                    .widthIn(max = 680.dp)
                    .fillMaxHeight(0.94f)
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
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            AppIconView(
                                packageName = app.packageName,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(RoundedCornerShape(9.dp))
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = app.appName,
                                    color = colorScheme.onSurface,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isRootGranted == false) {
                                        "Advanced Game Profile · Root needed for kernel tuning"
                                    } else {
                                        "Advanced Game Profile"
                                    },
                                    color = if (isRootGranted == false) colorScheme.error else colorScheme.primary,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(38.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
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
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "Performance Level",
                                    color = colorScheme.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .selectableGroup(),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    PERF_LEVEL_OPTIONS.forEach { (lvl, title) ->
                                        val isSelected = perfLevel == lvl
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(34.dp)
                                                .clip(RoundedCornerShape(9.dp))
                                                .selectable(
                                                    selected = isSelected,
                                                    role = Role.RadioButton,
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        perfLevel = lvl
                                                    }
                                                ),
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
                                            border = BorderStroke(
                                                width = if (isSelected) 1.dp else 0.5.dp,
                                                color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                            )
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(horizontal = 4.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = title,
                                                    fontSize = 10.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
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
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .selectableGroup(),
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    REFRESH_RATE_OPTIONS.forEach { hz ->
                                        val isSelected = refreshRate == hz
                                        Surface(
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(34.dp)
                                                .clip(RoundedCornerShape(9.dp))
                                                .selectable(
                                                    selected = isSelected,
                                                    role = Role.RadioButton,
                                                    onClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        refreshRate = hz
                                                    }
                                                ),
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
                                            border = BorderStroke(
                                                width = if (isSelected) 1.dp else 0.5.dp,
                                                color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                            )
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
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
                            verticalArrangement = Arrangement.spacedBy(5.dp)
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
                                title = "Gyro $gyroHzLabel Lock",
                                subtitle = when {
                                    isEco -> "Inactive in Eco Saver mode"
                                    !gyroHardwareInfo.isAvailable && gyroHardwareInfo.sensorName == "Unavailable" ->
                                        "Zero-latency $gyroHzLabel IMU polling (0ms FIFO)"
                                    !gyroHardwareInfo.isAvailable -> "Hardware gyroscope unavailable"
                                    else -> "Zero-latency $gyroHzLabel IMU polling (0ms FIFO)"
                                },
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
                                onClick = { showRemoveConfirm = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(38.dp),
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                colors = ButtonDefaults.textButtonColors(contentColor = colorScheme.error)
                            ) {
                                Icon(
                                    imageVector = AppIcons.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Remove from Game Space",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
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
                            modifier = Modifier.height(38.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = colorScheme.onSurfaceVariant)
                        ) {
                            Text("Cancel", fontSize = 12.sp)
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        OutlinedButton(
                            onClick = {
                                onSaveProfile(perfLevel, refreshRate, customTouchProfile, hasTouchEdits, isBypass, isOverlay, isGyroLock, isFpsgoBypass)
                            },
                            modifier = Modifier.height(38.dp),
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
                            enabled = !isLaunching,
                            modifier = Modifier.height(38.dp),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colorScheme.primary,
                                contentColor = colorScheme.onPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                        ) {
                            if (isLaunching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Launching...", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            } else {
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

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (enabled) colorScheme.surfaceContainer else colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clip(RoundedCornerShape(10.dp))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { next ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onCheckedChange(next)
                }
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = CompactProfileTextStyle
                )
                Text(
                    text = subtitle,
                    fontSize = 9.5.sp,
                    color = if (enabled) colorScheme.onSurfaceVariant else colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = CompactProfileTextStyle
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
