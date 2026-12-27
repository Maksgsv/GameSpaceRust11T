use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;

pub const MIN_TOUCH_LEVEL: i32 = 1;
pub const MAX_TOUCH_LEVEL: i32 = 5;
pub const DEFAULT_TOUCH_LEVEL: i32 = 3;
pub const MIN_EDGE_FILTER: i32 = 0;
pub const MAX_EDGE_FILTER: i32 = 3;
pub const DEFAULT_EDGE_FILTER: i32 = 0;

pub const MIN_BATTERY_FLOOR: i32 = 10;
pub const MAX_BATTERY_FLOOR: i32 = 50;
pub const DEFAULT_BATTERY_FLOOR: i32 = 20;

pub const MIN_THERMAL_BAT_DECI_C: i32 = 450;
pub const MAX_THERMAL_BAT_DECI_C: i32 = 550;
pub const DEFAULT_THERMAL_BAT_DECI_C: i32 = 480;

pub const MIN_THERMAL_SOC_MILLI_C: i32 = 78_000;
pub const MAX_THERMAL_SOC_MILLI_C: i32 = 95_000;
pub const DEFAULT_THERMAL_SOC_MILLI_C: i32 = 85_000;

pub const MIN_SATURATION_BOOST: f32 = 1.0;
pub const MAX_SATURATION_BOOST: f32 = 2.0;
pub const DEFAULT_SATURATION_BOOST: f32 = 1.0;

pub const DEFAULT_CROSSHAIR_STYLE: &str = "circle_cross";
pub const DEFAULT_CROSSHAIR_COLOR_ARGB: i32 = 0xFF00_FF88_u32 as i32;
pub const MIN_CROSSHAIR_SIZE_DP: f32 = 8.0;
pub const MAX_CROSSHAIR_SIZE_DP: f32 = 64.0;
pub const DEFAULT_CROSSHAIR_SIZE_DP: f32 = 22.0;
pub const MIN_CROSSHAIR_THICKNESS_DP: f32 = 1.0;
pub const MAX_CROSSHAIR_THICKNESS_DP: f32 = 6.0;
pub const DEFAULT_CROSSHAIR_THICKNESS_DP: f32 = 2.0;
pub const MIN_CROSSHAIR_OPACITY: f32 = 0.15;
pub const MAX_CROSSHAIR_OPACITY: f32 = 1.0;
pub const DEFAULT_CROSSHAIR_OPACITY: f32 = 0.90;
pub const MIN_CROSSHAIR_OFFSET_DP: f32 = -48.0;
pub const MAX_CROSSHAIR_OFFSET_DP: f32 = 48.0;
pub const DEFAULT_CROSSHAIR_OFFSET_DP: f32 = 0.0;

pub const DEFAULT_RIGHT_PANEL_TOOL_IDS: [&str; 7] = [
    "clean_ram",
    "dnd",
    "record",
    "capture",
    "mute",
    "mapping",
    "crosshair",
];

pub const DEFAULT_HANDLE_Y_FRACTION: f32 = 0.22;
pub const UNKNOWN_BOOT_ID: &str = "unknown-boot";
pub const CONFIG_FILE_NAME: &str = "agate_config.json";

static TMP_SEQ: AtomicU64 = AtomicU64::new(0);

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TouchProfile {
    #[serde(default)]
    pub is_custom: bool,
    #[serde(default = "default_game_mode")]
    pub game_mode: i32,
    #[serde(default = "default_touch_level")]
    pub tap_sensitivity: i32,
    #[serde(default = "default_touch_level")]
    pub follow_performance: i32,
    #[serde(default = "default_touch_level")]
    pub aim_sensitivity: i32,
    #[serde(default = "default_touch_level")]
    pub tap_stability: i32,
    #[serde(default)]
    pub edge_filter: i32,
}

fn default_game_mode() -> i32 {
    1
}

fn default_touch_level() -> i32 {
    DEFAULT_TOUCH_LEVEL
}

impl Default for TouchProfile {
    fn default() -> Self {
        Self::default_profile()
    }
}

impl TouchProfile {
    pub fn default_profile() -> Self {
        Self {
            is_custom: false,
            game_mode: 1,
            tap_sensitivity: DEFAULT_TOUCH_LEVEL,
            follow_performance: DEFAULT_TOUCH_LEVEL,
            aim_sensitivity: DEFAULT_TOUCH_LEVEL,
            tap_stability: DEFAULT_TOUCH_LEVEL,
            edge_filter: DEFAULT_EDGE_FILTER,
        }
    }

