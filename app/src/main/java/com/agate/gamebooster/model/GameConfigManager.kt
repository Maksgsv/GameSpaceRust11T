package com.agate.gamebooster.model

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

object GameConfigManager {
    private const val PREF_NAME = "agate_booster_prefs"
    private const val KEY_ENABLED_GAMES = "enabled_games"
    private const val KEY_TOUCH_PREFIX = "touch_profile_"
    private const val KEY_CPU_LOCK_PREFIX = "cpulock_"
    private const val KEY_PERF_LEVEL_PREFIX = "perf_level_"
    private const val KEY_REFRESH_RATE_PREFIX = "refresh_rate_"
    private const val KEY_SIDEBAR_EDGE = "sidebar_edge_side"
    private const val KEY_SIDEBAR_HANDLE_Y = "sidebar_handle_y_fraction"
    private const val KEY_SIDEBAR_SHORTCUTS = "sidebar_floating_shortcuts"
    private const val KEY_SIDEBAR_SHORTCUTS_CUSTOMIZED = "sidebar_shortcuts_customized"
    private const val KEY_FPSGO_PREFIX = "fpsgo_disabled_"
    private const val KEY_THERMAL_BYPASS = "system_thermal_bypass"
    private const val KEY_TELEMETRY_SHIELD = "system_telemetry_shield"
    private const val KEY_BACKGROUND_KILLER = "system_background_killer"
    private const val KEY_BATTERY_FLOOR = "system_battery_floor"
    private const val KEY_THERMAL_THRESH_BAT = "thermal_thresh_bat"
    private const val KEY_THERMAL_THRESH_SOC = "thermal_thresh_soc"

