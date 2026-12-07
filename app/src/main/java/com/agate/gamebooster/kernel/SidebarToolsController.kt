package com.agate.gamebooster.kernel

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.SystemClock
import android.util.Log
import com.agate.gamebooster.root.RootManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

object SidebarToolsController {

    private const val TAG = "SidebarToolsController"
    private const val RECORDING_SIGINT_POLL_ATTEMPTS = 14
    private const val RECORDING_SIGTERM_POLL_ATTEMPTS = 4
    private const val RECORDING_POLL_SLICE_MS = 150L
    private const val RECORDING_MAX_DURATION_MS = 180_000L

    private val recordLock = Any()
    private val overridesLock = Any()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    @Volatile
    private var activeRecordingPath: String? = null

    @Volatile
    private var activeRecordingPid: Int = -1

    @Volatile
    private var activeRecordingStartedUptimeMs: Long = 0L

    @Volatile
    private var savedVolumeBeforeMute: Int = -1

    @Volatile
    private var cachedMaxBrightness: Int? = null

    // Captured pre-session values for settings modified via quick tools (null = untouched).
    private var savedBrightnessMode: String? = null
    private var hasBrightnessOverride: Boolean = false
    private var savedZenMode: String? = null
    private var hasDndOverride: Boolean = false
    private var savedFreeformSupport: String? = null
    private var savedForceResizable: String? = null
    private var hasFreeformOverride: Boolean = false

    @Suppress("DEPRECATION")
    private fun screenshotDirPath(): String =
        File(Environment.getExternalStorageDirectory(), "Pictures/Screenshots").path

    @Suppress("DEPRECATION")
    private fun recordingDirPath(): String =
        File(Environment.getExternalStorageDirectory(), "Movies/GameSpace").path

    data class SystemToolsSnapshot(
        val brightnessFraction: Float = 0.7f,
        val volumeFraction: Float = 0.5f,
        val isDndEnabled: Boolean = false,
        val isMuted: Boolean = false,
        val isRecording: Boolean = false
    )

    internal fun resolveMaxBrightness(
        sysfsMax: Int?,
        resourceMax: Int?,
        currentRaw: Int?
    ): Int {
        if (sysfsMax != null && sysfsMax in 255..65535) return sysfsMax
        if (resourceMax != null && resourceMax in 255..65535) return resourceMax
        if (currentRaw != null && currentRaw > 255) {
            return when {
                currentRaw <= 4095 -> 4095
                currentRaw <= 16383 -> 16383
                else -> 65535
            }
        }
        return 255
    }

    internal fun isVerifiedScreenRecordCmdline(cmdline: String): Boolean {
        val normalized = cmdline.trim()
        if (normalized.isEmpty()) return false
        val firstToken = normalized.substringBefore(' ')
        return firstToken == "screenrecord" || firstToken.endsWith("/screenrecord")
    }

    @SuppressLint("DiscouragedApi")
    private fun readResourceMaxBrightness(context: Context?): Int? {
        if (context == null) return null
        return try {
            val res = context.applicationContext.resources
            val id = res.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            if (id != 0) res.getInteger(id).takeIf { it in 255..65535 } else null
        } catch (_: Exception) {
            null
        }
    }

    private fun detectMaxBrightness(context: Context?, currentRaw: Int?): Int {
        val existing = cachedMaxBrightness
        if (existing != null && (currentRaw == null || currentRaw <= existing)) {
            return existing
        }
        val sysfsMax = RootManager.readCommand(
            "for p in /sys/class/leds/lcd-backlight/max_brightness /sys/class/backlight/*/max_brightness; do " +
                "if [ -r \"\$p\" ]; then cat \"\$p\" 2>/dev/null; break; fi; done"
        ).toIntOrNull()
        val resMax = readResourceMaxBrightness(context ?: KernelTuner.getAppContextOrNull())
        val resolved = resolveMaxBrightness(sysfsMax, resMax, currentRaw)
        cachedMaxBrightness = resolved
        return resolved
    }

