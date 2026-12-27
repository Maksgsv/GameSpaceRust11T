//! The Rust port of `src/main/kotlin/com/agate/gamebooster/seams/root/`.

#![forbid(unsafe_code)]

use std::collections::BTreeSet;

const LEGACY_SERVICE_CLASS: &str = "com.agate.gamebooster.service.GameDetectorService";
const PER_USER_RANGE: i32 = 100_000;
const UNSET_SENTINEL: &str = "__UNSET__";

fn is_kotlin_ws(c: char) -> bool {
    matches!(
        c,
        '\u{0009}'..='\u{000D}'
            | '\u{001C}'..='\u{0020}'
            | '\u{00A0}'
            | '\u{1680}'
            | '\u{2000}'..='\u{200A}'
            | '\u{2028}'
            | '\u{2029}'
            | '\u{202F}'
            | '\u{205F}'
            | '\u{3000}'
    )
}

fn kotlin_trim(s: &str) -> &str {
    s.trim_matches(is_kotlin_ws)
}

fn kotlin_is_blank(s: &str) -> bool {
    s.chars().all(is_kotlin_ws)
}

fn quote_shell_arg_inner(arg: &str) -> String {
    let mut out = String::with_capacity(arg.len() + 2);
    out.push('\'');
    for ch in arg.chars() {
        if ch == '\0' {
            continue;
        }
        if ch == '\'' {
            out.push_str("'\"'\"'");
        } else {
            out.push(ch);
        }
    }
    out.push('\'');
    out
}

/// Port of `quoteShellArg` (`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt:7`).
pub fn quote_shell_arg(arg: String) -> Result<String, String> {
    Ok(quote_shell_arg_inner(&arg))
}

/// Port of `resolveCurrentUserId` (`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt:12`).
pub fn resolve_current_user_id(uid: i64) -> Result<i64, String> {
    let uid_i32 = uid as i32;
    Ok(if uid_i32 >= 0 {
        i64::from(uid_i32 / PER_USER_RANGE)
    } else {
        0
    })
}

fn kotlin_lines(s: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let bytes = s.as_bytes();
    let mut start = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'\r' {
            out.push(&s[start..i]);
            if i + 1 < bytes.len() && bytes[i + 1] == b'\n' {
                i += 2;
            } else {
                i += 1;
            }
            start = i;
        } else if bytes[i] == b'\n' {
            out.push(&s[start..i]);
            i += 1;
            start = i;
        } else {
            i += 1;
        }
    }
    out.push(&s[start..]);
    out
}

fn kotlin_trim_indent(s: &str) -> String {
    let lines = kotlin_lines(s);
    let min_indent = lines
        .iter()
        .filter(|l| !kotlin_is_blank(l))
        .map(|l| l.chars().take_while(|&c| is_kotlin_ws(c)).count())
        .min()
        .unwrap_or(0);
    let last_idx = lines.len().saturating_sub(1);
    let mut out: Vec<&str> = Vec::with_capacity(lines.len());
    for (idx, &line) in lines.iter().enumerate() {
        if (idx == 0 || idx == last_idx) && kotlin_is_blank(line) {
            continue;
        }
        let drop_bytes = line
            .char_indices()
            .nth(min_indent)
            .map(|(b, _)| b)
            .unwrap_or(line.len());
        out.push(&line[drop_bytes..]);
    }
    out.join("\n")
}

