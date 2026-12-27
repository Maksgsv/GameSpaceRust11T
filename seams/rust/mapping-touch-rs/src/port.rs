//! The Rust port of `src/main/kotlin/com/agate/gamebooster/seams/mapping/`.

#![forbid(unsafe_code)]

use std::collections::HashSet;

const MIN_BASE_DIM_PX: i32 = 100;
const MAX_BASE_DIM_PX: i32 = 16_384;
const MAX_ID_LENGTH: usize = 64;
const MAX_FILENAME_STEM_LENGTH: usize = 180;

const SHA256_K: [u32; 64] = [
    0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
    0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
    0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
    0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
    0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
    0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
    0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
    0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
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

fn jvm_parse_i32(s: &str) -> Option<i32> {
    let mut chars = s.chars();
    let first = chars.next()?;
    let (neg, first_digit_char) = match first {
        '-' => (true, chars.next()?),
        '+' => (false, chars.next()?),
        c => (false, c),
    };
    let limit: i64 = if neg {
        i64::from(i32::MIN)
    } else {
        -i64::from(i32::MAX)
    };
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
    let val = if neg { result } else { -result };
    i32::try_from(val).ok()
}

fn kotlin_is_blank(s: &str) -> bool {
    s.chars().all(is_kotlin_ws)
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

fn utf16_take(s: &str, max_units: usize) -> String {
    let units: Vec<u16> = s.encode_utf16().take(max_units).collect();
    String::from_utf16_lossy(&units)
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

fn jvm_float_round_to_int(x: f32) -> i32 {
    // Widening f32 -> f64 avoids f32 addition precision loss on 0x1.fffffep-2f;
    // halves round toward +infinity matching Java Math.round / Kotlin Float.roundToInt.
    (f64::from(x) + 0.5_f64).floor() as i32
}

fn sha256_first6_hex(input: &[u8]) -> String {
    let bit_len = (input.len() as u64).wrapping_mul(8);
    let pad_len = (56 + 64 - ((input.len() + 1) % 64)) % 64;
    let mut buf = Vec::with_capacity(input.len() + 1 + pad_len + 8);
    buf.extend_from_slice(input);
    buf.push(0x80);
    buf.resize(buf.len() + pad_len, 0);
    buf.extend_from_slice(&bit_len.to_be_bytes());

    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab,
        0x5be0cd19,
    ];

    for chunk in buf.as_chunks::<64>().0 {
        let mut w = [0u32; 64];
        for (i, slot) in w.iter_mut().take(16).enumerate() {
            let j = i * 4;
            *slot = u32::from_be_bytes([chunk[j], chunk[j + 1], chunk[j + 2], chunk[j + 3]]);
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
                .wrapping_add(SHA256_K[i])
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

    let b0 = h[0].to_be_bytes();
    let b1 = h[1].to_be_bytes();
    format!(
        "{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
        b0[0], b0[1], b0[2], b0[3], b1[0], b1[1]
    )
}

/// Port of `sanitizePackageFilename` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:93`).
pub fn sanitize_package_filename(package_name: String) -> Result<String, String> {
    // Java Regex("[^A-Za-z0-9._-]") matches Unicode code points (each non-ASCII char -> single '_').
    let mut safe_pkg = String::with_capacity(package_name.len());
    for ch in package_name.chars() {
        if ch.is_ascii_alphanumeric() || matches!(ch, '.' | '_' | '-') {
            safe_pkg.push(ch);
        } else {
            safe_pkg.push('_');
        }
    }
    while safe_pkg.contains("..") {
        safe_pkg = safe_pkg.replace("..", "_");
    }
    safe_pkg = safe_pkg.trim_start_matches('.').to_string();
    if safe_pkg.is_empty() {
        return Ok("global".to_string());
    }
    if safe_pkg.len() > MAX_FILENAME_STEM_LENGTH {
        let hash = sha256_first6_hex(package_name.as_bytes());
        let prefix_len = MAX_FILENAME_STEM_LENGTH
            .saturating_sub(hash.len() + 1)
            .max(1);
        safe_pkg = format!("{}_{hash}", &safe_pkg[..prefix_len]);
    }
    Ok(safe_pkg)
}

/// Port of `clampBaseDim` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:106`).
pub fn clamp_base_dim(px: i64) -> Result<i64, String> {
    Ok(i64::from(
        (px as i32).clamp(MIN_BASE_DIM_PX, MAX_BASE_DIM_PX),
    ))
}

/// Port of `uniqueProfileId` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:108`).
pub fn unique_profile_id(
    candidate: String,
    seen_ids: Vec<String>,
    fallback: String,
) -> Result<String, String> {
    let mut seen: HashSet<String> = seen_ids.into_iter().collect();
    let taken_cand = utf16_take(kotlin_trim(&candidate), MAX_ID_LENGTH);
    let base = if kotlin_is_blank(&taken_cand) {
        utf16_take(&fallback, MAX_ID_LENGTH)
    } else {
        taken_cand
    };
    if seen.insert(base.clone()) {
        return Ok(base);
    }
    let mut suffix: i32 = 2;
    loop {
        let tag = format!("_{suffix}");
        let prefix_len = MAX_ID_LENGTH.saturating_sub(tag.len()).max(1);
        let next = format!("{}{tag}", utf16_take(&base, prefix_len));
        if seen.insert(next.clone()) {
            return Ok(next);
        }
        suffix = suffix.wrapping_add(1);
    }
}

/// Port of `screenToRawPanelCoords` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:121`).
pub fn screen_to_raw_panel_coords(
    screen_x: f64,
    screen_y: f64,
    screen_w: i64,
    screen_h: i64,
    display_rotation: i64,
    panel_w: i64,
    panel_h: i64,
) -> Result<Vec<i64>, String> {
    let sx = screen_x as f32;
    let sy = screen_y as f32;
    let safe_x = if sx.is_finite() { sx } else { 0.0_f32 };
    let safe_y = if sy.is_finite() { sy } else { 0.0_f32 };
    let safe_panel_w = (panel_w as i32).max(1);
    let safe_panel_h = (panel_h as i32).max(1);
    let nx = kotlin_coerce_in_f32(safe_x / ((screen_w as i32).max(1) as f32), 0.0_f32, 1.0_f32);
    let ny = kotlin_coerce_in_f32(safe_y / ((screen_h as i32).max(1) as f32), 0.0_f32, 1.0_f32);
    let (px, py) = match display_rotation as i32 {
        1 => (1.0_f32 - ny, nx),
        2 => (1.0_f32 - nx, 1.0_f32 - ny),
        3 => (ny, 1.0_f32 - nx),
        _ => (nx, ny),
    };
    let raw_x = jvm_float_round_to_int(px * ((safe_panel_w - 1) as f32)).clamp(0, safe_panel_w - 1);
    let raw_y = jvm_float_round_to_int(py * ((safe_panel_h - 1) as f32)).clamp(0, safe_panel_h - 1);
    Ok(vec![i64::from(raw_x), i64::from(raw_y)])
}

/// Port of `parseReadyDimensions` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:147`).
pub fn parse_ready_dimensions(ready_line: String) -> Result<Vec<i64>, String> {
    let trimmed = kotlin_trim(&ready_line);
    if trimmed.is_empty() {
        return Ok(Vec::new());
    }
    let parts = split_java_ws(trimmed);
    if parts.len() != 3 || parts[0] != "READY" {
        return Ok(Vec::new());
    }
    let Some(max_x) = jvm_parse_i32(parts[1]) else {
        return Ok(Vec::new());
    };
    let Some(max_y) = jvm_parse_i32(parts[2]) else {
        return Ok(Vec::new());
    };
    if !(99..=1_000_000).contains(&max_x) || !(99..=1_000_000).contains(&max_y) {
        return Ok(Vec::new());
    }
    Ok(vec![i64::from(max_x + 1), i64::from(max_y + 1)])
}

/// Port of `isInFailureCooldown` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:158`).
pub fn is_in_failure_cooldown(
    now_ns: i64,
    last_failure_ns: i64,
    has_failure: bool,
    cooldown_ms: i64,
) -> Result<bool, String> {
    if !has_failure || cooldown_ms <= 0 {
        return Ok(false);
    }
    let elapsed_ns = now_ns.wrapping_sub(last_failure_ns);
    let limit_ns = cooldown_ms.saturating_mul(1_000_000);
    Ok(elapsed_ns >= 0 && elapsed_ns < limit_ns)
}

/// Port of `scaleMacroCoords` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:169`).
pub fn scale_macro_coords(
    x: f64,
    y: f64,
    cur_w: i64,
    cur_h: i64,
    base_w: i64,
    base_h: i64,
) -> Result<Vec<f64>, String> {
    let xf = x as f32;
    let yf = y as f32;
    let cw = cur_w as i32;
    let ch = cur_h as i32;
    let bw = base_w as i32;
    let bh = base_h as i32;
    let safe_x = if xf.is_finite() { xf } else { 0.0_f32 };
    let safe_y = if yf.is_finite() { yf } else { 0.0_f32 };
    let scaled_x = if bw > 0 && bw != cw {
        safe_x * ((cw as f32) / (bw as f32))
    } else {
        safe_x
    };
    let scaled_y = if bh > 0 && bh != ch {
        safe_y * ((ch as f32) / (bh as f32))
    } else {
        safe_y
    };
    let max_x = cw.wrapping_sub(1).max(0) as f32;
    let max_y = ch.wrapping_sub(1).max(0) as f32;
    let clamped_x = kotlin_coerce_in_f32(scaled_x, 0.0_f32, max_x);
    let clamped_y = kotlin_coerce_in_f32(scaled_y, 0.0_f32, max_y);
    Ok(vec![f64::from(clamped_x), f64::from(clamped_y)])
}

/// Port of `normToScreenPx` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:186`).
pub fn norm_to_screen_px(norm_x: f64, norm_y: f64, w: i64, h: i64) -> Result<Vec<f64>, String> {
    let nxf = norm_x as f32;
    let nyf = norm_y as f32;
    let safe_x = if nxf.is_finite() { nxf } else { 0.0_f32 };
    let safe_y = if nyf.is_finite() { nyf } else { 0.0_f32 };
    let out_x = kotlin_coerce_in_f32(safe_x, 0.0_f32, 1.0_f32) * ((w as i32).max(1) as f32);
    let out_y = kotlin_coerce_in_f32(safe_y, 0.0_f32, 1.0_f32) * ((h as i32).max(1) as f32);
    Ok(vec![f64::from(out_x), f64::from(out_y)])
}

/// Port of `formatOrientationLabel` (`src/main/kotlin/com/agate/gamebooster/seams/mapping/MappingTouchSeam.kt:194`).
pub fn format_orientation_label(orientation: i64) -> Result<String, String> {
    let label = match (orientation as i32).clamp(0, 3) {
        1 => "Landscape 90 (Mode 8 = 1)",
        2 => "Portrait 180 (Mode 8 = 2)",
        3 => "Landscape 270 (Mode 8 = 3)",
        _ => "Portrait 0 (Mode 8 = 0)",
    };
    Ok(label.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitize_and_sha256_truncation_match_kotlin() {
        assert_eq!(
            sanitize_package_filename("../../../etc/passwd".into()).unwrap(),
            "______etc_passwd"
        );
        assert_eq!(sanitize_package_filename("...".into()).unwrap(), "_.");
        assert_eq!(sanitize_package_filename(".".into()).unwrap(), "global");
        let long_pkg = format!("com.game.{}", "a".repeat(220));
        let sanitized = sanitize_package_filename(long_pkg).unwrap();
        assert_eq!(sanitized.len(), 180);
        assert_eq!(sanitized.as_bytes()[167], b'_');
    }

    #[test]
    fn rotation_ready_and_cooldown_match_original() {
        assert_eq!(
            screen_to_raw_panel_coords(1200.0, 540.0, 2400, 1080, 1, 1080, 2400).unwrap(),
            vec![540, 1200]
        );
        assert_eq!(
            parse_ready_dimensions("READY 1079 2399".into()).unwrap(),
            vec![1080, 2400]
        );
        assert!(is_in_failure_cooldown(1_000_000_000, 500_000_000, true, 1000).unwrap());
        assert!(!is_in_failure_cooldown(1_000_000_000, 500_000_000, false, 1000).unwrap());
        assert_eq!(
            format_orientation_label(99).unwrap(),
            "Landscape 270 (Mode 8 = 3)"
        );
    }
}
