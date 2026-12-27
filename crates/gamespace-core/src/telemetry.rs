use crate::config::{
    default_saturation_boost, normalize_refresh_rate, normalize_saturation_boost,
    sanitize_battery_floor, sanitize_max_battery_temp_c, TouchProfile,
};
use crate::detector::extract_last_json_line;
use crate::root_shell::quote_shell_arg;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

pub const JNI_FAIL_THRESHOLD: u32 = 3;
pub const JNI_RETRY_COOLDOWN_MS: i64 = 60_000;

#[derive(Debug, Clone, Default)]
pub struct JniCircuitBreaker {
    consecutive_failures: u32,
    blocked_until_uptime_ms: i64,
}

impl JniCircuitBreaker {
    pub fn is_allowed(&mut self, now_uptime_ms: i64) -> bool {
        if self.blocked_until_uptime_ms == 0 {
            return true;
        }
        if now_uptime_ms >= self.blocked_until_uptime_ms {
            self.blocked_until_uptime_ms = 0;
            self.consecutive_failures = 0;
            true
        } else {
            false
        }
    }

    pub fn record_success(&mut self) {
        self.consecutive_failures = 0;
        self.blocked_until_uptime_ms = 0;
    }

    pub fn record_failure(&mut self, now_uptime_ms: i64) {
        self.consecutive_failures = self.consecutive_failures.saturating_add(1);
        if self.consecutive_failures >= JNI_FAIL_THRESHOLD {
            self.blocked_until_uptime_ms = now_uptime_ms.saturating_add(JNI_RETRY_COOLDOWN_MS);
        }
    }

    pub fn reset(&mut self) {
        self.consecutive_failures = 0;
        self.blocked_until_uptime_ms = 0;
    }
}

pub fn escape_posix_ere(literal: &str) -> String {
    let mut out = String::with_capacity(literal.len() + 8);
    for ch in literal.chars() {
        if matches!(
            ch,
            '.' | '^' | '$' | '*' | '+' | '?' | '(' | ')' | '[' | ']' | '{' | '}' | '|' | '\\'
        ) {
            out.push('\\');
        }
        out.push(ch);
    }
    out
}

pub fn build_posix_ere_surface_pattern(pkg: Option<&str>) -> String {
    match pkg.map(str::trim).filter(|s| !s.is_empty()) {
        Some(p) => format!(
            "(^|[^[:alnum:]_.]){}([^[:alnum:]_.]|$)",
            escape_posix_ere(p)
        ),
        None => "SurfaceView".to_string(),
    }
}

pub fn build_scoped_frame_dump_pattern(cached_layer: Option<&str>, pkg: Option<&str>) -> String {
    match cached_layer.map(str::trim).filter(|s| !s.is_empty()) {
        Some(layer) => escape_posix_ere(layer),
        None => build_posix_ere_surface_pattern(pkg),
    }
}

pub fn unwrap_layer_name(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    if let Some(inner) = trimmed
        .strip_prefix("RequestedLayerState{")
        .and_then(|s| s.strip_suffix('}'))
    {
        let mut cut = inner.len();
        for marker in [" parentId=", " relativeParentId=", " z="] {
            if let Some(idx) = inner.rfind(marker) {
                if idx >= 1 && idx < cut {
                    cut = idx;
                }
            }
        }
        inner[..cut].trim().to_string()
    } else {
        trimmed.to_string()
    }
}

pub fn is_renderable_game_layer(layer: &str) -> bool {
    let t = layer.trim();
    if t.is_empty() {
        return false;
    }
    let lower = t.to_ascii_lowercase();
    !lower.starts_with("background")
        && !lower.starts_with("activityrecord")
        && !lower.starts_with("wallpaper")
        && !lower.starts_with("splash screen")
        && !lower.starts_with("snapshotstartingwindow")
}

fn layer_matches_package(layer: &str, pkg: &str) -> bool {
    layer
        .split(|ch: char| !(ch.is_ascii_alphanumeric() || ch == '_' || ch == '.'))
        .any(|name| name.eq_ignore_ascii_case(pkg))
}

