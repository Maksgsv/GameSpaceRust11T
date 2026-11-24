package com.agate.gamebooster.ui.screens

import android.graphics.drawable.Drawable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.model.TelemetryData
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.theme.*
import com.agate.gamebooster.ui.theme.liquid.AdaptiveSurface
import java.util.Locale

private val CompactTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)

data class SidebarShortcutApp(
    val packageName: String,
    val label: String,
    val icon: Drawable?
)

data class SidebarControlState(
    val perfLevel: String = "extreme",
    val refreshRate: Int = 120,
    val touchProfileName: String = TouchProfile.PRESET_FPS_EXTREME.name,
    val isBypassCharging: Boolean = false,
    val isGyroLockActive: Boolean = false,
    val liveGyroHz: Int = 0,
    val brightnessFraction: Float = 0.7f,
    val volumeFraction: Float = 0.5f,
    val isDndEnabled: Boolean = false,
    val isRecording: Boolean = false,
    val isMuted: Boolean = false,
    val isCleaningRam: Boolean = false,
    val availableRamMb: Long = 0L,
    val lastReclaimedMb: Long = 0L,
    val edgeSide: String = "left",
    val shortcutApps: List<SidebarShortcutApp> = emptyList()
)

/**
 * Slim, semi-transparent Edge Handle docked flush to the Left or Right screen edge.
 * Default vertical position matches Figma Artboard 2 (y ~ 18dp / 4.6% from top),
 * sitting cleanly above movement joysticks. Swipe inward or tap to expand both panels.
 */
@Composable
fun SidebarEdgeHandle(
    isLeftEdge: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalThemePalette.current
    val pillShape = RoundedCornerShape(
        topStart = if (isLeftEdge) 2.dp else 10.dp,
        bottomStart = if (isLeftEdge) 2.dp else 10.dp,
        topEnd = if (isLeftEdge) 10.dp else 2.dp,
        bottomEnd = if (isLeftEdge) 10.dp else 2.dp
    )

    Box(
        modifier = modifier
            .width(18.dp)
            .height(92.dp),
        contentAlignment = if (isLeftEdge) Alignment.CenterStart else Alignment.CenterEnd
    ) {
        Box(
            modifier = Modifier
                .padding(horizontal = 2.dp)
                .width(7.dp)
                .height(64.dp)
                .clip(pillShape)
                .background(Color(0xAA101412))
                .border(1.dp, palette.primaryContainer.copy(alpha = 0.75f), pillShape),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(28.dp)
                    .clip(CircleShape)
                    .background(palette.primaryContainer)
            )
        }
    }
}

