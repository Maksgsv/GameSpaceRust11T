package com.agate.gamebooster.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.agate.gamebooster.ui.screens.dashboard.AddGameDialog
import com.agate.gamebooster.ui.screens.dashboard.AdvancedGameProfileDialog
import com.agate.gamebooster.ui.screens.dashboard.AuditDialog
import com.agate.gamebooster.ui.screens.dashboard.CrosshairSettingsDialog
import com.agate.gamebooster.ui.screens.dashboard.DashboardGameProfileUpdate
import com.agate.gamebooster.ui.screens.dashboard.DashboardStateHolder
import com.agate.gamebooster.ui.screens.dashboard.DashboardUiState
import com.agate.gamebooster.ui.screens.dashboard.GamesTab
import com.agate.gamebooster.ui.screens.dashboard.HardwareTuningTab
import com.agate.gamebooster.ui.screens.dashboard.QuickToolsCustomizeDialog
import com.agate.gamebooster.ui.screens.dashboard.SettingsTab
import com.agate.gamebooster.ui.screens.dashboard.SidebarShortcutsDialog
import com.agate.gamebooster.ui.screens.dashboard.collectSlice
import com.agate.gamebooster.ui.screens.dashboard.rememberShimmerBrush
import com.agate.gamebooster.ui.theme.AppIcons
import java.util.Locale

private data class NavTabItem(
    val index: Int,
    val label: String,
    val icon: ImageVector
)

private val NAV_TABS = listOf(
    NavTabItem(0, "Games", AppIcons.SportsEsports),
    NavTabItem(1, "Settings", AppIcons.Tune),
    NavTabItem(2, "Tuning", AppIcons.Speed)
)

@Composable
fun DashboardScreen(stateHolder: DashboardStateHolder) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(stateHolder) {
        stateHolder.initialize()
    }

    LaunchedEffect(stateHolder, snackbarHostState) {
        stateHolder.statusMessages.collect { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, stateHolder) {
        var hasPausedSinceAttach = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    hasPausedSinceAttach = true
                    stateHolder.stopMiniTelemetryPolling()
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (hasPausedSinceAttach) {
                        hasPausedSinceAttach = false
                        stateHolder.onResume()
                    }
                    stateHolder.startMiniTelemetryPolling()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            stateHolder.stopMiniTelemetryPolling()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            DashboardNavRail(stateHolder = stateHolder)

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.End))
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)
            ) {
                DashboardTabHost(stateHolder = stateHolder)
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 14.dp)
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        }
    }

    DashboardDialogsHost(stateHolder = stateHolder)
}

@Composable
private fun DashboardTabHost(stateHolder: DashboardStateHolder) {
    val selectedTab by stateHolder.collectSlice(DashboardUiState::selectedTab)
    AnimatedContent(
        targetState = selectedTab,
        transitionSpec = {
            val forward = targetState > initialState
            val enterSlide = slideInHorizontally(animationSpec = tween(220)) { w -> if (forward) w / 18 else -w / 18 }
            val exitSlide = slideOutHorizontally(animationSpec = tween(180)) { w -> if (forward) -w / 18 else w / 18 }
            (fadeIn(animationSpec = tween(220)) + enterSlide)
                .togetherWith(fadeOut(animationSpec = tween(180)) + exitSlide)
        },
        label = "dashboard_tab_host"
    ) { tab ->
        when (tab) {
            0 -> GamesTab(stateHolder = stateHolder)
            1 -> SettingsTab(stateHolder = stateHolder)
            2 -> HardwareTuningTab(stateHolder = stateHolder)
        }
    }
}

@Composable
private fun DashboardDialogsHost(stateHolder: DashboardStateHolder) {
    GameOptionsDialogHost(stateHolder)
    AddGameDialogHost(stateHolder)
    ShortcutsDialogHost(stateHolder)
    QuickToolsDialogHost(stateHolder)
    CrosshairDialogHost(stateHolder)
    AuditDialogHost(stateHolder)
}

@Composable
private fun GameOptionsDialogHost(stateHolder: DashboardStateHolder) {
    val activeApp by stateHolder.collectSlice(DashboardUiState::selectedGameForOption)
    val app = activeApp ?: return
    val isRootGranted by stateHolder.collectSlice(DashboardUiState::isRootGranted)
    val isLaunching by stateHolder.collectSlice(DashboardUiState::isLaunching)
    val onLaunch = remember(stateHolder, app) {
        { update: DashboardGameProfileUpdate -> stateHolder.saveAndLaunchGame(app, update) }
    }
    val onSave = remember(stateHolder, app) {
        { update: DashboardGameProfileUpdate -> stateHolder.saveGameProfile(app, update) }
    }
    val onRemove = remember(stateHolder, app) { { stateHolder.removeGameFromLibrary(app) } }

    AdvancedGameProfileDialog(
        app = app,
        isRootGranted = isRootGranted,
        isLaunching = isLaunching,
        onDismiss = stateHolder::dismissGameOptions,
        onLaunch = onLaunch,
        onRemoveFromLibrary = onRemove,
        onSaveProfile = onSave
    )
}

