package com.agate.gamebooster.model

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

object GameConfigManager {
    private const val PREF_NAME = "agate_booster_prefs"
    private const val KEY_ENABLED_GAMES = "enabled_games"
    private const val GLOBAL_TOUCH_KEY = "__global__"
    private const val KEY_CPU_LOCK_PREFIX = "cpulock_"
    private const val KEY_PERF_LEVEL_PREFIX = "perf_level_"
    private const val KEY_REFRESH_RATE_PREFIX = "refresh_rate_"
    private const val KEY_SIDEBAR_EDGE = "sidebar_edge_side"
    private const val KEY_SIDEBAR_HANDLE_Y = "sidebar_handle_y_fraction"
    private const val KEY_SIDEBAR_SHORTCUTS = "sidebar_floating_shortcuts"
    private const val KEY_SIDEBAR_SHORTCUTS_CUSTOMIZED = "sidebar_shortcuts_customized"
    private const val KEY_FPSGO_PREFIX = "fpsgo_disabled_"
    private const val KEY_THERMAL_BYPASS = "system_thermal_bypass"
    private const val KEY_GLOBAL_CPU_LOCK = "system_global_cpu_lock_default"
    private const val KEY_GLOBAL_BYPASS = "system_global_bypass_default"
    private const val KEY_AUTO_DETECT = "auto_game_detection"
    private const val KEY_TELEMETRY_SHIELD = "system_telemetry_shield"
    private const val KEY_BACKGROUND_KILLER = "system_background_killer"
    private const val KEY_BATTERY_FLOOR = "system_battery_floor"
    private const val KEY_THERMAL_THRESH_BAT = "thermal_thresh_bat"
    private const val KEY_THERMAL_THRESH_SOC = "thermal_thresh_soc"
    private const val KEY_ACTIVE_SESSION_PACKAGE = "active_session_package"
    private const val KEY_ACTIVE_SESSION_MANUAL = "active_session_manual"
    private const val KEY_ACTIVE_SESSION_AT_MS = "active_session_at_ms"

    private val enabledGamesLock = Any()

