package com.agate.gamebooster.mapping

import org.junit.Assert.assertEquals
import org.junit.Test

class JsonProfileSerializationTest {

    @Test
    fun roundTripsStoreWithProfilesAndNodes() {
        val node = MappingNodeConfig(
            id = "n1",
            label = "K1",
            mode = ActionMode.MULTI_TOUCH_MACRO,
            triggerX = 0.25f,
            triggerY = 0.65f,
            triggerSizeDp = 60f,
            triggerOpacity = 0.75f,
            targets = listOf(TargetPoint(id = "t1", x = 0.4f, y = 0.5f)),
            rapidFireIntervalMs = 110L,
            swipeDurationMs = 220L,
            macroScript = "click 500 500\ndelay 50"
        )
        val p1 = NamedMappingProfile(
            id = "p1",
            name = "Ranked",
            baseWidthPx = 2400,
            baseHeightPx = 1080,
            nodes = listOf(node)
        )
        val p2 = NamedMappingProfile(
            id = "p2",
            name = "Practice",
            baseWidthPx = 2400,
            baseHeightPx = 1080,
            nodes = emptyList()
        )
        val store = GameMappingStore(
            packageName = "com.example.game",
            activeProfileId = "p1",
            profiles = listOf(p1, p2)
        )

        val json = JsonProfileManager.serializeStore(store)
        val restored = JsonProfileManager.deserializeStore(json, "fallback")

        assertEquals("com.example.game", restored.packageName)
        assertEquals("p1", restored.activeProfileId)
        assertEquals(2, restored.profiles.size)
        val restoredNode = restored.activeProfile().nodes.first()
        assertEquals("n1", restoredNode.id)
        assertEquals(ActionMode.MULTI_TOUCH_MACRO, restoredNode.mode)
        assertEquals("click 500 500\ndelay 50", restoredNode.macroScript)
        assertEquals(2400, restored.activeProfile().baseWidthPx)
        assertEquals(1080, restored.activeProfile().baseHeightPx)
    }

    @Test
    fun migratesLegacyV1StoreFormat() {
        val legacyJson = """
            {
              "packageName": "com.example.legacy",
              "nodes": [
                {
                  "id": "old1",
                  "label": "L1",
                  "mode": "TOUCH_REMAP",
                  "triggerX": 0.3,
                  "triggerY": 0.4,
                  "targets": [{"id": "t0", "x": 0.7, "y": 0.8}]
                }
              ]
            }
        """.trimIndent()
        val migrated = JsonProfileManager.deserializeStore(legacyJson, "fallback")
        assertEquals("com.example.legacy", migrated.packageName)
        assertEquals(1, migrated.profiles.size)
        assertEquals(1, migrated.activeProfile().nodes.size)
        assertEquals("L1", migrated.activeProfile().nodes.first().label)
    }
}
