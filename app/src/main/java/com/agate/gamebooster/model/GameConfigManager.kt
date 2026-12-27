package com.agate.gamebooster.model

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.nativecore.RustCore
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

@Immutable
data class GameProfileUpdate(
    val perfLevel: String,
    val refreshRate: Int,
    val touchProfile: TouchProfile,
    val touchModified: Boolean,
    val bypass: Boolean,
    val hud: Boolean,
    val gyroLock: Boolean,
    val fpsgoBypass: Boolean,
    val saturationBoost: Float = 1.0f
)

@Immutable
data class GlobalPreferences(
    val autoGameDetection: Boolean,
    val isGlobalCpuLockEnabled: Boolean,
    val isGlobalBypassEnabled: Boolean,
    val isTelemetryShieldEnabled: Boolean,
    val isThermalBypassEnabled: Boolean,
    val sidebarEdgeSide: String,
    val globalTouchProfile: TouchProfile = TouchProfile.defaultProfile(),
    val batteryFloorPct: Int = 20,
    val batteryCutoffDeciC: Int = 480,
    val socCutoffMilliC: Int = 85000,
    val crosshairConfig: CrosshairConfig = CrosshairConfig.defaultConfig(),
    val rightPanelTools: List<QuickToolSlot> = QuickToolSlot.defaultSlots()
)

/**
 * Thin Android config & PackageManager facade delegating all persistent settings, clamping,
 * and boot-validated active-session state to Rust's atomic `JsonConfigStore`.
 */
object GameConfigManager {
    private const val LEGACY_PREFS = "agate_booster_prefs"
    private const val LEGACY_THEME_PREFS = "agate_theme_prefs"
    private const val LEGACY_BACKUP_PREFS = "agate_telemetry_settings_backup"
    private const val DEFAULT_MAX_SESSION_AGE_MS = 12L * 60L * 60L * 1000L

    private fun ensureReady(context: Context) {
        RustCore.ensureBootstrapped(context)
    }

    private fun snapshot(context: Context): JSONObject {
        ensureReady(context)
        return RustCore.parseJsonObjectOrNull(RustCore.nativeConfigSnapshotJson()) ?: JSONObject()
    }

    private fun patch(context: Context, block: JSONObject.() -> Unit) {
        ensureReady(context)
        val obj = JSONObject().apply(block)
        check(RustCore.nativeConfigUpdateJson(obj.toString())) { "Could not save preferences" }
    }

    private fun patchGame(context: Context, pkg: String, block: JSONObject.() -> Unit) {
        ensureReady(context)
        val obj = JSONObject().apply(block)
        check(RustCore.nativeConfigSaveGameProfileJson(pkg, obj.toString())) {
            "Could not persist game profile for $pkg"
        }
    }

    fun saveGameProfile(context: Context, pkg: String, update: GameProfileUpdate) {
        patchGame(context, pkg) {
            put("perfLevel", update.perfLevel)
            put("refreshRate", update.refreshRate)
            if (update.touchModified) put("customTouchProfile", update.touchProfile.toJson())
            put("bypassEnabled", update.bypass)
            put("overlayEnabled", update.hud)
            put("gyroLockEnabled", update.gyroLock)
            put("fpsgoDisabled", update.fpsgoBypass)
            put("saturationBoost", normalizeSaturation(update.saturationBoost).toDouble())
        }
    }

