package com.agate.gamebooster.crosshair

import androidx.compose.runtime.Immutable
import org.json.JSONObject

/**
 * Reticle style options shared across Android overlay rendering, Compose preview,
 * and Rust persistence (`crates/gamespace-core/src/config.rs`).
 */
enum class CrosshairStyle(
    val id: String,
    val label: String
) {
    DOT("dot", "Dot"),
    PLUS("plus", "Plus"),
    CIRCLE_CROSS("circle_cross", "Circle"),
    T_CROSS("t_cross", "T-Cross");

    companion object {
        fun fromId(raw: String?): CrosshairStyle {
            val normalized = raw?.trim()?.lowercase() ?: return CIRCLE_CROSS
            return entries.firstOrNull { it.id == normalized } ?: CIRCLE_CROSS
        }
    }
}

/**
 * Immutable configuration for the in-game Crosshair Overlay.
 *
 * JSON contract (matches Rust `gamespace_core::config::CrosshairConfig`):
 * - `enabled`: Boolean (default `false`)
 * - `style`: String (`"dot"`, `"plus"`, `"circle_cross"`, `"t_cross"`, default `"circle_cross"`)
 * - `colorArgb`: Int (32-bit ARGB, default `0xFF00FF88`)
 * - `sizeDp`: Float (`8f..64f`, default `22f`)
 * - `thicknessDp`: Float (`1f..6f`, default `2f`)
 * - `opacity`: Float (`0.15f..1.0f`, default `0.90f`)
 * - `offsetXDp`: Float (`-48f..48f`, default `0f`)
 * - `offsetYDp`: Float (`-48f..48f`, default `0f`)
 */