/**
 * Unified Dual-Panel In-Game Floating Sidebar Overlay (1:1 parity with Figma 873x393 spec).
 * - Symmetrical outer padding: start=12dp, end=12dp, top=22dp, bottom=10dp (no asymmetric cutout shift).
 * - Disables Material 3's hidden 48dp minimum interactive component size so 26dp full-pill chips,
 *   48dp lock cards, 56dp slim sliders card, and 60dp 3x2 tool tiles fit 100% without clipping.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DualSidebarOverlay(
    visible: Boolean,
    telemetry: TelemetryData,
    state: SidebarControlState,
    onDismiss: () -> Unit,
    onSelectPerfLevel: (String) -> Unit,
    onSelectRefreshRate: (Int) -> Unit,
    onSelectTouchProfile: (String) -> Unit,
    onToggleGyroLock: (Boolean) -> Unit,
    onToggleBypassCharging: (Boolean) -> Unit,
    onCleanRam: () -> Unit,
    onToggleDnd: (Boolean) -> Unit,
    onToggleRecord: () -> Unit,
    onTakeScreenshot: () -> Unit,
    onToggleEdgeSide: () -> Unit,
    onToggleMute: (Boolean) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onLaunchFloatingApp: (String) -> Unit
) {
    CompositionLocalProvider(
        LocalMinimumInteractiveComponentEnforcement provides false
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(160))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x59000000)) // ~35% dark translucent scrim
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 12.dp, end = 12.dp, top = 22.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 1. LEFT PANEL: 278dp wide, symmetrical 12dp from left edge, 27dp radius, 270° Light
                    AnimatedVisibility(
                        visible = visible,
                        enter = slideInHorizontally(animationSpec = tween(220)) { -it },
                        exit = slideOutHorizontally(animationSpec = tween(180)) { -it }
                    ) {
                        var leftDragAccum by remember { mutableFloatStateOf(0f) }
                        LeftPerformancePanel(
                            telemetry = telemetry,
                            state = state,
                            onSelectPerfLevel = onSelectPerfLevel,
                            onSelectRefreshRate = onSelectRefreshRate,
                            onSelectTouchProfile = onSelectTouchProfile,
                            onToggleGyroLock = onToggleGyroLock,
                            onToggleBypassCharging = onToggleBypassCharging,
                            modifier = Modifier
                                .width(278.dp)
                                .fillMaxHeight()
                                .pointerInput(Unit) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { leftDragAccum = 0f },
                                        onHorizontalDrag = { _, dragAmount ->
                                            leftDragAccum += dragAmount
                                            if (leftDragAccum < -70f) {
                                                leftDragAccum = 0f
                                                onDismiss()
                                            }
                                        }
                                    )
                                }
                        )
                    }

                    // 2. CENTER CLEAR GAME VIEWPORT (~296dp centered; tap anywhere to dismiss)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onDismiss
                            )
                    )

                    // 3. RIGHT PANEL: 278dp wide, symmetrical 12dp from right edge, 27dp radius, 90° Light
                    AnimatedVisibility(
                        visible = visible,
                        enter = slideInHorizontally(animationSpec = tween(220)) { it },
                        exit = slideOutHorizontally(animationSpec = tween(180)) { it }
                    ) {
                        var rightDragAccum by remember { mutableFloatStateOf(0f) }
                        RightToolsPanel(
                            state = state,
                            onCleanRam = onCleanRam,
                            onToggleDnd = onToggleDnd,
                            onToggleRecord = onToggleRecord,
                            onTakeScreenshot = onTakeScreenshot,
                            onToggleEdgeSide = onToggleEdgeSide,
                            onToggleMute = onToggleMute,
                            onBrightnessChange = onBrightnessChange,
                            onVolumeChange = onVolumeChange,
                            onLaunchFloatingApp = onLaunchFloatingApp,
                            modifier = Modifier
                                .width(278.dp)
                                .fillMaxHeight()
                                .pointerInput(Unit) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { rightDragAccum = 0f },
                                        onHorizontalDrag = { _, dragAmount ->
                                            rightDragAccum += dragAmount
                                            if (rightDragAccum > 70f) {
                                                rightDragAccum = 0f
                                                onDismiss()
                                            }
                                        }
                                    )
                                }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LeftPerformancePanel(
    telemetry: TelemetryData,
    state: SidebarControlState,
    onSelectPerfLevel: (String) -> Unit,
    onSelectRefreshRate: (Int) -> Unit,
    onSelectTouchProfile: (String) -> Unit,
    onToggleGyroLock: (Boolean) -> Unit,
    onToggleBypassCharging: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current
    val isLiquid = LocalAppTheme.current == AppThemeMode.LIQUID

    AdaptiveSurface(
        modifier = modifier,
        shape = RoundedCornerShape(27.dp),
        color = if (isLiquid) Color(0x330D1310) else Color(0xF2141915),
        border = BorderStroke(1.2.dp, palette.glassBorderTint),
        normalizedLightX = 0.75f // Left edge (270 degrees)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Live Telemetry Strip (Exact Figma: h=60dp, r=16dp, pad=[6,9], gap=4dp)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0x88101613),
                border = BorderStroke(0.6.dp, palette.glassBorderTint.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = String.format(Locale.US, "%d FPS", telemetry.fps),
                                color = when {
                                    telemetry.fps >= 90 -> palette.primaryContainer
                                    telemetry.fps >= 55 -> AospAccentCyan
                                    telemetry.fps >= 30 -> AospAccentAmber
                                    else -> AospError
                                },
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                style = CompactTextStyle
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = String.format(Locale.US, "%.1fms", telemetry.frameTimeMs),
                                color = AospTextSecondary,
                                fontSize = 9.5.sp,
                                fontFamily = FontFamily.Monospace,
                                style = CompactTextStyle
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (state.isGyroLockActive) {
                                TelemetryBadge(
                                    text = String.format(Locale.US, "GYRO %dHz", state.liveGyroHz),
                                    color = palette.primaryContainer
                                )
                            }
                            if (state.isBypassCharging || telemetry.isBypassCharging) {
                                TelemetryBadge(text = "BYPASS", color = AospAccentCyan)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        MiniStatCell(
                            label = "CPU",
                            value = String.format(Locale.US, "%dM", telemetry.cpuPrimeMhz),
                            sub = String.format(Locale.US, "%d°C", telemetry.cpuTemp.toInt()),
                            subColor = if (telemetry.cpuTemp > 75f) AospError else AospAccentAmber
                        )
                        MiniStatCell(
                            label = "GPU",
                            value = String.format(Locale.US, "%dM", telemetry.gpuMhz),
                            sub = String.format(Locale.US, "%d%%", telemetry.gpuLoadPct),
                            subColor = AospAccentCyan
                        )
                        MiniStatCell(
                            label = "BAT",
                            value = String.format(Locale.US, "%d°C", telemetry.tempBattery.toInt()),
                            sub = String.format(Locale.US, "%.1fW", telemetry.powerWatt),
                            subColor = AospTextSecondary
                        )
                    }
                }
            }

            // 2. Performance Mode (Low -> High: Eco | Balanced | Extreme)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SidebarSectionLabel("Performance Mode")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    listOf("powersave" to "Eco", "balanced" to "Balanced", "extreme" to "Extreme").forEach { (id, title) ->
                        SidebarSelectableChip(
                            title = title,
                            selected = state.perfLevel == id,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSelectPerfLevel(id)
                            }
                        )
                    }
                }
            }

            // 3. Display Refresh Rate (Low -> High: 60 Hz | 90 Hz | 120 Hz)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SidebarSectionLabel("Display Refresh Rate")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    listOf(60, 90, 120).forEach { hz ->
                        SidebarSelectableChip(
                            title = String.format(Locale.US, "%d Hz", hz),
                            selected = state.refreshRate == hz,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSelectRefreshRate(hz)
                            }
                        )
                    }
                }
            }

            // 4. Touch 480Hz Profile (Low -> High: Balanced | MOBA | FPS 480)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SidebarSectionLabel("Touch 480Hz Profile")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    listOf(
                        TouchProfile.PRESET_RHYTHM.name to "Balanced",
                        TouchProfile.PRESET_MOBA.name to "MOBA",
                        TouchProfile.PRESET_FPS_EXTREME.name to "FPS 480"
                    ).forEach { (id, title) ->
                        SidebarSelectableChip(
                            title = title,
                            selected = state.touchProfileName == id,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSelectTouchProfile(id)
                            }
                        )
                    }
                }
            }

            // 5. Hardware Locks (Outer left/right edges: 23dp pill curve; Inner meeting edges: 15dp)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                SidebarSectionLabel("Hardware Locks")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SidebarLockCard(
                        icon = Icons.Default.ScreenRotation,
                        label = "Gyro 400Hz",
                        sublabel = if (state.isGyroLockActive) {
                            String.format(Locale.US, "%d Hz", state.liveGyroHz)
                        } else {
                            "Off"
                        },
                        active = state.isGyroLockActive,
                        shape = RoundedCornerShape(topStart = 23.dp, bottomStart = 23.dp, topEnd = 15.dp, bottomEnd = 15.dp),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleGyroLock(!state.isGyroLockActive)
                        }
                    )
                    SidebarLockCard(
                        icon = Icons.Default.BatteryChargingFull,
                        label = "Bypass",
                        sublabel = if (state.isBypassCharging) "Active" else "Off",
                        active = state.isBypassCharging,
                        shape = RoundedCornerShape(topStart = 15.dp, bottomStart = 15.dp, topEnd = 23.dp, bottomEnd = 23.dp),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleBypassCharging(!state.isBypassCharging)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun RightToolsPanel(
    state: SidebarControlState,
    onCleanRam: () -> Unit,
    onToggleDnd: (Boolean) -> Unit,
    onToggleRecord: () -> Unit,
    onTakeScreenshot: () -> Unit,
    onToggleEdgeSide: () -> Unit,
    onToggleMute: (Boolean) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onVolumeChange: (Float) -> Unit,
    onLaunchFloatingApp: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current
    val isLiquid = LocalAppTheme.current == AppThemeMode.LIQUID

    AdaptiveSurface(
        modifier = modifier,
        shape = RoundedCornerShape(27.dp),
        color = if (isLiquid) Color(0x330D1310) else Color(0xF2141915),
        border = BorderStroke(1.2.dp, palette.glassBorderTint),
        normalizedLightX = 0.25f // Right edge (90 degrees)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Clean Header (no X close button)
            Text(
                text = "Quick Tools",
                color = AospTextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                style = CompactTextStyle
            )

            // 2. Top Sliders Card: Exact Figma h=57dp, r=16dp, pad=[9,10], gap=9dp, row=15dp
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0x88101613),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    SidebarSliderRow(
                        icon = Icons.Default.Brightness6,
                        value = state.brightnessFraction,
                        valueRange = 0.05f..1f,
                        onValueChange = onBrightnessChange
                    )
                    SidebarSliderRow(
                        icon = if (state.isMuted || state.volumeFraction <= 0.01f) {
                            Icons.AutoMirrored.Filled.VolumeOff
                        } else {
                            Icons.AutoMirrored.Filled.VolumeUp
                        },
                        value = state.volumeFraction,
                        valueRange = 0f..1f,
                        onValueChange = onVolumeChange
                    )
                }
            }

            // 3. Quick Tools Grid (3x2 Vertical Compact Tiles — 27dp outer grid corners, 14dp inner corners)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SidebarCompactToolTile(
                        icon = Icons.Default.CleaningServices,
                        label = if (state.isCleaningRam) "Cleaning" else "Clean RAM",
                        sublabel = if (state.lastReclaimedMb > 0L) {
                            String.format(Locale.US, "+%dMB", state.lastReclaimedMb)
                        } else {
                            String.format(Locale.US, "%.1fG free", state.availableRamMb / 1024f)
                        },
                        active = false,
                        shape = RoundedCornerShape(topStart = 27.dp, topEnd = 14.dp, bottomEnd = 14.dp, bottomStart = 14.dp),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onCleanRam()
                        }
                    )
                    SidebarCompactToolTile(
                        icon = Icons.Default.DoNotDisturbOn,
                        label = "DND",
                        sublabel = if (state.isDndEnabled) "Active" else "Off",
                        active = state.isDndEnabled,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleDnd(!state.isDndEnabled)
                        }
                    )
                    SidebarCompactToolTile(
                        icon = Icons.Default.FiberManualRecord,
                        label = "Record",
                        sublabel = if (state.isRecording) "REC" else "Off",
                        active = state.isRecording,
                        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 27.dp, bottomEnd = 14.dp, bottomStart = 14.dp),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleRecord()
                        }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SidebarCompactToolTile(
                        icon = Icons.Default.Screenshot,
                        label = "Capture",
                        sublabel = "PNG",
                        active = false,
                        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomEnd = 14.dp, bottomStart = 27.dp),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onTakeScreenshot()
                        }
                    )
                    SidebarCompactToolTile(
                        icon = Icons.Default.SwapHoriz,
                        label = "Edge",
                        sublabel = if (state.edgeSide == "right") "Right" else "Left",
                        active = false,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleEdgeSide()
                        }
                    )
                    SidebarCompactToolTile(
                        icon = Icons.AutoMirrored.Filled.VolumeOff,
                        label = "Mute",
                        sublabel = if (state.isMuted) "Muted" else "Off",
                        active = state.isMuted,
                        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomEnd = 27.dp, bottomStart = 14.dp),
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleMute(!state.isMuted)
                        }
                    )
                }
            }

            // 4. Floating App Shortcuts Section (100% visible, zero clipping)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SidebarSectionLabel("Floating Apps")
                    Text(
                        text = String.format(Locale.US, "%d apps", state.shortcutApps.size),
                        fontSize = 9.5.sp,
                        color = AospTextTertiary,
                        style = CompactTextStyle
                    )
                }

                if (state.shortcutApps.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0x77101613),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Customize shortcuts in Settings",
                            fontSize = 10.5.sp,
                            color = AospTextSecondary,
                            textAlign = TextAlign.Center,
                            style = CompactTextStyle,
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp)
                        )
                    }
                } else {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (state.shortcutApps.size <= 4) {
                            Arrangement.SpaceBetween
                        } else {
                            Arrangement.spacedBy(6.dp)
                        }
                    ) {
                        items(state.shortcutApps, key = { it.packageName }) { app ->
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .width(58.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onLaunchFloatingApp(app.packageName)
                                    }
                                    .padding(vertical = 2.dp, horizontal = 2.dp)
                            ) {
                                AospAppIcon(
                                    drawable = app.icon,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = app.label,
                                    fontSize = 9.5.sp,
                                    color = AospTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    style = CompactTextStyle
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.18f), RoundedCornerShape(5.dp))
            .border(0.6.dp, color.copy(alpha = 0.6f), RoundedCornerShape(5.dp))
            .padding(horizontal = 5.dp, vertical = 1.5.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 8.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            style = CompactTextStyle
        )
    }
}

@Composable
private fun MiniStatCell(
    label: String,
    value: String,
    sub: String,
    subColor: Color
) {
    Column(
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            fontSize = 8.5.sp,
            color = AospTextTertiary,
            fontFamily = FontFamily.Monospace,
            style = CompactTextStyle
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = AospTextPrimary,
                fontFamily = FontFamily.Monospace,
                style = CompactTextStyle
            )
            Spacer(modifier = Modifier.width(3.dp))
            Text(
                text = sub,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                color = subColor,
                fontFamily = FontFamily.Monospace,
                style = CompactTextStyle
            )
        }
    }
}

@Composable
private fun SidebarSectionLabel(text: String) {
    Text(
        text = text,
        color = AospTextSecondary,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        style = CompactTextStyle
    )
}

@Composable
private fun SidebarSelectableChip(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = LocalThemePalette.current
    val pillShape = RoundedCornerShape(12.dp) // Exact Figma h=24dp, r=12dp (full pill)
    Box(
        modifier = modifier
            .height(24.dp)
            .clip(pillShape)
            .background(if (selected) palette.primaryContainer else Color(0x88141B17))
            .border(
                width = if (selected) 1.dp else 0.5.dp,
                color = if (selected) palette.accent else AospDivider,
                shape = pillShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            fontSize = 10.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) palette.onPrimaryContainer else AospTextPrimary,
            maxLines = 1,
            style = CompactTextStyle
        )
    }
}

@Composable
private fun SidebarLockCard(
    icon: ImageVector,
    label: String,
    sublabel: String,
    active: Boolean,
    shape: RoundedCornerShape = RoundedCornerShape(15.dp),
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = LocalThemePalette.current
    Row(
        modifier = modifier
            .height(46.dp)
            .clip(shape)
            .background(if (active) palette.primaryContainer else Color(0x88141B17))
            .border(
                width = if (active) 1.dp else 0.6.dp,
                color = if (active) palette.accent else AospDivider,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) palette.onPrimaryContainer else palette.primaryContainer,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (active) palette.onPrimaryContainer else AospTextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
            Text(
                text = sublabel,
                fontSize = 9.sp,
                color = if (active) palette.onPrimaryContainer.copy(alpha = 0.82f) else AospTextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = CompactTextStyle
            )
        }
    }
}

@Composable
private fun SidebarCompactToolTile(
    icon: ImageVector,
    label: String,
    sublabel: String,
    active: Boolean,
    shape: RoundedCornerShape = RoundedCornerShape(14.dp),
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val palette = LocalThemePalette.current
    Column(
        modifier = modifier
            .height(62.dp)
            .clip(shape)
            .background(if (active) palette.primaryContainer else Color(0x88141B17))
            .border(
                width = if (active) 1.dp else 0.6.dp,
                color = if (active) palette.accent else AospDivider,
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) palette.onPrimaryContainer else palette.primaryContainer,
            modifier = Modifier.size(17.dp)
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) palette.onPrimaryContainer else AospTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = CompactTextStyle
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = sublabel,
            fontSize = 8.5.sp,
            color = if (active) palette.onPrimaryContainer.copy(alpha = 0.82f) else AospTextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = CompactTextStyle
        )
    }
}

/**
 * Custom ultra-slim interactive slider matching Figma's 15dp row / 4dp track / 12dp circular thumb
 * without Material 3's hidden 48dp minimum vertical padding bloat.
 */