pub fn select_target_layer(raw_lines: &[String], pkg: Option<&str>) -> Option<String> {
    let pkg = pkg.map(str::trim).filter(|s| !s.is_empty());
    let mut fallback = None;
    for line in raw_lines {
        let layer = unwrap_layer_name(line);
        if pkg.is_some_and(|p| !layer_matches_package(&layer, p))
            || !is_renderable_game_layer(&layer)
        {
            continue;
        }
        if layer.to_ascii_lowercase().contains("surfaceview") {
            return Some(layer);
        }
        if pkg.is_some() && fallback.is_none() {
            fallback = Some(layer);
        }
    }
    fallback
}

// Input is grep -A 2 output. Keep each frame with its layer, even when
// grep merges adjacent context groups or the next layer belongs to another app.
pub(crate) fn frame_dump_max(
    lines: &[String],
    cached_layer: Option<&str>,
    pkg: Option<&str>,
) -> Option<i64> {
    let mut preferred = None;
    let mut fallback = None;
    let mut remaining = 0;
    let mut exact = false;
    for line in lines {
        let header = line.trim_start();
        let is_cached = cached_layer.is_some_and(|name| line.contains(name));
        let is_surface = line.to_ascii_lowercase().contains("surfaceview");
        if pkg.map_or(is_surface || is_cached, |p| layer_matches_package(line, p)) {
            exact = is_cached;
            remaining = 3;
        } else if is_surface
            || header.starts_with('+')
            || header.starts_with("RequestedLayerState{")
            || header == "--"
        {
            remaining = 0;
        }
        if remaining == 0 {
            continue;
        }
        remaining -= 1;
        for value in line.split("frame=").skip(1) {
            let digits = value.bytes().take_while(u8::is_ascii_digit).count();
            if let Ok(frame) = value[..digits].parse::<i64>() {
                let best = if exact { &mut preferred } else { &mut fallback };
                *best = Some(best.map_or(frame, |prev: i64| prev.max(frame)));
            }
        }
    }
    preferred.or(fallback)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LatencyParseResult {
    pub fps: i32,
    pub mark_unsupported: bool,
}

pub fn parse_latency_output(lines: &[String], now_ns: i64) -> LatencyParseResult {
    if lines.len() <= 2 {
        return LatencyParseResult {
            fps: 0,
            mark_unsupported: true,
        };
    }
    let window_start = now_ns.saturating_sub(1_000_000_000);
    let mut latest_ts = 0i64;
    let mut count_in_window = 0i32;

    for line in &lines[1..] {
        let mut cols = line.split_whitespace();
        let _ = cols.next();
        let Some(actual_str) = cols.next() else {
            continue;
        };
        let Ok(actual_ns) = actual_str.parse::<i64>() else {
            continue;
        };
        if actual_ns <= 0 || actual_ns == i64::MAX {
            continue;
        }
        if actual_ns > latest_ts {
            latest_ts = actual_ns;
        }
        if actual_ns >= window_start && actual_ns <= now_ns {
            count_in_window += 1;
        }
    }

    if latest_ts == 0 || now_ns <= 0 || latest_ts > now_ns.saturating_add(1_200_000_000) {
        return LatencyParseResult {
            fps: 0,
            mark_unsupported: true,
        };
    }
    if now_ns.saturating_sub(latest_ts) <= 1_200_000_000 && count_in_window > 0 {
        LatencyParseResult {
            fps: count_in_window.clamp(1, 144),
            mark_unsupported: false,
        }
    } else {
        LatencyParseResult {
            fps: 0,
            mark_unsupported: false,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FrameDumpFpsResult {
    pub fps: i32,
    pub next_current_fps: i32,
    pub next_last_frame_count: i64,
    pub next_last_sample_time_ms: i64,
}

pub fn compute_frame_dump_fps(
    current_max_frame: i64,
    now_ms: i64,
    last_frame_count: i64,
    last_sample_time_ms: i64,
    previous_fps: i32,
) -> FrameDumpFpsResult {
    if current_max_frame > 0 && last_frame_count > 0 && current_max_frame >= last_frame_count {
        let dt_ms = now_ms - last_sample_time_ms;
        if (400..=4000).contains(&dt_ms) {
            let d_frames = current_max_frame - last_frame_count;
            let fps = (((d_frames as f64) * 1000.0) / (dt_ms as f64)).round() as i32;
            let clamped = fps.clamp(0, 144);
            FrameDumpFpsResult {
                fps: clamped,
                next_current_fps: clamped,
                next_last_frame_count: current_max_frame,
                next_last_sample_time_ms: now_ms,
            }
        } else if dt_ms > 4000 {
            FrameDumpFpsResult {
                fps: 0,
                next_current_fps: 0,
                next_last_frame_count: current_max_frame,
                next_last_sample_time_ms: now_ms,
            }
        } else {
            FrameDumpFpsResult {
                fps: previous_fps,
                next_current_fps: previous_fps,
                next_last_frame_count: last_frame_count,
                next_last_sample_time_ms: last_sample_time_ms,
            }
        }
    } else if current_max_frame > 0 {
        FrameDumpFpsResult {
            fps: 0,
            next_current_fps: 0,
            next_last_frame_count: current_max_frame,
            next_last_sample_time_ms: now_ms,
        }
    } else {
        FrameDumpFpsResult {
            fps: 0,
            next_current_fps: 0,
            next_last_frame_count: last_frame_count,
            next_last_sample_time_ms: last_sample_time_ms,
        }
    }
}

pub fn sanitize_finite_f32(v: f64, fallback: f32) -> f32 {
    if v.is_finite() {
        let f = v as f32;
        if f.is_finite() {
            return f;
        }
    }
    fallback
}

pub fn sanitize_finite_f64(v: f64, fallback: f64) -> f64 {
    if v.is_finite() {
        v
    } else {
        fallback
    }
}

pub fn resolve_throttling_disabled(
    status_json: Option<&Value>,
    session_thermal_bypass_applied: bool,
    is_thermal_bypass_tripped: bool,
) -> bool {
    let bypass_active = status_json
        .and_then(|v| v.get("thermalBypassActive"))
        .and_then(Value::as_bool)
        .unwrap_or(session_thermal_bypass_applied);
    bypass_active && !is_thermal_bypass_tripped
}

pub fn parse_mem_available_mb<'a, I>(lines: I) -> i64
where
    I: IntoIterator<Item = &'a str>,
{
    for line in lines {
        if let Some(rest) = line.strip_prefix("MemAvailable:") {
            let kb = rest
                .split_whitespace()
                .next()
                .and_then(|tok| tok.parse::<i64>().ok())
                .unwrap_or(0);
            return (kb / 1024).max(0);
        }
    }
    0
}

pub fn should_trip_charge_stop_fail_closed(
    stop_active: bool,
    battery_pct: i32,
    _bat_temp_c: f32,
    floor: i32,
    _max_battery_temp_c: f32,
) -> bool {
    if !stop_active {
        return false;
    }
    let safe_floor = sanitize_battery_floor(floor);
    !(0..=100).contains(&battery_pct) || battery_pct <= safe_floor
}

pub fn should_trip_from_status_json(
    status_json: Option<&Value>,
    floor: i32,
    max_battery_temp_c: f32,
) -> bool {
    let Some(val) = status_json else {
        return true;
    };
    let stop_active = val
        .get("chargeStop")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let battery_pct = val
        .get("batteryPct")
        .and_then(Value::as_i64)
        .map(|v| v as i32)
        .unwrap_or(-1);
    let bat_temp_c = val
        .get("batTempC")
        .and_then(Value::as_f64)
        .map(|v| v as f32)
        .unwrap_or(-1.0);
    should_trip_charge_stop_fail_closed(
        stop_active,
        battery_pct,
        bat_temp_c,
        floor,
        max_battery_temp_c,
    )
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ApplyProfileRequest {
    pub enable_cpu_lock: bool,
    pub touch_profile: TouchProfile,
    pub enable_bypass_charging: bool,
    pub enable_thermal_bypass: bool,
    pub enable_fpsgo_bypass: bool,
    pub perf_level: String,
    pub refresh_rate: i32,
    pub panel_orientation: i32,
    pub battery_floor: i32,
    pub max_bat_temp_c: f32,
    #[serde(default = "default_saturation_boost")]
    pub saturation_boost: f32,
}

pub fn build_apply_json_payload(req: &ApplyProfileRequest) -> Value {
    let rust_level = match req.perf_level.trim().to_ascii_lowercase().as_str() {
        "extreme" => {
            if req.enable_cpu_lock {
                "Extreme"
            } else {
                "Balanced"
            }
        }
        "powersave" | "battery_saver" => "BatterySaver",
        _ => "Balanced",
    };
    let is_battery_saver = rust_level == "BatterySaver";
    let eff = req.touch_profile.effective();
    let safe_floor = sanitize_battery_floor(req.battery_floor);
    let safe_bat_temp = sanitize_max_battery_temp_c(req.max_bat_temp_c);
    let safe_hz = normalize_refresh_rate(req.refresh_rate);
    let safe_orient = req.panel_orientation.clamp(0, 3);
    let safe_sat = normalize_saturation_boost(req.saturation_boost);

    json!({
        "level": rust_level,
        "thermal_bypass": req.enable_thermal_bypass && !is_battery_saver,
        "fpsgo_off": req.enable_fpsgo_bypass && !is_battery_saver,
        "charge_stop": req.enable_bypass_charging && !is_battery_saver,
        "touch_boost": !is_battery_saver,
        "touch_preset": {
            "name": eff.mode_label(),
            "game_mode": eff.game_mode != 0,
            "tap_sensitivity": eff.tap_sensitivity,
            "follow_response": eff.follow_performance,
            "aim_sensitivity": eff.aim_sensitivity,
            "tap_stability": eff.tap_stability,
            "edge_filter": eff.edge_filter,
            "panel_orientation": safe_orient
        },
        "target_refresh_rate": safe_hz,
        "battery_floor_percent": safe_floor,
        "max_battery_temp_c": safe_bat_temp as f64,
        "saturation_boost": ((safe_sat as f64) * 100.0).round() / 100.0
    })
}

pub fn parse_reconcile_reverted(lines: &[String]) -> bool {
    extract_last_json_line(lines)
        .and_then(|s| serde_json::from_str::<Value>(&s).ok())
        .and_then(|v| v.get("reverted").and_then(Value::as_bool))
        .unwrap_or(false)
}

pub fn format_orientation_label(orientation: i32) -> &'static str {
    match orientation.clamp(0, 3) {
        0 => "Portrait 0 (Mode 8 = 0)",
        1 => "Landscape 90 (Mode 8 = 1)",
        2 => "Portrait 180 (Mode 8 = 2)",
        _ => "Landscape 270 (Mode 8 = 3)",
    }
}

pub fn resolve_max_brightness(
    sysfs_max: Option<i32>,
    resource_max: Option<i32>,
    current_raw: Option<i32>,
) -> i32 {
    if let Some(v) = sysfs_max.filter(|v| (255..=65_535).contains(v)) {
        return v;
    }
    if let Some(v) = resource_max.filter(|v| (255..=65_535).contains(v)) {
        return v;
    }
    if let Some(cur) = current_raw.filter(|&v| v > 255) {
        return if cur <= 4095 {
            4095
        } else if cur <= 16_383 {
            16_383
        } else {
            65_535
        };
    }
    255
}

pub fn is_verified_screen_record_cmdline(cmdline: &str) -> bool {
    let trimmed = cmdline.trim();
    if trimmed.is_empty() {
        return false;
    }
    let mut tokens = trimmed.split_whitespace();
    let first = tokens.next().unwrap_or("");
    if first == "screenrecord" || first.ends_with("/screenrecord") {
        return true;
    }
    let is_app_process = matches!(first, "app_process" | "app_process64" | "app_process32")
        || first.ends_with("/app_process")
        || first.ends_with("/app_process64")
        || first.ends_with("/app_process32");
    if is_app_process {
        return tokens.any(|tok| {
            tok == "com.agate.gamebooster.recorder.RootScreenRecorderMain"
                || tok == "RootScreenRecorderMain"
        });
    }
    first == "RootScreenRecorderMain"
        || first == "com.agate.gamebooster.recorder.RootScreenRecorderMain"
}

fn parse_wxh_token(raw: &str) -> Option<(i32, i32)> {
    let cleaned = raw.trim().trim_matches(|c: char| !c.is_ascii_digit() && c != 'x' && c != 'X');
    let (w_str, h_str) = cleaned.split_once('x').or_else(|| cleaned.split_once('X'))?;
    let w = w_str.parse::<i32>().ok()?;
    let h = h_str.parse::<i32>().ok()?;
    if (320..=8192).contains(&w) && (320..=8192).contains(&h) {
        Some((w, h))
    } else {
        None
    }
}

pub fn parse_display_dimensions(lines: &[String]) -> Option<(i32, i32)> {
    let mut override_size: Option<(i32, i32)> = None;
    let mut physical_size: Option<(i32, i32)> = None;

    for line in lines {
        let trimmed = line.trim();
        if let Some(idx) = trimmed.find("cur=") {
            let after = &trimmed[idx + 4..];
            if let Some(tok) = after.split_whitespace().next() {
                if let Some(dims) = parse_wxh_token(tok) {
                    return Some(dims);
                }
            }
        }
        if let Some(rest) = trimmed.strip_prefix("Override size:") {
            if let Some(dims) = parse_wxh_token(rest) {
                override_size = Some(dims);
            }
        } else if let Some(rest) = trimmed.strip_prefix("Physical size:") {
            if let Some(dims) = parse_wxh_token(rest) {
                physical_size = Some(dims);
            }
        }
    }
    override_size.or(physical_size)
}

pub fn compute_centered_portrait_freeform_bounds(screen_w: i32, screen_h: i32) -> (i32, i32, i32, i32) {
    let sw = screen_w.max(320);
    let sh = screen_h.max(320);
    let (raw_w, raw_h) = if sw > sh {
        let h = ((sh as f32) * 0.82).round() as i32;
        let max_w = ((sw as f32) * 0.45).round() as i32;
        let w = (((h as f32) * 0.5625).round() as i32).clamp(360.min(max_w), max_w);
        (w, h)
    } else {
        let w = ((sw as f32) * 0.78).round() as i32;
        let h = ((sh as f32) * 0.62).round() as i32;
        (w, h)
    };
    let win_w = raw_w.clamp(200.min(sw), (sw - 32).max(200.min(sw)));
    let win_h = raw_h.clamp(240.min(sh), (sh - 64).max(240.min(sh)));
    let left = ((sw - win_w) / 2).max(0);
    let top = ((sh - win_h) / 2).max(0);
    (left, top, left + win_w, top + win_h)
}

pub fn parse_freeform_task_id(lines: &[String], package_name: &str) -> Option<i32> {
    let pkg = package_name.trim();
    if pkg.is_empty() {
        return None;
    }
    for line in lines {
        if !line.contains(pkg) {
            continue;
        }
        if let Some(idx) = line.find("taskId=") {
            let digits: String = line[idx + 7..]
                .chars()
                .take_while(|c| c.is_ascii_digit())
                .collect();
            if let Ok(id) = digits.parse::<i32>() {
                if id > 0 {
                    return Some(id);
                }
            }
        }
        if let Some(idx) = line.find(" #") {
            let digits: String = line[idx + 2..]
                .chars()
                .take_while(|c| c.is_ascii_digit())
                .collect();
            if let Ok(id) = digits.parse::<i32>() {
                if id > 0 {
                    return Some(id);
                }
            }
        }
    }
    None
}

pub fn has_am_start_succeeded(output_lines: &[String]) -> bool {
    let mut has_starting = false;
    for raw in output_lines {
        let t = raw.trim();
        if t.starts_with("Starting:") {
            has_starting = true;
        }
        let low = t.to_ascii_lowercase();
        if low.starts_with("error")
            || low.starts_with("exception")
            || t.contains("SecurityException")
            || t.contains("ActivityNotFoundException")
        {
            return false;
        }
    }
    has_starting
}

pub fn build_restore_setting_command(
    namespace: &str,
    key: &str,
    backed_up_value: Option<&str>,
) -> String {
    match backed_up_value.map(str::trim) {
        None | Some("") | Some("__UNSET__") | Some("null") => {
            format!("settings delete {} {} 2>/dev/null", namespace, key)
        }
        Some(prev) => format!(
            "settings put {} {} {} 2>/dev/null",
            namespace,
            key,
            quote_shell_arg(prev)
        ),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn game_fps_ignores_other_surfaces_and_package_prefixes() {
        let pkg = Some("org.example.game");
        let target = "SurfaceView[org.example.game/Main]#2";
        let mut lines = vec![
            "SurfaceView[org.example.gamebeta/Main]#1".to_owned(),
            "SurfaceView[org.example.game.extra/Main]#2".to_owned(),
            "SurfaceView[other.org.example.game/Main]#3".to_owned(),
            "  frame=9000".to_owned(),
        ];
        assert_eq!(select_target_layer(&lines, pkg), None);
        assert_eq!(frame_dump_max(&lines, None, pkg), None);
        lines.extend([
            target.to_owned(),
            "  frame=120 size=720x480".to_owned(),
            "SurfaceView[org.example.video/Main]#3 frame=8000".to_owned(),
            "SurfaceView[org.example.game/Second]#4 frame=300".to_owned(),
        ]);
        assert_eq!(select_target_layer(&lines, pkg).as_deref(), Some(target));
        assert_eq!(frame_dump_max(&lines, Some(target), pkg), Some(120));
        assert_eq!(frame_dump_max(&lines, None, pkg), Some(300));
        assert_eq!(frame_dump_max(&lines, None, None), Some(9000));
    }

    #[test]
    fn layer_names_patterns_latency_and_frame_dump_fps() {
        assert_eq!(
            unwrap_layer_name(
                "RequestedLayerState{SurfaceView[com.example.game/Activity]#1 parentId=42 relativeParentId=-1 z=0}"
            ),
            "SurfaceView[com.example.game/Activity]#1"
        );
        assert_eq!(unwrap_layer_name("   "), "");
        assert!(!is_renderable_game_layer(""));
        assert!(!is_renderable_game_layer("Background for Window"));
        assert!(!is_renderable_game_layer("ActivityRecord{123 u0 pkg}"));
        assert!(!is_renderable_game_layer("Wallpaper BBQ wrapper#0"));
        assert!(!is_renderable_game_layer("Splash Screen com.game#0"));
        assert!(!is_renderable_game_layer("SnapshotStartingWindow for task"));
        assert!(is_renderable_game_layer(
            "SurfaceView[com.miHoYo.GenshinImpact/Activity]#0"
        ));

        assert_eq!(build_posix_ere_surface_pattern(None), "SurfaceView");
        assert_eq!(build_posix_ere_surface_pattern(Some("   ")), "SurfaceView");
        assert_eq!(
            build_posix_ere_surface_pattern(Some("com.miHoYo.GenshinImpact")),
            r"(^|[^[:alnum:]_.])com\.miHoYo\.GenshinImpact([^[:alnum:]_.]|$)"
        );
        assert_eq!(
            build_posix_ere_surface_pattern(Some("com.a$b+c[0](x)")),
            r"(^|[^[:alnum:]_.])com\.a\$b\+c\[0\]\(x\)([^[:alnum:]_.]|$)"
        );
        assert_eq!(
            build_scoped_frame_dump_pattern(
                Some("SurfaceView[com.miHoYo.GenshinImpact/Activity]#0"),
                Some("com.miHoYo.GenshinImpact")
            ),
            r"SurfaceView\[com\.miHoYo\.GenshinImpact/Activity\]#0"
        );

        let now_ns = 10_000_000_000i64;
        assert_eq!(
            parse_latency_output(&["8333333".to_string()], now_ns),
            LatencyParseResult {
                fps: 0,
                mark_unsupported: true
            }
        );
        let mut blast = vec!["8333333".to_string()];
        blast.extend((0..128).map(|_| "0\t0\t0".to_string()));
        assert_eq!(
            parse_latency_output(&blast, now_ns),
            LatencyParseResult {
                fps: 0,
                mark_unsupported: true
            }
        );
        let mut valid = vec!["16666666".to_string()];
        for i in 1..=60 {
            let ts = now_ns - i * 16_000_000;
            valid.push(format!("{}\t{}\t{}", ts - 1_000_000, ts, ts + 1_000_000));
        }
        assert_eq!(
            parse_latency_output(&valid, now_ns),
            LatencyParseResult {
                fps: 60,
                mark_unsupported: false
            }
        );

        // An app-relative clock cannot validate a system presentation timestamp.
        assert!(parse_latency_output(&valid, 5_000_000_000).mark_unsupported);
        assert!(parse_latency_output(&valid, 0).mark_unsupported);

        let short = compute_frame_dump_fps(120, 1_250, 100, 1_000, 90);
        assert_eq!(short.fps, 90);
        assert_eq!(short.next_last_frame_count, 100);
        let normal = compute_frame_dump_fps(160, 2_000, 100, 1_000, 90);
        assert_eq!(normal.fps, 60);
        assert_eq!(normal.next_last_frame_count, 160);
        let stale = compute_frame_dump_fps(500, 8_000, 160, 2_000, 60);
        assert_eq!(stale.fps, 0);
        assert_eq!(stale.next_last_frame_count, 500);
    }

    #[test]
    fn circuit_breaker_power_apply_json_and_tools_helpers() {
        let mut cb = JniCircuitBreaker::default();
        assert!(cb.is_allowed(1_000));
        cb.record_failure(1_000);
        cb.record_failure(2_000);
        assert!(cb.is_allowed(2_500));
        cb.record_success();
        cb.record_failure(3_000);
        cb.record_failure(4_000);
        cb.record_failure(5_000);
        assert!(!cb.is_allowed(5_001));
        assert!(!cb.is_allowed(5_000 + JNI_RETRY_COOLDOWN_MS - 1));
        assert!(cb.is_allowed(5_000 + JNI_RETRY_COOLDOWN_MS));

        assert_eq!(
            parse_mem_available_mb(["MemTotal: 8000000 kB", "MemAvailable: 5242880 kB"]),
            5120
        );
        assert_eq!(parse_mem_available_mb(["MemAvailable: bad"]), 0);

        assert!(should_trip_from_status_json(None, 20, 48.0));
        assert!(!should_trip_from_status_json(
            Some(&json!({"batteryPct": 65, "batTempC": 49.0, "chargeStop": true})),
            20,
            48.0
        ));
        assert!(should_trip_from_status_json(
            Some(&json!({"batteryPct": 20, "batTempC": 39.5, "chargeStop": true})),
            20,
            48.0
        ));
        assert!(!should_trip_from_status_json(
            Some(&json!({"batteryPct": 12, "batTempC": 52.0, "chargeStop": false})),
            20,
            48.0
        ));

        let payload = build_apply_json_payload(&ApplyProfileRequest {
            enable_cpu_lock: true,
            touch_profile: TouchProfile {
                is_custom: true,
                game_mode: 1,
                tap_sensitivity: 5,
                follow_performance: 3,
                aim_sensitivity: 3,
                tap_stability: 3,
                edge_filter: 2,
            },
            enable_bypass_charging: true,
            enable_thermal_bypass: true,
            enable_fpsgo_bypass: true,
            perf_level: "EXTREME".to_string(),
            refresh_rate: 90,
            panel_orientation: 3,
            battery_floor: 5,
            max_bat_temp_c: 99.0,
            saturation_boost: 1.45,
        });
        assert_eq!(payload["level"], "Extreme");
        assert_eq!(payload["battery_floor_percent"], 10);
        assert_eq!(payload["max_battery_temp_c"], 55.0);
        assert_eq!(payload["touch_preset"]["edge_filter"], 2);
        assert_eq!(payload["saturation_boost"], 1.45);

        let eco = build_apply_json_payload(&ApplyProfileRequest {
            enable_cpu_lock: true,
            touch_profile: TouchProfile::default_profile(),
            enable_bypass_charging: true,
            enable_thermal_bypass: true,
            enable_fpsgo_bypass: true,
            perf_level: "powersave".to_string(),
            refresh_rate: 144,
            panel_orientation: 9,
            battery_floor: 25,
            max_bat_temp_c: f32::NAN,
            saturation_boost: 1.35,
        });
        assert_eq!(eco["level"], "BatterySaver");
        assert_eq!(eco["thermal_bypass"], false);
        assert_eq!(eco["touch_boost"], false);
        assert_eq!(eco["target_refresh_rate"], 120);
        assert_eq!(eco["saturation_boost"], 1.35);

        // Legacy ApplyProfileRequest JSON without saturationBoost defaults to 1.0
        let legacy_req: ApplyProfileRequest = serde_json::from_str(
            r#"{
                "enableCpuLock": true,
                "touchProfile": {},
                "enableBypassCharging": false,
                "enableThermalBypass": false,
                "enableFpsgoBypass": false,
                "perfLevel": "balanced",
                "refreshRate": 120,
                "panelOrientation": 1,
                "batteryFloor": 20,
                "maxBatTempC": 48.0
            }"#,
        )
        .unwrap();
        assert!((legacy_req.saturation_boost - 1.0).abs() < 1e-6);

        assert_eq!(resolve_max_brightness(Some(4095), Some(255), Some(1200)), 4095);
        assert_eq!(resolve_max_brightness(None, Some(2047), Some(100)), 2047);
        assert_eq!(resolve_max_brightness(None, None, Some(1800)), 4095);
        assert_eq!(resolve_max_brightness(None, None, Some(8000)), 16383);
        assert_eq!(resolve_max_brightness(None, None, Some(180)), 255);

        assert!(is_verified_screen_record_cmdline("/system/bin/screenrecord --bit-rate 12000000 /tmp/a.mp4"));
        assert!(is_verified_screen_record_cmdline(
            "/system/bin/app_process64 / com.agate.gamebooster.recorder.RootScreenRecorderMain --output /tmp/a.mp4"
        ));
        assert!(is_verified_screen_record_cmdline(
            "app_process / com.agate.gamebooster.recorder.RootScreenRecorderMain --output /tmp/a.mp4"
        ));
        assert!(!is_verified_screen_record_cmdline("sh -c screenrecord /tmp/a.mp4"));
        assert!(!is_verified_screen_record_cmdline(
            "sh -c app_process / com.agate.gamebooster.recorder.RootScreenRecorderMain"
        ));
        assert!(!is_verified_screen_record_cmdline("app_process / com.other.App"));
        assert!(!is_verified_screen_record_cmdline("/system/bin/myscreenrecord"));

        assert_eq!(
            parse_display_dimensions(&[
                "  init=1080x2400 440dpi cur=2400x1080 app=2400x1080 rng=1080x1080-2400x2400".to_string(),
                "Physical size: 1080x2400".to_string(),
            ]),
            Some((2400, 1080))
        );
        assert_eq!(
            parse_display_dimensions(&["Physical size: 1080x2400".to_string()]),
            Some((1080, 2400))
        );
        let (l, t, r, b) = compute_centered_portrait_freeform_bounds(2400, 1080);
        assert!(l > 0 && t > 0 && r > l && b > t && (r - l) < (b - t));
        let (pl, pt, pr, pb) = compute_centered_portrait_freeform_bounds(1080, 2400);
        assert!(pl > 0 && pt > 0 && pr > pl && pb > pt && (pr - pl) < (pb - pt));
        assert_eq!(
            parse_freeform_task_id(
                &["  Task{8d3b2 #142 type=standard A=10220:com.whatsapp U=0 visible=true}".to_string()],
                "com.whatsapp"
            ),
            Some(142)
        );
        assert_eq!(
            parse_freeform_task_id(
                &["  taskId=88: com.telegram.messenger/org.telegram.ui.LaunchActivity bounds=[0,0][500,900]".to_string()],
                "com.telegram.messenger"
            ),
            Some(88)
        );

        assert!(has_am_start_succeeded(&["Starting: Intent { cmp=a/.B }".to_string()]));
        assert!(!has_am_start_succeeded(&[
            "Starting: Intent { cmp=a/.B }".to_string(),
            "java.lang.SecurityException: denied".to_string()
        ]));

        assert_eq!(
            build_restore_setting_command("global", "usage_and_diagnostics_enabled", Some("1")),
            "settings put global usage_and_diagnostics_enabled '1' 2>/dev/null"
        );
        assert_eq!(
            build_restore_setting_command("global", "usage_and_diagnostics_enabled", Some("__UNSET__")),
            "settings delete global usage_and_diagnostics_enabled 2>/dev/null"
        );
        assert_eq!(
            build_restore_setting_command("secure", "send_action_app_error", None),
            "settings delete secure send_action_app_error 2>/dev/null"
        );

        assert!(parse_reconcile_reverted(&[
            "Deleted 1 rows".to_string(),
            r#"{"reverted":true}"#.to_string()
        ]));
        assert!(!parse_reconcile_reverted(&[r#"{"reverted":false}"#.to_string()]));

        assert!(!resolve_throttling_disabled(
            Some(&json!({"thermalBypassActive": false})),
            true,
            false
        ));
        assert!(resolve_throttling_disabled(
            Some(&json!({"thermalBypassActive": true})),
            false,
            false
        ));
        assert!(!resolve_throttling_disabled(
            Some(&json!({"thermalBypassActive": true})),
            true,
            true
        ));
    }
}
