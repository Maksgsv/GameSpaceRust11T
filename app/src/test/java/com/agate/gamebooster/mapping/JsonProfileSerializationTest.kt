package com.agate.gamebooster.mapping

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JsonProfileSerializationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
        val restored = JsonProfileManager.deserializeStore(json, "com.example.game")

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
    fun bindsFallbackPackageIgnoringCrossPackageJsonHijack() {
        val hijackedJson = """
            {
              "packageName": "com.victim.othergame",
              "activeProfileId": "p1",
              "profiles": [{"id": "p1", "name": "Default", "nodes": []}]
            }
        """.trimIndent()
        val restored = JsonProfileManager.deserializeStore(hijackedJson, "com.actual.game")
        assertEquals("com.actual.game", restored.packageName)
    }

    @Test
    fun migratesLegacyV1StoreFormatPreservingBaseDimensions() {
        val legacyJson = """
            {
              "packageName": "com.example.legacy",
              "baseWidthPx": 1920,
              "baseHeightPx": 1080,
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
        val migrated = JsonProfileManager.deserializeStore(legacyJson, "com.example.legacy")
        assertEquals("com.example.legacy", migrated.packageName)
        assertEquals(1, migrated.profiles.size)
        assertEquals(1920, migrated.activeProfile().baseWidthPx)
        assertEquals(1080, migrated.activeProfile().baseHeightPx)
        assertEquals(1, migrated.activeProfile().nodes.size)
        assertEquals("L1", migrated.activeProfile().nodes.first().label)
    }

    @Test
    fun handlesExplicitJsonNullWithoutLiteralNullStrings() {
        val nullFieldsJson = """
            {
              "packageName": null,
              "activeProfileId": null,
              "profiles": [{
                "id": null,
                "name": null,
                "baseWidthPx": null,
                "baseHeightPx": null,
                "nodes": [{
                  "id": null,
                  "label": null,
                  "mode": null,
                  "triggerX": null,
                  "triggerY": null,
                  "triggerSizeDp": null,
                  "triggerOpacity": null,
                  "rapidFireIntervalMs": null,
                  "swipeDurationMs": null,
                  "macroScript": null,
                  "targets": [{"id": null, "x": null, "y": null}]
                }]
              }]
            }
        """.trimIndent()
        val parsed = JsonProfileManager.deserializeStore(nullFieldsJson, "com.example.nulls")
        assertEquals("com.example.nulls", parsed.packageName)
        val prof = parsed.activeProfile()
        assertNotEquals("null", prof.id)
        assertEquals("Profile 1", prof.name)
        assertEquals(2400, prof.baseWidthPx)
        assertEquals(1080, prof.baseHeightPx)
        val node = prof.nodes.single()
        assertEquals("n0", node.id)
        assertEquals("K1", node.label)
        assertEquals(ActionMode.TOUCH_REMAP, node.mode)
        assertEquals(MappingNodeConfig.DEFAULT_MACRO_SCRIPT, node.macroScript)
        assertEquals("t0", node.targets.single().id)
    }

    @Test
    fun rejectsMalformedJsonAndFallsBackUnknownModeAndClampsRanges() {
        try {
            JsonProfileManager.deserializeStore("{broken json", "com.example.bad")
            fail("Expected JSONException for malformed JSON")
        } catch (_: JSONException) {
        }

        val outOfRangeNode = MappingNodeConfig(
            id = "n1",
            label = "K1",
            mode = ActionMode.MULTIPLY,
            triggerX = -2f,
            triggerY = 5f,
            triggerSizeDp = 5f,
            triggerOpacity = 0.01f,
            rapidFireIntervalMs = 1L,
            swipeDurationMs = 999_999L
        )
        val store = GameMappingStore(
            packageName = "com.example.clamp",
            activeProfileId = "p1",
            profiles = listOf(
                NamedMappingProfile(
                    id = "p1",
                    name = "P1",
                    baseWidthPx = 999_999,
                    baseHeightPx = 10,
                    nodes = listOf(outOfRangeNode)
                )
            )
        )
        val serialized = JsonProfileManager.serializeStore(store)
        val restored = JsonProfileManager.deserializeStore(serialized, "com.example.clamp")
        assertEquals(JsonProfileManager.MAX_BASE_DIM_PX, restored.activeProfile().baseWidthPx)
        assertEquals(JsonProfileManager.MIN_BASE_DIM_PX, restored.activeProfile().baseHeightPx)
        val n = restored.activeProfile().nodes.single()
        assertEquals(0f, n.triggerX, 0.001f)
        assertEquals(1f, n.triggerY, 0.001f)
        assertEquals(MappingNodeConfig.MIN_TRIGGER_SIZE_DP, n.triggerSizeDp, 0.001f)
        assertEquals(MappingNodeConfig.MIN_TRIGGER_OPACITY, n.triggerOpacity, 0.001f)
        assertEquals(MappingNodeConfig.MIN_RAPID_FIRE_INTERVAL_MS, n.rapidFireIntervalMs)
        assertEquals(MappingNodeConfig.MAX_SWIPE_DURATION_MS, n.swipeDurationMs)

        val unknownModeJson = """
            {
              "profiles": [{
                "id": "p1",
                "name": "P1",
                "nodes": [{"id": "n1", "mode": "FUTURE_UNKNOWN_MODE"}]
              }]
            }
        """.trimIndent()
        val unknownParsed = JsonProfileManager.deserializeStore(unknownModeJson, "com.example.mode")
        assertEquals(ActionMode.TOUCH_REMAP, unknownParsed.activeProfile().nodes.single().mode)
    }

    @Test
    fun deduplicatesProfileNodeAndTargetIdsAndCapsCounts() {
        val dupJson = """
            {
              "activeProfileId": "dupP",
              "profiles": [
                {
                  "id": "dupP",
                  "name": "First",
                  "nodes": [
                    {
                      "id": "dupN",
                      "targets": [
                        {"id": "dupT", "x": 0.2, "y": 0.2},
                        {"id": "dupT", "x": 0.4, "y": 0.4}
                      ]
                    },
                    {"id": "dupN", "targets": []}
                  ]
                },
                {"id": "dupP", "name": "Second", "nodes": []}
              ]
            }
        """.trimIndent()
        val parsed = JsonProfileManager.deserializeStore(dupJson, "com.example.dup")
        assertEquals(2, parsed.profiles.map { it.id }.toSet().size)
        assertEquals("dupP", parsed.activeProfileId)
        val nodes = parsed.profiles.first().nodes
        assertEquals(2, nodes.map { it.id }.toSet().size)
        assertEquals(2, nodes.first().targets.map { it.id }.toSet().size)

        val manyProfiles = (1..40).joinToString(",") { """{"id":"p$it","name":"P$it","nodes":[]}""" }
        val capped = JsonProfileManager.deserializeStore("""{"profiles":[$manyProfiles]}""", "com.example.cap")
        assertEquals(JsonProfileManager.MAX_PROFILES_PER_GAME, capped.profiles.size)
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
        val restored = JsonProfileManager.deserializeStore(json, "com.example.corrupt")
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
        val parsedNan = JsonProfileManager.deserializeStore(nanJson, "com.example.nan")
        val parsedNode = parsedNan.activeProfile().nodes.first()
        assertEquals(0.2f, parsedNode.triggerX, 0.001f)
        assertEquals(0.35f, parsedNode.triggerY, 0.001f)
        assertEquals(52f, parsedNode.triggerSizeDp, 0.001f)
        assertEquals(0.58f, parsedNode.triggerOpacity, 0.001f)
        assertEquals(0.5f, parsedNode.targets.first().x, 0.001f)
        assertEquals(0.5f, parsedNode.targets.first().y, 0.001f)
    }

    @Test
    fun handlesEmptyProfilesAndBlankIdsAndStaleActiveProfileSafely() {
        val emptyStore = GameMappingStore(
            packageName = "com.example.empty",
            activeProfileId = "missing",
            profiles = emptyList()
        )
        assertEquals("Profile 1", emptyStore.activeProfile().name)

        // updateProfileNodesInStore must not drop nodes when profiles is empty or activeProfileId is stale.
        val sampleNode = MappingNodeConfig(id = "x1", label = "K1")
        val fromEmpty = JsonProfileManager.updateProfileNodesInStore(
            current = emptyStore,
            profileId = "customP",
            nodes = listOf(sampleNode),
            baseW = 2400,
            baseH = 1080
        )
        assertEquals(1, fromEmpty.profiles.size)
        assertEquals("customP", fromEmpty.activeProfileId)
        assertEquals(listOf(sampleNode), fromEmpty.activeProfile().nodes)

        val staleActive = GameMappingStore(
            packageName = "com.example.stale",
            activeProfileId = "deleted_active",
            profiles = listOf(NamedMappingProfile(id = "p1", name = "First", nodes = emptyList()))
        )
        val updatedStale = JsonProfileManager.updateProfileNodesInStore(
            current = staleActive,
            profileId = "also_missing",
            nodes = listOf(sampleNode),
            baseW = 1920,
            baseH = 1080
        )
        assertEquals("p1", updatedStale.activeProfileId)
        assertEquals(listOf(sampleNode), updatedStale.profiles.single().nodes)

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
        val parsed = JsonProfileManager.deserializeStore(blankIdJson, "com.example.blankid")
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

    @Test
    fun fileIoMutatorsBackupCorruptFilesAndGuardBlankPackageAndLongNames() {
        val dir = File(tempFolder.root, "touch_mappings")
        assertFalse(dir.exists())
        // hasSavedStore must NOT create the mappings directory.
        assertFalse(JsonProfileManager.hasSavedStoreInDir(dir, "com.example.game"))
        assertFalse(dir.exists())

        // Blank package mutators must not write global.json.
        assertFalse(JsonProfileManager.saveNodesToProfileStatusInDir(dir, "   ", "p1", emptyList(), 2400, 1080))
        JsonProfileManager.createProfileInDir(dir, "", "Bad")
        JsonProfileManager.renameProfileInDir(dir, " ", "p1", "Bad")
        JsonProfileManager.selectActiveProfileInDir(dir, "", "p1")
        JsonProfileManager.deleteProfileInDir(dir, "", "p1")
        assertFalse(File(dir, "global.json").exists())

        // Create profile with custom base dimensions, rename, select, save targeted profile, delete.
        val pkg = "com.example.fps"
        val created = JsonProfileManager.createProfileInDir(dir, pkg, "Portrait", baseWidthPx = 1080, baseHeightPx = 2400)
        assertTrue(JsonProfileManager.hasSavedStoreInDir(dir, pkg))
        assertEquals(2, created.profiles.size)
        val defaultId = created.profiles[0].id
        val portraitId = created.profiles[1].id
        assertEquals(portraitId, created.activeProfileId)
        assertEquals(1080, created.activeProfile().baseWidthPx)
        assertEquals(2400, created.activeProfile().baseHeightPx)

        val nodeA = MappingNodeConfig(id = "nA", label = "K1")
        val savedOk = JsonProfileManager.saveNodesToProfileStatusInDir(dir, pkg, defaultId, listOf(nodeA), 2400, 1080)
        assertTrue(savedOk)
        val afterSave = JsonProfileManager.loadStoreFromDir(dir, pkg)
        assertEquals(portraitId, afterSave.activeProfileId)
        assertEquals(listOf(nodeA), afterSave.profiles.first { it.id == defaultId }.nodes)
        assertTrue(afterSave.profiles.first { it.id == portraitId }.nodes.isEmpty())
        assertTrue(dir.listFiles()?.none { it.name.endsWith(".tmp") } == true)

        val renamed = JsonProfileManager.renameProfileInDir(dir, pkg, portraitId, "  Sniper  ")
        assertEquals("Sniper", renamed.profiles.first { it.id == portraitId }.name)

        val selected = JsonProfileManager.selectActiveProfileInDir(dir, pkg, defaultId)
        assertEquals(defaultId, selected.activeProfileId)

        val deleted = JsonProfileManager.deleteProfileInDir(dir, pkg, defaultId)
        assertEquals(1, deleted.profiles.size)
        assertEquals(portraitId, deleted.activeProfileId)

        // Cannot delete the last remaining profile.
        val stillOne = JsonProfileManager.deleteProfileInDir(dir, pkg, portraitId)
        assertEquals(1, stillOne.profiles.size)

        // Corrupt file is backed up to .corrupt.<ts> instead of silently wiped.
        val file = JsonProfileManager.profileFileInDir(dir, pkg, createDir = false)
        file.writeText("{not valid json!!!")
        val recovered = JsonProfileManager.loadStoreFromDir(dir, pkg)
        assertEquals(pkg, recovered.packageName)
        assertEquals(1, recovered.profiles.size)
        assertFalse(file.exists())
        val backups = dir.listFiles { f -> f.name.startsWith("${file.name}.corrupt.") }
        assertTrue("Expected corrupt backup file", backups != null && backups.isNotEmpty())

        // Oversized (> 2 MB) file is also backed up and rejected cleanly.
        val bigPkg = "com.example.oversized"
        val bigFile = JsonProfileManager.profileFileInDir(dir, bigPkg, createDir = true)
        bigFile.writeBytes(ByteArray(JsonProfileManager.MAX_STORE_BYTES + 16) { ' '.code.toByte() })
        val bigRecovered = JsonProfileManager.loadStoreFromDir(dir, bigPkg)
        assertEquals(bigPkg, bigRecovered.packageName)
        assertFalse(bigFile.exists())
        val bigBackups = dir.listFiles { f -> f.name.startsWith("${bigFile.name}.corrupt.") }
        assertTrue("Expected oversized corrupt backup", bigBackups != null && bigBackups.isNotEmpty())

        // Filename sanitization blocks path traversal and hashes > NAME_MAX stems without collisions.
        val traversalFile = JsonProfileManager.profileFileInDir(dir, "../../etc/passwd", createDir = true)
        assertEquals(dir.canonicalFile, traversalFile.canonicalFile.parentFile)
        assertFalse(traversalFile.name.contains(".."))

        val prefix = "com.example." + "a".repeat(220)
        val stem1 = JsonProfileManager.sanitizePackageFilename("${prefix}_one")
        val stem2 = JsonProfileManager.sanitizePackageFilename("${prefix}_two")
        assertTrue(stem1.length <= JsonProfileManager.MAX_FILENAME_STEM_LENGTH)
        assertTrue(stem2.length <= JsonProfileManager.MAX_FILENAME_STEM_LENGTH)
        assertNotEquals(stem1, stem2)
    }

    @Test
    fun saveNodesToActiveProfileAndProfileCapAndBlankNameFallbackWorkCleanly() {
        val dir = File(tempFolder.root, "cap_mappings")
        val pkg = "com.example.capcheck"
        // Blank name falls back to "Profile <N>"
        val blankNamed = JsonProfileManager.createProfileInDir(dir, pkg, "   ")
        assertEquals("Profile 2", blankNamed.activeProfile().name)

        // saveNodesToActiveProfileInDir updates currently active profile without changing activeProfileId
        val activeId = blankNamed.activeProfileId
        val node = MappingNodeConfig(id = "a1", label = "K1")
        val afterSave = JsonProfileManager.saveNodesToActiveProfileInDir(dir, pkg, listOf(node), 1920, 1080)
        assertEquals(activeId, afterSave.activeProfileId)
        assertEquals(listOf(node), afterSave.activeProfile().nodes)
        assertEquals(1920, afterSave.activeProfile().baseWidthPx)

        // Creating beyond MAX_PROFILES_PER_GAME stops cleanly at cap
        var latest = afterSave
        repeat(JsonProfileManager.MAX_PROFILES_PER_GAME + 5) { idx ->
            latest = JsonProfileManager.createProfileInDir(dir, pkg, "Extra $idx")
        }
        assertEquals(JsonProfileManager.MAX_PROFILES_PER_GAME, latest.profiles.size)
    }
}
