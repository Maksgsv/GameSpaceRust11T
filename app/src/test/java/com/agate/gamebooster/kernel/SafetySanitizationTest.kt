package com.agate.gamebooster.kernel

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import com.agate.gamebooster.mapping.TouchOverlayManager
import com.agate.gamebooster.model.GameConfigManager
import com.agate.gamebooster.model.TouchProfile
import com.agate.gamebooster.ui.components.computeCappedIconDimensions
import com.agate.gamebooster.ui.components.snapToRange
import com.agate.gamebooster.ui.screens.sidebar.computeSliderValue
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class SafetySanitizationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun powerControllerSanitizesNonFiniteAndOutOfBoundsBatteryTemp() {
        assertEquals(48.0f, PowerController.sanitizeMaxBatteryTempC(Float.NaN), 0.01f)
        assertEquals(48.0f, PowerController.sanitizeMaxBatteryTempC(Float.POSITIVE_INFINITY), 0.01f)
        assertEquals(48.0f, PowerController.sanitizeMaxBatteryTempC(Float.NEGATIVE_INFINITY), 0.01f)
        assertEquals(45.0f, PowerController.sanitizeMaxBatteryTempC(30.0f), 0.01f)
        assertEquals(55.0f, PowerController.sanitizeMaxBatteryTempC(90.0f), 0.01f)
        assertEquals(50.5f, PowerController.sanitizeMaxBatteryTempC(50.5f), 0.01f)
    }

    @Test
    fun gameConfigManagerSanitizesHandleYFraction() {
        assertEquals(0.22f, GameConfigManager.sanitizeHandleYFraction(Float.NaN), 0.001f)
        assertEquals(0.22f, GameConfigManager.sanitizeHandleYFraction(Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(0.02f, GameConfigManager.sanitizeHandleYFraction(-1.0f), 0.001f)
        assertEquals(0.85f, GameConfigManager.sanitizeHandleYFraction(2.0f), 0.001f)
        assertEquals(0.35f, GameConfigManager.sanitizeHandleYFraction(0.35f), 0.001f)
    }

    @Test
    fun telemetryParserStreamsMemAvailableMbAndStopsEarly() {
        val lazySequence = sequence {
            yield("MemTotal:       12288000 kB")
            yield("MemFree:         1024000 kB")
            yield("MemAvailable:    5242880 kB")
            error("Sequence must stop immediately after finding MemAvailable:")
        }
        assertEquals(5120L, TelemetryAndBackgroundController.parseMemAvailableMb(lazySequence))

        assertEquals(
            2048L,
            TelemetryAndBackgroundController.parseMemAvailableMb(sequenceOf("MemAvailable:\t  2097152 kB"))
        )
        assertEquals(
            0L,
            TelemetryAndBackgroundController.parseMemAvailableMb(sequenceOf("MemTotal: 1000 kB", "MemAvailable: bad"))
        )
    }

    @Test
    fun powerControllerFailClosedTripsOnMissingOrOutOfBoundsReadingsWhenActive() {
        assertFalse(PowerController.shouldTripChargeStopFailClosed(false, -1, Float.NaN, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, -1, 35.0f, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, 105, 35.0f, 20, 48.0f))
        assertTrue(PowerController.shouldTripChargeStopFailClosed(true, 20, 35.0f, 20, 48.0f))
        assertFalse(PowerController.shouldTripChargeStopFailClosed(true, 60, Float.NaN, 20, 48.0f))
        assertFalse(PowerController.shouldTripChargeStopFailClosed(true, 60, 0.0f, 20, 48.0f))
        assertFalse(PowerController.shouldTripChargeStopFailClosed(true, 60, 48.0f, 20, 48.0f))
        assertFalse(PowerController.shouldTripChargeStopFailClosed(true, 60, 42.5f, 20, 48.0f))
    }

    @Test
    fun rustEngineBridgeGuardStopSnippetVerifiesNumericPidAndCmdline() {
        val snippet = RustEngineBridge.buildStopOldGuardPidSnippet("/data/adb/agate")
        assertTrue(snippet.contains("'/data/adb/agate/guard.pid'"))
        assertTrue(snippet.contains("''|*[!0-9]*"))
        assertTrue(snippet.contains("-gt 1"))
        assertTrue(snippet.contains("/proc/\$OLD_PID/cmdline"))
        assertTrue(snippet.contains("*gamespace_cli*guard-daemon*"))
        assertTrue(snippet.contains("kill -TERM"))
    }

    @Test
    fun touchTuningControlsSnapToRangeGuardsNonFiniteAndBounds() {
        val range = 1..5
        assertEquals(1, snapToRange(Float.NaN, range))
        assertEquals(1, snapToRange(Float.POSITIVE_INFINITY, range))
        assertEquals(1, snapToRange(Float.NEGATIVE_INFINITY, range))
        assertEquals(1, snapToRange(-0.5f, range))
        assertEquals(1, snapToRange(0f, range))
        assertEquals(3, snapToRange(0.5f, range))
        assertEquals(5, snapToRange(1f, range))
        assertEquals(5, snapToRange(2f, range))
    }

    @Test
    fun touchOverlayManagerSafeNormToPxGuardsNonFiniteAndBounds() {
        assertEquals(1200, TouchOverlayManager.safeNormToPx(0.5f, 2400))
        assertEquals(0, TouchOverlayManager.safeNormToPx(-0.3f, 2400))
        assertEquals(2400, TouchOverlayManager.safeNormToPx(1.5f, 2400))
        assertEquals(528, TouchOverlayManager.safeNormToPx(Float.NaN, 2400, fallbackNorm = 0.22f))
        assertEquals(840, TouchOverlayManager.safeNormToPx(Float.POSITIVE_INFINITY, 2400, fallbackNorm = 0.35f))
        assertEquals(0, TouchOverlayManager.safeNormToPx(0.5f, -100))
        assertEquals(0, TouchOverlayManager.safeNormToPx(Float.NaN, 0))
    }

    @Test
    fun sidebarSliderComputeSliderValueGuardsNonFiniteAndZeroWidth() {
        val range = 0.05f..1.0f
        assertEquals(0.05f, computeSliderValue(Float.NaN, 200f, range), 0.0001f)
        assertEquals(0.05f, computeSliderValue(Float.POSITIVE_INFINITY, 200f, range), 0.0001f)
        assertEquals(0.05f, computeSliderValue(100f, 0f, range), 0.0001f)
        assertEquals(0.05f, computeSliderValue(100f, -50f, range), 0.0001f)
        assertEquals(0.05f, computeSliderValue(100f, Float.NaN, range), 0.0001f)
        assertEquals(0.525f, computeSliderValue(100f, 200f, range), 0.0001f)
        assertEquals(1.0f, computeSliderValue(400f, 200f, range), 0.0001f)
        assertEquals(0.05f, computeSliderValue(-20f, 200f, range), 0.0001f)
    }

    @Test
    fun appIconComputeCappedDimensionsHandlesIntrinsiclessAndOversizedIcons() {
        assertEquals(128 to 128, computeCappedIconDimensions(-1, -1))
        assertEquals(128 to 64, computeCappedIconDimensions(0, 64))
        assertEquals(128 to 64, computeCappedIconDimensions(512, 256))
        assertEquals(96 to 96, computeCappedIconDimensions(96, 96))
    }

    @Test
    fun sidebarToolsHasAmStartSucceededRejectsErrorsAndExceptions() {
        assertTrue(
            SidebarToolsController.hasAmStartSucceeded(
                listOf("Starting: Intent { cmp=com.example.app/.MainActivity }")
            )
        )
        assertFalse(SidebarToolsController.hasAmStartSucceeded(emptyList()))
        assertFalse(
            SidebarToolsController.hasAmStartSucceeded(
                listOf("Error type 3", "Error: Activity class {com.example/.Bad} does not exist.")
            )
        )
        assertFalse(
            SidebarToolsController.hasAmStartSucceeded(
                listOf(
                    "Starting: Intent { cmp=com.example.app/.MainActivity }",
                    "Exception occurred while executing 'start':"
                )
            )
        )
        assertFalse(
            SidebarToolsController.hasAmStartSucceeded(
                listOf(
                    "Starting: Intent { cmp=com.example.app/.MainActivity }",
                    "java.lang.SecurityException: Permission Denial"
                )
            )
        )
    }

    @Test
    fun rustEngineBridgePrepareStateDirGroupsCleanupSoDirErrorsFail() {
        val cmd = RustEngineBridge.buildPrepareStateDirCommand("/data/adb/agate")
        assertTrue(cmd.contains("mkdir -p '/data/adb/agate'"))
        assertTrue(cmd.contains("chmod 700 '/data/adb/agate'"))
        assertTrue(cmd.contains("chown 0:0 '/data/adb/agate'"))
        assertTrue(cmd.contains("&& (rm -f '/data/adb/agate/gamespace_cli' '/data/adb/agate/gamespace_guard' 2>/dev/null || true)"))
    }

    @Test
    fun kernelTunerSanitizeRefreshRateAllowsOnly60_90_120() {
        assertEquals(60, KernelTuner.sanitizeRefreshRate(60))
        assertEquals(90, KernelTuner.sanitizeRefreshRate(90))
        assertEquals(120, KernelTuner.sanitizeRefreshRate(120))
        assertEquals(120, KernelTuner.sanitizeRefreshRate(0))
        assertEquals(120, KernelTuner.sanitizeRefreshRate(-1))
        assertEquals(120, KernelTuner.sanitizeRefreshRate(144))
        assertEquals(120, KernelTuner.sanitizeRefreshRate(240))
    }

    @Test
    fun detachedGuardManagerConvertsExplicitUnitsWithoutHeuristicAmbiguity() {
        assertEquals(48.0f, DetachedGuardManager.deciCToCelsius(480), 0.001f)
        assertEquals(45.0f, DetachedGuardManager.deciCToCelsius(450), 0.001f)
        assertEquals(55.0f, DetachedGuardManager.deciCToCelsius(550), 0.001f)
        assertEquals(85.0f, DetachedGuardManager.milliCToCelsius(85000), 0.001f)
        assertEquals(78.0f, DetachedGuardManager.milliCToCelsius(78000), 0.001f)
        assertEquals(95.0f, DetachedGuardManager.milliCToCelsius(95000), 0.001f)
    }

    @Test
    fun extractLastJsonLineAndReconcileParserIgnoreLeadingNoise() {
        assertEquals(
            """{"reverted":true}""",
            RustEngineBridge.extractLastJsonLine(
                listOf("WARNING: linker noise", "Deleted 2 rows", """  {"reverted":true}  """)
            )
        )
        assertEquals(
            """{"reverted":true}""",
            RustEngineBridge.extractLastJsonLine(listOf("""Deleted 2 rows{"reverted":true}"""))
        )
        assertNull(RustEngineBridge.extractLastJsonLine(listOf("plain text only", "")))

        assertTrue(KernelTuner.parseReconcileReverted(listOf("Deleted 1 rows", """{"reverted":true}""")))
        assertFalse(KernelTuner.parseReconcileReverted(listOf("""{"reverted":false}""")))
        assertFalse(KernelTuner.parseReconcileReverted(listOf("not json")))
    }

    @Test
    fun kernelTunerBuildsExpectedApplyJsonPayloadsAcrossModesAndLocales() {
        val originalLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val extreme = KernelTuner.buildApplyJsonPayload(
                enableCpuLock = true,
                touchProfile = TouchProfile(isCustom = true, gameMode = 1, tapSensitivity = 5, edgeFilter = 2),
                enableBypassCharging = true,
                enableThermalBypass = true,
                enableFpsgoBypass = true,
                perfLevel = "EXTREME",
                refreshRate = 90,
                panelOrientation = 3,
                batteryFloor = 5,
                maxBatTempC = 99.0f
            )
            assertEquals("Extreme", extreme.getString("level"))
            assertTrue(extreme.getBoolean("thermal_bypass"))
            assertTrue(extreme.getBoolean("fpsgo_off"))
            assertTrue(extreme.getBoolean("charge_stop"))
            assertTrue(extreme.getBoolean("touch_boost"))
            assertEquals(90, extreme.getInt("target_refresh_rate"))
            assertEquals(10, extreme.getInt("battery_floor_percent"))
            assertEquals(55.0, extreme.getDouble("max_battery_temp_c"), 0.01)
            val tp = extreme.getJSONObject("touch_preset")
            assertEquals("Custom", tp.getString("name"))
            assertTrue(tp.getBoolean("game_mode"))
            assertEquals(5, tp.getInt("tap_sensitivity"))
            assertEquals(2, tp.getInt("edge_filter"))
            assertEquals(3, tp.getInt("panel_orientation"))

            val eco = KernelTuner.buildApplyJsonPayload(
                enableCpuLock = true,
                touchProfile = TouchProfile(isCustom = true, gameMode = 0),
                enableBypassCharging = true,
                enableThermalBypass = true,
                enableFpsgoBypass = true,
                perfLevel = "powersave",
                refreshRate = 144,
                panelOrientation = 9,
                batteryFloor = 25,
                maxBatTempC = Float.NaN
            )
            assertEquals("BatterySaver", eco.getString("level"))
            assertFalse(eco.getBoolean("thermal_bypass"))
            assertFalse(eco.getBoolean("fpsgo_off"))
            assertFalse(eco.getBoolean("charge_stop"))
            assertFalse(eco.getBoolean("touch_boost"))
            assertEquals(120, eco.getInt("target_refresh_rate"))
            assertEquals(48.0, eco.getDouble("max_battery_temp_c"), 0.01)
            assertFalse(eco.getJSONObject("touch_preset").getBoolean("game_mode"))
            assertEquals(3, eco.getJSONObject("touch_preset").getInt("panel_orientation"))

            val downgraded = KernelTuner.buildApplyJsonPayload(
                enableCpuLock = false,
                touchProfile = TouchProfile.defaultProfile(),
                enableBypassCharging = false,
                enableThermalBypass = false,
                enableFpsgoBypass = false,
                perfLevel = "extreme",
                refreshRate = 60,
                panelOrientation = 1,
                batteryFloor = 20,
                maxBatTempC = 48.0f
            )
            assertEquals("Balanced", downgraded.getString("level"))
        } finally {
            Locale.setDefault(originalLocale)
        }
    }

    @Test
    fun powerControllerShouldTripFromStatusJsonHandlesNullAndThresholds() {
        assertTrue(PowerController.shouldTripFromStatusJson(null, 20, 48.0f))
        assertFalse(
            PowerController.shouldTripFromStatusJson(
                JSONObject("""{"batteryPct":65,"batTempC":39.5,"chargeStop":true}"""),
                20,
                48.0f
            )
        )
        assertTrue(
            PowerController.shouldTripFromStatusJson(
                JSONObject("""{"batteryPct":20,"batTempC":39.5,"chargeStop":true}"""),
                20,
                48.0f
            )
        )
        assertFalse(
            PowerController.shouldTripFromStatusJson(
                JSONObject("""{"batteryPct":80,"batTempC":48.2,"chargeStop":true}"""),
                20,
                48.0f
            )
        )
        assertFalse(
            PowerController.shouldTripFromStatusJson(
                JSONObject("""{"batteryPct":12,"batTempC":52.0,"chargeStop":false}"""),
                20,
                48.0f
            )
        )
    }

    @Test
    fun sidebarToolsResolvesBrightnessRangeAndVerifiesScreenRecordCmdline() {
        assertEquals(4095, SidebarToolsController.resolveMaxBrightness(4095, 255, 1200))
        assertEquals(2047, SidebarToolsController.resolveMaxBrightness(null, 2047, 100))
        assertEquals(4095, SidebarToolsController.resolveMaxBrightness(null, null, 1800))
        assertEquals(16383, SidebarToolsController.resolveMaxBrightness(null, null, 8000))
        assertEquals(255, SidebarToolsController.resolveMaxBrightness(null, null, 180))
        assertEquals(255, SidebarToolsController.resolveMaxBrightness(0, -1, null))

        assertTrue(SidebarToolsController.isVerifiedScreenRecordCmdline("/system/bin/screenrecord --bit-rate 12000000 /tmp/a.mp4"))
        assertTrue(SidebarToolsController.isVerifiedScreenRecordCmdline("screenrecord /tmp/a.mp4"))
        assertFalse(SidebarToolsController.isVerifiedScreenRecordCmdline("sh -c screenrecord /tmp/a.mp4"))
        assertFalse(SidebarToolsController.isVerifiedScreenRecordCmdline("/system/bin/myscreenrecord"))
        assertFalse(SidebarToolsController.isVerifiedScreenRecordCmdline("   "))
    }

    @Test
    fun telemetryRestoreSettingCommandRestoresPriorValueOrDeletesWhenUnset() {
        assertEquals(
            "settings put global usage_and_diagnostics_enabled '1' 2>/dev/null",
            TelemetryAndBackgroundController.buildRestoreSettingCommand("global", "usage_and_diagnostics_enabled", "1")
        )
        assertEquals(
            "settings delete global usage_and_diagnostics_enabled 2>/dev/null",
            TelemetryAndBackgroundController.buildRestoreSettingCommand("global", "usage_and_diagnostics_enabled", "__UNSET__")
        )
        assertEquals(
            "settings delete secure send_action_app_error 2>/dev/null",
            TelemetryAndBackgroundController.buildRestoreSettingCommand("secure", "send_action_app_error", "null")
        )
        assertEquals(
            "settings delete secure send_action_app_error 2>/dev/null",
            TelemetryAndBackgroundController.buildRestoreSettingCommand("secure", "send_action_app_error", null)
        )
    }

    @Test
    fun rustEngineBridgeGuardAliveCheckExcludesOldPidsAndSupportsProcessScan() {
        val snippet = RustEngineBridge.buildStopOldGuardPidSnippet("/data/adb/agate")
        assertTrue(snippet.contains("OLD_PID=\$OLD_PID"))

        val verifyNewCmd = RustEngineBridge.buildCheckGuardAliveCommand(
            expectedPid = 4321,
            excludePids = setOf(1111, 2222),
            includeProcessScan = false,
            agateDir = "/data/adb/agate"
        )
        assertTrue(verifyNewCmd.contains("4321"))
        assertTrue(verifyNewCmd.contains("case \" 1111 2222 \" in *\" \$P \"*) continue ;; esac;"))
        assertFalse(verifyNewCmd.contains("pgrep"))

        val waitOldCmd = RustEngineBridge.buildCheckGuardAliveCommand(
            expectedPid = null,
            excludePids = emptySet(),
            includeProcessScan = true,
            agateDir = "/data/adb/agate"
        )
        assertTrue(waitOldCmd.contains("pgrep -f"))
        assertTrue(waitOldCmd.contains("'/data/adb/agate/guard.pid'"))
    }

    @Test
    fun kernelTunerInlinedMethodsAndCliPathResolutionFailSafeWithoutRootOrBinary() {
        val libDir = tempFolder.newFolder("native_libs")
        val fakeCtx = object : ContextWrapper(null) {
            private val info = ApplicationInfo().apply {
                nativeLibraryDir = libDir.absolutePath
            }
            override fun getApplicationContext(): Context = this
            override fun getApplicationInfo(): ApplicationInfo = info
        }

        // Missing libgamespace_cli.so resolves null and causes snapshot/restore helpers to fail closed cleanly.
        assertNull(RustEngineBridge.resolveCliPath(fakeCtx))
        KernelTuner.setAppContext(fakeCtx)
        assertSame(fakeCtx, KernelTuner.getAppContextOrNull())

        val tuner = KernelTuner()
        assertFalse(KernelTuner.ensureSnapshot(fakeCtx))
        assertFalse(KernelTuner.restoreAllToStock(fakeCtx))
        assertFalse(tuner.restoreDefaultGovernor(fakeCtx))
        assertFalse(tuner.restoreThermalDefaults(fakeCtx))
        assertFalse(tuner.restoreDefaultMode(fakeCtx))

        // Present libgamespace_cli.so resolves exact path while root-gated exec still returns false on JVM.
        val dummyCli = File(libDir, "libgamespace_cli.so").apply { writeText("elf-stub") }
        assertEquals(dummyCli.absolutePath, RustEngineBridge.resolveCliPath(fakeCtx))
        assertFalse(KernelTuner.ensureSnapshot(fakeCtx))
        assertFalse(KernelTuner.restoreAllToStock(fakeCtx))
        assertFalse(tuner.restoreDefaultGovernor(fakeCtx))
        assertFalse(tuner.restoreThermalDefaults(fakeCtx))
    }
}