    fun isThermalBypassEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_THERMAL_BYPASS, true)
    }

    fun setThermalBypassEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_THERMAL_BYPASS, enabled).apply()
    }

    fun isTelemetryShieldEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_TELEMETRY_SHIELD, false)
    }

    fun setTelemetryShieldEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TELEMETRY_SHIELD, enabled).apply()
    }

    fun isBackgroundKillerEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_BACKGROUND_KILLER, true)
    }

    fun setBackgroundKillerEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_BACKGROUND_KILLER, enabled).apply()
    }

    fun getBatteryProtectionFloor(context: Context): Int {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_BATTERY_FLOOR, 20)
    }

    fun setBatteryProtectionFloor(context: Context, floor: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_BATTERY_FLOOR, floor).apply()
    }

    fun getThermalThresholdBattery(context: Context): Int {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_THERMAL_THRESH_BAT, 480)
        return raw.coerceIn(450, 550)
    }

    fun getThermalThresholdSoc(context: Context): Int {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_THERMAL_THRESH_SOC, 85000)
        return raw.coerceIn(78000, 95000)
    }

    fun isAppFpsgoDisabled(context: Context, packageName: String): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_FPSGO_PREFIX + packageName, true)
    }

    fun setAppFpsgoDisabled(context: Context, packageName: String, disabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_FPSGO_PREFIX + packageName, disabled).apply()
    }

    fun getEnabledPackages(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val stored = prefs.getStringSet(KEY_ENABLED_GAMES, null)
        // Clean up legacy hardcoded dummy games so user starts with clean empty library
        if (stored != null && stored.contains("com.riotgames.league.wildrift") && !prefs.getBoolean("user_customized_games", false)) {
            prefs.edit().remove(KEY_ENABLED_GAMES).apply()
            return emptySet()
        }
        return stored ?: emptySet()
    }

    fun isGameEnabled(context: Context, packageName: String): Boolean {
        return getEnabledPackages(context).contains(packageName)
    }

    fun setGameEnabled(context: Context, packageName: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val currentSet = getEnabledPackages(context).toMutableSet()
        if (enabled) {
            currentSet.add(packageName)
        } else {
            currentSet.remove(packageName)
        }
        prefs.edit()
            .putBoolean("user_customized_games", true)
            .putStringSet(KEY_ENABLED_GAMES, currentSet)
            .apply()
    }

    fun clearAllEnabledGames(context: Context) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_ENABLED_GAMES).apply()
    }

    fun isAppCpuLockEnabled(context: Context, packageName: String): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_CPU_LOCK_PREFIX + packageName, true)
    }

    fun setAppCpuLockEnabled(context: Context, packageName: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_CPU_LOCK_PREFIX + packageName, enabled).apply()
    }

    fun getGamePerfLevel(context: Context, packageName: String): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val defaultLevel = if (isAppCpuLockEnabled(context, packageName)) "extreme" else "balanced"
        return prefs.getString(KEY_PERF_LEVEL_PREFIX + packageName, defaultLevel) ?: defaultLevel
    }

    fun setGamePerfLevel(context: Context, packageName: String, level: String) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_PERF_LEVEL_PREFIX + packageName, level)
            .putBoolean(KEY_CPU_LOCK_PREFIX + packageName, level == "extreme")
            .apply()
    }

    fun getGameRefreshRate(context: Context, packageName: String): Int {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_REFRESH_RATE_PREFIX + packageName, 120)
    }

    fun setGameRefreshRate(context: Context, packageName: String, refreshRate: Int) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putInt(KEY_REFRESH_RATE_PREFIX + packageName, refreshRate).apply()
    }

    fun setGameTouchProfile(context: Context, packageName: String, profileName: String) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_TOUCH_PREFIX + packageName, profileName).apply()
    }

    fun getGameTouchProfile(context: Context, packageName: String): TouchProfile {
        return getCustomTouchProfile(context, packageName)
    }

    fun getCustomTouchProfile(context: Context, packageName: String): TouchProfile {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val profileName = prefs.getString(KEY_TOUCH_PREFIX + packageName, TouchProfile.PRESET_FPS_EXTREME.name) ?: TouchProfile.PRESET_FPS_EXTREME.name
        val prefix = "custom_touch_${packageName}_"

        val tap = prefs.getInt("${prefix}tap", -1)
        if (tap == -1) {
            return when (profileName) {
                TouchProfile.PRESET_MOBA.name -> TouchProfile.PRESET_MOBA
                TouchProfile.PRESET_RHYTHM.name -> TouchProfile.PRESET_RHYTHM
                else -> TouchProfile.PRESET_FPS_EXTREME
            }
        }

        return TouchProfile(
            name = profileName,
            gameMode = 1,
            tapSensitivity = prefs.getInt("${prefix}tap", 5),
            followPerformance = prefs.getInt("${prefix}follow", 5),
            aimSensitivity = prefs.getInt("${prefix}aim", 5),
            tapStability = prefs.getInt("${prefix}stability", 4),
            edgeFilter = prefs.getInt("${prefix}edge", 0),
            reportRate = prefs.getInt("${prefix}rate", 480)
        )
    }

    fun saveCustomTouchProfile(context: Context, packageName: String, profile: TouchProfile) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = "custom_touch_${packageName}_"
        prefs.edit()
            .putString(KEY_TOUCH_PREFIX + packageName, profile.name)
            .putInt("${prefix}tap", profile.tapSensitivity)
            .putInt("${prefix}follow", profile.followPerformance)
            .putInt("${prefix}aim", profile.aimSensitivity)
            .putInt("${prefix}stability", profile.tapStability)
            .putInt("${prefix}edge", profile.edgeFilter)
            .putInt("${prefix}rate", profile.reportRate)
            .apply()
    }

    fun isAppBypassCharging(context: Context, packageName: String): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("bypass_$packageName", true)
    }

    fun setAppBypassCharging(context: Context, packageName: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("bypass_$packageName", enabled).apply()
    }

    fun isAppOverlayEnabled(context: Context, packageName: String): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("overlay_$packageName", true)
    }

    fun setAppOverlayEnabled(context: Context, packageName: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("overlay_$packageName", enabled).apply()
    }

    fun isAppGyroLockEnabled(context: Context, packageName: String): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("gyro_lock_$packageName", true)
    }

    fun setAppGyroLockEnabled(context: Context, packageName: String, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("gyro_lock_$packageName", enabled).apply()
    }

    fun getSidebarEdge(context: Context): String {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SIDEBAR_EDGE, "left") ?: "left"
    }

    fun setSidebarEdge(context: Context, edge: String) {
        val normalized = if (edge == "right") "right" else "left"
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_SIDEBAR_EDGE, normalized).apply()
    }

    fun getSidebarHandleYFraction(context: Context): Float {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(KEY_SIDEBAR_HANDLE_Y, 0.046f).coerceIn(0.02f, 0.85f)
    }

    fun setSidebarHandleYFraction(context: Context, fraction: Float) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putFloat(KEY_SIDEBAR_HANDLE_Y, fraction.coerceIn(0.02f, 0.85f)).apply()
    }

    fun getSidebarShortcutPackages(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val pm = context.packageManager
        val isCustomized = prefs.getBoolean(KEY_SIDEBAR_SHORTCUTS_CUSTOMIZED, false)
        if (isCustomized) {
            val saved = prefs.getString(KEY_SIDEBAR_SHORTCUTS, "") ?: ""
            return saved.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() && pm.getLaunchIntentForPackage(it) != null }
        }
        return discoverDefaultShortcutPackages(context)
    }

    fun setSidebarShortcutPackages(context: Context, packages: List<String>) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs.edit()
            .putBoolean(KEY_SIDEBAR_SHORTCUTS_CUSTOMIZED, true)
            .putString(KEY_SIDEBAR_SHORTCUTS, cleaned.joinToString(","))
            .apply()
    }

    /**
     * Auto-discovers installed messaging, browser, and utility apps via standard Android intents
     * so users immediately have working floating shortcuts on first launch.
     */
    private fun discoverDefaultShortcutPackages(context: Context): List<String> {
        val pm = context.packageManager
        val thisPkg = context.packageName
        val discovered = LinkedHashSet<String>()

        val categoryIntents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR),
            Intent(Intent.ACTION_SEND).setType("text/plain")
        )

        for (intent in categoryIntents) {
            val matches = try {
                pm.queryIntentActivities(intent, 0)
            } catch (e: Exception) {
                emptyList()
            }
            for (info in matches) {
                val pkg = info.activityInfo?.packageName ?: continue
                if (pkg == thisPkg || pkg == "android" || pkg.startsWith("com.android.systemui")) continue
                if (pm.getLaunchIntentForPackage(pkg) != null) {
                    discovered.add(pkg)
                    if (discovered.size >= 6) return discovered.toList()
                }
            }
        }
        return discovered.toList()
    }

    fun loadAllInstalledApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = pm.queryIntentActivities(intent, 0)
        val enabledSet = getEnabledPackages(context)
        val thisAppPkg = context.packageName

        return resolveInfos
            .mapNotNull { resolveInfo ->
                val pkgName = resolveInfo.activityInfo.packageName
                if (pkgName == thisAppPkg) return@mapNotNull null
                val label = resolveInfo.loadLabel(pm).toString()
                val icon = resolveInfo.loadIcon(pm)
                val isAdded = enabledSet.contains(pkgName)
                val isCpuLock = isAppCpuLockEnabled(context, pkgName)
                val perfLevel = getGamePerfLevel(context, pkgName)
                val refreshRate = getGameRefreshRate(context, pkgName)
                val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                val profileName = prefs.getString(KEY_TOUCH_PREFIX + pkgName, TouchProfile.PRESET_FPS_EXTREME.name) ?: TouchProfile.PRESET_FPS_EXTREME.name

                val isBypass = isAppBypassCharging(context, pkgName)
                val isOverlay = isAppOverlayEnabled(context, pkgName)
                val isGyroLock = isAppGyroLockEnabled(context, pkgName)
                val isFpsgo = isAppFpsgoDisabled(context, pkgName)

                AppEntry(
                    packageName = pkgName,
                    appName = label,
                    icon = icon,
                    isAddedToLibrary = isAdded,
                    isCpuLockEnabled = isCpuLock,
                    touchProfileName = profileName,
                    perfLevel = perfLevel,
                    refreshRate = refreshRate,
                    isBypassEnabled = isBypass,
                    isOverlayEnabled = isOverlay,
                    isGyroLockEnabled = isGyroLock,
                    isFpsgoDisabled = isFpsgo
                )
            }
            .sortedWith(
                compareByDescending<AppEntry> { it.isAddedToLibrary }
                    .thenBy { it.appName.lowercase() }
            )
    }
}