    fun isAutoDetectEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_DETECT, true)
    }

    fun setAutoDetectEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_DETECT, enabled).apply()
    }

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
            .coerceIn(10, 50)
    }

    fun setBatteryProtectionFloor(context: Context, floor: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putInt(KEY_BATTERY_FLOOR, floor.coerceIn(10, 50)).apply()
    }

    fun getThermalThresholdBattery(context: Context): Int {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_THERMAL_THRESH_BAT, 480)
        return raw.coerceIn(450, 550)
    }

    fun setThermalThresholdBattery(context: Context, deciC: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THERMAL_THRESH_BAT, deciC.coerceIn(450, 550))
            .apply()
    }

    fun getThermalThresholdSoc(context: Context): Int {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_THERMAL_THRESH_SOC, 85000)
        return raw.coerceIn(78000, 95000)
    }

    fun setThermalThresholdSoc(context: Context, milliC: Int) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_THERMAL_THRESH_SOC, milliC.coerceIn(78000, 95000))
            .apply()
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
        return prefs.getStringSet(KEY_ENABLED_GAMES, null)?.toSet() ?: emptySet()
    }

    fun isGameEnabled(context: Context, packageName: String): Boolean {
        return getEnabledPackages(context).contains(packageName)
    }

    fun setGameEnabled(context: Context, packageName: String, enabled: Boolean) {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return
        synchronized(enabledGamesLock) {
            val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val currentSet = getEnabledPackages(context.applicationContext).toMutableSet()
            if (enabled) {
                currentSet.add(trimmed)
            } else {
                currentSet.remove(trimmed)
            }
            prefs.edit()
                .putStringSet(KEY_ENABLED_GAMES, currentSet)
                .apply()
        }
    }

    fun setEnabledPackages(context: Context, packages: Set<String>) {
        val sanitized = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        synchronized(enabledGamesLock) {
            val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putStringSet(KEY_ENABLED_GAMES, sanitized)
                .apply()
        }
    }

    fun isGlobalCpuLockDefault(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_GLOBAL_CPU_LOCK, true)
    }

    fun setGlobalCpuLockDefault(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_GLOBAL_CPU_LOCK, enabled).apply()
    }

    fun isGlobalBypassDefault(context: Context): Boolean {
        return context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_GLOBAL_BYPASS, true)
    }

    fun setGlobalBypassDefault(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_GLOBAL_BYPASS, enabled).apply()
    }

    fun isAppCpuLockEnabled(context: Context, packageName: String): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_CPU_LOCK_PREFIX + packageName, isGlobalCpuLockDefault(context))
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

    fun getGameTouchProfile(context: Context, packageName: String): TouchProfile {
        return getCustomTouchProfile(context, packageName)
    }

    fun getGlobalTouchProfile(context: Context): TouchProfile {
        return getCustomTouchProfile(context, GLOBAL_TOUCH_KEY)
    }

    fun saveGlobalTouchProfile(context: Context, profile: TouchProfile) {
        saveCustomTouchProfile(context, GLOBAL_TOUCH_KEY, profile)
    }

    fun getCustomTouchProfile(context: Context, packageName: String): TouchProfile {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val scope = if (prefs.contains("custom_touch_${packageName}_is_custom")) {
            packageName
        } else {
            GLOBAL_TOUCH_KEY
        }
        return readTouchProfileFromPrefs(prefs, scope)
    }

    private fun readTouchProfileFromPrefs(
        prefs: android.content.SharedPreferences,
        keyScope: String
    ): TouchProfile {
        val prefix = "custom_touch_${keyScope}_"
        val isCustom = prefs.getBoolean("${prefix}is_custom", false)
        return TouchProfile(
            isCustom = isCustom,
            gameMode = 1,
            tapSensitivity = prefs.getInt("${prefix}tap", TouchProfile.DEFAULT_TOUCH_LEVEL)
                .coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL),
            followPerformance = prefs.getInt("${prefix}follow", TouchProfile.DEFAULT_TOUCH_LEVEL)
                .coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL),
            aimSensitivity = prefs.getInt("${prefix}aim", TouchProfile.DEFAULT_TOUCH_LEVEL)
                .coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL),
            tapStability = prefs.getInt("${prefix}stability", TouchProfile.DEFAULT_TOUCH_LEVEL)
                .coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL),
            edgeFilter = prefs.getInt("${prefix}edge", TouchProfile.DEFAULT_EDGE_FILTER)
                .coerceIn(TouchProfile.MIN_EDGE_FILTER, TouchProfile.MAX_EDGE_FILTER)
        )
    }

    fun saveCustomTouchProfile(context: Context, packageName: String, profile: TouchProfile) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val prefix = "custom_touch_${packageName}_"

        prefs.edit()
            .putBoolean("${prefix}is_custom", profile.isCustom)
            .putInt(
                "${prefix}tap",
                profile.tapSensitivity.coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL)
            )
            .putInt(
                "${prefix}follow",
                profile.followPerformance.coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL)
            )
            .putInt(
                "${prefix}aim",
                profile.aimSensitivity.coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL)
            )
            .putInt(
                "${prefix}stability",
                profile.tapStability.coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL)
            )
            .putInt(
                "${prefix}edge",
                profile.edgeFilter.coerceIn(TouchProfile.MIN_EDGE_FILTER, TouchProfile.MAX_EDGE_FILTER)
            )
            .apply()
    }

    fun isAppBypassCharging(context: Context, packageName: String): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("bypass_$packageName", isGlobalBypassDefault(context))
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

    internal fun sanitizeHandleYFraction(fraction: Float): Float {
        return if (fraction.isFinite()) fraction.coerceIn(0.02f, 0.85f) else 0.22f
    }

    fun getSidebarHandleYFraction(context: Context): Float {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return sanitizeHandleYFraction(prefs.getFloat(KEY_SIDEBAR_HANDLE_Y, 0.22f))
    }

    fun setSidebarHandleYFraction(context: Context, fraction: Float) {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putFloat(KEY_SIDEBAR_HANDLE_Y, sanitizeHandleYFraction(fraction)).apply()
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

    fun loadLibraryApps(context: Context): List<AppEntry> {
        val enabledSet = getEnabledPackages(context)
        if (enabledSet.isEmpty()) return emptyList()

        val pm = context.packageManager
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val thisAppPkg = context.packageName

        return enabledSet
            .mapNotNull { pkgName ->
                if (pkgName == thisAppPkg) return@mapNotNull null
                try {
                    val appInfo = pm.getApplicationInfo(pkgName, 0)
                    val label = pm.getApplicationLabel(appInfo).toString()
                    buildAppEntry(prefs, pkgName, label, isAdded = true)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                } catch (_: Exception) {
                    null
                }
            }
            .sortedBy { it.appName.lowercase() }
    }

    fun loadLauncherCatalog(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = try {
            pm.queryIntentActivities(intent, 0)
        } catch (_: Exception) {
            emptyList()
        }
        val enabledSet = getEnabledPackages(context)
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val thisAppPkg = context.packageName

        return resolveInfos
            .mapNotNull { resolveInfo ->
                val pkgName = resolveInfo.activityInfo?.packageName ?: return@mapNotNull null
                if (pkgName == thisAppPkg) return@mapNotNull null
                val label = try {
                    resolveInfo.loadLabel(pm).toString()
                } catch (_: Exception) {
                    pkgName
                }
                val isAdded = enabledSet.contains(pkgName)
                buildAppEntry(prefs, pkgName, label, isAdded = isAdded)
            }
            .distinctBy { it.packageName }
            .sortedWith(
                compareByDescending<AppEntry> { it.isAddedToLibrary }
                    .thenBy { it.appName.lowercase() }
            )
    }

    private fun buildAppEntry(
        prefs: android.content.SharedPreferences,
        pkgName: String,
        label: String,
        isAdded: Boolean
    ): AppEntry {
        val defaultCpuLock = prefs.getBoolean(KEY_GLOBAL_CPU_LOCK, true)
        val defaultBypass = prefs.getBoolean(KEY_GLOBAL_BYPASS, true)
        val isCpuLock = prefs.getBoolean(KEY_CPU_LOCK_PREFIX + pkgName, defaultCpuLock)
        val defaultLevel = if (isCpuLock) "extreme" else "balanced"
        val perfLevel = prefs.getString(KEY_PERF_LEVEL_PREFIX + pkgName, defaultLevel) ?: defaultLevel
        val refreshRate = prefs.getInt(KEY_REFRESH_RATE_PREFIX + pkgName, 120)
        val touchScope = if (prefs.contains("custom_touch_${pkgName}_is_custom")) pkgName else GLOBAL_TOUCH_KEY
        val touchProfile = readTouchProfileFromPrefs(prefs, touchScope)

        return AppEntry(
            packageName = pkgName,
            appName = label,
            icon = null,
            isAddedToLibrary = isAdded,
            isCpuLockEnabled = isCpuLock,
            touchProfile = touchProfile,
            perfLevel = perfLevel,
            refreshRate = refreshRate,
            isBypassEnabled = prefs.getBoolean("bypass_$pkgName", defaultBypass),
            isOverlayEnabled = prefs.getBoolean("overlay_$pkgName", true),
            isGyroLockEnabled = prefs.getBoolean("gyro_lock_$pkgName", true),
            isFpsgoDisabled = prefs.getBoolean(KEY_FPSGO_PREFIX + pkgName, true)
        )
    }

    fun setActiveSession(context: Context, packageName: String, isManual: Boolean) {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) {
            clearActiveSession(context)
            return
        }
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACTIVE_SESSION_PACKAGE, trimmed)
            .putBoolean(KEY_ACTIVE_SESSION_MANUAL, isManual)
            .putLong(KEY_ACTIVE_SESSION_AT_MS, System.currentTimeMillis())
            .commit()
    }

    fun clearActiveSession(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_ACTIVE_SESSION_PACKAGE)
            .remove(KEY_ACTIVE_SESSION_MANUAL)
            .remove(KEY_ACTIVE_SESSION_AT_MS)
            .commit()
    }

    fun getActiveSessionPackage(
        context: Context,
        maxAgeMs: Long = 12L * 60L * 60L * 1000L
    ): String? {
        val prefs = context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val pkg = prefs.getString(KEY_ACTIVE_SESSION_PACKAGE, null)?.trim()
        if (pkg.isNullOrEmpty()) return null
        val startedAt = prefs.getLong(KEY_ACTIVE_SESSION_AT_MS, 0L)
        if (startedAt <= 0L || System.currentTimeMillis() - startedAt > maxAgeMs) {
            return null
        }
        return pkg
    }

    fun wasActiveSessionManual(context: Context): Boolean {
        val prefs = context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ACTIVE_SESSION_MANUAL, false)
    }
}
