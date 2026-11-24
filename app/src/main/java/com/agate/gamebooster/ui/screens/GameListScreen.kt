package com.agate.gamebooster.ui.screens

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agate.gamebooster.model.AppEntry
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameListScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var showOnlyBoosted by remember { mutableStateOf(false) }
    var appList by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val apps = GameConfigManager.loadAllInstalledApps(context)
            withContext(Dispatchers.Main) {
                appList = apps
                isLoading = false
            }
        }
    }

    val filteredList = remember(appList, searchQuery, showOnlyBoosted) {
        appList.filter { app ->
            val matchQuery = app.appName.contains(searchQuery, ignoreCase = true) ||
                    app.packageName.contains(searchQuery, ignoreCase = true)
            val matchFilter = if (showOnlyBoosted) app.isBoostEnabled else true
            matchQuery && matchFilter
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .padding(16.dp)
    ) {
        // Top Bar
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) {
                Text("< Back", color = AccentCyan)
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "SELECT GAMES & APPS",
                color = AccentRed,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Search Field
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search game or package name...", color = TextSecondary, fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = AccentCyan) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AccentCyan,
                unfocusedBorderColor = BorderDark,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary
            ),
            shape = RoundedCornerShape(12.dp)
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Filter Chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = !showOnlyBoosted,
                onClick = { showOnlyBoosted = false },
                label = { Text("All Applications (${appList.size})", fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = AccentCyan,
                    selectedLabelColor = Color.Black
                )
            )
            FilterChip(
                selected = showOnlyBoosted,
                onClick = { showOnlyBoosted = true },
                label = { Text("Enabled Games (${appList.count { it.isBoostEnabled }})", fontSize = 12.sp) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = AccentRed,
                    selectedLabelColor = Color.White
                )
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // List of Apps
        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AccentRed)
            }
        } else if (filteredList.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No applications found.", color = TextSecondary)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredList, key = { it.packageName }) { app ->
                    GameAppRow(
                        app = app,
                        onToggleBoost = { enabled ->
                            GameConfigManager.setGameEnabled(context, app.packageName, enabled)
                            appList = appList.map {
                                if (it.packageName == app.packageName) it.copy(isAddedToLibrary = enabled, isBoostEnabled = enabled) else it
                            }
                        },
                        onSelectTouchProfile = { profileName ->
                            GameConfigManager.setGameTouchProfile(context, app.packageName, profileName)
                            appList = appList.map {
                                if (it.packageName == app.packageName) it.copy(touchProfileName = profileName) else it
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun GameAppRow(
    app: AppEntry,
    onToggleBoost: (Boolean) -> Unit,
    onSelectTouchProfile: (String) -> Unit
) {
    var isExpandedProfileMenu by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (app.isBoostEnabled) CardDark else Color(0xFF12161D)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // App Icon
            AppIconRenderer(
                drawable = app.icon,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(8.dp))
            )

            Spacer(modifier = Modifier.width(12.dp))

            // App Name & Package & Profile
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.appName,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
                Text(
                    text = app.packageName,
                    color = TextSecondary,
                    fontSize = 10.sp,
                    maxLines = 1
                )

                if (app.isBoostEnabled) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Box {
                        AssistChip(
                            onClick = { isExpandedProfileMenu = true },
                            label = { Text("Touch: ${app.touchProfileName}", fontSize = 10.sp, color = AccentRed) },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = Color(0x33FF453A)
                            )
                        )
                        DropdownMenu(
                            expanded = isExpandedProfileMenu,
                            onDismissRequest = { isExpandedProfileMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(TouchProfile.PRESET_FPS_EXTREME.name) },
                                onClick = {
                                    onSelectTouchProfile(TouchProfile.PRESET_FPS_EXTREME.name)
                                    isExpandedProfileMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(TouchProfile.PRESET_MOBA.name) },
                                onClick = {
                                    onSelectTouchProfile(TouchProfile.PRESET_MOBA.name)
                                    isExpandedProfileMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(TouchProfile.PRESET_RHYTHM.name) },
                                onClick = {
                                    onSelectTouchProfile(TouchProfile.PRESET_RHYTHM.name)
                                    isExpandedProfileMenu = false
                                }
                            )
                        }
                    }
                }
            }

            // Switch to enable boost
            Switch(
                checked = app.isBoostEnabled,
                onCheckedChange = onToggleBoost,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = ControlThumb,
                    checkedTrackColor = AccentGreen,
                    uncheckedThumbColor = ControlThumb,
                    uncheckedTrackColor = ControlTrackOff
                )
            )
        }
    }
}

@Composable
fun AppIconRenderer(drawable: Drawable?, modifier: Modifier = Modifier) {
    if (drawable != null) {
        val bitmap = remember(drawable) {
            val w = drawable.intrinsicWidth.coerceAtLeast(48)
            val h = drawable.intrinsicHeight.coerceAtLeast(48)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            bmp.asImageBitmap()
        }
        Image(bitmap = bitmap, contentDescription = null, modifier = modifier)
    } else {
        Box(modifier = modifier.background(Color.Gray, CircleShape))
    }
}
