//! The Rust port of `src/main/kotlin/com/agate/gamebooster/seams/macro/`.

#![forbid(unsafe_code)]

const MAX_SCRIPT_LINES: usize = 500;
const MAX_SCRIPT_BYTES: i32 = 32 * 1024;
const MAX_LINE_LENGTH: usize = 512;
const MAX_LOOP_COUNT: i32 = 1000;
const MAX_MULTICLICK_POINTS: usize = 8;
const MAX_EXPANDED_OPS: i64 = 10_000;
const MAX_EXPANDED_DURATION_MS: i64 = 300_000;
const ESTIMATED_TAP_HOLD_MS: i64 = 24;

#[derive(Debug, Clone)]
enum SeamMacroOp {
    Click {
        x: f32,
        y: f32,
    },
    MultiClick {
        points: Vec<(f32, f32)>,
    },
    Slide {
        x1: f32,
        y1: f32,
        x2: f32,
        y2: f32,
        duration_ms: i64,
    },
    Delay {
        duration_ms: i64,
    },
    Loop {
        count: i32,
        body: Vec<SeamMacroOp>,
    },
}

struct SeamParsedProgram {
    press_ops: Vec<SeamMacroOp>,
    release_ops: Vec<SeamMacroOp>,
    errors: Vec<String>,
}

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

fn jvm_parse_i32(s: &str) -> Option<i32> {
    let v = jvm_parse_i64(s)?;
    i32::try_from(v).ok()
}

fn is_java_regex_ws(b: u8) -> bool {
    matches!(b, b' ' | b'\t' | b'\n' | 0x0B | 0x0C | b'\r')
}

/// Splits a string on Java `Regex("\\s+")` (ASCII whitespace runs), preserving trailing empties like Kotlin `CharSequence.split(Regex)`.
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

/// Exact equivalent of Kotlin `CharSequence.lineSequence().take(limit)`.
fn kotlin_lines_bounded(s: &str, limit: usize) -> Vec<&str> {
    let mut out = Vec::new();
    if limit == 0 {
        return out;
    }
    let bytes = s.as_bytes();
    let mut start = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'\r' {
            out.push(&s[start..i]);
            if out.len() >= limit {
                return out;
            }
            if i + 1 < bytes.len() && bytes[i + 1] == b'\n' {
                i += 2;
            } else {
                i += 1;
            }
            start = i;
        } else if bytes[i] == b'\n' {
            out.push(&s[start..i]);
            if out.len() >= limit {
                return out;
            }
            i += 1;
            start = i;
        } else {
            i += 1;
        }
    }
    out.push(&s[start..]);
    out
}

fn parse_hex_float(body: &str) -> Option<f32> {
    let (neg, rest) = if let Some(r) = body.strip_prefix('-') {
        (true, r)
    } else if let Some(r) = body.strip_prefix('+') {
        (false, r)
    } else {
        (false, body)
    };
    let rest = rest
        .strip_prefix("0x")
        .or_else(|| rest.strip_prefix("0X"))?;
    let p_pos = rest.find(['p', 'P'])?;
    let sig = &rest[..p_pos];
    let exp_str = &rest[p_pos + 1..];
    let exp: i32 = exp_str.parse::<i32>().ok()?;
    let (int_hex, frac_hex) = match sig.split_once('.') {
        Some((i, f)) => (i, f),
        None => (sig, ""),
    };
    if int_hex.is_empty() && frac_hex.is_empty() {
        return None;
    }
    let mut val = 0.0_f64;
    for b in int_hex.bytes() {
        let d = (b as char).to_digit(16)?;
        val = val * 16.0 + f64::from(d);
    }
    let mut scale = 1.0_f64 / 16.0;
    for b in frac_hex.bytes() {
        let d = (b as char).to_digit(16)?;
        val += f64::from(d) * scale;
        scale /= 16.0;
    }
    let scaled = val * 2.0_f64.powi(exp);
    let signed = if neg { -scaled } else { scaled };
    let f = signed as f32;
    if f.is_finite() { Some(f) } else { None }
}

