package com.agate.gamebooster.mapping

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

object JsonProfileManager {

    private const val TAG = "JsonProfileManager"
    private const val MAPPINGS_DIR = "touch_mappings"
    private const val KEY_MAPPING_ENABLED_PREFIX = "mapping_enabled_"
    private const val PREF_NAME = "agate_booster_prefs"
    private val storeLock = Any()
    private val UNSAFE_FILENAME_REGEX = Regex("[^A-Za-z0-9._-]")

    private fun sanitizeFinite(value: Float, fallback: Float, min: Float, max: Float): Float {
        return if (value.isFinite()) value.coerceIn(min, max) else fallback
    }

    private fun optFiniteFloat(
        obj: JSONObject,
        key: String,
        fallback: Float,
        min: Float,
        max: Float
    ): Float {
        val raw = obj.optDouble(key, fallback.toDouble()).toFloat()
        return sanitizeFinite(raw, fallback, min, max)
    }

    private fun profileFile(context: Context, packageName: String): File {
        val dir = File(context.applicationContext.filesDir, MAPPINGS_DIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val safePkg = packageName
            .replace(UNSAFE_FILENAME_REGEX, "_")
            .replace("..", "_")
            .ifBlank { "global" }
        return File(dir, "$safePkg.json")
    }

    fun hasSavedStore(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return profileFile(context, packageName).exists()
    }

    fun isMappingEnabledForGame(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_MAPPING_ENABLED_PREFIX + packageName, false)
    }

