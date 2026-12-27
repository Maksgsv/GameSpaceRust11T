//! The Rust port of `src/main/kotlin/com/agate/gamebooster/seams/config/`.

#![forbid(unsafe_code)]

const UNKNOWN_BOOT_ID: &str = "unknown-boot";
const MIN_TOUCH_LEVEL: i32 = 1;
const MAX_TOUCH_LEVEL: i32 = 5;
const DEFAULT_TOUCH_LEVEL: i32 = 3;
const MIN_EDGE_FILTER: i32 = 0;
const MAX_EDGE_FILTER: i32 = 3;
const DEFAULT_EDGE_FILTER: i32 = 0;
const ANDROID_S_SDK: i32 = 31;

/// Matches Kotlin/JVM `Char.isWhitespace()` (`Character.isWhitespace || Character.isSpaceChar`).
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

/// Port of `normalizePerfLevel` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:14`).
pub fn normalize_perf_level(raw: Option<String>, fallback: String) -> Result<String, String> {
    let safe_fallback = match kotlin_trim(&fallback).to_lowercase().as_str() {
        "balanced" => "balanced",
        "powersave" | "battery_saver" => "powersave",
        _ => "extreme",
    };
    let resolved = match raw.as_deref().map(|s| kotlin_trim(s).to_lowercase()) {
        Some(ref s) if s == "extreme" => "extreme",
        Some(ref s) if s == "balanced" => "balanced",
        Some(ref s) if s == "powersave" || s == "battery_saver" => "powersave",
        _ => safe_fallback,
    };
    Ok(resolved.to_string())
}

/// Port of `normalizeRefreshRate` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:28`).
pub fn normalize_refresh_rate(hz: i64) -> Result<i64, String> {
    let hz_i32 = hz as i32;
    let resolved = if hz_i32 == 60 || hz_i32 == 90 || hz_i32 == 120 {
        hz_i32
    } else {
        120
    };
    Ok(i64::from(resolved))
}

/// Port of `normalizeSidebarEdge` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:32`).
pub fn normalize_sidebar_edge(raw: Option<String>) -> Result<String, String> {
    let is_right = raw
        .as_deref()
        .map(|s| kotlin_trim(s).to_lowercase() == "right")
        .unwrap_or(false);
    Ok(if is_right { "right" } else { "left" }.to_string())
}

/// Port of `sanitizeHandleYFraction` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:36`).
pub fn sanitize_handle_y_fraction(fraction: f64) -> Result<f64, String> {
    let f = fraction as f32;
    let out = if f.is_finite() {
        f.clamp(0.02_f32, 0.85_f32)
    } else {
        0.22_f32
    };
    Ok(f64::from(out))
}

/// Port of `isActiveSessionValid` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:40`).
pub fn is_active_session_valid(
    saved_boot_id: Option<String>,
    current_boot_id: String,
    saved_elapsed_ms: i64,
    current_elapsed_ms: i64,
    saved_wall_ms: i64,
    current_wall_ms: i64,
    max_age_ms: i64,
) -> Result<bool, String> {
    if max_age_ms <= 0 {
        return Ok(false);
    }
    let Some(saved) = saved_boot_id else {
        return Ok(false);
    };
    if kotlin_is_blank(&saved)
        || kotlin_is_blank(&current_boot_id)
        || saved == UNKNOWN_BOOT_ID
        || current_boot_id == UNKNOWN_BOOT_ID
        || saved != current_boot_id
    {
        return Ok(false);
    }
    if saved_elapsed_ms <= 0 || current_elapsed_ms < saved_elapsed_ms {
        return Ok(false);
    }
    if current_elapsed_ms.wrapping_sub(saved_elapsed_ms) > max_age_ms {
        return Ok(false);
    }
    if saved_wall_ms <= 0 || current_wall_ms < saved_wall_ms {
        return Ok(false);
    }
    if current_wall_ms.wrapping_sub(saved_wall_ms) > max_age_ms {
        return Ok(false);
    }
    Ok(true)
}