    fun readSnapshot(context: Context): SystemToolsSnapshot {
        val brightness = readBrightnessFraction(context)
        val volume = readVolumeFraction(context)
        val dnd = isDndEnabled()
        val muted = isMediaMuted(context)
        val recRunning = checkScreenRecordRunning(context)
        _isRecording.value = recRunning
        return SystemToolsSnapshot(
            brightnessFraction = brightness,
            volumeFraction = volume,
            isDndEnabled = dnd,
            isMuted = muted,
            isRecording = recRunning
        )
    }

    fun readBrightnessFraction(context: Context? = null): Float {
        val raw = RootManager.executeAndGetOutput("settings get system screen_brightness 2>/dev/null")
            .firstOrNull()?.trim()?.toIntOrNull()
        val maxVal = detectMaxBrightness(context, raw).coerceAtLeast(1)
        return if (raw != null && raw in 0..maxVal) {
            (raw.toFloat() / maxVal.toFloat()).coerceIn(0.05f, 1f)
        } else {
            0.7f
        }
    }

    fun setBrightnessFraction(fraction: Float, context: Context? = null) {
        if (!RootManager.isRootGranted()) return
        val safeFraction = if (fraction.isFinite()) fraction else 0.7f
        val clamped = safeFraction.coerceIn(0.05f, 1f)
        val maxVal = detectMaxBrightness(context, null).coerceAtLeast(255)
        val minVal = (maxVal * 0.05f).roundToInt().coerceAtLeast(1)
        val value = (clamped * maxVal.toFloat()).roundToInt().coerceIn(minVal, maxVal)
        synchronized(overridesLock) {
            if (!hasBrightnessOverride) {
                val curMode = RootManager.readCommand("settings get system screen_brightness_mode 2>/dev/null")
                savedBrightnessMode = curMode.ifEmpty { "null" }
                hasBrightnessOverride = true
            }
        }
        RootManager.execute(
            "settings put system screen_brightness_mode 0 2>/dev/null; settings put system screen_brightness $value 2>/dev/null"
        )
    }