@Composable
private fun SidebarSliderRow(
    icon: ImageVector,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    val palette = LocalThemePalette.current
    val density = LocalDensity.current
    val clamped = value.coerceIn(valueRange.start, valueRange.endInclusive)
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
    val fraction = ((clamped - valueRange.start) / span).coerceIn(0f, 1f)
    val currentOnChange by rememberUpdatedState(onValueChange)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(15.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.primaryContainer,
            modifier = Modifier.size(15.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .height(15.dp)
                .pointerInput(valueRange) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        currentOnChange(valueRange.start + (down.position.x / widthPx).coerceIn(0f, 1f) * span)

                        horizontalDrag(down.id) { change ->
                            change.consume()
                            currentOnChange(valueRange.start + (change.position.x / widthPx).coerceIn(0f, 1f) * span)
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            val thumbSize = 12.dp
            val thumbSizePx = with(density) { thumbSize.toPx() }
            val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(thumbSizePx)
            val thumbOffsetDp = with(density) { ((maxWidthPx - thumbSizePx) * fraction).toDp() }

            // Inactive Track
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(ControlTrackOff)
            )
            // Active Track
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(palette.primaryContainer)
            )
            // Circular Thumb
            Box(
                modifier = Modifier
                    .offset(x = thumbOffsetDp)
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(palette.primaryContainer)
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = String.format(Locale.US, "%d%%", (clamped * 100f).toInt().coerceIn(0, 100)),
            fontSize = 9.5.sp,
            fontFamily = FontFamily.Monospace,
            color = AospTextSecondary,
            modifier = Modifier.width(30.dp),
            textAlign = TextAlign.End,
            style = CompactTextStyle
        )
    }
}