/// Port of `clampBatteryFloor` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:73`).
pub fn clamp_battery_floor(floor: i64) -> Result<i64, String> {
    Ok(i64::from((floor as i32).clamp(10, 50)))
}

/// Port of `clampThermalThresholdBattery` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:75`).
pub fn clamp_thermal_threshold_battery(deci_c: i64) -> Result<i64, String> {
    Ok(i64::from((deci_c as i32).clamp(450, 550)))
}

/// Port of `clampThermalThresholdSoc` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:77`).
pub fn clamp_thermal_threshold_soc(milli_c: i64) -> Result<i64, String> {
    Ok(i64::from((milli_c as i32).clamp(78_000, 95_000)))
}

fn clamp_touch_profile_inner(
    is_custom: bool,
    game_mode: i32,
    tap_sensitivity: i32,
    follow_performance: i32,
    aim_sensitivity: i32,
    tap_stability: i32,
    edge_filter: i32,
) -> [i32; 7] {
    if !is_custom {
        return [
            0,
            1,
            DEFAULT_TOUCH_LEVEL,
            DEFAULT_TOUCH_LEVEL,
            DEFAULT_TOUCH_LEVEL,
            DEFAULT_TOUCH_LEVEL,
            DEFAULT_EDGE_FILTER,
        ];
    }
    [
        1,
        if game_mode != 0 { 1 } else { 0 },
        tap_sensitivity.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        follow_performance.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        aim_sensitivity.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        tap_stability.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
        edge_filter.clamp(MIN_EDGE_FILTER, MAX_EDGE_FILTER),
    ]
}

/// Port of `clampTouchProfile` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:79`).
pub fn clamp_touch_profile(
    is_custom: bool,
    game_mode: i64,
    tap_sensitivity: i64,
    follow_performance: i64,
    aim_sensitivity: i64,
    tap_stability: i64,
    edge_filter: i64,
) -> Result<Vec<i64>, String> {
    let eff = clamp_touch_profile_inner(
        is_custom,
        game_mode as i32,
        tap_sensitivity as i32,
        follow_performance as i32,
        aim_sensitivity as i32,
        tap_stability as i32,
        edge_filter as i32,
    );
    Ok(eff.into_iter().map(i64::from).collect())
}

/// Port of `touchProfileSummary` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:110`).
pub fn touch_profile_summary(
    is_custom: bool,
    game_mode: i64,
    tap_sensitivity: i64,
    follow_performance: i64,
    aim_sensitivity: i64,
    tap_stability: i64,
    edge_filter: i64,
) -> Result<String, String> {
    let eff = clamp_touch_profile_inner(
        is_custom,
        game_mode as i32,
        tap_sensitivity as i32,
        follow_performance as i32,
        aim_sensitivity as i32,
        tap_stability as i32,
        edge_filter as i32,
    );
    let mode_label = if is_custom { "Custom" } else { "Default" };
    Ok(format!(
        "{mode_label} \u{00B7} {}/{}/{}/{} \u{00B7} Edge {}",
        eff[2], eff[3], eff[4], eff[5], eff[6]
    ))
}

/// Port of `parseColorPaletteMode` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:141`).
pub fn parse_color_palette_mode(raw: Option<String>, sdk_int: i64) -> Result<String, String> {
    let sdk = sdk_int as i32;
    let parsed = match raw.as_deref() {
        None => "EMERALD",
        Some(s) if kotlin_is_blank(s) => "EMERALD",
        Some(s) => match kotlin_trim(s) {
            "SYSTEM" => "SYSTEM",
            "EMERALD" => "EMERALD",
            "CYAN" => "CYAN",
            "CRIMSON" => "CRIMSON",
            "AMETHYST" => "AMETHYST",
            "AMBER" => "AMBER",
            _ => "EMERALD",
        },
    };
    let resolved = if parsed == "SYSTEM" && sdk < ANDROID_S_SDK {
        "EMERALD"
    } else {
        parsed
    };
    Ok(resolved.to_string())
}

