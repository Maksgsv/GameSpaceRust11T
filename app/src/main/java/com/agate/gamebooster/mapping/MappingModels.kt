package com.agate.gamebooster.mapping

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class ActionMode(
    val shortLabel: String,
    val displayName: String,
    val badgeCode: String
) {
    TOUCH_REMAP("Tap", "Touch Remap", "TAP"),
    MULTIPLY("Rapid", "Multiply (Rapid Fire)", "RPD"),
    SWIPE("Swipe", "Swipe Gesture", "SWP"),
    ORDER("Order", "Order Sequence", "ORD"),
    MULTI_TOUCH_MACRO("Macro", "Macro Script", "MCR");

    companion object {
        fun fromNameOrDefault(raw: String?): ActionMode =
            entries.firstOrNull { it.name == raw?.trim() } ?: TOUCH_REMAP
    }
}

data class TargetPoint(
    val id: String = UUID.randomUUID().toString().take(8),
    val x: Float,
    val y: Float
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("x", if (x.isFinite()) x.toDouble() else 0.5)
        put("y", if (y.isFinite()) y.toDouble() else 0.5)
    }

    companion object {
        fun fromJson(obj: JSONObject): TargetPoint = TargetPoint(
            id = obj.optString("id", UUID.randomUUID().toString().take(8)),
            x = obj.optDouble("x", 0.5).toFloat(),
            y = obj.optDouble("y", 0.5).toFloat()
        )
    }
}

data class MappingNodeConfig(
    val id: String = UUID.randomUUID().toString().take(8),
    val label: String = "K1",
    val mode: ActionMode = ActionMode.TOUCH_REMAP,
    val triggerX: Float = 0.22f,
    val triggerY: Float = 0.35f,
    val triggerSizeDp: Float = DEFAULT_TRIGGER_SIZE_DP,
    val triggerOpacity: Float = DEFAULT_TRIGGER_OPACITY,
    val targets: List<TargetPoint> = emptyList(),
    val rapidFireIntervalMs: Long = 80L,
    val swipeDurationMs: Long = 180L,
    val macroScript: String = DEFAULT_MACRO_SCRIPT
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("mode", mode.name)
        put("triggerX", if (triggerX.isFinite()) triggerX.toDouble() else 0.22)
        put("triggerY", if (triggerY.isFinite()) triggerY.toDouble() else 0.35)
        put("triggerSizeDp", clampTriggerSizeDp(triggerSizeDp).toDouble())
        put("triggerOpacity", clampTriggerOpacity(triggerOpacity).toDouble())
        put("rapidFireIntervalMs", rapidFireIntervalMs)
        put("swipeDurationMs", swipeDurationMs)
        put("macroScript", macroScript)
        put("targets", JSONArray().apply { targets.forEach { put(it.toJson()) } })
    }

    companion object {
        const val MIN_TRIGGER_SIZE_DP = 28f
        const val MAX_TRIGGER_SIZE_DP = 180f
        const val DEFAULT_TRIGGER_SIZE_DP = 52f
        const val MIN_TRIGGER_OPACITY = 0.18f
        const val MAX_TRIGGER_OPACITY = 1.0f
        const val DEFAULT_TRIGGER_OPACITY = 0.58f
        const val MIN_RAPID_FIRE_INTERVAL_MS = 25L
        const val MAX_RAPID_FIRE_INTERVAL_MS = 2000L
        const val MIN_SWIPE_DURATION_MS = 40L
        const val MAX_SWIPE_DURATION_MS = 2500L
        const val DEFAULT_MACRO_SCRIPT = "# Comments\n# One command per line\n"

        fun clampTriggerSizeDp(sizeDp: Float): Float =
            (if (sizeDp.isFinite()) sizeDp else DEFAULT_TRIGGER_SIZE_DP)
                .coerceIn(MIN_TRIGGER_SIZE_DP, MAX_TRIGGER_SIZE_DP)

        fun clampTriggerOpacity(opacity: Float): Float =
            (if (opacity.isFinite()) opacity else DEFAULT_TRIGGER_OPACITY)
                .coerceIn(MIN_TRIGGER_OPACITY, MAX_TRIGGER_OPACITY)

        fun fromJson(obj: JSONObject): MappingNodeConfig {
            val tArr = obj.optJSONArray("targets")
            val targets = buildList {
                if (tArr != null) {
                    for (i in 0 until tArr.length()) {
                        tArr.optJSONObject(i)?.let { add(TargetPoint.fromJson(it)) }
                    }
                }
            }
            return MappingNodeConfig(
                id = obj.optString("id", UUID.randomUUID().toString().take(8)),
                label = obj.optString("label", "K1"),
                mode = ActionMode.fromNameOrDefault(obj.optString("mode", "TOUCH_REMAP")),
                triggerX = obj.optDouble("triggerX", 0.22).toFloat(),
                triggerY = obj.optDouble("triggerY", 0.35).toFloat(),
                triggerSizeDp = clampTriggerSizeDp(
                    obj.optDouble("triggerSizeDp", DEFAULT_TRIGGER_SIZE_DP.toDouble()).toFloat()
                ),
                triggerOpacity = clampTriggerOpacity(
                    obj.optDouble("triggerOpacity", DEFAULT_TRIGGER_OPACITY.toDouble()).toFloat()
                ),
                targets = targets,
                rapidFireIntervalMs = obj.optLong("rapidFireIntervalMs", 80L),
                swipeDurationMs = obj.optLong("swipeDurationMs", 180L),
                macroScript = obj.optString("macroScript", DEFAULT_MACRO_SCRIPT)
            )
        }
    }
}

