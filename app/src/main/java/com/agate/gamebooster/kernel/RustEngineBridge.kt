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
    private const val OLD_GUARD_WAIT_ATTEMPTS = 20
    private const val OLD_GUARD_WAIT_SLICE_MS = 100L
    private const val NEW_GUARD_VERIFY_ATTEMPTS = 5
    private const val NEW_GUARD_VERIFY_SLICE_MS = 100L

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

    /**
     * Defense-in-depth extractor returning the last JSON object line from CLI stdout so stray
     * diagnostic output before the JSON payload does not break parsing.
     */
    internal fun extractLastJsonLine(lines: List<String>): String? {
        val exact = lines.lastOrNull { line ->
            val t = line.trim()
            t.startsWith("{") && t.endsWith("}")
        }?.trim()
        if (exact != null) return exact

        val startsBrace = lines.lastOrNull { it.trim().startsWith("{") }?.trim()
        if (startsBrace != null) return startsBrace

        for (i in lines.lastIndex downTo 0) {
            val t = lines[i].trim()
            val idx = t.indexOf('{')
            if (idx > 0 && t.endsWith("}")) {
                return t.substring(idx)
            }
        }
        return null
    }

    fun execStatusJson(context: Context? = null): JSONObject? {
        val out = execCliArgsOutput("status", "--json", context = context)
        val raw = extractLastJsonLine(out) ?: return null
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
            "case \"\$CMD\" in *gamespace_cli*guard-daemon*) echo \"OLD_PID=\$OLD_PID\"; kill -TERM \"\$OLD_PID\" 2>/dev/null || true; echo SIGNALED ;; esac; " +
            "fi ;; esac; " +
            "fi; "
    }

    internal fun buildCheckGuardAliveCommand(
        expectedPid: Int? = null,
        excludePids: Set<Int> = emptySet(),
        includeProcessScan: Boolean = false,
        agateDir: String = AGATE_DIR
    ): String {
        val qPidFile = RootManager.quoteShellArg("$agateDir/guard.pid")
        val sources = buildList {
            if (expectedPid != null && expectedPid > 1) add(expectedPid.toString())
            add("\$(cat $qPidFile 2>/dev/null)")
            if (includeProcessScan) {
                add("\$(pgrep -f \"libgamespace_cli\\\\.so guard-daemon\" 2>/dev/null)")
            }
        }
        val pidExpr = "CHECK_PIDS=\"${sources.joinToString(" ")}\""
        val safeExcludes = excludePids.filter { it > 1 }.sorted()
        val excludeGuard = if (safeExcludes.isNotEmpty()) {
            val joined = safeExcludes.joinToString(" ")
            "case \" $joined \" in *\" \$P \"*) continue ;; esac; "
        } else {
            ""
        }
        return "$pidExpr; " +
            "for P in \$CHECK_PIDS; do " +
            "case \"\$P\" in ''|*[!0-9]*) continue ;; esac; " +
            excludeGuard +
            "if [ \"\$P\" -gt 1 ] && kill -0 \"\$P\" 2>/dev/null && [ -r \"/proc/\$P/cmdline\" ]; then " +
            "CMD=\$(tr '\\000' ' ' < \"/proc/\$P/cmdline\" 2>/dev/null); " +
            "case \"\$CMD\" in *gamespace_cli*guard-daemon*) echo ALIVE; break ;; esac; " +
            "fi; " +
            "done"
    }

    private fun isGuardDaemonAlive(
        expectedPid: Int? = null,
        excludePids: Set<Int> = emptySet(),
        includeProcessScan: Boolean = false
    ): Boolean {
        val out = RootManager.executeAndGetOutput(
            buildCheckGuardAliveCommand(
                expectedPid = expectedPid,
                excludePids = excludePids,
                includeProcessScan = includeProcessScan
            )
        )
        return out.any { it.trim() == "ALIVE" }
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

    @Synchronized
    fun startGuardDaemon(
        context: Context? = null,
        appPid: Int = Process.myPid(),
        batteryFloorPercent: Int = 20,
        maxBatteryTempC: Float = 48.0f,
        maxSocTempC: Float = 85.0f,
        gamePackage: String? = null,
        appDeathGraceSecs: Int = 90
    ): Boolean {
        if (!ensureBinariesReady(context)) return false
        val cliPath = resolveCliPath(context) ?: return false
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

        // Discover and signal any existing guard daemon(s), then wait off-shell for clean exit
        // (including pgrep-discovered processes) so the new daemon does not race on guard.stop /
        // flock or falsely match a still-exiting old PID.
        val stopOut = RootManager.executeAndGetOutput(
            buildStopOldGuardPidSnippet(AGATE_DIR) +
                "for P in \$(pgrep -f \"libgamespace_cli\\\\.so guard-daemon\" 2>/dev/null); do " +
                "case \"\$P\" in ''|*[!0-9]*) continue ;; esac; " +
                "if [ \"\$P\" -gt 1 ] && [ -r \"/proc/\$P/cmdline\" ]; then " +
                "CMD=\$(tr '\\000' ' ' < \"/proc/\$P/cmdline\" 2>/dev/null); " +
                "case \"\$CMD\" in *gamespace_cli*guard-daemon*) echo \"OLD_PID=\$P\"; kill -TERM \"\$P\" 2>/dev/null || true; echo SIGNALED ;; esac; " +
                "fi; " +
                "done"
        )
        val oldPids = stopOut.mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("OLD_PID=")) {
                trimmed.removePrefix("OLD_PID=").toIntOrNull()?.takeIf { it > 1 }
            } else {
                null
            }
        }.toSet()
        if (stopOut.any { it.trim() == "SIGNALED" } || oldPids.isNotEmpty()) {
            for (attempt in 0 until OLD_GUARD_WAIT_ATTEMPTS) {
                if (!sleepQuietly(OLD_GUARD_WAIT_SLICE_MS)) return false
                if (!isGuardDaemonAlive(includeProcessScan = true)) break
            }
        }

        val qStopFile = RootManager.quoteShellArg("$AGATE_DIR/guard.stop")
        val guardArgs = "guard-daemon $pid $floor $bat $soc$pkgFlag"
        val spawnCmd = "rm -f $qStopFile && " +
            "if command -v setsid >/dev/null 2>&1; then " +
            "setsid $quotedBin $guardArgs </dev/null >/dev/null 2>&1 & " +
            "elif command -v nohup >/dev/null 2>&1; then " +
            "nohup $quotedBin $guardArgs </dev/null >/dev/null 2>&1 & " +
            "else " +
            "$quotedBin $guardArgs </dev/null >/dev/null 2>&1 & " +
            "fi; " +
            "echo \$!"
        val spawnOut = RootManager.executeAndGetOutput(spawnCmd)
        val spawnedPid = spawnOut.lastOrNull()?.trim()?.toIntOrNull()?.takeIf { it > 1 }
        val verifyExcludes = if (spawnedPid != null) oldPids - spawnedPid else oldPids

        for (attempt in 0 until NEW_GUARD_VERIFY_ATTEMPTS) {
            if (!sleepQuietly(NEW_GUARD_VERIFY_SLICE_MS)) return false
            if (isGuardDaemonAlive(expectedPid = spawnedPid, excludePids = verifyExcludes)) {
                return true
            }
        }
        Log.w(TAG, "Guard daemon failed liveness verification after spawn (pid=$spawnedPid, oldPids=$oldPids)")
        return false
    }

    fun touchHeartbeat(context: Context? = null): Boolean {
        return execCliArgs("guard", "heartbeat", context = context)
    }

    @Synchronized
    fun stopGuardDaemon(): Boolean {
        return execCliArgs("guard", "stop")
    }
}
