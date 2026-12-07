package com.agate.gamebooster.mapping

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

object JsonProfileManager {

    private const val TAG = "JsonProfileManager"
    private const val MAPPINGS_DIR = "touch_mappings"
    private const val KEY_MAPPING_ENABLED_PREFIX = "mapping_enabled_"
    private const val PREF_NAME = "agate_booster_prefs"

    const val DEFAULT_BASE_WIDTH_PX = 2400
    const val DEFAULT_BASE_HEIGHT_PX = 1080
    const val MIN_BASE_DIM_PX = 100
    const val MAX_BASE_DIM_PX = 16_384
    const val MAX_STORE_BYTES = 2 * 1024 * 1024
    const val MAX_PROFILES_PER_GAME = 24
    const val MAX_NODES_PER_PROFILE = 48
    const val MAX_TARGETS_PER_NODE = 16
    const val MAX_ID_LENGTH = 64
    const val MAX_NAME_LENGTH = 64
    const val MAX_LABEL_LENGTH = 24
    const val MAX_MACRO_SCRIPT_CHARS = 65_536
    internal const val MAX_FILENAME_STEM_LENGTH = 180

    private val storeLock = Any()
    private val UNSAFE_FILENAME_REGEX = Regex("[^A-Za-z0-9._-]")

    private fun generateShortId(): String = UUID.randomUUID().toString().take(8)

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
        if (!obj.has(key) || obj.isNull(key)) return fallback
        val raw = obj.optDouble(key, fallback.toDouble()).toFloat()
        return sanitizeFinite(raw, fallback, min, max)
    }

    private fun optStringOrFallback(obj: JSONObject, key: String, fallback: String): String {
        if (!obj.has(key) || obj.isNull(key)) return fallback
        val value = obj.opt(key) ?: return fallback
        return if (value === JSONObject.NULL) fallback else value.toString()
    }

    private fun optBoundedInt(obj: JSONObject, key: String, fallback: Int, min: Int, max: Int): Int {
        if (!obj.has(key) || obj.isNull(key)) return fallback
        return obj.optInt(key, fallback).coerceIn(min, max)
    }

    private fun optBoundedLong(obj: JSONObject, key: String, fallback: Long, min: Long, max: Long): Long {
        if (!obj.has(key) || obj.isNull(key)) return fallback
        return obj.optLong(key, fallback).coerceIn(min, max)
    }

    private fun shortSha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(12)
        for (i in 0 until 6) {
            val b = digest[i].toInt() and 0xFF
            sb.append("0123456789abcdef"[b ushr 4])
            sb.append("0123456789abcdef"[b and 0x0F])
        }
        return sb.toString()
    }

    private fun uniqueId(candidate: String, seen: MutableSet<String>, fallback: String): String {
        val base = candidate.trim().take(MAX_ID_LENGTH).ifBlank { fallback.take(MAX_ID_LENGTH) }
        if (seen.add(base)) return base
        var suffix = 2
        while (true) {
            val suffixStr = "_$suffix"
            val trimmedBase = base.take((MAX_ID_LENGTH - suffixStr.length).coerceAtLeast(1))
            val next = "$trimmedBase$suffixStr"
            if (seen.add(next)) return next
            suffix++
        }
    }

    private fun createDefaultStore(packageName: String): GameMappingStore {
        val def = NamedMappingProfile(
            name = "Profile 1",
            baseWidthPx = DEFAULT_BASE_WIDTH_PX,
            baseHeightPx = DEFAULT_BASE_HEIGHT_PX
        )
        return GameMappingStore(
            packageName = packageName.trim().ifBlank { "global" },
            activeProfileId = def.id,
            profiles = listOf(def)
        )
    }

    private fun mappingsDir(context: Context): File =
        File(context.applicationContext.filesDir, MAPPINGS_DIR)

    internal fun sanitizePackageFilename(packageName: String): String {
        var safePkg = packageName.replace(UNSAFE_FILENAME_REGEX, "_")
        while (safePkg.contains("..")) {
            safePkg = safePkg.replace("..", "_")
        }
        safePkg = safePkg.trimStart('.')
        if (safePkg.isBlank()) {
            return "global"
        }
        if (safePkg.length > MAX_FILENAME_STEM_LENGTH) {
            val hash = shortSha256Hex(packageName)
            val prefixLen = (MAX_FILENAME_STEM_LENGTH - hash.length - 1).coerceAtLeast(1)
            safePkg = "${safePkg.take(prefixLen)}_$hash"
        }
        return safePkg
    }

    internal fun profileFileInDir(dir: File, packageName: String, createDir: Boolean = false): File {
        if (createDir && !dir.exists()) {
            dir.mkdirs()
        }
        val safePkg = sanitizePackageFilename(packageName)
        val candidate = File(dir, "$safePkg.json")
        val canonicalDir = dir.canonicalFile
        val canonicalCandidate = candidate.canonicalFile
        if (canonicalCandidate.parentFile != canonicalDir) {
            throw SecurityException("Resolved profile path escaped mappings directory")
        }
        return candidate
    }

    private fun readBoundedUtf8(file: File, maxBytes: Int = MAX_STORE_BYTES): String {
        if (file.length() > maxBytes.toLong()) {
            throw IOException("Profile file exceeds maximum size of $maxBytes bytes")
        }
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        FileInputStream(file).use { fis ->
            var total = 0
            while (true) {
                val read = fis.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) {
                    throw IOException("Profile file exceeds maximum size of $maxBytes bytes")
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun backupCorruptFile(file: File): File? {
        if (!file.exists()) return null
        val parent = file.parentFile ?: return null
        val ts = System.currentTimeMillis()
        var backup = File(parent, "${file.name}.corrupt.$ts")
        var attempt = 1
        while (backup.exists() && attempt <= 100) {
            backup = File(parent, "${file.name}.corrupt.${ts}_$attempt")
            attempt++
        }
        return try {
            try {
                Files.move(
                    file.toPath(),
                    backup.toPath(),
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                if (!file.renameTo(backup)) return null
            }
            Log.w(TAG, "Backed up corrupt profile file to ${backup.name}")
            backup
        } catch (e: Exception) {
            Log.w(TAG, "Failed backing up corrupt profile file ${file.name}: ${e.message}")
            null
        }
    }

    internal fun hasSavedStoreInDir(dir: File, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return try {
            profileFileInDir(dir, packageName, createDir = false).exists()
        } catch (e: Exception) {
            Log.w(TAG, "hasSavedStore check failed: ${e.message}")
            false
        }
    }

    fun hasSavedStore(context: Context, packageName: String): Boolean {
        return hasSavedStoreInDir(mappingsDir(context), packageName)
    }

    fun isMappingEnabledForGame(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_MAPPING_ENABLED_PREFIX + packageName, false)
    }

    fun setMappingEnabledForGame(context: Context, packageName: String, enabled: Boolean) {
        if (packageName.isBlank()) return
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_MAPPING_ENABLED_PREFIX + packageName, enabled).apply()
    }

    fun loadStore(context: Context, packageName: String): GameMappingStore {
        return loadStoreFromDir(mappingsDir(context), packageName)
    }

    internal fun loadStoreFromDir(dir: File, packageName: String): GameMappingStore {
        if (packageName.isBlank()) {
            return createDefaultStore("global")
        }
        synchronized(storeLock) {
            return loadStoreLocked(dir, packageName)
        }
    }

    private fun loadStoreLocked(dir: File, packageName: String): GameMappingStore {
        val file = try {
            profileFileInDir(dir, packageName, createDir = false)
        } catch (e: Exception) {
            Log.e(TAG, "Unsafe profile path for $packageName: ${e.message}")
            return createDefaultStore(packageName)
        }
        if (file.exists()) {
            try {
                val jsonText = readBoundedUtf8(file, MAX_STORE_BYTES)
                return deserializeStore(jsonText, packageName)
            } catch (e: Exception) {
                Log.e(TAG, "Failed parsing store JSON for $packageName: ${e.message}")
                backupCorruptFile(file)
            }
        }
        return createDefaultStore(packageName)
    }

    fun saveStore(context: Context, store: GameMappingStore): Boolean {
        return saveStoreToDir(mappingsDir(context), store)
    }

    internal fun saveStoreToDir(dir: File, store: GameMappingStore): Boolean {
        if (store.packageName.isBlank()) return false
        synchronized(storeLock) {
            return saveStoreLocked(dir, store)
        }
    }

    private fun saveStoreLocked(dir: File, store: GameMappingStore): Boolean {
        if (store.packageName.isBlank()) return false
        val target = try {
            profileFileInDir(dir, store.packageName, createDir = true)
        } catch (e: Exception) {
            Log.e(TAG, "Unsafe save path for ${store.packageName}: ${e.message}")
            return false
        }
        val parent = target.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) {
            Log.e(TAG, "Failed creating mappings directory ${parent.path}")
            return false
        }
        val tmp = File(parent, "${target.name}.tmp")
        return try {
            val payload = serializeStore(store).toByteArray(Charsets.UTF_8)
            FileOutputStream(tmp).use { fos ->
                fos.write(payload)
                fos.flush()
                fos.fd.sync()
            }
            val moved = try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
                true
            } catch (_: AtomicMoveNotSupportedException) {
                tmp.renameTo(target)
            }
            if (!moved) {
                tmp.delete()
                Log.e(TAG, "Atomic rename failed saving store JSON for ${store.packageName}")
            }
            moved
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
        val safeW = baseW.coerceIn(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX)
        val safeH = baseH.coerceIn(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX)
        val boundedNodes = if (nodes.size > MAX_NODES_PER_PROFILE) {
            nodes.take(MAX_NODES_PER_PROFILE)
        } else {
            nodes
        }

        if (current.profiles.isEmpty()) {
            val createdId = profileId.trim().take(MAX_ID_LENGTH).ifBlank { generateShortId() }
            val created = NamedMappingProfile(
                id = createdId,
                name = "Profile 1",
                baseWidthPx = safeW,
                baseHeightPx = safeH,
                nodes = boundedNodes
            )
            return current.copy(activeProfileId = created.id, profiles = listOf(created))
        }

        val hasRequested = profileId.isNotBlank() && current.profiles.any { it.id == profileId }
        val hasCurrentActive = current.activeProfileId.isNotBlank() &&
            current.profiles.any { it.id == current.activeProfileId }
        val targetId = when {
            hasRequested -> profileId
            hasCurrentActive -> current.activeProfileId
            else -> current.profiles.first().id
        }
        val updatedProfiles = current.profiles.map { prof ->
            if (prof.id == targetId) {
                prof.copy(nodes = boundedNodes, baseWidthPx = safeW, baseHeightPx = safeH)
            } else {
                prof
            }
        }
        val nextActive = if (activateProfile || !hasCurrentActive) targetId else current.activeProfileId
        return current.copy(activeProfileId = nextActive, profiles = updatedProfiles)
    }

    fun saveNodesToProfile(
        context: Context,
        packageName: String,
        profileId: String,
        nodes: List<MappingNodeConfig>,
        baseWidthPx: Int,
        baseHeightPx: Int
    ): Boolean {
        return saveNodesToProfileStatusInDir(
            dir = mappingsDir(context),
            packageName = packageName,
            profileId = profileId,
            nodes = nodes,
            baseWidthPx = baseWidthPx,
            baseHeightPx = baseHeightPx
        )
    }

    internal fun saveNodesToProfileStatusInDir(
        dir: File,
        packageName: String,
        profileId: String,
        nodes: List<MappingNodeConfig>,
        baseWidthPx: Int,
        baseHeightPx: Int
    ): Boolean {
        if (packageName.isBlank()) return false
        synchronized(storeLock) {
            val current = loadStoreLocked(dir, packageName)
            val updated = updateProfileNodesInStore(
                current = current,
                profileId = profileId,
                nodes = nodes,
                baseW = baseWidthPx,
                baseH = baseHeightPx,
                activateProfile = false
            )
            return saveStoreLocked(dir, updated)
        }
    }

    fun saveNodesToProfile(
        context: Context,
        packageName: String,
        profileId: String,
        nodes: List<MappingNodeConfig>,
        baseW: Int,
        baseH: Int,
        activateProfile: Boolean
    ): GameMappingStore {
        return saveNodesToProfileInDir(
            dir = mappingsDir(context),
            packageName = packageName,
            profileId = profileId,
            nodes = nodes,
            baseW = baseW,
            baseH = baseH,
            activateProfile = activateProfile
        )
    }

    internal fun saveNodesToProfileInDir(
        dir: File,
        packageName: String,
        profileId: String,
        nodes: List<MappingNodeConfig>,
        baseW: Int,
        baseH: Int,
        activateProfile: Boolean
    ): GameMappingStore {
        if (packageName.isBlank()) return createDefaultStore("global")
        synchronized(storeLock) {
            val current = loadStoreLocked(dir, packageName)
            val updated = updateProfileNodesInStore(
                current = current,
                profileId = profileId,
                nodes = nodes,
                baseW = baseW,
                baseH = baseH,
                activateProfile = activateProfile
            )
            return if (saveStoreLocked(dir, updated)) updated else current
        }
    }

    fun saveNodesToActiveProfile(
        context: Context,
        packageName: String,
        nodes: List<MappingNodeConfig>,
        baseW: Int,
        baseH: Int
    ): GameMappingStore {
        return saveNodesToActiveProfileInDir(mappingsDir(context), packageName, nodes, baseW, baseH)
    }

    internal fun saveNodesToActiveProfileInDir(
        dir: File,
        packageName: String,
        nodes: List<MappingNodeConfig>,
        baseW: Int,
        baseH: Int
    ): GameMappingStore {
        if (packageName.isBlank()) return createDefaultStore("global")
        synchronized(storeLock) {
            val current = loadStoreLocked(dir, packageName)
            val updated = updateProfileNodesInStore(
                current = current,
                profileId = current.activeProfileId,
                nodes = nodes,
                baseW = baseW,
                baseH = baseH,
                activateProfile = false
            )
            return if (saveStoreLocked(dir, updated)) updated else current
        }
    }

    fun createProfile(
        context: Context,
        packageName: String,
        name: String,
        baseWidthPx: Int = DEFAULT_BASE_WIDTH_PX,
        baseHeightPx: Int = DEFAULT_BASE_HEIGHT_PX
    ): GameMappingStore {
        return createProfileInDir(
            dir = mappingsDir(context),
            packageName = packageName,
            name = name,
            baseWidthPx = baseWidthPx,
            baseHeightPx = baseHeightPx,
            initialNodes = emptyList()
        )
    }

    fun createProfile(
        context: Context,
        packageName: String,
        name: String,
        initialNodes: List<MappingNodeConfig>
    ): GameMappingStore {
        return createProfileInDir(
            dir = mappingsDir(context),
            packageName = packageName,
            name = name,
            baseWidthPx = DEFAULT_BASE_WIDTH_PX,
            baseHeightPx = DEFAULT_BASE_HEIGHT_PX,
            initialNodes = initialNodes
        )
    }

    internal fun createProfileInDir(
        dir: File,
        packageName: String,
        name: String,
        baseWidthPx: Int = DEFAULT_BASE_WIDTH_PX,
        baseHeightPx: Int = DEFAULT_BASE_HEIGHT_PX,
        initialNodes: List<MappingNodeConfig> = emptyList()
    ): GameMappingStore {
        if (packageName.isBlank()) return createDefaultStore("global")
        synchronized(storeLock) {
            val current = loadStoreLocked(dir, packageName)
            if (current.profiles.size >= MAX_PROFILES_PER_GAME) {
                Log.w(TAG, "Profile cap ($MAX_PROFILES_PER_GAME) reached for $packageName")
                return current
            }
            val cleanName = name.trim().take(MAX_NAME_LENGTH)
                .ifEmpty { "Profile ${current.profiles.size + 1}" }
            val existingIds = current.profiles.mapTo(HashSet()) { it.id }
            val newId = uniqueId(generateShortId(), existingIds, "p${current.profiles.size + 1}")
            val newProf = NamedMappingProfile(
                id = newId,
                name = cleanName,
                baseWidthPx = baseWidthPx.coerceIn(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
                baseHeightPx = baseHeightPx.coerceIn(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
                nodes = initialNodes.take(MAX_NODES_PER_PROFILE)
            )
            val updated = current.copy(
                activeProfileId = newProf.id,
                profiles = current.profiles + newProf
            )
            return if (saveStoreLocked(dir, updated)) updated else current
        }
    }

    fun renameProfile(
        context: Context,
        packageName: String,
        profileId: String,
        newName: String
    ): GameMappingStore {
        return renameProfileInDir(mappingsDir(context), packageName, profileId, newName)
    }

    internal fun renameProfileInDir(
        dir: File,
        packageName: String,
        profileId: String,
        newName: String
    ): GameMappingStore {
        if (packageName.isBlank()) return createDefaultStore("global")
        synchronized(storeLock) {
            val current = loadStoreLocked(dir, packageName)
            val cleanName = newName.trim().take(MAX_NAME_LENGTH)
            if (cleanName.isEmpty() || current.profiles.none { it.id == profileId }) return current
            val updated = current.copy(
                profiles = current.profiles.map {
                    if (it.id == profileId) it.copy(name = cleanName) else it
                }
            )
            return if (saveStoreLocked(dir, updated)) updated else current
        }
    }

    fun selectActiveProfile(
        context: Context,
        packageName: String,
        profileId: String
    ): GameMappingStore {
        return selectActiveProfileInDir(mappingsDir(context), packageName, profileId)
    }

    internal fun selectActiveProfileInDir(
        dir: File,
        packageName: String,
        profileId: String
    ): GameMappingStore {
        if (packageName.isBlank()) return createDefaultStore("global")
        synchronized(storeLock) {
            val current = loadStoreLocked(dir, packageName)
            if (current.profiles.none { it.id == profileId }) return current
            val updated = current.copy(activeProfileId = profileId)
            return if (saveStoreLocked(dir, updated)) updated else current
        }
    }

    fun deleteProfile(
        context: Context,
        packageName: String,
        profileId: String
    ): GameMappingStore {
        return deleteProfileInDir(mappingsDir(context), packageName, profileId)
    }

    internal fun deleteProfileInDir(
        dir: File,
        packageName: String,
        profileId: String
    ): GameMappingStore {
        if (packageName.isBlank()) return createDefaultStore("global")
        synchronized(storeLock) {
            val current = loadStoreLocked(dir, packageName)
            if (current.profiles.size <= 1) return current
            val remaining = current.profiles.filterNot { it.id == profileId }
            if (remaining.isEmpty() || remaining.size == current.profiles.size) return current
            val nextActive = if (current.activeProfileId == profileId) {
                remaining.first().id
            } else {
                current.activeProfileId
            }
            val updated = current.copy(activeProfileId = nextActive, profiles = remaining)
            return if (saveStoreLocked(dir, updated)) updated else current
        }
    }

    fun serializeStore(store: GameMappingStore): String {
        val seenProfileIds = HashSet<String>()
        val root = JSONObject().apply {
            put("packageName", store.packageName)
            put("version", 2)
            put("activeProfileId", store.activeProfileId)
            val profilesArr = JSONArray()
            for ((idx, prof) in store.profiles.take(MAX_PROFILES_PER_GAME).withIndex()) {
                val safeProfId = uniqueId(prof.id, seenProfileIds, "p${idx + 1}")
                profilesArr.put(
                    JSONObject().apply {
                        put("id", safeProfId)
                        put("name", prof.name.trim().take(MAX_NAME_LENGTH).ifEmpty { "Profile ${idx + 1}" })
                        put("baseWidthPx", prof.baseWidthPx.coerceIn(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX))
                        put("baseHeightPx", prof.baseHeightPx.coerceIn(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX))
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
        val seenNodeIds = HashSet<String>()
        for ((idx, node) in nodes.take(MAX_NODES_PER_PROFILE).withIndex()) {
            val safeNodeId = uniqueId(node.id, seenNodeIds, "n$idx")
            val obj = JSONObject().apply {
                put("id", safeNodeId)
                put("label", node.label.take(MAX_LABEL_LENGTH))
                put("mode", node.mode.name)
                put("triggerX", sanitizeFinite(node.triggerX, 0.2f, 0f, 1f).toDouble())
                put("triggerY", sanitizeFinite(node.triggerY, 0.35f, 0f, 1f).toDouble())
                put(
                    "triggerSizeDp",
                    sanitizeFinite(
                        node.triggerSizeDp,
                        MappingNodeConfig.DEFAULT_TRIGGER_SIZE_DP,
                        MappingNodeConfig.MIN_TRIGGER_SIZE_DP,
                        MappingNodeConfig.MAX_TRIGGER_SIZE_DP
                    ).toDouble()
                )
                put(
                    "triggerOpacity",
                    sanitizeFinite(
                        node.triggerOpacity,
                        MappingNodeConfig.DEFAULT_TRIGGER_OPACITY,
                        MappingNodeConfig.MIN_TRIGGER_OPACITY,
                        MappingNodeConfig.MAX_TRIGGER_OPACITY
                    ).toDouble()
                )
                put(
                    "rapidFireIntervalMs",
                    node.rapidFireIntervalMs.coerceIn(
                        MappingNodeConfig.MIN_RAPID_FIRE_INTERVAL_MS,
                        MappingNodeConfig.MAX_RAPID_FIRE_INTERVAL_MS
                    )
                )
                put(
                    "swipeDurationMs",
                    node.swipeDurationMs.coerceIn(
                        MappingNodeConfig.MIN_SWIPE_DURATION_MS,
                        MappingNodeConfig.MAX_SWIPE_DURATION_MS
                    )
                )
                put("macroScript", node.macroScript.take(MAX_MACRO_SCRIPT_CHARS))

                val targetsArr = JSONArray()
                val seenTargetIds = HashSet<String>()
                for ((ti, t) in node.targets.take(MAX_TARGETS_PER_NODE).withIndex()) {
                    val safeTargetId = uniqueId(t.id, seenTargetIds, "t$ti")
                    targetsArr.put(
                        JSONObject().apply {
                            put("id", safeTargetId)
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
        val pkg = fallbackPackage.trim().ifBlank { "global" }

        val profilesArr = root.optJSONArray("profiles")
        if (profilesArr == null) {
            val legacyNodes = deserializeNodes(root.optJSONArray("nodes") ?: JSONArray())
            val legacyBaseW = optBoundedInt(root, "baseWidthPx", DEFAULT_BASE_WIDTH_PX, MIN_BASE_DIM_PX, MAX_BASE_DIM_PX)
            val legacyBaseH = optBoundedInt(root, "baseHeightPx", DEFAULT_BASE_HEIGHT_PX, MIN_BASE_DIM_PX, MAX_BASE_DIM_PX)
            val migrated = NamedMappingProfile(
                name = "Profile 1",
                baseWidthPx = legacyBaseW,
                baseHeightPx = legacyBaseH,
                nodes = legacyNodes
            )
            return GameMappingStore(packageName = pkg, activeProfileId = migrated.id, profiles = listOf(migrated))
        }

        val list = mutableListOf<NamedMappingProfile>()
        val seenProfileIds = HashSet<String>()
        val count = profilesArr.length().coerceAtMost(MAX_PROFILES_PER_GAME)
        for (i in 0 until count) {
            val pObj = profilesArr.optJSONObject(i) ?: continue
            val rawId = optStringOrFallback(pObj, "id", "")
            val dedupId = uniqueId(rawId, seenProfileIds, generateShortId())
            val rawName = optStringOrFallback(pObj, "name", "Profile ${i + 1}")
                .trim()
                .take(MAX_NAME_LENGTH)
                .ifBlank { "Profile ${i + 1}" }
            val prof = NamedMappingProfile(
                id = dedupId,
                name = rawName,
                baseWidthPx = optBoundedInt(pObj, "baseWidthPx", DEFAULT_BASE_WIDTH_PX, MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
                baseHeightPx = optBoundedInt(pObj, "baseHeightPx", DEFAULT_BASE_HEIGHT_PX, MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
                nodes = deserializeNodes(pObj.optJSONArray("nodes") ?: JSONArray())
            )
            list.add(prof)
        }

        if (list.isEmpty()) {
            return createDefaultStore(pkg)
        }

        val activeId = optStringOrFallback(root, "activeProfileId", list.first().id)
        val validActive = if (list.any { it.id == activeId }) activeId else list.first().id
        return GameMappingStore(packageName = pkg, activeProfileId = validActive, profiles = list)
    }

    private fun deserializeNodes(nodesArr: JSONArray): List<MappingNodeConfig> {
        val parsedNodes = mutableListOf<MappingNodeConfig>()
        val seenNodeIds = HashSet<String>()
        val nodeCount = nodesArr.length().coerceAtMost(MAX_NODES_PER_PROFILE)
        for (i in 0 until nodeCount) {
            val nObj = nodesArr.optJSONObject(i) ?: continue
            val modeName = optStringOrFallback(nObj, "mode", ActionMode.TOUCH_REMAP.name)
            val mode = ActionMode.entries.firstOrNull { it.name == modeName } ?: ActionMode.TOUCH_REMAP

            val targetsArr = nObj.optJSONArray("targets") ?: JSONArray()
            val targets = mutableListOf<TargetPoint>()
            val seenTargetIds = HashSet<String>()
            val targetCount = targetsArr.length().coerceAtMost(MAX_TARGETS_PER_NODE)
            for (ti in 0 until targetCount) {
                val tObj = targetsArr.optJSONObject(ti) ?: continue
                val rawTargetId = optStringOrFallback(tObj, "id", "")
                targets.add(
                    TargetPoint(
                        id = uniqueId(rawTargetId, seenTargetIds, "t$ti"),
                        x = optFiniteFloat(tObj, "x", 0.5f, 0f, 1f),
                        y = optFiniteFloat(tObj, "y", 0.5f, 0f, 1f)
                    )
                )
            }

            val rawNodeId = optStringOrFallback(nObj, "id", "")
            val rawLabel = optStringOrFallback(nObj, "label", "K${i + 1}")
                .take(MAX_LABEL_LENGTH)
                .ifBlank { "K${i + 1}" }
            parsedNodes.add(
                MappingNodeConfig(
                    id = uniqueId(rawNodeId, seenNodeIds, "n$i"),
                    label = rawLabel,
                    mode = mode,
                    triggerX = optFiniteFloat(nObj, "triggerX", 0.2f, 0f, 1f),
                    triggerY = optFiniteFloat(nObj, "triggerY", 0.35f, 0f, 1f),
                    triggerSizeDp = optFiniteFloat(
                        nObj,
                        "triggerSizeDp",
                        MappingNodeConfig.DEFAULT_TRIGGER_SIZE_DP,
                        MappingNodeConfig.MIN_TRIGGER_SIZE_DP,
                        MappingNodeConfig.MAX_TRIGGER_SIZE_DP
                    ),
                    triggerOpacity = optFiniteFloat(
                        nObj,
                        "triggerOpacity",
                        MappingNodeConfig.DEFAULT_TRIGGER_OPACITY,
                        MappingNodeConfig.MIN_TRIGGER_OPACITY,
                        MappingNodeConfig.MAX_TRIGGER_OPACITY
                    ),
                    targets = targets,
                    rapidFireIntervalMs = optBoundedLong(
                        nObj,
                        "rapidFireIntervalMs",
                        80L,
                        MappingNodeConfig.MIN_RAPID_FIRE_INTERVAL_MS,
                        MappingNodeConfig.MAX_RAPID_FIRE_INTERVAL_MS
                    ),
                    swipeDurationMs = optBoundedLong(
                        nObj,
                        "swipeDurationMs",
                        180L,
                        MappingNodeConfig.MIN_SWIPE_DURATION_MS,
                        MappingNodeConfig.MAX_SWIPE_DURATION_MS
                    ),
                    macroScript = optStringOrFallback(
                        nObj,
                        "macroScript",
                        MappingNodeConfig.DEFAULT_MACRO_SCRIPT
                    ).take(MAX_MACRO_SCRIPT_CHARS)
                )
            )
        }
        return parsedNodes
    }
}