    pub fn mode_label(&self) -> &'static str {
        if self.is_custom {
            "Custom"
        } else {
            "Default"
        }
    }

    pub fn select_default_lock(&self) -> Self {
        let mut next = self.clone();
        next.is_custom = false;
        next
    }

    pub fn select_custom(&self) -> Self {
        Self {
            is_custom: true,
            game_mode: if self.game_mode != 0 { 1 } else { 0 },
            tap_sensitivity: self.tap_sensitivity.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
            follow_performance: self
                .follow_performance
                .clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
            aim_sensitivity: self.aim_sensitivity.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
            tap_stability: self.tap_stability.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
            edge_filter: self.edge_filter.clamp(MIN_EDGE_FILTER, MAX_EDGE_FILTER),
        }
    }

    pub fn effective(&self) -> Self {
        if !self.is_custom {
            Self::default_profile()
        } else {
            self.select_custom()
        }
    }

    pub fn summary_text(&self) -> String {
        let e = self.effective();
        format!(
            "{} \u{00B7} {}/{}/{}/{} \u{00B7} Edge {}",
            self.mode_label(),
            e.tap_sensitivity,
            e.follow_performance,
            e.aim_sensitivity,
            e.tap_stability,
            e.edge_filter
        )
    }

    pub fn sanitized(&self) -> Self {
        Self {
            is_custom: self.is_custom,
            game_mode: if self.game_mode != 0 { 1 } else { 0 },
            tap_sensitivity: self.tap_sensitivity.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
            follow_performance: self
                .follow_performance
                .clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
            aim_sensitivity: self.aim_sensitivity.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
            tap_stability: self.tap_stability.clamp(MIN_TOUCH_LEVEL, MAX_TOUCH_LEVEL),
            edge_filter: self.edge_filter.clamp(MIN_EDGE_FILTER, MAX_EDGE_FILTER),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppEntry {
    pub package_name: String,
    pub app_name: String,
    #[serde(default)]
    pub is_added_to_library: bool,
    #[serde(default = "default_true")]
    pub is_cpu_lock_enabled: bool,
    #[serde(default)]
    pub touch_profile: TouchProfile,
    #[serde(default = "default_perf_level")]
    pub perf_level: String,
    #[serde(default = "default_refresh_rate")]
    pub refresh_rate: i32,
    #[serde(default = "default_true")]
    pub is_bypass_enabled: bool,
    #[serde(default = "default_true")]
    pub is_overlay_enabled: bool,
    #[serde(default = "default_true")]
    pub is_gyro_lock_enabled: bool,
    #[serde(default = "default_true")]
    pub is_fpsgo_disabled: bool,
    #[serde(default = "default_saturation_boost")]
    pub saturation_boost: f32,
}

fn default_true() -> bool {
    true
}

fn default_perf_level() -> String {
    "extreme".to_string()
}

fn default_refresh_rate() -> i32 {
    120
}

pub fn default_saturation_boost() -> f32 {
    DEFAULT_SATURATION_BOOST
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
pub struct TelemetryData {
    #[serde(default)]
    pub fps: i32,
    #[serde(default)]
    pub frame_time_ms: f32,
    #[serde(default)]
    pub cpu_little_mhz: i32,
    #[serde(default)]
    pub cpu_big_mhz: i32,
    #[serde(default)]
    pub cpu_prime_mhz: i32,
    #[serde(default)]
    pub cpu_temp: f32,
    #[serde(default)]
    pub gpu_mhz: i32,
    #[serde(default)]
    pub gpu_load_pct: i32,
    #[serde(default)]
    pub temp_soc: f32,
    #[serde(default)]
    pub temp_battery: f32,
    #[serde(default)]
    pub power_watt: f32,
    #[serde(default)]
    pub is_bypass_charging: bool,
    #[serde(default)]
    pub is_throttling_disabled: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ColorPaletteMode {
    System,
    Emerald,
    Cyan,
    Crimson,
    Amethyst,
    Amber,
}

impl ColorPaletteMode {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::System => "SYSTEM",
            Self::Emerald => "EMERALD",
            Self::Cyan => "CYAN",
            Self::Crimson => "CRIMSON",
            Self::Amethyst => "AMETHYST",
            Self::Amber => "AMBER",
        }
    }
}

pub fn is_dynamic_color_supported(sdk_int: i32) -> bool {
    sdk_int >= 31
}

pub fn parse_color_palette_mode(raw: Option<&str>, sdk_int: i32) -> ColorPaletteMode {
    let parsed = match raw.map(str::trim) {
        Some("SYSTEM") => ColorPaletteMode::System,
        Some("EMERALD") => ColorPaletteMode::Emerald,
        Some("CYAN") => ColorPaletteMode::Cyan,
        Some("CRIMSON") => ColorPaletteMode::Crimson,
        Some("AMETHYST") => ColorPaletteMode::Amethyst,
        Some("AMBER") => ColorPaletteMode::Amber,
        _ => ColorPaletteMode::Emerald,
    };
    if parsed == ColorPaletteMode::System && !is_dynamic_color_supported(sdk_int) {
        ColorPaletteMode::Emerald
    } else {
        parsed
    }
}

pub fn normalize_perf_level(raw: Option<&str>, fallback: &str) -> String {
    let safe_fallback = match fallback.trim().to_ascii_lowercase().as_str() {
        "extreme" => "extreme",
        "balanced" => "balanced",
        "powersave" | "battery_saver" => "powersave",
        _ => "extreme",
    };
    let Some(val) = raw else {
        return safe_fallback.to_string();
    };
    match val.trim().to_ascii_lowercase().as_str() {
        "extreme" => "extreme".to_string(),
        "balanced" => "balanced".to_string(),
        "powersave" | "battery_saver" => "powersave".to_string(),
        _ => safe_fallback.to_string(),
    }
}

pub fn normalize_refresh_rate(hz: i32) -> i32 {
    match hz {
        60 | 90 | 120 => hz,
        _ => 120,
    }
}

pub fn normalize_saturation_boost(v: f32) -> f32 {
    if v.is_finite() {
        let clamped = v.clamp(MIN_SATURATION_BOOST, MAX_SATURATION_BOOST);
        (clamped * 100.0).round() / 100.0
    } else {
        DEFAULT_SATURATION_BOOST
    }
}

pub fn normalize_sidebar_edge(raw: Option<&str>) -> String {
    match raw.map(|s| s.trim().to_ascii_lowercase()).as_deref() {
        Some("right") => "right".to_string(),
        _ => "left".to_string(),
    }
}

pub fn sanitize_handle_y_fraction(raw: f32) -> f32 {
    if raw.is_finite() {
        raw.clamp(0.02, 0.85)
    } else {
        DEFAULT_HANDLE_Y_FRACTION
    }
}

pub fn sanitize_battery_floor(floor: i32) -> i32 {
    floor.clamp(MIN_BATTERY_FLOOR, MAX_BATTERY_FLOOR)
}

pub fn sanitize_thermal_thresh_bat(deci_c: i32) -> i32 {
    deci_c.clamp(MIN_THERMAL_BAT_DECI_C, MAX_THERMAL_BAT_DECI_C)
}

pub fn sanitize_thermal_thresh_soc(milli_c: i32) -> i32 {
    milli_c.clamp(MIN_THERMAL_SOC_MILLI_C, MAX_THERMAL_SOC_MILLI_C)
}

pub fn sanitize_max_battery_temp_c(temp_c: f32) -> f32 {
    if temp_c.is_finite() {
        temp_c.clamp(45.0, 55.0)
    } else {
        48.0
    }
}

pub fn deci_c_to_celsius(deci_c: i32) -> f32 {
    deci_c as f32 / 10.0
}

pub fn milli_c_to_celsius(milli_c: i32) -> f32 {
    milli_c as f32 / 1000.0
}

pub fn is_active_session_valid(
    saved_boot_id: Option<&str>,
    current_boot_id: &str,
    saved_elapsed_ms: i64,
    current_elapsed_ms: i64,
    saved_wall_ms: i64,
    current_wall_ms: i64,
    max_age_ms: i64,
) -> bool {
    if max_age_ms <= 0 {
        return false;
    }
    let Some(saved_boot) = saved_boot_id.map(str::trim).filter(|s| !s.is_empty()) else {
        return false;
    };
    let cur_boot = current_boot_id.trim();
    if cur_boot.is_empty()
        || saved_boot == UNKNOWN_BOOT_ID
        || cur_boot == UNKNOWN_BOOT_ID
        || saved_boot != cur_boot
    {
        return false;
    }
    if saved_elapsed_ms <= 0
        || current_elapsed_ms < saved_elapsed_ms
        || (current_elapsed_ms - saved_elapsed_ms) > max_age_ms
    {
        return false;
    }
    if saved_wall_ms <= 0
        || current_wall_ms < saved_wall_ms
        || (current_wall_ms - saved_wall_ms) > max_age_ms
    {
        return false;
    }
    true
}

fn format_saturation_badge(sat: f32) -> String {
    let hundredths = (sat * 100.0).round() as i32;
    if hundredths % 10 == 0 {
        format!("Sat {:.1}x", sat)
    } else {
        format!("Sat {:.2}x", sat)
    }
}

pub fn format_active_feature_summary(app: &AppEntry) -> String {
    let is_eco = normalize_perf_level(Some(&app.perf_level), "extreme") == "powersave";
    let mut parts: Vec<String> = Vec::with_capacity(5);
    if !is_eco {
        if app.is_bypass_enabled {
            parts.push("Bypass".to_string());
        }
        if app.is_fpsgo_disabled {
            parts.push("FPSGO off".to_string());
        }
        if app.is_gyro_lock_enabled {
            parts.push("Gyro".to_string());
        }
    }
    if app.is_overlay_enabled {
        parts.push("Sidebar".to_string());
    }
    let sat = normalize_saturation_boost(app.saturation_boost);
    if sat > 1.01 {
        parts.push(format_saturation_badge(sat));
    }
    if parts.is_empty() {
        format!("Touch {}", app.touch_profile.mode_label())
    } else {
        parts.join(" \u{00B7} ")
    }
}

pub fn compute_capped_icon_dimensions(intrinsic_w: i32, intrinsic_h: i32, max_px: i32) -> (i32, i32) {
    let cap = max_px.max(1);
    let w = if intrinsic_w > 0 { intrinsic_w } else { cap };
    let h = if intrinsic_h > 0 { intrinsic_h } else { cap };
    let max_dim = w.max(h);
    if max_dim <= cap {
        return (w.max(1), h.max(1));
    }
    let scale = cap as f32 / max_dim as f32;
    let out_w = ((w as f32) * scale).round().clamp(1.0, cap as f32) as i32;
    let out_h = ((h as f32) * scale).round().clamp(1.0, cap as f32) as i32;
    (out_w.max(1), out_h.max(1))
}

pub fn snap_to_range(raw_fraction: f32, min_val: i32, max_val: i32) -> i32 {
    if max_val <= min_val || !raw_fraction.is_finite() {
        return min_val;
    }
    let clamped = raw_fraction.clamp(0.0, 1.0);
    let span = (max_val - min_val) as f32;
    let snapped = min_val + (clamped * span).round() as i32;
    snapped.clamp(min_val, max_val)
}

pub fn compute_slider_value(pos_x: f32, width_px: f32, range_start: f32, range_end: f32) -> f32 {
    if !pos_x.is_finite()
        || !width_px.is_finite()
        || !range_start.is_finite()
        || !range_end.is_finite()
        || width_px <= 0.0
    {
        return range_start;
    }
    let frac = (pos_x / width_px).clamp(0.0, 1.0);
    let value = range_start + frac * (range_end - range_start);
    let lo = range_start.min(range_end);
    let hi = range_start.max(range_end);
    value.clamp(lo, hi)
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PerGameConfig {
    pub perf_level: Option<String>,
    pub cpu_lock_enabled: Option<bool>,
    pub refresh_rate: Option<i32>,
    pub bypass_enabled: Option<bool>,
    pub overlay_enabled: Option<bool>,
    pub gyro_lock_enabled: Option<bool>,
    pub fpsgo_disabled: Option<bool>,
    pub custom_touch_profile: Option<TouchProfile>,
    pub mapping_enabled: Option<bool>,
    #[serde(default)]
    pub saturation_boost: Option<f32>,
}

fn default_crosshair_style() -> String {
    DEFAULT_CROSSHAIR_STYLE.to_string()
}

fn default_crosshair_color_argb() -> i32 {
    DEFAULT_CROSSHAIR_COLOR_ARGB
}

fn default_crosshair_size_dp() -> f32 {
    DEFAULT_CROSSHAIR_SIZE_DP
}

fn default_crosshair_thickness_dp() -> f32 {
    DEFAULT_CROSSHAIR_THICKNESS_DP
}

fn default_crosshair_opacity() -> f32 {
    DEFAULT_CROSSHAIR_OPACITY
}

fn default_crosshair_offset_dp() -> f32 {
    DEFAULT_CROSSHAIR_OFFSET_DP
}

fn deserialize_color_argb<'de, D>(deserializer: D) -> Result<i32, D::Error>
where
    D: serde::Deserializer<'de>,
{
    let val = serde_json::Value::deserialize(deserializer)?;
    match val {
        serde_json::Value::Number(n) => {
            if let Some(i) = n.as_i64() {
                Ok((i as u32) as i32)
            } else if let Some(u) = n.as_u64() {
                Ok(((u & 0xFFFF_FFFF) as u32) as i32)
            } else if let Some(f) = n.as_f64().filter(|f| f.is_finite()) {
                Ok((f as i64 as u32) as i32)
            } else {
                Ok(DEFAULT_CROSSHAIR_COLOR_ARGB)
            }
        }
        serde_json::Value::Null => Ok(DEFAULT_CROSSHAIR_COLOR_ARGB),
        _ => Ok(DEFAULT_CROSSHAIR_COLOR_ARGB),
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CrosshairConfig {
    #[serde(default)]
    pub enabled: bool,
    #[serde(default = "default_crosshair_style")]
    pub style: String,
    #[serde(
        default = "default_crosshair_color_argb",
        deserialize_with = "deserialize_color_argb"
    )]
    pub color_argb: i32,
    #[serde(default = "default_crosshair_size_dp")]
    pub size_dp: f32,
    #[serde(default = "default_crosshair_thickness_dp")]
    pub thickness_dp: f32,
    #[serde(default = "default_crosshair_opacity")]
    pub opacity: f32,
    #[serde(default = "default_crosshair_offset_dp")]
    pub offset_x_dp: f32,
    #[serde(default = "default_crosshair_offset_dp")]
    pub offset_y_dp: f32,
}

impl Default for CrosshairConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            style: default_crosshair_style(),
            color_argb: DEFAULT_CROSSHAIR_COLOR_ARGB,
            size_dp: DEFAULT_CROSSHAIR_SIZE_DP,
            thickness_dp: DEFAULT_CROSSHAIR_THICKNESS_DP,
            opacity: DEFAULT_CROSSHAIR_OPACITY,
            offset_x_dp: DEFAULT_CROSSHAIR_OFFSET_DP,
            offset_y_dp: DEFAULT_CROSSHAIR_OFFSET_DP,
        }
    }
}

