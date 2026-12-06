package com.agate.gamebooster.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.ui.screens.dashboard.AddGameDialog
import com.agate.gamebooster.ui.screens.dashboard.AdvancedGameProfileDialog
import com.agate.gamebooster.ui.screens.dashboard.AndroidDashboardDataSource
import com.agate.gamebooster.ui.screens.dashboard.AuditDialog
import com.agate.gamebooster.ui.screens.dashboard.DashboardGameProfileUpdate
import com.agate.gamebooster.ui.screens.dashboard.DashboardStateHolder
import com.agate.gamebooster.ui.screens.dashboard.GamesTab
import com.agate.gamebooster.ui.screens.dashboard.HardwareTuningTab
import com.agate.gamebooster.ui.screens.dashboard.SettingsTab
import com.agate.gamebooster.ui.screens.dashboard.SidebarShortcutsDialog
import com.agate.gamebooster.ui.theme.AppIcons
import java.util.Locale

@Composable
fun DashboardScreen() {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val coroutineScope = rememberCoroutineScope()
    val stateHolder = remember(appContext, coroutineScope) {
        DashboardStateHolder(
            dataSource = AndroidDashboardDataSource(appContext),
            scope = coroutineScope
        )
    }
    val uiState by stateHolder.uiState.collectAsState()

    val isGlobalHudEnabled by FloatingOverlayService.isRunningFlow.collectAsState()
    val isGlobalGyroLockEnabled by GyroBoostController.isManualLockEnabled.collectAsState()
    val isGyroHardwareActive by GyroBoostController.isLocked.collectAsState()
    val gyroHardwareInfo by GyroBoostController.hardwareInfo.collectAsState()

    LaunchedEffect(stateHolder) {
        stateHolder.initialize()
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, stateHolder) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                stateHolder.onResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        DashboardNavRail(
            selectedTab = uiState.selectedTab,
            onTabSelected = stateHolder::selectTab,
            availableRamMb = uiState.availableRamMb
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.End))
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
        ) {
            when (uiState.selectedTab) {
                0 -> GamesTab(
                    libraryApps = uiState.libraryApps,
                    selectedPackageName = uiState.selectedGamePackage,
                    onSelectGame = stateHolder::selectGame,
                    isRootGranted = uiState.isRootGranted,
                    socTempC = uiState.socTempC,
                    batTempC = uiState.batTempC,
                    autoGameDetection = uiState.autoGameDetection,
                    onToggleAutoDetection = stateHolder::toggleAutoDetection,
                    onAddGameClick = { stateHolder.setAddGameDialogOpen(true) },
                    onMenuClick = stateHolder::openGameOptions,
                    onLaunchGame = stateHolder::launchGame
                )

                1 -> SettingsTab(
                    isGlobalCpuLockEnabled = uiState.isGlobalCpuLockEnabled,
                    onToggleGlobalCpuLock = stateHolder::toggleGlobalCpuLock,
                    isGlobalBypassEnabled = uiState.isGlobalBypassEnabled,
                    onToggleGlobalBypass = stateHolder::toggleGlobalBypass,
                    isGlobalHudEnabled = isGlobalHudEnabled,
                    onToggleGlobalHud = stateHolder::toggleGlobalHud,
                    sidebarEdgeSide = uiState.sidebarEdgeSide,
                    onSelectSidebarEdge = stateHolder::selectSidebarEdge,
                    sidebarShortcutCount = uiState.sidebarShortcutCount,
                    onCustomizeSidebarShortcuts = { stateHolder.setShortcutsDialogOpen(true) },
                    isTelemetryShieldEnabled = uiState.isTelemetryShieldEnabled,
                    onToggleTelemetryShield = stateHolder::toggleTelemetryShield,
                    isThermalBypassEnabled = uiState.isThermalBypassEnabled,
                    onToggleThermalBypass = stateHolder::toggleThermalBypass,
                    onRepairLegacyTelemetry = stateHolder::repairLegacyTelemetry,
                    availableRamMb = uiState.availableRamMb,
                    lastReclaimedMb = uiState.lastReclaimedMb,
                    isCleaning = uiState.isCleaning,
                    onCleanBackgroundApps = stateHolder::cleanBackgroundApps,
                    isAuditing = uiState.isAuditingTelemetry,
                    onAuditTelemetry = stateHolder::auditTelemetry
                )

                2 -> HardwareTuningTab(
                    context = appContext,
                    isGyroLockEnabled = isGlobalGyroLockEnabled,
                    isGyroHardwareActive = isGyroHardwareActive,
                    gyroHardwareInfo = gyroHardwareInfo,
                    onToggleGyroLock = stateHolder::toggleGyroLock,
                    onGlobalTouchUpdated = stateHolder::refreshTouchProfiles
                )
            }
        }
    }

    uiState.selectedGameForOption?.let { activeApp ->
        AdvancedGameProfileDialog(
            app = activeApp,
            onDismiss = stateHolder::dismissGameOptions,
            onLaunch = { perfLevel, refreshRate, touchProfile, touchModified, bypass, hud, gyroLock, fpsgoBypass ->
                stateHolder.saveAndLaunchGame(
                    activeApp,
                    DashboardGameProfileUpdate(
                        perfLevel = perfLevel,
                        refreshRate = refreshRate,
                        touchProfile = touchProfile,
                        touchModified = touchModified,
                        bypass = bypass,
                        hud = hud,
                        gyroLock = gyroLock,
                        fpsgoBypass = fpsgoBypass
                    )
                )
            },
            onRemoveFromLibrary = { stateHolder.removeGameFromLibrary(activeApp) },
            onSaveProfile = { perfLevel, refreshRate, touchProfile, touchModified, bypass, hud, gyroLock, fpsgoBypass ->
                stateHolder.saveGameProfile(
                    activeApp,
                    DashboardGameProfileUpdate(
                        perfLevel = perfLevel,
                        refreshRate = refreshRate,
                        touchProfile = touchProfile,
                        touchModified = touchModified,
                        bypass = bypass,
                        hud = hud,
                        gyroLock = gyroLock,
                        fpsgoBypass = fpsgoBypass
                    )
                )
            }
        )
    }

    if (uiState.isAddGameDialogOpen) {
        AddGameDialog(onDismiss = stateHolder::onAddGameDialogDismissed)
    }

    if (uiState.isShortcutsDialogOpen) {
        SidebarShortcutsDialog(onDismiss = stateHolder::onShortcutsDialogDismissed)
    }

    val activeAuditReport = uiState.auditReport
    if (uiState.isAuditDialogOpen && activeAuditReport != null) {
        AuditDialog(
            report = activeAuditReport,
            onDismiss = stateHolder::dismissAuditDialog,
            onReAudit = stateHolder::reAuditTelemetry
        )
    }
}