@Composable
private fun AddGameDialogHost(stateHolder: DashboardStateHolder) {
    val isOpen by stateHolder.collectSlice(DashboardUiState::isAddGameDialogOpen)
    if (isOpen) {
        AddGameDialog(
            onToggleGame = stateHolder::setGameInLibrary,
            onDismiss = stateHolder::onAddGameDialogDismissed
        )
    }
}

@Composable
private fun ShortcutsDialogHost(stateHolder: DashboardStateHolder) {
    val isOpen by stateHolder.collectSlice(DashboardUiState::isShortcutsDialogOpen)
    if (isOpen) {
        SidebarShortcutsDialog(
            onSaveShortcuts = stateHolder::saveSidebarShortcuts,
            onDismiss = stateHolder::onShortcutsDialogDismissed
        )
    }
}

@Composable
private fun QuickToolsDialogHost(stateHolder: DashboardStateHolder) {
    val isOpen by stateHolder.collectSlice(DashboardUiState::isQuickToolsDialogOpen)
    if (!isOpen) return
    val tools by stateHolder.collectSlice(DashboardUiState::rightPanelTools)
    val onDismiss = remember(stateHolder) { { stateHolder.setQuickToolsDialogOpen(false) } }
    QuickToolsCustomizeDialog(
        tools = tools,
        onUpdateTools = stateHolder::updateRightPanelTools,
        onResetTools = stateHolder::resetRightPanelTools,
        onDismiss = onDismiss
    )
}

@Composable
private fun CrosshairDialogHost(stateHolder: DashboardStateHolder) {
    val isOpen by stateHolder.collectSlice(DashboardUiState::isCrosshairDialogOpen)
    if (!isOpen) return
    val config by stateHolder.collectSlice(DashboardUiState::crosshairConfig)
    val onDismiss = remember(stateHolder) { { stateHolder.setCrosshairDialogOpen(false) } }
    CrosshairSettingsDialog(
        config = config,
        onUpdateConfig = stateHolder::updateCrosshairConfig,
        onDismiss = onDismiss
    )
}

@Composable
private fun AuditDialogHost(stateHolder: DashboardStateHolder) {
    val isOpen by stateHolder.collectSlice(DashboardUiState::isAuditDialogOpen)
    if (!isOpen) return
    val report by stateHolder.collectSlice(DashboardUiState::auditReport)
    val activeReport = report ?: return
    val isAuditing by stateHolder.collectSlice(DashboardUiState::isAuditingTelemetry)
    AuditDialog(
        report = activeReport,
        isAuditing = isAuditing,
        onDismiss = stateHolder::dismissAuditDialog,
        onReAudit = stateHolder::reAuditTelemetry
    )
}

@Composable
private fun DashboardNavRail(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val selectedTab by stateHolder.collectSlice(DashboardUiState::selectedTab)
    val navItemColors = NavigationRailItemDefaults.colors(
        selectedIconColor = colorScheme.onSecondaryContainer,
        selectedTextColor = colorScheme.secondary,
        indicatorColor = colorScheme.secondaryContainer,
        unselectedIconColor = colorScheme.onSurfaceVariant,
        unselectedTextColor = colorScheme.onSurfaceVariant
    )

    Surface(
        modifier = Modifier.fillMaxHeight(),
        color = colorScheme.surfaceContainerLow
    ) {
        NavigationRail(
            modifier = Modifier
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start))
                .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Start))
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Start))
                .width(88.dp)
                .padding(vertical = 12.dp),
            containerColor = Color.Transparent,
            contentColor = colorScheme.onSurface,
            windowInsets = WindowInsets(0, 0, 0, 0)
        ) {
            Spacer(modifier = Modifier.weight(1f))

            NAV_TABS.forEach { tab ->
                val isSelected = selectedTab == tab.index
                val onClick = remember(stateHolder, tab.index) {
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        stateHolder.selectTab(tab.index)
                    }
                }
                NavigationRailItem(
                    selected = isSelected,
                    onClick = onClick,
                    icon = {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    label = {
                        Text(
                            text = tab.label,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    },
                    colors = navItemColors
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            NavRailRamBadge(stateHolder = stateHolder)
        }
    }
}

@Composable
private fun NavRailRamBadge(stateHolder: DashboardStateHolder) {
    val colorScheme = MaterialTheme.colorScheme
    val availableRamMb by stateHolder.collectSlice(DashboardUiState::availableRamMb)
    val isTelemetryLoaded by stateHolder.collectSlice(DashboardUiState::isTelemetryLoaded)
    val ramDisplay = remember(availableRamMb) {
        if (availableRamMb > 0L) String.format(Locale.US, "%.1fG", availableRamMb / 1024f) else "--"
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .semantics(mergeDescendants = true) {}
    ) {
        Column(
            modifier = Modifier.padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "RAM",
                fontSize = 10.sp,
                color = colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold
            )
            AnimatedContent(
                targetState = isTelemetryLoaded,
                transitionSpec = { fadeIn(tween(180)).togetherWith(fadeOut(tween(140))) },
                label = "nav_rail_ram"
            ) { loaded ->
                if (!loaded) {
                    val shimmerBrush = rememberShimmerBrush()
                    Box(
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .width(34.dp)
                            .height(12.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(shimmerBrush)
                    )
                } else {
                    Text(
                        text = ramDisplay,
                        fontSize = 10.5.sp,
                        color = colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
