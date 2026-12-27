package com.agate.gamebooster.kernel

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaScannerConnection
import android.os.Environment
import com.agate.gamebooster.nativecore.RustCore
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.service.GameDetectorService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.roundToInt

data class SystemToolsSnapshot(
    val brightnessFraction: Float = 0.7f,
    val volumeFraction: Float = 0.5f,
    val isDndEnabled: Boolean = false,
    val isMuted: Boolean = false,
    val isRecording: Boolean = false
)

/**
 * Thin Android AudioManager / MediaScanner / Activity launcher facade.
 * All root brightness, DND, screencap, screenrecord, freeform & session override restore
 * execute in Rust (`gamespace_core::bridge`).
 */
object SidebarToolsController {
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    @Volatile
    private var savedVolumeBeforeMute: Int = -1

    private fun resourceMaxBrightness(context: Context?): Int {
        if (context == null) return -1
        return try {
            val id = context.resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
            if (id != 0) context.resources.getInteger(id) else -1
        } catch (_: Exception) {
            -1
        }
    }

    fun readSnapshot(context: Context): SystemToolsSnapshot {
        checkRecordingStatus(context)
        return SystemToolsSnapshot(
            brightnessFraction = readBrightnessFraction(context),
            volumeFraction = readVolumeFraction(context),
            isDndEnabled = isDndEnabled(),
            isMuted = isMediaMuted(context),
            isRecording = _isRecording.value
        )
    }

    fun readBrightnessFraction(context: Context? = null): Float {
        if (!RustCore.isLoaded) return 0.7f
        return RustCore.nativeSidebarReadBrightness(resourceMaxBrightness(context))
    }

    fun setBrightnessFraction(fraction: Float, context: Context? = null): Boolean {
        if (!RustCore.isLoaded) return false
        return RustCore.nativeSidebarSetBrightness(fraction, resourceMaxBrightness(context))
    }

    fun readVolumeFraction(context: Context): Float {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0.5f
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            (cur.toFloat() / max.toFloat()).coerceIn(0f, 1f)
        } catch (_: Exception) {
            0.5f
        }
    }

    fun setVolumeFraction(context: Context, fraction: Float): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val safe = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0.5f
            val target = (safe * max).roundToInt().coerceIn(0, max)
            if (target > 0) {
                savedVolumeBeforeMute = target
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            target == 0
        } catch (_: Exception) {
            false
        }
    }

    fun isMediaMuted(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            am.isStreamMute(AudioManager.STREAM_MUSIC) || am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
        } catch (_: Exception) {
            false
        }
    }

    fun setMediaMuted(context: Context, mute: Boolean): Float {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0.5f
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            if (mute) {
                val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (cur > 0) savedVolumeBeforeMute = cur
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                0f
            } else {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                val restore = if (savedVolumeBeforeMute > 0) savedVolumeBeforeMute else (max / 2).coerceAtLeast(1)
                val clamped = restore.coerceIn(1, max)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
                (clamped.toFloat() / max.toFloat()).coerceIn(0f, 1f)
            }
        } catch (_: Exception) {
            0.5f
        }
    }

    fun isDndEnabled(): Boolean = RustCore.isLoaded && RustCore.nativeSidebarIsDndEnabled()

    fun setDndEnabled(enable: Boolean): Boolean =
        RustCore.isLoaded && RustCore.nativeSidebarSetDndEnabled(enable)

    fun restoreSessionToolOverrides(): Boolean =
        RustCore.isLoaded && RustCore.nativeSidebarRestoreSessionOverrides()

    fun captureCleanScreenshot(context: Context): String? {
        if (!RustCore.isLoaded) return null
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Screenshots").absolutePath
        val saved = RustCore.nativeSidebarCaptureScreenshot(dir).takeIf { it.isNotBlank() } ?: return null
        try { MediaScannerConnection.scanFile(context.applicationContext, arrayOf(saved), arrayOf("image/png"), null) } catch (_: Exception) {}
        return saved
    }

    @Synchronized
    fun checkRecordingStatus(context: Context? = null): Boolean {
        if (!RustCore.isLoaded) return false
        val obj = RustCore.parseJsonObjectOrNull(RustCore.nativeSidebarCheckScreenRecordJson()) ?: return _isRecording.value
        val running = obj.optBoolean("running", false)
        _isRecording.value = running
        val finished = obj.optString("finishedPath", "").takeIf { it.isNotBlank() && it != "null" }
        if (finished != null && context != null) {
            try { MediaScannerConnection.scanFile(context.applicationContext, arrayOf(finished), arrayOf("video/mp4"), null) } catch (_: Exception) {}
        }
        return running
    }

    @Synchronized
    fun startScreenRecord(context: Context? = null): String? {
        if (!RustCore.isLoaded) return null
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "GameSpace").absolutePath
        val apkPath = context?.applicationInfo?.sourceDir ?: ""
        val activePkg = GameDetectorService.activeGamePackage?.trim() ?: ""
        val path = if (apkPath.isNotBlank()) {
            RustCore.nativeSidebarStartScreenRecordWithApp(dir, apkPath, activePkg)
        } else {
            RustCore.nativeSidebarStartScreenRecord(dir)
        }.takeIf { it.isNotBlank() }
        _isRecording.value = path != null
        return path
    }

    @Synchronized
    fun stopScreenRecord(context: Context): String? {
        if (!RustCore.isLoaded) return null
        val saved = RustCore.nativeSidebarStopScreenRecord().takeIf { it.isNotBlank() }
        if (saved != null) {
            _isRecording.value = false
            try { MediaScannerConnection.scanFile(context.applicationContext, arrayOf(saved), arrayOf("video/mp4"), null) } catch (_: Exception) {}
        } else {
            checkRecordingStatus(context)
        }
        return saved
    }

    fun launchFloatingApp(context: Context, packageName: String): Boolean {
        val pm = context.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(packageName) ?: return false
        val comp = launchIntent.component?.flattenToShortString()
        if (!comp.isNullOrBlank() && RootManager.isRootGranted() && RustCore.isLoaded) {
            if (RustCore.nativeSidebarLaunchFreeform(comp)) return true
        }
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