pub fn normalize_crosshair_style(raw: &str) -> String {
    match raw.trim().to_ascii_lowercase().as_str() {
        "dot" => "dot".to_string(),
        "plus" => "plus".to_string(),
        "circle_cross" => "circle_cross".to_string(),
        "t_cross" => "t_cross".to_string(),
        _ => DEFAULT_CROSSHAIR_STYLE.to_string(),
    }
}

fn clamp_finite_f32(raw: f32, default: f32, min: f32, max: f32) -> f32 {
    if raw.is_finite() {
        raw.clamp(min, max)
    } else {
        default
    }
}

pub fn normalize_crosshair_config(cfg: &CrosshairConfig) -> CrosshairConfig {
    CrosshairConfig {
        enabled: cfg.enabled,
        style: normalize_crosshair_style(&cfg.style),
        color_argb: cfg.color_argb,
        size_dp: clamp_finite_f32(
            cfg.size_dp,
            DEFAULT_CROSSHAIR_SIZE_DP,
            MIN_CROSSHAIR_SIZE_DP,
            MAX_CROSSHAIR_SIZE_DP,
        ),
        thickness_dp: clamp_finite_f32(
            cfg.thickness_dp,
            DEFAULT_CROSSHAIR_THICKNESS_DP,
            MIN_CROSSHAIR_THICKNESS_DP,
            MAX_CROSSHAIR_THICKNESS_DP,
        ),
        opacity: clamp_finite_f32(
            cfg.opacity,
            DEFAULT_CROSSHAIR_OPACITY,
            MIN_CROSSHAIR_OPACITY,
            MAX_CROSSHAIR_OPACITY,
        ),
        offset_x_dp: clamp_finite_f32(
            cfg.offset_x_dp,
            DEFAULT_CROSSHAIR_OFFSET_DP,
            MIN_CROSSHAIR_OFFSET_DP,
            MAX_CROSSHAIR_OFFSET_DP,
        ),
        offset_y_dp: clamp_finite_f32(
            cfg.offset_y_dp,
            DEFAULT_CROSSHAIR_OFFSET_DP,
            MIN_CROSSHAIR_OFFSET_DP,
            MAX_CROSSHAIR_OFFSET_DP,
        ),
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QuickToolSlot {
    pub id: String,
    #[serde(default = "default_true")]
    pub visible: bool,
}

pub fn default_right_panel_tools() -> Vec<QuickToolSlot> {
    DEFAULT_RIGHT_PANEL_TOOL_IDS
        .iter()
        .map(|&id| QuickToolSlot {
            id: id.to_string(),
            visible: true,
        })
        .collect()
}

pub fn normalize_right_panel_tools(slots: Vec<QuickToolSlot>) -> Vec<QuickToolSlot> {
    let mut seen = BTreeSet::new();
    let mut out = Vec::with_capacity(DEFAULT_RIGHT_PANEL_TOOL_IDS.len());
    for slot in slots {
        let id = slot.id.trim().to_ascii_lowercase();
        if DEFAULT_RIGHT_PANEL_TOOL_IDS.contains(&id.as_str()) && seen.insert(id.clone()) {
            out.push(QuickToolSlot {
                id,
                visible: slot.visible,
            });
        }
    }
    for &builtin in &DEFAULT_RIGHT_PANEL_TOOL_IDS {
        if seen.insert(builtin.to_string()) {
            out.push(QuickToolSlot {
                id: builtin.to_string(),
                visible: true,
            });
        }
    }
    if !out.iter().any(|s| s.visible) {
        if let Some(first) = out.first_mut() {
            first.visible = true;
        }
    }
    out
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ActiveSessionRecord {
    pub package_name: String,
    pub manual: bool,
    pub at_ms: i64,
    pub elapsed_ms: i64,
    pub boot_id: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppConfig {
    #[serde(default = "default_true")]
    pub auto_game_detection: bool,
    #[serde(default = "default_true")]
    pub thermal_bypass_enabled: bool,
    #[serde(default)]
    pub telemetry_shield_enabled: bool,
    #[serde(default = "default_true")]
    pub background_killer_enabled: bool,
    #[serde(default = "default_true")]
    pub global_cpu_lock_default: bool,
    #[serde(default = "default_true")]
    pub global_bypass_default: bool,
    #[serde(default = "default_battery_floor")]
    pub battery_protection_floor: i32,
    #[serde(default = "default_thermal_bat")]
    pub thermal_threshold_battery: i32,
    #[serde(default = "default_thermal_soc")]
    pub thermal_threshold_soc: i32,
    #[serde(default)]
    pub global_touch_profile: TouchProfile,
    #[serde(default = "default_sidebar_edge")]
    pub sidebar_edge: String,
    #[serde(default = "default_handle_y")]
    pub sidebar_handle_y_fraction: f32,
    #[serde(default)]
    pub sidebar_shortcuts_customized: bool,
    #[serde(default)]
    pub sidebar_shortcut_packages: Vec<String>,
    #[serde(default)]
    pub enabled_games: BTreeSet<String>,
    #[serde(default)]
    pub games: BTreeMap<String, PerGameConfig>,
    #[serde(default)]
    pub active_session: Option<ActiveSessionRecord>,
    #[serde(default = "default_color_palette")]
    pub color_palette_mode: String,
    #[serde(default = "default_true")]
    pub live_log_enabled: bool,
    #[serde(default)]
    pub live_log_last_exit_ts: i64,
    #[serde(default)]
    pub telemetry_settings_backup: Option<BTreeMap<String, String>>,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub multi_window_backup: BTreeMap<String, String>,
    #[serde(default)]
    pub legacy_migrated: bool,
    #[serde(default)]
    pub crosshair: CrosshairConfig,
    #[serde(default = "default_right_panel_tools")]
    pub right_panel_tools: Vec<QuickToolSlot>,
}

fn default_battery_floor() -> i32 {
    DEFAULT_BATTERY_FLOOR
}
fn default_thermal_bat() -> i32 {
    DEFAULT_THERMAL_BAT_DECI_C
}
fn default_thermal_soc() -> i32 {
    DEFAULT_THERMAL_SOC_MILLI_C
}
fn default_sidebar_edge() -> String {
    "left".to_string()
}
fn default_handle_y() -> f32 {
    DEFAULT_HANDLE_Y_FRACTION
}
fn default_color_palette() -> String {
    "EMERALD".to_string()
}

impl Default for AppConfig {
    fn default() -> Self {
        Self {
            auto_game_detection: true,
            thermal_bypass_enabled: true,
            telemetry_shield_enabled: false,
            background_killer_enabled: true,
            global_cpu_lock_default: true,
            global_bypass_default: true,
            battery_protection_floor: DEFAULT_BATTERY_FLOOR,
            thermal_threshold_battery: DEFAULT_THERMAL_BAT_DECI_C,
            thermal_threshold_soc: DEFAULT_THERMAL_SOC_MILLI_C,
            global_touch_profile: TouchProfile::default_profile(),
            sidebar_edge: "left".to_string(),
            sidebar_handle_y_fraction: DEFAULT_HANDLE_Y_FRACTION,
            sidebar_shortcuts_customized: false,
            sidebar_shortcut_packages: Vec::new(),
            enabled_games: BTreeSet::new(),
            games: BTreeMap::new(),
            active_session: None,
            color_palette_mode: "EMERALD".to_string(),
            live_log_enabled: true,
            live_log_last_exit_ts: 0,
            telemetry_settings_backup: None,
            multi_window_backup: BTreeMap::new(),
            legacy_migrated: false,
            crosshair: CrosshairConfig::default(),
            right_panel_tools: default_right_panel_tools(),
        }
    }
}

impl AppConfig {
    pub fn sanitize(&mut self) {
        self.battery_protection_floor = sanitize_battery_floor(self.battery_protection_floor);
        self.thermal_threshold_battery = sanitize_thermal_thresh_bat(self.thermal_threshold_battery);
        self.thermal_threshold_soc = sanitize_thermal_thresh_soc(self.thermal_threshold_soc);
        self.global_touch_profile = self.global_touch_profile.sanitized();
        self.sidebar_edge = normalize_sidebar_edge(Some(&self.sidebar_edge));
        self.sidebar_handle_y_fraction = sanitize_handle_y_fraction(self.sidebar_handle_y_fraction);
        self.enabled_games = self
            .enabled_games
            .iter()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .collect();
        let mut seen = BTreeSet::new();
        self.sidebar_shortcut_packages = self
            .sidebar_shortcut_packages
            .iter()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty() && seen.insert(s.clone()))
            .collect();
        for g in self.games.values_mut() {
            if let Some(ref level) = g.perf_level {
                g.perf_level = Some(normalize_perf_level(Some(level), "extreme"));
            }
            if let Some(hz) = g.refresh_rate {
                g.refresh_rate = Some(normalize_refresh_rate(hz));
            }
            if let Some(ref tp) = g.custom_touch_profile {
                g.custom_touch_profile = Some(tp.sanitized());
            }
            if let Some(sat) = g.saturation_boost {
                g.saturation_boost = Some(normalize_saturation_boost(sat));
            }
        }
        self.crosshair = normalize_crosshair_config(&self.crosshair);
        let raw_tools = std::mem::take(&mut self.right_panel_tools);
        self.right_panel_tools = normalize_right_panel_tools(raw_tools);
    }

    pub fn resolve_app_cpu_lock(&self, pkg: &str) -> bool {
        self.games
            .get(pkg)
            .and_then(|g| g.cpu_lock_enabled)
            .unwrap_or(self.global_cpu_lock_default)
    }

    pub fn resolve_perf_level(&self, pkg: &str) -> String {
        let fallback = if self.resolve_app_cpu_lock(pkg) {
            "extreme"
        } else {
            "balanced"
        };
        let raw = self.games.get(pkg).and_then(|g| g.perf_level.as_deref());
        normalize_perf_level(raw, fallback)
    }

    pub fn resolve_refresh_rate(&self, pkg: &str) -> i32 {
        self.games
            .get(pkg)
            .and_then(|g| g.refresh_rate)
            .map(normalize_refresh_rate)
            .unwrap_or(120)
    }

    pub fn resolve_bypass_charging(&self, pkg: &str) -> bool {
        self.games
            .get(pkg)
            .and_then(|g| g.bypass_enabled)
            .unwrap_or(self.global_bypass_default)
    }

    pub fn resolve_overlay_enabled(&self, pkg: &str) -> bool {
        self.games
            .get(pkg)
            .and_then(|g| g.overlay_enabled)
            .unwrap_or(true)
    }

    pub fn resolve_gyro_lock_enabled(&self, pkg: &str) -> bool {
        self.games
            .get(pkg)
            .and_then(|g| g.gyro_lock_enabled)
            .unwrap_or(true)
    }

    pub fn resolve_fpsgo_disabled(&self, pkg: &str) -> bool {
        self.games
            .get(pkg)
            .and_then(|g| g.fpsgo_disabled)
            .unwrap_or(true)
    }

    pub fn resolve_custom_touch_profile(&self, pkg: &str) -> TouchProfile {
        self.games
            .get(pkg)
            .and_then(|g| g.custom_touch_profile.as_ref())
            .map(TouchProfile::sanitized)
            .unwrap_or_else(|| self.global_touch_profile.sanitized())
    }

    pub fn resolve_mapping_enabled(&self, pkg: &str) -> bool {
        let trimmed = pkg.trim();
        if trimmed.is_empty() {
            return false;
        }
        self.games
            .get(trimmed)
            .and_then(|g| g.mapping_enabled)
            .unwrap_or(false)
    }

    pub fn resolve_saturation_boost(&self, pkg: &str) -> f32 {
        let trimmed = pkg.trim();
        if trimmed.is_empty() {
            return DEFAULT_SATURATION_BOOST;
        }
        self.games
            .get(trimmed)
            .and_then(|g| g.saturation_boost)
            .map(normalize_saturation_boost)
            .unwrap_or(DEFAULT_SATURATION_BOOST)
    }

    pub fn build_app_entry(&self, pkg: &str, app_name: &str, added: bool) -> AppEntry {
        let perf = self.resolve_perf_level(pkg);
        AppEntry {
            package_name: pkg.to_string(),
            app_name: app_name.to_string(),
            is_added_to_library: added,
            is_cpu_lock_enabled: perf == "extreme",
            touch_profile: self.resolve_custom_touch_profile(pkg),
            perf_level: perf,
            refresh_rate: self.resolve_refresh_rate(pkg),
            is_bypass_enabled: self.resolve_bypass_charging(pkg),
            is_overlay_enabled: self.resolve_overlay_enabled(pkg),
            is_gyro_lock_enabled: self.resolve_gyro_lock_enabled(pkg),
            is_fpsgo_disabled: self.resolve_fpsgo_disabled(pkg),
            saturation_boost: self.resolve_saturation_boost(pkg),
        }
    }
}

pub struct JsonConfigStore {
    load_error: Option<String>,
    path: PathBuf,
    lock: Mutex<AppConfig>,
}

impl JsonConfigStore {
    pub fn open(dir: &Path) -> Self {
        let path = dir.join(CONFIG_FILE_NAME);
        // A missing file is a new install. A read/parse failure must not turn
        // the next preference update into an overwrite with factory defaults.
        let (mut cfg, load_error) = match fs::read_to_string(&path) {
            Ok(raw) => match serde_json::from_str::<AppConfig>(&raw) {
                Ok(cfg) => (cfg, None),
                Err(e) => (AppConfig::default(), Some(format!("invalid config: {e}"))),
            },
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => (AppConfig::default(), None),
            Err(e) => (AppConfig::default(), Some(format!("cannot read config: {e}"))),
        };
        cfg.sanitize();
        Self {
            load_error,
            path,
            lock: Mutex::new(cfg),
        }
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn snapshot(&self) -> AppConfig {
        self.read(Clone::clone)
    }

    /// Read only the needed fields from one consistent version. Keep I/O and
    /// serialization outside the callback so writers can proceed promptly.
    pub fn read<R>(&self, select: impl FnOnce(&AppConfig) -> R) -> R {
        let cfg = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        select(&cfg)
    }

    pub fn update<F, R>(&self, mutator: F) -> Result<R, String>
    where
        F: FnOnce(&mut AppConfig) -> R,
    {
        if let Some(error) = &self.load_error {
            return Err(error.clone());
        }
        let mut guard = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        let mut draft = guard.clone();
        let res = mutator(&mut draft);
        draft.sanitize();
        self.persist_locked(&draft)?;
        *guard = draft;
        Ok(res)
    }

    fn persist_locked(&self, cfg: &AppConfig) -> Result<(), String> {
        if let Some(parent) = self.path.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("create config dir failed: {e}"))?;
        }
        let payload =
            serde_json::to_string_pretty(cfg).map_err(|e| format!("serialize config: {e}"))?;
        let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
        let tmp_name = format!(
            ".{}.tmp.{}.{}",
            CONFIG_FILE_NAME,
            std::process::id(),
            seq
        );
        let tmp_path = self.path.with_file_name(tmp_name);
        let mut file = fs::File::create(&tmp_path)
            .map_err(|e| format!("create temp config failed: {e}"))?;
        file.write_all(payload.as_bytes())
            .map_err(|e| format!("write temp config failed: {e}"))?;
        file.sync_all()
            .map_err(|e| format!("sync temp config failed: {e}"))?;
        drop(file);
        if let Err(e) = fs::rename(&tmp_path, &self.path) {
            let _ = fs::remove_file(&tmp_path);
            return Err(format!("rename config failed: {e}"));
        }
        Ok(())
    }

    pub fn read_current_boot_id() -> String {
        fs::read_to_string("/proc/sys/kernel/random/boot_id")
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| UNKNOWN_BOOT_ID.to_string())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "agate_cfg_test_{}_{}_{}",
            tag,
            std::process::id(),
            TMP_SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn touch_profile_default_lock_and_clamping() {
        let locked = TouchProfile {
            is_custom: false,
            game_mode: 0,
            tap_sensitivity: 5,
            follow_performance: 5,
            aim_sensitivity: 5,
            tap_stability: 5,
            edge_filter: 3,
        };
        assert_eq!(locked.mode_label(), "Default");
        assert_eq!(locked.effective(), TouchProfile::default_profile());

        let raw = TouchProfile {
            is_custom: true,
            game_mode: 7,
            tap_sensitivity: 99,
            follow_performance: -5,
            aim_sensitivity: 0,
            tap_stability: 7,
            edge_filter: 12,
        };
        let eff = raw.effective();
        assert!(eff.is_custom);
        assert_eq!(eff.game_mode, 1);
        assert_eq!(eff.tap_sensitivity, 5);
        assert_eq!(eff.follow_performance, 1);
        assert_eq!(eff.aim_sensitivity, 1);
        assert_eq!(eff.tap_stability, 5);
        assert_eq!(eff.edge_filter, 3);
        assert_eq!(raw.summary_text(), "Custom \u{00B7} 5/1/1/5 \u{00B7} Edge 3");

        let gm0 = TouchProfile {
            is_custom: true,
            game_mode: 0,
            ..TouchProfile::default_profile()
        };
        assert_eq!(gm0.effective().game_mode, 0);
        assert!(!TelemetryData::default().is_throttling_disabled);
    }

    #[test]
    fn sanitizers_and_normalizers_cover_all_bounds() {
        assert_eq!(normalize_perf_level(Some("EXTREME"), "balanced"), "extreme");
        assert_eq!(normalize_perf_level(Some("Balanced"), "extreme"), "balanced");
        assert_eq!(normalize_perf_level(Some("battery_saver"), "extreme"), "powersave");
        assert_eq!(normalize_perf_level(Some("PowerSave"), "extreme"), "powersave");
        assert_eq!(normalize_perf_level(Some("unknown"), "balanced"), "balanced");
        assert_eq!(normalize_perf_level(None, "extreme"), "extreme");

        assert_eq!(normalize_refresh_rate(60), 60);
        assert_eq!(normalize_refresh_rate(90), 90);
        assert_eq!(normalize_refresh_rate(120), 120);
        assert_eq!(normalize_refresh_rate(144), 120);
        assert_eq!(normalize_refresh_rate(0), 120);
        assert_eq!(normalize_refresh_rate(-1), 120);

        assert_eq!(normalize_sidebar_edge(Some("RIGHT")), "right");
        assert_eq!(normalize_sidebar_edge(Some("left")), "left");
        assert_eq!(normalize_sidebar_edge(Some("top")), "left");
        assert_eq!(normalize_sidebar_edge(None), "left");

        assert!((sanitize_handle_y_fraction(f32::NAN) - 0.22).abs() < 1e-6);
        assert!((sanitize_handle_y_fraction(f32::INFINITY) - 0.22).abs() < 1e-6);
        assert!((sanitize_handle_y_fraction(-1.0) - 0.02).abs() < 1e-6);
        assert!((sanitize_handle_y_fraction(2.0) - 0.85).abs() < 1e-6);
        assert!((sanitize_handle_y_fraction(0.35) - 0.35).abs() < 1e-6);

        assert!((sanitize_max_battery_temp_c(f32::NAN) - 48.0).abs() < 1e-6);
        assert!((sanitize_max_battery_temp_c(f32::INFINITY) - 48.0).abs() < 1e-6);
        assert!((sanitize_max_battery_temp_c(f32::NEG_INFINITY) - 48.0).abs() < 1e-6);
        assert!((sanitize_max_battery_temp_c(30.0) - 45.0).abs() < 1e-6);
        assert!((sanitize_max_battery_temp_c(90.0) - 55.0).abs() < 1e-6);
        assert!((sanitize_max_battery_temp_c(50.5) - 50.5).abs() < 1e-6);

        assert!((deci_c_to_celsius(480) - 48.0).abs() < 1e-3);
        assert!((milli_c_to_celsius(85_000) - 85.0).abs() < 1e-3);
    }

    #[test]
    fn active_session_validation_rejects_reboot_expiry_and_clock_skew() {
        let max_age = 12 * 60 * 60 * 1000;
        assert!(is_active_session_valid(
            Some("boot-1"),
            "boot-1",
            100_000,
            160_000,
            1_700_000_000_000,
            1_700_000_060_000,
            max_age
        ));
        assert!(!is_active_session_valid(
            Some("boot-old"),
            "boot-1",
            100_000,
            160_000,
            1_700_000_000_000,
            1_700_000_060_000,
            max_age
        ));
        assert!(!is_active_session_valid(
            None,
            "boot-1",
            100_000,
            160_000,
            1_700_000_000_000,
            1_700_000_060_000,
            max_age
        ));
        assert!(!is_active_session_valid(
            Some(UNKNOWN_BOOT_ID),
            UNKNOWN_BOOT_ID,
            100_000,
            160_000,
            1_700_000_000_000,
            1_700_000_060_000,
            max_age
        ));
        assert!(!is_active_session_valid(
            Some("boot-1"),
            "boot-1",
            100_000,
            160_000,
            1_700_000_060_000,
            1_700_000_000_000,
            max_age
        ));
        assert!(!is_active_session_valid(
            Some("boot-1"),
            "boot-1",
            160_000,
            100_000,
            1_700_000_000_000,
            1_700_000_060_000,
            max_age
        ));
        assert!(!is_active_session_valid(
            Some("boot-1"),
            "boot-1",
            100_000,
            100_000 + max_age + 1,
            1_700_000_000_000,
            1_700_000_060_000,
            max_age
        ));
    }

    #[test]
    fn ui_pure_helpers_and_theme_mode_parsing() {
        assert_eq!(compute_capped_icon_dimensions(64, 64, 128), (64, 64));
        assert_eq!(compute_capped_icon_dimensions(128, 128, 128), (128, 128));
        assert_eq!(compute_capped_icon_dimensions(512, 256, 128), (128, 64));
        assert_eq!(compute_capped_icon_dimensions(256, 512, 128), (64, 128));
        assert_eq!(compute_capped_icon_dimensions(-1, 0, 128), (128, 128));
        assert_eq!(compute_capped_icon_dimensions(10_000, 1, 128), (128, 1));
        assert_eq!(compute_capped_icon_dimensions(200, 200, 0), (1, 1));

        assert_eq!(snap_to_range(0.0, 1, 5), 1);
        assert_eq!(snap_to_range(-0.5, 1, 5), 1);
        assert_eq!(snap_to_range(0.5, 1, 5), 3);
        assert_eq!(snap_to_range(0.74, 1, 5), 4);
        assert_eq!(snap_to_range(1.0, 1, 5), 5);
        assert_eq!(snap_to_range(2.5, 1, 5), 5);
        assert_eq!(snap_to_range(f32::NAN, 1, 5), 1);
        assert_eq!(snap_to_range(f32::INFINITY, 1, 5), 1);
        assert_eq!(snap_to_range(0.67, 0, 3), 2);

        assert!((compute_slider_value(0.0, 200.0, 0.05, 1.0) - 0.05).abs() < 1e-4);
        assert!((compute_slider_value(200.0, 200.0, 0.05, 1.0) - 1.0).abs() < 1e-4);
        assert!((compute_slider_value(100.0, 200.0, 0.05, 1.0) - 0.525).abs() < 1e-4);
        assert!((compute_slider_value(-50.0, 200.0, 0.05, 1.0) - 0.05).abs() < 1e-4);
        assert!((compute_slider_value(300.0, 200.0, 0.05, 1.0) - 1.0).abs() < 1e-4);
        assert!((compute_slider_value(10.0, 0.0, 0.05, 1.0) - 0.05).abs() < 1e-4);
        assert!((compute_slider_value(f32::NAN, 200.0, 0.05, 1.0) - 0.05).abs() < 1e-4);

        assert!(!is_dynamic_color_supported(29));
        assert!(!is_dynamic_color_supported(30));
        assert!(is_dynamic_color_supported(31));
        assert!(is_dynamic_color_supported(34));
        assert_eq!(parse_color_palette_mode(Some("CYAN"), 30), ColorPaletteMode::Cyan);
        assert_eq!(parse_color_palette_mode(Some(" AMBER "), 30), ColorPaletteMode::Amber);
        assert_eq!(parse_color_palette_mode(Some("SYSTEM"), 31), ColorPaletteMode::System);
        assert_eq!(parse_color_palette_mode(Some("SYSTEM"), 30), ColorPaletteMode::Emerald);
        assert_eq!(parse_color_palette_mode(None, 34), ColorPaletteMode::Emerald);
        assert_eq!(parse_color_palette_mode(Some("emerald"), 34), ColorPaletteMode::Emerald);
    }

    #[test]
    fn feature_summary_respects_eco_mode_and_fallback() {
        let mut app = AppEntry {
            package_name: "com.game".to_string(),
            app_name: "Game".to_string(),
            is_added_to_library: true,
            is_cpu_lock_enabled: true,
            touch_profile: TouchProfile::default_profile(),
            perf_level: "extreme".to_string(),
            refresh_rate: 120,
            is_bypass_enabled: true,
            is_overlay_enabled: true,
            is_gyro_lock_enabled: true,
            is_fpsgo_disabled: true,
            saturation_boost: 1.0,
        };
        assert_eq!(
            format_active_feature_summary(&app),
            "Bypass \u{00B7} FPSGO off \u{00B7} Gyro \u{00B7} Sidebar"
        );
        app.saturation_boost = 1.4;
        assert_eq!(
            format_active_feature_summary(&app),
            "Bypass \u{00B7} FPSGO off \u{00B7} Gyro \u{00B7} Sidebar \u{00B7} Sat 1.4x"
        );
        app.saturation_boost = 1.45;
        assert_eq!(
            format_active_feature_summary(&app),
            "Bypass \u{00B7} FPSGO off \u{00B7} Gyro \u{00B7} Sidebar \u{00B7} Sat 1.45x"
        );
        app.saturation_boost = 1.0;
        app.perf_level = "powersave".to_string();
        assert_eq!(format_active_feature_summary(&app), "Sidebar");
        app.is_overlay_enabled = false;
        assert_eq!(format_active_feature_summary(&app), "Touch Default");
        app.touch_profile.is_custom = true;
        assert_eq!(format_active_feature_summary(&app), "Touch Custom");
        app.saturation_boost = 1.6;
        assert_eq!(format_active_feature_summary(&app), "Sat 1.6x");
    }

    #[test]
    fn saturation_boost_normalizer_and_legacy_json_compat() {
        assert!((normalize_saturation_boost(1.0) - 1.0).abs() < 1e-6);
        assert!((normalize_saturation_boost(1.45) - 1.45).abs() < 1e-6);
        assert!((normalize_saturation_boost(2.0) - 2.0).abs() < 1e-6);
        assert!((normalize_saturation_boost(0.2) - 1.0).abs() < 1e-6);
        assert!((normalize_saturation_boost(3.7) - 2.0).abs() < 1e-6);
        assert!((normalize_saturation_boost(f32::NAN) - 1.0).abs() < 1e-6);
        assert!((normalize_saturation_boost(f32::INFINITY) - 1.0).abs() < 1e-6);

        // Legacy AppEntry JSON without saturationBoost defaults cleanly to 1.0
        let legacy_app: AppEntry = serde_json::from_str(
            r#"{"packageName":"com.old","appName":"Old"}"#,
        )
        .unwrap();
        assert!((legacy_app.saturation_boost - 1.0).abs() < 1e-6);

        // Legacy AppConfig JSON without saturationBoost in games defaults cleanly to 1.0
        let mut legacy_cfg: AppConfig = serde_json::from_str(
            r#"{"games":{"com.old":{"perfLevel":"extreme","refreshRate":120}}}"#,
        )
        .unwrap();
        legacy_cfg.sanitize();
        assert!((legacy_cfg.resolve_saturation_boost("com.old") - 1.0).abs() < 1e-6);
        assert!((legacy_cfg.build_app_entry("com.old", "Old", true).saturation_boost - 1.0).abs() < 1e-6);
    }

    #[test]
    fn json_config_store_persists_sanitized_state_atomically() {
        let dir = temp_dir("persist");
        let store = JsonConfigStore::open(&dir);
        store
            .update(|cfg| {
                cfg.battery_protection_floor = 5;
                cfg.sidebar_edge = "RIGHT".to_string();
                cfg.enabled_games.insert("com.miHoYo.GenshinImpact".to_string());
                cfg.enabled_games.insert("   ".to_string());
                cfg.games.insert(
                    "com.miHoYo.GenshinImpact".to_string(),
                    PerGameConfig {
                        perf_level: Some("EXTREME".to_string()),
                        cpu_lock_enabled: Some(true),
                        refresh_rate: Some(144),
                        saturation_boost: Some(2.8),
                        ..Default::default()
                    },
                );
            })
            .unwrap();

        let reloaded = JsonConfigStore::open(&dir).snapshot();
        assert_eq!(reloaded.battery_protection_floor, 10);
        assert_eq!(reloaded.sidebar_edge, "right");
        assert_eq!(reloaded.enabled_games.len(), 1);
        assert_eq!(reloaded.resolve_refresh_rate("com.miHoYo.GenshinImpact"), 120);
        assert_eq!(reloaded.resolve_perf_level("com.miHoYo.GenshinImpact"), "extreme");
        assert!((reloaded.resolve_saturation_boost("com.miHoYo.GenshinImpact") - 2.0).abs() < 1e-5);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn crosshair_config_normalizes_clamps_accepts_signed_and_unsigned_argb_and_round_trips() {
        let def = CrosshairConfig::default();
        assert!(!def.enabled);
        assert_eq!(def.style, "circle_cross");
        assert_eq!(def.color_argb as u32, 0xFF00_FF88);
        assert!((def.size_dp - 22.0).abs() < 1e-5);
        assert!((def.thickness_dp - 2.0).abs() < 1e-5);
        assert!((def.opacity - 0.90).abs() < 1e-5);
        assert!((def.offset_x_dp - 0.0).abs() < 1e-5);
        assert!((def.offset_y_dp - 0.0).abs() < 1e-5);

        // Verify exact camelCase JSON keys expected by Kotlin
        let serialized = serde_json::to_value(&def).unwrap();
        for key in [
            "enabled",
            "style",
            "colorArgb",
            "sizeDp",
            "thicknessDp",
            "opacity",
            "offsetXDp",
            "offsetYDp",
        ] {
            assert!(
                serialized.get(key).is_some(),
                "CrosshairConfig JSON missing expected key '{}'",
                key
            );
        }

        // Accepts unsigned u32 (4278255496 = 0xFF00FF88) and signed i32 (-16711800) identically
        let unsigned_cfg: CrosshairConfig =
            serde_json::from_str(r#"{"enabled":true,"style":"T_CROSS","colorArgb":4278255496,"sizeDp":999,"thicknessDp":0.1,"opacity":5.0,"offsetXDp":-100,"offsetYDp":100}"#).unwrap();
        let norm_u = normalize_crosshair_config(&unsigned_cfg);
        assert!(norm_u.enabled);
        assert_eq!(norm_u.style, "t_cross");
        assert_eq!(norm_u.color_argb, -16_711_800);
        assert_eq!(norm_u.color_argb as u32, 0xFF00_FF88);
        assert!((norm_u.size_dp - 64.0).abs() < 1e-5);
        assert!((norm_u.thickness_dp - 1.0).abs() < 1e-5);
        assert!((norm_u.opacity - 1.0).abs() < 1e-5);
        assert!((norm_u.offset_x_dp - (-48.0)).abs() < 1e-5);
        assert!((norm_u.offset_y_dp - 48.0).abs() < 1e-5);

        let signed_cfg: CrosshairConfig =
            serde_json::from_str(r#"{"colorArgb":-16711800,"style":"unknown_shape","sizeDp":2,"thicknessDp":99,"opacity":0.01}"#).unwrap();
        let norm_s = normalize_crosshair_config(&signed_cfg);
        assert_eq!(norm_s.style, "circle_cross");
        assert_eq!(norm_s.color_argb as u32, 0xFF00_FF88);
        assert!((norm_s.size_dp - 8.0).abs() < 1e-5);
        assert!((norm_s.thickness_dp - 6.0).abs() < 1e-5);
        assert!((norm_s.opacity - 0.15).abs() < 1e-5);

        // NaN / Infinity fallback to defaults
        let nan_norm = normalize_crosshair_config(&CrosshairConfig {
            enabled: true,
            style: "dot".to_string(),
            color_argb: 0xFFFF_3B30_u32 as i32,
            size_dp: f32::NAN,
            thickness_dp: f32::INFINITY,
            opacity: f32::NEG_INFINITY,
            offset_x_dp: f32::NAN,
            offset_y_dp: f32::INFINITY,
        });
        assert!((nan_norm.size_dp - DEFAULT_CROSSHAIR_SIZE_DP).abs() < 1e-5);
        assert!((nan_norm.thickness_dp - DEFAULT_CROSSHAIR_THICKNESS_DP).abs() < 1e-5);
        assert!((nan_norm.opacity - DEFAULT_CROSSHAIR_OPACITY).abs() < 1e-5);
        assert!((nan_norm.offset_x_dp - 0.0).abs() < 1e-5);
        assert!((nan_norm.offset_y_dp - 0.0).abs() < 1e-5);

        // Legacy agate_config.json without crosshair or rightPanelTools hydrates defaults cleanly
        let dir = temp_dir("crosshair_legacy");
        fs::write(dir.join(CONFIG_FILE_NAME), r#"{"sidebarEdge":"left"}"#).unwrap();
        let snap = JsonConfigStore::open(&dir).snapshot();
        assert_eq!(snap.crosshair, CrosshairConfig::default());
        assert_eq!(snap.right_panel_tools, default_right_panel_tools());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn right_panel_tools_normalizes_dedups_strips_unknown_and_appends_missing() {
        let input = vec![
            QuickToolSlot { id: "CROSSHAIR".to_string(), visible: true },
            QuickToolSlot { id: "unknown_tool".to_string(), visible: true },
            QuickToolSlot { id: "dnd".to_string(), visible: false },
            QuickToolSlot { id: "crosshair".to_string(), visible: false }, // duplicate ignored
            QuickToolSlot { id: "record".to_string(), visible: true },
        ];
        let norm = normalize_right_panel_tools(input);
        let ids: Vec<&str> = norm.iter().map(|s| s.id.as_str()).collect();
        assert_eq!(
            ids,
            vec!["crosshair", "dnd", "record", "clean_ram", "capture", "mute", "mapping"]
        );
        assert!(norm[0].visible); // first crosshair won
        assert!(!norm[1].visible); // dnd kept false
        assert!(norm[2].visible); // record kept true
        assert!(norm[3..].iter().all(|s| s.visible)); // missing builtins appended visible: true

        // If all tools hidden, first tool is kept visible so Right Panel is never empty
        let all_hidden: Vec<QuickToolSlot> = DEFAULT_RIGHT_PANEL_TOOL_IDS
            .iter()
            .map(|&id| QuickToolSlot { id: id.to_string(), visible: false })
            .collect();
        let guarded = normalize_right_panel_tools(all_hidden);
        assert!(guarded[0].visible);
        assert!(guarded[1..].iter().all(|s| !s.visible));
    }
}
