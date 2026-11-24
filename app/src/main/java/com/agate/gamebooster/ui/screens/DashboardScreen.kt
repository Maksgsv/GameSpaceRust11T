package com.agate.gamebooster.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import kotlin.math.absoluteValue
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.kernel.XiaomiTouchController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.ui.theme.*
import com.agate.gamebooster.ui.theme.liquid.AdaptiveSurface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun DashboardScreen() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) } // 0: Games, 1: Settings, 2: Hardware Tuning
    var libraryApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var selectedGameForOption by remember { mutableStateOf<AppEntry?>(null) }
    var isAddGameDialogOpen by remember { mutableStateOf(false) }
    var autoGameDetection by remember { mutableStateOf(true) }

    // Global toggle states
    var isGlobalHudEnabled by remember { mutableStateOf(FloatingOverlayService.isRunning) }
    var isGlobalCpuLockEnabled by remember { mutableStateOf(true) }
    var isGlobalBypassEnabled by remember { mutableStateOf(true) }
    val isGlobalGyroLockEnabled by GyroBoostController.isManualLockEnabled.collectAsState()
    val isGyroHardwareActive by GyroBoostController.isLocked.collectAsState()
    val liveGyroHz by GyroBoostController.measuredHz.collectAsState()
    val gyroHardwareInfo by GyroBoostController.hardwareInfo.collectAsState()
    var isTelemetryShieldEnabled by remember { mutableStateOf(GameConfigManager.isTelemetryShieldEnabled(context)) }
    var isBackgroundKillerEnabled by remember { mutableStateOf(GameConfigManager.isBackgroundKillerEnabled(context)) }
    var isThermalBypassEnabled by remember { mutableStateOf(GameConfigManager.isThermalBypassEnabled(context)) }
    var availableRamMb by remember { mutableLongStateOf(0L) }
    var lastReclaimedMb by remember { mutableLongStateOf(0L) }
    var isCleaning by remember { mutableStateOf(false) }
    var isAuditingTelemetry by remember { mutableStateOf(false) }
    var auditReport by remember { mutableStateOf<TelemetryAndBackgroundController.TelemetryVerificationReport?>(null) }
    var isAuditDialogOpen by remember { mutableStateOf(false) }
    var sidebarEdgeSide by remember { mutableStateOf(GameConfigManager.getSidebarEdge(context)) }
    var sidebarShortcutCount by remember { mutableIntStateOf(0) }
    var isShortcutsDialogOpen by remember { mutableStateOf(false) }

    val telemetryController = remember { TelemetryAndBackgroundController() }

    fun refreshLibrary() {
        coroutineScope.launch(Dispatchers.IO) {
            GyroBoostController.inspectHardware(context)
            val allApps = GameConfigManager.loadAllInstalledApps(context)
            val added = allApps.filter { it.isAddedToLibrary }
            val ram = telemetryController.getAvailableRamMb()
            val shortcutsCount = GameConfigManager.getSidebarShortcutPackages(context).size
            withContext(Dispatchers.Main) {
                libraryApps = added
                availableRamMb = ram
                sidebarShortcutCount = shortcutsCount
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshLibrary()
    }

    // Horizontal Console Layout
    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(if (LocalAppTheme.current == AppThemeMode.LIQUID) Color(0xFF0A0D0B) else AospBg)
    ) {
        // 1. LEFT CONSOLE NAVIGATION RAIL (Thumb Reachable)
        AospLandscapeNavRail(
            selectedTab = selectedTab,
            onTabSelected = { selectedTab = it },
            libraryCount = libraryApps.size,
            availableRamMb = availableRamMb
        )

        // 2. MAIN CONSOLE CONTENT VIEW
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.End))
                .padding(start = 16.dp, end = 20.dp, top = 34.dp, bottom = 12.dp)
        ) {
            when (selectedTab) {
                0 -> AospLandscapeGamesTab(
                    libraryApps = libraryApps,
                    autoGameDetection = autoGameDetection,
                    onToggleAutoDetection = { autoGameDetection = it },
                    onAddGameClick = { isAddGameDialogOpen = true },
                    onMenuClick = { selectedGameForOption = it },
                    onLaunchGame = { app ->
                        launchGameWithExtremeMode(context, app)
                    }
                )
                1 -> AospLandscapeSettingsTab(
                    isGlobalCpuLockEnabled = isGlobalCpuLockEnabled,
                    onToggleGlobalCpuLock = { isGlobalCpuLockEnabled = it },
                    isGlobalBypassEnabled = isGlobalBypassEnabled,
                    onToggleGlobalBypass = { isGlobalBypassEnabled = it },
                    isGlobalGyroLockEnabled = isGlobalGyroLockEnabled,
                    onToggleGlobalGyroLock = { enable ->
                        coroutineScope.launch(Dispatchers.IO) {
                            GyroBoostController.setManualLock(context, enable)
                        }
                    },
                    gyroHardwareInfo = gyroHardwareInfo,
                    isGlobalHudEnabled = isGlobalHudEnabled,
                    onToggleGlobalHud = { enable ->
                        isGlobalHudEnabled = enable
                        toggleFloatingOverlay(context, enable)
                    },
                    sidebarEdgeSide = sidebarEdgeSide,
                    onSelectSidebarEdge = { edge ->
                        sidebarEdgeSide = edge
                        GameConfigManager.setSidebarEdge(context, edge)
                        FloatingOverlayService.refreshEdgePosition()
                    },
                    sidebarShortcutCount = sidebarShortcutCount,
                    onCustomizeSidebarShortcuts = { isShortcutsDialogOpen = true },
                    isTelemetryShieldEnabled = isTelemetryShieldEnabled,
                    onToggleTelemetryShield = { enable ->
                        isTelemetryShieldEnabled = enable
                        GameConfigManager.setTelemetryShieldEnabled(context, enable)
                        TelemetryAndBackgroundController.isTelemetryShieldEnabled = enable
                        coroutineScope.launch(Dispatchers.IO) {
                            if (enable) {
                                telemetryController.disableAllTelemetry()
                            } else {
                                telemetryController.restoreTelemetry()
                            }
                        }
                    },
                    isBackgroundKillerEnabled = isBackgroundKillerEnabled,
                    onToggleBackgroundKiller = { enable ->
                        isBackgroundKillerEnabled = enable
                        GameConfigManager.setBackgroundKillerEnabled(context, enable)
                        TelemetryAndBackgroundController.isBackgroundKillerEnabled = enable
                    },
                    isThermalBypassEnabled = isThermalBypassEnabled,
                    onToggleThermalBypass = { enable ->
                        isThermalBypassEnabled = enable
                        GameConfigManager.setThermalBypassEnabled(context, enable)
                    },
                    onRepairLegacyTelemetry = {
                        coroutineScope.launch(Dispatchers.IO) {
                            telemetryController.repairLegacyTelemetryChanges(context)
                        }
                    },
                    availableRamMb = availableRamMb,
                    lastReclaimedMb = lastReclaimedMb,
                    isCleaning = isCleaning,
                    onCleanBackgroundApps = {
                        isCleaning = true
                        coroutineScope.launch(Dispatchers.IO) {
                            val res = telemetryController.clearBackgroundProcesses(context)
                            withContext(Dispatchers.Main) {
                                lastReclaimedMb = res.freedMemMb
                                availableRamMb = res.availableRamMb
                                isCleaning = false
                            }
                        }
                    },
                    isAuditing = isAuditingTelemetry,
                    onAuditTelemetry = {
                        isAuditingTelemetry = true
                        coroutineScope.launch(Dispatchers.IO) {
                            val report = telemetryController.runLiveVerification()
                            withContext(Dispatchers.Main) {
                                auditReport = report
                                isAuditingTelemetry = false
                                isAuditDialogOpen = true
                            }
                        }
                    }
                )
                2 -> AospLandscapeTuningTab(
                    context = context,
                    isGyroLockEnabled = isGlobalGyroLockEnabled,
                    isGyroHardwareActive = isGyroHardwareActive,
                    liveGyroHz = liveGyroHz,
                    gyroHardwareInfo = gyroHardwareInfo,
                    onToggleGyroLock = { enable ->
                        coroutineScope.launch(Dispatchers.IO) {
                            GyroBoostController.setManualLock(context, enable)
                        }
                    }
                )
            }
        }
    }

    // Modal Advanced Game Profile Dialog (Triggered by 3-dots button)
    if (selectedGameForOption != null) {
        AospAdvancedGameProfileDialog(
            app = selectedGameForOption!!,
            onDismiss = { selectedGameForOption = null },
            onLaunch = { perfLevel, refreshRate, touchProfile, bypass, hud, gyroLock, fpsgoBypass ->
                val baseApp = selectedGameForOption!!
                val pkg = baseApp.packageName
                selectedGameForOption = null
                coroutineScope.launch(Dispatchers.IO) {
                    GameConfigManager.setGamePerfLevel(context, pkg, perfLevel)
                    GameConfigManager.setGameRefreshRate(context, pkg, refreshRate)
                    GameConfigManager.setGameTouchProfile(context, pkg, touchProfile.name)
                    GameConfigManager.setAppBypassCharging(context, pkg, bypass)
                    GameConfigManager.setAppOverlayEnabled(context, pkg, hud)
                    GameConfigManager.setAppGyroLockEnabled(context, pkg, gyroLock)
                    GameConfigManager.setAppFpsgoDisabled(context, pkg, fpsgoBypass)
                    refreshLibrary()
                }
                val updatedApp = baseApp.copy(
                    perfLevel = perfLevel,
                    refreshRate = refreshRate,
                    touchProfileName = touchProfile.name,
                    isBypassEnabled = bypass,
                    isOverlayEnabled = hud,
                    isGyroLockEnabled = gyroLock,
                    isFpsgoDisabled = fpsgoBypass,
                    isCpuLockEnabled = (perfLevel == "extreme")
                )
                launchGameWithExtremeMode(context, updatedApp)
            },
            onRemoveFromLibrary = {
                val pkg = selectedGameForOption!!.packageName
                selectedGameForOption = null
                coroutineScope.launch(Dispatchers.IO) {
                    GameConfigManager.setGameEnabled(context, pkg, false)
                    refreshLibrary()
                }
            },
            onSaveProfile = { perfLevel, refreshRate, touchProfile, bypass, hud, gyroLock, fpsgoBypass ->
                val pkg = selectedGameForOption!!.packageName
                selectedGameForOption = null
                coroutineScope.launch(Dispatchers.IO) {
                    GameConfigManager.setGamePerfLevel(context, pkg, perfLevel)
                    GameConfigManager.setGameRefreshRate(context, pkg, refreshRate)
                    GameConfigManager.setGameTouchProfile(context, pkg, touchProfile.name)
                    GameConfigManager.setAppBypassCharging(context, pkg, bypass)
                    GameConfigManager.setAppOverlayEnabled(context, pkg, hud)
                    GameConfigManager.setAppGyroLockEnabled(context, pkg, gyroLock)
                    GameConfigManager.setAppFpsgoDisabled(context, pkg, fpsgoBypass)
                    refreshLibrary()
                }
            }
        )
    }

    // Landscape Modal Dialog: Add Games & Apps
    if (isAddGameDialogOpen) {
        AospLandscapeAddGameDialog(
            onDismiss = {
                isAddGameDialogOpen = false
                refreshLibrary()
            }
        )
    }

    // Landscape Modal Dialog: Customize Floating Sidebar App Shortcuts
    if (isShortcutsDialogOpen) {
        AospSidebarShortcutsDialog(
            onDismiss = {
                isShortcutsDialogOpen = false
                FloatingOverlayService.refreshShortcuts()
                refreshLibrary()
            }
        )
    }

    // Landscape Modal Dialog: Telemetry Protection Audit
    if (isAuditDialogOpen && auditReport != null) {
        AospLandscapeAuditDialog(
            report = auditReport!!,
            onDismiss = { isAuditDialogOpen = false },
            onReAudit = {
                isAuditingTelemetry = true
                coroutineScope.launch(Dispatchers.IO) {
                    val report = telemetryController.runLiveVerification()
                    withContext(Dispatchers.Main) {
                        auditReport = report
                        isAuditingTelemetry = false
                    }
                }
            }
        )
    }
}

