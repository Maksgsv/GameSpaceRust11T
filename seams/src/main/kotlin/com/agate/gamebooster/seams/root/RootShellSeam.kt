package com.agate.gamebooster.seams.root

private const val LEGACY_SERVICE_CLASS = "com.agate.gamebooster.service.GameDetectorService"
private const val PER_USER_RANGE = 100_000
private const val UNSET_SENTINEL = "__UNSET__"

fun quoteShellArg(arg: String): String {
    val sanitized = if (arg.indexOf('\u0000') >= 0) arg.replace("\u0000", "") else arg
    return "'" + sanitized.replace("'", "'\"'\"'") + "'"
}

fun resolveCurrentUserId(uid: Int): Int {
    return if (uid >= 0) uid / PER_USER_RANGE else 0
}

fun buildSetupCommand(packageName: String, userId: Int): String {
    val safePkg = packageName.trim().ifEmpty { "com.agate.gamebooster" }
    val safeUserId = userId.coerceAtLeast(0)
    val qPkg = quoteShellArg(safePkg)
    val legacyService = "$safePkg/$LEGACY_SERVICE_CLASS"
    val qLegacyService = quoteShellArg(legacyService)
    return """
        pkill -f 'agate_watchdog\.sh' 2>/dev/null || true
        rm -f /data/adb/agate/agate_watchdog.sh /data/adb/service.d/agate_watchdog.sh /data/local/tmp/agate_watchdog.sh 2>/dev/null

        LEGACY_SVC=$qLegacyService
        CUR=${'$'}(settings --user $safeUserId get secure enabled_accessibility_services 2>/dev/null)
        case ":${'$'}CUR:" in
            *:"${'$'}LEGACY_SVC":*)
                KEPT=""
                OLD_IFS="${'$'}IFS"
                set -f
                IFS=":"
                for svc in ${'$'}CUR; do
                    if [ -n "${'$'}svc" ] && [ "${'$'}svc" != "null" ] && [ "${'$'}svc" != "${'$'}LEGACY_SVC" ]; then
                        if [ -z "${'$'}KEPT" ]; then
                            KEPT="${'$'}svc"
                        else
                            KEPT="${'$'}KEPT:${'$'}svc"
                        fi
                    fi
                done
                IFS="${'$'}OLD_IFS"
                set +f
                if [ -n "${'$'}KEPT" ]; then
                    settings --user $safeUserId put secure enabled_accessibility_services "${'$'}KEPT"
                else
                    settings --user $safeUserId put secure enabled_accessibility_services ""
                    settings --user $safeUserId put secure accessibility_enabled 0
                fi
                ;;
        esac

        CORE_OK=0
        cmd appops set --user $safeUserId $qPkg GET_USAGE_STATS allow 2>/dev/null || CORE_OK=1
        cmd appops set --user $safeUserId $qPkg SYSTEM_ALERT_WINDOW allow 2>/dev/null || CORE_OK=1
        cmd appops set --user $safeUserId $qPkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
        dumpsys deviceidle whitelist +$qPkg >/dev/null 2>&1 || true
        pm grant --user $safeUserId $qPkg android.permission.POST_NOTIFICATIONS 2>/dev/null || true
        [ "${'$'}CORE_OK" -eq 0 ]
    """.trimIndent()
}

fun buildPrepareStateDirCommand(agateDir: String): String {
    val qDir = quoteShellArg(agateDir)
    val qLegacyCli = quoteShellArg("$agateDir/gamespace_cli")
    val qLegacyGuard = quoteShellArg("$agateDir/gamespace_guard")
    return "mkdir -p $qDir && chmod 700 $qDir && chown 0:0 $qDir && (rm -f $qLegacyCli $qLegacyGuard 2>/dev/null || true)"
}

fun buildStopOldGuardPidSnippet(agateDir: String): String {
    val quotedPidFile = quoteShellArg("$agateDir/guard.pid")
    return "if [ -f $quotedPidFile ]; then " +
        "OLD_PID=\$(cat $quotedPidFile 2>/dev/null); " +
        "case \"\$OLD_PID\" in ''|*[!0-9]*) ;; *) " +
        "if [ \"\$OLD_PID\" -gt 1 ] && [ -r \"/proc/\$OLD_PID/cmdline\" ]; then " +
        "CMD=\$(tr '\\000' ' ' < \"/proc/\$OLD_PID/cmdline\" 2>/dev/null); " +
        "case \"\$CMD\" in *gamespace_cli*guard-daemon*) echo \"OLD_PID=\$OLD_PID\"; kill -TERM \"\$OLD_PID\" 2>/dev/null || true; echo SIGNALED ;; esac; " +
        "fi ;; esac; " +
        "fi; "
}

fun buildCheckGuardAliveCommand(
    expectedPid: Int,
    excludePids: List<Int>,
    includeProcessScan: Boolean,
    agateDir: String
): String {
    val qPidFile = quoteShellArg("$agateDir/guard.pid")
    val sources = buildList {
        if (expectedPid > 1) add(expectedPid.toString())
        add("\$(cat $qPidFile 2>/dev/null)")
        if (includeProcessScan) {
            add("\$(pgrep -f \"libgamespace_cli\\\\.so guard-daemon\" 2>/dev/null)")
        }
    }
    val pidExpr = "CHECK_PIDS=\"${sources.joinToString(" ")}\""
    val safeExcludes = excludePids.toSet().filter { it > 1 }.sorted()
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

fun buildRestoreSettingCommand(namespace: String, key: String, backedUpValue: String?): String {
    return if (backedUpValue == null || backedUpValue == UNSET_SENTINEL || backedUpValue == "null" || backedUpValue.isBlank()) {
        "settings delete $namespace $key 2>/dev/null"
    } else {
        "settings put $namespace $key ${quoteShellArg(backedUpValue)} 2>/dev/null"
    }
}

fun extractLastJsonLine(lines: List<String>): String? {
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
