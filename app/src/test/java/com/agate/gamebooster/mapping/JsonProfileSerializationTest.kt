package com.agate.gamebooster.mapping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun sanitizesNonFiniteFloatsDuringSerializeAndDeserialize() {
        val corruptNode = MappingNodeConfig(
            id = "bad1",
            label = "B1",
            mode = ActionMode.TOUCH_REMAP,
            triggerX = Float.NaN,
            triggerY = Float.POSITIVE_INFINITY,
            triggerSizeDp = Float.NEGATIVE_INFINITY,
            triggerOpacity = Float.NaN,
            targets = listOf(TargetPoint(id = "t1", x = Float.NaN, y = Float.POSITIVE_INFINITY))
        )
        val store = GameMappingStore(
            packageName = "com.example.corrupt",
            activeProfileId = "p1",
            profiles = listOf(NamedMappingProfile(id = "p1", name = "Default", nodes = listOf(corruptNode)))
        )

        val json = JsonProfileManager.serializeStore(store)
        val restored = JsonProfileManager.deserializeStore(json, "fallback")
        val node = restored.activeProfile().nodes.first()
        assertEquals(0.2f, node.triggerX, 0.001f)
        assertEquals(0.35f, node.triggerY, 0.001f)
        assertEquals(52f, node.triggerSizeDp, 0.001f)
        assertEquals(0.58f, node.triggerOpacity, 0.001f)
        assertEquals(0.5f, node.targets.first().x, 0.001f)
        assertEquals(0.5f, node.targets.first().y, 0.001f)

        val nanJson = """
            {
              "packageName": "com.example.nan",
              "activeProfileId": "p1",
              "profiles": [{
                "id": "p1",
                "name": "P1",
                "nodes": [{
                  "id": "n1",
                  "triggerX": "NaN",
                  "triggerY": "Infinity",
                  "triggerSizeDp": "NaN",
                  "triggerOpacity": "NaN",
                  "targets": [{"id": "t1", "x": "NaN", "y": "-Infinity"}]
                }]
              }]
            }
        """.trimIndent()
        val parsedNan = JsonProfileManager.deserializeStore(nanJson, "fallback")
        val parsedNode = parsedNan.activeProfile().nodes.first()
        assertEquals(0.2f, parsedNode.triggerX, 0.001f)
        assertEquals(0.35f, parsedNode.triggerY, 0.001f)
        assertEquals(52f, parsedNode.triggerSizeDp, 0.001f)
        assertEquals(0.58f, parsedNode.triggerOpacity, 0.001f)
        assertEquals(0.5f, parsedNode.targets.first().x, 0.001f)
        assertEquals(0.5f, parsedNode.targets.first().y, 0.001f)
    }

    @Test
    fun handlesEmptyProfilesAndBlankIdsSafely() {
        val emptyStore = GameMappingStore(
            packageName = "com.example.empty",
            activeProfileId = "missing",
            profiles = emptyList()
        )
        assertEquals("Profile 1", emptyStore.activeProfile().name)

        val blankIdJson = """
            {
              "packageName": "com.example.blankid",
              "activeProfileId": "",
              "profiles": [{
                "id": "",
                "name": "   ",
                "nodes": [{
                  "id": "",
                  "targets": [{"id": "  ", "x": 0.5, "y": 0.5}]
                }]
              }]
            }
        """.trimIndent()
        val parsed = JsonProfileManager.deserializeStore(blankIdJson, "fallback")
        val prof = parsed.activeProfile()
        assertTrue(prof.id.isNotBlank())
        assertEquals("Profile 1", prof.name)
        assertEquals("n0", prof.nodes.first().id)
        assertEquals("t0", prof.nodes.first().targets.first().id)
    }

    @Test
    fun updateProfileNodesInStoreTargetsSpecificProfileWithoutCorruptingActiveProfile() {
        val nodeA = MappingNodeConfig(id = "a1", label = "A1")
        val nodeB = MappingNodeConfig(id = "b1", label = "B1")
        val store = GameMappingStore(
            packageName = "com.example.multi",
            activeProfileId = "pB",
            profiles = listOf(
                NamedMappingProfile(id = "pA", name = "A", baseWidthPx = 1080, baseHeightPx = 2400, nodes = emptyList()),
                NamedMappingProfile(id = "pB", name = "B", baseWidthPx = 1080, baseHeightPx = 2400, nodes = listOf(nodeB))
            )
        )

        val updatedTargetA = JsonProfileManager.updateProfileNodesInStore(
            current = store,
            profileId = "pA",
            nodes = listOf(nodeA),
            baseW = 2400,
            baseH = 1080,
            activateProfile = false
        )
        assertEquals("pB", updatedTargetA.activeProfileId)
        assertEquals(listOf(nodeA), updatedTargetA.profiles.first { it.id == "pA" }.nodes)
        assertEquals(2400, updatedTargetA.profiles.first { it.id == "pA" }.baseWidthPx)
        assertEquals(listOf(nodeB), updatedTargetA.profiles.first { it.id == "pB" }.nodes)

        val activatedA = JsonProfileManager.updateProfileNodesInStore(
            current = updatedTargetA,
            profileId = "pA",
            nodes = listOf(nodeA),
            baseW = 2400,
            baseH = 1080,
            activateProfile = true
        )
        assertEquals("pA", activatedA.activeProfileId)

        val fallbackActive = JsonProfileManager.updateProfileNodesInStore(
            current = activatedA,
            profileId = "missing_id",
            nodes = listOf(nodeB),
            baseW = 1920,
            baseH = 1080,
            activateProfile = false
        )
        assertEquals("pA", fallbackActive.activeProfileId)
        assertEquals(listOf(nodeB), fallbackActive.profiles.first { it.id == "pA" }.nodes)

        val blankFallback = JsonProfileManager.updateProfileNodesInStore(
            current = activatedA,
            profileId = "   ",
            nodes = listOf(nodeB),
            baseW = 1920,
            baseH = 1080,
            activateProfile = false
        )
        assertEquals(listOf(nodeB), blankFallback.profiles.first { it.id == "pA" }.nodes)
    }
}