// ======================================================================================
// LEFT CONSOLE RAIL NAVIGATION (Ergonomic thumb reachability in landscape)
// ======================================================================================
@Composable
private fun AospLandscapeNavRail(
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    libraryCount: Int,
    availableRamMb: Long
) {
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current

    AdaptiveSurface(
        modifier = Modifier
            .fillMaxHeight()
            .width(88.dp)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start))
            .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Start)),
        shape = RoundedCornerShape(0.dp),
        color = AospSurfaceContainerLow,
        border = BorderStroke(1.dp, AospDivider),
        normalizedLightX = 0.75f // Sisi Kiri (270° perimeter reflection)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 12.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Brand Logo / Header Badge
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(palette.primaryContainer, palette.accent.copy(alpha = 0.8f))
                        )
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.3f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "GS",
                    color = palette.onPrimaryContainer,
                    fontWeight = FontWeight.Black,
                    fontSize = 15.sp
                )
            }

            // Tabs Column
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AospNavRailItem(
                    label = "Games",
                    icon = Icons.Default.SportsEsports,
                    isSelected = selectedTab == 0,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onTabSelected(0)
                    }
                )
                AospNavRailItem(
                    label = "Settings",
                    icon = Icons.Default.Tune,
                    isSelected = selectedTab == 1,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onTabSelected(1)
                    }
                )
                AospNavRailItem(
                    label = "Tuning",
                    icon = Icons.Default.Speed,
                    isSelected = selectedTab == 2,
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onTabSelected(2)
                    }
                )
            }

            // Bottom RAM Status Pill
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = palette.secondary.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "RAM",
                        fontSize = 9.sp,
                        color = AospTextSecondary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = String.format(Locale.US, "%.1fG", availableRamMb / 1024f),
                        fontSize = 10.sp,
                        color = palette.primaryContainer,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun AospNavRailItem(
    label: String,
    icon: ImageVector,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalThemePalette.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) palette.primary else Color.Transparent,
        border = if (isSelected) BorderStroke(1.2.dp, palette.primaryContainer) else null,
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (isSelected) palette.primaryContainer else AospTextSecondary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                fontSize = 10.sp,
                color = if (isSelected) palette.primaryContainer else AospTextSecondary,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
            )
        }
    }
}

