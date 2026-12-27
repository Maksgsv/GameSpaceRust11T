package com.agate.gamebooster.nativecore

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Primary JNI bridge to the Rust-first core (`gamespace-jni` / `libgamespace_agate.so`).
 * Every native function is panic-safe (`catch_unwind`) in Rust.
 */
object RustCore {
    private const val TAG = "RustCore"

    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    private var bootstrapped: Boolean = false

    init {
        isLoaded = try {
            System.loadLibrary("gamespace_agate")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load libgamespace_agate.so: ${t.message}")
            false
        }
    }

    fun ensureBootstrapped(context: Context, isDebuggable: Boolean = false): Boolean {
        if (!isLoaded) return false
        if (bootstrapped) return true
        synchronized(this) {
            if (bootstrapped) return true
            val appCtx = context.applicationContext ?: context
            val nativeDir = appCtx.applicationInfo?.nativeLibraryDir ?: ""
            val filesDir = appCtx.filesDir?.absolutePath ?: ""
            val logBase = appCtx.getExternalFilesDir(null) ?: appCtx.filesDir
            val logDir = logBase?.let { File(it, "logs").absolutePath } ?: ""
            val ok = nativeBootstrap(nativeDir, filesDir, logDir, isDebuggable)
            if (ok) bootstrapped = true
            return ok
        }
    }

    fun bootstrapForTest(nativeLibDir: String, filesDir: String, logDir: String, isDebuggable: Boolean = true): Boolean {
        if (!isLoaded) return false
        bootstrapped = nativeBootstrap(nativeLibDir, filesDir, logDir, isDebuggable)
        return bootstrapped
    }