fn parse_finite_float(token: Option<&str>) -> Option<f32> {
    let raw = token?;
    let trimmed = raw.trim_matches(|c: char| c <= '\u{0020}');
    if trimmed.is_empty() {
        return None;
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.contains("nan") || lower.contains("inf") {
        return None;
    }
    let body = match trimmed.as_bytes().last().copied() {
        Some(b'f' | b'F' | b'd' | b'D') => &trimmed[..trimmed.len() - 1],
        _ => trimmed,
    };
    if body.is_empty() {
        return None;
    }
    let unsigned = body.trim_start_matches(['+', '-']);
    if unsigned.starts_with("0x") || unsigned.starts_with("0X") {
        return parse_hex_float(body);
    }
    let v = body.parse::<f32>().ok()?;
    if v.is_finite() { Some(v) } else { None }
}

fn finite_or_zero(value: f32) -> f32 {
    if value.is_finite() { value } else { 0.0 }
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

fn saturating_add_pos(a: i64, b: i64) -> i64 {
    let sum = a.wrapping_add(b);
    if ((a ^ sum) & (b ^ sum)) < 0 {
        i64::MAX
    } else {
        sum
    }
}

fn saturating_mul_pos(a: i64, b: i64) -> i64 {
    if a <= 0 || b <= 0 {
        return 0;
    }
    if a > i64::MAX / b {
        i64::MAX
    } else {
        a.wrapping_mul(b)
    }
}

fn estimate_budget(ops: &[SeamMacroOp]) -> (i64, i64) {
    let mut total_ops = 0i64;
    let mut total_duration_ms = 0i64;
    for op in ops {
        match op {
            SeamMacroOp::Click { .. } | SeamMacroOp::MultiClick { .. } => {
                total_ops = saturating_add_pos(total_ops, 1);
                total_duration_ms = saturating_add_pos(total_duration_ms, ESTIMATED_TAP_HOLD_MS);
            }
            SeamMacroOp::Slide { duration_ms, .. } | SeamMacroOp::Delay { duration_ms } => {
                total_ops = saturating_add_pos(total_ops, 1);
                total_duration_ms = saturating_add_pos(total_duration_ms, (*duration_ms).max(0));
            }
            SeamMacroOp::Loop { count, body } => {
                let (body_ops, body_dur) = estimate_budget(body);
                let iterations = if *count > 0 { i64::from(*count) } else { 1 };
                total_ops = saturating_add_pos(total_ops, saturating_mul_pos(body_ops, iterations));
                total_duration_ms =
                    saturating_add_pos(total_duration_ms, saturating_mul_pos(body_dur, iterations));
            }
        }
    }
    (total_ops, total_duration_ms)
}

fn exceeds_utf8_byte_limit_inner(text: &str, max_bytes: i32) -> bool {
    (text.len() as i64) > i64::from(max_bytes)
}

fn parse_internal(script: &str) -> SeamParsedProgram {
    let mut errors: Vec<String> = Vec::new();
    if exceeds_utf8_byte_limit_inner(script, MAX_SCRIPT_BYTES) {
        errors.push(format!(
            "Script exceeds maximum size of {} KB",
            MAX_SCRIPT_BYTES / 1024
        ));
        return SeamParsedProgram {
            press_ops: Vec::new(),
            release_ops: Vec::new(),
            errors,
        };
    }

    let mut press_top: Vec<SeamMacroOp> = Vec::new();
    let mut release_top: Vec<SeamMacroOp> = Vec::new();

    let mut in_release_phase = false;
    let mut active_loop_count: Option<i32> = None;
    let mut loop_buffer: Vec<SeamMacroOp> = Vec::new();

    let bounded = kotlin_lines_bounded(script, MAX_SCRIPT_LINES + 1);
    let lines: &[&str] = if bounded.len() > MAX_SCRIPT_LINES {
        errors.push(format!(
            "Script exceeds maximum of {MAX_SCRIPT_LINES} lines (truncated)"
        ));
        &bounded[..MAX_SCRIPT_LINES]
    } else {
        &bounded[..]
    };

    for (raw_idx, &raw_line) in lines.iter().enumerate() {
        let line_no = raw_idx + 1;
        if raw_line.encode_utf16().count() > MAX_LINE_LENGTH {
            errors.push(format!(
                "Line {line_no}: line exceeds maximum length of {MAX_LINE_LENGTH} characters"
            ));
            continue;
        }
        let before_comment = match raw_line.find('#') {
            Some(pos) => &raw_line[..pos],
            None => raw_line,
        };
        let stripped = kotlin_trim(before_comment);
        if stripped.is_empty() {
            continue;
        }

        let parts = split_java_ws(stripped);
        let cmd = parts[0].to_lowercase();
        let sink: &mut Vec<SeamMacroOp> = if active_loop_count.is_some() {
            &mut loop_buffer
        } else if in_release_phase {
            &mut release_top
        } else {
            &mut press_top
        };

        match cmd.as_str() {
            "click" => {
                let x = parse_finite_float(parts.get(1).copied());
                let y = parse_finite_float(parts.get(2).copied());
                match (parts.len() == 3, x, y) {
                    (true, Some(xv), Some(yv)) => sink.push(SeamMacroOp::Click { x: xv, y: yv }),
                    _ => errors.push(format!("Line {line_no}: click expects 'click x y'")),
                }
            }
            "multiclick" => {
                let coords: Vec<f32> = parts[1..]
                    .iter()
                    .filter_map(|&tok| parse_finite_float(Some(tok)))
                    .collect();
                if parts.len() < 3
                    || coords.len() != parts.len() - 1
                    || !coords.len().is_multiple_of(2)
                {
                    errors.push(format!(
                        "Line {line_no}: multiclick expects pairs 'multiclick x1 y1 x2 y2 ...'"
                    ));
                } else if coords.len() / 2 > MAX_MULTICLICK_POINTS {
                    errors.push(format!(
                        "Line {line_no}: multiclick supports at most {MAX_MULTICLICK_POINTS} coordinate pairs"
                    ));
                } else {
                    let pts = coords
                        .as_chunks::<2>()
                        .0
                        .iter()
                        .map(|&[x, y]| (x, y))
                        .collect();
                    sink.push(SeamMacroOp::MultiClick { points: pts });
                }
            }
            "slide" => {
                let x1 = parse_finite_float(parts.get(1).copied());
                let y1 = parse_finite_float(parts.get(2).copied());
                let x2 = parse_finite_float(parts.get(3).copied());
                let y2 = parse_finite_float(parts.get(4).copied());
                let ms = parts.get(5).and_then(|s| jvm_parse_i64(s));
                match (parts.len() == 6, x1, y1, x2, y2, ms) {
                    (true, Some(x1v), Some(y1v), Some(x2v), Some(y2v), Some(msv)) => {
                        sink.push(SeamMacroOp::Slide {
                            x1: x1v,
                            y1: y1v,
                            x2: x2v,
                            y2: y2v,
                            duration_ms: msv.clamp(20, 5000),
                        });
                    }
                    _ => errors.push(format!(
                        "Line {line_no}: slide expects 'slide x1 y1 x2 y2 ms'"
                    )),
                }
            }
            "delay" => {
                let ms = parts.get(1).and_then(|s| jvm_parse_i64(s));
                match (parts.len() == 2, ms) {
                    (true, Some(msv)) => sink.push(SeamMacroOp::Delay {
                        duration_ms: msv.clamp(10, 15_000),
                    }),
                    _ => errors.push(format!("Line {line_no}: delay expects 'delay ms'")),
                }
            }
            "loop" => {
                let count = parts.get(1).and_then(|s| jvm_parse_i32(s));
                if active_loop_count.is_some() {
                    errors.push(format!("Line {line_no}: nested loops are not supported"));
                } else {
                    match (parts.len() == 2, count) {
                        (true, Some(c)) if c != 0 && (-2..=MAX_LOOP_COUNT).contains(&c) => {
                            if in_release_phase && c < 0 {
                                errors.push(format!(
                                    "Line {line_no}: hold loops ({c}) are not allowed in release phase"
                                ));
                            } else {
                                active_loop_count = Some(c);
                                loop_buffer.clear();
                            }
                        }
                        _ => errors.push(format!(
                            "Line {line_no}: loop count must be 1..{MAX_LOOP_COUNT}, -1 (hold), or -2 (hold-finish)"
                        )),
                    }
                }
            }
            "endloop" => {
                if parts.len() != 1 {
                    errors.push(format!("Line {line_no}: endloop does not accept arguments"));
                } else if let Some(loop_count) = active_loop_count.take() {
                    let body = std::mem::take(&mut loop_buffer);
                    let target = if in_release_phase {
                        &mut release_top
                    } else {
                        &mut press_top
                    };
                    target.push(SeamMacroOp::Loop {
                        count: loop_count,
                        body,
                    });
                } else {
                    errors.push(format!("Line {line_no}: endloop without matching loop"));
                }
            }
            "release" => {
                if parts.len() != 1 {
                    errors.push(format!("Line {line_no}: release does not accept arguments"));
                } else if active_loop_count.is_some() {
                    errors.push(format!(
                        "Line {line_no}: close loop with endloop before release"
                    ));
                } else if in_release_phase {
                    errors.push(format!("Line {line_no}: duplicate release section"));
                } else {
                    in_release_phase = true;
                }
            }
            _ => errors.push(format!("Line {line_no}: unknown command '{}'", parts[0])),
        }
    }

    if active_loop_count.is_some() {
        errors.push(format!(
            "Line {}: unclosed loop (missing endloop)",
            lines.len()
        ));
        loop_buffer.clear();
    }

    let (press_ops_count, press_dur_ms) = estimate_budget(&press_top);
    let (release_ops_count, release_dur_ms) = estimate_budget(&release_top);
    let total_ops = saturating_add_pos(press_ops_count, release_ops_count);
    let total_duration_ms = saturating_add_pos(press_dur_ms, release_dur_ms);
    if total_ops > MAX_EXPANDED_OPS {
        errors.push(format!(
            "Script exceeds maximum expanded operation budget ({MAX_EXPANDED_OPS} ops)"
        ));
    }
    if total_duration_ms > MAX_EXPANDED_DURATION_MS {
        errors.push(format!(
            "Script exceeds maximum estimated duration ({}s)",
            MAX_EXPANDED_DURATION_MS / 1000
        ));
    }

    SeamParsedProgram {
        press_ops: press_top,
        release_ops: release_top,
        errors,
    }
}

fn format_f32(v: f32) -> String {
    let normalized = if v == 0.0_f32 { 0.0_f32 } else { v };
    if !normalized.is_finite() || normalized.abs() >= 8_388_608.0_f32 {
        return format!("{normalized:.4}");
    }
    let neg = normalized.is_sign_negative();
    let scaled = (f64::from(normalized.abs()) * 10_000.0_f64 + 0.5_f64).floor() as u64;
    let int_part = scaled / 10_000;
    let frac_part = scaled % 10_000;
    if neg {
        format!("-{int_part}.{frac_part:04}")
    } else {
        format!("{int_part}.{frac_part:04}")
    }
}

fn encode_ops(prefix: &str, ops: &[SeamMacroOp], out: &mut Vec<String>) {
    for op in ops {
        match op {
            SeamMacroOp::Click { x, y } => {
                out.push(format!(
                    "{prefix}:click:{},{}",
                    format_f32(*x),
                    format_f32(*y)
                ));
            }
            SeamMacroOp::MultiClick { points } => {
                let joined = points
                    .iter()
                    .map(|&(x, y)| format!("{},{}", format_f32(x), format_f32(y)))
                    .collect::<Vec<_>>()
                    .join(";");
                out.push(format!("{prefix}:multiclick:{joined}"));
            }
            SeamMacroOp::Slide {
                x1,
                y1,
                x2,
                y2,
                duration_ms,
            } => {
                out.push(format!(
                    "{prefix}:slide:{},{},{},{},{}",
                    format_f32(*x1),
                    format_f32(*y1),
                    format_f32(*x2),
                    format_f32(*y2),
                    duration_ms
                ));
            }
            SeamMacroOp::Delay { duration_ms } => {
                out.push(format!("{prefix}:delay:{duration_ms}"));
            }
            SeamMacroOp::Loop { count, body } => {
                out.push(format!("{prefix}:loop:{count}"));
                let nested_prefix = format!("{prefix}/L");
                encode_ops(&nested_prefix, body, out);
                out.push(format!("{prefix}:endloop"));
            }
        }
    }
}

/// Port of `exceedsUtf8ByteLimit` (`src/main/kotlin/com/agate/gamebooster/seams/macro/MacroDslSeam.kt:239`).
pub fn exceeds_utf8_byte_limit(text: String, max_bytes: i64) -> Result<bool, String> {
    Ok(exceeds_utf8_byte_limit_inner(&text, max_bytes as i32))
}

/// Port of `validateMacroScript` (`src/main/kotlin/com/agate/gamebooster/seams/macro/MacroDslSeam.kt:261`).
pub fn validate_macro_script(script: String) -> Result<Vec<String>, String> {
    Ok(parse_internal(&script).errors)
}

/// Port of `parseMacroSummary` (`src/main/kotlin/com/agate/gamebooster/seams/macro/MacroDslSeam.kt:263`).
pub fn parse_macro_summary(script: String) -> Result<Vec<String>, String> {
    let parsed = parse_internal(&script);
    let mut out = Vec::new();
    encode_ops("P", &parsed.press_ops, &mut out);
    encode_ops("R", &parsed.release_ops, &mut out);
    for err in parsed.errors {
        out.push(format!("E:{err}"));
    }
    Ok(out)
}

fn visit_visual_ops(ops: &[SeamMacroOp], w: f32, h: f32, idx: &mut usize, out: &mut Vec<String>) {
    for op in ops {
        match op {
            SeamMacroOp::Click { x, y } => {
                let nx = kotlin_coerce_in_f32(finite_or_zero(*x) / w, 0.0_f32, 1.0_f32);
                let ny = kotlin_coerce_in_f32(finite_or_zero(*y) / h, 0.0_f32, 1.0_f32);
                out.push(format!(
                    "PT|M{}|{}|{}|0",
                    *idx,
                    format_f32(nx),
                    format_f32(ny)
                ));
                *idx += 1;
            }
            SeamMacroOp::MultiClick { points } => {
                for (p_idx, &(x, y)) in points.iter().enumerate() {
                    let nx = kotlin_coerce_in_f32(finite_or_zero(x) / w, 0.0_f32, 1.0_f32);
                    let ny = kotlin_coerce_in_f32(finite_or_zero(y) / h, 0.0_f32, 1.0_f32);
                    out.push(format!(
                        "PT|M{}.{}|{}|{}|1",
                        *idx,
                        p_idx + 1,
                        format_f32(nx),
                        format_f32(ny)
                    ));
                }
                *idx += 1;
            }
            SeamMacroOp::Slide { x1, y1, x2, y2, .. } => {
                let nx1 = kotlin_coerce_in_f32(finite_or_zero(*x1) / w, 0.0_f32, 1.0_f32);
                let ny1 = kotlin_coerce_in_f32(finite_or_zero(*y1) / h, 0.0_f32, 1.0_f32);
                let nx2 = kotlin_coerce_in_f32(finite_or_zero(*x2) / w, 0.0_f32, 1.0_f32);
                let ny2 = kotlin_coerce_in_f32(finite_or_zero(*y2) / h, 0.0_f32, 1.0_f32);
                out.push(format!(
                    "SW|S{}|{}|{}|{}|{}",
                    *idx,
                    format_f32(nx1),
                    format_f32(ny1),
                    format_f32(nx2),
                    format_f32(ny2)
                ));
                *idx += 1;
            }
            SeamMacroOp::Loop { body, .. } => visit_visual_ops(body, w, h, idx, out),
            SeamMacroOp::Delay { .. } => {}
        }
    }
}

/// Port of `extractVisualOverlayLines` (`src/main/kotlin/com/agate/gamebooster/seams/macro/MacroDslSeam.kt:274`).
pub fn extract_visual_overlay_lines(
    script: String,
    screen_w: i64,
    screen_h: i64,
) -> Result<Vec<String>, String> {
    let parsed = parse_internal(&script);
    let w = (screen_w as i32).max(1) as f32;
    let h = (screen_h as i32).max(1) as f32;
    let mut out = Vec::new();
    let mut idx = 1usize;
    visit_visual_ops(&parsed.press_ops, w, h, &mut idx, &mut out);
    visit_visual_ops(&parsed.release_ops, w, h, &mut idx, &mut out);
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn utf8_byte_limit_handles_emoji_and_negative_max() {
        assert!(!exceeds_utf8_byte_limit("".into(), 0).unwrap());
        assert!(exceeds_utf8_byte_limit("".into(), -1).unwrap());
        assert!(!exceeds_utf8_byte_limit("😀".into(), 4).unwrap());
        assert!(exceeds_utf8_byte_limit("😀".into(), 3).unwrap());
    }

    #[test]
    fn macro_parser_and_overlay_match_original() {
        let script = "click 1200 540\nloop 2\ndelay 5\nendloop\nrelease\nslide 0 0 2400 1080 9999";
        assert!(validate_macro_script(script.into()).unwrap().is_empty());
        let summary = parse_macro_summary(script.into()).unwrap();
        assert_eq!(summary[0], "P:click:1200.0000,540.0000");
        assert_eq!(summary[2], "P/L:delay:10");
        assert_eq!(
            summary.last().unwrap(),
            "R:slide:0.0000,0.0000,2400.0000,1080.0000,5000"
        );
        let overlay = extract_visual_overlay_lines(script.into(), 2400, 1080).unwrap();
        assert_eq!(overlay[0], "PT|M1|0.5000|0.5000|0");
        assert_eq!(overlay[1], "SW|S2|0.0000|0.0000|1.0000|1.0000");
    }
}
