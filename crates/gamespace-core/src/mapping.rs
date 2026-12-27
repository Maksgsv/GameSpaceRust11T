use crate::macro_dsl::MAX_LOOP_COUNT;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

pub const MIN_TRIGGER_SIZE_DP: f32 = 28.0;
pub const MAX_TRIGGER_SIZE_DP: f32 = 180.0;
pub const DEFAULT_TRIGGER_SIZE_DP: f32 = 52.0;
pub const MIN_TRIGGER_OPACITY: f32 = 0.18;
pub const MAX_TRIGGER_OPACITY: f32 = 1.0;
pub const DEFAULT_TRIGGER_OPACITY: f32 = 0.58;
pub const MIN_RAPID_FIRE_INTERVAL_MS: i64 = 25;
pub const MAX_RAPID_FIRE_INTERVAL_MS: i64 = 2000;
pub const MIN_SWIPE_DURATION_MS: i64 = 40;
pub const MAX_SWIPE_DURATION_MS: i64 = 2500;
pub const DEFAULT_MACRO_SCRIPT: &str = "# Comments\n# One command per line\n";

pub const DEFAULT_BASE_WIDTH_PX: i32 = 2400;
pub const DEFAULT_BASE_HEIGHT_PX: i32 = 1080;
pub const MIN_BASE_DIM_PX: i32 = 100;
pub const MAX_BASE_DIM_PX: i32 = 16_384;
pub const MAX_STORE_BYTES: usize = 2 * 1024 * 1024;
pub const MAX_PROFILES_PER_GAME: usize = 24;
pub const MAX_NODES_PER_PROFILE: usize = 48;
pub const MAX_TARGETS_PER_NODE: usize = 16;
pub const MAX_ID_LENGTH: usize = 64;
pub const MAX_NAME_LENGTH: usize = 64;
pub const MAX_LABEL_LENGTH: usize = 24;
pub const MAX_MACRO_SCRIPT_CHARS: usize = 65_536;
pub const MAX_FILENAME_STEM_LENGTH: usize = 180;

static UUID_SEQ: AtomicU64 = AtomicU64::new(1);

pub fn uuid8() -> String {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos() as u64)
        .unwrap_or(0);
    let seq = UUID_SEQ.fetch_add(1, Ordering::Relaxed);
    let mut x = nanos ^ seq.wrapping_mul(0x9E37_79B9_7F4A_7C15) ^ (std::process::id() as u64);
    x ^= x >> 30;
    x = x.wrapping_mul(0xBF58_476D_1CE4_E5B9);
    x ^= x >> 27;
    x = x.wrapping_mul(0x94D0_49BB_1331_11EB);
    x ^= x >> 31;
    format!("{:08x}", (x & 0xFFFF_FFFF) as u32)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ActionMode {
    TouchRemap,
    Multiply,
    Swipe,
    Order,
    MultiTouchMacro,
}