    fun jsonArrayToStringList(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(rawJson)
            List(arr.length()) { idx -> arr.optString(idx, "") }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun stringListToJsonArray(items: List<String>): String {
        val arr = JSONArray()
        for (item in items) arr.put(item)
        return arr.toString()
    }

    fun parseJsonObjectOrNull(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        return try {
            JSONObject(raw)
        } catch (_: Exception) {
            null
        }
    }

    // --- Bootstrap & Root Shell ---
    @JvmStatic external fun nativeBootstrap(nativeLibDir: String, filesDir: String, logDir: String, isDebuggable: Boolean): Boolean
    @JvmStatic external fun nativeRootRequestSync(): Boolean
    @JvmStatic external fun nativeRootIsGranted(): Boolean
    @JvmStatic external fun nativeRootStatusCode(): Int
    @JvmStatic external fun nativeRootQuoteArg(arg: String): String
    @JvmStatic external fun nativeRootExecute(cmd: String): Boolean
    @JvmStatic external fun nativeRootReadCommand(cmd: String): String
    @JvmStatic external fun nativeRootExecuteLinesJson(cmd: String): String
    @JvmStatic external fun nativeRootExecuteMergedJson(cmd: String): String
    @JvmStatic external fun nativeUsageResolveUserId(uid: Int): Int
    @JvmStatic external fun nativeUsageBuildSetupCmd(pkg: String, userId: Int): String
    @JvmStatic external fun nativeUsageEnsurePermissions(pkg: String, userId: Int, force: Boolean): Boolean

    // --- Config & Models ---
    @JvmStatic external fun nativeConfigSnapshotJson(): String
    @JvmStatic external fun nativeConfigBuildAppEntriesJson(requestJson: String): String
    @JvmStatic external fun nativeConfigUpdateJson(patchJson: String): Boolean
    @JvmStatic external fun nativeConfigImportLegacyJson(legacyJson: String): Boolean
    @JvmStatic external fun nativeConfigEnabledGamesJson(): String
    /** Null checks for any eligible package, a name checks one package. */
    @JvmStatic external fun nativeConfigHasAutoTarget(pkg: String?): Boolean
    @JvmStatic external fun nativeConfigTouchProfilesJson(pkgsJson: String): String
    @JvmStatic external fun nativeConfigSetGameEnabled(pkg: String, enabled: Boolean): Boolean
    @JvmStatic external fun nativeConfigRemoveGamesJson(pkgsJson: String): Boolean
    @JvmStatic external fun nativeConfigSetEnabledGamesJson(pkgsJson: String): Boolean
    @JvmStatic external fun nativeConfigSaveGameProfileJson(pkg: String, patchJson: String): Boolean
    @JvmStatic external fun nativeConfigSetActiveSession(pkg: String, manual: Boolean, atMs: Long, elapsedMs: Long): Boolean
    @JvmStatic external fun nativeConfigClearActiveSession(): Boolean
    @JvmStatic external fun nativeConfigGetActiveSessionPackage(maxAgeMs: Long, nowWallMs: Long, nowElapsedMs: Long): String
    @JvmStatic external fun nativeConfigIsActiveSessionValid(
        savedBoot: String,
        currentBoot: String,
        savedElapsed: Long,
        currentElapsed: Long,
        savedWall: Long,
        currentWall: Long,
        maxAgeMs: Long
    ): Boolean
    @JvmStatic external fun nativeConfigNormalizePerfLevel(raw: String, fallback: String): String
    @JvmStatic external fun nativeConfigNormalizeRefreshRate(hz: Int): Int
    @JvmStatic external fun nativeConfigNormalizeSaturation(level: Float): Float
    @JvmStatic external fun nativeConfigGetGameSaturation(pkg: String): Float
    @JvmStatic external fun nativeConfigSetGameSaturation(pkg: String, level: Float): Boolean
    @JvmStatic external fun nativeConfigGetCrosshairJson(): String
    @JvmStatic external fun nativeConfigSetCrosshairJson(json: String): Boolean
    @JvmStatic external fun nativeConfigGetRightPanelToolsJson(): String
    @JvmStatic external fun nativeConfigSetRightPanelToolsJson(json: String): Boolean
    @JvmStatic external fun nativeConfigResetRightPanelToolsJson(): String
    @JvmStatic external fun nativeConfigNormalizeSidebarEdge(raw: String): String
    @JvmStatic external fun nativeConfigSanitizeHandleY(raw: Float): Float
    @JvmStatic external fun nativeConfigParseColorPaletteMode(raw: String, sdkInt: Int): String
    @JvmStatic external fun nativeConfigTouchProfileEffectiveJson(profileJson: String): String
    @JvmStatic external fun nativeConfigTouchProfileSummary(profileJson: String): String
    @JvmStatic external fun nativeConfigFormatFeatureSummary(appJson: String): String
    @JvmStatic external fun nativeUiComputeCappedIconDims(intrinsicW: Int, intrinsicH: Int, maxPx: Int): Long
    @JvmStatic external fun nativeUiSnapToRange(rawFraction: Float, minVal: Int, maxVal: Int): Int
    @JvmStatic external fun nativeUiComputeSliderValue(posX: Float, widthPx: Float, rangeStart: Float, rangeEnd: Float): Float

    // --- Engine / Kernel / Power / Guard / Diagnostics / Sidebar Tools ---
    @JvmStatic external fun nativeEngineResolveCliPath(): String
    @JvmStatic external fun nativeEngineEnsureBinariesReady(): Boolean
    @JvmStatic external fun nativeEngineExecCliJson(argsJson: String): Boolean
    @JvmStatic external fun nativeEngineExecCliOutputJson(argsJson: String): String
    @JvmStatic external fun nativeEngineStatusJson(): String
    @JvmStatic external fun nativeEngineBuildApplyJson(reqJson: String): String
    @JvmStatic external fun nativeEngineApplyProfile(reqJson: String): Boolean
    @JvmStatic external fun nativeEngineRestoreDefaultMode(): Boolean
    @JvmStatic external fun nativeEngineRestoreDefaultGovernor(): Boolean
    @JvmStatic external fun nativeEngineEnsureSnapshot(): Boolean
    @JvmStatic external fun nativeEngineRestoreAllToStock(): Boolean
    @JvmStatic external fun nativeEngineSetRefreshRate(hz: Int): Boolean
    @JvmStatic external fun nativeKernelSetDisplaySaturation(level: Float): Boolean
    @JvmStatic external fun nativeEngineSetThermalDisabled(disabled: Boolean): Boolean
    @JvmStatic external fun nativeEngineReconcileStartup(activeGame: Boolean): Boolean
    @JvmStatic external fun nativeEngineApplyTouchProfile(profileJson: String, orientation: Int): Boolean
    @JvmStatic external fun nativeEngineSetPanelOrientation(orientation: Int): Boolean
    @JvmStatic external fun nativeEngineFormatOrientationLabel(orientation: Int): String
    @JvmStatic external fun nativeEngineStartGuard(appPid: Int, floor: Int, batTempC: Float, socTempC: Float, gamePkg: String, graceSecs: Int): Boolean
    @JvmStatic external fun nativeEngineTouchGuardHeartbeat(): Boolean
    @JvmStatic external fun nativeEngineStopGuard(): Boolean

    @JvmStatic external fun nativePowerSetBypassCharging(enable: Boolean, floor: Int, maxBatTempC: Float): Boolean
    @JvmStatic external fun nativePowerRestoreNormalCharging(): Boolean
    @JvmStatic external fun nativePowerCheckAndEnforceFloor(floor: Int, maxBatTempC: Float, prefetchedJson: String, hasPrefetched: Boolean): Boolean
    @JvmStatic external fun nativePowerIsBypassActive(): Boolean
    @JvmStatic external fun nativePowerGetBatteryCapacity(): Int
    @JvmStatic external fun nativePowerShouldTripFromStatusJson(statusJson: String, floor: Int, maxBatTempC: Float): Boolean

    @JvmStatic external fun nativeDiagnosticsDisableTelemetry(): Boolean
    @JvmStatic external fun nativeDiagnosticsRestoreTelemetry(): Boolean
    @JvmStatic external fun nativeDiagnosticsRepairLegacyJson(): String
    @JvmStatic external fun nativeDiagnosticsVerifyJson(): String
    @JvmStatic external fun nativeDiagnosticsAvailableRamMb(): Long
    @JvmStatic external fun nativeDiagnosticsClearBackgroundJson(): String

    @JvmStatic external fun nativeSidebarReadBrightness(resourceMax: Int): Float
    @JvmStatic external fun nativeSidebarSetBrightness(fraction: Float, resourceMax: Int): Boolean
    @JvmStatic external fun nativeSidebarResolveMaxBrightness(sysfsMax: Int, resourceMax: Int, currentRaw: Int): Int
    @JvmStatic external fun nativeSidebarIsDndEnabled(): Boolean
    @JvmStatic external fun nativeSidebarSetDndEnabled(enable: Boolean): Boolean
    @JvmStatic external fun nativeSidebarCaptureScreenshot(dirPath: String): String
    @JvmStatic external fun nativeSidebarStartScreenRecord(dirPath: String): String
    @JvmStatic external fun nativeSidebarStartScreenRecordWithApp(dirPath: String, apkPath: String, activePkg: String): String
    @JvmStatic external fun nativeSidebarStopScreenRecord(): String
    @JvmStatic external fun nativeSidebarCheckScreenRecordJson(): String
    @JvmStatic external fun nativeSidebarPrepareMultiWindow(): Boolean
    @JvmStatic external fun nativeSidebarRestoreMultiWindow(): Boolean
    @JvmStatic external fun nativeSidebarLaunchFreeform(component: String): Boolean
    @JvmStatic external fun nativeSidebarRestoreSessionOverrides(): Boolean

    // --- Telemetry & Detector ---
    @JvmStatic external fun nativeTelemetryCollectJson(activePkg: String, sessionTbApplied: Boolean, tbTripped: Boolean, screenInteractive: Boolean): String
    @JvmStatic external fun nativeDetectorIsIgnoredPkg(pkg: String): Boolean
    @JvmStatic external fun nativeDetectorComputeWindowStart(lastTs: Long, nowMs: Long): Long
    @JvmStatic external fun nativeDetectorSelectLatestEventJson(eventsJson: String, lastTs: Long): String
    @JvmStatic external fun nativeDetectorProcCheckJson(pkgsJson: String): String
    @JvmStatic external fun nativeDetectorParseProcCheckJson(linesJson: String): String
    @JvmStatic external fun nativeDetectorIsPackageVisible(pkg: String): Boolean
    @JvmStatic external fun nativeDetectorIsThermalValid(tempC: Float): Boolean
    @JvmStatic external fun nativeDetectorIsThermalExceeded(tempC: Float, thresholdC: Float): Boolean

    // --- Gyro ---
    @JvmStatic external fun nativeGyroOnSample(timestampNs: Long): Int
    @JvmStatic external fun nativeGyroResetEstimator()

    // --- Macro DSL, Mapping Store & Native TouchEngine ---
    @JvmStatic external fun nativeMacroParseJson(script: String): String
    @JvmStatic external fun nativeMacroParseWithOverlayJson(script: String, screenW: Int, screenH: Int): String
    @JvmStatic external fun nativeMacroExtractVisualOverlayJson(script: String, screenW: Int, screenH: Int): String
    @JvmStatic external fun nativeMappingHasSavedStore(pkg: String): Boolean
    @JvmStatic external fun nativeMappingLoadStoreJson(pkg: String): String
    @JvmStatic external fun nativeMappingSaveStoreJson(storeJson: String): Boolean
    @JvmStatic external fun nativeMappingSaveNodesJson(pkg: String, profileId: String, nodesJson: String, baseW: Int, baseH: Int, activate: Boolean): String
    @JvmStatic external fun nativeMappingCreateProfileJson(pkg: String, name: String, baseW: Int, baseH: Int): String
    @JvmStatic external fun nativeMappingRenameProfileJson(pkg: String, profileId: String, newName: String): String
    @JvmStatic external fun nativeMappingSelectActiveProfileJson(pkg: String, profileId: String): String
    @JvmStatic external fun nativeMappingDeleteProfileJson(pkg: String, profileId: String): String
    @JvmStatic external fun nativeMappingSanitizeLoopCount(raw: String): Int
    @JvmStatic external fun nativeMappingClampCoordPx(value: Int, boundPx: Int): Int
    @JvmStatic external fun nativeMappingOffsetCoordPx(base: Int, delta: Int, boundPx: Int): Int
    @JvmStatic external fun nativeMappingSafeNormToPx(norm: Float, bound: Int, fallback: Float): Int
    @JvmStatic external fun nativeMappingSafeNormToCoordPx(norm: Float, bound: Int, fallback: Float): Int
    @JvmStatic external fun nativeMappingComputeNextNodeCounter(labelsJson: String): Int

    @JvmStatic external fun nativeTouchEnginePrepare()
    @JvmStatic external fun nativeTouchEngineUpdateBounds(screenW: Int, screenH: Int, rotation: Int, profileW: Int, profileH: Int)
    @JvmStatic external fun nativeTouchEngineOnTriggerTouch(nodeJson: String, actionMasked: Int)
    @JvmStatic external fun nativeTouchEnginePause()
    @JvmStatic external fun nativeTouchEngineCancelAll()
    @JvmStatic external fun nativeTouchEngineShutdown()
    @JvmStatic external fun nativeTouchEngineLastError(): String
    @JvmStatic external fun nativeTouchEngineActiveSlotCount(): Int
    @JvmStatic external fun nativeTouchEngineIsPaused(): Boolean

    // --- Rotating Live Logger ---
    @JvmStatic external fun nativeLoggerInit(logDir: String, enabled: Boolean)
    @JvmStatic external fun nativeLoggerSetEnabled(enabled: Boolean): Boolean
    @JvmStatic external fun nativeLoggerIsEnabled(): Boolean
    @JvmStatic external fun nativeLoggerRevision(): Long
    @JvmStatic external fun nativeLoggerAppend(level: String, tag: String, msg: String, force: Boolean)
    @JvmStatic external fun nativeLoggerReadTailJson(maxLines: Int): String
    @JvmStatic external fun nativeLoggerTotalBytes(): Long
    @JvmStatic external fun nativeLoggerClear()
    @JvmStatic external fun nativeLoggerWriteCrash(header: String, stacktrace: String): String
    @JvmStatic external fun nativeLoggerCaptureBundle(header: String, exitReasons: String): String
    @JvmStatic external fun nativeLoggerExitReasonName(reason: Int): String
}
