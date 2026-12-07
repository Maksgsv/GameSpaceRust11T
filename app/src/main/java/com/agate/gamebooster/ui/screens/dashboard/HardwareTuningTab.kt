package com.agate.gamebooster.ui.screens.dashboard

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.PanelTouchController
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.ui.components.TouchTuningControls
import com.agate.gamebooster.ui.theme.AppIcons
import com.agate.gamebooster.ui.theme.M3StatusAmber
import java.util.Locale

@Composable
internal fun HardwareTuningTab(
    context: Context,
    isRootGranted: Boolean?,
    globalTouchProfile: TouchProfile,
    batteryFloorPct: Int,
    batteryCutoffDeciC: Int,
    socCutoffMilliC: Int,
    isGyroLockEnabled: Boolean,
    isGyroHardwareActive: Boolean,
    gyroHardwareInfo: GyroBoostController.GyroHardwareInfo,
    onToggleGyroLock: (Boolean) -> Unit,
    onPreviewGlobalTouch: (TouchProfile) -> Unit,
    onCommitGlobalTouch: (TouchProfile, Int) -> Unit,
    onUpdateBatteryFloor: (Int) -> Unit,
    onUpdateBatteryCutoff: (Int) -> Unit,
    onUpdateSocCutoff: (Int) -> Unit
) {
    val appContext = remember(context) { context.applicationContext }
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val configuration = LocalConfiguration.current
    val rootAvailable = isRootGranted != false

    var currentOrientation by remember(appContext, configuration.orientation) {
        mutableIntStateOf(PanelTouchController.resolvePanelOrientation(appContext))
    }

    // Also listen for 180-degree landscape flips (ROTATION_90 <-> ROTATION_270), which don't fire onConfigurationChanged.
    DisposableEffect(appContext) {
        val dm = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    currentOrientation = PanelTouchController.resolvePanelOrientation(appContext)
                }
            }
        }
        dm?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose {
            dm?.unregisterDisplayListener(listener)
        }
    }

    val activeGame by GameDetectorService.activeGamePackageFlow.collectAsState()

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
                text = "Touch & edge tuning",
                color = colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Base Game Mode profile (System OS stays stock outside games)",
                color = colorScheme.onSurfaceVariant,
                fontSize = 11.5.sp
            )

            if (isRootGranted == false) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = colorScheme.errorContainer.copy(alpha = 0.7f),
                    border = BorderStroke(0.8.dp, colorScheme.error.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Root required to apply kernel touch ioctl parameters and thermal watchdog cutoffs.",
                        color = colorScheme.onErrorContainer,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }

            TouchTuningControls(
                profile = globalTouchProfile,
                compact = false,
                collapseWhenLocked = true,
                onProfileChange = onPreviewGlobalTouch,
                onTuningCommitted = { committed ->
                    val orient = PanelTouchController.resolvePanelOrientation(appContext)
                    currentOrientation = orient
                    onCommitGlobalTouch(committed, orient)
                }
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Kernel touch & gyro diagnostics",
                color = colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(text = "Touch Driver Interface", fontSize = 11.5.sp, color = colorScheme.onSurfaceVariant)
                    Text(text = "Kernel Touch Ioctl Interface", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colorScheme.primary)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Base Game Mode: ${globalTouchProfile.summaryText()}",
                        fontSize = 12.sp,
                        color = colorScheme.onSurface
                    )
                    Text(
                        text = "Panel Orientation: ${PanelTouchController.formatOrientationLabel(currentOrientation)}",
                        fontSize = 12.sp,
                        color = colorScheme.onSurface
                    )
                    Text(
                        text = if (activeGame != null) {
                            "Scope: Game Mode Active ($activeGame)"
                        } else {
                            "Scope: Game Mode Only (System OS Stock)"
                        },
                        fontSize = 11.5.sp,
                        color = if (activeGame != null) colorScheme.primary else colorScheme.onSurfaceVariant
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .toggleable(
                                value = isGyroLockEnabled,
                                enabled = gyroHardwareInfo.isAvailable,
                                role = Role.Switch,
                                onValueChange = { next ->
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleGyroLock(next)
                                }
                            )
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = AppIcons.ScreenRotation,
                                contentDescription = null,
                                tint = if (isGyroHardwareActive) colorScheme.primary else colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                val targetHzText = if (gyroHardwareInfo.isAvailable && gyroHardwareInfo.maxRateHz > 0) {
                                    String.format(Locale.US, "%dHz", gyroHardwareInfo.maxRateHz)
                                } else {
                                    "400Hz"
                                }
                                Text(
                                    text = "Gyro $targetHzText Zero-Latency Lock",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = colorScheme.onSurface
                                )
                                Text(
                                    text = if (gyroHardwareInfo.isAvailable) {
                                        String.format(
                                            Locale.US,
                                            "%s · Max %d Hz (%.1f ms)",
                                            gyroHardwareInfo.sensorName,
                                            gyroHardwareInfo.maxRateHz,
                                            gyroHardwareInfo.minDelayUs / 1000f
                                        )
                                    } else {
                                        "Hardware gyroscope unavailable"
                                    },
                                    fontSize = 10.5.sp,
                                    color = colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = isGyroLockEnabled,
                            enabled = gyroHardwareInfo.isAvailable,
                            onCheckedChange = null,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = colorScheme.onPrimary,
                                checkedTrackColor = colorScheme.primary,
                                uncheckedThumbColor = colorScheme.outline,
                                uncheckedTrackColor = colorScheme.surfaceContainerHighest
                            )
                        )
                    }

                    HorizontalDivider(color = colorScheme.outlineVariant, thickness = 0.5.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Hardware Sensor Hub · 0 ms FIFO",
                            fontSize = 11.sp,
                            color = colorScheme.onSurfaceVariant
                        )
                        GyroLiveRateChip(isGyroHardwareActive = isGyroHardwareActive)
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (rootAvailable) 1f else 0.55f),
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                val batCutoffC = (batteryCutoffDeciC / 10).coerceIn(45, 55)
                val socCutoffC = (socCutoffMilliC / 1000).coerceIn(78, 95)

                val batCutoffColor = when {
                    batCutoffC >= 53 -> colorScheme.error
                    batCutoffC >= 51 -> M3StatusAmber
                    else -> colorScheme.primary
                }
                val batCutoffSubtitle = when {
                    batCutoffC >= 53 -> "High heat risk — stops extreme mode above limit"
                    batCutoffC >= 51 -> "Elevated cutoff — stops extreme mode above limit"
                    else -> "Stops extreme mode above battery temp"
                }

                val socCutoffColor = when {
                    socCutoffC >= 93 -> colorScheme.error
                    socCutoffC >= 90 -> M3StatusAmber
                    else -> colorScheme.primary
                }
                val socCutoffSubtitle = when {
                    socCutoffC >= 93 -> "High heat risk — caps boost above junction limit"
                    socCutoffC >= 90 -> "Elevated cutoff — caps boost above junction limit"
                    else -> "Caps boost above SoC junction limit"
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Safety Guard Limits",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface
                    )

                    SafetyLimitStepperRow(
                        label = "Battery Floor",
                        subtitle = "Restores charging at or below limit",
                        valueText = String.format(Locale.US, "%d%%", batteryFloorPct),
                        valueColor = colorScheme.primary,
                        canDecrement = rootAvailable && batteryFloorPct > 10,
                        canIncrement = rootAvailable && batteryFloorPct < 50,
                        onDecrement = { onUpdateBatteryFloor((batteryFloorPct - 5).coerceIn(10, 50)) },
                        onIncrement = { onUpdateBatteryFloor((batteryFloorPct + 5).coerceIn(10, 50)) }
                    )

                    HorizontalDivider(color = colorScheme.outlineVariant, thickness = 0.5.dp)

                    SafetyLimitStepperRow(
                        label = "Battery Thermal Cutoff",
                        subtitle = batCutoffSubtitle,
                        subtitleColor = if (batCutoffC >= 51) batCutoffColor else null,
                        valueText = String.format(Locale.US, "%d°C", batCutoffC),
                        valueColor = batCutoffColor,
                        canDecrement = rootAvailable && batCutoffC > 45,
                        canIncrement = rootAvailable && batCutoffC < 55,
                        onDecrement = { onUpdateBatteryCutoff(((batCutoffC - 1).coerceIn(45, 55)) * 10) },
                        onIncrement = { onUpdateBatteryCutoff(((batCutoffC + 1).coerceIn(45, 55)) * 10) }
                    )

                    HorizontalDivider(color = colorScheme.outlineVariant, thickness = 0.5.dp)

                    SafetyLimitStepperRow(
                        label = "SoC Thermal Cutoff",
                        subtitle = socCutoffSubtitle,
                        subtitleColor = if (socCutoffC >= 90) socCutoffColor else null,
                        valueText = String.format(Locale.US, "%d°C", socCutoffC),
                        valueColor = socCutoffColor,
                        canDecrement = rootAvailable && socCutoffC > 78,
                        canIncrement = rootAvailable && socCutoffC < 95,
                        onDecrement = { onUpdateSocCutoff(((socCutoffC - 1).coerceIn(78, 95)) * 1000) },
                        onIncrement = { onUpdateSocCutoff(((socCutoffC + 1).coerceIn(78, 95)) * 1000) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SafetyLimitStepperRow(
    label: String,
    subtitle: String,
    valueText: String,
    valueColor: Color,
    canDecrement: Boolean,
    canIncrement: Boolean,
    subtitleColor: Color? = null,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = colorScheme.onSurface
            )
            Text(
                text = subtitle,
                fontSize = 10.sp,
                color = subtitleColor ?: colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canDecrement, role = Role.Button) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDecrement()
                    }
                    .semantics { contentDescription = "Decrease $label" },
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier.size(30.dp),
                    shape = CircleShape,
                    color = if (canDecrement) colorScheme.surfaceContainerHigh else colorScheme.surfaceContainerLow,
                    border = BorderStroke(0.6.dp, colorScheme.outlineVariant)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "−",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (canDecrement) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                }
            }

            Text(
                text = valueText,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .width(46.dp)
                    .semantics { stateDescription = "$label $valueText" }
            )

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canIncrement, role = Role.Button) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onIncrement()
                    }
                    .semantics { contentDescription = "Increase $label" },
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier.size(30.dp),
                    shape = CircleShape,
                    color = if (canIncrement) colorScheme.surfaceContainerHigh else colorScheme.surfaceContainerLow,
                    border = BorderStroke(0.6.dp, colorScheme.outlineVariant)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "+",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (canIncrement) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GyroLiveRateChip(isGyroHardwareActive: Boolean) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isGyroHardwareActive) colorScheme.secondaryContainer else colorScheme.surfaceContainer
    ) {
        if (isGyroHardwareActive) {
            GyroLiveRateText(color = colorScheme.onSecondaryContainer)
        } else {
            Text(
                text = "IDLE · 0 Hz",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
    }
}

@Composable
private fun GyroLiveRateText(color: Color) {
    val liveGyroHz by GyroBoostController.measuredHz.collectAsState()
    Text(
        text = String.format(Locale.US, "LOCKED · %d Hz", liveGyroHz),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = color,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
    )
}
