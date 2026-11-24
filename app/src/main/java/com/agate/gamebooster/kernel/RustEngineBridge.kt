package com.agate.gamebooster.kernel

import android.content.Context
import android.os.Process
import android.util.Log
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.service.GameSpaceNative
import java.io.File

/**
 * Single root bridge delegating all Xiaomi 11T hardware tuning, /dev/xiaomi-touch ioctl dispatch,
 * baseline snapshots, and detached safety guard management to compiled Rust binaries
 * (/data/adb/agate/gamespace_cli and /data/adb/agate/gamespace_guard).
 */
object RustEngineBridge {

    private const val TAG = "RustEngineBridge"
    const val AGATE_DIR = "/data/adb/agate"
    const val CLI_BIN = "/data/adb/agate/gamespace_cli"
    const val GUARD_BIN = "/data/adb/agate/gamespace_guard"

    @Volatile
    private var prepared: Boolean = false

    @Volatile
    private var cachedAppContext: Context? = null

    fun initContext(context: Context) {
        cachedAppContext = context.applicationContext
    }

    @Synchronized
    fun ensureBinariesReady(context: Context? = null): Boolean {
        val ctx = (context ?: cachedAppContext)?.applicationContext
        if (ctx != null) {
            cachedAppContext = ctx
        } else {
            if (prepared) return true
            val onDisk = RootManager.executeAndGetOutput("[ -x \"$CLI_BIN\" ] && [ -x \"$GUARD_BIN\" ] && echo OK")
                .firstOrNull()?.trim() == "OK"
            if (onDisk) prepared = true
            return onDisk
        }

        val cliLen = assetSize(ctx, "gamespace_cli")
        val guardLen = assetSize(ctx, "gamespace_guard")

        if (prepared) {
            val check = RootManager.executeAndGetOutput(
                "[ -x \"$CLI_BIN\" ] && [ -x \"$GUARD_BIN\" ] && stat -c '%s' \"$CLI_BIN\" \"$GUARD_BIN\" 2>/dev/null"
            )
            if (check.size >= 2 &&
                check[0].trim().toLongOrNull() == cliLen &&
                check[1].trim().toLongOrNull() == guardLen
            ) {
                return true
            }
        }

        return try {
            GameSpaceNative.nativeInit()
            val stageCli = File(ctx.filesDir, ".stage_gamespace_cli")
            val stageGuard = File(ctx.filesDir, ".stage_gamespace_guard")

            copyAsset(ctx, "gamespace_cli", stageCli)
            copyAsset(ctx, "gamespace_guard", stageGuard)

            val ok = RootManager.execute(
                "mkdir -p \"$AGATE_DIR\" && chmod 700 \"$AGATE_DIR\" && " +
                    "cp \"${stageCli.absolutePath}\" \"$CLI_BIN\" && " +
                    "cp \"${stageGuard.absolutePath}\" \"$GUARD_BIN\" && " +
                    "chmod 700 \"$CLI_BIN\" \"$GUARD_BIN\" && " +
                    "chown 0:0 \"$AGATE_DIR\" \"$CLI_BIN\" \"$GUARD_BIN\""
            )
            stageCli.delete()
            stageGuard.delete()

            prepared = ok
            Log.i(TAG, "Installed Rust binaries into $AGATE_DIR: ok=$ok")
            ok
        } catch (e: Exception) {
            Log.e(TAG, "Failed staging Rust engine binaries", e)
            false
        }
    }

    @Synchronized
    fun execCli(args: String, context: Context? = null): Boolean {
        ensureBinariesReady(context)
        return RootManager.execute("\"$CLI_BIN\" $args")
    }

    @Synchronized
    fun execCliOutput(args: String, context: Context? = null): List<String> {
        ensureBinariesReady(context)
        return RootManager.executeAndGetOutput("\"$CLI_BIN\" $args")
    }

    @Synchronized
    fun startGuardDaemon(
        context: Context? = null,
        batteryFloorPercent: Int = 20,
        maxBatteryTempC: Float = 48.0f,
        maxSocTempC: Float = 85.0f
    ) {
        ensureBinariesReady(context)
        val pid = Process.myPid()
        val floor = batteryFloorPercent.coerceIn(10, 50)
        val bat = maxBatteryTempC.coerceIn(45.0f, 55.0f)
        val soc = maxSocTempC.coerceIn(78.0f, 95.0f)
        execCli("guard heartbeat", context)
        RootManager.execute(
            "pkill -f \"$GUARD_BIN\" >/dev/null 2>&1 || true; " +
                "rm -f \"$AGATE_DIR/guard.stop\"; " +
                "setsid nohup \"$GUARD_BIN\" $pid $floor $bat $soc </dev/null >/dev/null 2>&1 &"
        )
    }

    fun touchHeartbeat(context: Context? = null) {
        if (!ensureBinariesReady(context)) return
        RootManager.execute("\"$CLI_BIN\" guard heartbeat")
    }

    fun stopGuardDaemon() {
        RootManager.execute("\"$CLI_BIN\" guard stop")
    }

    private fun assetSize(context: Context, name: String): Long {
        return try {
            context.assets.open(name).use { it.available().toLong() }
        } catch (_: Exception) {
            -1L
        }
    }

    private fun copyAsset(context: Context, name: String, target: File) {
        context.assets.open(name).use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        }
    }
}
