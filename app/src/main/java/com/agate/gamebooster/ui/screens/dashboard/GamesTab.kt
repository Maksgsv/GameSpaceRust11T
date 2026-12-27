package com.agate.gamebooster.ui.screens.dashboard

import com.agate.gamebooster.nativecore.RustCore

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.ui.components.AppIconView
import com.agate.gamebooster.ui.theme.AppIcons
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Locale
import kotlin.reflect.KProperty1

private val ADD_GAME_CARD_DASH_EFFECT = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f)

private enum class CarouselDisplayState { LOADING, LOADED, EMPTY }

@Composable
internal fun rememberShimmerBrush(): Brush {
    val colorScheme = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "dashboard_shimmer")
    val translateX by transition.animateFloat(
        initialValue = -320f,
        targetValue = 960f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1150, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_x"
    )
    val base = colorScheme.surfaceContainerHigh
    val highlight = colorScheme.surfaceContainerHighest
    return Brush.linearGradient(
        colors = listOf(base, highlight, base),
        start = Offset(translateX, 0f),
        end = Offset(translateX + 320f, 180f)
    )
}

@Composable
internal fun GamesTab(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val onOpenAddGame = remember(stateHolder) { { stateHolder.setAddGameDialogOpen(true) } }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f, fill = false)
            ) {
                Text(
                    text = "Game Space",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "·",
                    fontSize = 14.sp,
                    color = colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                )
                GameLibraryCountText(stateHolder = stateHolder)
            }

            AutoBoostToggleRow(stateHolder = stateHolder)
        }

        Spacer(modifier = Modifier.height(10.dp))

        GamesLibraryCarousel(
            stateHolder = stateHolder,
            onAddGameClick = onOpenAddGame,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(12.dp))

        DeviceStatusStrip(stateHolder = stateHolder)
    }
}

@Composable
private fun GameLibraryCountText(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val gameCount by remember(stateHolder) {
        stateHolder.uiState.map { it.libraryApps.size }.distinctUntilChanged()
    }.collectAsState(initial = stateHolder.uiState.value.libraryApps.size)

    val countLabel = remember(gameCount) {
        if (gameCount == 1) "1 game" else String.format(Locale.US, "%d games", gameCount)
    }
    Text(
        text = countLabel,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        color = colorScheme.onSurfaceVariant,
        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
        maxLines = 1
    )
}

@Composable
private fun AutoBoostToggleRow(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val autoGameDetection by stateHolder.collectSlice(DashboardUiState::autoGameDetection)
    val onToggle = remember(stateHolder) {
        { next: Boolean ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            stateHolder.toggleAutoDetection(next)
        }
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .toggleable(
                value = autoGameDetection,
                role = Role.Switch,
                onValueChange = onToggle
            )
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "Auto-boost",
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = colorScheme.onSurfaceVariant
        )
        Switch(
            checked = autoGameDetection,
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

@Composable
private fun GamesLibraryCarousel(
    stateHolder: DashboardStateHolder,
    onAddGameClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val libraryApps by stateHolder.collectSlice(DashboardUiState::libraryApps)
    val isLibraryLoading by stateHolder.collectSlice(DashboardUiState::isLibraryLoading)
    val selectedPackageName by stateHolder.collectSlice(DashboardUiState::selectedGamePackage)
    val displayState = when {
        isLibraryLoading -> CarouselDisplayState.LOADING
        libraryApps.isNotEmpty() -> CarouselDisplayState.LOADED
        else -> CarouselDisplayState.EMPTY
    }

    BoxWithConstraints(modifier = modifier) {
        val cardGap = 12.dp
        val cardWidth = ((maxWidth - cardGap * 2) / 3f).coerceIn(216.dp, 280.dp)

        AnimatedContent(
            targetState = displayState,
            transitionSpec = {
                (fadeIn(animationSpec = tween(220)) + scaleIn(initialScale = 0.97f, animationSpec = tween(220)))
                    .togetherWith(fadeOut(animationSpec = tween(180)))
            },
            label = "games_carousel_state"
        ) { target ->
            when (target) {
                CarouselDisplayState.LOADING -> {
                    val shimmerBrush = rememberShimmerBrush()
                    LazyRow(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(cardGap),
                        userScrollEnabled = false
                    ) {
                        items(3, key = { idx -> "skeleton_$idx" }) {
                            GameProfileSkeletonCard(cardWidth = cardWidth, shimmerBrush = shimmerBrush)
                        }
                    }
                }
                CarouselDisplayState.LOADED -> {
                    if (libraryApps.isNotEmpty()) {
                        val activePackage = remember(libraryApps, selectedPackageName) {
                            libraryApps.firstOrNull { it.packageName == selectedPackageName }?.packageName
                                ?: libraryApps.first().packageName
                        }
                        LazyRow(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(cardGap)
                        ) {
                            items(libraryApps, key = { it.packageName }) { app ->
                                GameProfileSliderCard(
                                    app = app,
                                    cardWidth = cardWidth,
                                    isSelected = app.packageName == activePackage,
                                    stateHolder = stateHolder
                                )
                            }

                            item(key = "add_game_slider_card") {
                                AddGameSliderCard(cardWidth = cardWidth, onClick = onAddGameClick)
                            }
                        }
                    }
                }
                CarouselDisplayState.EMPTY -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyLibraryCard(onAddGameClick = onAddGameClick)
                    }
                }
            }
        }
    }
}

