package com.agate.gamebooster.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.Settings
import android.util.LruCache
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.agate.gamebooster.kernel.GyroBoostController
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.PanelTouchController
import com.agate.gamebooster.kernel.RustEngineBridge
import com.agate.gamebooster.kernel.TelemetryAndBackgroundController
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import com.agate.gamebooster.service.FloatingOverlayService
import com.agate.gamebooster.service.GameDetectorService
import com.agate.gamebooster.service.GameSpaceNative
import com.agate.gamebooster.ui.components.TouchTuningControls
import com.agate.gamebooster.ui.theme.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun DashboardScreen() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var libraryApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var selectedGamePackage by remember { mutableStateOf<String?>(null) }
    var selectedGameForOption by remember { mutableStateOf<AppEntry?>(null) }
    var isAddGameDialogOpen by remember { mutableStateOf(false) }
    var autoGameDetection by remember { mutableStateOf(GameConfigManager.isAutoDetectEnabled(context)) }
    var isRootGranted by remember { mutableStateOf<Boolean?>(null) }
    var socTempC by remember { mutableStateOf<Int?>(null) }
    var batTempC by remember { mutableStateOf<Int?>(null) }

    val isGlobalHudEnabled by FloatingOverlayService.isRunningFlow.collectAsState()
    var isGlobalCpuLockEnabled by remember { mutableStateOf(GameConfigManager.isGlobalCpuLockDefault(context)) }
    var isGlobalBypassEnabled by remember { mutableStateOf(GameConfigManager.isGlobalBypassDefault(context)) }
    val isGlobalGyroLockEnabled by GyroBoostController.isManualLockEnabled.collectAsState()
    val isGyroHardwareActive by GyroBoostController.isLocked.collectAsState()
    val gyroHardwareInfo by GyroBoostController.hardwareInfo.collectAsState()
    var isTelemetryShieldEnabled by remember { mutableStateOf(GameConfigManager.isTelemetryShieldEnabled(context)) }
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

    fun readMiniTelemetryAsync() {
        coroutineScope.launch(Dispatchers.IO) {
            val ram = telemetryController.getAvailableRamMb()
            val nativeBuf = LongArray(12)
            val ok = GameSpaceNative.isLoaded && GameSpaceNative.nativeReadTelemetry(nativeBuf)
            var soc = if (ok && nativeBuf[5] > 0L) (nativeBuf[5] / 1000L).toInt() else null
            var bat = if (ok && nativeBuf[6] > 0L) (nativeBuf[6] / 10L).toInt() else null
            if (soc == null || bat == null) {
                val statusJson = RustEngineBridge.execStatusJson(context)
                if (statusJson != null) {
                    if (soc == null) {
                        val s = statusJson.optDouble("socTempC", -1.0)
                        if (s > 0.0) soc = s.toInt()
                    }
                    if (bat == null) {
                        val b = statusJson.optDouble("batTempC", -1.0)
                        if (b > 0.0) bat = b.toInt()
                    }
                }
            }
            withContext(Dispatchers.Main) {
                availableRamMb = ram
                socTempC = soc
                batTempC = bat
            }
        }
    }

    fun refreshLibrary() {
        coroutineScope.launch(Dispatchers.IO) {
            GyroBoostController.inspectHardware(context)
            val added = GameConfigManager.loadLibraryApps(context)
            val ram = telemetryController.getAvailableRamMb()
            val shortcutsCount = GameConfigManager.getSidebarShortcutPackages(context).size
            withContext(Dispatchers.Main) {
                libraryApps = added
                if (selectedGamePackage == null || added.none { it.packageName == selectedGamePackage }) {
                    selectedGamePackage = added.firstOrNull()?.packageName
                }
                availableRamMb = ram
                sidebarShortcutCount = shortcutsCount
            }
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val rootOk = RootManager.isRootGranted()
            withContext(Dispatchers.Main) {
                isRootGranted = rootOk
            }
        }
        refreshLibrary()
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == 0) {
            readMiniTelemetryAsync()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {

        DashboardNavRail(
            selectedTab = selectedTab,
            onTabSelected = { selectedTab = it },
            availableRamMb = availableRamMb
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End))
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.End))
                .padding(start = 16.dp, end = 20.dp, top = 34.dp, bottom = 12.dp)
        ) {
            when (selectedTab) {
                0 -> GamesTab(
                    libraryApps = libraryApps,
                    selectedPackageName = selectedGamePackage,
                    onSelectGame = { selectedGamePackage = it },
                    isRootGranted = isRootGranted,
                    availableRamMb = availableRamMb,
                    socTempC = socTempC,
                    batTempC = batTempC,
                    autoGameDetection = autoGameDetection,
                    onToggleAutoDetection = { enabled ->
                        autoGameDetection = enabled
                        GameConfigManager.setAutoDetectEnabled(context, enabled)
                        if (enabled) {
                            GameDetectorService.startMonitoring(context)
                        } else {
                            GameDetectorService.stopMonitoring(context)
                        }
                    },
                    onAddGameClick = { isAddGameDialogOpen = true },
                    onMenuClick = { selectedGameForOption = it },
                    onLaunchGame = { app ->
                        launchGameWithExtremeMode(context, coroutineScope, app)
                    },
                    onSelectPerfLevel = { pkg, level ->
                        libraryApps = libraryApps.map {
                            if (it.packageName == pkg) {
                                it.copy(perfLevel = level, isCpuLockEnabled = (level == "extreme"))
                            } else it
                        }
                        coroutineScope.launch(Dispatchers.IO) {
                            GameConfigManager.setGamePerfLevel(context, pkg, level)
                        }
                    },
                    onSelectRefreshRate = { pkg, hz ->
                        libraryApps = libraryApps.map {
                            if (it.packageName == pkg) it.copy(refreshRate = hz) else it
                        }
                        coroutineScope.launch(Dispatchers.IO) {
                            GameConfigManager.setGameRefreshRate(context, pkg, hz)
                        }
                    },
                    onToggleBypass = { pkg, enabled ->
                        libraryApps = libraryApps.map {
                            if (it.packageName == pkg) it.copy(isBypassEnabled = enabled) else it
                        }
                        coroutineScope.launch(Dispatchers.IO) {
                            GameConfigManager.setAppBypassCharging(context, pkg, enabled)
                        }
                    },
                    onToggleFpsgo = { pkg, disabled ->
                        libraryApps = libraryApps.map {
                            if (it.packageName == pkg) it.copy(isFpsgoDisabled = disabled) else it
                        }
                        coroutineScope.launch(Dispatchers.IO) {
                            GameConfigManager.setAppFpsgoDisabled(context, pkg, disabled)
                        }
                    },
                    onToggleGyro = { pkg, enabled ->
                        libraryApps = libraryApps.map {
                            if (it.packageName == pkg) it.copy(isGyroLockEnabled = enabled) else it
                        }
                        coroutineScope.launch(Dispatchers.IO) {
                            GameConfigManager.setAppGyroLockEnabled(context, pkg, enabled)
                        }
                    },
                    onToggleSidebar = { pkg, enabled ->
                        libraryApps = libraryApps.map {
                            if (it.packageName == pkg) it.copy(isOverlayEnabled = enabled) else it
                        }
                        coroutineScope.launch(Dispatchers.IO) {
                            GameConfigManager.setAppOverlayEnabled(context, pkg, enabled)
                        }
                    }
                )
                1 -> SettingsTab(
                    isGlobalCpuLockEnabled = isGlobalCpuLockEnabled,
                    onToggleGlobalCpuLock = { enable ->
                        isGlobalCpuLockEnabled = enable
                        GameConfigManager.setGlobalCpuLockDefault(context, enable)
                        refreshLibrary()
                    },
                    isGlobalBypassEnabled = isGlobalBypassEnabled,
                    onToggleGlobalBypass = { enable ->
                        isGlobalBypassEnabled = enable
                        GameConfigManager.setGlobalBypassDefault(context, enable)
                        refreshLibrary()
                    },
                    isGlobalHudEnabled = isGlobalHudEnabled,
                    onToggleGlobalHud = { enable ->
                        coroutineScope.launch {
                            toggleFloatingOverlay(context, enable)
                        }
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
                        coroutineScope.launch(Dispatchers.IO) {
                            if (enable) {
                                telemetryController.disableAllTelemetry()
                            } else {
                                telemetryController.restoreTelemetry()
                            }
                        }
                    },
                    isThermalBypassEnabled = isThermalBypassEnabled,
                    onToggleThermalBypass = { enable ->
                        isThermalBypassEnabled = enable
                        GameConfigManager.setThermalBypassEnabled(context, enable)
                    },
                    onRepairLegacyTelemetry = {
                        coroutineScope.launch(Dispatchers.IO) {
                            telemetryController.repairLegacyTelemetryChanges()
                        }
                    },
                    availableRamMb = availableRamMb,
                    lastReclaimedMb = lastReclaimedMb,
                    isCleaning = isCleaning,
                    onCleanBackgroundApps = {
                        isCleaning = true
                        coroutineScope.launch(Dispatchers.IO) {
                            val res = telemetryController.clearBackgroundProcesses()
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
                2 -> HardwareTuningTab(
                    context = context,
                    isGyroLockEnabled = isGlobalGyroLockEnabled,
                    isGyroHardwareActive = isGyroHardwareActive,
                    gyroHardwareInfo = gyroHardwareInfo,
                    onToggleGyroLock = { enable ->
                        coroutineScope.launch(Dispatchers.IO) {
                            GyroBoostController.setManualLock(context, enable)
                        }
                    },
                    onGlobalTouchUpdated = {
                        coroutineScope.launch(Dispatchers.IO) {
                            val updatedApps = libraryApps.map { entry ->
                                entry.copy(
                                    touchProfile = GameConfigManager.getCustomTouchProfile(context, entry.packageName)
                                )
                            }
                            withContext(Dispatchers.Main) {
                                libraryApps = updatedApps
                            }
                        }
                    }
                )
            }
        }
    }

    selectedGameForOption?.let { activeApp ->
        AdvancedGameProfileDialog(
            app = activeApp,
            onDismiss = { selectedGameForOption = null },
            onLaunch = { perfLevel, refreshRate, touchProfile, touchModified, bypass, hud, gyroLock, fpsgoBypass ->
                val pkg = activeApp.packageName
                selectedGameForOption = null
                val updatedApp = activeApp.copy(
                    perfLevel = perfLevel,
                    refreshRate = refreshRate,
                    touchProfile = touchProfile,
                    isBypassEnabled = bypass,
                    isOverlayEnabled = hud,
                    isGyroLockEnabled = gyroLock,
                    isFpsgoDisabled = fpsgoBypass,
                    isCpuLockEnabled = (perfLevel == "extreme")
                )
                coroutineScope.launch(Dispatchers.IO) {
                    GameConfigManager.setGamePerfLevel(context, pkg, perfLevel)
                    GameConfigManager.setGameRefreshRate(context, pkg, refreshRate)
                    if (touchModified) {
                        GameConfigManager.saveCustomTouchProfile(context, pkg, touchProfile)
                    }
                    GameConfigManager.setAppBypassCharging(context, pkg, bypass)
                    GameConfigManager.setAppOverlayEnabled(context, pkg, hud)
                    GameConfigManager.setAppGyroLockEnabled(context, pkg, gyroLock)
                    GameConfigManager.setAppFpsgoDisabled(context, pkg, fpsgoBypass)
                    refreshLibrary()
                    applyAndLaunchGame(context, updatedApp)
                }
            },
            onRemoveFromLibrary = {
                val pkg = activeApp.packageName
                selectedGameForOption = null
                coroutineScope.launch(Dispatchers.IO) {
                    GameConfigManager.setGameEnabled(context, pkg, false)
                    refreshLibrary()
                }
            },
            onSaveProfile = { perfLevel, refreshRate, touchProfile, touchModified, bypass, hud, gyroLock, fpsgoBypass ->
                val pkg = activeApp.packageName
                selectedGameForOption = null
                coroutineScope.launch(Dispatchers.IO) {
                    GameConfigManager.setGamePerfLevel(context, pkg, perfLevel)
                    GameConfigManager.setGameRefreshRate(context, pkg, refreshRate)
                    if (touchModified) {
                        GameConfigManager.saveCustomTouchProfile(context, pkg, touchProfile)
                    }
                    GameConfigManager.setAppBypassCharging(context, pkg, bypass)
                    GameConfigManager.setAppOverlayEnabled(context, pkg, hud)
                    GameConfigManager.setAppGyroLockEnabled(context, pkg, gyroLock)
                    GameConfigManager.setAppFpsgoDisabled(context, pkg, fpsgoBypass)
                    refreshLibrary()
                }
            }
        )
    }

    if (isAddGameDialogOpen) {
        AddGameDialog(
            onDismiss = {
                isAddGameDialogOpen = false
                refreshLibrary()
            }
        )
    }

    if (isShortcutsDialogOpen) {
        SidebarShortcutsDialog(
            onDismiss = {
                isShortcutsDialogOpen = false
                FloatingOverlayService.refreshShortcuts()
                refreshLibrary()
            }
        )
    }

    if (isAuditDialogOpen && auditReport != null) {
        AuditDialog(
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
                .padding(vertical = 8.dp),
            containerColor = Color.Transparent,
            contentColor = colorScheme.onSurface,
            windowInsets = WindowInsets(0, 0, 0, 0),
            header = {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = MaterialTheme.shapes.medium,
                    color = colorScheme.primaryContainer
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = "GS",
                            color = colorScheme.onPrimaryContainer,
                            fontWeight = FontWeight.Black,
                            fontSize = 15.sp
                        )
                    }
                }
            }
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

@Composable
private fun GamesTab(
    libraryApps: List<AppEntry>,
    selectedPackageName: String?,
    onSelectGame: (String) -> Unit,
    isRootGranted: Boolean?,
    availableRamMb: Long,
    socTempC: Int?,
    batTempC: Int?,
    autoGameDetection: Boolean,
    onToggleAutoDetection: (Boolean) -> Unit,
    onAddGameClick: () -> Unit,
    onMenuClick: (AppEntry) -> Unit,
    onLaunchGame: (AppEntry) -> Unit,
    onSelectPerfLevel: (String, String) -> Unit,
    onSelectRefreshRate: (String, Int) -> Unit,
    onToggleBypass: (String, Boolean) -> Unit,
    onToggleFpsgo: (String, Boolean) -> Unit,
    onToggleGyro: (String, Boolean) -> Unit,
    onToggleSidebar: (String, Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    Column(modifier = Modifier.fillMaxSize()) {

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Game Space",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = colorScheme.onSurface
                )
                if (isRootGranted != null) {
                    Surface(
                        shape = CircleShape,
                        color = if (isRootGranted) colorScheme.secondaryContainer else colorScheme.errorContainer,
                        border = BorderStroke(
                            0.6.dp,
                            if (isRootGranted) colorScheme.primary else colorScheme.error
                        )
                    ) {
                        Text(
                            text = if (isRootGranted) "Root OK" else "No Root",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isRootGranted) colorScheme.onSecondaryContainer else colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = String.format(Locale.US, "%d GAMES", libraryApps.size),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = colorScheme.surfaceContainerHigh,
                    border = BorderStroke(0.6.dp, colorScheme.outlineVariant)
                ) {
                    val telemetryText = if (socTempC != null && batTempC != null) {
                        String.format(
                            Locale.US,
                            "RAM %.1fG · SoC %d°C · Bat %d°C",
                            availableRamMb / 1024f,
                            socTempC,
                            batTempC
                        )
                    } else {
                        String.format(Locale.US, "RAM %.1fG", availableRamMb / 1024f)
                    }
                    Text(
                        text = telemetryText,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = colorScheme.surfaceContainerHigh,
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
                            color = colorScheme.onSurfaceVariant,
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
                                checkedThumbColor = colorScheme.onPrimary,
                                checkedTrackColor = colorScheme.primary,
                                uncheckedThumbColor = colorScheme.outline,
                                uncheckedTrackColor = colorScheme.surfaceContainerHighest
                            )
                        )
                    }
                }

                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onAddGameClick()
                    },
                    modifier = Modifier.height(34.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colorScheme.primary,
                        contentColor = colorScheme.onPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Add game",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (libraryApps.isNotEmpty()) {
            val activeApp = libraryApps.firstOrNull { it.packageName == selectedPackageName }
                ?: libraryApps.first()

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {

                LazyColumn(
                    modifier = Modifier
                        .weight(0.38f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 4.dp)
                ) {
                    items(libraryApps, key = { it.packageName }) { app ->
                        GameLibraryListItem(
                            app = app,
                            isSelected = app.packageName == activeApp.packageName,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSelectGame(app.packageName)
                            }
                        )
                    }
                }

                ActiveGameCommandCard(
                    app = activeApp,
                    modifier = Modifier
                        .weight(0.62f)
                        .fillMaxHeight(),
                    onCustomizeClick = { onMenuClick(activeApp) },
                    onSelectPerfLevel = { level -> onSelectPerfLevel(activeApp.packageName, level) },
                    onSelectRefreshRate = { hz -> onSelectRefreshRate(activeApp.packageName, hz) },
                    onToggleBypass = { onToggleBypass(activeApp.packageName, !activeApp.isBypassEnabled) },
                    onToggleFpsgo = { onToggleFpsgo(activeApp.packageName, !activeApp.isFpsgoDisabled) },
                    onToggleGyro = { onToggleGyro(activeApp.packageName, !activeApp.isGyroLockEnabled) },
                    onToggleSidebar = { onToggleSidebar(activeApp.packageName, !activeApp.isOverlayEnabled) },
                    onPlayClick = { onLaunchGame(activeApp) }
                )
            }
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                EmptyLibraryCard(onAddGameClick = onAddGameClick)
            }
        }
    }
}

