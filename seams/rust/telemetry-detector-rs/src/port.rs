//! The Rust port of `src/main/kotlin/com/agate/gamebooster/seams/telemetry/`.

#![forbid(unsafe_code)]

const LAYER_META_MARKERS: [&str; 3] = [" parentId=", " relativeParentId=", " z="];
const IGNORED_PKGS: [&str; 11] = [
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

fn jvm_bmp_decimal_digit(c: char) -> Option<u32> {
    let cp = c as u32;
    const BASES: [u32; 37] = [
        0x0030, 0x0660, 0x06F0, 0x07C0, 0x0966, 0x09E6, 0x0A66, 0x0AE6, 0x0B66, 0x0BE6, 0x0C66,
        0x0CE6, 0x0D66, 0x0DE6, 0x0E50, 0x0ED0, 0x0F20, 0x1040, 0x1090, 0x17E0, 0x1810, 0x1946,
        0x19D0, 0x1A80, 0x1A90, 0x1B50, 0x1BB0, 0x1C40, 0x1C50, 0xA620, 0xA8D0, 0xA900, 0xA9D0,
        0xA9F0, 0xAA50, 0xABF0, 0xFF10,
    ];
    for base in BASES {
        if cp >= base && cp < base + 10 {
            return Some(cp - base);
        }
    }
    None
}

fn jvm_parse_i64(s: &str) -> Option<i64> {
    let mut chars = s.chars();
    let first = chars.next()?;
    let (neg, first_digit_char) = match first {
        '-' => (true, chars.next()?),
        '+' => (false, chars.next()?),
        c => (false, c),
    };
    let limit: i64 = if neg { i64::MIN } else { -i64::MAX };
    let multmin: i64 = limit / 10;
    let d0 = i64::from(jvm_bmp_decimal_digit(first_digit_char)?);
    let mut result: i64 = -d0;
    for ch in chars {
        let d = i64::from(jvm_bmp_decimal_digit(ch)?);
        if result < multmin {
            return None;
        }
        result *= 10;
        if result < limit + d {
            return None;
        }
        result -= d;
    }
    Some(if neg { result } else { -result })
}

fn is_java_regex_ws(b: u8) -> bool {
    matches!(b, b' ' | b'\t' | b'\n' | 0x0B | 0x0C | b'\r')
}

fn split_java_ws(s: &str) -> Vec<&str> {
    let bytes = s.as_bytes();
    let mut parts = Vec::new();
    let mut start = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        if is_java_regex_ws(bytes[i]) {
            parts.push(&s[start..i]);
            while i < bytes.len() && is_java_regex_ws(bytes[i]) {
                i += 1;
            }
            start = i;
        } else {
            i += 1;
        }
    }
    parts.push(&s[start..]);
    parts
}

fn jvm_float_round_to_int(x: f32) -> i32 {
    (f64::from(x) + 0.5_f64).floor() as i32
}

fn kotlin_coerce_in_f32(v: f32, min: f32, max: f32) -> f32 {
    if v < min {
        min
    } else if v > max {
        max
    } else {
        v
    }
}

fn starts_with_ignore_case_ascii_prefix(s: &str, ascii_prefix: &str) -> bool {
    let mut s_chars = s.chars();
    for p_ch in ascii_prefix.chars() {
        let Some(c) = s_chars.next() else {
            return false;
        };
        if !c.eq_ignore_ascii_case(&p_ch)
            && !(c == '\u{212A}' && p_ch.eq_ignore_ascii_case(&'k'))
            && !(c == '\u{017F}' && p_ch.eq_ignore_ascii_case(&'s'))
            && !(matches!(c, '\u{0130}' | '\u{0131}') && p_ch.eq_ignore_ascii_case(&'i'))
        {
            return false;
        }
    }
    true
}

