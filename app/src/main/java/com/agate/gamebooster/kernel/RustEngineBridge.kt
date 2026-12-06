package com.agate.gamebooster.kernel

import android.content.Context
import android.os.Process
import android.util.Log
import com.agate.gamebooster.root.RootManager
import com.agate.gamebooster.service.GameSpaceNative
import org.json.JSONObject
import java.io.File
import java.util.Locale

object RustEngineBridge {

    private const val TAG = "RustEngineBridge"
    const val AGATE_DIR = "/data/adb/agate"
    private const val CLI_LIB_NAME = "libgamespace_cli.so"

    @Volatile
    private var prepared: Boolean = false

    @Volatile
    private var cachedAppContext: Context? = null

    fun initContext(context: Context) {
        cachedAppContext = context.applicationContext
    }

    fun resolveCliPath(context: Context? = null): String? {
        val ctx = (context ?: cachedAppContext)?.applicationContext ?: return null
        val libDir = ctx.applicationInfo?.nativeLibraryDir ?: return null
        val cliFile = File(libDir, CLI_LIB_NAME)
        return if (cliFile.exists()) cliFile.absolutePath else null
    }

    @Synchronized
    fun ensureBinariesReady(context: Context? = null): Boolean {
        val ctx = (context ?: cachedAppContext)?.applicationContext
        if (ctx != null) {
            cachedAppContext = ctx
        }
        val cliPath = resolveCliPath(ctx)
        if (cliPath == null) {
            if (ctx != null) {
                Log.e(TAG, "Signed native CLI binary missing in nativeLibraryDir")
            }
            return false
        }
        if (prepared) return true

        if (GameSpaceNative.isLoaded) {
            GameSpaceNative.nativeInit()
        }

        val ok = RootManager.execute(buildPrepareStateDirCommand())
        prepared = ok
        Log.i(TAG, "Using APK-signed native CLI binary at $cliPath (state dir ready=$ok)")
        return ok
    }

    private fun buildCliCommand(cliPath: String, args: Array<out String>): String {
        val quotedBin = RootManager.quoteShellArg(cliPath)
        val quotedArgs = args.joinToString(" ") { RootManager.quoteShellArg(it) }
        return if (quotedArgs.isEmpty()) quotedBin else "$quotedBin $quotedArgs"
    }

    fun execCliArgs(vararg args: String, context: Context? = null): Boolean {
        if (!ensureBinariesReady(context)) return false
        val cliPath = resolveCliPath(context) ?: return false
        return RootManager.execute(buildCliCommand(cliPath, args))
    }

    fun execCliArgsOutput(vararg args: String, context: Context? = null): List<String> {
        if (!ensureBinariesReady(context)) return emptyList()
        val cliPath = resolveCliPath(context) ?: return emptyList()
        return RootManager.executeAndGetOutput(buildCliCommand(cliPath, args))
    }

    fun execStatusJson(context: Context? = null): JSONObject? {
        val raw = execCliArgsOutput("status", "--json", context = context).joinToString("").trim()
        if (raw.isEmpty()) return null
        return try {
            JSONObject(raw)
        } catch (e: Exception) {
            Log.w(TAG, "Failed parsing status JSON: ${e.message}")
            null
        }
    }

    internal fun buildPrepareStateDirCommand(agateDir: String = AGATE_DIR): String {
        val qDir = RootManager.quoteShellArg(agateDir)
        val qLegacyCli = RootManager.quoteShellArg("$agateDir/gamespace_cli")
        val qLegacyGuard = RootManager.quoteShellArg("$agateDir/gamespace_guard")
        return "mkdir -p $qDir && chmod 700 $qDir && chown 0:0 $qDir && (rm -f $qLegacyCli $qLegacyGuard 2>/dev/null || true)"
    }

    internal fun buildStopOldGuardPidSnippet(agateDir: String = AGATE_DIR): String {
        val quotedPidFile = RootManager.quoteShellArg("$agateDir/guard.pid")
        return "if [ -f $quotedPidFile ]; then " +
            "OLD_PID=\$(cat $quotedPidFile 2>/dev/null); " +
            "case \"\$OLD_PID\" in ''|*[!0-9]*) ;; *) " +
            "if [ \"\$OLD_PID\" -gt 1 ] && [ -r \"/proc/\$OLD_PID/cmdline\" ]; then " +
            "CMD=\$(tr '\\000' ' ' < \"/proc/\$OLD_PID/cmdline\" 2>/dev/null); " +
            "case \"\$CMD\" in *gamespace_cli*guard-daemon*) kill -TERM \"\$OLD_PID\" 2>/dev/null || true ;; esac; " +
            "fi ;; esac; " +
            "fi; "
    }

    @Synchronized
    fun startGuardDaemon(
        context: Context? = null,
        appPid: Int = Process.myPid(),
        batteryFloorPercent: Int = 20,
        maxBatteryTempC: Float = 48.0f,
        maxSocTempC: Float = 85.0f,
        gamePackage: String? = null,
        appDeathGraceSecs: Int = 90
    ) {
        if (!ensureBinariesReady(context)) return
        val cliPath = resolveCliPath(context) ?: return
        val quotedBin = RootManager.quoteShellArg(cliPath)
        val pid = if (appPid > 1) appPid else Process.myPid()
        val floor = batteryFloorPercent.coerceIn(10, 50)
        val safeBat = if (maxBatteryTempC.isFinite()) maxBatteryTempC.coerceIn(45.0f, 55.0f) else 48.0f
        val safeSoc = if (maxSocTempC.isFinite()) maxSocTempC.coerceIn(78.0f, 95.0f) else 85.0f
        val bat = String.format(Locale.US, "%.1f", safeBat)
        val soc = String.format(Locale.US, "%.1f", safeSoc)
        val trimmedPkg = gamePackage?.trim()?.takeIf { it.isNotEmpty() }
        val grace = appDeathGraceSecs.coerceIn(15, 300)
        val pkgFlag = if (trimmedPkg != null) {
            " --game-pkg ${RootManager.quoteShellArg(trimmedPkg)} --app-grace $grace"
        } else {
            ""
        }
        execCliArgs("guard", "heartbeat", context = context)
        RootManager.execute(
            buildStopOldGuardPidSnippet(AGATE_DIR) +
                "pkill -f \"libgamespace_cli\\.so guard-daemon\" >/dev/null 2>&1 || true; " +
                "rm -f \"$AGATE_DIR/guard.stop\"; " +
                "setsid nohup $quotedBin guard-daemon $pid $floor $bat $soc$pkgFlag </dev/null >/dev/null 2>&1 &"
        )
    }

    fun touchHeartbeat(context: Context? = null) {
        execCliArgs("guard", "heartbeat", context = context)
    }

    fun stopGuardDaemon() {
        execCliArgs("guard", "stop")
    }
}
