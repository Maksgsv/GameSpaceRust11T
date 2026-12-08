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
import androidx.compose.ui.platform.LocalContext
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
internal fun HardwareTuningTab(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }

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
            Text("Touch & edge tuning", color = colorScheme.onSurface, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "Base Game Mode profile (System OS stays stock outside games)",
                color = colorScheme.onSurfaceVariant,
                fontSize = 11.5.sp
            )
            TuningRootWarningBanner(stateHolder = stateHolder)
            GlobalTouchControlsLeaf(stateHolder = stateHolder, appContext = appContext)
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
            TouchDriverDiagnosticsCard(stateHolder = stateHolder, appContext = appContext)
            GyroDiagnosticsCard(onToggleGyroLock = stateHolder::toggleGyroLock)
            SafetyGuardLimitsCard(stateHolder = stateHolder)
        }
    }
}

@Composable
private fun TuningRootWarningBanner(stateHolder: DashboardStateHolder) {
    val isRootGranted by stateHolder.collectSlice(DashboardUiState::isRootGranted)
    if (isRootGranted == false) {
        RootWarningBanner(
            text = "Root required to apply kernel touch ioctl parameters and power/thermal controls.",
            verticalPadding = 7.dp
        )
    }
}

@Composable
private fun GlobalTouchControlsLeaf(
    stateHolder: DashboardStateHolder,
    appContext: Context
) {
    val globalTouchProfile by stateHolder.collectSlice(DashboardUiState::globalTouchProfile)
    val onCommitted = remember(stateHolder, appContext) {
        { committed: TouchProfile ->
            val orient = PanelTouchController.resolvePanelOrientation(appContext)
            stateHolder.commitGlobalTouchProfile(committed, orient)
        }
    }
    TouchTuningControls(
        profile = globalTouchProfile,
        compact = false,
        collapseWhenLocked = true,
        onProfileChange = stateHolder::previewGlobalTouchProfile,
        onTuningCommitted = onCommitted
    )
}

@Composable
private fun TouchDriverDiagnosticsCard(
    stateHolder: DashboardStateHolder,
    appContext: Context
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text("Touch Driver Interface", fontSize = 11.5.sp, color = colorScheme.onSurfaceVariant)
            Text("Kernel Touch Ioctl Interface", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colorScheme.primary)
            Spacer(modifier = Modifier.height(2.dp))
            TouchProfileSummaryText(stateHolder = stateHolder)
            PanelOrientationText(appContext = appContext)
            ActiveGameScopeText()
        }
    }
}

@Composable
private fun TouchProfileSummaryText(stateHolder: DashboardStateHolder) {
    val globalTouchProfile by stateHolder.collectSlice(DashboardUiState::globalTouchProfile)
    val text = remember(globalTouchProfile) { "Base Game Mode: ${globalTouchProfile.summaryText()}" }
    Text(text = text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
}

@Composable
private fun PanelOrientationText(appContext: Context) {
    val configuration = LocalConfiguration.current
    var currentOrientation by remember(appContext, configuration.orientation) {
        mutableIntStateOf(PanelTouchController.resolvePanelOrientation(appContext))
    }

    // Listen for 180-degree landscape flips (ROTATION_90 <-> ROTATION_270), which don't trigger onConfigurationChanged.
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
        onDispose { dm?.unregisterDisplayListener(listener) }
    }

    Text(
        text = "Panel Orientation: ${PanelTouchController.formatOrientationLabel(currentOrientation)}",
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
private fun ActiveGameScopeText() {
    val colorScheme = MaterialTheme.colorScheme
    val activeGame by GameDetectorService.activeGamePackageFlow.collectAsState()
    Text(
        text = if (activeGame != null) "Scope: Game Mode Active ($activeGame)"
        else "Scope: Game Mode Only (System OS Stock)",
        fontSize = 11.5.sp,
        color = if (activeGame != null) colorScheme.primary else colorScheme.onSurfaceVariant
    )
}

@Composable
private fun GyroDiagnosticsCard(onToggleGyroLock: (Boolean) -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val isGyroLockEnabled by GyroBoostController.isManualLockEnabled.collectAsState()
    val isGyroHardwareActive by GyroBoostController.isLocked.collectAsState()
    val gyroHardwareInfo by GyroBoostController.hardwareInfo.collectAsState()

    val targetHzText = remember(gyroHardwareInfo.isAvailable, gyroHardwareInfo.maxRateHz) {
        if (gyroHardwareInfo.isAvailable && gyroHardwareInfo.maxRateHz > 0) {
            String.format(Locale.US, "%dHz", gyroHardwareInfo.maxRateHz)
        } else {
            "400Hz"
        }
    }
    val hardwareSubtitle = remember(gyroHardwareInfo) {
        if (gyroHardwareInfo.isAvailable) {
            String.format(
                Locale.US,
                "%s · Max %d Hz (%.1f ms)",
                gyroHardwareInfo.sensorName,
                gyroHardwareInfo.maxRateHz,
                gyroHardwareInfo.minDelayUs / 1000f
            )
        } else {
            "Hardware gyroscope unavailable"
        }
    }
    val onToggle = remember(onToggleGyroLock) {
        { next: Boolean ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onToggleGyroLock(next)
        }
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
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
                        onValueChange = onToggle
                    )
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        imageVector = AppIcons.ScreenRotation,
                        contentDescription = null,
                        tint = if (isGyroHardwareActive) colorScheme.primary else colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "Gyro $targetHzText Zero-Latency Lock",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.onSurface
                        )
                        Text(text = hardwareSubtitle, fontSize = 10.5.sp, color = colorScheme.onSurfaceVariant)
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
                Text("Hardware Sensor Hub · 0 ms FIFO", fontSize = 11.sp, color = colorScheme.onSurfaceVariant)
                GyroLiveRateChip(isGyroHardwareActive = isGyroHardwareActive)
            }
        }
    }
}