@Composable
private fun GameLibraryListItem(
    app: AppEntry,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val perfShort = when (app.perfLevel) {
        "powersave" -> "Eco"
        "balanced" -> "Balanced"
        else -> "Extreme"
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 0.7.dp,
            color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant.copy(alpha = 0.6f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIconView(
                drawable = app.icon,
                packageName = app.packageName,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = app.appName,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = String.format(Locale.US, "%s · %dHz", perfShort, app.refreshRate),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isSelected) colorScheme.onSecondaryContainer.copy(alpha = 0.85f) else colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ActiveGameCommandCard(
    app: AppEntry,
    modifier: Modifier = Modifier,
    onCustomizeClick: () -> Unit,
    onSelectPerfLevel: (String) -> Unit,
    onSelectRefreshRate: (Int) -> Unit,
    onToggleBypass: () -> Unit,
    onToggleFpsgo: () -> Unit,
    onToggleGyro: () -> Unit,
    onToggleSidebar: () -> Unit,
    onPlayClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.65f)),
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppIconView(
                    drawable = app.icon,
                    packageName = app.packageName,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, colorScheme.outlineVariant, RoundedCornerShape(14.dp))
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = app.appName,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${app.packageName} · Touch ${app.touchProfile.modeLabel}",
                        fontSize = 10.5.sp,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onCustomizeClick()
                    },
                    modifier = Modifier.height(34.dp),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Tune,
                        contentDescription = null,
                        tint = colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Customize",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.primary
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Performance Mode",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant
                )
                ConsoleSegmentedRow(
                    options = listOf("powersave" to "Eco", "balanced" to "Balanced", "extreme" to "Extreme"),
                    selectedKey = app.perfLevel,
                    onSelect = { lvl ->
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSelectPerfLevel(lvl)
                    }
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Display Refresh Rate",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant
                )
                ConsoleSegmentedRow(
                    options = listOf(60 to "60 Hz", 90 to "90 Hz", 120 to "120 Hz"),
                    selectedKey = app.refreshRate,
                    onSelect = { hz ->
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSelectRefreshRate(hz)
                    }
                )
            }

            val isEcoMode = app.perfLevel == "powersave"
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QuickFilterChip(
                    label = "Bypass",
                    selected = app.isBypassEnabled && !isEcoMode,
                    enabled = !isEcoMode,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleBypass()
                    }
                )
                QuickFilterChip(
                    label = "FPSGO Off",
                    selected = app.isFpsgoDisabled && !isEcoMode,
                    enabled = !isEcoMode,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleFpsgo()
                    }
                )
                QuickFilterChip(
                    label = "Gyro 400Hz",
                    selected = app.isGyroLockEnabled && !isEcoMode,
                    enabled = !isEcoMode,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleGyro()
                    }
                )
                QuickFilterChip(
                    label = "Sidebar",
                    selected = app.isOverlayEnabled,
                    enabled = true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onToggleSidebar()
                    }
                )
            }

            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onPlayClick()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Play",
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "PLAY",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun <T> ConsoleSegmentedRow(
    options: List<Pair<T, String>>,
    selectedKey: T,
    onSelect: (T) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.8.dp, colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            options.forEach { (key, label) ->
                val isSelected = selectedKey == key
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (isSelected) colorScheme.secondaryContainer else Color.Transparent)
                        .then(
                            if (isSelected) {
                                Modifier.border(1.dp, colorScheme.primary, CircleShape)
                            } else {
                                Modifier
                            }
                        )
                        .clickable { onSelect(key) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickFilterChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(32.dp),
        shape = RoundedCornerShape(8.dp),
        color = when {
            !enabled -> colorScheme.surfaceContainerLow
            selected -> colorScheme.secondaryContainer
            else -> colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            width = if (selected && enabled) 1.dp else 0.7.dp,
            color = when {
                !enabled -> colorScheme.outlineVariant.copy(alpha = 0.45f)
                selected -> colorScheme.primary
                else -> colorScheme.outlineVariant
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selected && enabled) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(modifier = Modifier.width(3.dp))
            }
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = if (selected && enabled) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    !enabled -> colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    selected -> colorScheme.onSecondaryContainer
                    else -> colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EmptyLibraryCard(onAddGameClick: () -> Unit) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    Surface(
        modifier = Modifier
            .width(420.dp)
            .padding(16.dp),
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
            Text(
                text = "No games added yet",
                color = colorScheme.onSurface,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Add games or apps to customize hardware performance profiles.",
                color = colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onAddGameClick()
                },
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colorScheme.primary,
                    contentColor = colorScheme.onPrimary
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdvancedGameProfileDialog(
    app: AppEntry,
    onDismiss: () -> Unit,
    onLaunch: (perfLevel: String, refreshRate: Int, touchProfile: TouchProfile, touchModified: Boolean, bypass: Boolean, hud: Boolean, gyroLock: Boolean, fpsgoBypass: Boolean) -> Unit,
    onRemoveFromLibrary: () -> Unit,
    onSaveProfile: (perfLevel: String, refreshRate: Int, touchProfile: TouchProfile, touchModified: Boolean, bypass: Boolean, hud: Boolean, gyroLock: Boolean, fpsgoBypass: Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current

    var perfLevel by remember { mutableStateOf(app.perfLevel) }
    var refreshRate by remember { mutableIntStateOf(app.refreshRate) }
    var customTouchProfile by remember { mutableStateOf(app.touchProfile) }
    var hasTouchEdits by remember { mutableStateOf(false) }
    var isBypass by remember { mutableStateOf(app.isBypassEnabled) }
    var isOverlay by remember { mutableStateOf(app.isOverlayEnabled) }
    var isGyroLock by remember { mutableStateOf(app.isGyroLockEnabled) }
    var isFpsgoBypass by remember { mutableStateOf(app.isFpsgoDisabled) }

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
                .width(680.dp)
                .fillMaxHeight(0.95f)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AppIconView(
                            drawable = app.icon,
                            packageName = app.packageName,
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(9.dp))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = app.appName,
                                color = colorScheme.onSurface,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            Text(
                                text = "Advanced Game Profile",
                                color = colorScheme.primary,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close",
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 3.dp),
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
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {

                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "Performance Level",
                                color = colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                listOf("powersave" to "Eco Saver", "balanced" to "Balanced", "extreme" to "Extreme 3.0G").forEach { (lvl, title) ->
                                    val isSelected = perfLevel == lvl
                                    Surface(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            perfLevel = lvl
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
                                        border = BorderStroke(
                                            width = if (isSelected) 1.dp else 0.5.dp,
                                            color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                        )
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = title,
                                                fontSize = 10.sp,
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
                                text = "Display Refresh Rate",
                                color = colorScheme.onSurfaceVariant,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                listOf(60, 90, 120).forEach { hz ->
                                    val isSelected = refreshRate == hz
                                    Surface(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            refreshRate = hz
                                        },
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainer,
                                        border = BorderStroke(
                                            width = if (isSelected) 1.dp else 0.5.dp,
                                            color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                        )
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(vertical = 5.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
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
                        verticalArrangement = Arrangement.spacedBy(4.dp)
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
                            title = "Gyro 400Hz Lock",
                            subtitle = if (isEco) "Inactive in Eco Saver mode" else "Zero-latency 400Hz IMU polling (0ms FIFO)",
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
                            onClick = onRemoveFromLibrary,
                            modifier = Modifier.fillMaxWidth().height(26.dp),
                            contentPadding = PaddingValues(0.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = colorScheme.error)
                        ) {
                            Icon(
                                imageVector = AppIcons.DeleteOutline,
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
                    modifier = Modifier.padding(vertical = 3.dp),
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
                        modifier = Modifier.height(34.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = colorScheme.onSurfaceVariant)
                    ) {
                        Text("Cancel", fontSize = 12.sp)
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    OutlinedButton(
                        onClick = {
                            onSaveProfile(perfLevel, refreshRate, customTouchProfile, hasTouchEdits, isBypass, isOverlay, isGyroLock, isFpsgoBypass)
                        },
                        modifier = Modifier.height(34.dp),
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
                        modifier = Modifier.height(32.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.primary,
                            contentColor = colorScheme.onPrimary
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
    val compactStyle = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false))

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (enabled) colorScheme.surfaceContainer else colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onCheckedChange(!checked)
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) colorScheme.onSurface else colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = compactStyle
                )
                Text(
                    text = subtitle,
                    fontSize = 9.sp,
                    color = if (enabled) colorScheme.onSurfaceVariant else colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = compactStyle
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

@Composable
private fun SettingsTab(
    isGlobalCpuLockEnabled: Boolean,
    onToggleGlobalCpuLock: (Boolean) -> Unit,
    isGlobalBypassEnabled: Boolean,
    onToggleGlobalBypass: (Boolean) -> Unit,
    isGlobalHudEnabled: Boolean,
    onToggleGlobalHud: (Boolean) -> Unit,
    sidebarEdgeSide: String,
    onSelectSidebarEdge: (String) -> Unit,
    sidebarShortcutCount: Int,
    onCustomizeSidebarShortcuts: () -> Unit,
    isTelemetryShieldEnabled: Boolean,
    onToggleTelemetryShield: (Boolean) -> Unit,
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
    val colorScheme = MaterialTheme.colorScheme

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
                text = "Appearance & theme",
                color = colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Color Palette",
                        color = colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "System dynamic color or Material 3 preset theme",
                        color = colorScheme.onSurfaceVariant,
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    val modes = remember {
                        listOf(
                            ColorPaletteMode.SYSTEM to "System",
                            ColorPaletteMode.EMERALD to "Emerald",
                            ColorPaletteMode.CYAN to "Cyan",
                            ColorPaletteMode.CRIMSON to "Crimson",
                            ColorPaletteMode.AMETHYST to "Violet",
                            ColorPaletteMode.AMBER to "Amber"
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        modes.chunked(3).forEach { rowModes ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rowModes.forEach { (mode, name) ->
                                    val isSelected = ThemeManager.currentColorMode == mode
                                    Surface(
                                        onClick = { ThemeManager.setColorMode(context, mode) },
                                        modifier = Modifier.weight(1f),
                                        shape = MaterialTheme.shapes.small,
                                        color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh,
                                        border = BorderStroke(
                                            width = if (isSelected) 1.dp else 0.5.dp,
                                            color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                                Spacer(modifier = Modifier.width(3.dp))
                                            }
                                            Text(
                                                text = name,
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Floating Sidebar",
                        color = colorScheme.onSurface,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Edge trigger handle side & Right Panel floating apps",
                        color = colorScheme.onSurfaceVariant,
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
                                shape = MaterialTheme.shapes.small,
                                color = if (isSelected) colorScheme.secondaryContainer else colorScheme.surfaceContainerHigh,
                                border = BorderStroke(
                                    width = if (isSelected) 1.dp else 0.5.dp,
                                    color = if (isSelected) colorScheme.primary else colorScheme.outlineVariant
                                )
                            ) {
                                Box(
                                    modifier = Modifier.padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isSelected) colorScheme.onSecondaryContainer else colorScheme.onSurface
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
                        shape = MaterialTheme.shapes.medium,
                        border = BorderStroke(1.dp, colorScheme.outline),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Apps,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = String.format(Locale.US, "Floating App Shortcuts (%d)", sidebarShortcutCount),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.primary
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Kernel & system bypasses",
                color = colorScheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
            ) {
                Column {
                    GroupedSettingRow(
                        title = "Global 3.0GHz Clockspeed Lock",
                        subtitle = "Lock Prime CPU core to static 3.0GHz peak clock",
                        isChecked = isGlobalCpuLockEnabled,
                        onCheckedChange = onToggleGlobalCpuLock
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Charge-Stop Thermal Protection",
                        subtitle = "Stops charging to eliminate battery heat (runs on battery with floor)",
                        isChecked = isGlobalBypassEnabled,
                        onCheckedChange = onToggleGlobalBypass
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Thermal Throttling Bypass",
                        subtitle = "Temporarily pauses userspace thermal daemons during game sessions",
                        isChecked = isThermalBypassEnabled,
                        onCheckedChange = onToggleThermalBypass
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "In-Game Floating Sidebar",
                        subtitle = "Dual-panel sidebar with live FPS, hardware controls & tools",
                        isChecked = isGlobalHudEnabled,
                        onCheckedChange = onToggleGlobalHud
                    )
                    HorizontalDivider(modifier = Modifier.padding(start = 16.dp, end = 16.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)
                    GroupedSettingRow(
                        title = "Diagnostics Opt-Out",
                        subtitle = "Turns off non-essential OS usage & crash diagnostic reporting",
                        isChecked = isTelemetryShieldEnabled,
                        onCheckedChange = onToggleTelemetryShield
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.large,
                color = colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, colorScheme.outlineVariant.copy(alpha = 0.5f))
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
                            color = colorScheme.onSurface
                        )
                        Text(
                            text = if (lastReclaimedMb > 0) "Reclaimed ${lastReclaimedMb}MB · Available ${availableRamMb}MB" else "Available RAM: ${availableRamMb}MB",
                            fontSize = 11.sp,
                            color = colorScheme.primary
                        )
                    }
                    Button(
                        onClick = onCleanBackgroundApps,
                        enabled = !isCleaning,
                        shape = MaterialTheme.shapes.medium,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.primary,
                            contentColor = colorScheme.onPrimary
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(if (isCleaning) "Cleaning..." else "Clean RAM", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            var showLegacyRepairDialog by remember { mutableStateOf(false) }
            if (showLegacyRepairDialog) {
                AlertDialog(
                    onDismissRequest = { showLegacyRepairDialog = false },
                    containerColor = colorScheme.surfaceContainerHigh,
                    title = { Text("Restore Diagnostic Settings?", color = colorScheme.onSurface, fontWeight = FontWeight.Bold) },
                    text = {
                        Text(
                            "Deletes modified diagnostic global/secure settings keys so Android restores default ROM behavior.",
                            color = colorScheme.onSurfaceVariant,
                            fontSize = 12.5.sp
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            showLegacyRepairDialog = false
                            onRepairLegacyTelemetry()
                        }) {
                            Text("Restore Defaults", color = colorScheme.error, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showLegacyRepairDialog = false }) {
                            Text("Cancel", color = colorScheme.onSurfaceVariant)
                        }
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onAuditTelemetry,
                    enabled = !isAuditing,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(AppIcons.VerifiedUser, contentDescription = null, tint = colorScheme.primary, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (isAuditing) "Auditing..." else "Verify Diagnostic Flags",
                        fontSize = 10.5.sp,
                        lineHeight = 12.sp,
                        color = colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2
                    )
                }

                OutlinedButton(
                    onClick = { showLegacyRepairDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, colorScheme.outline),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Icon(AppIcons.Restore, contentDescription = null, tint = colorScheme.tertiary, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Restore Legacy System Settings",
                        fontSize = 10.5.sp,
                        lineHeight = 12.sp,
                        color = colorScheme.tertiary,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupedSettingRow(
    title: String,
    subtitle: String,
    isChecked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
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
            Text(text = title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colorScheme.onSurface)
            Text(text = subtitle, fontSize = 10.5.sp, color = colorScheme.onSurfaceVariant, lineHeight = 14.sp)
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
                checkedThumbColor = colorScheme.onPrimary,
                checkedTrackColor = colorScheme.primary,
                uncheckedThumbColor = colorScheme.outline,
                uncheckedTrackColor = colorScheme.surfaceContainerHighest
            )
        )
    }
}

@Composable
private fun HardwareTuningTab(
    context: Context,
    isGyroLockEnabled: Boolean,
    isGyroHardwareActive: Boolean,
    gyroHardwareInfo: GyroBoostController.GyroHardwareInfo,
    onToggleGyroLock: (Boolean) -> Unit,
    onGlobalTouchUpdated: () -> Unit
) {
    val touchController = remember { PanelTouchController() }
    val coroutineScope = rememberCoroutineScope()
    val colorScheme = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    var globalTouchProfile by remember { mutableStateOf(GameConfigManager.getGlobalTouchProfile(context)) }
    var currentOrientation by remember { mutableIntStateOf(PanelTouchController.resolvePanelOrientation(context)) }
    var batteryFloorPct by remember { mutableIntStateOf(GameConfigManager.getBatteryProtectionFloor(context)) }
    var batteryCutoffDeciC by remember { mutableIntStateOf(GameConfigManager.getThermalThresholdBattery(context)) }
    var socCutoffMilliC by remember { mutableIntStateOf(GameConfigManager.getThermalThresholdSoc(context)) }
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
                    val orient = PanelTouchController.resolvePanelOrientation(context)
                    currentOrientation = orient
                    coroutineScope.launch(Dispatchers.IO) {
                        GameConfigManager.saveGlobalTouchProfile(context, committed)
                        onGlobalTouchUpdated()

                        val runningGame = GameDetectorService.activeGamePackage
                        if (runningGame != null) {
                            val effectiveForRunning = GameConfigManager.getCustomTouchProfile(context, runningGame)
                            kotlinx.coroutines.delay(40L)
                            touchController.applyTouchProfile(effectiveForRunning, context, orientationOverride = orient)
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
                            coroutineScope.launch(Dispatchers.IO) {
                                GameConfigManager.setBatteryProtectionFloor(context, next)
                            }
                        },
                        onIncrement = {
                            val next = (batteryFloorPct + 5).coerceIn(10, 50)
                            batteryFloorPct = next
                            coroutineScope.launch(Dispatchers.IO) {
                                GameConfigManager.setBatteryProtectionFloor(context, next)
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
                            coroutineScope.launch(Dispatchers.IO) {
                                GameConfigManager.setThermalThresholdBattery(context, nextDeciC)
                            }
                        },
                        onIncrement = {
                            val nextDeciC = ((batCutoffC + 1).coerceIn(45, 55)) * 10
                            batteryCutoffDeciC = nextDeciC
                            coroutineScope.launch(Dispatchers.IO) {
                                GameConfigManager.setThermalThresholdBattery(context, nextDeciC)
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
                            coroutineScope.launch(Dispatchers.IO) {
                                GameConfigManager.setThermalThresholdSoc(context, nextMilliC)
                            }
                        },
                        onIncrement = {
                            val nextMilliC = ((socCutoffC + 1).coerceIn(78, 95)) * 1000
                            socCutoffMilliC = nextMilliC
                            coroutineScope.launch(Dispatchers.IO) {
                                GameConfigManager.setThermalThresholdSoc(context, nextMilliC)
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

@Composable
private fun SidebarShortcutsDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val coroutineScope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var allApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var selectedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val apps = GameConfigManager.loadLauncherCatalog(context)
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
        Surface(
            modifier = Modifier
                .width(660.dp)
                .heightIn(max = 330.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, colorScheme.outlineVariant)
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
                        color = colorScheme.onSurface
                    )

                    CompactSearchBar(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        cursorColor = colorScheme.primary,
                        modifier = Modifier.width(240.dp)
                    )

                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = colorScheme.onSurfaceVariant)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)

                if (isLoading) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colorScheme.primary)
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
                                shape = MaterialTheme.shapes.medium,
                                color = colorScheme.surfaceContainer
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AppIconView(
                                        drawable = app.icon,
                                        packageName = app.packageName,
                                        modifier = Modifier.size(32.dp).clip(MaterialTheme.shapes.small)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = app.appName,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colorScheme.onSurface,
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
                                            checkedColor = colorScheme.primary,
                                            checkmarkColor = colorScheme.onPrimary
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = String.format(Locale.US, "%d shortcuts selected", selectedPackages.size),
                        fontSize = 11.5.sp,
                        color = colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onDismiss,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.primary,
                            contentColor = colorScheme.onPrimary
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

@Composable
private fun CompactSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    cursorColor: Color,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val focusRequester = remember { FocusRequester() }
    Surface(
        shape = CircleShape,
        color = colorScheme.surfaceContainer,
        border = BorderStroke(0.5.dp, colorScheme.outlineVariant),
        modifier = modifier
            .height(36.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                focusRequester.requestFocus()
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Search, contentDescription = null, tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        focusRequester.requestFocus()
                    },
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text("Search apps...", color = colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
                androidx.compose.foundation.text.BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    textStyle = androidx.compose.ui.text.TextStyle(color = colorScheme.onSurface, fontSize = 12.sp),
                    cursorBrush = SolidColor(cursorColor),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                )
            }
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(20.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Clear search", tint = colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun AddGameDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val coroutineScope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var allApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val apps = GameConfigManager.loadLauncherCatalog(context)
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
        Surface(
            modifier = Modifier
                .width(660.dp)
                .heightIn(max = 330.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, colorScheme.outlineVariant)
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
                        text = "Add to Game Space",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = colorScheme.onSurface
                    )

                    CompactSearchBar(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        cursorColor = colorScheme.primary,
                        modifier = Modifier.width(260.dp)
                    )

                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = colorScheme.onSurfaceVariant)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)

                if (isLoading) {
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colorScheme.primary)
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
                                        if (isAdded && GameConfigManager.isAutoDetectEnabled(context)) {
                                            GameDetectorService.startMonitoring(context)
                                        }
                                        val updated = allApps.map {
                                            if (it.packageName == app.packageName) it.copy(isAddedToLibrary = isAdded)
                                            else it
                                        }
                                        withContext(Dispatchers.Main) {
                                            allApps = updated
                                        }
                                    }
                                },
                                shape = MaterialTheme.shapes.medium,
                                color = colorScheme.surfaceContainer
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AppIconView(
                                        drawable = app.icon,
                                        packageName = app.packageName,
                                        modifier = Modifier.size(32.dp).clip(MaterialTheme.shapes.small)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = app.appName,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colorScheme.onSurface,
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
                                            checkedColor = colorScheme.primary,
                                            checkmarkColor = colorScheme.onPrimary
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Button(
                        onClick = onDismiss,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.primary,
                            contentColor = colorScheme.onPrimary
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

@Composable
private fun AuditDialog(
    report: TelemetryAndBackgroundController.TelemetryVerificationReport,
    onDismiss: () -> Unit,
    onReAudit: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .width(660.dp)
                .heightIn(max = 330.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, colorScheme.outlineVariant)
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
                            color = colorScheme.onSurface
                        )
                        Text(
                            text = "${report.totalBlocked}/${report.totalChecked} background logging services blocked",
                            fontSize = 11.5.sp,
                            color = colorScheme.primary
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = colorScheme.onSurfaceVariant)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)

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

                HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp), color = colorScheme.outlineVariant, thickness = 0.5.dp)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = onReAudit,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, colorScheme.outline)
                    ) {
                        Text("Re-Audit", fontSize = 12.sp, color = colorScheme.primary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onDismiss,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colorScheme.primary,
                            contentColor = colorScheme.onPrimary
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
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, fontSize = 11.5.sp, color = colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (status.isNotEmpty()) {
                    Text(text = status, fontSize = 9.5.sp, color = colorScheme.onSurfaceVariant)
                }
            }
            Icon(
                imageVector = if (isOk) Icons.Default.Check else Icons.Default.Close,
                contentDescription = null,
                tint = if (isOk) M3StatusGreen else M3StatusError,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

private object AppIconBitmapCache {
    private const val MAX_ICON_PX = 128
    private val cache = LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(64)

    fun getCached(packageName: String): androidx.compose.ui.graphics.ImageBitmap? = cache.get(packageName)

    suspend fun loadOrGet(
        context: Context,
        packageName: String
    ): androidx.compose.ui.graphics.ImageBitmap? = withContext(Dispatchers.IO) {
        cache.get(packageName)?.let { return@withContext it }
        try {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val bm = rasterizeCapped(drawable)?.asImageBitmap()
            if (bm != null) {
                cache.put(packageName, bm)
            }
            bm
        } catch (_: Throwable) {
            null
        }
    }

    fun rasterizeCapped(drawable: Drawable): Bitmap? {
        return try {
            if (drawable is BitmapDrawable) {
                val src = drawable.bitmap
                if (src.width <= MAX_ICON_PX && src.height <= MAX_ICON_PX) {
                    return src
                }
                val scale = MAX_ICON_PX.toFloat() / maxOf(src.width, src.height)
                val w = (src.width * scale).toInt().coerceAtLeast(1)
                val h = (src.height * scale).toInt().coerceAtLeast(1)
                return Bitmap.createScaledBitmap(src, w, h, true)
            }
            val rawW = drawable.intrinsicWidth.coerceAtLeast(1)
            val rawH = drawable.intrinsicHeight.coerceAtLeast(1)
            val scale = if (maxOf(rawW, rawH) > MAX_ICON_PX) {
                MAX_ICON_PX.toFloat() / maxOf(rawW, rawH)
            } else {
                1f
            }
            val w = (rawW * scale).toInt().coerceAtLeast(1)
            val h = (rawH * scale).toInt().coerceAtLeast(1)
            val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bm)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            bm
        } catch (_: Throwable) {
            null
        }
    }
}

@Composable
fun AppIconView(
    drawable: Drawable?,
    modifier: Modifier = Modifier,
    packageName: String? = null
) {
    val context = LocalContext.current
    val initialBitmap = remember(packageName) {
        packageName?.let { AppIconBitmapCache.getCached(it) }
    }
    val bitmap by produceState(initialValue = initialBitmap, key1 = packageName, key2 = drawable) {
        if (value == null) {
            value = when {
                drawable != null -> withContext(Dispatchers.Default) {
                    AppIconBitmapCache.rasterizeCapped(drawable)?.asImageBitmap()
                }
                packageName != null -> withContext(Dispatchers.IO) {
                    AppIconBitmapCache.loadOrGet(context, packageName)
                }
                else -> null
            }
        }
    }

    if (bitmap != null) {
        Image(
            bitmap = bitmap!!,
            contentDescription = null,
            modifier = modifier,
            contentScale = ContentScale.Crop
        )
    } else {
        DefaultIconBox(modifier)
    }
}

@Composable
private fun DefaultIconBox(modifier: Modifier = Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = colorScheme.surfaceContainerHigh
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = AppIcons.SportsEsports,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

private fun launchGameWithExtremeMode(
    context: Context,
    coroutineScope: CoroutineScope,
    app: AppEntry
) {
    coroutineScope.launch(Dispatchers.IO) {
        applyAndLaunchGame(context, app)
    }
}

private suspend fun applyAndLaunchGame(
    context: Context,
    app: AppEntry
) {
    val appContext = context.applicationContext
    GameDetectorService.markManualLaunchPending(app.packageName)
    try {
        val tuner = KernelTuner()
        val customProfile = GameConfigManager.getGameTouchProfile(appContext, app.packageName)
        val thermalBypass = GameConfigManager.isThermalBypassEnabled(appContext)
        tuner.applyExtremeMode(
            enableCpuLock = app.isCpuLockEnabled,
            touchProfile = customProfile,
            enableBypassCharging = app.isBypassEnabled,
            enableGyroLock = app.isGyroLockEnabled,
            enableThermalBypass = thermalBypass,
            enableFpsgoBypass = app.isFpsgoDisabled,
            perfLevel = app.perfLevel,
            refreshRate = app.refreshRate,
            context = appContext
        )

        withContext(Dispatchers.Main) {
            GameDetectorService.notifyManualLaunch(appContext, app.packageName)

            val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
            }
        }
    } catch (e: Throwable) {
        GameDetectorService.clearManualLaunchPending(app.packageName)
        throw e
    }
}

private suspend fun toggleFloatingOverlay(context: Context, enable: Boolean) {
    val intent = Intent(context, FloatingOverlayService::class.java)
    if (enable) {
        if (!Settings.canDrawOverlays(context)) {
            val grantedViaRoot = withContext(Dispatchers.IO) {
                if (RootManager.isRootGranted()) {
                    UsageMonitorHelper.ensurePermissionsAndCleanLegacy(force = true, context = context)
                    Settings.canDrawOverlays(context)
                } else {
                    false
                }
            }
            if (!grantedViaRoot && !Settings.canDrawOverlays(context)) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(permIntent)
                } catch (_: Exception) {}
                return
            }
        }
        if (!FloatingOverlayService.isRunning) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    } else {
        if (FloatingOverlayService.isRunning) {
            context.stopService(intent)
        }
    }
}