    fun setMappingEnabledForGame(context: Context, packageName: String, enabled: Boolean) {
        if (packageName.isBlank()) return
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_MAPPING_ENABLED_PREFIX + packageName, enabled).apply()
    }

    fun loadStore(context: Context, packageName: String): GameMappingStore {
        if (packageName.isBlank()) {
            val def = NamedMappingProfile(name = "Profile 1")
            return GameMappingStore("global", def.id, listOf(def))
        }
        synchronized(storeLock) {
            return loadStoreLocked(context, packageName)
        }
    }

    private fun loadStoreLocked(context: Context, packageName: String): GameMappingStore {
        val file = profileFile(context, packageName)
        if (file.exists()) {
            try {
                return deserializeStore(file.readText(), packageName)
            } catch (e: Exception) {
                Log.e(TAG, "Failed parsing store JSON for $packageName: ${e.message}")
            }
        }
        val defaultProfile = NamedMappingProfile(name = "Profile 1")
        return GameMappingStore(
            packageName = packageName,
            activeProfileId = defaultProfile.id,
            profiles = listOf(defaultProfile)
        )
    }

    fun saveStore(context: Context, store: GameMappingStore): Boolean {
        if (store.packageName.isBlank()) return false
        synchronized(storeLock) {
            return saveStoreLocked(context, store)
        }
    }

    private fun saveStoreLocked(context: Context, store: GameMappingStore): Boolean {
        val target = profileFile(context, store.packageName)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        return try {
            tmp.writeText(serializeStore(store))
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText())
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            tmp.delete()
            Log.e(TAG, "Failed saving store JSON for ${store.packageName}: ${e.message}")
            false
        }
    }

    internal fun updateProfileNodesInStore(
        current: GameMappingStore,
        profileId: String,
        nodes: List<MappingNodeConfig>,
        baseW: Int,
        baseH: Int,
        activateProfile: Boolean = false
    ): GameMappingStore {
        val targetId = if (profileId.isNotBlank() && current.profiles.any { it.id == profileId }) {
            profileId
        } else {
            current.activeProfileId
        }
        val updatedProfiles = current.profiles.map { prof ->
            if (prof.id == targetId) {
                prof.copy(nodes = nodes, baseWidthPx = baseW, baseHeightPx = baseH)
            } else {
                prof
            }
        }
        val nextActive = if (activateProfile) targetId else current.activeProfileId
        return current.copy(activeProfileId = nextActive, profiles = updatedProfiles)
    }

    fun saveNodesToProfile(
        context: Context,
        packageName: String,
        profileId: String,
        nodes: List<MappingNodeConfig>,
        baseW: Int,
        baseH: Int,
        activateProfile: Boolean = false
    ): GameMappingStore {
        synchronized(storeLock) {
            val current = loadStoreLocked(context, packageName)
            val updated = updateProfileNodesInStore(
                current = current,
                profileId = profileId,
                nodes = nodes,
                baseW = baseW,
                baseH = baseH,
                activateProfile = activateProfile
            )
            saveStoreLocked(context, updated)
            return updated
        }
    }

    fun saveNodesToActiveProfile(
        context: Context,
        packageName: String,
        nodes: List<MappingNodeConfig>,
        baseW: Int,
        baseH: Int
    ): GameMappingStore {
        synchronized(storeLock) {
            val current = loadStoreLocked(context, packageName)
            val updated = updateProfileNodesInStore(
                current = current,
                profileId = current.activeProfileId,
                nodes = nodes,
                baseW = baseW,
                baseH = baseH,
                activateProfile = false
            )
            saveStoreLocked(context, updated)
            return updated
        }
    }

    fun createProfile(
        context: Context,
        packageName: String,
        name: String,
        initialNodes: List<MappingNodeConfig> = emptyList()
    ): GameMappingStore {
        synchronized(storeLock) {
            val current = loadStoreLocked(context, packageName)
            val cleanName = name.trim().ifEmpty { "Profile ${current.profiles.size + 1}" }
            val newProf = NamedMappingProfile(
                id = UUID.randomUUID().toString().take(8),
                name = cleanName,
                nodes = initialNodes
            )
            val updated = current.copy(
                activeProfileId = newProf.id,
                profiles = current.profiles + newProf
            )
            saveStoreLocked(context, updated)
            return updated
        }
    }

    fun renameProfile(
        context: Context,
        packageName: String,
        profileId: String,
        newName: String
    ): GameMappingStore {
        synchronized(storeLock) {
            val current = loadStoreLocked(context, packageName)
            val cleanName = newName.trim()
            if (cleanName.isEmpty()) return current
            val updated = current.copy(
                profiles = current.profiles.map {
                    if (it.id == profileId) it.copy(name = cleanName) else it
                }
            )
            saveStoreLocked(context, updated)
            return updated
        }
    }

    fun selectActiveProfile(
        context: Context,
        packageName: String,
        profileId: String
    ): GameMappingStore {
        synchronized(storeLock) {
            val current = loadStoreLocked(context, packageName)
            if (current.profiles.none { it.id == profileId }) return current
            val updated = current.copy(activeProfileId = profileId)
            saveStoreLocked(context, updated)
            return updated
        }
    }

    fun deleteProfile(
        context: Context,
        packageName: String,
        profileId: String
    ): GameMappingStore {
        synchronized(storeLock) {
            val current = loadStoreLocked(context, packageName)
            if (current.profiles.size <= 1) return current
            val remaining = current.profiles.filterNot { it.id == profileId }
            if (remaining.isEmpty()) return current
            val nextActive = if (current.activeProfileId == profileId) remaining.first().id else current.activeProfileId
            val updated = current.copy(activeProfileId = nextActive, profiles = remaining)
            saveStoreLocked(context, updated)
            return updated
        }
    }

    fun serializeStore(store: GameMappingStore): String {
        val root = JSONObject().apply {
            put("packageName", store.packageName)
            put("version", 2)
            put("activeProfileId", store.activeProfileId)
            val profilesArr = JSONArray()
            for (prof in store.profiles) {
                profilesArr.put(
                    JSONObject().apply {
                        put("id", prof.id)
                        put("name", prof.name)
                        put("baseWidthPx", prof.baseWidthPx)
                        put("baseHeightPx", prof.baseHeightPx)
                        put("nodes", serializeNodes(prof.nodes))
                    }
                )
            }
            put("profiles", profilesArr)
        }
        return root.toString(2)
    }

    private fun serializeNodes(nodes: List<MappingNodeConfig>): JSONArray {
        val arr = JSONArray()
        for (node in nodes) {
            val obj = JSONObject().apply {
                put("id", node.id)
                put("label", node.label)
                put("mode", node.mode.name)
                put("triggerX", sanitizeFinite(node.triggerX, 0.2f, 0f, 1f).toDouble())
                put("triggerY", sanitizeFinite(node.triggerY, 0.35f, 0f, 1f).toDouble())
                put(
                    "triggerSizeDp",
                    sanitizeFinite(
                        node.triggerSizeDp,
                        52f,
                        MappingNodeConfig.MIN_TRIGGER_SIZE_DP,
                        MappingNodeConfig.MAX_TRIGGER_SIZE_DP
                    ).toDouble()
                )
                put("triggerOpacity", sanitizeFinite(node.triggerOpacity, 0.58f, 0.15f, 1f).toDouble())
                put("rapidFireIntervalMs", node.rapidFireIntervalMs)
                put("swipeDurationMs", node.swipeDurationMs)
                put("macroScript", node.macroScript)

                val targetsArr = JSONArray()
                for (t in node.targets) {
                    targetsArr.put(
                        JSONObject().apply {
                            put("id", t.id)
                            put("x", sanitizeFinite(t.x, 0.5f, 0f, 1f).toDouble())
                            put("y", sanitizeFinite(t.y, 0.5f, 0f, 1f).toDouble())
                        }
                    )
                }
                put("targets", targetsArr)
            }
            arr.put(obj)
        }
        return arr
    }

    fun deserializeStore(jsonText: String, fallbackPackage: String): GameMappingStore {
        val root = JSONObject(jsonText)
        val pkg = root.optString("packageName", fallbackPackage).ifBlank { fallbackPackage }

        val profilesArr = root.optJSONArray("profiles")
        if (profilesArr == null) {
            val legacyNodes = deserializeNodes(root.optJSONArray("nodes") ?: JSONArray())
            val migrated = NamedMappingProfile(name = "Profile 1", nodes = legacyNodes)
            return GameMappingStore(packageName = pkg, activeProfileId = migrated.id, profiles = listOf(migrated))
        }

        val list = mutableListOf<NamedMappingProfile>()
        for (i in 0 until profilesArr.length()) {
            val pObj = profilesArr.optJSONObject(i) ?: continue
            val prof = NamedMappingProfile(
                id = pObj.optString("id", "").ifBlank { UUID.randomUUID().toString().take(8) },
                name = pObj.optString("name", "Profile ${i + 1}").ifBlank { "Profile ${i + 1}" },
                baseWidthPx = pObj.optInt("baseWidthPx", 2400).coerceAtLeast(100),
                baseHeightPx = pObj.optInt("baseHeightPx", 1080).coerceAtLeast(100),
                nodes = deserializeNodes(pObj.optJSONArray("nodes") ?: JSONArray())
            )
            list.add(prof)
        }

        if (list.isEmpty()) {
            val def = NamedMappingProfile(name = "Profile 1")
            return GameMappingStore(packageName = pkg, activeProfileId = def.id, profiles = listOf(def))
        }

        val activeId = root.optString("activeProfileId", list.first().id)
        val validActive = if (list.any { it.id == activeId }) activeId else list.first().id
        return GameMappingStore(packageName = pkg, activeProfileId = validActive, profiles = list)
    }

    private fun deserializeNodes(nodesArr: JSONArray): List<MappingNodeConfig> {
        val parsedNodes = mutableListOf<MappingNodeConfig>()
        for (i in 0 until nodesArr.length()) {
            val nObj = nodesArr.optJSONObject(i) ?: continue
            val modeName = nObj.optString("mode", ActionMode.TOUCH_REMAP.name)
            val mode = ActionMode.entries.firstOrNull { it.name == modeName } ?: ActionMode.TOUCH_REMAP

            val targetsArr = nObj.optJSONArray("targets") ?: JSONArray()
            val targets = mutableListOf<TargetPoint>()
            for (ti in 0 until targetsArr.length()) {
                val tObj = targetsArr.optJSONObject(ti) ?: continue
                targets.add(
                    TargetPoint(
                        id = tObj.optString("id", "").ifBlank { "t$ti" },
                        x = optFiniteFloat(tObj, "x", 0.5f, 0f, 1f),
                        y = optFiniteFloat(tObj, "y", 0.5f, 0f, 1f)
                    )
                )
            }

            parsedNodes.add(
                MappingNodeConfig(
                    id = nObj.optString("id", "").ifBlank { "n$i" },
                    label = nObj.optString("label", "K${i + 1}"),
                    mode = mode,
                    triggerX = optFiniteFloat(nObj, "triggerX", 0.2f, 0f, 1f),
                    triggerY = optFiniteFloat(nObj, "triggerY", 0.35f, 0f, 1f),
                    triggerSizeDp = optFiniteFloat(
                        nObj,
                        "triggerSizeDp",
                        52f,
                        MappingNodeConfig.MIN_TRIGGER_SIZE_DP,
                        MappingNodeConfig.MAX_TRIGGER_SIZE_DP
                    ),
                    triggerOpacity = optFiniteFloat(nObj, "triggerOpacity", 0.58f, 0.15f, 1f),
                    targets = targets,
                    rapidFireIntervalMs = nObj.optLong("rapidFireIntervalMs", 80L).coerceIn(25L, 2000L),
                    swipeDurationMs = nObj.optLong("swipeDurationMs", 180L).coerceIn(40L, 2500L),
                    macroScript = nObj.optString("macroScript", MappingNodeConfig.DEFAULT_MACRO_SCRIPT)
                )
            )
        }
        return parsedNodes
    }
}
