package com.agate.gamebooster.ui.screens.dashboard

import android.content.Context
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.PanelTouchController
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.ui.components.TouchTuningControls
import com.agate.gamebooster.ui.theme.AppIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
internal fun HardwareTuningTab(
    context: Context,
    isGyroLockEnabled: Boolean,
    isGyroHardwareActive: Boolean,
    gyroHardwareInfo: GyroBoostController.GyroHardwareInfo,
    onToggleGyroLock: (Boolean) -> Unit,
    onGlobalTouchUpdated: () -> Unit
) {
    val touchController = remember { PanelTouchController() }
    val appContext = remember(context) { context.applicationContext }
    val coroutineScope = rememberCoroutineScope()
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var globalTouchProfile by remember { mutableStateOf(GameConfigManager.getGlobalTouchProfile(appContext)) }
    var currentOrientation by remember { mutableIntStateOf(PanelTouchController.resolvePanelOrientation(appContext)) }
    var batteryFloorPct by remember { mutableIntStateOf(GameConfigManager.getBatteryProtectionFloor(appContext)) }
    var batteryCutoffDeciC by remember { mutableIntStateOf(GameConfigManager.getThermalThresholdBattery(appContext)) }
    var socCutoffMilliC by remember { mutableIntStateOf(GameConfigManager.getThermalThresholdSoc(appContext)) }
    var touchCommitJob by remember { mutableStateOf<Job?>(null) }
    var floorSaveJob by remember { mutableStateOf<Job?>(null) }
    var batCutoffSaveJob by remember { mutableStateOf<Job?>(null) }
    var socCutoffSaveJob by remember { mutableStateOf<Job?>(null) }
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

            TouchTuningControls(
                profile = globalTouchProfile,
                compact = false,
                collapseWhenLocked = true,
                onProfileChange = { updated ->
                    globalTouchProfile = updated
                },
                onTuningCommitted = { committed ->
                    val orient = PanelTouchController.resolvePanelOrientation(appContext)
                    currentOrientation = orient
                    touchCommitJob?.cancel()
                    touchCommitJob = coroutineScope.launch(Dispatchers.IO) {
                        try {
                            GameConfigManager.saveGlobalTouchProfile(appContext, committed)
                            onGlobalTouchUpdated()

                            val runningGame = GameDetectorService.activeGamePackage
                            if (runningGame != null) {
                                val effectiveForRunning = GameConfigManager.getCustomTouchProfile(appContext, runningGame)
                                delay(40L)
                                touchController.applyTouchProfile(effectiveForRunning, appContext, orientationOverride = orient)
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                        }
                    }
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
                        modifier = Modifier.fillMaxWidth(),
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

                        Switch(
                            checked = isGyroLockEnabled,
                            enabled = gyroHardwareInfo.isAvailable,
                            onCheckedChange = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onToggleGyroLock(it)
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
                        GyroLiveRateChip(
                            isGyroHardwareActive = isGyroHardwareActive,
                            accentColor = colorScheme.primary
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                val batCutoffC = (batteryCutoffDeciC / 10).coerceIn(45, 55)
                val socCutoffC = (socCutoffMilliC / 1000).coerceIn(78, 95)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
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
                        canDecrement = batteryFloorPct > 10,
                        canIncrement = batteryFloorPct < 50,
                        onDecrement = {
                            val next = (batteryFloorPct - 5).coerceIn(10, 50)
                            batteryFloorPct = next
                            floorSaveJob?.cancel()
                            floorSaveJob = coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    GameConfigManager.setBatteryProtectionFloor(appContext, next)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                }
                            }
                        },
                        onIncrement = {
                            val next = (batteryFloorPct + 5).coerceIn(10, 50)
                            batteryFloorPct = next
                            floorSaveJob?.cancel()
                            floorSaveJob = coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    GameConfigManager.setBatteryProtectionFloor(appContext, next)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                }
                            }
                        }
                    )

                    HorizontalDivider(color = colorScheme.outlineVariant, thickness = 0.5.dp)

                    SafetyLimitStepperRow(
                        label = "Battery Thermal Cutoff",
                        subtitle = "Stops extreme mode above battery temp",
                        valueText = String.format(Locale.US, "%d°C", batCutoffC),
                        canDecrement = batCutoffC > 45,
                        canIncrement = batCutoffC < 55,
                        onDecrement = {
                            val nextDeciC = ((batCutoffC - 1).coerceIn(45, 55)) * 10
                            batteryCutoffDeciC = nextDeciC
                            batCutoffSaveJob?.cancel()
                            batCutoffSaveJob = coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    GameConfigManager.setThermalThresholdBattery(appContext, nextDeciC)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                }
                            }
                        },
                        onIncrement = {
                            val nextDeciC = ((batCutoffC + 1).coerceIn(45, 55)) * 10
                            batteryCutoffDeciC = nextDeciC
                            batCutoffSaveJob?.cancel()
                            batCutoffSaveJob = coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    GameConfigManager.setThermalThresholdBattery(appContext, nextDeciC)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                }
                            }
                        }
                    )

                    HorizontalDivider(color = colorScheme.outlineVariant, thickness = 0.5.dp)

                    SafetyLimitStepperRow(
                        label = "SoC Thermal Cutoff",
                        subtitle = "Caps boost above SoC junction limit",
                        valueText = String.format(Locale.US, "%d°C", socCutoffC),
                        canDecrement = socCutoffC > 78,
                        canIncrement = socCutoffC < 95,
                        onDecrement = {
                            val nextMilliC = ((socCutoffC - 1).coerceIn(78, 95)) * 1000
                            socCutoffMilliC = nextMilliC
                            socCutoffSaveJob?.cancel()
                            socCutoffSaveJob = coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    GameConfigManager.setThermalThresholdSoc(appContext, nextMilliC)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                }
                            }
                        },
                        onIncrement = {
                            val nextMilliC = ((socCutoffC + 1).coerceIn(78, 95)) * 1000
                            socCutoffMilliC = nextMilliC
                            socCutoffSaveJob?.cancel()
                            socCutoffSaveJob = coroutineScope.launch(Dispatchers.IO) {
                                try {
                                    GameConfigManager.setThermalThresholdSoc(appContext, nextMilliC)
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Exception) {
                                }
                            }
                        }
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
    canDecrement: Boolean,
    canIncrement: Boolean,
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
                color = colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                onClick = {
                    if (canDecrement) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDecrement()
                    }
                },
                enabled = canDecrement,
                modifier = Modifier.size(28.dp),
                shape = CircleShape,
                color = if (canDecrement) colorScheme.surfaceContainerHigh else colorScheme.surfaceContainerLow,
                border = BorderStroke(0.6.dp, colorScheme.outlineVariant)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "-",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (canDecrement) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    )
                }
            }

            Text(
                text = valueText,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(46.dp)
            )

            Surface(
                onClick = {
                    if (canIncrement) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onIncrement()
                    }
                },
                enabled = canIncrement,
                modifier = Modifier.size(28.dp),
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

@Composable
private fun GyroLiveRateChip(
    isGyroHardwareActive: Boolean,
    accentColor: Color
) {
    val liveGyroHz by GyroBoostController.measuredHz.collectAsState()
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isGyroHardwareActive) colorScheme.secondaryContainer else colorScheme.surfaceContainer
    ) {
        Text(
            text = if (isGyroHardwareActive) {
                String.format(Locale.US, "LOCKED · %d Hz", liveGyroHz)
            } else {
                "IDLE · 0 Hz"
            },
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = if (isGyroHardwareActive) accentColor else colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