@Composable
private fun GameProfileSkeletonCard(
    cardWidth: Dp,
    shimmerBrush: Brush
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .width(cardWidth)
            .fillMaxHeight(),
        shape = RoundedCornerShape(16.dp),
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.55f))
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center
            ) {
                val iconSize = (maxHeight - 16.dp).coerceIn(32.dp, 64.dp)
                val iconCorner = (iconSize / 4f).coerceIn(8.dp, 16.dp)
                Box(
                    modifier = Modifier
                        .size(iconSize)
                        .clip(RoundedCornerShape(iconCorner))
                        .background(shimmerBrush)
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant.copy(alpha = 0.35f))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .height(16.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(shimmerBrush)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.48f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(shimmerBrush)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.84f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(shimmerBrush)
                )
                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant.copy(alpha = 0.4f))
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(shimmerBrush)
                    )
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(shimmerBrush)
                    )
                }
            }
        }
    }
}

fun formatActiveFeatureSummary(app: AppEntry): String {
    if (RustCore.isLoaded) {
        return RustCore.nativeConfigFormatFeatureSummary(app.toJson().toString())
    }
    val isEco = app.perfLevel == "powersave"
    val enabled = buildList {
        if (app.isBypassEnabled && !isEco) add("Bypass")
        if (app.isFpsgoDisabled && !isEco) add("FPSGO off")
        if (app.isGyroLockEnabled && !isEco) add("Gyro")
        if (app.isOverlayEnabled) add("Sidebar")
        if (app.saturationBoost.isFinite() && app.saturationBoost > 1.01f) {
            val clamped = app.saturationBoost.coerceIn(1.0f, 2.0f)
            val hundredths = kotlin.math.round(clamped * 100f).toInt()
            val satLabel = if (hundredths % 10 == 0) {
                String.format(Locale.US, "Sat %.1fx", clamped)
            } else {
                String.format(Locale.US, "Sat %.2fx", clamped)
            }
            add(satLabel)
        }
    }
    return if (enabled.isNotEmpty()) enabled.joinToString(" · ") else "Touch ${app.touchProfile.modeLabel}"
}