// ======================================================================================
// TAB 0: GAMES (Landscape Console Grid with 3-Dots Advanced Option)
// ======================================================================================
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AospLandscapeGamesTab(
    libraryApps: List<AppEntry>,
    autoGameDetection: Boolean,
    onToggleAutoDetection: (Boolean) -> Unit,
    onAddGameClick: () -> Unit,
    onMenuClick: (AppEntry) -> Unit,
    onLaunchGame: (AppEntry) -> Unit
) {
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current

    Column(modifier = Modifier.fillMaxSize()) {
        // Compact Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Game Space",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = AospTextPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = palette.secondary
                ) {
                    Text(
                        text = "${libraryApps.size} GAMES",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.primaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // Right Actions: Auto-detect toggle + Add Game Button (Thumb reachable)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Compact Auto-detect switch pill
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = AospSurfaceContainerHigh,
                    modifier = Modifier.clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleAutoDetection(!autoGameDetection)
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Auto-boost",
                            fontSize = 11.sp,
                            color = AospTextSecondary,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Switch(
                            checked = autoGameDetection,
                            onCheckedChange = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onToggleAutoDetection(it)
                            },
                            modifier = Modifier.height(24.dp),
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = palette.onPrimaryContainer,
                                checkedTrackColor = palette.primaryContainer,
                                uncheckedThumbColor = AospTextTertiary,
                                uncheckedTrackColor = ControlTrackOff
                            )
                        )
                    }
                }

                // Add Game Button (Right Thumb Accessible)
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onAddGameClick()
                    },
                    modifier = Modifier.height(38.dp),
                    shape = RoundedCornerShape(19.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryContainer,
                        contentColor = palette.onPrimaryContainer
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Add game",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Games HorizontalPager + LazyRow Selection Carousel
        if (libraryApps.isNotEmpty()) {
            val pagerState = rememberPagerState(
                initialPage = 0,
                pageCount = { libraryApps.size }
            )
            val coroutineScope = rememberCoroutineScope()

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 6.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // 1. HorizontalPager for Featured 3D Game Cards
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(horizontal = 200.dp),
                    pageSpacing = 16.dp,
                    beyondBoundsPageCount = 1,
                    flingBehavior = PagerDefaults.flingBehavior(state = pagerState)
                ) { page ->
                    val app = libraryApps[page]
                    val density = LocalDensity.current

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
                                val absOffset = pageOffset.absoluteValue

                                // Smooth scale transition
                                val scale = lerp(0.88f, 1.0f, 1f - absOffset.coerceIn(0f, 1f))
                                scaleX = scale
                                scaleY = scale

                                // Smooth alpha fade
                                alpha = lerp(0.55f, 1.0f, 1f - absOffset.coerceIn(0f, 1f))

                                // 3D rotation & depth perspective
                                rotationY = pageOffset * -15f
                                cameraDistance = 16f * density.density
                                shadowElevation = (8f + 16f * (1f - absOffset.coerceIn(0f, 1f))) * density.density
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
                        val cardLightAngle = ((-pageOffset * 0.25f) % 1.0f + 1.0f) % 1.0f

                        AospPagerGameCard(
                            app = app,
                            normalizedLightX = cardLightAngle,
                            onMenuClick = { onMenuClick(app) },
                            onPlayClick = { onLaunchGame(app) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))

                // 2. Synchronized LazyRow Game Thumbnail Strip / Indicator
                AospLandscapeGameThumbnailRow(
                    games = libraryApps,
                    pagerState = pagerState,
                    onSelectGame = { index ->
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(index)
                        }
                    }
                )
            }
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                AospLandscapeEmptyLibrary(onAddGameClick = onAddGameClick)
            }
        }
    }
}

