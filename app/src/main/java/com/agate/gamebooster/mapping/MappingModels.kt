package com.agate.gamebooster.mapping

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
    MULTI_TOUCH_MACRO("Macro", "Macro Script", "MCR")
}

data class TargetPoint(
    val id: String = UUID.randomUUID().toString().take(8),
    val x: Float,
    val y: Float
)

data class MappingNodeConfig(
    val id: String = UUID.randomUUID().toString().take(8),
    val label: String = "K1",
    val mode: ActionMode = ActionMode.TOUCH_REMAP,
    val triggerX: Float = 0.22f,
    val triggerY: Float = 0.35f,
    val triggerSizeDp: Float = 52f,
    val triggerOpacity: Float = 0.58f,
    val targets: List<TargetPoint> = emptyList(),
    val rapidFireIntervalMs: Long = 80L,
    val swipeDurationMs: Long = 180L,
    val macroScript: String = DEFAULT_MACRO_SCRIPT
) {
    companion object {
        const val MIN_TRIGGER_SIZE_DP = 36f
        const val MAX_TRIGGER_SIZE_DP = 88f
        const val DEFAULT_TRIGGER_SIZE_DP = 52f
        const val MIN_TRIGGER_OPACITY = 0.18f
        const val MAX_TRIGGER_OPACITY = 1.0f
        const val DEFAULT_TRIGGER_OPACITY = 0.58f
        const val MIN_RAPID_FIRE_INTERVAL_MS = 25L
        const val MAX_RAPID_FIRE_INTERVAL_MS = 2000L
        const val MIN_SWIPE_DURATION_MS = 40L
        const val MAX_SWIPE_DURATION_MS = 2500L
        const val DEFAULT_MACRO_SCRIPT = "# Comments\n# One command per line\n"
    }
}

data class NamedMappingProfile(
    val id: String = UUID.randomUUID().toString().take(8),
    val name: String = "Profile 1",
    val baseWidthPx: Int = 2400,
    val baseHeightPx: Int = 1080,
    val nodes: List<MappingNodeConfig> = emptyList()
)

data class GameMappingStore(
    val packageName: String,
    val activeProfileId: String,
    val profiles: List<NamedMappingProfile>
) {
    fun activeProfile(): NamedMappingProfile {
        return profiles.firstOrNull { it.id == activeProfileId }
            ?: profiles.firstOrNull()
            ?: NamedMappingProfile(name = "Profile 1")
    }
}
