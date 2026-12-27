package com.agate.gamebooster.ui.screens.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.components.AppIconView
import com.agate.gamebooster.ui.components.TouchTuningControls
import com.agate.gamebooster.ui.screens.sidebar.SATURATION_MAX
import com.agate.gamebooster.ui.screens.sidebar.SATURATION_MIN
import com.agate.gamebooster.ui.screens.sidebar.SATURATION_RANGE
import com.agate.gamebooster.ui.screens.sidebar.computeSliderValue
import com.agate.gamebooster.ui.screens.sidebar.formatSaturationLabel
import com.agate.gamebooster.ui.screens.sidebar.snapSaturationLevel
import com.agate.gamebooster.ui.theme.AppIcons
import java.util.Locale

private val PERF_LEVEL_OPTIONS = listOf(
    "powersave" to "Eco Saver",
    "balanced" to "Balanced",
    "extreme" to "Extreme 3.0G"
)
private val REFRESH_RATE_OPTIONS = listOf(60 to "60 Hz", 90 to "90 Hz", 120 to "120 Hz")
private val CompactProfileTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false)
)
private val TouchProfileSaver = listSaver<TouchProfile, Any>(
    save = {
        listOf(
            it.isCustom, it.gameMode, it.tapSensitivity, it.followPerformance,
            it.aimSensitivity, it.tapStability, it.edgeFilter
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
    isRootGranted: Boolean? = true,
    isLaunching: Boolean = false,
    onDismiss: () -> Unit,
    onLaunch: (DashboardGameProfileUpdate) -> Unit,
    onRemoveFromLibrary: () -> Unit,
    onSaveProfile: (DashboardGameProfileUpdate) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme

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
    var saturationBoost by rememberSaveable(app.packageName) { mutableFloatStateOf(snapSaturationLevel(app.saturationBoost)) }
    var showRemoveConfirm by remember { mutableStateOf(false) }

    fun buildUpdate() = DashboardGameProfileUpdate(
        perfLevel = perfLevel,
        refreshRate = refreshRate,
        touchProfile = customTouchProfile,
        touchModified = hasTouchEdits,
        bypass = isBypass,
        hud = isOverlay,
        gyroLock = isGyroLock,
        fpsgoBypass = isFpsgoBypass,
        saturationBoost = snapSaturationLevel(saturationBoost)
    )

    if (showRemoveConfirm) {
        ConfirmActionDialog(
            title = "Remove from Game Space?",
            message = "${app.appName} will no longer appear in your library or trigger automatic game boosting.",
            confirmLabel = "Remove",
            confirmColor = colorScheme.error,
            onConfirm = {
                showRemoveConfirm = false
                onRemoveFromLibrary()
            },
            onDismiss = { showRemoveConfirm = false }
        )
    }

    CompositionLocalProvider(LocalMinimumInteractiveComponentEnforcement provides false) {
        DashboardModalDialog(
            onDismiss = onDismiss,
            maxWidth = 680.dp,
            heightModifier = Modifier.fillMaxHeight(0.94f),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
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
                IconButton(onClick = onDismiss, modifier = Modifier.size(38.dp)) {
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
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ProfileChipSection(
                        title = "Performance Level",
                        options = PERF_LEVEL_OPTIONS,
                        selectedKey = perfLevel,
                        fontSize = 10f,
                        onSelect = { perfLevel = it }
                    )

                    ProfileChipSection(
                        title = "Display Refresh Rate",
                        options = REFRESH_RATE_OPTIONS,
                        selectedKey = refreshRate,
                        fontSize = 10.5f,
                        onSelect = { refreshRate = it }
                    )

                    ProfileSaturationSliderCard(
                        saturation = saturationBoost,
                        onSaturationChange = { saturationBoost = it }
                    )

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

                    GyroProfileToggleCard(
                        isEco = isEco,
                        checked = isGyroLock && !isEco,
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
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = colorScheme.error)
                    ) {
                        Icon(AppIcons.DeleteOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Remove from Game Space", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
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
                ) { Text("Cancel", fontSize = 12.sp) }

                Spacer(modifier = Modifier.width(8.dp))

                OutlinedButton(
                    onClick = { onSaveProfile(buildUpdate()) },
                    modifier = Modifier.height(38.dp),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                ) { Text("Save Profile", fontSize = 12.sp, color = colorScheme.primary) }

                Spacer(modifier = Modifier.width(8.dp))

                Button(
                    onClick = { onLaunch(buildUpdate()) },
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
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Launch Now", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun GyroProfileToggleCard(
    isEco: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val gyroHardwareInfo by GyroBoostController.hardwareInfo.collectAsState()
    val gyroHzLabel = if (gyroHardwareInfo.isAvailable && gyroHardwareInfo.maxRateHz > 0) {
        String.format(Locale.US, "%dHz", gyroHardwareInfo.maxRateHz)
    } else {
        "400Hz"
    }
    val subtitle = when {
        isEco -> "Inactive in Eco Saver mode"
        !gyroHardwareInfo.isAvailable && gyroHardwareInfo.sensorName != "Unavailable" ->
            "Hardware gyroscope unavailable"
        else -> "Zero-latency $gyroHzLabel IMU polling (0ms FIFO)"
    }
    CompactProfileToggleCard(
        title = "Gyro $gyroHzLabel Lock",
        subtitle = subtitle,
        checked = checked,
        enabled = !isEco,
        onCheckedChange = onCheckedChange
    )
}

@Composable
private fun ProfileSaturationSliderCard(
    saturation: Float,
    onSaturationChange: (Float) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val snapped = snapSaturationLevel(saturation)
    val isBoosted = snapped > 1.005f
    val fraction = ((snapped - SATURATION_MIN) / (SATURATION_MAX - SATURATION_MIN)).coerceIn(0f, 1f)
    val valueText = formatSaturationLabel(snapped)
    val modeTag = when {
        snapped <= 1.005f -> "Stock"
        snapped >= 1.75f -> "Max Vivid"
        else -> "Vivid"
    }
    val currentValue by rememberUpdatedState(snapped)
    val currentOnChange by rememberUpdatedState(onSaturationChange)

    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Saturation Boost",
                color = colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isBoosted) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colorScheme.surfaceContainerHigh)
                            .border(0.6.dp, colorScheme.outlineVariant, CircleShape)
                            .clickable(role = Role.Button) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                currentOnChange(SATURATION_MIN)
                            }
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Reset",
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.primary,
                            style = CompactProfileTextStyle
                        )
                    }
                }
                Text(
                    text = "$valueText · $modeTag",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (isBoosted) colorScheme.primary else colorScheme.onSurfaceVariant,
                    style = CompactProfileTextStyle.copy(fontFeatureSettings = "tnum")
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = colorScheme.surfaceContainer,
            border = BorderStroke(
                width = if (isBoosted) 0.9.dp else 0.6.dp,
                color = if (isBoosted) colorScheme.primary.copy(alpha = 0.65f) else colorScheme.outlineVariant.copy(alpha = 0.65f)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    contentDescription = "Saturation Boost"
                    stateDescription = "$valueText $modeTag"
                    progressBarRangeInfo = ProgressBarRangeInfo(current = snapped, range = SATURATION_RANGE, steps = 19)
                    setProgress { target ->
                        if (!target.isFinite()) return@setProgress false
                        currentOnChange(snapSaturationLevel(target))
                        true
                    }
                }
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                val widthPx = size.width.toFloat().coerceAtLeast(1f)
                                var lastSnapped = currentValue
                                val first = snapSaturationLevel(computeSliderValue(down.position.x, widthPx, SATURATION_RANGE))
                                if (first != lastSnapped) {
                                    lastSnapped = first
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    currentOnChange(first)
                                }
                                horizontalDrag(down.id) { change ->
                                    change.consume()
                                    val next = snapSaturationLevel(computeSliderValue(change.position.x, widthPx, SATURATION_RANGE))
                                    if (next != lastSnapped) {
                                        lastSnapped = next
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        currentOnChange(next)
                                    }
                                }
                            }
                        },
                    contentAlignment = Alignment.CenterStart
                ) {
                    val thumbSize = 14.dp
                    val thumbSizePx = with(density) { thumbSize.toPx() }
                    val maxWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(thumbSizePx)
                    val thumbOffsetDp = with(density) { ((maxWidthPx - thumbSizePx) * fraction).toDp() }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(colorScheme.surfaceContainerHighest)
                    )
                    Box(
                        modifier = Modifier
                            .width(thumbOffsetDp + (thumbSize / 2))
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(colorScheme.primary)
                    )
                    Box(
                        modifier = Modifier
                            .offset(x = thumbOffsetDp)
                            .size(thumbSize)
                            .clip(CircleShape)
                            .background(colorScheme.primary)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "1.0x Stock",
                        fontSize = 9.sp,
                        color = colorScheme.onSurfaceVariant,
                        style = CompactProfileTextStyle.copy(fontFeatureSettings = "tnum")
                    )
                    Text(
                        text = "1.5x",
                        fontSize = 9.sp,
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        style = CompactProfileTextStyle.copy(fontFeatureSettings = "tnum")
                    )
                    Text(
                        text = "2.0x Vivid",
                        fontSize = 9.sp,
                        color = colorScheme.onSurfaceVariant,
                        style = CompactProfileTextStyle.copy(fontFeatureSettings = "tnum")
                    )
                }
            }
        }
    }
}

@Composable
private fun <K> ProfileChipSection(
    title: String,
    options: List<Pair<K, String>>,
    selectedKey: K,
    fontSize: Float,
    onSelect: (K) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            options.forEach { (key, label) ->
                SelectableOptionChip(
                    label = label,
                    selected = selectedKey == key,
                    onClick = { onSelect(key) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(9.dp),
                    unselectedColor = MaterialTheme.colorScheme.surfaceContainer,
                    height = 34.dp,
                    fontSize = fontSize.sp,
                    hapticOnSelect = true
                )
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
    val shape = RoundedCornerShape(10.dp)

    Surface(
        shape = shape,
        color = if (enabled) colorScheme.surfaceContainer else colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clip(shape)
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
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