// ======================================================================================
// PAGER GAME CARD (CENTER ICON TOP, 1x2 LAUNCH BUTTON & 1x1 3-DOTS BUTTON)
// ======================================================================================
@Composable
private fun AospPagerGameCard(
    app: AppEntry,
    modifier: Modifier = Modifier,
    normalizedLightX: Float = 0.0f,
    onMenuClick: () -> Unit,
    onPlayClick: () -> Unit
) {
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current

    AdaptiveSurface(
        modifier = modifier
            .fillMaxWidth()
            .height(214.dp),
        shape = RoundedCornerShape(24.dp),
        color = AospSurfaceContainer,
        normalizedLightX = normalizedLightX
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Icon Game di Tengah Atas
            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AospAppIcon(
                    drawable = app.icon,
                    modifier = Modifier
                        .size(62.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .border(1.5.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(18.dp))
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = app.appName,
                    color = AospTextPrimary,
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(2.dp))
                val perfLabel = when (app.perfLevel) {
                    "extreme" -> "Extreme (3.0G)"
                    "powersave" -> "Eco Saver"
                    else -> "Balanced"
                }
                Text(
                    text = "$perfLabel · ${app.refreshRate}Hz · 480Hz",
                    color = palette.primaryContainer,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            // Action Row: Launch Button (1x2 proportion) + 3-Dots Button (1x1 proportion)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Launch Button (1x2 proportion / wide pill)
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onPlayClick()
                    },
                    modifier = Modifier
                        .weight(2f)
                        .height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.primaryContainer,
                        contentColor = palette.onPrimaryContainer
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play",
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "PLAY",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp
                    )
                }

                // 3-Dots Button (1x1 proportion / square pill)
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onMenuClick()
                    },
                    modifier = Modifier.size(44.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = AospSurfaceContainerHigh,
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Options",
                            tint = AospTextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

// ======================================================================================
// SYNCHRONIZED LAZYROW THUMBNAIL INDICATOR
// ======================================================================================
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AospLandscapeGameThumbnailRow(
    games: List<AppEntry>,
    pagerState: androidx.compose.foundation.pager.PagerState,
    modifier: Modifier = Modifier,
    onSelectGame: (Int) -> Unit
) {
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current
    val thumbnailListState = rememberLazyListState()

    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val screenWidthPx = with(density) { configuration.screenWidthDp.dp.toPx() }
    val thumbnailWidthPx = with(density) { 50.dp.toPx() }
    val thumbnailCenterOffset = ((screenWidthPx - thumbnailWidthPx) / 2f).toInt()

    LaunchedEffect(pagerState.currentPage) {
        if (games.isNotEmpty()) {
            thumbnailListState.animateScrollToItem(
                index = pagerState.currentPage.coerceIn(0, games.size - 1),
                scrollOffset = -thumbnailCenterOffset
            )
        }
    }

    LazyRow(
        state = thumbnailListState,
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp),
        contentPadding = PaddingValues(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        itemsIndexed(games, key = { _, app -> app.packageName }) { index, app ->
            val isSelected = pagerState.currentPage == index
            val distance = ((pagerState.currentPage - index) + pagerState.currentPageOffsetFraction).absoluteValue
            val thumbScale = lerp(0.85f, 1.15f, (1f - distance.coerceIn(0f, 1f)))

            Box(
                modifier = Modifier
                    .size(42.dp)
                    .graphicsLayer {
                        scaleX = thumbScale
                        scaleY = thumbScale
                    }
                    .clip(RoundedCornerShape(12.dp))
                    .border(
                        width = if (isSelected) 2.dp else 1.dp,
                        color = if (isSelected) palette.primaryContainer else Color.White.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .background(if (isSelected) palette.primary.copy(alpha = 0.5f) else AospSurfaceContainerHigh)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSelectGame(index)
                    },
                contentAlignment = Alignment.Center
            ) {
                AospAppIcon(
                    drawable = app.icon,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            }
        }
    }
}

@Composable
private fun AospLandscapeEmptyLibrary(onAddGameClick: () -> Unit) {
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current

    AdaptiveSurface(
        modifier = Modifier
            .width(420.dp)
            .padding(16.dp),
        shape = RoundedCornerShape(20.dp),
        color = AospSurfaceContainer
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Default.SportsEsports,
                contentDescription = null,
                tint = AospTextTertiary,
                modifier = Modifier.size(36.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "No games added yet",
                color = AospTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Add games or apps to customize hardware performance profiles.",
                color = AospTextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onAddGameClick()
                },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.primaryContainer,
                    contentColor = palette.onPrimaryContainer
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Add Games",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

// ======================================================================================
// ADVANCED GAME PROFILE DIALOG (3-Dots Option for Game Profile)
// ======================================================================================
@Composable
private fun AospAdvancedGameProfileDialog(
    app: AppEntry,
    onDismiss: () -> Unit,
    onLaunch: (perfLevel: String, refreshRate: Int, touchProfile: TouchProfile, bypass: Boolean, hud: Boolean, gyroLock: Boolean, fpsgoBypass: Boolean) -> Unit,
    onRemoveFromLibrary: () -> Unit,
    onSaveProfile: (perfLevel: String, refreshRate: Int, touchProfile: TouchProfile, bypass: Boolean, hud: Boolean, gyroLock: Boolean, fpsgoBypass: Boolean) -> Unit
) {
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current

    var perfLevel by remember { mutableStateOf(app.perfLevel) }
    var refreshRate by remember { mutableIntStateOf(app.refreshRate) }
    var selectedTouchProfileName by remember { mutableStateOf(app.touchProfileName) }
    var isBypass by remember { mutableStateOf(app.isBypassEnabled) }
    var isOverlay by remember { mutableStateOf(app.isOverlayEnabled) }
    var isGyroLock by remember { mutableStateOf(app.isGyroLockEnabled) }
    var isFpsgoBypass by remember { mutableStateOf(app.isFpsgoDisabled) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        AdaptiveSurface(
            modifier = Modifier
                .width(660.dp)
                .heightIn(max = 330.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = RoundedCornerShape(22.dp),
            color = if (LocalAppTheme.current == AppThemeMode.LIQUID) Color(0xF80D1310) else AospSurfaceContainerHigh,
            border = BorderStroke(1.2.dp, palette.glassBorderTint)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp, vertical = 8.dp)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AospAppIcon(
                            drawable = app.icon,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = app.appName,
                                color = AospTextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            Text(
                                text = "Advanced Game Profile",
                                color = palette.primaryContainer,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = AospTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = AospDivider,
                    thickness = 0.5.dp
                )

                // 2-Column Options Area
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // Left Column: Performance Level & Refresh Rate & Touch Profile
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        verticalArrangement = Arrangement.SpaceEvenly
                    ) {
                        // 1. Performance Level
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "Performance Level",
                                color = AospTextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                listOf("extreme" to "Extreme 3.0G", "balanced" to "Balanced", "powersave" to "Eco Saver").forEach { (lvl, title) ->
                                    val isSelected = perfLevel == lvl
                                    Surface(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            perfLevel = lvl
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (isSelected) palette.primaryContainer else AospSurfaceContainer,
                                        border = if (isSelected) BorderStroke(1.dp, palette.accent) else null
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = title,
                                                fontSize = 10.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) palette.onPrimaryContainer else AospTextPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 2. Display Refresh Rate Switcher
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "Display Refresh Rate",
                                color = AospTextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                listOf(120, 90, 60).forEach { hz ->
                                    val isSelected = refreshRate == hz
                                    Surface(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            refreshRate = hz
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (isSelected) palette.primaryContainer else AospSurfaceContainer,
                                        border = if (isSelected) BorderStroke(1.dp, palette.accent) else null
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "$hz Hz",
                                                fontSize = 10.5.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) palette.onPrimaryContainer else AospTextPrimary
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // 3. Touch Response Profile
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "Touch Response Profile",
                                color = AospTextSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                listOf(
                                    TouchProfile.PRESET_FPS_EXTREME.name to "Extreme 480Hz",
                                    TouchProfile.PRESET_MOBA.name to "MOBA Aim",
                                    TouchProfile.PRESET_RHYTHM.name to "Balanced"
                                ).forEach { (tName, title) ->
                                    val isSelected = selectedTouchProfileName == tName
                                    Surface(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            selectedTouchProfileName = tName
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (isSelected) palette.primaryContainer else AospSurfaceContainer,
                                        border = if (isSelected) BorderStroke(1.dp, palette.accent) else null
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = title,
                                                fontSize = 9.5.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) palette.onPrimaryContainer else AospTextPrimary,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Right Column: Hardware Toggles & Remove Option
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = "Hardware Features",
                            color = AospTextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )

                        // Bypass Charging Toggle
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AospSurfaceContainer,
                            modifier = Modifier.clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                isBypass = !isBypass
                            }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Charge-Stop Thermal Protection",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AospTextPrimary
                                    )
                                    Text(
                                        text = "Stops charging to eliminate heat (battery floor protected)",
                                        fontSize = 9.sp,
                                        color = AospTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = isBypass,
                                    onCheckedChange = { isBypass = it },
                                    modifier = Modifier.height(20.dp),
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = palette.onPrimaryContainer,
                                        checkedTrackColor = palette.primaryContainer
                                    )
                                )
                            }
                        }

                        // Kernel FPSGO Bypass Toggle
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AospSurfaceContainer,
                            modifier = Modifier.clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                isFpsgoBypass = !isFpsgoBypass
                            }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "FPSGO Frame Governor Bypass",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AospTextPrimary
                                    )
                                    Text(
                                        text = "Unlocks kernel frame limiter & pacing",
                                        fontSize = 9.sp,
                                        color = AospTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = isFpsgoBypass,
                                    onCheckedChange = { isFpsgoBypass = it },
                                    modifier = Modifier.height(20.dp),
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = palette.onPrimaryContainer,
                                        checkedTrackColor = palette.primaryContainer
                                    )
                                )
                            }
                        }

                        // Gyroscope 400Hz Zero-Latency Lock Toggle
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AospSurfaceContainer,
                            modifier = Modifier.clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                isGyroLock = !isGyroLock
                            }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Gyro 400Hz Lock",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AospTextPrimary
                                    )
                                    Text(
                                        text = "Zero-latency 400Hz IMU polling (0ms FIFO)",
                                        fontSize = 9.sp,
                                        color = AospTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = isGyroLock,
                                    onCheckedChange = { isGyroLock = it },
                                    modifier = Modifier.height(20.dp),
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = palette.onPrimaryContainer,
                                        checkedTrackColor = palette.primaryContainer
                                    )
                                )
                            }
                        }

                        // Telemetry HUD Toggle
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = AospSurfaceContainer,
                            modifier = Modifier.clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                isOverlay = !isOverlay
                            }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "In-Game Floating Sidebar",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AospTextPrimary
                                    )
                                    Text(
                                        text = "Dual-panel stats, controls & floating apps",
                                        fontSize = 9.sp,
                                        color = AospTextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Switch(
                                    checked = isOverlay,
                                    onCheckedChange = { isOverlay = it },
                                    modifier = Modifier.height(20.dp),
                                    colors = SwitchDefaults.colors(
                                        checkedThumbColor = palette.onPrimaryContainer,
                                        checkedTrackColor = palette.primaryContainer
                                    )
                                )
                            }
                        }

                        // Remove from library button
                        TextButton(
                            onClick = onRemoveFromLibrary,
                            modifier = Modifier.fillMaxWidth().height(28.dp),
                            contentPadding = PaddingValues(0.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = AospError)
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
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
                    modifier = Modifier.padding(vertical = 4.dp),
                    color = AospDivider,
                    thickness = 0.5.dp
                )

                // Footer Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.height(34.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = AospTextSecondary)
                    ) {
                        Text("Cancel", fontSize = 12.sp)
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    OutlinedButton(
                        onClick = {
                            val targetTouchProfile = when (selectedTouchProfileName) {
                                TouchProfile.PRESET_MOBA.name -> TouchProfile.PRESET_MOBA
                                TouchProfile.PRESET_RHYTHM.name -> TouchProfile.PRESET_RHYTHM
                                else -> TouchProfile.PRESET_FPS_EXTREME
                            }
                            onSaveProfile(perfLevel, refreshRate, targetTouchProfile, isBypass, isOverlay, isGyroLock, isFpsgoBypass)
                        },
                        modifier = Modifier.height(34.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, palette.primaryContainer),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                    ) {
                        Text("Save Profile", fontSize = 12.sp, color = palette.primaryContainer)
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Button(
                        onClick = {
                            val targetTouchProfile = when (selectedTouchProfileName) {
                                TouchProfile.PRESET_MOBA.name -> TouchProfile.PRESET_MOBA
                                TouchProfile.PRESET_RHYTHM.name -> TouchProfile.PRESET_RHYTHM
                                else -> TouchProfile.PRESET_FPS_EXTREME
                            }
                            onLaunch(perfLevel, refreshRate, targetTouchProfile, isBypass, isOverlay, isGyroLock, isFpsgoBypass)
                        },
                        modifier = Modifier.height(34.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryContainer,
                            contentColor = palette.onPrimaryContainer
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

// ======================================================================================
// TAB 1: SETTINGS (Landscape 2-Column Responsive Layout)
// ======================================================================================
@Composable
private fun AospLandscapeSettingsTab(
    isGlobalCpuLockEnabled: Boolean,
    onToggleGlobalCpuLock: (Boolean) -> Unit,
    isGlobalBypassEnabled: Boolean,
    onToggleGlobalBypass: (Boolean) -> Unit,
    isGlobalGyroLockEnabled: Boolean,
    onToggleGlobalGyroLock: (Boolean) -> Unit,
    gyroHardwareInfo: GyroBoostController.GyroHardwareInfo,
    isGlobalHudEnabled: Boolean,
    onToggleGlobalHud: (Boolean) -> Unit,
    sidebarEdgeSide: String,
    onSelectSidebarEdge: (String) -> Unit,
    sidebarShortcutCount: Int,
    onCustomizeSidebarShortcuts: () -> Unit,
    isTelemetryShieldEnabled: Boolean,
    onToggleTelemetryShield: (Boolean) -> Unit,
    isBackgroundKillerEnabled: Boolean,
    onToggleBackgroundKiller: (Boolean) -> Unit,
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
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current
    var showCustomColorDialog by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Left Column: Appearance, Themes & Palettes
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Appearance & theme",
                color = AospTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            // UI Theme Style (AOSP vs Liquid Glass)
            AdaptiveSurface(
                shape = RoundedCornerShape(16.dp),
                color = AospSurfaceContainer
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    val currentTheme = LocalAppTheme.current
                    Text(
                        text = "UI Theme Engine",
                        color = AospTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (currentTheme == AppThemeMode.LIQUID) "3D spherical lens bevel with dynamic top-light" else "Android 16 Material 3 Expressive sage dark",
                        color = AospTextSecondary,
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = { ThemeManager.setTheme(context, AppThemeMode.AOSP) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            color = if (currentTheme == AppThemeMode.AOSP) palette.primary else AospSurfaceContainerHigh,
                            border = if (currentTheme == AppThemeMode.AOSP) BorderStroke(1.2.dp, palette.primaryContainer) else null
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Android, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (currentTheme == AppThemeMode.AOSP) palette.primaryContainer else AospTextSecondary)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("AOSP UI", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (currentTheme == AppThemeMode.AOSP) palette.primaryContainer else AospTextPrimary)
                            }
                        }

                        Surface(
                            onClick = { ThemeManager.setTheme(context, AppThemeMode.LIQUID) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            color = if (currentTheme == AppThemeMode.LIQUID) palette.primary else AospSurfaceContainerHigh,
                            border = if (currentTheme == AppThemeMode.LIQUID) BorderStroke(1.2.dp, palette.primaryContainer) else null
                        ) {
                            Row(
                                modifier = Modifier.padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.WaterDrop, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (currentTheme == AppThemeMode.LIQUID) palette.primaryContainer else AospTextSecondary)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Liquid UI", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (currentTheme == AppThemeMode.LIQUID) palette.primaryContainer else AospTextPrimary)
                            }
                        }
                    }
                }
            }

            // Accent Palette Swatches
            AdaptiveSurface(
                shape = RoundedCornerShape(16.dp),
                color = AospSurfaceContainer
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Color Palette",
                        color = AospTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    // Swatches Grid
                    val modes = listOf(
                        ColorPaletteMode.SYSTEM to "System",
                        ColorPaletteMode.EMERALD to "Emerald",
                        ColorPaletteMode.CYAN to "Cyan",
                        ColorPaletteMode.CRIMSON to "Crimson",
                        ColorPaletteMode.AMETHYST to "Violet",
                        ColorPaletteMode.AMBER to "Amber"
                    )
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.height(92.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(modes) { (mode, name) ->
                            val isSelected = ThemeManager.currentColorMode == mode
                            Surface(
                                onClick = { ThemeManager.setColorMode(context, mode) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) palette.primaryContainer else AospSurfaceContainerHigh,
                                border = if (isSelected) BorderStroke(1.dp, palette.accent) else null
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = name,
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) palette.onPrimaryContainer else AospTextPrimary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Floating Sidebar Handle Position & Shortcuts Customization Card
            AdaptiveSurface(
                shape = RoundedCornerShape(16.dp),
                color = AospSurfaceContainer
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Floating Sidebar",
                        color = AospTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Edge trigger handle side & Right Panel floating apps",
                        color = AospTextSecondary,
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
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) palette.primaryContainer else AospSurfaceContainerHigh,
                                border = if (isSelected) BorderStroke(1.dp, palette.accent) else null
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) palette.onPrimaryContainer else AospTextPrimary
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
                        shape = RoundedCornerShape(11.dp),
                        border = BorderStroke(1.dp, palette.primaryContainer),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Apps,
                            contentDescription = null,
                            tint = palette.primaryContainer,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = String.format(Locale.US, "Floating App Shortcuts (%d)", sidebarShortcutCount),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.primaryContainer
                        )
                    }
                }
            }
        }

        // Right Column: Hardware, Performance & Telemetry Toggles
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Kernel & system bypasses",
                color = AospTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            // Grouped Settings Card
            AdaptiveSurface(
                shape = RoundedCornerShape(16.dp),
                color = AospSurfaceContainer
            ) {
                Column {
                    AospLandscapeGroupedSettingRow(
                        title = "Global 3.0GHz Clockspeed Lock",
                        subtitle = "Lock Prime Cortex-A78 to static 3.0GHz peak clock",
                        isChecked = isGlobalCpuLockEnabled,
                        onCheckedChange = onToggleGlobalCpuLock
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = AospDivider, thickness = 0.5.dp)
                    AospLandscapeGroupedSettingRow(
                        title = "Charge-Stop Thermal Protection",
                        subtitle = "Stops charging to eliminate battery heat (runs on battery with floor)",
                        isChecked = isGlobalBypassEnabled,
                        onCheckedChange = onToggleGlobalBypass
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = AospDivider, thickness = 0.5.dp)
                    AospLandscapeGroupedSettingRow(
                        title = "Thermal Throttling Bypass",
                        subtitle = "Temporarily pauses userspace thermal daemons during game sessions",
                        isChecked = isThermalBypassEnabled,
                        onCheckedChange = onToggleThermalBypass
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = AospDivider, thickness = 0.5.dp)
                    val maxGyroHzLabel = if (gyroHardwareInfo.isAvailable && gyroHardwareInfo.maxRateHz > 0) {
                        String.format(Locale.US, "%dHz", gyroHardwareInfo.maxRateHz)
                    } else {
                        "400Hz"
                    }
                    AospLandscapeGroupedSettingRow(
                        title = "Gyro $maxGyroHzLabel Zero-Latency Lock",
                        subtitle = "Keeps SCP IMU sensor awake at $maxGyroHzLabel with zero FIFO batching",
                        isChecked = isGlobalGyroLockEnabled,
                        onCheckedChange = onToggleGlobalGyroLock
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = AospDivider, thickness = 0.5.dp)
                    AospLandscapeGroupedSettingRow(
                        title = "In-Game Floating Sidebar",
                        subtitle = "Dual-panel sidebar with live FPS, hardware controls & tools",
                        isChecked = isGlobalHudEnabled,
                        onCheckedChange = onToggleGlobalHud
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = AospDivider, thickness = 0.5.dp)
                    AospLandscapeGroupedSettingRow(
                        title = "Telemetry & Tracking Shield",
                        subtitle = "Disables vendor background logging & tracking daemons",
                        isChecked = isTelemetryShieldEnabled,
                        onCheckedChange = onToggleTelemetryShield
                    )
                }
            }

            // RAM Killer & Cleaner Action
            AdaptiveSurface(
                shape = RoundedCornerShape(16.dp),
                color = AospSurfaceContainer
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
                            color = AospTextPrimary
                        )
                        Text(
                            text = if (lastReclaimedMb > 0) "Reclaimed ${lastReclaimedMb}MB · Available ${availableRamMb}MB" else "Available RAM: ${availableRamMb}MB",
                            fontSize = 11.sp,
                            color = palette.primaryContainer
                        )
                    }
                    Button(
                        onClick = onCleanBackgroundApps,
                        enabled = !isCleaning,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryContainer,
                            contentColor = palette.onPrimaryContainer
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(if (isCleaning) "Cleaning..." else "Clean RAM", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Verify & Audit Protections Button
            OutlinedButton(
                onClick = onAuditTelemetry,
                enabled = !isAuditing,
                modifier = Modifier.fillMaxWidth().height(42.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.2.dp, palette.primaryContainer)
            ) {
                Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = palette.primaryContainer, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isAuditing) "Auditing Kernel Nodes..." else "Verify & Audit Protections", fontSize = 12.sp, color = palette.primaryContainer, fontWeight = FontWeight.Bold)
            }

            var showLegacyRepairDialog by remember { mutableStateOf(false) }
            if (showLegacyRepairDialog) {
                AlertDialog(
                    onDismissRequest = { showLegacyRepairDialog = false },
                    title = { Text("Restore Legacy System Settings?", color = AospTextPrimary, fontWeight = FontWeight.Bold) },
                    text = {
                        Text(
                            "This will re-enable disabled Google Play Services components, delete modified telemetry global/secure settings keys to restore default Android ROM behavior, and unmount /system/etc/hosts.",
                            color = AospTextSecondary,
                            fontSize = 12.5.sp
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            showLegacyRepairDialog = false
                            onRepairLegacyTelemetry()
                        }) {
                            Text("Restore Defaults", color = palette.accent, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showLegacyRepairDialog = false }) {
                            Text("Cancel", color = AospTextSecondary)
                        }
                    }
                )
            }

            OutlinedButton(
                onClick = { showLegacyRepairDialog = true },
                modifier = Modifier.fillMaxWidth().height(42.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.2.dp, palette.accent)
            ) {
                Icon(Icons.Default.Restore, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Restore Legacy System Settings", fontSize = 12.sp, color = palette.accent, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun AospLandscapeGroupedSettingRow(
    title: String,
    subtitle: String,
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val palette = LocalThemePalette.current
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
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = AospTextPrimary)
            Text(text = subtitle, fontSize = 10.5.sp, color = AospTextSecondary, lineHeight = 14.sp)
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
                checkedThumbColor = palette.onPrimaryContainer,
                checkedTrackColor = palette.primaryContainer,
                uncheckedThumbColor = AospTextTertiary,
                uncheckedTrackColor = ControlTrackOff
            )
        )
    }
}