    /**
     * One-time migration from legacy SharedPreferences (Rework_Game_Space_Lite v1.x)
     * into Rust's `agate_config.json` when upgrading in place (`com.agate.gamebooster`).
     */
    fun migrateLegacySharedPreferencesIfNeeded(context: Context) {
        ensureReady(context)
        val cur = snapshot(context)
        if (cur.optBoolean("legacyMigrated", false)) return
        val appCtx = context.applicationContext ?: context
        val sp = appCtx.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        try {
            if (sp.all.isEmpty()) {
                patch(appCtx) { put("legacyMigrated", true) }
                return
            }
            val themeSp = appCtx.getSharedPreferences(LEGACY_THEME_PREFS, Context.MODE_PRIVATE)
            val backupSp = appCtx.getSharedPreferences(LEGACY_BACKUP_PREFS, Context.MODE_PRIVATE)
            val enabled = safeGetStringSet(sp, "enabled_games")
            val gamesObj = JSONObject()
            val allKeys = sp.all.keys
            val pkgCandidates = LinkedHashSet<String>(enabled)
            for (k in allKeys) {
                for (prefix in listOf("perf_level_", "cpulock_", "refresh_rate_", "bypass_", "overlay_", "gyro_lock_", "fpsgo_disabled_", "mapping_enabled_")) {
                    if (k.startsWith(prefix)) {
                        pkgCandidates.add(k.removePrefix(prefix))
                    }
                }
                if (k.startsWith("custom_touch_") && k.endsWith("_is_custom")) {
                    val scope = k.removePrefix("custom_touch_").removeSuffix("_is_custom")
                    if (scope != "__global__") pkgCandidates.add(scope)
                }
            }
            for (pkg in pkgCandidates) {
                if (pkg.isBlank()) continue
                val g = JSONObject()
                if (sp.contains("perf_level_$pkg")) g.put("perfLevel", safeGetString(sp, "perf_level_$pkg", "extreme"))
                if (sp.contains("cpulock_$pkg")) g.put("cpuLockEnabled", safeGetBoolean(sp, "cpulock_$pkg", true))
                if (sp.contains("refresh_rate_$pkg")) g.put("refreshRate", safeGetInt(sp, "refresh_rate_$pkg", 120))
                if (sp.contains("bypass_$pkg")) g.put("bypassEnabled", safeGetBoolean(sp, "bypass_$pkg", true))
                if (sp.contains("overlay_$pkg")) g.put("overlayEnabled", safeGetBoolean(sp, "overlay_$pkg", true))
                if (sp.contains("gyro_lock_$pkg")) g.put("gyroLockEnabled", safeGetBoolean(sp, "gyro_lock_$pkg", true))
                if (sp.contains("fpsgo_disabled_$pkg")) g.put("fpsgoDisabled", safeGetBoolean(sp, "fpsgo_disabled_$pkg", true))
                if (sp.contains("mapping_enabled_$pkg")) g.put("mappingEnabled", safeGetBoolean(sp, "mapping_enabled_$pkg", false))
                if (sp.contains("custom_touch_${pkg}_is_custom")) {
                    g.put("customTouchProfile", readLegacyTouch(sp, pkg).toJson())
                }
                gamesObj.put(pkg, g)
            }
            val legacy = JSONObject().apply {
                put("autoGameDetection", safeGetBoolean(sp, "auto_game_detection", true))
                put("thermalBypassEnabled", safeGetBoolean(sp, "system_thermal_bypass", true))
                put("telemetryShieldEnabled", safeGetBoolean(sp, "system_telemetry_shield", false))
                put("backgroundKillerEnabled", safeGetBoolean(sp, "system_background_killer", true))
                put("globalCpuLockDefault", safeGetBoolean(sp, "system_global_cpu_lock_default", true))
                put("globalBypassDefault", safeGetBoolean(sp, "system_global_bypass_default", true))
                put("batteryProtectionFloor", safeGetInt(sp, "system_battery_floor", 20))
                put("thermalThresholdBattery", safeGetInt(sp, "thermal_thresh_bat", 480))
                put("thermalThresholdSoc", safeGetInt(sp, "thermal_thresh_soc", 85000))
                put("globalTouchProfile", readLegacyTouch(sp, "__global__").toJson())
                put("sidebarEdge", safeGetString(sp, "sidebar_edge_side", "left"))
                put("sidebarHandleYFraction", safeGetFloat(sp, "sidebar_handle_y_fraction", 0.22f).toDouble())
                put("sidebarShortcutsCustomized", safeGetBoolean(sp, "sidebar_shortcuts_customized", false))
                val shortcutsRaw = safeGetString(sp, "sidebar_floating_shortcuts", "")
                put("sidebarShortcutPackages", JSONArray(shortcutsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }))
                put("enabledGames", JSONArray(enabled.toList()))
                put("games", gamesObj)
                put("colorPaletteMode", safeGetString(themeSp, "color_palette_mode", "EMERALD"))
                put("liveLogEnabled", safeGetBoolean(sp, "live_log_enabled", true))
                put("liveLogLastExitTs", safeGetLong(sp, "live_log_last_exit_ts", 0L))
                if (safeGetBoolean(backupSp, "backup_captured", false)) {
                    val bMap = JSONObject()
                    for ((k, v) in backupSp.all) {
                        if (k != "backup_captured" && v is String) bMap.put(k, v)
                    }
                    put("telemetrySettingsBackup", bMap)
                }
                put("legacyMigrated", true)
            }
            check(RustCore.nativeConfigImportLegacyJson(legacy.toString())) { "Could not import preferences" }
        } catch (e: Exception) {
            Log.w("GameConfigManager", "Preference migration failed, will retry on next startup", e)
        }
    }

    private fun readLegacyTouch(sp: SharedPreferences, scope: String): TouchProfile = TouchProfile(
        isCustom = safeGetBoolean(sp, "custom_touch_${scope}_is_custom", false),
        gameMode = if (safeGetInt(sp, "custom_touch_${scope}_game_mode", 1) != 0) 1 else 0,
        tapSensitivity = safeGetInt(sp, "custom_touch_${scope}_tap", 3).coerceIn(1, 5),
        followPerformance = safeGetInt(sp, "custom_touch_${scope}_follow", 3).coerceIn(1, 5),
        aimSensitivity = safeGetInt(sp, "custom_touch_${scope}_aim", 3).coerceIn(1, 5),
        tapStability = safeGetInt(sp, "custom_touch_${scope}_stability", 3).coerceIn(1, 5),
        edgeFilter = safeGetInt(sp, "custom_touch_${scope}_edge", 0).coerceIn(0, 3)
    )

    private fun safeGetBoolean(sp: SharedPreferences, k: String, def: Boolean) = try { sp.getBoolean(k, def) } catch (_: ClassCastException) { def }
    private fun safeGetInt(sp: SharedPreferences, k: String, def: Int) = try { sp.getInt(k, def) } catch (_: ClassCastException) { def }
    private fun safeGetLong(sp: SharedPreferences, k: String, def: Long) = try { sp.getLong(k, def) } catch (_: ClassCastException) { def }
    private fun safeGetFloat(sp: SharedPreferences, k: String, def: Float) = try { sp.getFloat(k, def) } catch (_: ClassCastException) { def }
    private fun safeGetString(sp: SharedPreferences, k: String, def: String) = try { sp.getString(k, def) ?: def } catch (_: ClassCastException) { def }
    private fun safeGetStringSet(sp: SharedPreferences, k: String): Set<String> = try { sp.getStringSet(k, emptySet())?.toSet() ?: emptySet() } catch (_: ClassCastException) { emptySet() }

    // --- Pure Sanitizers delegated to Rust ---
    internal fun normalizePerfLevel(raw: String?, fallback: String = "extreme"): String =
        RustCore.nativeConfigNormalizePerfLevel(raw ?: "", fallback)

    internal fun normalizeRefreshRate(hz: Int): Int = RustCore.nativeConfigNormalizeRefreshRate(hz)

    internal fun normalizeSaturation(level: Float): Float =
        if (RustCore.isLoaded) RustCore.nativeConfigNormalizeSaturation(level)
        else if (level.isFinite()) level.coerceIn(1.0f, 2.0f) else 1.0f

    internal fun normalizeSidebarEdge(raw: String?): String =
        RustCore.nativeConfigNormalizeSidebarEdge(raw ?: "")

    internal fun sanitizeHandleYFraction(raw: Float): Float =
        RustCore.nativeConfigSanitizeHandleY(raw)

    internal fun isActiveSessionValid(
        savedBootId: String?,
        currentBootId: String,
        savedElapsedMs: Long,
        currentElapsedMs: Long,
        savedWallMs: Long,
        currentWallMs: Long,
        maxAgeMs: Long
    ): Boolean = RustCore.nativeConfigIsActiveSessionValid(
        savedBootId ?: "",
        currentBootId,
        savedElapsedMs,
        currentElapsedMs,
        savedWallMs,
        currentWallMs,
        maxAgeMs
    )

    // --- Global Flags & Thresholds ---
    fun globalPreferences(context: Context): GlobalPreferences {
        val snap = snapshot(context)
        return GlobalPreferences(
            autoGameDetection = snap.optBoolean("autoGameDetection", true),
            isGlobalCpuLockEnabled = snap.optBoolean("globalCpuLockDefault", true),
            isGlobalBypassEnabled = snap.optBoolean("globalBypassDefault", true),
            isTelemetryShieldEnabled = snap.optBoolean("telemetryShieldEnabled", false),
            isThermalBypassEnabled = snap.optBoolean("thermalBypassEnabled", true),
            sidebarEdgeSide = snap.optString("sidebarEdge", "left"),
            globalTouchProfile = TouchProfile.fromJson(snap.optJSONObject("globalTouchProfile")),
            batteryFloorPct = snap.optInt("batteryProtectionFloor", 20),
            batteryCutoffDeciC = snap.optInt("thermalThresholdBattery", 480),
            socCutoffMilliC = snap.optInt("thermalThresholdSoc", 85000),
            crosshairConfig = CrosshairConfig.fromJson(snap.optJSONObject("crosshair")),
            rightPanelTools = QuickToolSlot.fromJsonArray(snap.optJSONArray("rightPanelTools"))
        )
    }

    fun isAutoDetectEnabled(context: Context): Boolean = snapshot(context).optBoolean("autoGameDetection", true)
    fun setAutoDetectEnabled(context: Context, enabled: Boolean) = patch(context) { put("autoGameDetection", enabled) }

    fun isThermalBypassEnabled(context: Context): Boolean = snapshot(context).optBoolean("thermalBypassEnabled", true)
    fun setThermalBypassEnabled(context: Context, enabled: Boolean) = patch(context) { put("thermalBypassEnabled", enabled) }

    fun isTelemetryShieldEnabled(context: Context): Boolean = snapshot(context).optBoolean("telemetryShieldEnabled", false)
    fun setTelemetryShieldEnabled(context: Context, enabled: Boolean) = patch(context) { put("telemetryShieldEnabled", enabled) }

    fun isBackgroundKillerEnabled(context: Context): Boolean = snapshot(context).optBoolean("backgroundKillerEnabled", true)
    fun setBackgroundKillerEnabled(context: Context, enabled: Boolean) = patch(context) { put("backgroundKillerEnabled", enabled) }

    fun isGlobalCpuLockDefault(context: Context): Boolean = snapshot(context).optBoolean("globalCpuLockDefault", true)
    fun setGlobalCpuLockDefault(context: Context, enabled: Boolean) = patch(context) { put("globalCpuLockDefault", enabled) }

    fun isGlobalBypassDefault(context: Context): Boolean = snapshot(context).optBoolean("globalBypassDefault", true)
    fun setGlobalBypassDefault(context: Context, enabled: Boolean) = patch(context) { put("globalBypassDefault", enabled) }

    fun getBatteryProtectionFloor(context: Context): Int = snapshot(context).optInt("batteryProtectionFloor", 20).coerceIn(10, 50)
    fun setBatteryProtectionFloor(context: Context, floor: Int) = patch(context) { put("batteryProtectionFloor", floor.coerceIn(10, 50)) }

    fun getThermalThresholdBattery(context: Context): Int = snapshot(context).optInt("thermalThresholdBattery", 480).coerceIn(450, 550)
    fun setThermalThresholdBattery(context: Context, deciC: Int) = patch(context) { put("thermalThresholdBattery", deciC.coerceIn(450, 550)) }

    fun getThermalThresholdSoc(context: Context): Int = snapshot(context).optInt("thermalThresholdSoc", 85000).coerceIn(78000, 95000)
    fun setThermalThresholdSoc(context: Context, milliC: Int) = patch(context) { put("thermalThresholdSoc", milliC.coerceIn(78000, 95000)) }

    // --- Enabled Games & Per-Game Profiles ---
    fun hasAutoTargets(context: Context): Boolean {
        ensureReady(context)
        return RustCore.nativeConfigHasAutoTarget(null)
    }

    fun shouldAutoActivate(context: Context, pkg: String): Boolean {
        ensureReady(context)
        return RustCore.nativeConfigHasAutoTarget(pkg)
    }

    fun getEnabledPackages(context: Context): Set<String> {
        ensureReady(context)
        val arr = JSONArray(RustCore.nativeConfigEnabledGamesJson())
        val out = LinkedHashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    fun isGameEnabled(context: Context, pkg: String): Boolean = getEnabledPackages(context).contains(pkg.trim())

    fun setGameEnabled(context: Context, pkg: String, enabled: Boolean) {
        ensureReady(context)
        check(RustCore.nativeConfigSetGameEnabled(pkg, enabled)) { "Could not update library for $pkg" }
    }

    fun setEnabledPackages(context: Context, pkgs: Set<String>) {
        ensureReady(context)
        check(RustCore.nativeConfigSetEnabledGamesJson(RustCore.stringListToJsonArray(pkgs.toList()))) {
            "Could not save game library"
        }
    }

    private fun gameObj(snap: JSONObject, pkg: String): JSONObject? = snap.optJSONObject("games")?.optJSONObject(pkg)

    fun isAppCpuLockEnabled(context: Context, pkg: String): Boolean {
        val snap = snapshot(context)
        val def = snap.optBoolean("globalCpuLockDefault", true)
        val g = gameObj(snap, pkg)
        return if (g != null && g.has("cpuLockEnabled") && !g.isNull("cpuLockEnabled")) g.optBoolean("cpuLockEnabled", def) else def
    }

    fun getGamePerfLevel(context: Context, pkg: String): String {
        val snap = snapshot(context)
        val cpuDef = snap.optBoolean("globalCpuLockDefault", true)
        val g = gameObj(snap, pkg)
        val cpu = if (g != null && g.has("cpuLockEnabled") && !g.isNull("cpuLockEnabled")) g.optBoolean("cpuLockEnabled", cpuDef) else cpuDef
        val fallback = if (cpu) "extreme" else "balanced"
        val raw = g?.optString("perfLevel", "")?.takeIf { it.isNotBlank() && it != "null" }
        return normalizePerfLevel(raw, fallback)
    }

    fun setGamePerfLevel(context: Context, pkg: String, perfLevel: String) {
        val norm = normalizePerfLevel(perfLevel)
        patchGame(context, pkg) {
            put("perfLevel", norm)
            put("cpuLockEnabled", norm == "extreme")
        }
    }

    fun getGameRefreshRate(context: Context, pkg: String): Int {
        val g = gameObj(snapshot(context), pkg)
        return normalizeRefreshRate(g?.optInt("refreshRate", 120) ?: 120)
    }

    fun setGameRefreshRate(context: Context, pkg: String, hz: Int) {
        patchGame(context, pkg) { put("refreshRate", normalizeRefreshRate(hz)) }
    }

    fun getGameSaturation(context: Context, pkg: String): Float {
        ensureReady(context)
        return if (RustCore.isLoaded) RustCore.nativeConfigGetGameSaturation(pkg) else 1.0f
    }

    fun setGameSaturation(context: Context, pkg: String, level: Float) {
        ensureReady(context)
        check(RustCore.isLoaded && RustCore.nativeConfigSetGameSaturation(pkg, level)) {
            "Could not save game saturation"
        }
    }

    fun isAppBypassCharging(context: Context, pkg: String): Boolean {
        val snap = snapshot(context)
        val def = snap.optBoolean("globalBypassDefault", true)
        val g = gameObj(snap, pkg)
        return if (g != null && g.has("bypassEnabled") && !g.isNull("bypassEnabled")) g.optBoolean("bypassEnabled", def) else def
    }

    fun setAppBypassCharging(context: Context, pkg: String, enabled: Boolean) {
        patchGame(context, pkg) { put("bypassEnabled", enabled) }
    }

    fun isAppOverlayEnabled(context: Context, pkg: String): Boolean {
        val g = gameObj(snapshot(context), pkg)
        return if (g != null && g.has("overlayEnabled") && !g.isNull("overlayEnabled")) g.optBoolean("overlayEnabled", true) else true
    }

    fun setAppOverlayEnabled(context: Context, pkg: String, enabled: Boolean) {
        patchGame(context, pkg) { put("overlayEnabled", enabled) }
    }

    fun isAppGyroLockEnabled(context: Context, pkg: String): Boolean {
        val g = gameObj(snapshot(context), pkg)
        return if (g != null && g.has("gyroLockEnabled") && !g.isNull("gyroLockEnabled")) g.optBoolean("gyroLockEnabled", true) else true
    }

    fun setAppGyroLockEnabled(context: Context, pkg: String, enabled: Boolean) {
        patchGame(context, pkg) { put("gyroLockEnabled", enabled) }
    }

    fun isAppFpsgoDisabled(context: Context, pkg: String): Boolean {
        val g = gameObj(snapshot(context), pkg)
        return if (g != null && g.has("fpsgoDisabled") && !g.isNull("fpsgoDisabled")) g.optBoolean("fpsgoDisabled", true) else true
    }

    fun setAppFpsgoDisabled(context: Context, pkg: String, disabled: Boolean) {
        patchGame(context, pkg) { put("fpsgoDisabled", disabled) }
    }

    fun getGlobalTouchProfile(context: Context): TouchProfile =
        TouchProfile.fromJson(snapshot(context).optJSONObject("globalTouchProfile"))

    fun saveGlobalTouchProfile(context: Context, profile: TouchProfile) {
        patch(context) { put("globalTouchProfile", profile.toJson()) }
    }

    fun getTouchProfiles(context: Context, packages: List<String>): Map<String, TouchProfile> {
        if (packages.isEmpty()) return emptyMap()
        ensureReady(context)
        val profiles = JSONArray(RustCore.nativeConfigTouchProfilesJson(RustCore.stringListToJsonArray(packages)))
        check(profiles.length() == packages.size) { "Incomplete touch profiles" }
        return buildMap(packages.size) {
            packages.forEachIndexed { index, pkg ->
                put(pkg, TouchProfile.fromJson(profiles.getJSONObject(index)))
            }
        }
    }

    fun getCustomTouchProfile(context: Context, pkg: String): TouchProfile =
        getTouchProfiles(context, listOf(pkg)).getValue(pkg)

    fun getGameTouchProfile(context: Context, pkg: String): TouchProfile = getCustomTouchProfile(context, pkg)

    fun saveCustomTouchProfile(context: Context, pkg: String, profile: TouchProfile) {
        patchGame(context, pkg) { put("customTouchProfile", profile.toJson()) }
    }

    // --- Sidebar State ---
    fun getSidebarEdge(context: Context): String =
        normalizeSidebarEdge(snapshot(context).optString("sidebarEdge", "left"))

    fun setSidebarEdge(context: Context, edge: String) {
        patch(context) { put("sidebarEdge", normalizeSidebarEdge(edge)) }
    }

    fun getSidebarHandleYFraction(context: Context): Float =
        sanitizeHandleYFraction(snapshot(context).optDouble("sidebarHandleYFraction", 0.22).toFloat())

    fun setSidebarHandleYFraction(context: Context, fraction: Float) {
        patch(context) { put("sidebarHandleYFraction", sanitizeHandleYFraction(fraction).toDouble()) }
    }

    fun getRightPanelTools(context: Context): List<QuickToolSlot> {
        ensureReady(context)
        if (!RustCore.isLoaded) return QuickToolSlot.defaultSlots()
        return QuickToolSlot.fromJsonString(RustCore.nativeConfigGetRightPanelToolsJson())
    }

    fun saveRightPanelTools(context: Context, tools: List<QuickToolSlot>) {
        ensureReady(context)
        val normalized = QuickToolSlot.normalize(tools)
        check(RustCore.isLoaded && RustCore.nativeConfigSetRightPanelToolsJson(QuickToolSlot.toJsonArray(normalized).toString())) {
            "Could not save Quick Tools"
        }
    }

    fun resetRightPanelTools(context: Context): List<QuickToolSlot> {
        ensureReady(context)
        check(RustCore.isLoaded) { "Native configuration unavailable" }
        val saved = RustCore.nativeConfigResetRightPanelToolsJson()
        check(saved.isNotBlank()) { "Could not reset Quick Tools" }
        return QuickToolSlot.fromJsonString(saved)
    }

    fun getCrosshairConfig(context: Context): CrosshairConfig {
        ensureReady(context)
        if (!RustCore.isLoaded) return CrosshairConfig.defaultConfig()
        return CrosshairConfig.fromJsonString(RustCore.nativeConfigGetCrosshairJson())
    }

    fun saveCrosshairConfig(context: Context, config: CrosshairConfig) {
        ensureReady(context)
        val normalized = config.normalized()
        check(RustCore.isLoaded && RustCore.nativeConfigSetCrosshairJson(normalized.toJson().toString())) {
            "Could not save crosshair settings"
        }
    }

    fun setSidebarShortcutPackages(context: Context, packages: List<String>) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        patch(context) {
            put("sidebarShortcutsCustomized", true)
            put("sidebarShortcutPackages", JSONArray(cleaned))
        }
    }

    fun getSidebarShortcutPackages(context: Context): List<String> {
        val pm = context.packageManager
        val snap = snapshot(context)
        if (snap.optBoolean("sidebarShortcutsCustomized", false)) {
            val arr = snap.optJSONArray("sidebarShortcutPackages") ?: return emptyList()
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val pkg = arr.optString(i, "").trim()
                if (pkg.isNotEmpty() && pm.getLaunchIntentForPackage(pkg) != null) {
                    out.add(pkg)
                }
            }
            return out
        }
        return discoverDefaultShortcutPackages(context)
    }

    private fun discoverDefaultShortcutPackages(context: Context): List<String> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val intents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR),
            Intent(Intent.ACTION_SEND).setType("text/plain")
        )
        val result = LinkedHashSet<String>()
        for (intent in intents) {
            val matches = try { pm.queryIntentActivities(intent, 0) } catch (_: Exception) { emptyList() }
            for (ri in matches) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == selfPkg || pkg == "android" || pkg.startsWith("com.android.systemui")) continue
                if (pm.getLaunchIntentForPackage(pkg) != null) {
                    result.add(pkg)
                    if (result.size >= 6) return result.toList()
                }
            }
        }
        return result.toList()
    }

    // --- Active Session Markers ---
    fun setActiveSession(context: Context, packageName: String, manual: Boolean = false): Boolean {
        ensureReady(context)
        return RustCore.nativeConfigSetActiveSession(
            packageName,
            manual,
            System.currentTimeMillis(),
            SystemClock.elapsedRealtime()
        )
    }

    fun clearActiveSession(context: Context) {
        ensureReady(context)
        if (!RustCore.nativeConfigClearActiveSession()) {
            // The caller still needs to restore hardware settings.
            Log.w("GameConfigManager", "Could not clear the persisted game session")
        }
    }

    fun getActiveSessionPackage(context: Context, maxAgeMs: Long = DEFAULT_MAX_SESSION_AGE_MS): String? {
        ensureReady(context)
        val pkg = RustCore.nativeConfigGetActiveSessionPackage(
            maxAgeMs,
            System.currentTimeMillis(),
            SystemClock.elapsedRealtime()
        )
        return pkg.takeIf { it.isNotBlank() }
    }

    fun wasActiveSessionManual(context: Context): Boolean {
        val sess = snapshot(context).optJSONObject("activeSession") ?: return false
        return sess.optBoolean("manual", false)
    }

    // Resolve the whole catalog against one consistent Rust configuration.
    private fun catalogItem(pkg: String, label: String, added: Boolean) = JSONObject()
        .put("packageName", pkg)
        .put("appName", label)
        .put("isAddedToLibrary", added)

    internal fun buildAppEntries(request: JSONArray): List<AppEntry> {
        if (request.length() == 0) return emptyList()
        val entries = JSONArray(RustCore.nativeConfigBuildAppEntriesJson(request.toString()))
        check(entries.length() == request.length()) { "Incomplete game catalog" }
        return List(entries.length()) { i ->
            val row = entries.getJSONObject(i)
            AppEntry(
                packageName = row.getString("packageName"),
                appName = row.getString("appName"),
                isAddedToLibrary = row.getBoolean("isAddedToLibrary"),
                isCpuLockEnabled = row.getBoolean("isCpuLockEnabled"),
                touchProfile = TouchProfile.fromJson(row.getJSONObject("touchProfile")),
                perfLevel = row.getString("perfLevel"),
                refreshRate = row.getInt("refreshRate"),
                isBypassEnabled = row.getBoolean("isBypassEnabled"),
                isOverlayEnabled = row.getBoolean("isOverlayEnabled"),
                isGyroLockEnabled = row.getBoolean("isGyroLockEnabled"),
                isFpsgoDisabled = row.getBoolean("isFpsgoDisabled"),
                saturationBoost = row.getDouble("saturationBoost").toFloat()
            )
        }
    }

    fun resolveGameProfile(context: Context, pkg: String): AppEntry {
        ensureReady(context)
        return buildAppEntries(JSONArray().put(catalogItem(pkg, pkg, true))).single()
    }

    fun loadLibraryApps(context: Context): List<AppEntry> {
        val enabled = getEnabledPackages(context)
        if (enabled.isEmpty()) return emptyList()
        val pm = context.packageManager
        val selfPkg = context.packageName
        val uninstalled = mutableSetOf<String>()
        val request = JSONArray()
        for (pkg in enabled) {
            if (pkg == selfPkg) {
                uninstalled.add(pkg)
                continue
            }
            try {
                val ai = pm.getApplicationInfo(pkg, 0)
                val label = pm.getApplicationLabel(ai).toString().takeIf { it.isNotBlank() } ?: pkg
                request.put(catalogItem(pkg, label, true))
            } catch (_: PackageManager.NameNotFoundException) {
                uninstalled.add(pkg)
            } catch (_: Exception) {
                // Transient PM failure — keep entry without pruning
            }
        }
        // Remove only confirmed missing packages in one transaction. A failed
        // cleanup can be retried on the next load without hiding installed games.
        if (uninstalled.isNotEmpty() && !RustCore.nativeConfigRemoveGamesJson(JSONArray(uninstalled).toString())) {
            Log.w("GameConfigManager", "Could not prune uninstalled games")
        }
        return buildAppEntries(request).sortedBy { it.appName.lowercase(Locale.ROOT) }
    }

    fun loadLauncherCatalog(context: Context): List<AppEntry> {
        val enabled = getEnabledPackages(context)
        val pm = context.packageManager
        val selfPkg = context.packageName
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = try { pm.queryIntentActivities(intent, 0) } catch (_: Exception) { emptyList() }
        val seen = HashSet<String>()
        val request = JSONArray()
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == selfPkg || !seen.add(pkg)) continue
            val label = try {
                ri.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
            } catch (_: Exception) {
                pkg
            }
            request.put(catalogItem(pkg, label, enabled.contains(pkg)))
        }
        return buildAppEntries(request).sortedWith(
            compareByDescending<AppEntry> { it.isAddedToLibrary }
                .thenBy { it.appName.lowercase(Locale.ROOT) }
        )
    }
}