/// Port of `buildSetupCommand` (`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt:16`).
pub fn build_setup_command(package_name: String, user_id: i64) -> Result<String, String> {
    let trimmed = kotlin_trim(&package_name);
    let safe_pkg = if trimmed.is_empty() {
        "com.agate.gamebooster"
    } else {
        trimmed
    };
    let safe_user_id = (user_id as i32).max(0);
    let q_pkg = quote_shell_arg_inner(safe_pkg);
    let legacy_service = format!("{safe_pkg}/{LEGACY_SERVICE_CLASS}");
    let q_legacy_service = quote_shell_arg_inner(&legacy_service);

    let raw = format!(
        "
        pkill -f 'agate_watchdog\\.sh' 2>/dev/null || true
        rm -f /data/adb/agate/agate_watchdog.sh /data/adb/service.d/agate_watchdog.sh /data/local/tmp/agate_watchdog.sh 2>/dev/null

        LEGACY_SVC={q_legacy_service}
        CUR=$(settings --user {safe_user_id} get secure enabled_accessibility_services 2>/dev/null)
        case \":$CUR:\" in
            *:\"$LEGACY_SVC\":*)
                KEPT=\"\"
                OLD_IFS=\"$IFS\"
                set -f
                IFS=\":\"
                for svc in $CUR; do
                    if [ -n \"$svc\" ] && [ \"$svc\" != \"null\" ] && [ \"$svc\" != \"$LEGACY_SVC\" ]; then
                        if [ -z \"$KEPT\" ]; then
                            KEPT=\"$svc\"
                        else
                            KEPT=\"$KEPT:$svc\"
                        fi
                    fi
                done
                IFS=\"$OLD_IFS\"
                set +f
                if [ -n \"$KEPT\" ]; then
                    settings --user {safe_user_id} put secure enabled_accessibility_services \"$KEPT\"
                else
                    settings --user {safe_user_id} put secure enabled_accessibility_services \"\"
                    settings --user {safe_user_id} put secure accessibility_enabled 0
                fi
                ;;
        esac

        CORE_OK=0
        cmd appops set --user {safe_user_id} {q_pkg} GET_USAGE_STATS allow 2>/dev/null || CORE_OK=1
        cmd appops set --user {safe_user_id} {q_pkg} SYSTEM_ALERT_WINDOW allow 2>/dev/null || CORE_OK=1
        cmd appops set --user {safe_user_id} {q_pkg} RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
        dumpsys deviceidle whitelist +{q_pkg} >/dev/null 2>&1 || true
        pm grant --user {safe_user_id} {q_pkg} android.permission.POST_NOTIFICATIONS 2>/dev/null || true
        [ \"$CORE_OK\" -eq 0 ]
    "
    );
    Ok(kotlin_trim_indent(&raw))
}

/// Port of `buildPrepareStateDirCommand` (`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt:64`).
pub fn build_prepare_state_dir_command(agate_dir: String) -> Result<String, String> {
    let q_dir = quote_shell_arg_inner(&agate_dir);
    let q_legacy_cli = quote_shell_arg_inner(&format!("{agate_dir}/gamespace_cli"));
    let q_legacy_guard = quote_shell_arg_inner(&format!("{agate_dir}/gamespace_guard"));
    Ok(format!(
        "mkdir -p {q_dir} && chmod 700 {q_dir} && chown 0:0 {q_dir} && (rm -f {q_legacy_cli} {q_legacy_guard} 2>/dev/null || true)"
    ))
}

/// Port of `buildStopOldGuardPidSnippet` (`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt:71`).
pub fn build_stop_old_guard_pid_snippet(agate_dir: String) -> Result<String, String> {
    let quoted_pid_file = quote_shell_arg_inner(&format!("{agate_dir}/guard.pid"));
    Ok(format!(
        "if [ -f {quoted_pid_file} ]; then \
OLD_PID=$(cat {quoted_pid_file} 2>/dev/null); \
case \"$OLD_PID\" in ''|*[!0-9]*) ;; *) \
if [ \"$OLD_PID\" -gt 1 ] && [ -r \"/proc/$OLD_PID/cmdline\" ]; then \
CMD=$(tr '\\000' ' ' < \"/proc/$OLD_PID/cmdline\" 2>/dev/null); \
case \"$CMD\" in *gamespace_cli*guard-daemon*) echo \"OLD_PID=$OLD_PID\"; kill -TERM \"$OLD_PID\" 2>/dev/null || true; echo SIGNALED ;; esac; \
fi ;; esac; \
fi; "
    ))
}

/// Port of `buildCheckGuardAliveCommand` (`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt:83`).
pub fn build_check_guard_alive_command(
    expected_pid: i64,
    exclude_pids: Vec<i64>,
    include_process_scan: bool,
    agate_dir: String,
) -> Result<String, String> {
    let exp_pid = expected_pid as i32;
    let q_pid_file = quote_shell_arg_inner(&format!("{agate_dir}/guard.pid"));
    let mut sources: Vec<String> = Vec::with_capacity(3);
    if exp_pid > 1 {
        sources.push(exp_pid.to_string());
    }
    sources.push(format!("$(cat {q_pid_file} 2>/dev/null)"));
    if include_process_scan {
        sources
            .push("$(pgrep -f \"libgamespace_cli\\\\.so guard-daemon\" 2>/dev/null)".to_string());
    }
    let pid_expr = format!("CHECK_PIDS=\"{}\"", sources.join(" "));

    let safe_excludes: BTreeSet<i32> = exclude_pids
        .into_iter()
        .map(|p| p as i32)
        .filter(|&p| p > 1)
        .collect();
    let exclude_guard = if !safe_excludes.is_empty() {
        let joined = safe_excludes
            .iter()
            .map(i32::to_string)
            .collect::<Vec<_>>()
            .join(" ");
        format!("case \" {joined} \" in *\" $P \"*) continue ;; esac; ")
    } else {
        String::new()
    };

    Ok(format!(
        "{pid_expr}; \
for P in $CHECK_PIDS; do \
case \"$P\" in ''|*[!0-9]*) continue ;; esac; \
{exclude_guard}\
if [ \"$P\" -gt 1 ] && kill -0 \"$P\" 2>/dev/null && [ -r \"/proc/$P/cmdline\" ]; then \
CMD=$(tr '\\000' ' ' < \"/proc/$P/cmdline\" 2>/dev/null); \
case \"$CMD\" in *gamespace_cli*guard-daemon*) echo ALIVE; break ;; esac; \
fi; \
done"
    ))
}

/// Port of `buildRestoreSettingCommand` (`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt:116`).
pub fn build_restore_setting_command(
    namespace: String,
    key: String,
    backed_up_value: Option<String>,
) -> Result<String, String> {
    let delete_mode = match backed_up_value.as_deref() {
        None => true,
        Some(v) => v == UNSET_SENTINEL || v == "null" || kotlin_is_blank(v),
    };
    if delete_mode {
        Ok(format!("settings delete {namespace} {key} 2>/dev/null"))
    } else {
        let val = backed_up_value.as_deref().unwrap_or("");
        let quoted = quote_shell_arg_inner(val);
        Ok(format!(
            "settings put {namespace} {key} {quoted} 2>/dev/null"
        ))
    }
}

/// Port of `extractLastJsonLine` (`src/main/kotlin/com/agate/gamebooster/seams/root/RootShellSeam.kt:124`).
pub fn extract_last_json_line(lines: Vec<String>) -> Result<Option<String>, String> {
    for line in lines.iter().rev() {
        let t = kotlin_trim(line);
        if t.starts_with('{') && t.ends_with('}') {
            return Ok(Some(t.to_string()));
        }
    }
    for line in lines.iter().rev() {
        let t = kotlin_trim(line);
        if t.starts_with('{') {
            return Ok(Some(t.to_string()));
        }
    }
    for line in lines.iter().rev() {
        let t = kotlin_trim(line);
        if let Some(idx) = t.find('{')
            && idx > 0
            && t.ends_with('}')
        {
            return Ok(Some(t[idx..].to_string()));
        }
    }
    Ok(None)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shell_quoting_and_uid_match_original() {
        assert_eq!(quote_shell_arg("a'b\0c".into()).unwrap(), "'a'\"'\"'bc'");
        assert_eq!(resolve_current_user_id(1010234).unwrap(), 10);
        assert_eq!(resolve_current_user_id(-1).unwrap(), 0);
    }

    #[test]
    fn guard_and_json_extractors_match_original() {
        let cmd = build_check_guard_alive_command(
            1234,
            vec![99, 55, 55, 1, 0],
            true,
            "/data/adb/agate".into(),
        )
        .unwrap();
        assert!(cmd.contains("CHECK_PIDS=\"1234 $(cat '/data/adb/agate/guard.pid' 2>/dev/null)"));
        assert!(cmd.contains("case \" 55 99 \" in"));
        assert_eq!(
            extract_last_json_line(vec!["warn".into(), "prefix {\"x\":1}".into()]).unwrap(),
            Some("{\"x\":1}".to_string())
        );
        assert_eq!(
            build_restore_setting_command("global".into(), "k".into(), Some("__UNSET__".into()))
                .unwrap(),
            "settings delete global k 2>/dev/null"
        );
    }
}