data class NamedMappingProfile(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String = "Profile 1",
    val baseWidthPx: Int = 2400,
    val baseHeightPx: Int = 1080,
    val nodes: List<MappingNodeConfig> = emptyList()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("baseWidthPx", baseWidthPx)
        put("baseHeightPx", baseHeightPx)
        put("nodes", JSONArray().apply { nodes.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(obj: JSONObject): NamedMappingProfile {
            val nArr = obj.optJSONArray("nodes")
            val nodes = buildList {
                if (nArr != null) {
                    for (i in 0 until nArr.length()) {
                        nArr.optJSONObject(i)?.let { add(MappingNodeConfig.fromJson(it)) }
                    }
                }
            }
            return NamedMappingProfile(
                id = obj.optString("id", UUID.randomUUID().toString().take(8)),
                name = obj.optString("name", "Profile 1"),
                baseWidthPx = obj.optInt("baseWidthPx", 2400),
                baseHeightPx = obj.optInt("baseHeightPx", 1080),
                nodes = nodes
            )
        }
    }
}

data class GameMappingStore(
    val packageName: String,
    val activeProfileId: String,
    val profiles: List<NamedMappingProfile>
) {
    fun activeProfile(): NamedMappingProfile =
        profiles.firstOrNull { it.id == activeProfileId }
            ?: profiles.firstOrNull()
            ?: NamedMappingProfile(name = "Profile 1")

    fun toJson(): JSONObject = JSONObject().apply {
        put("packageName", packageName)
        put("activeProfileId", activeProfileId)
        put("profiles", JSONArray().apply { profiles.forEach { put(it.toJson()) } })
    }

    companion object {
        fun defaultFor(pkg: String): GameMappingStore {
            val p = NamedMappingProfile()
            return GameMappingStore(pkg.ifBlank { "global" }, p.id, listOf(p))
        }

        fun fromJson(obj: JSONObject?, fallbackPkg: String = "global"): GameMappingStore {
            if (obj == null) return defaultFor(fallbackPkg)
            val pArr = obj.optJSONArray("profiles")
            val profiles = buildList {
                if (pArr != null) {
                    for (i in 0 until pArr.length()) {
                        pArr.optJSONObject(i)?.let { add(NamedMappingProfile.fromJson(it)) }
                    }
                }
            }
            if (profiles.isEmpty()) return defaultFor(fallbackPkg)
            val active = obj.optString("activeProfileId", profiles.first().id)
            return GameMappingStore(
                packageName = obj.optString("packageName", fallbackPkg).ifBlank { fallbackPkg },
                activeProfileId = if (profiles.any { it.id == active }) active else profiles.first().id,
                profiles = profiles
            )
        }
    }
}