@Immutable
data class CrosshairConfig(
    val enabled: Boolean = false,
    val style: CrosshairStyle = CrosshairStyle.CIRCLE_CROSS,
    val colorArgb: Int = DEFAULT_COLOR_ARGB,
    val sizeDp: Float = DEFAULT_SIZE_DP,
    val thicknessDp: Float = DEFAULT_THICKNESS_DP,
    val opacity: Float = DEFAULT_OPACITY,
    val offsetXDp: Float = DEFAULT_OFFSET_DP,
    val offsetYDp: Float = DEFAULT_OFFSET_DP
) {
    fun normalized(): CrosshairConfig = copy(
        sizeDp = sanitizeFloat(sizeDp, MIN_SIZE_DP, MAX_SIZE_DP, DEFAULT_SIZE_DP),
        thicknessDp = sanitizeFloat(thicknessDp, MIN_THICKNESS_DP, MAX_THICKNESS_DP, DEFAULT_THICKNESS_DP),
        opacity = sanitizeFloat(opacity, MIN_OPACITY, MAX_OPACITY, DEFAULT_OPACITY),
        offsetXDp = sanitizeFloat(offsetXDp, MIN_OFFSET_DP, MAX_OFFSET_DP, DEFAULT_OFFSET_DP),
        offsetYDp = sanitizeFloat(offsetYDp, MIN_OFFSET_DP, MAX_OFFSET_DP, DEFAULT_OFFSET_DP)
    )

    fun centered(): CrosshairConfig = normalized().copy(
        offsetXDp = DEFAULT_OFFSET_DP,
        offsetYDp = DEFAULT_OFFSET_DP
    )

    fun toJson(): JSONObject {
        val norm = normalized()
        return JSONObject().apply {
            put("enabled", norm.enabled)
            put("style", norm.style.id)
            put("colorArgb", norm.colorArgb)
            put("sizeDp", norm.sizeDp.toDouble())
            put("thicknessDp", norm.thicknessDp.toDouble())
            put("opacity", norm.opacity.toDouble())
            put("offsetXDp", norm.offsetXDp.toDouble())
            put("offsetYDp", norm.offsetYDp.toDouble())
        }
    }

    companion object {
        const val DEFAULT_COLOR_ARGB: Int = 0xFF00FF88.toInt()
        const val MIN_SIZE_DP: Float = 8f
        const val MAX_SIZE_DP: Float = 64f
        const val DEFAULT_SIZE_DP: Float = 22f
        const val MIN_THICKNESS_DP: Float = 1f
        const val MAX_THICKNESS_DP: Float = 6f
        const val DEFAULT_THICKNESS_DP: Float = 2f
        const val MIN_OPACITY: Float = 0.15f
        const val MAX_OPACITY: Float = 1.0f
        const val DEFAULT_OPACITY: Float = 0.90f
        const val MIN_OFFSET_DP: Float = -48f
        const val MAX_OFFSET_DP: Float = 48f
        const val DEFAULT_OFFSET_DP: Float = 0f

        /**
         * Six high-visibility tactical gaming reticle colors.
         */
        val COLOR_PRESETS: List<Pair<String, Int>> = listOf(
            "Green" to 0xFF00FF88.toInt(),
            "Cyan" to 0xFF00E5FF.toInt(),
            "Red" to 0xFFFF3B30.toInt(),
            "Yellow" to 0xFFFFD60A.toInt(),
            "White" to 0xFFFFFFFF.toInt(),
            "Magenta" to 0xFFFF2DF1.toInt()
        )

        fun defaultConfig(): CrosshairConfig = CrosshairConfig()

        fun fromJson(obj: JSONObject?): CrosshairConfig {
            if (obj == null) return defaultConfig()
            val rawStyle = if (obj.isNull("style")) null else obj.optString("style", CrosshairStyle.CIRCLE_CROSS.id)
            return CrosshairConfig(
                enabled = obj.optBoolean("enabled", false),
                style = CrosshairStyle.fromId(rawStyle),
                colorArgb = parseColorArgb(obj, "colorArgb", DEFAULT_COLOR_ARGB),
                sizeDp = parseFiniteFloat(obj, "sizeDp", DEFAULT_SIZE_DP),
                thicknessDp = parseFiniteFloat(obj, "thicknessDp", DEFAULT_THICKNESS_DP),
                opacity = parseFiniteFloat(obj, "opacity", DEFAULT_OPACITY),
                offsetXDp = parseFiniteFloat(obj, "offsetXDp", DEFAULT_OFFSET_DP),
                offsetYDp = parseFiniteFloat(obj, "offsetYDp", DEFAULT_OFFSET_DP)
            ).normalized()
        }

        fun fromJsonString(json: String?): CrosshairConfig {
            val trimmed = json?.trim() ?: return defaultConfig()
            if (trimmed.isEmpty()) return defaultConfig()
            return try {
                fromJson(JSONObject(trimmed))
            } catch (_: Exception) {
                defaultConfig()
            }
        }

        private fun sanitizeFloat(value: Float, min: Float, max: Float, default: Float): Float {
            if (!value.isFinite()) return default
            val clamped = value.coerceIn(min, max)
            return if (clamped == 0f) 0f else clamped
        }

        private fun parseFiniteFloat(obj: JSONObject, key: String, default: Float): Float {
            if (!obj.has(key) || obj.isNull(key)) return default
            val raw = obj.opt(key)
            val parsed = when (raw) {
                is Number -> raw.toFloat()
                is String -> raw.trim().toFloatOrNull() ?: return default
                else -> return default
            }
            return if (parsed.isFinite()) parsed else default
        }

        /**
         * Accepts signed 32-bit Int (e.g. `-16711800`), unsigned 32-bit Long from Rust (`4278255496`),
         * finite numeric doubles, and optional hex (`#FF00FF88` / `0xFF00FF88`) or decimal strings.
         */
        private fun parseColorArgb(obj: JSONObject, key: String, defaultColor: Int): Int {
            if (!obj.has(key) || obj.isNull(key)) return defaultColor
            return when (val raw = obj.opt(key)) {
                is Int -> raw
                is Long -> (raw and 0xFFFF_FFFFL).toInt()
                is Number -> {
                    val d = raw.toDouble()
                    if (d.isFinite()) (d.toLong() and 0xFFFF_FFFFL).toInt() else defaultColor
                }
                is String -> {
                    val s = raw.trim()
                    val parsed = when {
                        s.startsWith("#") -> s.substring(1).toLongOrNull(16)
                        s.startsWith("0x", ignoreCase = true) -> s.substring(2).toLongOrNull(16)
                        else -> s.toLongOrNull(10)
                    } ?: return defaultColor
                    (parsed and 0xFFFF_FFFFL).toInt()
                }
                else -> defaultColor
            }
        }
    }
}