impl ActionMode {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::TouchRemap => "TOUCH_REMAP",
            Self::Multiply => "MULTIPLY",
            Self::Swipe => "SWIPE",
            Self::Order => "ORDER",
            Self::MultiTouchMacro => "MULTI_TOUCH_MACRO",
        }
    }

    pub fn from_str_or_default(raw: Option<&str>) -> Self {
        match raw.map(str::trim) {
            Some("TOUCH_REMAP") => Self::TouchRemap,
            Some("MULTIPLY") => Self::Multiply,
            Some("SWIPE") => Self::Swipe,
            Some("ORDER") => Self::Order,
            Some("MULTI_TOUCH_MACRO") => Self::MultiTouchMacro,
            _ => Self::TouchRemap,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TargetPoint {
    pub id: String,
    pub x: f32,
    pub y: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MappingNodeConfig {
    pub id: String,
    pub label: String,
    pub mode: ActionMode,
    pub trigger_x: f32,
    pub trigger_y: f32,
    pub trigger_size_dp: f32,
    pub trigger_opacity: f32,
    pub targets: Vec<TargetPoint>,
    pub rapid_fire_interval_ms: i64,
    pub swipe_duration_ms: i64,
    pub macro_script: String,
}

impl Default for MappingNodeConfig {
    fn default() -> Self {
        Self {
            id: uuid8(),
            label: "K1".to_string(),
            mode: ActionMode::TouchRemap,
            trigger_x: 0.22,
            trigger_y: 0.35,
            trigger_size_dp: DEFAULT_TRIGGER_SIZE_DP,
            trigger_opacity: DEFAULT_TRIGGER_OPACITY,
            targets: Vec::new(),
            rapid_fire_interval_ms: 80,
            swipe_duration_ms: 180,
            macro_script: DEFAULT_MACRO_SCRIPT.to_string(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NamedMappingProfile {
    pub id: String,
    pub name: String,
    pub base_width_px: i32,
    pub base_height_px: i32,
    pub nodes: Vec<MappingNodeConfig>,
}

impl Default for NamedMappingProfile {
    fn default() -> Self {
        Self {
            id: uuid8(),
            name: "Profile 1".to_string(),
            base_width_px: DEFAULT_BASE_WIDTH_PX,
            base_height_px: DEFAULT_BASE_HEIGHT_PX,
            nodes: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GameMappingStore {
    pub package_name: String,
    pub active_profile_id: String,
    pub profiles: Vec<NamedMappingProfile>,
}

impl GameMappingStore {
    pub fn default_for(package_name: &str) -> Self {
        let pkg = package_name.trim();
        let safe_pkg = if pkg.is_empty() { "global" } else { pkg };
        // Opening the editor and its first save load the same unsaved profile twice.
        let profile = NamedMappingProfile {
            id: "p1".to_string(),
            ..NamedMappingProfile::default()
        };
        let active_id = profile.id.clone();
        Self {
            package_name: safe_pkg.to_string(),
            active_profile_id: active_id,
            profiles: vec![profile],
        }
    }

    pub fn active_profile(&self) -> NamedMappingProfile {
        self.profiles
            .iter()
            .find(|p| p.id == self.active_profile_id)
            .or_else(|| self.profiles.first())
            .cloned()
            .unwrap_or_default()
    }
}

fn sha256(data: &[u8]) -> [u8; 32] {
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4,
        0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe,
        0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f,
        0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
        0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc,
        0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
        0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116,
        0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7,
        0xc67178f2,
    ];
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab,
        0x5be0cd19,
    ];
    let bit_len = (data.len() as u64).wrapping_mul(8);
    let mut msg = data.to_vec();
    msg.push(0x80);
    while msg.len() % 64 != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_be_bytes());

    for chunk in msg.chunks_exact(64) {
        let mut w = [0u32; 64];
        for (i, word) in chunk.chunks_exact(4).enumerate() {
            w[i] = u32::from_be_bytes([word[0], word[1], word[2], word[3]]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let temp1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let temp2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(temp1);
            d = c;
            c = b;
            b = a;
            a = temp1.wrapping_add(temp2);
        }
        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }
    let mut out = [0u8; 32];
    for (i, val) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&val.to_be_bytes());
    }
    out
}

pub fn sanitize_package_filename(pkg: &str) -> String {
    let mut safe: String = pkg
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-') {
                c
            } else {
                '_'
            }
        })
        .collect();
    while safe.contains("..") {
        safe = safe.replace("..", "_");
    }
    let trimmed = safe.trim_start_matches('.');
    if trimmed.trim().is_empty() {
        return "global".to_string();
    }
    if trimmed.len() <= MAX_FILENAME_STEM_LENGTH {
        return trimmed.to_string();
    }
    let digest = sha256(pkg.as_bytes());
    let mut hash_hex = String::with_capacity(12);
    for b in &digest[..6] {
        hash_hex.push_str(&format!("{:02x}", b));
    }
    let prefix_len = (MAX_FILENAME_STEM_LENGTH - 12 - 1).max(1);
    format!("{}_{}", &trimmed[..prefix_len], hash_hex)
}

fn take_chars(s: &str, max_chars: usize) -> String {
    s.chars().take(max_chars).collect()
}

fn unique_id(raw: Option<&str>, fallback: &str, used: &mut HashSet<String>) -> String {
    let base = raw
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| take_chars(s, MAX_ID_LENGTH))
        .unwrap_or_else(|| take_chars(fallback, MAX_ID_LENGTH));
    if used.insert(base.clone()) {
        return base;
    }
    let mut suffix = 2usize;
    loop {
        let tag = format!("_{}", suffix);
        let max_prefix = MAX_ID_LENGTH.saturating_sub(tag.len()).max(1);
        let candidate = format!("{}{}", take_chars(&base, max_prefix), tag);
        if used.insert(candidate.clone()) {
            return candidate;
        }
        suffix += 1;
    }
}

fn sanitize_f32(v: f32, fallback: f32, lo: f32, hi: f32) -> f32 {
    if v.is_finite() {
        v.clamp(lo, hi)
    } else {
        fallback.clamp(lo, hi)
    }
}

fn opt_string(obj: &serde_json::Map<String, Value>, key: &str) -> Option<String> {
    match obj.get(key) {
        Some(Value::String(s)) => Some(s.clone()),
        Some(Value::Null) | None => None,
        Some(Value::Number(n)) => Some(n.to_string()),
        Some(Value::Bool(b)) => Some(b.to_string()),
        _ => None,
    }
}

fn opt_f32(obj: &serde_json::Map<String, Value>, key: &str, fallback: f32, lo: f32, hi: f32) -> f32 {
    let raw = match obj.get(key) {
        Some(Value::Number(n)) => n.as_f64().map(|v| v as f32),
        Some(Value::String(s)) => s.trim().parse::<f32>().ok(),
        _ => None,
    };
    match raw {
        Some(v) if v.is_finite() => v.clamp(lo, hi),
        _ => fallback.clamp(lo, hi),
    }
}

fn opt_i32(obj: &serde_json::Map<String, Value>, key: &str, fallback: i32, lo: i32, hi: i32) -> i32 {
    let raw = match obj.get(key) {
        Some(Value::Number(n)) => n
            .as_i64()
            .map(|v| v.clamp(i32::MIN as i64, i32::MAX as i64) as i32)
            .or_else(|| {
                n.as_f64()
                    .filter(|f| f.is_finite())
                    .map(|f| f.clamp(i32::MIN as f64, i32::MAX as f64) as i32)
            }),
        Some(Value::String(s)) => s.trim().parse::<i32>().ok(),
        _ => None,
    };
    raw.unwrap_or(fallback).clamp(lo, hi)
}

fn opt_i64(obj: &serde_json::Map<String, Value>, key: &str, fallback: i64, lo: i64, hi: i64) -> i64 {
    let raw = match obj.get(key) {
        Some(Value::Number(n)) => n.as_i64().or_else(|| {
            n.as_f64()
                .filter(|f| f.is_finite())
                .map(|f| f.clamp(lo as f64, hi as f64) as i64)
        }),
        Some(Value::String(s)) => s.trim().parse::<i64>().ok(),
        _ => None,
    };
    raw.unwrap_or(fallback).clamp(lo, hi)
}

fn sanitize_node(node: &MappingNodeConfig, idx: usize, used_ids: &mut HashSet<String>) -> MappingNodeConfig {
    let id = unique_id(Some(&node.id), &format!("n{}", idx), used_ids);
    let label_trimmed = node.label.trim();
    let label = if label_trimmed.is_empty() {
        format!("K{}", idx + 1)
    } else {
        take_chars(label_trimmed, MAX_LABEL_LENGTH)
    };
    let mut used_tids = HashSet::new();
    let targets: Vec<TargetPoint> = node
        .targets
        .iter()
        .take(MAX_TARGETS_PER_NODE)
        .enumerate()
        .map(|(ti, t)| TargetPoint {
            id: unique_id(Some(&t.id), &format!("t{}", ti), &mut used_tids),
            x: sanitize_f32(t.x, 0.5, 0.0, 1.0),
            y: sanitize_f32(t.y, 0.5, 0.0, 1.0),
        })
        .collect();
    MappingNodeConfig {
        id,
        label,
        mode: node.mode,
        trigger_x: sanitize_f32(node.trigger_x, 0.2, 0.0, 1.0),
        trigger_y: sanitize_f32(node.trigger_y, 0.35, 0.0, 1.0),
        trigger_size_dp: sanitize_f32(
            node.trigger_size_dp,
            DEFAULT_TRIGGER_SIZE_DP,
            MIN_TRIGGER_SIZE_DP,
            MAX_TRIGGER_SIZE_DP,
        ),
        trigger_opacity: sanitize_f32(
            node.trigger_opacity,
            DEFAULT_TRIGGER_OPACITY,
            MIN_TRIGGER_OPACITY,
            MAX_TRIGGER_OPACITY,
        ),
        targets,
        rapid_fire_interval_ms: node
            .rapid_fire_interval_ms
            .clamp(MIN_RAPID_FIRE_INTERVAL_MS, MAX_RAPID_FIRE_INTERVAL_MS),
        swipe_duration_ms: node
            .swipe_duration_ms
            .clamp(MIN_SWIPE_DURATION_MS, MAX_SWIPE_DURATION_MS),
        macro_script: take_chars(&node.macro_script, MAX_MACRO_SCRIPT_CHARS),
    }
}

pub fn serialize_store(store: &GameMappingStore) -> Result<String, String> {
    if store.profiles.len() > MAX_PROFILES_PER_GAME
        || store.profiles.iter().any(|p| p.nodes.len() > MAX_NODES_PER_PROFILE)
    {
        return Err("mapping profile or node limit exceeded".to_string());
    }
    let safe_pkg = {
        let t = store.package_name.trim();
        if t.is_empty() { "global" } else { t }
    };
    let mut used_pids = HashSet::new();
    let mut sanitized_profiles = Vec::new();
    for (pidx, p) in store.profiles.iter().enumerate() {
        let pid = unique_id(Some(&p.id), &format!("p{}", pidx + 1), &mut used_pids);
        let pname = {
            let t = p.name.trim();
            if t.is_empty() {
                format!("Profile {}", pidx + 1)
            } else {
                take_chars(t, MAX_NAME_LENGTH)
            }
        };
        let mut used_nids = HashSet::new();
        let nodes: Vec<Value> = p
            .nodes
            .iter()
            .enumerate()
            .map(|(ni, n)| {
                let sn = sanitize_node(n, ni, &mut used_nids);
                let targets_json: Vec<Value> = sn
                    .targets
                    .iter()
                    .map(|t| {
                        json!({
                            "id": t.id,
                            "x": t.x as f64,
                            "y": t.y as f64
                        })
                    })
                    .collect();
                json!({
                    "id": sn.id,
                    "label": sn.label,
                    "mode": sn.mode.as_str(),
                    "triggerX": sn.trigger_x as f64,
                    "triggerY": sn.trigger_y as f64,
                    "triggerSizeDp": sn.trigger_size_dp as f64,
                    "triggerOpacity": sn.trigger_opacity as f64,
                    "rapidFireIntervalMs": sn.rapid_fire_interval_ms,
                    "swipeDurationMs": sn.swipe_duration_ms,
                    "macroScript": sn.macro_script,
                    "targets": targets_json
                })
            })
            .collect();
        sanitized_profiles.push((
            pid.clone(),
            json!({
                "id": pid,
                "name": pname,
                "baseWidthPx": p.base_width_px.clamp(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
                "baseHeightPx": p.base_height_px.clamp(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
                "nodes": nodes
            }),
        ));
    }

    if sanitized_profiles.is_empty() {
        let def = NamedMappingProfile::default();
        sanitized_profiles.push((
            def.id.clone(),
            json!({
                "id": def.id,
                "name": def.name,
                "baseWidthPx": def.base_width_px,
                "baseHeightPx": def.base_height_px,
                "nodes": []
            }),
        ));
    }

    let active_id = if sanitized_profiles
        .iter()
        .any(|(id, _)| id == &store.active_profile_id)
    {
        store.active_profile_id.clone()
    } else {
        sanitized_profiles[0].0.clone()
    };

    let profiles_arr: Vec<Value> = sanitized_profiles.into_iter().map(|(_, v)| v).collect();
    let root = json!({
        "packageName": safe_pkg,
        "version": 2,
        "activeProfileId": active_id,
        "profiles": profiles_arr
    });
    serde_json::to_string_pretty(&root).map_err(|e| format!("serialize mapping store: {e}"))
}

fn parse_nodes_array(arr: &[Value]) -> Vec<MappingNodeConfig> {
    let mut used_nids = HashSet::new();
    let mut out = Vec::new();
    for (ni, item) in arr.iter().take(MAX_NODES_PER_PROFILE).enumerate() {
        let Some(obj) = item.as_object() else {
            continue;
        };
        let raw_id = opt_string(obj, "id");
        let id = unique_id(raw_id.as_deref(), &format!("n{}", ni), &mut used_nids);
        let label = opt_string(obj, "label")
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .map(|s| take_chars(&s, MAX_LABEL_LENGTH))
            .unwrap_or_else(|| format!("K{}", ni + 1));
        let mode = ActionMode::from_str_or_default(opt_string(obj, "mode").as_deref());
        let trigger_x = opt_f32(obj, "triggerX", 0.2, 0.0, 1.0);
        let trigger_y = opt_f32(obj, "triggerY", 0.35, 0.0, 1.0);
        let trigger_size_dp = opt_f32(
            obj,
            "triggerSizeDp",
            DEFAULT_TRIGGER_SIZE_DP,
            MIN_TRIGGER_SIZE_DP,
            MAX_TRIGGER_SIZE_DP,
        );
        let trigger_opacity = opt_f32(
            obj,
            "triggerOpacity",
            DEFAULT_TRIGGER_OPACITY,
            MIN_TRIGGER_OPACITY,
            MAX_TRIGGER_OPACITY,
        );
        let rapid_fire_interval_ms = opt_i64(
            obj,
            "rapidFireIntervalMs",
            80,
            MIN_RAPID_FIRE_INTERVAL_MS,
            MAX_RAPID_FIRE_INTERVAL_MS,
        );
        let swipe_duration_ms = opt_i64(
            obj,
            "swipeDurationMs",
            180,
            MIN_SWIPE_DURATION_MS,
            MAX_SWIPE_DURATION_MS,
        );
        let macro_script = opt_string(obj, "macroScript")
            .map(|s| take_chars(&s, MAX_MACRO_SCRIPT_CHARS))
            .unwrap_or_else(|| DEFAULT_MACRO_SCRIPT.to_string());

        let mut used_tids = HashSet::new();
        let mut targets = Vec::new();
        if let Some(t_arr) = obj.get("targets").and_then(Value::as_array) {
            for (ti, t_val) in t_arr.iter().take(MAX_TARGETS_PER_NODE).enumerate() {
                let Some(t_obj) = t_val.as_object() else {
                    continue;
                };
                let tid = unique_id(
                    opt_string(t_obj, "id").as_deref(),
                    &format!("t{}", ti),
                    &mut used_tids,
                );
                targets.push(TargetPoint {
                    id: tid,
                    x: opt_f32(t_obj, "x", 0.5, 0.0, 1.0),
                    y: opt_f32(t_obj, "y", 0.5, 0.0, 1.0),
                });
            }
        }
        out.push(MappingNodeConfig {
            id,
            label,
            mode,
            trigger_x,
            trigger_y,
            trigger_size_dp,
            trigger_opacity,
            targets,
            rapid_fire_interval_ms,
            swipe_duration_ms,
            macro_script,
        });
    }
    out
}

pub fn deserialize_store(raw_json: &str, fallback_package: &str) -> Result<GameMappingStore, String> {
    let safe_pkg = {
        let t = fallback_package.trim();
        if t.is_empty() { "global" } else { t }
    };
    let parsed: Value =
        serde_json::from_str(raw_json).map_err(|e| format!("invalid mapping JSON: {e}"))?;
    let root = parsed
        .as_object()
        .ok_or_else(|| "mapping JSON root must be object".to_string())?;

    let mut profiles = Vec::new();
    let mut used_pids = HashSet::new();

    if let Some(p_arr) = root.get("profiles").and_then(Value::as_array) {
        for (pidx, p_val) in p_arr.iter().take(MAX_PROFILES_PER_GAME).enumerate() {
            let Some(p_obj) = p_val.as_object() else {
                continue;
            };
            let fallback_id = format!("p{}", pidx + 1);
            let id = unique_id(opt_string(p_obj, "id").as_deref(), &fallback_id, &mut used_pids);
            let name = opt_string(p_obj, "name")
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
                .map(|s| take_chars(&s, MAX_NAME_LENGTH))
                .unwrap_or_else(|| format!("Profile {}", pidx + 1));
            let base_width_px = opt_i32(
                p_obj,
                "baseWidthPx",
                DEFAULT_BASE_WIDTH_PX,
                MIN_BASE_DIM_PX,
                MAX_BASE_DIM_PX,
            );
            let base_height_px = opt_i32(
                p_obj,
                "baseHeightPx",
                DEFAULT_BASE_HEIGHT_PX,
                MIN_BASE_DIM_PX,
                MAX_BASE_DIM_PX,
            );
            let nodes = p_obj
                .get("nodes")
                .and_then(Value::as_array)
                .map(|a| parse_nodes_array(a))
                .unwrap_or_default();
            profiles.push(NamedMappingProfile {
                id,
                name,
                base_width_px,
                base_height_px,
                nodes,
            });
        }
    } else {
        // Legacy v1 migration
        let base_width_px = opt_i32(
            root,
            "baseWidthPx",
            DEFAULT_BASE_WIDTH_PX,
            MIN_BASE_DIM_PX,
            MAX_BASE_DIM_PX,
        );
        let base_height_px = opt_i32(
            root,
            "baseHeightPx",
            DEFAULT_BASE_HEIGHT_PX,
            MIN_BASE_DIM_PX,
            MAX_BASE_DIM_PX,
        );
        let nodes = root
            .get("nodes")
            .and_then(Value::as_array)
            .map(|a| parse_nodes_array(a))
            .unwrap_or_default();
        profiles.push(NamedMappingProfile {
            id: "p1".to_string(),
            name: "Profile 1".to_string(),
            base_width_px,
            base_height_px,
            nodes,
        });
    }

    if profiles.is_empty() {
        return Ok(GameMappingStore::default_for(safe_pkg));
    }

    let req_active = opt_string(root, "activeProfileId").unwrap_or_default();
    let active_profile_id = if profiles.iter().any(|p| p.id == req_active) {
        req_active
    } else {
        profiles[0].id.clone()
    };

    Ok(GameMappingStore {
        package_name: safe_pkg.to_string(),
        active_profile_id,
        profiles,
    })
}

fn update_profile_nodes_in_store(
    current: &mut GameMappingStore,
    profile_id: Option<&str>,
    nodes: Vec<MappingNodeConfig>,
    base_width_px: i32,
    base_height_px: i32,
    activate_profile: bool,
) -> Result<(), String> {
    if nodes.len() > MAX_NODES_PER_PROFILE {
        return Err("too many mapping nodes".to_string());
    }
    let target_id = profile_id
        .map(str::trim)
        .filter(|id| !id.is_empty())
        .unwrap_or(&current.active_profile_id);
    let profile = current
        .profiles
        .iter_mut()
        .find(|p| p.id == target_id)
        .ok_or_else(|| "mapping profile no longer exists".to_string())?;
    profile.nodes = nodes;
    profile.base_width_px = base_width_px.clamp(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX);
    profile.base_height_px = base_height_px.clamp(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX);
    if activate_profile {
        current.active_profile_id.clone_from(&profile.id);
    }
    Ok(())
}

pub struct JsonProfileManager {
    dir: PathBuf,
    lock: Mutex<()>,
}

impl JsonProfileManager {
    pub fn new(dir: PathBuf) -> Self {
        Self {
            dir,
            lock: Mutex::new(()),
        }
    }

    pub fn profile_file_in_dir(
        dir: &Path,
        package_name: &str,
        create_dir: bool,
    ) -> Result<PathBuf, String> {
        if create_dir {
            fs::create_dir_all(dir).map_err(|e| format!("create mappings dir failed: {e}"))?;
        }
        let stem = sanitize_package_filename(package_name);
        let filename = format!("{}.json", stem);
        if filename.contains('/') || filename.contains('\\') || filename.contains("..") {
            return Err("invalid mapping filename".to_string());
        }
        let candidate = dir.join(&filename);
        if dir.exists() {
            let canon_dir =
                fs::canonicalize(dir).map_err(|e| format!("canonicalize mappings dir: {e}"))?;
            let parent = candidate
                .parent()
                .ok_or_else(|| "missing candidate parent".to_string())?;
            let canon_parent =
                fs::canonicalize(parent).map_err(|e| format!("canonicalize parent: {e}"))?;
            if canon_parent != canon_dir {
                return Err("SecurityException: path traversal detected".to_string());
            }
        }
        Ok(candidate)
    }

    pub fn has_saved_store(&self, package_name: &str) -> bool {
        if package_name.trim().is_empty() {
            return false;
        }
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        match Self::profile_file_in_dir(&self.dir, package_name, false) {
            Ok(path) => path.is_file(),
            Err(_) => false,
        }
    }

    pub fn load_store(&self, package_name: &str) -> GameMappingStore {
        let trimmed = package_name.trim();
        if trimmed.is_empty() {
            return GameMappingStore::default_for("global");
        }
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        self.load_store_locked(trimmed)
            .unwrap_or_else(|_| GameMappingStore::default_for(trimmed))
    }

    fn load_store_locked(&self, pkg: &str) -> Result<GameMappingStore, String> {
        if pkg.is_empty() {
            return Err("blank package name".to_string());
        }
        let file_path = Self::profile_file_in_dir(&self.dir, pkg, false)?;
        let file = match File::open(&file_path) {
            Ok(file) => file,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                return Ok(GameMappingStore::default_for(pkg));
            }
            Err(e) => return Err(format!("open mapping store: {e}")),
        };
        let mut buf = Vec::new();
        file.take((MAX_STORE_BYTES + 1) as u64)
            .read_to_end(&mut buf)
            .map_err(|e| format!("read mapping store: {e}"))?;
        if buf.len() <= MAX_STORE_BYTES {
            if let Ok(raw) = std::str::from_utf8(&buf) {
                if let Ok(store) = deserialize_store(raw, pkg) {
                    return Ok(store);
                }
            }
        }
        // Never overwrite the original if making a recovery copy failed.
        Self::backup_corrupt_file(&file_path)?;
        Ok(GameMappingStore::default_for(pkg))
    }

    fn backup_corrupt_file(path: &Path) -> Result<(), String> {
        let Some(fname) = path.file_name().and_then(|n| n.to_str()) else {
            return Err("invalid mapping filename".to_string());
        };
        let ts = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis())
            .unwrap_or(0);
        let mut target = path.with_file_name(format!("{}.corrupt.{}", fname, ts));
        if target.exists() {
            for i in 1..=100 {
                let candidate = path.with_file_name(format!("{}.corrupt.{}_{}", fname, ts, i));
                if !candidate.exists() {
                    target = candidate;
                    break;
                }
            }
        }
        if target.exists() {
            return Err("mapping backup filename unavailable".to_string());
        }
        fs::rename(path, &target).map_err(|e| format!("back up mapping store: {e}"))
    }

    pub fn save_store(&self, store: &GameMappingStore) -> bool {
        let trimmed = store.package_name.trim();
        if trimmed.is_empty() {
            return false;
        }
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        self.save_store_locked(store).is_ok()
    }

    fn save_store_locked(&self, store: &GameMappingStore) -> Result<(), String> {
        let pkg = store.package_name.trim();
        if pkg.is_empty() {
            return Err("blank package name".to_string());
        }
        let target = Self::profile_file_in_dir(&self.dir, pkg, true)?;
        let payload = serialize_store(store)?;
        if payload.len() > MAX_STORE_BYTES {
            return Err("serialized store exceeds 2 MiB".to_string());
        }
        let fname = target
            .file_name()
            .and_then(|n| n.to_str())
            .ok_or_else(|| "missing target filename".to_string())?;
        let tmp_path = target.with_file_name(format!("{}.tmp", fname));
        let write_res = (|| -> Result<(), String> {
            let mut file = File::create(&tmp_path).map_err(|e| e.to_string())?;
            file.write_all(payload.as_bytes()).map_err(|e| e.to_string())?;
            file.flush().map_err(|e| e.to_string())?;
            file.sync_all().map_err(|e| e.to_string())?;
            Ok(())
        })();
        if let Err(e) = write_res {
            let _ = fs::remove_file(&tmp_path);
            return Err(e);
        }
        if let Err(e) = fs::rename(&tmp_path, &target) {
            let _ = fs::remove_file(&tmp_path);
            return Err(format!("rename tmp mapping store: {e}"));
        }
        Ok(())
    }

    fn update_store(
        &self,
        package_name: &str,
        update: impl FnOnce(&mut GameMappingStore) -> Result<(), String>,
    ) -> Result<GameMappingStore, String> {
        let _g = self.lock.lock().unwrap_or_else(|e| e.into_inner());
        let mut store = self.load_store_locked(package_name.trim())?;
        update(&mut store)?;
        self.save_store_locked(&store)?;
        Ok(store)
    }

    pub fn save_nodes_to_profile(
        &self,
        package_name: &str,
        profile_id: Option<&str>,
        nodes: Vec<MappingNodeConfig>,
        base_width_px: i32,
        base_height_px: i32,
        activate_profile: bool,
    ) -> Result<GameMappingStore, String> {
        self.update_store(package_name, |store| {
            update_profile_nodes_in_store(
                store, profile_id, nodes, base_width_px, base_height_px, activate_profile,
            )
        })
    }

    pub fn save_nodes_to_active_profile(
        &self,
        package_name: &str,
        nodes: Vec<MappingNodeConfig>,
        base_width_px: i32,
        base_height_px: i32,
    ) -> Result<GameMappingStore, String> {
        self.save_nodes_to_profile(package_name, None, nodes, base_width_px, base_height_px, true)
    }

    pub fn create_profile(
        &self,
        package_name: &str,
        name: &str,
        base_width_px: i32,
        base_height_px: i32,
    ) -> Result<GameMappingStore, String> {
        self.update_store(package_name, |store| {
            if store.profiles.len() >= MAX_PROFILES_PER_GAME {
                return Err("mapping profile limit reached".to_string());
            }
            let name = if name.trim().is_empty() {
                format!("Profile {}", store.profiles.len() + 1)
            } else {
                take_chars(name.trim(), MAX_NAME_LENGTH)
            };
            let mut used = store.profiles.iter().map(|p| p.id.clone()).collect();
            let pid = unique_id(Some(&uuid8()), "p_new", &mut used);
            store.profiles.push(NamedMappingProfile {
                id: pid.clone(),
                name,
                base_width_px: base_width_px.clamp(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
                base_height_px: base_height_px.clamp(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
                nodes: Vec::new(),
            });
            store.active_profile_id = pid;
            Ok(())
        })
    }

    pub fn rename_profile(
        &self,
        package_name: &str,
        profile_id: &str,
        new_name: &str,
    ) -> Result<GameMappingStore, String> {
        self.update_store(package_name, |store| {
            let name = take_chars(new_name.trim(), MAX_NAME_LENGTH);
            if name.is_empty() {
                return Err("blank mapping profile name".to_string());
            }
            let profile = store.profiles.iter_mut().find(|p| p.id == profile_id)
                .ok_or_else(|| "mapping profile no longer exists".to_string())?;
            profile.name = name;
            Ok(())
        })
    }

    pub fn select_active_profile(
        &self,
        package_name: &str,
        profile_id: &str,
    ) -> Result<GameMappingStore, String> {
        self.update_store(package_name, |store| {
            if !store.profiles.iter().any(|p| p.id == profile_id) {
                return Err("mapping profile no longer exists".to_string());
            }
            store.active_profile_id = profile_id.to_string();
            Ok(())
        })
    }

    pub fn delete_profile(
        &self,
        package_name: &str,
        profile_id: &str,
    ) -> Result<GameMappingStore, String> {
        self.update_store(package_name, |store| {
            if store.profiles.len() <= 1 {
                return Err("cannot delete last mapping profile".to_string());
            }
            let idx = store.profiles.iter().position(|p| p.id == profile_id)
                .ok_or_else(|| "mapping profile no longer exists".to_string())?;
            store.profiles.remove(idx);
            if store.active_profile_id == profile_id {
                store.active_profile_id.clone_from(&store.profiles[0].id);
            }
            Ok(())
        })
    }
}

// --- Pure editor, overlay & uinput coordinate helpers ---

pub fn sanitize_loop_count(raw: Option<&str>) -> i32 {
    let Some(trimmed) = raw.map(str::trim).filter(|s| !s.is_empty()) else {
        return -1;
    };
    let Ok(parsed) = trimmed.parse::<i32>() else {
        return -1;
    };
    if parsed < -2 {
        -2
    } else if parsed == 0 {
        1
    } else if parsed > MAX_LOOP_COUNT {
        MAX_LOOP_COUNT
    } else {
        parsed
    }
}

pub fn clamp_coord_px(value: i32, bound_px: i32) -> i32 {
    let max_coord = (bound_px - 1).max(0);
    value.clamp(0, max_coord)
}

pub fn offset_coord_px(base: i32, delta: i32, bound_px: i32) -> i32 {
    let max_coord = (bound_px - 1).max(0) as i64;
    (base as i64 + delta as i64).clamp(0, max_coord) as i32
}

pub fn safe_norm_to_px(norm: f32, bound: i32, fallback_norm: f32) -> i32 {
    let safe_bound = bound.max(0);
    let safe_norm = if norm.is_finite() {
        norm.clamp(0.0, 1.0)
    } else if fallback_norm.is_finite() {
        fallback_norm.clamp(0.0, 1.0)
    } else {
        0.5
    };
    ((safe_norm * safe_bound as f32).round() as i32).clamp(0, safe_bound)
}

pub fn safe_norm_to_coord_px(norm: f32, bound: i32, fallback_norm: f32) -> i32 {
    let safe_bound = bound.max(0);
    let max_coord = (safe_bound - 1).max(0);
    let safe_norm = if norm.is_finite() {
        norm.clamp(0.0, 1.0)
    } else if fallback_norm.is_finite() {
        fallback_norm.clamp(0.0, 1.0)
    } else {
        0.5
    };
    ((safe_norm * safe_bound as f32).round() as i32).clamp(0, max_coord)
}

pub fn screen_norm_to_profile_coord_px(
    norm_x: f32,
    norm_y: f32,
    profile_w: i32,
    profile_h: i32,
) -> (i32, i32) {
    (
        safe_norm_to_coord_px(norm_x, profile_w, 0.5),
        safe_norm_to_coord_px(norm_y, profile_h, 0.5),
    )
}

pub fn compute_next_node_counter(labels: &[&str]) -> i32 {
    let mut max_num = 0i32;
    for raw in labels {
        let trimmed = raw.trim();
        if let Some(rest) = trimmed.strip_prefix('K') {
            if !rest.is_empty() && rest.chars().all(|c| c.is_ascii_digit()) {
                if let Ok(n) = rest.parse::<i32>() {
                    if n > max_num {
                        max_num = n;
                    }
                }
            }
        }
    }
    (labels.len() as i32).max(max_num).saturating_add(1).max(1)
}

pub fn preview_target_suffix(mode: ActionMode, target_index: usize) -> String {
    match mode {
        ActionMode::Swipe => {
            if target_index == 0 {
                "S".to_string()
            } else {
                "E".to_string()
            }
        }
        ActionMode::Order => (target_index + 1).to_string(),
        _ => "T".to_string(),
    }
}

pub fn screen_to_raw_panel_coords(
    screen_x: f32,
    screen_y: f32,
    screen_w: i32,
    screen_h: i32,
    display_rotation: i32,
    panel_w: i32,
    panel_h: i32,
) -> (i32, i32) {
    let safe_x = if screen_x.is_finite() { screen_x } else { 0.0 };
    let safe_y = if screen_y.is_finite() { screen_y } else { 0.0 };
    let safe_sw = screen_w.max(1) as f32;
    let safe_sh = screen_h.max(1) as f32;
    let safe_pw = panel_w.max(1);
    let safe_ph = panel_h.max(1);

    let nx = (safe_x / safe_sw).clamp(0.0, 1.0);
    let ny = (safe_y / safe_sh).clamp(0.0, 1.0);

    let (px, py) = match display_rotation {
        1 => (1.0 - ny, nx),       // ROTATION_90
        2 => (1.0 - nx, 1.0 - ny), // ROTATION_180
        3 => (ny, 1.0 - nx),       // ROTATION_270
        _ => (nx, ny),             // ROTATION_0
    };

    let raw_x = (px * (safe_pw - 1) as f32).round() as i32;
    let raw_y = (py * (safe_ph - 1) as f32).round() as i32;
    (raw_x.clamp(0, safe_pw - 1), raw_y.clamp(0, safe_ph - 1))
}

pub fn parse_ready_dimensions_or_none(ready_line: &str) -> Option<(i32, i32)> {
    let parts: Vec<&str> = ready_line.split_whitespace().collect();
    if parts.len() != 3 || parts[0] != "READY" {
        return None;
    }
    let max_x = parts[1].parse::<i32>().ok()?;
    let max_y = parts[2].parse::<i32>().ok()?;
    if !(99..=1_000_000).contains(&max_x) || !(99..=1_000_000).contains(&max_y) {
        return None;
    }
    Some((max_x + 1, max_y + 1))
}

pub fn is_in_failure_cooldown(
    now_ns: i64,
    last_failure_ns: i64,
    has_failure: bool,
    cooldown_ms: i64,
) -> bool {
    if !has_failure || cooldown_ms <= 0 {
        return false;
    }
    let elapsed_ns = now_ns.wrapping_sub(last_failure_ns);
    let cooldown_ns = cooldown_ms.saturating_mul(1_000_000);
    elapsed_ns >= 0 && elapsed_ns < cooldown_ns
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "agate_map_test_{}_{}_{}",
            tag,
            std::process::id(),
            UUID_SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        let _ = fs::remove_dir_all(&dir);
        dir
    }

    #[test]
    fn sha256_matches_nist_abc_vector() {
        let digest = sha256(b"abc");
        let hex: String = digest.iter().map(|b| format!("{:02x}", b)).collect();
        assert_eq!(
            hex,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }

    #[test]
    fn round_trips_migrates_v1_handles_nulls_hijack_clamps_and_dedups() {
        let store = GameMappingStore {
            package_name: "com.game.test".to_string(),
            active_profile_id: "p1".to_string(),
            profiles: vec![
                NamedMappingProfile {
                    id: "p1".to_string(),
                    name: "Ranked".to_string(),
                    base_width_px: 2400,
                    base_height_px: 1080,
                    nodes: vec![MappingNodeConfig {
                        id: "n1".to_string(),
                        label: "M1".to_string(),
                        mode: ActionMode::MultiTouchMacro,
                        trigger_x: 0.3,
                        trigger_y: 0.4,
                        trigger_size_dp: 56.0,
                        trigger_opacity: 0.7,
                        targets: vec![TargetPoint {
                            id: "t1".to_string(),
                            x: 0.6,
                            y: 0.5,
                        }],
                        rapid_fire_interval_ms: 90,
                        swipe_duration_ms: 200,
                        macro_script: "click 100 200\n".to_string(),
                    }],
                },
                NamedMappingProfile {
                    id: "p2".to_string(),
                    name: "Practice".to_string(),
                    base_width_px: 2400,
                    base_height_px: 1080,
                    nodes: vec![],
                },
            ],
        };
        let raw = serialize_store(&store).unwrap();
        let restored = deserialize_store(&raw, "com.game.test").unwrap();
        assert_eq!(restored.profiles.len(), 2);
        assert_eq!(restored.active_profile_id, "p1");
        assert_eq!(restored.profiles[0].nodes[0].mode, ActionMode::MultiTouchMacro);

        // Hijack prevention
        let hijacked = deserialize_store(
            r#"{"packageName":"com.victim.other","profiles":[]}"#,
            "com.actual.game",
        )
        .unwrap();
        assert_eq!(hijacked.package_name, "com.actual.game");

        // Legacy v1 migration
        let v1 = deserialize_store(
            r#"{"baseWidthPx":1920,"baseHeightPx":1080,"nodes":[{"id":"l1","label":"L1","mode":"TOUCH_REMAP"}]}"#,
            "com.v1.game",
        )
        .unwrap();
        assert_eq!(v1.profiles.len(), 1);
        assert_eq!(v1.profiles[0].base_width_px, 1920);
        assert_eq!(v1.profiles[0].nodes[0].label, "L1");

        // Explicit JSON null handling
        let nulls = deserialize_store(
            r#"{"packageName":null,"activeProfileId":null,"profiles":[{"id":null,"name":null,"baseWidthPx":null,"baseHeightPx":null,"nodes":[{"id":null,"label":null,"mode":null,"macroScript":null,"targets":[{"id":null,"x":null,"y":null}]}]}]}"#,
            "com.null.game",
        )
        .unwrap();
        assert_eq!(nulls.package_name, "com.null.game");
        assert_ne!(nulls.profiles[0].id, "null");
        assert_eq!(nulls.profiles[0].name, "Profile 1");
        assert_eq!(nulls.profiles[0].nodes[0].id, "n0");
        assert_eq!(nulls.profiles[0].nodes[0].label, "K1");
        assert_eq!(nulls.profiles[0].nodes[0].mode, ActionMode::TouchRemap);
        assert_eq!(nulls.profiles[0].nodes[0].macro_script, DEFAULT_MACRO_SCRIPT);
        assert_eq!(nulls.profiles[0].nodes[0].targets[0].id, "t0");

        // Malformed JSON rejected, out-of-range clamped, unknown mode falls back
        assert!(deserialize_store("{broken json", "com.x").is_err());
        let oob = deserialize_store(
            r#"{"profiles":[{"id":"p","name":"P","baseWidthPx":999999,"baseHeightPx":10,"nodes":[{"mode":"FUTURE_UNKNOWN_MODE","triggerX":-2,"triggerY":5,"triggerSizeDp":5,"triggerOpacity":0.01,"rapidFireIntervalMs":1,"swipeDurationMs":999999}]}]}"#,
            "com.oob",
        )
        .unwrap();
        assert_eq!(oob.profiles[0].base_width_px, MAX_BASE_DIM_PX);
        assert_eq!(oob.profiles[0].base_height_px, MIN_BASE_DIM_PX);
        let n = &oob.profiles[0].nodes[0];
        assert_eq!(n.mode, ActionMode::TouchRemap);
        assert_eq!(n.trigger_x, 0.0);
        assert_eq!(n.trigger_y, 1.0);
        assert_eq!(n.trigger_size_dp, MIN_TRIGGER_SIZE_DP);
        assert_eq!(n.trigger_opacity, MIN_TRIGGER_OPACITY);
        assert_eq!(n.rapid_fire_interval_ms, MIN_RAPID_FIRE_INTERVAL_MS);
        assert_eq!(n.swipe_duration_ms, MAX_SWIPE_DURATION_MS);

        // Non-finite floats in object & string form
        let nf = deserialize_store(
            r#"{"profiles":[{"id":"p","name":"P","nodes":[{"triggerX":"NaN","triggerY":"Infinity","triggerSizeDp":"-Infinity","triggerOpacity":"NaN","targets":[{"x":"NaN","y":"Infinity"}]}]}]}"#,
            "com.nf",
        )
        .unwrap();
        let nfn = &nf.profiles[0].nodes[0];
        assert!((nfn.trigger_x - 0.2).abs() < 1e-4);
        assert!((nfn.trigger_y - 0.35).abs() < 1e-4);
        assert!((nfn.trigger_size_dp - 52.0).abs() < 1e-4);
        assert!((nfn.trigger_opacity - 0.58).abs() < 1e-4);
        assert!((nfn.targets[0].x - 0.5).abs() < 1e-4);
        assert!((nfn.targets[0].y - 0.5).abs() < 1e-4);
    }

    #[test]
    fn trigger_size_dp_clamps_to_expanded_28_to_180_range() {
        assert_eq!(MIN_TRIGGER_SIZE_DP, 28.0);
        assert_eq!(MAX_TRIGGER_SIZE_DP, 180.0);
        assert_eq!(DEFAULT_TRIGGER_SIZE_DP, 52.0);

        let raw = r#"{
            "profiles": [{
                "id": "p1",
                "name": "Sizes",
                "nodes": [
                    {"id": "n_low", "triggerSizeDp": 12.0},
                    {"id": "n_min", "triggerSizeDp": 28.0},
                    {"id": "n_mid", "triggerSizeDp": 124.5},
                    {"id": "n_max", "triggerSizeDp": 180.0},
                    {"id": "n_high", "triggerSizeDp": 260.0}
                ]
            }]
        }"#;
        let parsed = deserialize_store(raw, "com.sizes").unwrap();
        let nodes = &parsed.profiles[0].nodes;
        assert!((nodes[0].trigger_size_dp - 28.0).abs() < 1e-4);
        assert!((nodes[1].trigger_size_dp - 28.0).abs() < 1e-4);
        assert!((nodes[2].trigger_size_dp - 124.5).abs() < 1e-4);
        assert!((nodes[3].trigger_size_dp - 180.0).abs() < 1e-4);
        assert!((nodes[4].trigger_size_dp - 180.0).abs() < 1e-4);

        // Round-trip serialization preserves 28..=180 and clamps out-of-range struct values
        let mut store = parsed;
        store.profiles[0].nodes[0].trigger_size_dp = 10.0;
        store.profiles[0].nodes[4].trigger_size_dp = 300.0;
        let serialized = serialize_store(&store).unwrap();
        let round_tripped = deserialize_store(&serialized, "com.sizes").unwrap();
        assert!((round_tripped.profiles[0].nodes[0].trigger_size_dp - 28.0).abs() < 1e-4);
        assert!((round_tripped.profiles[0].nodes[2].trigger_size_dp - 124.5).abs() < 1e-4);
        assert!((round_tripped.profiles[0].nodes[4].trigger_size_dp - 180.0).abs() < 1e-4);
    }

    #[test]
    fn file_io_mutators_corrupt_backup_traversal_and_long_package_names() {
        let dir = temp_dir("io");
        let mgr = JsonProfileManager::new(dir.clone());
        assert!(!mgr.has_saved_store("com.game.a"));
        assert!(!dir.exists());

        // Blank package no-op
        assert!(!mgr.save_store(&GameMappingStore {
            package_name: "   ".to_string(),
            active_profile_id: "p1".to_string(),
            profiles: vec![],
        }));
        assert!(!dir.join("global.json").exists());

        let created = mgr.create_profile("com.game.a", "Arena", 1080, 2400).unwrap();
        assert_eq!(created.profiles.len(), 2);
        let pid2 = created.active_profile_id.clone();
        let renamed = mgr.rename_profile("com.game.a", &pid2, "  Pro  ").unwrap();
        assert_eq!(renamed.active_profile().name, "Pro");
        let deleted = mgr.delete_profile("com.game.a", &pid2).unwrap();
        assert_eq!(deleted.profiles.len(), 1);
        // Refuse deleting last profile
        let last_id = deleted.profiles[0].id.clone();
        assert!(mgr.delete_profile("com.game.a", &last_id).is_err());
        assert_eq!(mgr.load_store("com.game.a").profiles.len(), 1);

        // Corrupt JSON backup
        let file = JsonProfileManager::profile_file_in_dir(&dir, "com.corrupt", true).unwrap();
        fs::write(&file, "{not valid").unwrap();
        let recovered = mgr.load_store("com.corrupt");
        assert_eq!(recovered.profiles.len(), 1);
        assert!(!file.exists());
        assert!(fs::read_dir(&dir)
            .unwrap()
            .flatten()
            .any(|e| e.file_name().to_string_lossy().contains(".corrupt.")));

        // Path traversal neutralized
        let trav = JsonProfileManager::profile_file_in_dir(&dir, "../../etc/passwd", false).unwrap();
        assert!(!trav.file_name().unwrap().to_string_lossy().contains(".."));

        // Long names sharing prefix produce distinct stems <= 180
        let prefix = "a".repeat(230);
        let s1 = sanitize_package_filename(&format!("{}_one", prefix));
        let s2 = sanitize_package_filename(&format!("{}_two", prefix));
        assert!(s1.len() <= MAX_FILENAME_STEM_LENGTH);
        assert!(s2.len() <= MAX_FILENAME_STEM_LENGTH);
        assert_ne!(s1, s2);

        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn failed_mapping_mutations_leave_existing_file_intact() {
        let dir = temp_dir("failed_save");
        let mgr = JsonProfileManager::new(dir.clone());
        let pkg = "com.game.a";
        let saved = mgr.create_profile(pkg, "Arena", 1080, 2400).unwrap();
        let pid = &saved.active_profile_id;
        // Block the temporary file path even when the tests run as administrator.
        fs::create_dir(dir.join("com.game.a.json.tmp")).unwrap();
        assert!(mgr.create_profile(pkg, "New", 1080, 2400).is_err());
        assert!(mgr.rename_profile(pkg, pid, "Changed").is_err());
        assert!(mgr.delete_profile(pkg, pid).is_err());
        assert!(mgr.select_active_profile(pkg, &saved.profiles[0].id).is_err());
        assert!(mgr.save_nodes_to_active_profile(pkg, vec![], 1000, 1000).is_err());
        assert_eq!(mgr.load_store(pkg), saved);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn initial_profile_id_is_stable_and_invalid_edits_do_not_overwrite_nodes() {
        let dir = temp_dir("invalid_edit");
        let mgr = JsonProfileManager::new(dir.clone());
        let pkg = "com.game.b";
        let pid = mgr.load_store(pkg).active_profile_id;
        let mut nodes: Vec<_> = (0..MAX_NODES_PER_PROFILE)
            .map(|_| MappingNodeConfig::default())
            .collect();
        let saved = mgr.save_nodes_to_profile(pkg, Some(&pid), nodes.clone(), 2400, 1080, false).unwrap();
        assert_eq!(saved.active_profile().nodes.len(), MAX_NODES_PER_PROFILE);
        assert!(mgr.save_nodes_to_profile(pkg, Some("missing"), vec![], 1000, 1000, false).is_err());
        nodes.push(MappingNodeConfig::default());
        assert!(mgr.save_nodes_to_active_profile(pkg, nodes, 2400, 1080).is_err());
        assert_eq!(mgr.load_store(pkg), saved);
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn coordinate_and_overlay_helpers_match_contract() {
        assert_eq!(screen_to_raw_panel_coords(540.0, 1200.0, 1080, 2400, 0, 10800, 24000), (5400, 12000));
        assert_eq!(screen_to_raw_panel_coords(0.0, 0.0, 2400, 1080, 1, 10800, 24000), (10799, 0));
        assert_eq!(screen_to_raw_panel_coords(0.0, 0.0, 2400, 1080, 3, 10800, 24000), (0, 23999));
        assert_eq!(screen_to_raw_panel_coords(0.0, 0.0, 1080, 2400, 2, 10800, 24000), (10799, 23999));
        assert_eq!(screen_to_raw_panel_coords(400.0, 700.0, 2000, 1000, 1, 10001, 20001), (3000, 4000));
        assert_eq!(screen_to_raw_panel_coords(200.0, 1400.0, 1000, 2000, 2, 10001, 20001), (8000, 6000));
        assert_eq!(screen_to_raw_panel_coords(400.0, 700.0, 2000, 1000, 3, 10001, 20001), (7000, 16000));
        assert_eq!(screen_to_raw_panel_coords(f32::NAN, f32::INFINITY, 1080, 2400, 0, 10800, 24000), (0, 0));

        assert_eq!(parse_ready_dimensions_or_none("READY 10799 23999"), Some((10800, 24000)));
        assert_eq!(parse_ready_dimensions_or_none("READY 99 99"), Some((100, 100)));
        assert_eq!(parse_ready_dimensions_or_none("READY 98 99"), None);
        assert_eq!(parse_ready_dimensions_or_none("READY 1000001 1000000"), None);
        assert_eq!(parse_ready_dimensions_or_none("READY"), None);

        assert_eq!(sanitize_loop_count(None), -1);
        assert_eq!(sanitize_loop_count(Some("0")), 1);
        assert_eq!(sanitize_loop_count(Some("-99")), -2);
        assert_eq!(sanitize_loop_count(Some("99999")), MAX_LOOP_COUNT);
        assert_eq!(offset_coord_px(i32::MAX, 200, 2400), 2399);
        assert_eq!(safe_norm_to_px(f32::NAN, 2400, 0.22), 528);
        assert_eq!(safe_norm_to_coord_px(1.0, 2400, 0.5), 2399);
        assert_eq!(compute_next_node_counter(&["K", "K-1", " K12 "]), 13);
        assert_eq!(preview_target_suffix(ActionMode::Swipe, 0), "S");
        assert_eq!(preview_target_suffix(ActionMode::Swipe, 1), "E");
        assert_eq!(preview_target_suffix(ActionMode::Order, 2), "3");
        assert_eq!(preview_target_suffix(ActionMode::TouchRemap, 0), "T");

        let fail_ns = 10_000_000_000i64;
        assert!(!is_in_failure_cooldown(fail_ns, fail_ns, false, 3000));
        assert!(is_in_failure_cooldown(fail_ns + 2_999_000_000, fail_ns, true, 3000));
        assert!(!is_in_failure_cooldown(fail_ns + 3_000_000_000, fail_ns, true, 3000));
        assert!(!is_in_failure_cooldown(fail_ns - 1, fail_ns, true, 3000));
    }
}
