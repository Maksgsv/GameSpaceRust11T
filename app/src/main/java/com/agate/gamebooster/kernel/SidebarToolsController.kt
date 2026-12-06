package com.agate.gamebooster.kernel

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaScannerConnection
import android.util.Log
import com.agate.gamebooster.root.RootManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SidebarToolsController {

    private const val TAG = "SidebarToolsController"
    private const val SCREENSHOT_DIR = "/sdcard/Pictures/Screenshots"
    private const val RECORDING_DIR = "/sdcard/Movies/GameSpace"

    private val recordLock = Any()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    @Volatile
    private var activeRecordingPath: String? = null

    @Volatile
    private var savedVolumeBeforeMute: Int = -1

    data class SystemToolsSnapshot(
        val brightnessFraction: Float = 0.7f,
        val volumeFraction: Float = 0.5f,
        val isDndEnabled: Boolean = false,
        val isMuted: Boolean = false,
        val isRecording: Boolean = false
    )

    fun readSnapshot(context: Context): SystemToolsSnapshot {
        val brightness = readBrightnessFraction()
        val volume = readVolumeFraction(context)
        val dnd = isDndEnabled()
        val muted = isMediaMuted(context)
        val recRunning = checkScreenRecordRunning()
        _isRecording.value = recRunning
        return SystemToolsSnapshot(
            brightnessFraction = brightness,
            volumeFraction = volume,
            isDndEnabled = dnd,
            isMuted = muted,
            isRecording = recRunning
        )
    }

    fun readBrightnessFraction(): Float {
        val raw = RootManager.executeAndGetOutput("settings get system screen_brightness 2>/dev/null")
            .firstOrNull()?.trim()?.toIntOrNull()
        return if (raw != null && raw in 0..255) {
            (raw / 255f).coerceIn(0.05f, 1f)
        } else {
            0.7f
        }
    }

    fun setBrightnessFraction(fraction: Float) {
        val safeFraction = if (fraction.isFinite()) fraction else 0.7f
        val clamped = safeFraction.coerceIn(0.05f, 1f)
        val value = (clamped * 255f).toInt().coerceIn(13, 255)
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
        } catch (e: Exception) {
            0.5f
        }
    }

    fun setVolumeFraction(context: Context, fraction: Float) {
        try {
            val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val safeFraction = if (fraction.isFinite()) fraction else 0.5f
            val target = (safeFraction.coerceIn(0f, 1f) * max).toInt().coerceIn(0, max)
            if (target > 0) {
                savedVolumeBeforeMute = target
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Failed setting media volume: ${e.message}")
        }
    }

    fun isMediaMuted(context: Context): Boolean {
        return try {
            val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return false
            audio.isStreamMute(AudioManager.STREAM_MUSIC) || audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        } catch (e: Exception) {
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
        val cmd = if (enable) "cmd notification set_dnd on 2>/dev/null" else "cmd notification set_dnd off 2>/dev/null"
        RootManager.execute(cmd)
    }

    fun captureCleanScreenshot(context: Context): String? {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val filePath = "$SCREENSHOT_DIR/GameSpace_$timestamp.png"
        val quotedPath = RootManager.quoteShellArg(filePath)
        val cmd = "mkdir -p $SCREENSHOT_DIR && screencap -p $quotedPath && if [ -s $quotedPath ]; then echo OK; else rm -f $quotedPath; fi"
        val out = RootManager.executeAndGetOutput(cmd)
        val success = out.any { it.trim() == "OK" }
        if (success) {
            try {
                MediaScannerConnection.scanFile(
                    context.applicationContext,
                    arrayOf(filePath),
                    arrayOf("image/png"),
                    null
                )
            } catch (e: Exception) {
                Log.w(TAG, "Media scan failed for screenshot: ${e.message}")
            }
            Log.i(TAG, "Screenshot saved: $filePath")
            return filePath
        }
        Log.w(TAG, "Screenshot capture failed")
        return null
    }

    private fun checkScreenRecordRunning(): Boolean {
        val out = RootManager.executeAndGetOutput("pidof screenrecord 2>/dev/null")
        return out.firstOrNull()?.trim()?.isNotEmpty() == true
    }

    fun startScreenRecord(): String? {
        synchronized(recordLock) {
            if (_isRecording.value || checkScreenRecordRunning()) {
                _isRecording.value = true
                return activeRecordingPath
            }
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val filePath = "$RECORDING_DIR/GameSpace_$timestamp.mp4"
            val quotedPath = RootManager.quoteShellArg(filePath)
            val cmd = "mkdir -p $RECORDING_DIR && (screenrecord --bit-rate 12000000 $quotedPath >/dev/null 2>&1 &)"
            RootManager.execute(cmd)
            try {
                Thread.sleep(150L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val started = checkScreenRecordRunning()
            _isRecording.value = started
            if (started) {
                activeRecordingPath = filePath
                Log.i(TAG, "Screen recording started: $filePath")
                return filePath
            }
            activeRecordingPath = null
            Log.w(TAG, "Screen recording failed to start")
            return null
        }
    }

    fun stopScreenRecord(context: Context): String? {
        return synchronized(recordLock) {
            RootManager.execute("pkill -2 screenrecord 2>/dev/null; sleep 0.4")
            if (checkScreenRecordRunning()) {
                RootManager.execute("pkill -TERM screenrecord 2>/dev/null; sleep 0.2")
            }
            _isRecording.value = checkScreenRecordRunning()
            val savedPath = activeRecordingPath
            activeRecordingPath = null
            if (!savedPath.isNullOrEmpty()) {
                try {
                    MediaScannerConnection.scanFile(
                        context.applicationContext,
                        arrayOf(savedPath),
                        arrayOf("video/mp4"),
                        null
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Media scan failed for recording: ${e.message}")
                }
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

        if (component != null) {
            val compFlat = component.flattenToShortString()
            val quotedComp = RootManager.quoteShellArg(compFlat)
            val cmd = """
                [ "${'$'}(settings get global enable_freeform_support 2>/dev/null)" = "1" ] || settings put global enable_freeform_support 1 2>/dev/null
                [ "${'$'}(settings get global force_resizable_activities 2>/dev/null)" = "1" ] || settings put global force_resizable_activities 1 2>/dev/null
                am start --windowingMode 5 -n $quotedComp
            """.trimIndent()
            val out = RootManager.executeAndGetOutput(cmd)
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