// ======================================================================================
// TAB 2: HARDWARE TUNING (Landscape 2-Column Touch & Kernel Profiles)
// ======================================================================================
@Composable
private fun AospLandscapeTuningTab(
    context: Context,
    isGyroLockEnabled: Boolean,
    isGyroHardwareActive: Boolean,
    liveGyroHz: Int,
    gyroHardwareInfo: GyroBoostController.GyroHardwareInfo,
    onToggleGyroLock: (Boolean) -> Unit
) {
    val touchController = remember { XiaomiTouchController() }
    val palette = LocalThemePalette.current
    val haptic = LocalHapticFeedback.current
    var selectedProfileId by remember { mutableStateOf("fps") }

    val profiles = remember {
        listOf(
            Triple("fps", "FPS Extreme (480Hz)", "480Hz polling, zero latency filter for shooter games"),
            Triple("moba", "MOBA Precision", "High precision micro-aim tracking filter"),
            Triple("balanced", "Rhythm & Balanced", "Ultra low input jitter and stable tap response")
        )
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Left Column: Touch Profile Cards
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Touch response profiles",
                color = AospTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            profiles.forEach { (id, title, desc) ->
                val isSelected = selectedProfileId == id
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        selectedProfileId = id
                        val profile = when (id) {
                            "fps" -> TouchProfile.PRESET_FPS_EXTREME
                            "moba" -> TouchProfile.PRESET_MOBA
                            else -> TouchProfile.PRESET_RHYTHM
                        }
                        touchController.applyTouchProfile(profile)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = if (isSelected) palette.primary else AospSurfaceContainer,
                    border = if (isSelected) BorderStroke(1.2.dp, palette.primaryContainer) else null
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isSelected) palette.primaryContainer else AospTextPrimary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = desc,
                                fontSize = 11.sp,
                                color = if (isSelected) palette.primaryContainer.copy(alpha = 0.8f) else AospTextSecondary
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "Active",
                                tint = palette.primaryContainer,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        // Right Column: Active Touch Node & Gyro 400Hz Zero-Latency Control
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Kernel touch & gyro diagnostics",
                color = AospTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            AdaptiveSurface(
                shape = RoundedCornerShape(16.dp),
                color = AospSurfaceContainer
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(text = "Touch Driver Interface", fontSize = 11.5.sp, color = AospTextSecondary)
                    Text(text = "/dev/xiaomi-touch", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = palette.primaryContainer)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = "Sampling Rate: 480 Hz (Extreme Polling)", fontSize = 12.sp, color = AospTextPrimary)
                    Text(text = "Edge Rejection: 0 (Zero Deadzone)", fontSize = 12.sp, color = AospTextPrimary)
                }
            }

            // Gyroscope 400Hz Zero-Latency Lock Diagnostics & Toggle Card
            AdaptiveSurface(
                shape = RoundedCornerShape(16.dp),
                color = AospSurfaceContainerHigh,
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
                                imageVector = Icons.Default.ScreenRotation,
                                contentDescription = null,
                                tint = if (isGyroHardwareActive) palette.primaryContainer else AospTextSecondary,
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
                                    color = AospTextPrimary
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
                                    color = AospTextSecondary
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
                                checkedThumbColor = palette.onPrimaryContainer,
                                checkedTrackColor = palette.primaryContainer,
                                uncheckedThumbColor = AospTextTertiary,
                                uncheckedTrackColor = ControlTrackOff
                            )
                        )
                    }

                    HorizontalDivider(color = AospDivider, thickness = 0.5.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "SCP Hub /dev/hf_manager · 0 ms FIFO",
                            fontSize = 11.sp,
                            color = AospTextSecondary
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isGyroHardwareActive) palette.primaryContainer.copy(alpha = 0.2f) else AospSurfaceContainer
                        ) {
                            Text(
                                text = if (isGyroHardwareActive) {
                                    String.format(Locale.US, "LOCKED · %d Hz", liveGyroHz)
                                } else {
                                    "IDLE · 0 Hz"
                                },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isGyroHardwareActive) palette.primaryContainer else AospTextTertiary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

// ======================================================================================
// LANDSCAPE FLOATING SIDEBAR SHORTCUTS PICKER DIALOG
// ======================================================================================
@Composable
private fun AospSidebarShortcutsDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val palette = LocalThemePalette.current
    val coroutineScope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var allApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val apps = GameConfigManager.loadAllInstalledApps(context)
            val saved = GameConfigManager.getSidebarShortcutPackages(context).toSet()
            val sorted = apps.sortedWith(
                compareByDescending<AppEntry> { saved.contains(it.packageName) }
                    .thenBy { it.appName.lowercase() }
            )
            withContext(Dispatchers.Main) {
                allApps = sorted
                selectedPackages = saved
                isLoading = false
            }
        }
    }

    val filteredApps = remember(allApps, searchQuery) {
        if (searchQuery.isBlank()) allApps
        else allApps.filter {
            it.appName.contains(searchQuery, ignoreCase = true) ||
                it.packageName.contains(searchQuery, ignoreCase = true)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        AdaptiveSurface(
            modifier = Modifier
                .width(660.dp)
                .heightIn(max = 330.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = RoundedCornerShape(22.dp),
            color = if (LocalAppTheme.current == AppThemeMode.LIQUID) Color(0xF80D1310) else AospSurfaceContainerHigh,
            border = BorderStroke(1.2.dp, palette.glassBorderTint)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Floating App Shortcuts",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = AospTextPrimary
                    )

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AospSurfaceContainer,
                        modifier = Modifier
                            .width(240.dp)
                            .height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, tint = AospTextTertiary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (searchQuery.isEmpty()) {
                                    Text("Search apps...", color = AospTextTertiary, fontSize = 12.sp)
                                }
                                androidx.compose.foundation.text.BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    textStyle = androidx.compose.ui.text.TextStyle(color = AospTextPrimary, fontSize = 12.sp),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(16.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = null, tint = AospTextSecondary)
                                }
                            }
                        }
                    }

                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = AospTextSecondary)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = AospDivider, thickness = 0.5.dp)

                if (isLoading) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = palette.primaryContainer)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val isSelected = selectedPackages.contains(app.packageName)
                            Surface(
                                onClick = {
                                    val updatedSet = selectedPackages.toMutableSet()
                                    if (isSelected) updatedSet.remove(app.packageName)
                                    else updatedSet.add(app.packageName)
                                    selectedPackages = updatedSet
                                    coroutineScope.launch(Dispatchers.IO) {
                                        GameConfigManager.setSidebarShortcutPackages(context, updatedSet.toList())
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = AospSurfaceContainer
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AospAppIcon(drawable = app.icon, modifier = Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = app.appName,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AospTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = null,
                                        modifier = Modifier.size(24.dp),
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = palette.primaryContainer,
                                            checkmarkColor = palette.onPrimaryContainer
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = AospDivider, thickness = 0.5.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = String.format(Locale.US, "%d shortcuts selected", selectedPackages.size),
                        fontSize = 11.5.sp,
                        color = AospTextSecondary
                    )
                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryContainer,
                            contentColor = palette.onPrimaryContainer
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp)
                    ) {
                        Text("Done", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

// ======================================================================================
// LANDSCAPE ADD GAME DIALOG
// ======================================================================================
@Composable
private fun AospLandscapeAddGameDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val palette = LocalThemePalette.current
    val coroutineScope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var allApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val apps = GameConfigManager.loadAllInstalledApps(context)
            withContext(Dispatchers.Main) {
                allApps = apps
                isLoading = false
            }
        }
    }

    val filteredApps = remember(allApps, searchQuery) {
        if (searchQuery.isBlank()) allApps
        else allApps.filter {
            it.appName.contains(searchQuery, ignoreCase = true) ||
                    it.packageName.contains(searchQuery, ignoreCase = true)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        AdaptiveSurface(
            modifier = Modifier
                .width(660.dp)
                .heightIn(max = 330.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = RoundedCornerShape(22.dp),
            color = if (LocalAppTheme.current == AppThemeMode.LIQUID) Color(0xF80D1310) else AospSurfaceContainerHigh,
            border = BorderStroke(1.2.dp, palette.glassBorderTint)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                // Header with Search Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Add to Game Space",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = AospTextPrimary
                    )

                    // Compact Search Bar
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AospSurfaceContainer,
                        modifier = Modifier
                            .width(260.dp)
                            .height(36.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, tint = AospTextTertiary, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(modifier = Modifier.weight(1f)) {
                                if (searchQuery.isEmpty()) {
                                    Text("Search apps...", color = AospTextTertiary, fontSize = 12.sp)
                                }
                                androidx.compose.foundation.text.BasicTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    textStyle = androidx.compose.ui.text.TextStyle(color = AospTextPrimary, fontSize = 12.sp),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(16.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = null, tint = AospTextSecondary)
                                }
                            }
                        }
                    }

                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = AospTextSecondary)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = AospDivider, thickness = 0.5.dp)

                // List of Apps in 2 Columns
                if (isLoading) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = palette.primaryContainer)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            Surface(
                                onClick = {
                                    val isAdded = !app.isAddedToLibrary
                                    coroutineScope.launch(Dispatchers.IO) {
                                        GameConfigManager.setGameEnabled(context, app.packageName, isAdded)
                                        val updated = allApps.map {
                                            if (it.packageName == app.packageName) it.copy(isAddedToLibrary = isAdded, isBoostEnabled = isAdded)
                                            else it
                                        }
                                        withContext(Dispatchers.Main) {
                                            allApps = updated
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = AospSurfaceContainer
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AospAppIcon(drawable = app.icon, modifier = Modifier.size(32.dp).clip(RoundedCornerShape(8.dp)))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = app.appName,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AospTextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Checkbox(
                                        checked = app.isAddedToLibrary,
                                        onCheckedChange = null,
                                        modifier = Modifier.size(24.dp),
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = palette.primaryContainer,
                                            checkmarkColor = palette.onPrimaryContainer
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = AospDivider, thickness = 0.5.dp)

                // Footer Done Button
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryContainer,
                            contentColor = palette.onPrimaryContainer
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp)
                    ) {
                        Text("Done", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

// ======================================================================================
// LANDSCAPE AUDIT DIALOG
// ======================================================================================
@Composable
private fun AospLandscapeAuditDialog(
    report: TelemetryAndBackgroundController.TelemetryVerificationReport,
    onDismiss: () -> Unit,
    onReAudit: () -> Unit
) {
    val palette = LocalThemePalette.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        AdaptiveSurface(
            modifier = Modifier
                .width(660.dp)
                .heightIn(max = 330.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = RoundedCornerShape(22.dp),
            color = if (LocalAppTheme.current == AppThemeMode.LIQUID) Color(0xF80D1310) else AospSurfaceContainerHigh,
            border = BorderStroke(1.2.dp, palette.glassBorderTint)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "Kernel & Privacy Audit Report",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = AospTextPrimary
                        )
                        Text(
                            text = "${report.totalBlocked}/${report.totalChecked} background logging services blocked",
                            fontSize = 11.5.sp,
                            color = palette.primaryContainer
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = AospTextSecondary)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = AospDivider, thickness = 0.5.dp)

                // 2 Columns of verification items
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(report.items) { item ->
                        AuditStatusItem(item.target, item.isBlocked, item.status)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = AospDivider, thickness = 0.5.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onReAudit,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, palette.primaryContainer)
                    ) {
                        Text("Re-Audit", fontSize = 12.sp, color = palette.primaryContainer)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.primaryContainer,
                            contentColor = palette.onPrimaryContainer
                        )
                    ) {
                        Text("Close", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditStatusItem(title: String, isOk: Boolean, status: String = "") {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = AospSurfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, fontSize = 11.5.sp, color = AospTextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (status.isNotEmpty()) {
                    Text(text = status, fontSize = 9.5.sp, color = AospTextSecondary)
                }
            }
            Icon(
                imageVector = if (isOk) Icons.Default.Check else Icons.Default.Close,
                contentDescription = null,
                tint = if (isOk) Color(0xFF6DDC8A) else Color(0xFFFF5449),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

// ======================================================================================
// HELPER FUNCTIONS & DRAWABLE ICON RENDERER
// ======================================================================================
@Composable
fun AospAppIcon(
    drawable: Drawable?,
    modifier: Modifier = Modifier
) {
    if (drawable != null) {
        val bitmap = remember(drawable) {
            try {
                if (drawable is BitmapDrawable) {
                    drawable.bitmap.asImageBitmap()
                } else {
                    val w = drawable.intrinsicWidth.coerceAtLeast(1)
                    val h = drawable.intrinsicHeight.coerceAtLeast(1)
                    val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bm)
                    drawable.setBounds(0, 0, canvas.width, canvas.height)
                    drawable.draw(canvas)
                    bm.asImageBitmap()
                }
            } catch (e: Throwable) {
                null
            }
        }
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = modifier,
                contentScale = ContentScale.Crop
            )
        } else {
            DefaultIconBox(modifier)
        }
    } else {
        DefaultIconBox(modifier)
    }
}

@Composable
private fun DefaultIconBox(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = AospSurfaceContainerHigh
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Default.SportsEsports,
                contentDescription = null,
                tint = AospTextTertiary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

private fun launchGameWithExtremeMode(context: Context, app: AppEntry) {
    val coroutineScope = CoroutineScope(Dispatchers.IO)
    coroutineScope.launch {
        val tuner = KernelTuner()
        val customProfile = GameConfigManager.getGameTouchProfile(context, app.packageName)
        val thermalBypass = GameConfigManager.isThermalBypassEnabled(context)
        tuner.applyExtremeMode(
            enableCpuLock = app.isCpuLockEnabled,
            touchProfile = customProfile,
            enableBypassCharging = app.isBypassEnabled,
            enableGyroLock = app.isGyroLockEnabled,
            enableThermalBypass = thermalBypass,
            enableFpsgoBypass = app.isFpsgoDisabled,
            perfLevel = app.perfLevel,
            refreshRate = app.refreshRate,
            context = context,
            gamePackage = app.packageName
        )

        if (app.isOverlayEnabled) {
            withContext(Dispatchers.Main) {
                toggleFloatingOverlay(context, true)
            }
        }

        // Launch app
        val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
        }
    }
}

private fun toggleFloatingOverlay(context: Context, enable: Boolean) {
    val intent = Intent(context, FloatingOverlayService::class.java)
    if (enable) {
        if (!FloatingOverlayService.isRunning) {
            context.startService(intent)
        }
    } else {
        if (FloatingOverlayService.isRunning) {
            context.stopService(intent)
        }
    }
}
