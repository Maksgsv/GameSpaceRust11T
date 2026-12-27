package com.agate.gamebooster.mapping

import android.content.Context
import com.agate.gamebooster.nativecore.RustCore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Thin facade delegating all JSON v2 profile storage, v1 migration, canonical path guards,
 * corrupt backups, and atomic writes to Rust (`gamespace_core::mapping::JsonProfileManager`).
 */
object JsonProfileManager {
    private fun ensure(context: Context) {
        RustCore.ensureBootstrapped(context)
    }

    fun hasSavedStore(context: Context, packageName: String): Boolean {
        ensure(context)
        return RustCore.isLoaded && RustCore.nativeMappingHasSavedStore(packageName)
    }

    fun isMappingEnabledForGame(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        ensure(context)
        val snap = RustCore.parseJsonObjectOrNull(RustCore.nativeConfigSnapshotJson()) ?: return false
        return snap.optJSONObject("games")?.optJSONObject(packageName)?.optBoolean("mappingEnabled", false) == true
    }

    fun setMappingEnabledForGame(context: Context, packageName: String, enabled: Boolean) {
        if (packageName.isBlank()) return
        ensure(context)
        val patch = JSONObject().put("mappingEnabled", enabled).toString()
        check(RustCore.nativeConfigSaveGameProfileJson(packageName, patch)) { "Cannot save mapping preference" }
    }

    fun loadStore(context: Context, packageName: String): GameMappingStore {
        ensure(context)
        if (!RustCore.isLoaded) return GameMappingStore.defaultFor(packageName)
        val raw = RustCore.nativeMappingLoadStoreJson(packageName)
        return GameMappingStore.fromJson(RustCore.parseJsonObjectOrNull(raw), packageName)
    }

    fun saveStore(context: Context, store: GameMappingStore): Boolean {
        ensure(context)
        return RustCore.isLoaded && RustCore.nativeMappingSaveStoreJson(store.toJson().toString())
    }

    internal fun requireSavedStore(raw: String?, packageName: String): GameMappingStore {
        val obj = checkNotNull(RustCore.parseJsonObjectOrNull(raw)) { "Could not save mapping profile" }
        check(obj.optString("packageName") == packageName && (obj.optJSONArray("profiles")?.length() ?: 0) > 0)
        return GameMappingStore.fromJson(obj, packageName)
    }

    fun saveNodesToProfile(
        context: Context,
        packageName: String,
        profileId: String?,
        nodes: List<MappingNodeConfig>,
        baseWidthPx: Int = 2400,
        baseHeightPx: Int = 1080,
        activateProfile: Boolean = false
    ): GameMappingStore {
        ensure(context)
        check(RustCore.isLoaded) { "Native mapping store unavailable" }
        val arr = JSONArray().apply { nodes.forEach { put(it.toJson()) } }
        val raw = RustCore.nativeMappingSaveNodesJson(
            packageName,
            profileId ?: "",
            arr.toString(),
            baseWidthPx,
            baseHeightPx,
            activateProfile
        )
        return requireSavedStore(raw, packageName)
    }

    fun saveNodesToActiveProfile(
        context: Context,
        packageName: String,
        nodes: List<MappingNodeConfig>,
        baseWidthPx: Int = 2400,
        baseHeightPx: Int = 1080
    ): GameMappingStore = saveNodesToProfile(context, packageName, null, nodes, baseWidthPx, baseHeightPx, true)

    fun createProfile(
        context: Context,
        packageName: String,
        name: String,
        baseWidthPx: Int = 2400,
        baseHeightPx: Int = 1080
    ): GameMappingStore {
        ensure(context)
        check(RustCore.isLoaded) { "Native mapping store unavailable" }
        val raw = RustCore.nativeMappingCreateProfileJson(packageName, name, baseWidthPx, baseHeightPx)
        return requireSavedStore(raw, packageName)
    }

    fun renameProfile(
        context: Context,
        packageName: String,
        profileId: String,
        newName: String
    ): GameMappingStore {
        ensure(context)
        check(RustCore.isLoaded) { "Native mapping store unavailable" }
        val raw = RustCore.nativeMappingRenameProfileJson(packageName, profileId, newName)
        return requireSavedStore(raw, packageName)
    }

    fun selectActiveProfile(
        context: Context,
        packageName: String,
        profileId: String
    ): GameMappingStore {
        ensure(context)
        check(RustCore.isLoaded) { "Native mapping store unavailable" }
        val raw = RustCore.nativeMappingSelectActiveProfileJson(packageName, profileId)
        return requireSavedStore(raw, packageName)
    }

    fun deleteProfile(
        context: Context,
        packageName: String,
        profileId: String
    ): GameMappingStore {
        ensure(context)
        check(RustCore.isLoaded) { "Native mapping store unavailable" }
        val raw = RustCore.nativeMappingDeleteProfileJson(packageName, profileId)
        return requireSavedStore(raw, packageName)
    }
}
