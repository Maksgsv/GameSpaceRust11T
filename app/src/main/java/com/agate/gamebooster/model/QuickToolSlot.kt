package com.agate.gamebooster.model

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

@Immutable
data class QuickToolSlot(
    val id: String,
    val visible: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("visible", visible)
    }

    companion object {
        const val ID_CLEAN_RAM = "clean_ram"
        const val ID_DND = "dnd"
        const val ID_RECORD = "record"
        const val ID_CAPTURE = "capture"
        const val ID_MUTE = "mute"
        const val ID_MAPPING = "mapping"
        const val ID_CROSSHAIR = "crosshair"

        const val OUTER_CORNER_DP = 27f
        const val INNER_CORNER_DP = 14f

        val DEFAULT_ORDER: List<String> = listOf(
            ID_CLEAN_RAM,
            ID_DND,
            ID_RECORD,
            ID_CAPTURE,
            ID_MUTE,
            ID_MAPPING,
            ID_CROSSHAIR
        )

        private val VALID_IDS: Set<String> = DEFAULT_ORDER.toSet()

        fun defaultSlots(): List<QuickToolSlot> = DEFAULT_ORDER.map { QuickToolSlot(it, visible = true) }

        fun labelFor(id: String): String = when (id) {
            ID_CLEAN_RAM -> "Clean RAM"
            ID_DND -> "DND"
            ID_RECORD -> "Record"
            ID_CAPTURE -> "Capture"
            ID_MUTE -> "Mute"
            ID_MAPPING -> "Mapping"
            ID_CROSSHAIR -> "Crosshair"
            else -> id
        }

        fun subtitleFor(id: String): String = when (id) {
            ID_CLEAN_RAM -> "Reclaim background memory"
            ID_DND -> "Silence notifications in-game"
            ID_RECORD -> "Root screen + internal audio"
            ID_CAPTURE -> "Clean PNG screenshot"
            ID_MUTE -> "Mute media stream audio"
            ID_MAPPING -> "Virtual button remap overlay"
            ID_CROSSHAIR -> "Custom center aim reticle"
            else -> ""
        }

        fun normalize(raw: List<QuickToolSlot>): List<QuickToolSlot> {
            val seen = HashSet<String>(DEFAULT_ORDER.size)
            val normalized = ArrayList<QuickToolSlot>(DEFAULT_ORDER.size)
            for (slot in raw) {
                val id = slot.id.trim()
                if (id in VALID_IDS && seen.add(id)) {
                    normalized.add(QuickToolSlot(id = id, visible = slot.visible))
                }
            }
            for (id in DEFAULT_ORDER) {
                if (seen.add(id)) {
                    normalized.add(QuickToolSlot(id = id, visible = true))
                }
            }
            return normalized
        }

        fun moveSlot(slots: List<QuickToolSlot>, fromIndex: Int, delta: Int): List<QuickToolSlot> {
            val normalized = normalize(slots)
            val targetIndex = fromIndex + delta
            if (fromIndex !in normalized.indices || targetIndex !in normalized.indices || fromIndex == targetIndex) {
                return normalized
            }
            val mutable = normalized.toMutableList()
            val item = mutable.removeAt(fromIndex)
            mutable.add(targetIndex, item)
            return mutable
        }

        fun toggleSlotVisible(slots: List<QuickToolSlot>, id: String, visible: Boolean): List<QuickToolSlot> {
            val normalized = normalize(slots)
            if (!visible && normalized.count { it.visible } <= 1 && normalized.any { it.id == id && it.visible }) {
                return normalized
            }
            return normalized.map { if (it.id == id) it.copy(visible = visible) else it }
        }

        fun toJsonArray(slots: List<QuickToolSlot>): JSONArray = JSONArray().apply {
            normalize(slots).forEach { put(it.toJson()) }
        }

        fun fromJsonArray(array: JSONArray?): List<QuickToolSlot> {
            if (array == null) return defaultSlots()
            val parsed = ArrayList<QuickToolSlot>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                if (id.isNotEmpty()) {
                    parsed.add(QuickToolSlot(id = id, visible = obj.optBoolean("visible", true)))
                }
            }
            return normalize(parsed)
        }

        fun fromJsonString(raw: String?): List<QuickToolSlot> {
            if (raw.isNullOrBlank()) return defaultSlots()
            return try {
                fromJsonArray(JSONArray(raw))
            } catch (_: Exception) {
                defaultSlots()
            }
        }
    }
}

@Immutable
data class TileCornerRadiiDp(
    val topStart: Float,
    val topEnd: Float,
    val bottomEnd: Float,
    val bottomStart: Float
)

fun computeQuickToolTileCorners(
    rowIndex: Int,
    colIndex: Int,
    totalRows: Int,
    colsInRow: Int
): TileCornerRadiiDp {
    val safeRows = totalRows.coerceAtLeast(1)
    val safeCols = colsInRow.coerceAtLeast(1)
    val isFirstRow = rowIndex == 0
    val isLastRow = rowIndex == safeRows - 1
    val isFirstCol = colIndex == 0
    val isLastCol = colIndex == safeCols - 1
    val outer = QuickToolSlot.OUTER_CORNER_DP
    val inner = QuickToolSlot.INNER_CORNER_DP
    return TileCornerRadiiDp(
        topStart = if (isFirstRow && isFirstCol) outer else inner,
        topEnd = if (isFirstRow && isLastCol) outer else inner,
        bottomEnd = if (isLastRow && isLastCol) outer else inner,
        bottomStart = if (isLastRow && isFirstCol) outer else inner
    )
}
