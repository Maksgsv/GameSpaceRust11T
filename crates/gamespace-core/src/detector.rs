use crate::root_shell::quote_shell_arg;
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

pub const DEFAULT_AGATE_DIR: &str = "/data/adb/agate";

pub const IGNORED_PKGS: &[&str] = &[
    "com.android.systemui",
    "android",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller",
    "com.android.gms",
    "com.android.vending",
    "com.android.webview",
    "com.google.android.webview",
    "com.android.inputmethod.latin",
];

pub fn is_ignored_transition_package_name(pkg: &str) -> bool {
    let lower = pkg.trim().to_ascii_lowercase();
    if lower.is_empty() {
        return true;
    }
    if lower.starts_with("com.agate.gamebooster") {
        return true;
    }
    if IGNORED_PKGS.contains(&lower.as_str()) {
        return true;
    }
    if lower.contains("inputmethod") || lower.contains("keyboard") {
        return true;
    }
    lower
        .split('.')
        .any(|seg| matches!(seg, "ime" | "login" | "auth" | "oauth"))
}

pub fn compute_usage_event_window_start(last_event_timestamp_ms: i64, now_ms: i64) -> i64 {
    if now_ms <= 0 {
        return 0;
    }
    if last_event_timestamp_ms <= 0 || last_event_timestamp_ms > now_ms.saturating_add(1_000) {
        return (now_ms - 2_000).max(0);
    }
    let min_window = (now_ms - 8_000).max(0);
    (last_event_timestamp_ms - 500).max(min_window)
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ForegroundEventInput {
    pub package_name: String,
    pub timestamp_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ForegroundEventSelection {
    pub package_name: Option<String>,
    pub next_cursor_ms: i64,
}

pub fn select_latest_foreground_event(
    events: &[ForegroundEventInput],
    last_event_timestamp_ms: i64,
) -> ForegroundEventSelection {
    let mut best_pkg: Option<String> = None;
    let mut best_ts: i64 = last_event_timestamp_ms;

    for ev in events {
        let trimmed = ev.package_name.trim();
        if trimmed.is_empty() || is_ignored_transition_package_name(trimmed) {
            continue;
        }
        if ev.timestamp_ms >= best_ts {
            best_ts = ev.timestamp_ms;
            best_pkg = Some(trimmed.to_string());
        }
    }

    let next_cursor_ms = if best_pkg.is_some() {
        best_ts.saturating_add(1)
    } else {
        last_event_timestamp_ms
    };
    ForegroundEventSelection {
        package_name: best_pkg,
        next_cursor_ms,
    }
}

pub fn extract_last_json_line(lines: &[String]) -> Option<String> {
    if let Some(found) = lines.iter().rev().find_map(|line| {
        let t = line.trim();
        if t.starts_with('{') && t.ends_with('}') {
            Some(t.to_string())
        } else {
            None
        }
    }) {
        return Some(found);
    }
    if let Some(found) = lines.iter().rev().find_map(|line| {
        let t = line.trim();
        if t.starts_with('{') {
            Some(t.to_string())
        } else {
            None
        }
    }) {
        return Some(found);
    }
    lines.iter().rev().find_map(|line| {
        let t = line.trim();
        let idx = t.find('{')?;
        if idx > 0 && t.ends_with('}') {
            Some(t[idx..].to_string())
        } else {
            None
        }
    })
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ParsedProcCheck {
    pub alive: BTreeSet<String>,
    pub foreground: Option<String>,
}

/// None means the probe failed. Only a complete CLI response may end a session.
pub fn parse_proc_check_response(lines: &[String]) -> Option<ParsedProcCheck> {
    let raw = extract_last_json_line(lines)?;
    let value: serde_json::Value = serde_json::from_str(&raw).ok()?;
    let mut alive = BTreeSet::new();
    for item in value.get("alive")?.as_array()? {
        let pkg = item.as_str()?.trim();
        if !pkg.is_empty() && pkg != "null" {
            alive.insert(pkg.to_owned());
        }
    }
    let foreground = match value.get("foreground")? {
        serde_json::Value::Null => None,
        serde_json::Value::String(pkg) => match pkg.trim() {
            "" | "null" => None,
            pkg if alive.contains(pkg) => Some(pkg.to_owned()),
            _ => return None,
        },
        _ => return None,
    };
    Some(ParsedProcCheck { alive, foreground })
}

pub fn is_thermal_reading_valid(temp_c: f32) -> bool {
    temp_c.is_finite() && temp_c > 0.0
}

pub fn is_thermal_threshold_exceeded(temp_c: f32, threshold_c: f32) -> bool {
    is_thermal_reading_valid(temp_c) && threshold_c.is_finite() && temp_c >= threshold_c
}

pub fn guard_perf_for_standalone(pass_through_boost: bool, perf: &str) -> String {
    if pass_through_boost && perf != "powersave" {
        perf.to_string()
    } else if pass_through_boost {
        "balanced".to_string()
    } else {
        "powersave".to_string()
    }
}

pub fn build_prepare_state_dir_command(agate_dir: &str) -> String {
    let q_dir = quote_shell_arg(agate_dir);
    let q_legacy_cli = quote_shell_arg(&format!("{}/gamespace_cli", agate_dir));
    let q_legacy_guard = quote_shell_arg(&format!("{}/gamespace_guard", agate_dir));
    format!(
        "mkdir -p {q_dir} && chmod 700 {q_dir} && chown 0:0 {q_dir} && (rm -f {q_legacy_cli} {q_legacy_guard} 2>/dev/null || true)"
    )
}

pub fn build_stop_old_guard_pid_snippet(agate_dir: &str) -> String {
    let q_pid_file = quote_shell_arg(&format!("{}/guard.pid", agate_dir));
    format!(
        "if [ -f {q_pid_file} ]; then \
OLD_PID=$(cat {q_pid_file} 2>/dev/null); \
case \"$OLD_PID\" in ''|*[!0-9]*) OLD_PID=\"\" ;; esac; \
if [ -n \"$OLD_PID\" ] && [ \"$OLD_PID\" -gt 1 ] && [ -r \"/proc/$OLD_PID/cmdline\" ]; then \
CMDLINE=$(tr '\\000' ' ' < \"/proc/$OLD_PID/cmdline\" 2>/dev/null); \
case \"$CMDLINE\" in *gamespace_cli*guard-daemon*) \
echo \"OLD_PID=$OLD_PID\"; \
kill -TERM \"$OLD_PID\" 2>/dev/null || true; \
echo SIGNALED ;; \
esac; fi; fi"
    )
}

pub fn build_check_guard_alive_command(
    expected_pid: Option<i32>,
    exclude_pids: &[i32],
    include_process_scan: bool,
    agate_dir: &str,
) -> String {
    let q_pid_file = quote_shell_arg(&format!("{}/guard.pid", agate_dir));
    let mut sources = Vec::new();
    if let Some(pid) = expected_pid.filter(|&p| p > 1) {
        sources.push(pid.to_string());
    }
    sources.push(format!("$(cat {} 2>/dev/null)", q_pid_file));
    if include_process_scan {
        sources.push("$(pgrep -f \"libgamespace_cli\\.so guard-daemon\" 2>/dev/null)".to_string());
    }
    let mut sorted_excludes: Vec<i32> = exclude_pids.iter().copied().filter(|&p| p > 1).collect();
    sorted_excludes.sort_unstable();
    sorted_excludes.dedup();

    let exclude_clause = if sorted_excludes.is_empty() {
        String::new()
    } else {
        let joined = sorted_excludes
            .iter()
            .map(ToString::to_string)
            .collect::<Vec<_>>()
            .join(" ");
        format!("case \" {} \" in *\" $P \"*) continue ;; esac; ", joined)
    };

    format!(
        "CHECK_PIDS=\"{}\"; for P in $CHECK_PIDS; do \
case \"$P\" in ''|*[!0-9]*) continue ;; esac; \
[ \"$P\" -gt 1 ] || continue; \
{}\
if kill -0 \"$P\" 2>/dev/null && [ -r \"/proc/$P/cmdline\" ]; then \
CMDLINE=$(tr '\\000' ' ' < \"/proc/$P/cmdline\" 2>/dev/null); \
case \"$CMDLINE\" in *gamespace_cli*guard-daemon*) echo ALIVE; break ;; esac; \
fi; done",
        sources.join(" "),
        exclude_clause
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ignored_package_classifier_matches_system_and_preserves_authenticators() {
        for ignored in [
            "com.agate.gamebooster",
            "com.agate.gamebooster.debug",
            "com.android.systemui",
            "android",
            "com.android.webview",
            "com.google.android.webview",
            "com.touchtype.swiftkey.keyboard",
            "com.vendor.inputmethod.pinyin",
            "com.example.game.ime",
            "com.example.oauth.login",
            "com.example.sso.auth",
        ] {
            assert!(
                is_ignored_transition_package_name(ignored),
                "expected ignored: {}",
                ignored
            );
        }
        for allowed in [
            "com.google.android.apps.authenticator2",
            "com.authy.authy",
            "com.microsoft.azureauthenticator",
            "com.example.imessage",
            "com.miHoYo.GenshinImpact",
            "com.mobile.legends",
        ] {
            assert!(
                !is_ignored_transition_package_name(allowed),
                "expected NOT ignored: {}",
                allowed
            );
        }
    }

    #[test]
    fn usage_event_window_and_selection_handle_skew_and_ties() {
        let now = 1_700_000_010_000i64;
        assert_eq!(compute_usage_event_window_start(0, 0), 0);
        assert_eq!(compute_usage_event_window_start(0, now), now - 2_000);
        assert_eq!(compute_usage_event_window_start(-50, now), now - 2_000);
        assert_eq!(compute_usage_event_window_start(0, 500), 0);
        assert_eq!(compute_usage_event_window_start(now - 1_000, now), now - 1_500);
        assert_eq!(compute_usage_event_window_start(now - 30_000, now), now - 8_000);
        assert_eq!(compute_usage_event_window_start(now + 60_000, now), now - 2_000);
        assert_eq!(compute_usage_event_window_start(10_300, 10_000), 9_800);
        assert_eq!(compute_usage_event_window_start(11_001, 10_000), 8_000);

        let sel1 = select_latest_foreground_event(
            &[
                ForegroundEventInput {
                    package_name: "com.miui.home".to_string(),
                    timestamp_ms: 1000,
                },
                ForegroundEventInput {
                    package_name: "com.android.systemui".to_string(),
                    timestamp_ms: 1100,
                },
                ForegroundEventInput {
                    package_name: "com.agate.gamebooster".to_string(),
                    timestamp_ms: 1200,
                },
            ],
            1000,
        );
        assert_eq!(sel1.package_name.as_deref(), Some("com.miui.home"));
        assert_eq!(sel1.next_cursor_ms, 1001);

        let sel2 = select_latest_foreground_event(
            &[
                ForegroundEventInput {
                    package_name: "com.miui.home".to_string(),
                    timestamp_ms: 1000,
                },
                ForegroundEventInput {
                    package_name: "com.android.systemui".to_string(),
                    timestamp_ms: 1100,
                },
            ],
            sel1.next_cursor_ms,
        );
        assert_eq!(sel2.package_name, None);
        assert_eq!(sel2.next_cursor_ms, 1001);

        let sel3 = select_latest_foreground_event(
            &[
                ForegroundEventInput {
                    package_name: "".to_string(),
                    timestamp_ms: 2500,
                },
                ForegroundEventInput {
                    package_name: "com.miui.home".to_string(),
                    timestamp_ms: 2500,
                },
                ForegroundEventInput {
                    package_name: "com.miHoYo.GenshinImpact".to_string(),
                    timestamp_ms: 2500,
                },
                ForegroundEventInput {
                    package_name: "com.example.game.ime".to_string(),
                    timestamp_ms: 2600,
                },
            ],
            2000,
        );
        assert_eq!(sel3.package_name.as_deref(), Some("com.miHoYo.GenshinImpact"));
        assert_eq!(sel3.next_cursor_ms, 2501);
    }

    #[test]
    fn proc_check_and_thermal_and_guard_builders() {
        let p1 = parse_proc_check_response(&[
            "WARNING: linker noise".to_string(),
            r#"{"alive":["com.miHoYo.GenshinImpact","com.tencent.ig"],"foreground":"com.miHoYo.GenshinImpact"}"#.to_string(),
        ]).unwrap();
        assert!(p1.alive.contains("com.miHoYo.GenshinImpact"));
        assert!(p1.alive.contains("com.tencent.ig"));
        assert_eq!(p1.foreground.as_deref(), Some("com.miHoYo.GenshinImpact"));

        let p2 = parse_proc_check_response(&[
            r#"{"alive":["com.tencent.ig","","null"],"foreground":"null"}"#.to_string(),
        ]).unwrap();
        assert_eq!(p2.alive.len(), 1);
        assert_eq!(p2.foreground, None);
        assert_eq!(parse_proc_check_response(&[]), None);
        for bad in [r#"{corrupt"#, "{}", r#"{"alive":null,"foreground":null}"#,
                    r#"{"alive":[5],"foreground":null}"#, r#"{"alive":[]}"#,
                    r#"{"alive":[],"foreground":"missing"}"#] {
            assert_eq!(parse_proc_check_response(&[bad.into()]), None);
        }
        assert_eq!(
            parse_proc_check_response(&[r#"{"alive":[],"foreground":null}"#.into()]),
            Some(ParsedProcCheck::default())
        );

        assert!(!is_thermal_reading_valid(f32::NAN));
        assert!(!is_thermal_reading_valid(0.0));
        assert!(is_thermal_reading_valid(42.5));
        assert!(!is_thermal_threshold_exceeded(47.9, 48.0));
        assert!(is_thermal_threshold_exceeded(48.0, 48.0));

        let prep = build_prepare_state_dir_command("/data/adb/agate");
        assert!(prep.contains("mkdir -p '/data/adb/agate'"));
        assert!(prep.contains("&& (rm -f '/data/adb/agate/gamespace_cli' '/data/adb/agate/gamespace_guard' 2>/dev/null || true)"));

        let stop = build_stop_old_guard_pid_snippet("/data/adb/agate");
        assert!(stop.contains("OLD_PID=$OLD_PID"));
        assert!(stop.contains("*gamespace_cli*guard-daemon*"));

        let alive_cmd =
            build_check_guard_alive_command(Some(4321), &[2222, 1111], false, "/data/adb/agate");
        assert!(alive_cmd.contains("4321"));
        assert!(alive_cmd.contains("case \" 1111 2222 \" in *\" $P \"*) continue ;; esac;"));
        assert!(!alive_cmd.contains("pgrep"));

        let scan_cmd = build_check_guard_alive_command(None, &[], true, "/data/adb/agate");
        assert!(scan_cmd.contains("pgrep -f"));
    }
}