    fun readVolumeFraction(context: Context): Float {
        return try {
            val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return 0.5f
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            (cur.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        } catch (_: Exception) {
            0.5f
        }
    }

    /**
     * Sets media volume fraction off the UI thread and returns `true` when the resulting integer
     * stream volume step is `0` (muted).
     */
    fun setVolumeFraction(context: Context, fraction: Float): Boolean {
        return try {
            val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val safeFraction = if (fraction.isFinite()) fraction else 0.5f
            val target = (safeFraction.coerceIn(0f, 1f) * max).roundToInt().coerceIn(0, max)
            if (target > 0) {
                savedVolumeBeforeMute = target
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            target == 0
        } catch (e: Exception) {
            Log.w(TAG, "Failed setting media volume: ${e.message}")
            isMediaMuted(context)
        }
    }

    fun isMediaMuted(context: Context): Boolean {
        return try {
            val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false
            audio.isStreamMute(AudioManager.STREAM_MUSIC) || audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        } catch (_: Exception) {
            false
        }
    }

    fun setMediaMuted(context: Context, mute: Boolean): Float {
        return try {
            val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return 0f
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            if (mute) {
                val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (cur > 0) savedVolumeBeforeMute = cur
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                0f
            } else {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                val restore = if (savedVolumeBeforeMute > 0) savedVolumeBeforeMute else (max / 2).coerceAtLeast(1)
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, restore.coerceIn(1, max), 0)
                (restore.toFloat() / max.toFloat()).coerceIn(0f, 1f)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed toggling mute: ${e.message}")
            readVolumeFraction(context)
        }
    }

    fun isDndEnabled(): Boolean {
        val zen = RootManager.executeAndGetOutput("settings get global zen_mode 2>/dev/null")
            .firstOrNull()?.trim()?.toIntOrNull() ?: 0
        return zen != 0
    }

    fun setDndEnabled(enable: Boolean) {
        if (!RootManager.isRootGranted()) return
        synchronized(overridesLock) {
            if (!hasDndOverride) {
                val curZen = RootManager.readCommand("settings get global zen_mode 2>/dev/null")
                savedZenMode = curZen.ifEmpty { "0" }
                hasDndOverride = true
            }
        }
        val cmd = if (enable) "cmd notification set_dnd on 2>/dev/null" else "cmd notification set_dnd off 2>/dev/null"
        RootManager.execute(cmd)
    }

    /**
     * Restores auto-brightness mode, DND, and freeform flags touched during the current session
     * back to their pre-session values.
     */
    fun restoreSessionToolOverrides() {
        val restoreBrightnessMode: String?
        val restoreZenMode: String?
        val restoreFreeform: String?
        val restoreResizable: String?
        synchronized(overridesLock) {
            restoreBrightnessMode = if (hasBrightnessOverride) savedBrightnessMode else null
            hasBrightnessOverride = false
            savedBrightnessMode = null

            restoreZenMode = if (hasDndOverride) savedZenMode else null
            hasDndOverride = false
            savedZenMode = null

            restoreFreeform = if (hasFreeformOverride) savedFreeformSupport else null
            restoreResizable = if (hasFreeformOverride) savedForceResizable else null
            hasFreeformOverride = false
            savedFreeformSupport = null
            savedForceResizable = null
        }

        val cmds = StringBuilder()
        if (restoreBrightnessMode != null) {
            if (restoreBrightnessMode == "null" || restoreBrightnessMode.isBlank()) {
                cmds.append("settings delete system screen_brightness_mode 2>/dev/null || true\n")
            } else {
                cmds.append(
                    "settings put system screen_brightness_mode ${RootManager.quoteShellArg(restoreBrightnessMode)} 2>/dev/null || true\n"
                )
            }
        }
        if (restoreZenMode != null) {
            val prevZenInt = restoreZenMode.toIntOrNull() ?: 0
            if (prevZenInt == 0) {
                cmds.append("cmd notification set_dnd off 2>/dev/null || true\n")
            } else {
                cmds.append("settings put global zen_mode $prevZenInt 2>/dev/null || true\n")
            }
        }
        if (restoreFreeform != null) {
            if (restoreFreeform == "null" || restoreFreeform.isBlank()) {
                cmds.append("settings delete global enable_freeform_support 2>/dev/null || true\n")
            } else {
                cmds.append(
                    "settings put global enable_freeform_support ${RootManager.quoteShellArg(restoreFreeform)} 2>/dev/null || true\n"
                )
            }
        }
        if (restoreResizable != null) {
            if (restoreResizable == "null" || restoreResizable.isBlank()) {
                cmds.append("settings delete global force_resizable_activities 2>/dev/null || true\n")
            } else {
                cmds.append(
                    "settings put global force_resizable_activities ${RootManager.quoteShellArg(restoreResizable)} 2>/dev/null || true\n"
                )
            }
        }
        if (cmds.isNotEmpty() && RootManager.isRootGranted()) {
            RootManager.execute(cmds.toString().trimEnd())
        }
    }

    fun captureCleanScreenshot(context: Context): String? {
        val dirPath = screenshotDirPath()
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val filePath = "$dirPath/GameSpace_$timestamp.png"
        val quotedDir = RootManager.quoteShellArg(dirPath)
        val quotedPath = RootManager.quoteShellArg(filePath)
        val cmd = "mkdir -p $quotedDir && screencap -p $quotedPath && if [ -s $quotedPath ]; then echo OK; else rm -f $quotedPath; fi"
        val out = RootManager.executeAndGetOutput(cmd)
        val success = out.any { it.trim() == "OK" }
        if (success) {
            scanMediaFile(context, filePath, "image/png", "screenshot")
            Log.i(TAG, "Screenshot saved: $filePath")
            return filePath
        }
        Log.w(TAG, "Screenshot capture failed")
        return null
    }

    private fun scanMediaFile(context: Context?, path: String?, mime: String, label: String) {
        if (context == null || path.isNullOrEmpty()) return
        try {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(path),
                arrayOf(mime),
                null
            )
        } catch (e: Exception) {
            Log.w(TAG, "Media scan failed for $label: ${e.message}")
        }
    }

    private fun isTrackedRecordingPidAlive(pid: Int): Boolean {
        if (pid <= 1) return false
        val cmdline = RootManager.readCommand(
            "if kill -0 $pid 2>/dev/null && [ -r /proc/$pid/cmdline ]; then tr '\\000' ' ' < /proc/$pid/cmdline 2>/dev/null; fi"
        )
        return isVerifiedScreenRecordCmdline(cmdline)
    }

    private fun sleepQuietly(ms: Long): Boolean {
        return try {
            Thread.sleep(ms)
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun checkScreenRecordRunning(context: Context? = null): Boolean {
        synchronized(recordLock) {
            val pid = activeRecordingPid
            if (pid <= 1) {
                _isRecording.value = false
                return false
            }
            val alive = isTrackedRecordingPidAlive(pid)
            if (alive) {
                val startedAt = activeRecordingStartedUptimeMs
                if (startedAt > 0L && (SystemClock.uptimeMillis() - startedAt) > RECORDING_MAX_DURATION_MS + 5_000L) {
                    Log.w(TAG, "Tracked screenrecord pid=$pid exceeded 180s cap")
                }
                return true
            }
            // Recording ended on its own (e.g. Android's 180s default limit): clear state & media-scan.
            val finishedPath = activeRecordingPath
            activeRecordingPid = -1
            activeRecordingStartedUptimeMs = 0L
            activeRecordingPath = null
            _isRecording.value = false
            scanMediaFile(context ?: KernelTuner.getAppContextOrNull(), finishedPath, "video/mp4", "recording")
            if (!finishedPath.isNullOrEmpty()) {
                Log.i(TAG, "Screen recording finished automatically: $finishedPath")
            }
            return false
        }
    }

    fun startScreenRecord(): String? {
        synchronized(recordLock) {
            if (checkScreenRecordRunning()) {
                _isRecording.value = true
                return activeRecordingPath
            }
            val dirPath = recordingDirPath()
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val filePath = "$dirPath/GameSpace_$timestamp.mp4"
            val quotedDir = RootManager.quoteShellArg(dirPath)
            val quotedPath = RootManager.quoteShellArg(filePath)
            val cmd = "mkdir -p $quotedDir && " +
                "if command -v setsid >/dev/null 2>&1; then " +
                "setsid screenrecord --bit-rate 12000000 $quotedPath </dev/null >/dev/null 2>&1 & " +
                "else " +
                "screenrecord --bit-rate 12000000 $quotedPath </dev/null >/dev/null 2>&1 & " +
                "fi; echo \$!"
            val out = RootManager.executeAndGetOutput(cmd)
            val spawnedPid = out.lastOrNull()?.trim()?.toIntOrNull()?.takeIf { it > 1 } ?: -1
            sleepQuietly(150L)
            val started = spawnedPid > 1 && isTrackedRecordingPidAlive(spawnedPid)
            _isRecording.value = started
            if (started) {
                activeRecordingPid = spawnedPid
                activeRecordingStartedUptimeMs = SystemClock.uptimeMillis()
                activeRecordingPath = filePath
                Log.i(TAG, "Screen recording started (pid=$spawnedPid): $filePath")
                return filePath
            }
            activeRecordingPid = -1
            activeRecordingStartedUptimeMs = 0L
            activeRecordingPath = null
            Log.w(TAG, "Screen recording failed to start (spawnedPid=$spawnedPid)")
            return null
        }
    }

    fun stopScreenRecord(context: Context): String? {
        return synchronized(recordLock) {
            val pid = activeRecordingPid
            val savedPath = activeRecordingPath
            if (pid <= 1) {
                _isRecording.value = false
                activeRecordingStartedUptimeMs = 0L
                activeRecordingPath = null
                return@synchronized savedPath
            }

            if (isTrackedRecordingPidAlive(pid)) {
                // Send SIGINT without sleeping inside the shared root shell, then wait off-shell
                // so screenrecord has adequate time to flush the MP4 moov atom.
                RootManager.execute("kill -INT $pid 2>/dev/null || true")
                for (attempt in 0 until RECORDING_SIGINT_POLL_ATTEMPTS) {
                    if (!sleepQuietly(RECORDING_POLL_SLICE_MS)) break
                    if (!isTrackedRecordingPidAlive(pid)) break
                }
            }

            if (isTrackedRecordingPidAlive(pid)) {
                RootManager.execute("kill -TERM $pid 2>/dev/null || true")
                for (attempt in 0 until RECORDING_SIGTERM_POLL_ATTEMPTS) {
                    if (!sleepQuietly(RECORDING_POLL_SLICE_MS)) break
                    if (!isTrackedRecordingPidAlive(pid)) break
                }
            }

            val stillRunning = isTrackedRecordingPidAlive(pid)
            _isRecording.value = stillRunning
            if (stillRunning) {
                Log.w(TAG, "screenrecord pid=$pid still running after SIGINT/SIGTERM; retaining path for retry")
                return@synchronized null
            }

            activeRecordingPid = -1
            activeRecordingStartedUptimeMs = 0L
            activeRecordingPath = null
            if (!savedPath.isNullOrEmpty()) {
                scanMediaFile(context, savedPath, "video/mp4", "recording")
                Log.i(TAG, "Screen recording saved: $savedPath")
            }
            savedPath
        }
    }

    internal fun hasAmStartSucceeded(outputLines: List<String>): Boolean {
        val hasStarting = outputLines.any { it.trim().startsWith("Starting:") }
        if (!hasStarting) return false
        return outputLines.none { line ->
            val trimmed = line.trim()
            trimmed.startsWith("Error", ignoreCase = true) ||
                trimmed.startsWith("Exception", ignoreCase = true) ||
                trimmed.contains("SecurityException") ||
                trimmed.contains("ActivityNotFoundException")
        }
    }

    fun launchFloatingApp(context: Context, packageName: String): Boolean {
        val pm = context.applicationContext.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(packageName) ?: return false
        val component = launchIntent.component

        if (component != null && RootManager.isRootGranted()) {
            synchronized(overridesLock) {
                if (!hasFreeformOverride) {
                    savedFreeformSupport = RootManager.readCommand("settings get global enable_freeform_support 2>/dev/null")
                        .ifEmpty { "null" }
                    savedForceResizable = RootManager.readCommand("settings get global force_resizable_activities 2>/dev/null")
                        .ifEmpty { "null" }
                    hasFreeformOverride = true
                }
            }
            val compFlat = component.flattenToShortString()
            val quotedComp = RootManager.quoteShellArg(compFlat)
            val cmd = """
                [ "${'$'}(settings get global enable_freeform_support 2>/dev/null)" = "1" ] || settings put global enable_freeform_support 1 2>/dev/null
                [ "${'$'}(settings get global force_resizable_activities 2>/dev/null)" = "1" ] || settings put global force_resizable_activities 1 2>/dev/null
                am start --windowingMode 5 -n $quotedComp
            """.trimIndent()
            val out = RootManager.executeMerged(cmd)
            if (hasAmStartSucceeded(out)) {
                Log.i(TAG, "Launched $packageName in AOSP freeform window")
                return true
            }
        }

        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.applicationContext.startActivity(launchIntent)
            Log.i(TAG, "Launched $packageName via fallback intent")
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed launching $packageName: ${e.message}")
            false
        }
    }
}