/// Port of `formatActiveFeatureSummary` (`src/main/kotlin/com/agate/gamebooster/seams/config/ConfigModelSeam.kt:162`).
pub fn format_active_feature_summary(
    perf_level: String,
    is_bypass_enabled: bool,
    is_fpsgo_disabled: bool,
    is_gyro_lock_enabled: bool,
    is_overlay_enabled: bool,
    is_touch_custom: bool,
) -> Result<String, String> {
    let is_eco = perf_level == "powersave";
    let mut enabled: Vec<&'static str> = Vec::with_capacity(4);
    if is_bypass_enabled && !is_eco {
        enabled.push("Bypass");
    }
    if is_fpsgo_disabled && !is_eco {
        enabled.push("FPSGO off");
    }
    if is_gyro_lock_enabled && !is_eco {
        enabled.push("Gyro");
    }
    if is_overlay_enabled {
        enabled.push("Sidebar");
    }
    if !enabled.is_empty() {
        Ok(enabled.join(" \u{00B7} "))
    } else {
        let mode_label = if is_touch_custom { "Custom" } else { "Default" };
        Ok(format!("Touch {mode_label}"))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizers_and_clamps_match_kotlin_semantics() {
        assert_eq!(
            normalize_perf_level(Some("  BATTERY_SAVER ".into()), "extreme".into()).unwrap(),
            "powersave"
        );
        assert_eq!(
            normalize_perf_level(None, "balanced".into()).unwrap(),
            "balanced"
        );
        assert_eq!(normalize_refresh_rate(90).unwrap(), 90);
        assert_eq!(normalize_refresh_rate(144).unwrap(), 120);
        assert_eq!(
            normalize_sidebar_edge(Some(" RIGHT ".into())).unwrap(),
            "right"
        );
        assert_eq!(normalize_sidebar_edge(None).unwrap(), "left");
        assert_eq!(
            sanitize_handle_y_fraction(f64::NAN).unwrap(),
            f64::from(0.22_f32)
        );
        assert_eq!(
            sanitize_handle_y_fraction(1.0e40).unwrap(),
            f64::from(0.22_f32)
        );
        assert_eq!(
            sanitize_handle_y_fraction(0.0).unwrap(),
            f64::from(0.02_f32)
        );
        assert_eq!(clamp_battery_floor(5).unwrap(), 10);
        assert_eq!(clamp_thermal_threshold_battery(600).unwrap(), 550);
        assert_eq!(clamp_thermal_threshold_soc(70_000).unwrap(), 78_000);
    }

    #[test]
    fn session_palette_and_summaries_match_original() {
        assert!(
            is_active_session_valid(Some("b1".into()), "b1".into(), 100, 500, 1000, 1400, 5000)
                .unwrap()
        );
        assert!(
            !is_active_session_valid(
                Some("unknown-boot".into()),
                "unknown-boot".into(),
                100,
                500,
                1000,
                1400,
                5000
            )
            .unwrap()
        );
        assert_eq!(
            parse_color_palette_mode(Some("SYSTEM".into()), 30).unwrap(),
            "EMERALD"
        );
        assert_eq!(
            parse_color_palette_mode(Some("SYSTEM".into()), 31).unwrap(),
            "SYSTEM"
        );
        assert_eq!(
            touch_profile_summary(true, 0, -1, 9, 3, 2, 7).unwrap(),
            "Custom \u{00B7} 1/5/3/2 \u{00B7} Edge 3"
        );
        assert_eq!(
            format_active_feature_summary("powersave".into(), true, true, true, false, true)
                .unwrap(),
            "Touch Custom"
        );
    }
}
