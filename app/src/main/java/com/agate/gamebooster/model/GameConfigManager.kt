package com.agate.gamebooster.model

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.SystemClock
import java.io.File
import java.util.Locale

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
    private const val KEY_ACTIVE_SESSION_ELAPSED_MS = "active_session_elapsed_ms"
    private const val KEY_ACTIVE_SESSION_BOOT_ID = "active_session_boot_id"
    private const val UNKNOWN_BOOT_ID = "unknown-boot"

    private val enabledGamesLock = Any()

    @Volatile
    private var cachedBootId: String? = null

    private fun prefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }

    private fun SharedPreferences.safeGetBoolean(key: String, defaultValue: Boolean): Boolean {
        return try {
            getBoolean(key, defaultValue)
        } catch (_: ClassCastException) {
            defaultValue
        }
    }

    private fun SharedPreferences.safeGetInt(key: String, defaultValue: Int): Int {
        return try {
            getInt(key, defaultValue)
        } catch (_: ClassCastException) {
            defaultValue
        }
    }

    private fun SharedPreferences.safeGetLong(key: String, defaultValue: Long): Long {
        return try {
            getLong(key, defaultValue)
        } catch (_: ClassCastException) {
            defaultValue
        }
    }

    private fun SharedPreferences.safeGetFloat(key: String, defaultValue: Float): Float {
        return try {
            getFloat(key, defaultValue)
        } catch (_: ClassCastException) {
            defaultValue
        }
    }

    private fun SharedPreferences.safeGetString(key: String, defaultValue: String?): String? {
        return try {
            getString(key, defaultValue)
        } catch (_: ClassCastException) {
            defaultValue
        }
    }

    private fun SharedPreferences.safeGetStringSet(key: String): Set<String> {
        return try {
            getStringSet(key, null)?.toSet() ?: emptySet()
        } catch (_: ClassCastException) {
            emptySet()
        }
    }

    internal fun normalizePerfLevel(raw: String?, fallback: String = "extreme"): String {
        val safeFallback = when (fallback.trim().lowercase(Locale.ROOT)) {
            "balanced" -> "balanced"
            "powersave", "battery_saver" -> "powersave"
            else -> "extreme"
        }
        return when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "extreme" -> "extreme"
            "balanced" -> "balanced"
            "powersave", "battery_saver" -> "powersave"
            else -> safeFallback
        }
    }

    internal fun normalizeRefreshRate(hz: Int): Int {
        return if (hz == 60 || hz == 90 || hz == 120) hz else 120
    }

    internal fun normalizeSidebarEdge(raw: String?): String {
        return if (raw?.trim()?.lowercase(Locale.ROOT) == "right") "right" else "left"
    }

    internal fun readCurrentBootId(): String {
        cachedBootId?.let { return it }
        val loaded = try {
            File("/proc/sys/kernel/random/boot_id").readText().trim().ifEmpty { UNKNOWN_BOOT_ID }
        } catch (_: Exception) {
            UNKNOWN_BOOT_ID
        }
        if (loaded != UNKNOWN_BOOT_ID) {
            cachedBootId = loaded
        }
        return loaded
    }

    internal fun isActiveSessionValid(
        savedBootId: String?,
        currentBootId: String,
        savedElapsedMs: Long,
        currentElapsedMs: Long,
        savedWallMs: Long,
        currentWallMs: Long,
        maxAgeMs: Long
    ): Boolean {
        if (maxAgeMs <= 0L) return false
        if (savedBootId.isNullOrBlank() ||
            currentBootId.isBlank() ||
            savedBootId == UNKNOWN_BOOT_ID ||
            currentBootId == UNKNOWN_BOOT_ID ||
            savedBootId != currentBootId
        ) {
            return false
        }
        if (savedElapsedMs <= 0L || currentElapsedMs < savedElapsedMs) {
            return false
        }
        if ((currentElapsedMs - savedElapsedMs) > maxAgeMs) {
            return false
        }
        if (savedWallMs <= 0L || currentWallMs < savedWallMs) {
            return false
        }
        if ((currentWallMs - savedWallMs) > maxAgeMs) {
            return false
        }
        return true
    }

    fun isAutoDetectEnabled(context: Context): Boolean {
        return prefs(context).safeGetBoolean(KEY_AUTO_DETECT, true)
    }

    fun setAutoDetectEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_DETECT, enabled).apply()
    }

    fun isThermalBypassEnabled(context: Context): Boolean {
        return prefs(context).safeGetBoolean(KEY_THERMAL_BYPASS, true)
    }

    fun setThermalBypassEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_THERMAL_BYPASS, enabled).apply()
    }

    fun isTelemetryShieldEnabled(context: Context): Boolean {
        return prefs(context).safeGetBoolean(KEY_TELEMETRY_SHIELD, false)
    }

    fun setTelemetryShieldEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TELEMETRY_SHIELD, enabled).apply()
    }

    fun isBackgroundKillerEnabled(context: Context): Boolean {
        return prefs(context).safeGetBoolean(KEY_BACKGROUND_KILLER, true)
    }

    fun setBackgroundKillerEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BACKGROUND_KILLER, enabled).apply()
    }

    fun getBatteryProtectionFloor(context: Context): Int {
        return prefs(context).safeGetInt(KEY_BATTERY_FLOOR, 20).coerceIn(10, 50)
    }

    fun setBatteryProtectionFloor(context: Context, floor: Int) {
        prefs(context).edit().putInt(KEY_BATTERY_FLOOR, floor.coerceIn(10, 50)).apply()
    }

    fun getThermalThresholdBattery(context: Context): Int {
        return prefs(context).safeGetInt(KEY_THERMAL_THRESH_BAT, 480).coerceIn(450, 550)
    }

    fun setThermalThresholdBattery(context: Context, deciC: Int) {
        prefs(context).edit()
            .putInt(KEY_THERMAL_THRESH_BAT, deciC.coerceIn(450, 550))
            .apply()
    }

    fun getThermalThresholdSoc(context: Context): Int {
        return prefs(context).safeGetInt(KEY_THERMAL_THRESH_SOC, 85000).coerceIn(78000, 95000)
    }

    fun setThermalThresholdSoc(context: Context, milliC: Int) {
        prefs(context).edit()
            .putInt(KEY_THERMAL_THRESH_SOC, milliC.coerceIn(78000, 95000))
            .apply()
    }

    fun isAppFpsgoDisabled(context: Context, packageName: String): Boolean {
        return prefs(context).safeGetBoolean(KEY_FPSGO_PREFIX + packageName, true)
    }

    fun setAppFpsgoDisabled(context: Context, packageName: String, disabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FPSGO_PREFIX + packageName, disabled).apply()
    }

    fun getEnabledPackages(context: Context): Set<String> {
        synchronized(enabledGamesLock) {
            return prefs(context).safeGetStringSet(KEY_ENABLED_GAMES)
        }
    }

    fun isGameEnabled(context: Context, packageName: String): Boolean {
        return getEnabledPackages(context).contains(packageName)
    }

    fun setGameEnabled(context: Context, packageName: String, enabled: Boolean) {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) return
        synchronized(enabledGamesLock) {
            val sp = prefs(context)
            val currentSet = sp.safeGetStringSet(KEY_ENABLED_GAMES).toMutableSet()
            if (enabled) {
                currentSet.add(trimmed)
            } else {
                currentSet.remove(trimmed)
            }
            sp.edit()
                .putStringSet(KEY_ENABLED_GAMES, currentSet)
                .apply()
        }
    }

    fun setEnabledPackages(context: Context, packages: Set<String>) {
        val sanitized = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        synchronized(enabledGamesLock) {
            prefs(context).edit()
                .putStringSet(KEY_ENABLED_GAMES, sanitized)
                .apply()
        }
    }

    private fun pruneRemovedEnabledPackages(context: Context, removedPackages: Set<String>) {
        if (removedPackages.isEmpty()) return
        synchronized(enabledGamesLock) {
            val sp = prefs(context)
            val currentSet = sp.safeGetStringSet(KEY_ENABLED_GAMES).toMutableSet()
            if (currentSet.removeAll(removedPackages)) {
                sp.edit()
                    .putStringSet(KEY_ENABLED_GAMES, currentSet)
                    .apply()
            }
        }
    }

    fun isGlobalCpuLockDefault(context: Context): Boolean {
        return prefs(context).safeGetBoolean(KEY_GLOBAL_CPU_LOCK, true)
    }

    fun setGlobalCpuLockDefault(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GLOBAL_CPU_LOCK, enabled).apply()
    }

    fun isGlobalBypassDefault(context: Context): Boolean {
        return prefs(context).safeGetBoolean(KEY_GLOBAL_BYPASS, true)
    }

    fun setGlobalBypassDefault(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_GLOBAL_BYPASS, enabled).apply()
    }

    fun isAppCpuLockEnabled(context: Context, packageName: String): Boolean {
        val sp = prefs(context)
        return sp.safeGetBoolean(KEY_CPU_LOCK_PREFIX + packageName, isGlobalCpuLockDefault(context))
    }

    fun getGamePerfLevel(context: Context, packageName: String): String {
        val sp = prefs(context)
        val defaultLevel = if (isAppCpuLockEnabled(context, packageName)) "extreme" else "balanced"
        val stored = sp.safeGetString(KEY_PERF_LEVEL_PREFIX + packageName, defaultLevel)
        return normalizePerfLevel(stored, defaultLevel)
    }

    fun setGamePerfLevel(context: Context, packageName: String, level: String) {
        val normalized = normalizePerfLevel(level)
        prefs(context).edit()
            .putString(KEY_PERF_LEVEL_PREFIX + packageName, normalized)
            .putBoolean(KEY_CPU_LOCK_PREFIX + packageName, normalized == "extreme")
            .apply()
    }

    fun getGameRefreshRate(context: Context, packageName: String): Int {
        return normalizeRefreshRate(prefs(context).safeGetInt(KEY_REFRESH_RATE_PREFIX + packageName, 120))
    }

    fun setGameRefreshRate(context: Context, packageName: String, refreshRate: Int) {
        prefs(context).edit()
            .putInt(KEY_REFRESH_RATE_PREFIX + packageName, normalizeRefreshRate(refreshRate))
            .apply()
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
        val sp = prefs(context)
        val scope = if (sp.contains("custom_touch_${packageName}_is_custom")) {
            packageName
        } else {
            GLOBAL_TOUCH_KEY
        }
        return readTouchProfileFromPrefs(sp, scope)
    }

    internal fun readTouchProfileFromPrefs(
        prefs: SharedPreferences,
        keyScope: String
    ): TouchProfile {
        val prefix = "custom_touch_${keyScope}_"
        val isCustom = prefs.safeGetBoolean("${prefix}is_custom", false)
        val gameMode = if (prefs.safeGetInt("${prefix}game_mode", 1) != 0) 1 else 0
        return TouchProfile(
            isCustom = isCustom,
            gameMode = gameMode,
            tapSensitivity = prefs.safeGetInt("${prefix}tap", TouchProfile.DEFAULT_TOUCH_LEVEL)
                .coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL),
            followPerformance = prefs.safeGetInt("${prefix}follow", TouchProfile.DEFAULT_TOUCH_LEVEL)
                .coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL),
            aimSensitivity = prefs.safeGetInt("${prefix}aim", TouchProfile.DEFAULT_TOUCH_LEVEL)
                .coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL),
            tapStability = prefs.safeGetInt("${prefix}stability", TouchProfile.DEFAULT_TOUCH_LEVEL)
                .coerceIn(TouchProfile.MIN_TOUCH_LEVEL, TouchProfile.MAX_TOUCH_LEVEL),
            edgeFilter = prefs.safeGetInt("${prefix}edge", TouchProfile.DEFAULT_EDGE_FILTER)
                .coerceIn(TouchProfile.MIN_EDGE_FILTER, TouchProfile.MAX_EDGE_FILTER)
        )
    }

    fun saveCustomTouchProfile(context: Context, packageName: String, profile: TouchProfile) {
        val sp = prefs(context)
        val prefix = "custom_touch_${packageName}_"

        sp.edit()
            .putBoolean("${prefix}is_custom", profile.isCustom)
            .putInt("${prefix}game_mode", if (profile.gameMode != 0) 1 else 0)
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
        return prefs(context).safeGetBoolean("bypass_$packageName", isGlobalBypassDefault(context))
    }

    fun setAppBypassCharging(context: Context, packageName: String, enabled: Boolean) {
        prefs(context).edit().putBoolean("bypass_$packageName", enabled).apply()
    }

    fun isAppOverlayEnabled(context: Context, packageName: String): Boolean {
        return prefs(context).safeGetBoolean("overlay_$packageName", true)
    }

    fun setAppOverlayEnabled(context: Context, packageName: String, enabled: Boolean) {
        prefs(context).edit().putBoolean("overlay_$packageName", enabled).apply()
    }

    fun isAppGyroLockEnabled(context: Context, packageName: String): Boolean {
        return prefs(context).safeGetBoolean("gyro_lock_$packageName", true)
    }

    fun setAppGyroLockEnabled(context: Context, packageName: String, enabled: Boolean) {
        prefs(context).edit().putBoolean("gyro_lock_$packageName", enabled).apply()
    }

    fun getSidebarEdge(context: Context): String {
        return normalizeSidebarEdge(prefs(context).safeGetString(KEY_SIDEBAR_EDGE, "left"))
    }

    fun setSidebarEdge(context: Context, edge: String) {
        prefs(context).edit().putString(KEY_SIDEBAR_EDGE, normalizeSidebarEdge(edge)).apply()
    }

    internal fun sanitizeHandleYFraction(fraction: Float): Float {
        return if (fraction.isFinite()) fraction.coerceIn(0.02f, 0.85f) else 0.22f
    }

    fun getSidebarHandleYFraction(context: Context): Float {
        return sanitizeHandleYFraction(prefs(context).safeGetFloat(KEY_SIDEBAR_HANDLE_Y, 0.22f))
    }

    fun setSidebarHandleYFraction(context: Context, fraction: Float) {
        prefs(context).edit().putFloat(KEY_SIDEBAR_HANDLE_Y, sanitizeHandleYFraction(fraction)).apply()
    }

    fun getSidebarShortcutPackages(context: Context): List<String> {
        val sp = prefs(context)
        val pm = context.applicationContext.packageManager
        val isCustomized = sp.safeGetBoolean(KEY_SIDEBAR_SHORTCUTS_CUSTOMIZED, false)
        if (isCustomized) {
            val saved = sp.safeGetString(KEY_SIDEBAR_SHORTCUTS, "") ?: ""
            return saved.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() && pm.getLaunchIntentForPackage(it) != null }
        }
        return discoverDefaultShortcutPackages(context)
    }

    fun setSidebarShortcutPackages(context: Context, packages: List<String>) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs(context).edit()
            .putBoolean(KEY_SIDEBAR_SHORTCUTS_CUSTOMIZED, true)
            .putString(KEY_SIDEBAR_SHORTCUTS, cleaned.joinToString(","))
            .apply()
    }

    private fun discoverDefaultShortcutPackages(context: Context): List<String> {
        val pm = context.applicationContext.packageManager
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
            } catch (_: Exception) {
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

        val pm = context.applicationContext.packageManager
        val sp = prefs(context)
        val thisAppPkg = context.packageName
        val uninstalled = mutableSetOf<String>()

        val result = enabledSet
            .mapNotNull { pkgName ->
                if (pkgName == thisAppPkg) {
                    uninstalled.add(pkgName)
                    return@mapNotNull null
                }
                try {
                    val appInfo = pm.getApplicationInfo(pkgName, 0)
                    val label = pm.getApplicationLabel(appInfo).toString()
                    buildAppEntry(sp, pkgName, label, isAdded = true)
                } catch (_: PackageManager.NameNotFoundException) {
                    uninstalled.add(pkgName)
                    null
                } catch (_: Exception) {
                    null
                }
            }
            .sortedBy { it.appName.lowercase(Locale.ROOT) }

        if (uninstalled.isNotEmpty()) {
            pruneRemovedEnabledPackages(context, uninstalled)
        }
        return result
    }

    fun loadLauncherCatalog(context: Context): List<AppEntry> {
        val pm = context.applicationContext.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolveInfos = try {
            pm.queryIntentActivities(intent, 0)
        } catch (_: Exception) {
            emptyList()
        }
        val enabledSet = getEnabledPackages(context)
        val sp = prefs(context)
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
                buildAppEntry(sp, pkgName, label, isAdded = isAdded)
            }
            .distinctBy { it.packageName }
            .sortedWith(
                compareByDescending<AppEntry> { it.isAddedToLibrary }
                    .thenBy { it.appName.lowercase(Locale.ROOT) }
            )
    }

    private fun buildAppEntry(
        prefs: SharedPreferences,
        pkgName: String,
        label: String,
        isAdded: Boolean
    ): AppEntry {
        val defaultCpuLock = prefs.safeGetBoolean(KEY_GLOBAL_CPU_LOCK, true)
        val defaultBypass = prefs.safeGetBoolean(KEY_GLOBAL_BYPASS, true)
        val isCpuLock = prefs.safeGetBoolean(KEY_CPU_LOCK_PREFIX + pkgName, defaultCpuLock)
        val defaultLevel = if (isCpuLock) "extreme" else "balanced"
        val perfLevel = normalizePerfLevel(prefs.safeGetString(KEY_PERF_LEVEL_PREFIX + pkgName, defaultLevel), defaultLevel)
        val refreshRate = normalizeRefreshRate(prefs.safeGetInt(KEY_REFRESH_RATE_PREFIX + pkgName, 120))
        val touchScope = if (prefs.contains("custom_touch_${pkgName}_is_custom")) pkgName else GLOBAL_TOUCH_KEY
        val touchProfile = readTouchProfileFromPrefs(prefs, touchScope)

        return AppEntry(
            packageName = pkgName,
            appName = label,
            isAddedToLibrary = isAdded,
            isCpuLockEnabled = perfLevel == "extreme",
            touchProfile = touchProfile,
            perfLevel = perfLevel,
            refreshRate = refreshRate,
            isBypassEnabled = prefs.safeGetBoolean("bypass_$pkgName", defaultBypass),
            isOverlayEnabled = prefs.safeGetBoolean("overlay_$pkgName", true),
            isGyroLockEnabled = prefs.safeGetBoolean("gyro_lock_$pkgName", true),
            isFpsgoDisabled = prefs.safeGetBoolean(KEY_FPSGO_PREFIX + pkgName, true)
        )
    }

    // Synchronous commit is intentional here (invoked on Dispatchers.IO) so crash recovery
    // does not lose session markers across process death.
    @SuppressLint("ApplySharedPref")
    fun setActiveSession(context: Context, packageName: String, isManual: Boolean) {
        val trimmed = packageName.trim()
        if (trimmed.isEmpty()) {
            clearActiveSession(context)
            return
        }
        prefs(context)
            .edit()
            .putString(KEY_ACTIVE_SESSION_PACKAGE, trimmed)
            .putBoolean(KEY_ACTIVE_SESSION_MANUAL, isManual)
            .putLong(KEY_ACTIVE_SESSION_AT_MS, System.currentTimeMillis())
            .putLong(KEY_ACTIVE_SESSION_ELAPSED_MS, SystemClock.elapsedRealtime())
            .putString(KEY_ACTIVE_SESSION_BOOT_ID, readCurrentBootId())
            .commit()
    }

    @SuppressLint("ApplySharedPref")
    fun clearActiveSession(context: Context) {
        prefs(context)
            .edit()
            .remove(KEY_ACTIVE_SESSION_PACKAGE)
            .remove(KEY_ACTIVE_SESSION_MANUAL)
            .remove(KEY_ACTIVE_SESSION_AT_MS)
            .remove(KEY_ACTIVE_SESSION_ELAPSED_MS)
            .remove(KEY_ACTIVE_SESSION_BOOT_ID)
            .commit()
    }

    fun getActiveSessionPackage(
        context: Context,
        maxAgeMs: Long = 12L * 60L * 60L * 1000L
    ): String? {
        val sp = prefs(context)
        val pkg = sp.safeGetString(KEY_ACTIVE_SESSION_PACKAGE, null)?.trim()
        if (pkg.isNullOrEmpty()) return null
        val savedBootId = sp.safeGetString(KEY_ACTIVE_SESSION_BOOT_ID, null)?.trim()
        val savedElapsedMs = sp.safeGetLong(KEY_ACTIVE_SESSION_ELAPSED_MS, 0L)
        val savedWallMs = sp.safeGetLong(KEY_ACTIVE_SESSION_AT_MS, 0L)
        val valid = isActiveSessionValid(
            savedBootId = savedBootId,
            currentBootId = readCurrentBootId(),
            savedElapsedMs = savedElapsedMs,
            currentElapsedMs = SystemClock.elapsedRealtime(),
            savedWallMs = savedWallMs,
            currentWallMs = System.currentTimeMillis(),
            maxAgeMs = maxAgeMs
        )
        return if (valid) pkg else null
    }

    fun wasActiveSessionManual(context: Context): Boolean {
        return prefs(context).safeGetBoolean(KEY_ACTIVE_SESSION_MANUAL, false)
    }
}