fn escape_posix_ere_inner(literal: &str) -> String {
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

/// Port of `escapePosixEre` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:24`).
pub fn escape_posix_ere(literal: String) -> Result<String, String> {
    Ok(escape_posix_ere_inner(&literal))
}

fn build_posix_ere_surface_pattern_inner(pkg: Option<&str>) -> String {
    match pkg.map(kotlin_trim) {
        Some(t) if !t.is_empty() => format!("({}|SurfaceView)", escape_posix_ere_inner(t)),
        _ => "SurfaceView".to_string(),
    }
}

/// Port of `buildPosixEreSurfacePattern` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:28`).
pub fn build_posix_ere_surface_pattern(pkg: Option<String>) -> Result<String, String> {
    Ok(build_posix_ere_surface_pattern_inner(pkg.as_deref()))
}

/// Port of `buildScopedFrameDumpPattern` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:34`).
pub fn build_scoped_frame_dump_pattern(
    cached_layer_name: Option<String>,
    pkg: Option<String>,
) -> Result<String, String> {
    if let Some(layer) = cached_layer_name.as_deref().map(kotlin_trim)
        && !layer.is_empty()
    {
        return Ok(escape_posix_ere_inner(layer));
    }
    Ok(build_posix_ere_surface_pattern_inner(pkg.as_deref()))
}

/// Port of `unwrapLayerName` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:42`).
pub fn unwrap_layer_name(raw: String) -> Result<String, String> {
    let trimmed = kotlin_trim(&raw);
    let Some(rest) = trimmed.strip_prefix("RequestedLayerState{") else {
        return Ok(trimmed.to_string());
    };
    let Some(inner) = rest.strip_suffix('}') else {
        return Ok(trimmed.to_string());
    };
    let body = kotlin_trim(inner);
    let mut meta_idx = usize::MAX;
    for marker in LAYER_META_MARKERS {
        if let Some(idx) = body.rfind(marker)
            && idx >= 1
            && idx < meta_idx
        {
            meta_idx = idx;
        }
    }
    let sliced = if meta_idx != usize::MAX {
        &body[..meta_idx]
    } else {
        body
    };
    Ok(kotlin_trim(sliced).to_string())
}

/// Port of `isRenderableGameLayer` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:58`).
pub fn is_renderable_game_layer(layer: String) -> Result<bool, String> {
    if layer.is_empty() {
        return Ok(false);
    }
    Ok(!starts_with_ignore_case_ascii_prefix(&layer, "Background")
        && !starts_with_ignore_case_ascii_prefix(&layer, "ActivityRecord")
        && !starts_with_ignore_case_ascii_prefix(&layer, "Wallpaper")
        && !starts_with_ignore_case_ascii_prefix(&layer, "Splash Screen")
        && !starts_with_ignore_case_ascii_prefix(&layer, "SnapshotStartingWindow"))
}

/// Port of `parseLatencyOutput` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:67`).
pub fn parse_latency_output(lines: Vec<String>, now_ns: i64) -> Result<Vec<i64>, String> {
    if lines.len() <= 2 {
        return Ok(vec![0, 1]);
    }
    let window_start = now_ns.wrapping_sub(1_000_000_000);
    let mut count_in_window: i32 = 0;
    let mut latest_ts: i64 = 0;
    for line in lines.iter().skip(1) {
        let trimmed = kotlin_trim(line);
        if trimmed.is_empty() {
            continue;
        }
        let parts = split_java_ws(trimmed);
        let Some(actual_ns) = parts.get(1).and_then(|s| jvm_parse_i64(s)) else {
            continue;
        };
        if actual_ns <= 0 || actual_ns == i64::MAX {
            continue;
        }
        if actual_ns > latest_ts {
            latest_ts = actual_ns;
        }
        if actual_ns >= window_start && actual_ns <= now_ns {
            count_in_window = count_in_window.wrapping_add(1);
        }
    }
    if latest_ts == 0 {
        return Ok(vec![0, 1]);
    }
    if now_ns.wrapping_sub(latest_ts) <= 1_200_000_000 && count_in_window > 0 {
        return Ok(vec![i64::from(count_in_window.clamp(1, 144)), 0]);
    }
    Ok(vec![0, 0])
}

/// Port of `computeFrameDumpFps` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:94`).
pub fn compute_frame_dump_fps(
    current_max_frame: i64,
    now_ms: i64,
    last_frame_count: i64,
    last_sample_time_ms: i64,
    previous_fps: i64,
) -> Result<Vec<i64>, String> {
    let prev = previous_fps as i32;
    if current_max_frame > 0 && last_frame_count > 0 && current_max_frame >= last_frame_count {
        let dt_ms = now_ms.wrapping_sub(last_sample_time_ms);
        let d_frames = current_max_frame.wrapping_sub(last_frame_count);
        if (400..=4000).contains(&dt_ms) {
            let raw = ((d_frames as f32) * 1000.0_f32) / (dt_ms as f32);
            let calculated = jvm_float_round_to_int(raw).clamp(0, 144);
            let calc_i64 = i64::from(calculated);
            return Ok(vec![calc_i64, current_max_frame, now_ms, calc_i64]);
        }
        if dt_ms > 4000 {
            return Ok(vec![0, current_max_frame, now_ms, 0]);
        }
        let prev_i64 = i64::from(prev);
        return Ok(vec![
            prev_i64,
            last_frame_count,
            last_sample_time_ms,
            prev_i64,
        ]);
    }
    if current_max_frame > 0 {
        return Ok(vec![0, current_max_frame, now_ms, 0]);
    }
    Ok(vec![0, last_frame_count, last_sample_time_ms, 0])
}

/// Port of `computePowerWatt` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:123`).
pub fn compute_power_watt(volt_uv: f64, curr_ua: f64) -> Result<f64, String> {
    let safe_volt = if volt_uv.is_finite() { volt_uv } else { 0.0 };
    let safe_curr = if curr_ua.is_finite() { curr_ua } else { 0.0 };
    if safe_volt <= 0.0 {
        return Ok(0.0);
    }
    let watt = ((safe_volt / 1_000_000.0) * (safe_curr / 1_000_000.0)).abs() as f32;
    Ok(if watt.is_finite() {
        f64::from(watt)
    } else {
        0.0
    })
}

/// Port of `parseMemAvailableMb` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:131`).
pub fn parse_mem_available_mb(lines: Vec<String>) -> Result<i64, String> {
    for line in &lines {
        if line.starts_with("MemAvailable:") {
            let parts = split_java_ws(line);
            let kb = parts.get(1).and_then(|s| jvm_parse_i64(s)).unwrap_or(0);
            return Ok(kb / 1024);
        }
    }
    Ok(0)
}

/// Port of `isThermalReadingValid` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:142`).
pub fn is_thermal_reading_valid(temp_c: f64) -> Result<bool, String> {
    let f = temp_c as f32;
    Ok(f.is_finite() && f > 0.0_f32)
}

/// Port of `isThermalThresholdExceeded` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:144`).
pub fn is_thermal_threshold_exceeded(temp_c: f64, threshold_c: f64) -> Result<bool, String> {
    let tf = temp_c as f32;
    let th = threshold_c as f32;
    Ok(tf.is_finite() && tf > 0.0_f32 && th.is_finite() && tf >= th)
}

/// Port of `computeUsageEventWindowStart` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:147`).
pub fn compute_usage_event_window_start(
    last_event_timestamp_ms: i64,
    now_ms: i64,
) -> Result<i64, String> {
    if now_ms <= 0 {
        return Ok(0);
    }
    if last_event_timestamp_ms <= 0 || last_event_timestamp_ms > now_ms.wrapping_add(1_000) {
        Ok(now_ms.wrapping_sub(2_000).max(0))
    } else {
        Ok(last_event_timestamp_ms
            .wrapping_sub(500)
            .max(now_ms.wrapping_sub(8_000).max(0)))
    }
}

fn is_ignored_transition_package_name_inner(package_name: &str) -> bool {
    let lower = package_name.to_lowercase();
    let segments: Vec<&str> = lower.split('.').collect();
    lower.starts_with("com.agate.gamebooster")
        || IGNORED_PKGS.contains(&package_name)
        || lower.contains("inputmethod")
        || lower.contains("keyboard")
        || segments.contains(&"ime")
        || segments
            .iter()
            .any(|&seg| seg == "login" || seg == "auth" || seg == "oauth")
}

/// Port of `isIgnoredTransitionPackageName` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:153`).
pub fn is_ignored_transition_package_name(package_name: String) -> Result<bool, String> {
    Ok(is_ignored_transition_package_name_inner(&package_name))
}

/// Port of `selectLatestForegroundEvent` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:164`).
pub fn select_latest_foreground_event(
    packages: Vec<String>,
    timestamps: Vec<i64>,
    last_event_timestamp_ms: i64,
) -> Result<Vec<String>, String> {
    let mut pkg: Option<String> = None;
    let mut ts = last_event_timestamp_ms;
    let n = packages.len().min(timestamps.len());
    for i in 0..n {
        let p = &packages[i];
        let t = timestamps[i];
        if !p.is_empty() && !is_ignored_transition_package_name_inner(p) && t >= ts {
            ts = t;
            pkg = Some(p.clone());
        }
    }
    let next_ts = if pkg.is_some() {
        ts.wrapping_add(1)
    } else {
        last_event_timestamp_ms
    };
    Ok(vec![pkg.unwrap_or_default(), next_ts.to_string()])
}

/// Port of `estimateGyroRateSeries` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:184`).
pub fn estimate_gyro_rate_series(
    timestamps_ns: Vec<i64>,
    window_ns: i64,
) -> Result<Vec<i64>, String> {
    let safe_window_ns = window_ns.max(1);
    let mut window_start_ns: i64 = 0;
    let mut sample_count: i64 = 0;
    let mut out = Vec::with_capacity(timestamps_ns.len());
    for ts in timestamps_ns {
        if ts <= 0 {
            out.push(-1);
            continue;
        }
        if window_start_ns == 0 || ts < window_start_ns {
            window_start_ns = ts;
            sample_count = 0;
            out.push(-1);
            continue;
        }
        sample_count = sample_count.wrapping_add(1);
        let elapsed_ns = ts.wrapping_sub(window_start_ns);
        if elapsed_ns >= safe_window_ns {
            let hz = (sample_count
                .wrapping_mul(1_000_000_000)
                .wrapping_div(elapsed_ns) as i32)
                .max(0);
            window_start_ns = ts;
            sample_count = 0;
            out.push(i64::from(hz));
        } else {
            out.push(-1);
        }
    }
    Ok(out)
}

/// Port of `sanitizeMaxBatteryTempC` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:214`).
pub fn sanitize_max_battery_temp_c(max_battery_temp_c: f64) -> Result<f64, String> {
    let f = max_battery_temp_c as f32;
    let out = if f.is_finite() {
        kotlin_coerce_in_f32(f, 45.0_f32, 55.0_f32)
    } else {
        48.0_f32
    };
    Ok(f64::from(out))
}

/// Port of `shouldTripChargeStopFailClosed` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:218`).
pub fn should_trip_charge_stop_fail_closed(
    stop_active: bool,
    battery_pct: i64,
    floor: i64,
) -> Result<bool, String> {
    if !stop_active {
        return Ok(false);
    }
    let pct = battery_pct as i32;
    let safe_floor = (floor as i32).clamp(10, 50);
    Ok(!(0..=100).contains(&pct) || pct <= safe_floor)
}

/// Port of `exitReasonName` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:228`).
pub fn exit_reason_name(reason: i64) -> Result<String, String> {
    let r = reason as i32;
    let name = match r {
        1 => "EXIT_SELF",
        2 => "SIGNALED",
        3 => "LOW_MEMORY",
        4 => "CRASH",
        5 => "CRASH_NATIVE",
        6 => "ANR",
        7 => "INITIALIZATION_FAILURE",
        8 => "PERMISSION_CHANGE",
        9 => "EXCESSIVE_RESOURCE_USAGE",
        10 => "USER_REQUESTED",
        11 => "USER_STOPPED",
        12 => "DEPENDENCY_DIED",
        13 => "OTHER",
        14 => "FREEZER",
        15 => "PACKAGE_STATE_CHANGE",
        16 => "PACKAGE_UPDATED",
        other => return Ok(format!("REASON_{other}")),
    };
    Ok(name.to_string())
}

/// Port of `resolveRustPerfLevel` (`src/main/kotlin/com/agate/gamebooster/seams/telemetry/TelemetryDetectorSeam.kt:248`).
pub fn resolve_rust_perf_level(
    perf_level: String,
    enable_cpu_lock: bool,
) -> Result<String, String> {
    let level = match kotlin_trim(&perf_level).to_lowercase().as_str() {
        "extreme" => {
            if enable_cpu_lock {
                "Extreme"
            } else {
                "Balanced"
            }
        }
        "powersave" | "battery_saver" => "BatterySaver",
        _ => "Balanced",
    };
    Ok(level.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn surfaceflinger_and_fps_match_original() {
        assert_eq!(
            unwrap_layer_name("RequestedLayerState{SurfaceView[com.game]#0 parentId=1 z=0}".into())
                .unwrap(),
            "SurfaceView[com.game]#0"
        );
        assert!(!is_renderable_game_layer("Wallpaper BBQ".into()).unwrap());
        assert_eq!(
            parse_latency_output(
                vec![
                    "16666666".into(),
                    "0 1000000000 0".into(),
                    "0 1500000000 0".into(),
                    "0 1900000000 0".into()
                ],
                2_000_000_000
            )
            .unwrap(),
            vec![3, 0]
        );
        assert_eq!(
            compute_frame_dump_fps(160, 2000, 100, 1000, 30).unwrap(),
            vec![60, 160, 2000, 60]
        );
    }

    #[test]
    fn detector_gyro_power_and_exit_reason_match_original() {
        assert_eq!(
            select_latest_foreground_event(
                vec!["com.android.systemui".into(), "com.game.a".into()],
                vec![100, 200],
                150
            )
            .unwrap(),
            vec!["com.game.a".to_string(), "201".to_string()]
        );
        assert_eq!(
            estimate_gyro_rate_series(vec![0, 1_000_000_000, 1_500_000_000], 500_000_000).unwrap(),
            vec![-1, -1, 2]
        );
        assert_eq!(exit_reason_name(0).unwrap(), "REASON_0");
        assert_eq!(exit_reason_name(14).unwrap(), "FREEZER");
        assert_eq!(
            resolve_rust_perf_level("extreme".into(), false).unwrap(),
            "Balanced"
        );
    }
}