@Composable
private fun GameProfileSliderCard(
    app: AppEntry,
    cardWidth: Dp,
    isSelected: Boolean,
    stateHolder: DashboardStateHolder
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val perfSubtitle = remember(app.perfLevel, app.refreshRate) {
        val perfShort = when (app.perfLevel) {
            "powersave" -> "Eco"
            "balanced" -> "Balanced"
            else -> "Extreme"
        }
        String.format(Locale.US, "%s · %d Hz", perfShort, app.refreshRate)
    }
    val featureSummary = remember(app) { formatActiveFeatureSummary(app) }
    val onSelect = remember(stateHolder, app.packageName) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            stateHolder.selectGame(app.packageName)
        }
    }
    val onCustomize = remember(stateHolder, app) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            stateHolder.openGameOptions(app)
        }
    }

    Surface(
        onClick = onSelect,
        modifier = Modifier
            .width(cardWidth)
            .fillMaxHeight()
            .semantics { selected = isSelected },
        shape = RoundedCornerShape(16.dp),
        color = colorScheme.surfaceContainer,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant.copy(alpha = 0.55f)
        )
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(
                        if (isSelected) colorScheme.surfaceContainerHigh
                        else colorScheme.surfaceContainerLow
                    ),
                contentAlignment = Alignment.Center
            ) {
                val iconSize = (maxHeight - 16.dp).coerceIn(32.dp, 64.dp)
                val iconCorner = (iconSize / 4f).coerceIn(8.dp, 16.dp)
                val iconShape = remember(iconCorner) { RoundedCornerShape(iconCorner) }
                AppIconView(
                    packageName = app.packageName,
                    modifier = Modifier
                        .size(iconSize)
                        .clip(iconShape)
                        .border(1.dp, colorScheme.outlineVariant.copy(alpha = 0.3f), iconShape)
                )
            }

            HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant.copy(alpha = 0.35f))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Text(
                    text = app.appName,
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = perfSubtitle,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = featureSummary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant.copy(alpha = 0.4f))
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GameCardPlayButton(
                        app = app,
                        isSelected = isSelected,
                        stateHolder = stateHolder,
                        modifier = Modifier.weight(1f)
                    )
                    Surface(
                        onClick = onCustomize,
                        modifier = Modifier.size(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, colorScheme.outlineVariant)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Customize ${app.appName}",
                                tint = colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GameCardPlayButton(
    app: AppEntry,
    isSelected: Boolean,
    stateHolder: DashboardStateHolder,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val isLaunching by stateHolder.collectSlice(DashboardUiState::isLaunching)
    val onPlayClick = remember(stateHolder, app) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            stateHolder.launchGame(app)
        }
    }

    Button(
        onClick = onPlayClick,
        enabled = !isLaunching,
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isSelected) colorScheme.primary else colorScheme.secondaryContainer,
            contentColor = if (isSelected) colorScheme.onPrimary else colorScheme.onSecondaryContainer
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
    ) {
        if (isLaunching) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = if (isSelected) colorScheme.onPrimary else colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = "Starting...", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        } else {
            Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = "Play", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun AddGameSliderCard(
    cardWidth: Dp,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val dashColor = colorScheme.outlineVariant.copy(alpha = 0.7f)
    val onCardClick = remember(onClick) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onClick()
        }
    }

    Box(
        modifier = Modifier
            .width(cardWidth)
            .fillMaxHeight()
            .clip(RoundedCornerShape(16.dp))
            .background(colorScheme.surfaceContainerLow)
            .drawBehind {
                val strokePx = 1.2.dp.toPx()
                val inset = strokePx / 2f + 0.5f
                val cornerPx = (16.dp.toPx() - inset).coerceAtLeast(0f)
                drawRoundRect(
                    color = dashColor,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - inset * 2f, size.height - inset * 2f),
                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                    style = Stroke(width = strokePx, pathEffect = ADD_GAME_CARD_DASH_EFFECT)
                )
            }
            .clickable(role = Role.Button, onClick = onCardClick),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp)
        ) {
            Surface(
                modifier = Modifier.size(56.dp),
                shape = RoundedCornerShape(16.dp),
                color = colorScheme.surfaceContainerHigh
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
            Text("Add game", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = colorScheme.onSurface)
            Text(
                text = "Choose installed apps",
                fontSize = 12.sp,
                color = colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun DeviceStatusStrip(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().height(40.dp),
        shape = RoundedCornerShape(12.dp),
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RootStatusCell(stateHolder = stateHolder, modifier = Modifier.weight(1f))
            StatusStripDivider()
            TempStatusCell(
                label = "SoC",
                stateHolder = stateHolder,
                prop = DashboardUiState::socTempC,
                modifier = Modifier.weight(1f)
            )
            StatusStripDivider()
            TempStatusCell(
                label = "Battery",
                stateHolder = stateHolder,
                prop = DashboardUiState::batTempC,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun StatusStripDivider() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(16.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    )
}

@Composable
private fun RootStatusCell(stateHolder: DashboardStateHolder, modifier: Modifier = Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    val isRootGranted by stateHolder.collectSlice(DashboardUiState::isRootGranted)
    Row(
        modifier = modifier
            .fillMaxHeight()
            .then(
                if (isRootGranted == false) {
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = stateHolder::retryRootCheck)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Root status: No Root. Tap to retry root check."
                        }
                } else {
                    Modifier.semantics(mergeDescendants = true) {}
                }
            ),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = "Root", fontSize = 12.sp, color = colorScheme.onSurfaceVariant)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(
                        when (isRootGranted) {
                            true -> colorScheme.primary
                            false -> colorScheme.error
                            null -> colorScheme.outline
                        }
                    )
            )
            Text(
                text = when (isRootGranted) {
                    true -> "OK"
                    false -> "No Root · Retry"
                    null -> "Checking"
                },
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isRootGranted == false) colorScheme.error else colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TempStatusCell(
    label: String,
    stateHolder: DashboardStateHolder,
    prop: KProperty1<DashboardUiState, Int?>,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val tempC by stateHolder.collectSlice(prop)
    val isTelemetryLoaded by stateHolder.collectSlice(DashboardUiState::isTelemetryLoaded)
    val tempText = remember(tempC) {
        tempC?.let { String.format(Locale.US, "%d°C", it) } ?: "--"
    }
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, fontSize = 12.sp, color = colorScheme.onSurfaceVariant)
        AnimatedContent(
            targetState = isTelemetryLoaded,
            transitionSpec = { fadeIn(tween(180)).togetherWith(fadeOut(tween(140))) },
            label = "temp_status_$label"
        ) { loaded ->
            if (!loaded) {
                val shimmerBrush = rememberShimmerBrush()
                Box(
                    modifier = Modifier
                        .width(36.dp)
                        .height(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(shimmerBrush)
                )
            } else {
                Text(
                    text = tempText,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurface,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                )
            }
        }
    }
}

@Composable
private fun EmptyLibraryCard(onAddGameClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val onClick = remember(onAddGameClick) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            onAddGameClick()
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth(0.92f)
            .widthIn(max = 420.dp)
            .padding(8.dp),
        shape = RoundedCornerShape(20.dp),
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = AppIcons.SportsEsports,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(36.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text("No games added yet", color = colorScheme.onSurface, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Add games or apps to customize hardware performance profiles.",
                color = colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onClick,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Icon(imageVector = Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Add game", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