@Composable
private fun DashboardNavRail(
    selectedTab: Int,
    onTabSelected: (Int) -> Unit,
    availableRamMb: Long
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val navItemColors = NavigationRailItemDefaults.colors(
        selectedIconColor = colorScheme.onSecondaryContainer,
        selectedTextColor = colorScheme.secondary,
        indicatorColor = colorScheme.secondaryContainer,
        unselectedIconColor = colorScheme.onSurfaceVariant,
        unselectedTextColor = colorScheme.onSurfaceVariant
    )

    Surface(
        modifier = Modifier
            .fillMaxHeight()
            .width(88.dp),
        color = colorScheme.surfaceContainerLow
    ) {
        NavigationRail(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start))
                .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Start))
                .padding(vertical = 12.dp),
            containerColor = Color.Transparent,
            contentColor = colorScheme.onSurface,
            windowInsets = WindowInsets(0, 0, 0, 0)
        ) {
            Spacer(modifier = Modifier.weight(1f))

            NavigationRailItem(
                selected = selectedTab == 0,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onTabSelected(0)
                },
                icon = {
                    Icon(
                        imageVector = AppIcons.SportsEsports,
                        contentDescription = "Games",
                        modifier = Modifier.size(20.dp)
                    )
                },
                label = {
                    Text(
                        text = "Games",
                        fontSize = 11.sp,
                        fontWeight = if (selectedTab == 0) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                },
                colors = navItemColors
            )

            NavigationRailItem(
                selected = selectedTab == 1,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onTabSelected(1)
                },
                icon = {
                    Icon(
                        imageVector = AppIcons.Tune,
                        contentDescription = "Settings",
                        modifier = Modifier.size(20.dp)
                    )
                },
                label = {
                    Text(
                        text = "Settings",
                        fontSize = 11.sp,
                        fontWeight = if (selectedTab == 1) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                },
                colors = navItemColors
            )

            NavigationRailItem(
                selected = selectedTab == 2,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onTabSelected(2)
                },
                icon = {
                    Icon(
                        imageVector = AppIcons.Speed,
                        contentDescription = "Tuning",
                        modifier = Modifier.size(20.dp)
                    )
                },
                label = {
                    Text(
                        text = "Tuning",
                        fontSize = 11.sp,
                        fontWeight = if (selectedTab == 2) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                },
                colors = navItemColors
            )

            Spacer(modifier = Modifier.weight(1f))

            Surface(
                shape = MaterialTheme.shapes.small,
                color = colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "RAM",
                        fontSize = 9.sp,
                        color = colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = String.format(Locale.US, "%.1fG", availableRamMb / 1024f),
                        fontSize = 10.sp,
                        color = colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
