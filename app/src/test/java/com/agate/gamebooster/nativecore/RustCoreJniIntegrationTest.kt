package com.agate.gamebooster.nativecore

import android.content.ContextWrapper
import com.agate.gamebooster.crosshair.CrosshairConfig
import com.agate.gamebooster.crosshair.CrosshairStyle
import com.agate.gamebooster.kernel.KernelTuner
import com.agate.gamebooster.kernel.PanelTouchController
import com.agate.gamebooster.kernel.PowerController
import com.agate.gamebooster.mapping.ActionMode
import com.agate.gamebooster.mapping.MacroOp
import com.agate.gamebooster.mapping.MacroScriptParser
import com.agate.gamebooster.mapping.MappingNodeConfig
import com.agate.gamebooster.mapping.TargetPoint
import com.agate.gamebooster.model.QuickToolSlot
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.mapping.JsonProfileManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.root.UsageMonitorHelper
import com.agate.gamebooster.service.GameSpaceNative
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * End-to-end JVM -> Real Rust JNI (`gamespace_agate.dll`) integration test verifying that
 * every Rust-first subsystem is callable, panic-safe, and maintains 100% behavioral parity.
 */
class RustCoreJniIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun batchReadsPreserveOverridesAndPruningKeepsNewGamesAcrossRestart() {
        val files = tempFolder.newFolder("batch")
        val context = ContextWrapper(null)
        assertTrue(RustCore.bootstrapForTest("", files.absolutePath, "", false))
        val global = TouchProfile(isCustom = true, tapSensitivity = 2)
        val custom = TouchProfile(isCustom = true, tapSensitivity = 5)
        val locked = TouchProfile.defaultProfile()
        with(GameConfigManager) {
            assertFalse(hasAutoTargets(context))
            setEnabledPackages(context, setOf("org.first", "org.second"))
            saveGlobalTouchProfile(context, global)
            saveCustomTouchProfile(context, "org.first", custom)
            saveCustomTouchProfile(context, "org.second", locked)
            val packages = listOf("org.second", "org.unknown", "org.first", "org.first")
            assertEquals(
                mapOf("org.second" to locked, "org.unknown" to global, "org.first" to custom),
                getTouchProfiles(context, packages)
            )
            assertTrue(getTouchProfiles(context, emptyList()).isEmpty())
            assertTrue(hasAutoTargets(context))
            assertTrue(shouldAutoActivate(context, " org.first "))
            assertFalse(shouldAutoActivate(context, "org.unknown"))
            setAutoDetectEnabled(context, false)
            assertFalse(hasAutoTargets(context))
            assertFalse(shouldAutoActivate(context, "org.first"))

            val missing = JSONArray(getEnabledPackages(context)).toString()
            setGameEnabled(context, "org.new", true)
            assertTrue(RustCore.nativeConfigRemoveGamesJson(missing))
            assertTrue(RustCore.bootstrapForTest("", files.absolutePath, "", false))
            assertEquals(setOf("org.new"), getEnabledPackages(context))
            assertEquals(custom, getCustomTouchProfile(context, "org.first"))
        }
    }

    @Test
    fun rejectedWritesReportFailureAndLeaveTheInMemoryConfigurationIntact() {
        val files = tempFolder.newFolder("blocked")
        val context = ContextWrapper(null)
        assertTrue(RustCore.bootstrapForTest("", files.absolutePath, "", false))
        GameConfigManager.setGameEnabled(context, "org.first", true)
        val logging = RustCore.nativeLoggerIsEnabled()
        val config = File(files, "agate_config.json")
        assertTrue(config.delete())
        assertTrue(config.mkdir()) // The atomic rename cannot replace a directory.
        assertThrows(IllegalStateException::class.java) { GameConfigManager.setAutoDetectEnabled(context, false) }
        assertThrows(IllegalStateException::class.java) { GameConfigManager.setGameEnabled(context, "org.first", false) }
        assertThrows(IllegalStateException::class.java) { GameConfigManager.resetRightPanelTools(context) }
        assertFalse(RustCore.nativeConfigRemoveGamesJson("""["org.first"]"""))
        assertFalse(RustCore.nativeLoggerSetEnabled(!logging))
        assertEquals(logging, RustCore.nativeLoggerIsEnabled())
        assertTrue(GameConfigManager.isAutoDetectEnabled(context))
        assertEquals(setOf("org.first"), GameConfigManager.getEnabledPackages(context))
    }

    @Test
    fun rustCoreLibraryLoadsAndRoundTripsAllCoreSubsystemsOverRealJni() {
        assertTrue(
            "Expected gamespace_agate native library loaded via java.library.path",
            RustCore.isLoaded
        )

        val nativeDir = tempFolder.newFolder("native_libs")
        val cli = File(nativeDir, "libgamespace_cli.so").apply { writeText("fixture") }
        val filesDir = tempFolder.newFolder("files")
        val logDir = tempFolder.newFolder("logs")
        assertTrue(
            RustCore.bootstrapForTest(
                nativeLibDir = nativeDir.absolutePath,
                filesDir = filesDir.absolutePath,
                logDir = logDir.absolutePath,
                isDebuggable = true
            )
        )
        // Startup must work with just the packaged binary, without root or access to kernel state.
        assertTrue(GameSpaceNative.nativeInit())
        assertEquals(cli.absolutePath, RustCore.nativeEngineResolveCliPath())
        assertTrue(cli.delete())
        assertFalse(GameSpaceNative.nativeInit())

        // 1. Root shell quoting & UsageMonitorHelper command builder (via Rust)
        assertEquals("'a'\"'\"'b'", RootManager.quoteShellArg("a\u0000'b\u0000"))
        assertEquals(10, UsageMonitorHelper.resolveCurrentUserId(1_010_234))
        val setupCmd = UsageMonitorHelper.buildSetupCommand("com.agate.gamebooster", 0)
        assertTrue(setupCmd.contains("GET_USAGE_STATS allow"))
        assertTrue(setupCmd.contains("set -f"))

        // 2. Persistent Rust JsonConfigStore
        assertTrue(
            RustCore.nativeConfigUpdateJson(
                JSONObject()
                    .put("batteryProtectionFloor", 5) // clamps to 10
                    .put("sidebarEdge", "RIGHT")
                    .put("colorPaletteMode", "CYAN")
                    .toString()
            )
        )
        assertTrue(RustCore.nativeConfigSetGameEnabled("com.miHoYo.GenshinImpact", true))
        assertEquals(1.0f, RustCore.nativeConfigGetGameSaturation("com.miHoYo.GenshinImpact"), 0.001f)
        assertEquals(1.0f, RustCore.nativeConfigNormalizeSaturation(0.2f), 0.001f)
        assertEquals(2.0f, RustCore.nativeConfigNormalizeSaturation(3.5f), 0.001f)
        assertTrue(RustCore.nativeConfigSetGameSaturation("com.miHoYo.GenshinImpact", 1.45f))
        assertEquals(1.45f, RustCore.nativeConfigGetGameSaturation("com.miHoYo.GenshinImpact"), 0.001f)
        val cfg = JSONObject(RustCore.nativeConfigSnapshotJson())
        assertEquals(10, cfg.getInt("batteryProtectionFloor"))
        assertEquals("right", cfg.getString("sidebarEdge"))
        assertEquals("CYAN", cfg.getString("colorPaletteMode"))
        assertTrue(File(filesDir, "agate_config.json").isFile)
        val pkg = "org.example.game"
        val patch = JSONObject().put("perfLevel", "balanced").put("refreshRate", 60)
            .put("customTouchProfile", TouchProfile.defaultProfile().toJson())
            .put("bypassEnabled", false).put("overlayEnabled", false)
            .put("gyroLockEnabled", false).put("fpsgoDisabled", false).put("saturationBoost", 1.6)
        assertTrue(RustCore.nativeConfigSaveGameProfileJson(pkg, patch.toString()))
        val entry = GameConfigManager.buildAppEntries(JSONArray().put(JSONObject()
            .put("packageName", pkg).put("appName", "Game").put("isAddedToLibrary", true))).single()
        assertEquals(pkg, entry.packageName)
        assertEquals("balanced", entry.perfLevel)
        assertEquals(60, entry.refreshRate)
        assertEquals(1.6f, entry.saturationBoost, 0.001f)
        assertFalse(entry.isBypassEnabled || entry.isOverlayEnabled || entry.isGyroLockEnabled || entry.isFpsgoDisabled)

        // 3. Macro DSL parser + visual overlay (via Rust)
        val parsed = MacroScriptParser.parse("click 1200 540\nslide 100 100 500 500 100\nrelease\nclick 900 900")
        assertTrue(parsed.errors.isEmpty())
        assertEquals(2, parsed.pressOps.size)
        assertEquals(1, parsed.releaseOps.size)
        assertTrue(parsed.pressOps[0] is MacroOp.Click)
        val overlay = MacroScriptParser.extractVisualOverlay(parsed, 2400, 1080)
        assertEquals(2, overlay.points.size)
        assertEquals(1, overlay.swipes.size)
        val preview = MacroScriptParser.preview("click 1200 540\nslide 100 100 500 500 100\nrelease\nclick 900 900", 2400, 1080)
        assertTrue(preview.errors.isEmpty())
        assertEquals(3, preview.commandCount)
        assertEquals(overlay, preview.overlay)

        // 4. JSON v2 Mapping Store CRUD (via Rust)
        assertFalse(RustCore.nativeMappingHasSavedStore("com.miHoYo.GenshinImpact"))
        val createdRaw = RustCore.nativeMappingCreateProfileJson("com.miHoYo.GenshinImpact", "Abyss", 2400, 1080)
        val created = JSONObject(createdRaw)
        assertEquals(2, created.getJSONArray("profiles").length())
        val activeId = created.getString("activeProfileId")
        val nodesArr = JSONArray()
            .put(
                MappingNodeConfig(
                    id = "n1",
                    label = "Attack",
                    mode = ActionMode.MULTIPLY,
                    targets = listOf(TargetPoint(id = "t1", x = 0.8f, y = 0.7f)),
                    triggerSizeDp = 180f
                ).toJson()
            )
            .put(
                MappingNodeConfig(
                    id = "n2",
                    label = "Small",
                    mode = ActionMode.TOUCH_REMAP,
                    targets = listOf(TargetPoint(id = "t2", x = 0.4f, y = 0.4f)),
                    triggerSizeDp = 28f
                ).toJson()
            )
        val saved = JSONObject(
            RustCore.nativeMappingSaveNodesJson(
                "com.miHoYo.GenshinImpact",
                activeId,
                nodesArr.toString(),
                2400,
                1080,
                true
            )
        )
        assertTrue(RustCore.nativeMappingHasSavedStore("com.miHoYo.GenshinImpact"))
        val activeProfile = (0 until saved.getJSONArray("profiles").length())
            .map { saved.getJSONArray("profiles").getJSONObject(it) }
            .first { it.getString("id") == activeId }
        assertEquals(2, activeProfile.getJSONArray("nodes").length())
        assertEquals(180.0, activeProfile.getJSONArray("nodes").getJSONObject(0).getDouble("triggerSizeDp"), 0.01)
        assertEquals(28.0, activeProfile.getJSONArray("nodes").getJSONObject(1).getDouble("triggerSizeDp"), 0.01)
        val oversized = JSONArray()
        repeat(49) { oversized.put(MappingNodeConfig(id = "node$it").toJson()) }
        for (invalid in listOf(oversized.toString(), "bad json")) {
            val rejected = RustCore.nativeMappingSaveNodesJson("com.miHoYo.GenshinImpact", activeId, invalid, 2400, 1080, true)
            assertTrue(rejected.isBlank())
            assertTrue(runCatching { JsonProfileManager.requireSavedStore(rejected, "com.miHoYo.GenshinImpact") }.isFailure)
        }
        val unchanged = JSONObject(RustCore.nativeMappingLoadStoreJson("com.miHoYo.GenshinImpact")).getJSONArray("profiles")
        assertEquals(2, (0 until unchanged.length()).map { unchanged.getJSONObject(it) }
            .first { it.getString("id") == activeId }.getJSONArray("nodes").length())

        // 4b. Crosshair & Right Panel Quick Tools Rust JNI persistence
        val defaultCh = CrosshairConfig.fromJsonString(RustCore.nativeConfigGetCrosshairJson())
        assertFalse(defaultCh.enabled)
        assertEquals(CrosshairStyle.CIRCLE_CROSS, defaultCh.style)
        val customCh = CrosshairConfig(
            enabled = true,
            style = CrosshairStyle.PLUS,
            colorArgb = 0xFFFF3B30.toInt(),
            sizeDp = 36f,
            thicknessDp = 3.5f,
            opacity = 0.75f,
            offsetXDp = -14f,
            offsetYDp = 8f
        )
        assertTrue(RustCore.nativeConfigSetCrosshairJson(customCh.toJson().toString()))
        val loadedCh = CrosshairConfig.fromJsonString(RustCore.nativeConfigGetCrosshairJson())
        assertEquals(customCh, loadedCh)

        val defaultTools = QuickToolSlot.fromJsonString(RustCore.nativeConfigGetRightPanelToolsJson())
        assertEquals(QuickToolSlot.DEFAULT_ORDER, defaultTools.map { it.id })
        val customToolsJson = JSONArray()
            .put(JSONObject().put("id", "bogus").put("visible", true))
            .put(JSONObject().put("id", "crosshair").put("visible", true))
            .put(JSONObject().put("id", "record").put("visible", false))
            .toString()
        assertTrue(RustCore.nativeConfigSetRightPanelToolsJson(customToolsJson))
        val loadedTools = QuickToolSlot.fromJsonString(RustCore.nativeConfigGetRightPanelToolsJson())
        assertEquals(7, loadedTools.size)
        assertEquals("crosshair", loadedTools[0].id)
        assertEquals("record", loadedTools[1].id)
        assertFalse(loadedTools[1].visible)
        val resetTools = QuickToolSlot.fromJsonString(RustCore.nativeConfigResetRightPanelToolsJson())
        assertEquals(QuickToolSlot.defaultSlots(), resetTools)

        // 5. Kernel apply-json payload, Power fail-closed & Orientation label (via Rust)
        val apply = KernelTuner.buildApplyJsonPayload(
            enableCpuLock = true,
            touchProfile = TouchProfile(isCustom = true, tapSensitivity = 5, edgeFilter = 2),
            perfLevel = "powersave",
            refreshRate = 144,
            batteryFloor = 5,
            saturationBoost = 1.45f
        )
        assertEquals("BatterySaver", apply.getString("level"))
        assertFalse(apply.getBoolean("thermal_bypass"))
        assertEquals(120, apply.getInt("target_refresh_rate"))
        assertEquals(10, apply.getInt("battery_floor_percent"))
        assertEquals(1.45, apply.getDouble("saturation_boost"), 0.001)
        assertTrue(PowerController.shouldTripFromStatusJson(null, 20, 48.0f))
        assertEquals("Landscape 90 (Mode 8 = 1)", PanelTouchController.formatOrientationLabel(1))

        // 6. Gyro 400Hz Rate Estimator (via Rust)
        RustCore.nativeGyroResetEstimator()
        val t0 = 1_000_000_000L
        assertEquals(-1, RustCore.nativeGyroOnSample(t0))
        for (i in 1 until 200) {
            assertEquals(-1, RustCore.nativeGyroOnSample(t0 + i * 2_500_000L))
        }
        assertEquals(400, RustCore.nativeGyroOnSample(t0 + 200 * 2_500_000L))

        // 7. Rotating LiveLogger (via Rust)
        RustCore.nativeLoggerAppend("I", "JniTest", "hello from kotlin to rust", false)
        val tail = RustCore.jsonArrayToStringList(RustCore.nativeLoggerReadTailJson(10))
        assertTrue(tail.any { it.contains("hello from kotlin to rust") })
        assertTrue(RustCore.nativeLoggerTotalBytes() > 0L)
        assertEquals("FREEZER", RustCore.nativeLoggerExitReasonName(14))

        // 8. Frozen 6-function GameSpaceNative contract stays panic-safe
        val telemetryBuf = LongArray(12)
        assertTrue(GameSpaceNative.nativeReadTelemetry(telemetryBuf))
        assertEquals(Long.MIN_VALUE, telemetryBuf[8])
    }
}
