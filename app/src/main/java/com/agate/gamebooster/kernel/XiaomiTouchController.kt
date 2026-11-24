package com.agate.gamebooster.kernel

import android.content.Context
import android.util.Log
import com.agate.gamebooster.model.TouchProfile

/**
 * Controls Xiaomi digitizer tuning (/dev/xiaomi-touch) through direct Rust ioctl calls
 * via /data/adb/agate/gamespace_cli (zero C helpers).
 */
class XiaomiTouchController {

    companion object {
        private const val TAG = "XiaomiTouchController"
        val TOUCH_MODES = listOf(0, 2, 3, 4, 5, 7)
    }

    fun extractHelper(context: Context) {
        RustEngineBridge.ensureBinariesReady(context)
    }

    fun ensureHelperReady(context: Context? = null) {
        RustEngineBridge.ensureBinariesReady(context)
    }

    fun getTouchMode(mode: Int, touchId: Int = 0): Int? {
        val _ignored = touchId
        val out = RustEngineBridge.execCliOutput("touch get $mode").joinToString("")
        val match = Regex("\"value\"\\s*:\\s*(-?\\d+)").find(out)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun snapshotCurrentTouchModes(touchId: Int = 0): Map<Int, Int> {
        val _ignored = touchId
        val snap = mutableMapOf<Int, Int>()
        for (mode in TOUCH_MODES) {
            getTouchMode(mode)?.let { snap[mode] = it }
        }
        return snap
    }

    fun applyTouchProfile(profile: TouchProfile, context: Context? = null) {
        val game = if (profile.gameMode != 0) 1 else 0
        val tap = profile.tapSensitivity.coerceIn(1, 5)
        val follow = profile.followPerformance.coerceIn(1, 5)
        val aim = profile.aimSensitivity.coerceIn(1, 5)
        val stab = profile.tapStability.coerceIn(1, 5)
        val edge = profile.edgeFilter.coerceIn(0, 3)
        val report = if (profile.reportRate >= 240) 1 else 0

        val ok = RustEngineBridge.execCli(
            "touch apply $game $tap $follow $aim $stab $edge $report",
            context
        )
        Log.i(TAG, "Applied touch profile '${profile.name}' via Rust ioctl: ok=$ok")
    }

    fun restoreTouchSnapshot(snapshot: Map<Int, Int>?, touchId: Int = 0, context: Context? = null) {
        val _ignored = (snapshot to touchId)
        RustEngineBridge.execCli("touch reset", context)
    }
}