@Composable
private fun SafetyGuardLimitsCard(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val isRootGranted by stateHolder.collectSlice(DashboardUiState::isRootGranted)
    val batteryFloorPct by stateHolder.collectSlice(DashboardUiState::batteryFloorPct)
    val isThermalDisabled by stateHolder.collectSlice(DashboardUiState::isThermalBypassEnabled)
    val rootAvailable = isRootGranted != false
    val onThermalToggle = remember(stateHolder) {
        { next: Boolean ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            stateHolder.toggleThermalBypass(next)
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth().alpha(if (rootAvailable) 1f else 0.55f),
        shape = MaterialTheme.shapes.large,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text("Power & Thermal", fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = colorScheme.onSurface)

            SafetyLimitStepperRow(
                label = "Battery Floor",
                subtitle = "Restores charging at or below limit",
                valueText = String.format(Locale.US, "%d%%", batteryFloorPct),
                valueColor = colorScheme.primary,
                canDecrement = rootAvailable && batteryFloorPct > 10,
                canIncrement = rootAvailable && batteryFloorPct < 50,
                onDecrement = { stateHolder.updateBatteryFloorPct((batteryFloorPct - 5).coerceIn(10, 50)) },
                onIncrement = { stateHolder.updateBatteryFloorPct((batteryFloorPct + 5).coerceIn(10, 50)) }
            )

            HorizontalDivider(color = colorScheme.outlineVariant, thickness = 0.5.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .toggleable(
                        value = isThermalDisabled,
                        enabled = rootAvailable,
                        role = Role.Switch,
                        onValueChange = onThermalToggle
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Disable Thermal", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colorScheme.onSurface)
                    Text(
                        text = if (isThermalDisabled) "Thermal throttling disabled (no auto heat cutoff)" else "Stock thermal throttling active",
                        fontSize = 10.sp,
                        color = if (isThermalDisabled && rootAvailable) M3StatusAmber else colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = isThermalDisabled,
                    enabled = rootAvailable,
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

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colorScheme.onSurface)
            Text(
                text = subtitle,
                fontSize = 10.sp,
                color = subtitleColor ?: colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            StepperCircleButton("−", "Decrease $label", canDecrement, onDecrement)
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
            StepperCircleButton("+", "Increase $label", canIncrement, onIncrement)
        }
    }
}

@Composable
private fun StepperCircleButton(
    symbol: String,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.size(30.dp),
            shape = CircleShape,
            color = if (enabled) colorScheme.surfaceContainerHigh else colorScheme.surfaceContainerLow,
            border = BorderStroke(0.6.dp, colorScheme.outlineVariant)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = symbol,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (enabled) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                )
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
