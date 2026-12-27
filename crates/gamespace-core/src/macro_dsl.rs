use serde::{Deserialize, Serialize};

pub const MAX_SCRIPT_BYTES: usize = 32 * 1024;
pub const MAX_SCRIPT_LINES: usize = 500;
pub const MAX_LINE_LENGTH: usize = 512;
pub const MAX_LOOP_COUNT: i32 = 1000;
pub const MAX_MULTICLICK_POINTS: usize = 8;
pub const MAX_EXPANDED_OPS: i64 = 10_000;
pub const MAX_EXPANDED_DURATION_MS: i64 = 300_000;
pub const ESTIMATED_TAP_HOLD_MS: i64 = 24;

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum MacroOp {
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
        #[serde(rename = "durationMs")]
        duration_ms: i64,
    },
    Delay {
        #[serde(rename = "durationMs")]
        duration_ms: i64,
    },
    Loop {
        count: i32,
        body: Vec<MacroOp>,
    },
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ParsedMacroProgram {
    pub press_ops: Vec<MacroOp>,
    pub release_ops: Vec<MacroOp>,
    pub errors: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MacroVisualPoint {
    pub label: String,
    pub norm_x: f32,
    pub norm_y: f32,
    pub is_multi: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MacroVisualSwipe {
    pub label: String,
    pub norm_x1: f32,
    pub norm_y1: f32,
    pub norm_x2: f32,
    pub norm_y2: f32,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum MacroVisualStep {
    Point { point: MacroVisualPoint },
    Swipe { swipe: MacroVisualSwipe },
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MacroVisualOverlay {
    pub points: Vec<MacroVisualPoint>,
    pub swipes: Vec<MacroVisualSwipe>,
    pub steps: Vec<MacroVisualStep>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ParsedMacroWithOverlay {
    pub command_count: usize,
    pub errors: Vec<String>,
    pub overlay: MacroVisualOverlay,
}

fn parse_finite_f32(raw: &str) -> Option<f32> {
    let v = raw.parse::<f32>().ok()?;
    if v.is_finite() {
        Some(v)
    } else {
        None
    }
}

pub fn parse_macro_script(script: &str) -> ParsedMacroProgram {
    let mut errors = Vec::new();
    if script.len() > MAX_SCRIPT_BYTES {
        errors.push(format!(
            "Script exceeds maximum size of {} KB",
            MAX_SCRIPT_BYTES / 1024
        ));
        return ParsedMacroProgram {
            press_ops: Vec::new(),
            release_ops: Vec::new(),
            errors,
        };
    }

    let raw_lines: Vec<&str> = script.split('\n').map(|l| l.trim_end_matches('\r')).collect();
    let total_lines = raw_lines.len();
    let parse_limit = if total_lines > MAX_SCRIPT_LINES {
        errors.push(format!(
            "Script exceeds maximum of {} lines (truncated)",
            MAX_SCRIPT_LINES
        ));
        MAX_SCRIPT_LINES
    } else {
        total_lines
    };

    let mut press_ops = Vec::new();
    let mut release_ops = Vec::new();
    let mut in_release = false;
    let mut active_loop_count: Option<i32> = None;
    let mut loop_buffer: Vec<MacroOp> = Vec::new();

    for (idx, raw_line) in raw_lines.iter().take(parse_limit).enumerate() {
        let line_no = idx + 1;
        if raw_line.encode_utf16().count() > MAX_LINE_LENGTH {
            errors.push(format!(
                "Line {}: line exceeds maximum length of {} characters",
                line_no, MAX_LINE_LENGTH
            ));
            continue;
        }
        let stripped = raw_line.split('#').next().unwrap_or("").trim();
        if stripped.is_empty() {
            continue;
        }
        let tokens: Vec<&str> = stripped.split_whitespace().collect();
        if tokens.is_empty() {
            continue;
        }
        let cmd = tokens[0].to_ascii_lowercase();

        let push_op = |op: MacroOp,
                       active_loop: Option<i32>,
                       lbuf: &mut Vec<MacroOp>,
                       in_rel: bool,
                       p_ops: &mut Vec<MacroOp>,
                       r_ops: &mut Vec<MacroOp>| {
            if active_loop.is_some() {
                lbuf.push(op);
            } else if in_rel {
                r_ops.push(op);
            } else {
                p_ops.push(op);
            }
        };

        match cmd.as_str() {
            "click" => {
                if tokens.len() != 3 {
                    errors.push(format!("Line {}: click expects 2 arguments (x y)", line_no));
                    continue;
                }
                match (parse_finite_f32(tokens[1]), parse_finite_f32(tokens[2])) {
                    (Some(x), Some(y)) => push_op(
                        MacroOp::Click { x, y },
                        active_loop_count,
                        &mut loop_buffer,
                        in_release,
                        &mut press_ops,
                        &mut release_ops,
                    ),
                    _ => errors.push(format!("Line {}: click coordinates must be finite numbers", line_no)),
                }
            }
            "multiclick" => {
                let coords = &tokens[1..];
                if coords.len() < 2 || coords.len() % 2 != 0 {
                    errors.push(format!(
                        "Line {}: multiclick expects pairs of coordinates (x1 y1 ...)",
                        line_no
                    ));
                    continue;
                }
                let pair_count = coords.len() / 2;
                if pair_count > MAX_MULTICLICK_POINTS {
                    errors.push(format!(
                        "Line {}: multiclick supports at most {} coordinate pairs",
                        line_no, MAX_MULTICLICK_POINTS
                    ));
                    continue;
                }
                let mut points = Vec::with_capacity(pair_count);
                let mut ok = true;
                for pair in coords.chunks_exact(2) {
                    match (parse_finite_f32(pair[0]), parse_finite_f32(pair[1])) {
                        (Some(x), Some(y)) => points.push((x, y)),
                        _ => {
                            errors.push(format!(
                                "Line {}: multiclick coordinates must be finite numbers",
                                line_no
                            ));
                            ok = false;
                            break;
                        }
                    }
                }
                if ok {
                    push_op(
                        MacroOp::MultiClick { points },
                        active_loop_count,
                        &mut loop_buffer,
                        in_release,
                        &mut press_ops,
                        &mut release_ops,
                    );
                }
            }
            "slide" => {
                if tokens.len() != 6 {
                    errors.push(format!(
                        "Line {}: slide expects 5 arguments (x1 y1 x2 y2 ms)",
                        line_no
                    ));
                    continue;
                }
                let coords = (
                    parse_finite_f32(tokens[1]),
                    parse_finite_f32(tokens[2]),
                    parse_finite_f32(tokens[3]),
                    parse_finite_f32(tokens[4]),
                );
                let dur = tokens[5].parse::<i64>().ok();
                match (coords, dur) {
                    ((Some(x1), Some(y1), Some(x2), Some(y2)), Some(ms)) => push_op(
                        MacroOp::Slide {
                            x1,
                            y1,
                            x2,
                            y2,
                            duration_ms: ms.clamp(20, 5000),
                        },
                        active_loop_count,
                        &mut loop_buffer,
                        in_release,
                        &mut press_ops,
                        &mut release_ops,
                    ),
                    _ => errors.push(format!(
                        "Line {}: slide arguments must be finite coordinates and integer ms",
                        line_no
                    )),
                }
            }
            "delay" => {
                if tokens.len() != 2 {
                    errors.push(format!("Line {}: delay expects 1 argument (ms)", line_no));
                    continue;
                }
                match tokens[1].parse::<i64>() {
                    Ok(ms) => push_op(
                        MacroOp::Delay {
                            duration_ms: ms.clamp(10, 15_000),
                        },
                        active_loop_count,
                        &mut loop_buffer,
                        in_release,
                        &mut press_ops,
                        &mut release_ops,
                    ),
                    Err(_) => errors.push(format!("Line {}: delay expects a valid integer ms", line_no)),
                }
            }
            "loop" => {
                if tokens.len() != 2 {
                    errors.push(format!("Line {}: loop expects 1 argument (count)", line_no));
                    continue;
                }
                if active_loop_count.is_some() {
                    errors.push(format!("Line {}: nested loops are not supported", line_no));
                    continue;
                }
                let Ok(count) = tokens[1].parse::<i32>() else {
                    errors.push(format!("Line {}: loop count must be an integer", line_no));
                    continue;
                };
                if count == 0 || !(-2..=MAX_LOOP_COUNT).contains(&count) {
                    errors.push(format!(
                        "Line {}: loop count must be 1..{}, -1, or -2",
                        line_no, MAX_LOOP_COUNT
                    ));
                    continue;
                }
                if in_release && count < 0 {
                    errors.push(format!(
                        "Line {}: hold loops ({}) are not allowed in release phase",
                        line_no, count
                    ));
                    continue;
                }
                active_loop_count = Some(count);
                loop_buffer.clear();
            }
            "endloop" => {
                if tokens.len() != 1 {
                    errors.push(format!("Line {}: endloop does not accept arguments", line_no));
                    continue;
                }
                let Some(count) = active_loop_count.take() else {
                    errors.push(format!("Line {}: endloop without matching loop", line_no));
                    continue;
                };
                let body = std::mem::take(&mut loop_buffer);
                let op = MacroOp::Loop { count, body };
                if in_release {
                    release_ops.push(op);
                } else {
                    press_ops.push(op);
                }
            }
            "release" => {
                if tokens.len() != 1 {
                    errors.push(format!("Line {}: release does not accept arguments", line_no));
                    continue;
                }
                if active_loop_count.is_some() {
                    errors.push(format!(
                        "Line {}: close loop with endloop before release",
                        line_no
                    ));
                    continue;
                }
                if in_release {
                    errors.push(format!("Line {}: duplicate release section", line_no));
                    continue;
                }
                in_release = true;
            }
            _ => {
                errors.push(format!("Line {}: unknown command '{}'", line_no, tokens[0]));
            }
        }
    }

    if active_loop_count.is_some() {
        errors.push(format!(
            "Line {}: unclosed loop (missing endloop)",
            parse_limit
        ));
        loop_buffer.clear();
    }

    let (p_ops, p_dur) = estimate_budget(&press_ops);
    let (r_ops, r_dur) = estimate_budget(&release_ops);
    let total_ops = p_ops.saturating_add(r_ops);
    let total_dur = p_dur.saturating_add(r_dur);

    if total_ops > MAX_EXPANDED_OPS {
        errors.push(format!(
            "Script exceeds maximum expanded operation budget ({} ops)",
            MAX_EXPANDED_OPS
        ));
    }
    if total_dur > MAX_EXPANDED_DURATION_MS {
        errors.push(format!(
            "Script exceeds maximum estimated duration ({}s)",
            MAX_EXPANDED_DURATION_MS / 1000
        ));
    }

    ParsedMacroProgram {
        press_ops,
        release_ops,
        errors,
    }
}

fn estimate_budget(ops: &[MacroOp]) -> (i64, i64) {
    let mut total_ops = 0i64;
    let mut total_dur = 0i64;
    for op in ops {
        let (o, d) = match op {
            MacroOp::Click { .. } | MacroOp::MultiClick { .. } => (1, ESTIMATED_TAP_HOLD_MS),
            MacroOp::Slide { duration_ms, .. } => (1, (*duration_ms).max(0)),
            MacroOp::Delay { duration_ms } => (1, (*duration_ms).max(0)),
            MacroOp::Loop { count, body } => {
                let (bo, bd) = estimate_budget(body);
                let mult = if *count > 0 { *count as i64 } else { 1 };
                (bo.saturating_mul(mult), bd.saturating_mul(mult))
            }
        };
        total_ops = total_ops.saturating_add(o);
        total_dur = total_dur.saturating_add(d);
    }
    (total_ops, total_dur)
}

pub fn has_immediate_hold_loop(ops: &[MacroOp]) -> bool {
    ops.iter().any(|op| match op {
        MacroOp::Loop { count, body } => *count == -1 || has_immediate_hold_loop(body),
        _ => false,
    })
}

pub fn extract_visual_overlay(script: &str, screen_w: i32, screen_h: i32) -> MacroVisualOverlay {
    let parsed = parse_macro_script(script);
    project_overlay(&parsed, screen_w, screen_h)
}

pub fn parse_macro_with_overlay(script: &str, screen_w: i32, screen_h: i32) -> ParsedMacroWithOverlay {
    let parsed = parse_macro_script(script);
    ParsedMacroWithOverlay {
        command_count: parsed.press_ops.len() + parsed.release_ops.len(),
        overlay: project_overlay(&parsed, screen_w, screen_h),
        errors: parsed.errors,
    }
}

fn project_overlay(parsed: &ParsedMacroProgram, screen_w: i32, screen_h: i32) -> MacroVisualOverlay {
    let safe_w = screen_w.max(1) as f32;
    let safe_h = screen_h.max(1) as f32;
    let mut overlay = MacroVisualOverlay::default();
    let mut idx = 1usize;

    fn visit(
        ops: &[MacroOp],
        dims: (f32, f32),
        overlay: &mut MacroVisualOverlay,
        idx: &mut usize,
        allow_loop_recurse: bool,
    ) {
        let norm = |v: f32, dim: f32| -> f32 {
            let safe_v = if v.is_finite() { v } else { 0.0 };
            (safe_v / dim).clamp(0.0, 1.0)
        };
        let (safe_w, safe_h) = dims;
        for op in ops {
            match op {
                MacroOp::Click { x, y } => {
                    let pt = MacroVisualPoint {
                        label: format!("M{}", *idx),
                        norm_x: norm(*x, safe_w),
                        norm_y: norm(*y, safe_h),
                        is_multi: false,
                    };
                    *idx += 1;
                    overlay.points.push(pt.clone());
                    overlay.steps.push(MacroVisualStep::Point { point: pt });
                }
                MacroOp::MultiClick { points: pts } => {
                    let group = *idx;
                    *idx += 1;
                    for (sub, (x, y)) in pts.iter().enumerate() {
                        let pt = MacroVisualPoint {
                            label: format!("M{}.{}", group, sub + 1),
                            norm_x: norm(*x, safe_w),
                            norm_y: norm(*y, safe_h),
                            is_multi: true,
                        };
                        overlay.points.push(pt.clone());
                        overlay.steps.push(MacroVisualStep::Point { point: pt });
                    }
                }
                MacroOp::Slide { x1, y1, x2, y2, .. } => {
                    let sw = MacroVisualSwipe {
                        label: format!("S{}", *idx),
                        norm_x1: norm(*x1, safe_w),
                        norm_y1: norm(*y1, safe_h),
                        norm_x2: norm(*x2, safe_w),
                        norm_y2: norm(*y2, safe_h),
                    };
                    *idx += 1;
                    overlay.swipes.push(sw.clone());
                    overlay.steps.push(MacroVisualStep::Swipe { swipe: sw });
                }
                MacroOp::Delay { .. } => {}
                MacroOp::Loop { body, .. } => {
                    if allow_loop_recurse {
                        visit(body, dims, overlay, idx, false);
                    }
                }
            }
        }
    }

    visit(&parsed.press_ops, (safe_w, safe_h), &mut overlay, &mut idx, true);
    visit(&parsed.release_ops, (safe_w, safe_h), &mut overlay, &mut idx, true);

    overlay
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn editor_preview_preserves_counts_errors_and_visuals() {
        let script = "loop 2\nclick 10 20\nendloop\ninvalid\nrelease\nslide 10 20 50 60 90";
        let preview = parse_macro_with_overlay(script, 100, 200);
        assert_eq!(preview.command_count, 2);
        assert_eq!(preview.errors, parse_macro_script(script).errors);
        assert_eq!(preview.overlay, extract_visual_overlay(script, 100, 200));
        assert_eq!(preview.overlay.steps.len(), 2);
        assert_eq!(serde_json::to_value(preview).unwrap()["commandCount"], 2);
    }

    #[test]
    fn parses_all_valid_commands_and_release_phase() {
        let script = r#"
            # top comment
            click 100 200 # inline comment
            multiclick 10 20 30 40
            slide 10 20 300 400 150
            delay 50
            loop 2
              click 50 60
            endloop
            release
            click 900 100
        "#;
        let prog = parse_macro_script(script);
        assert!(prog.errors.is_empty(), "errors: {:?}", prog.errors);
        assert_eq!(prog.press_ops.len(), 5);
        assert_eq!(prog.release_ops, vec![MacroOp::Click { x: 900.0, y: 100.0 }]);
    }

    #[test]
    fn rejects_invalid_loops_nested_unmatched_and_release_hold_loops() {
        assert!(!parse_macro_script("loop 0\nclick 1 1\nendloop").errors.is_empty());
        assert!(!parse_macro_script("loop -3\nclick 1 1\nendloop").errors.is_empty());
        let unclosed = parse_macro_script("loop -1\nclick 1 1");
        assert!(unclosed.errors.iter().any(|e| e.contains("unclosed loop")));
        assert!(unclosed.press_ops.is_empty());

        let valid_holds = parse_macro_script("loop -1\nclick 1 1\nendloop\nloop -2\nclick 2 2\nendloop");
        assert!(valid_holds.errors.is_empty());
        assert_eq!(valid_holds.press_ops.len(), 2);

        assert!(parse_macro_script("loop 2\nloop 2\nclick 1 1\nendloop\nendloop")
            .errors
            .iter()
            .any(|e| e.contains("nested")));
        assert!(parse_macro_script("endloop")
            .errors
            .iter()
            .any(|e| e.contains("without matching loop")));
        assert!(parse_macro_script("loop 2\nrelease\nendloop")
            .errors
            .iter()
            .any(|e| e.contains("before release")));
        assert!(parse_macro_script("release\nrelease")
            .errors
            .iter()
            .any(|e| e.contains("duplicate release")));
        assert!(!parse_macro_script("release click 100 200").errors.is_empty());
        assert!(!parse_macro_script("loop 1\nendloop extra").errors.is_empty());
        assert!(parse_macro_script("release\nloop -1\nclick 1 1\nendloop")
            .errors
            .iter()
            .any(|e| e.contains("release phase")));
        assert!(parse_macro_script("release\nloop -2\nclick 1 1\nendloop")
            .errors
            .iter()
            .any(|e| e.contains("release phase")));

        let ok_rel_loop = parse_macro_script("release\nloop 2\nclick 1 1\nendloop");
        assert!(ok_rel_loop.errors.is_empty());
        assert_eq!(ok_rel_loop.release_ops.len(), 1);
    }

    #[test]
    fn validates_multiclick_clamping_overflow_non_finite_and_uppercase() {
        assert!(!parse_macro_script("multiclick 1 2 3").errors.is_empty());
        assert!(parse_macro_script("multiclick 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16")
            .errors
            .is_empty());
        let too_many =
            parse_macro_script("multiclick 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18");
        assert!(too_many.errors.iter().any(|e| e.contains("at most 8")));
        assert!(too_many.press_ops.is_empty());

        let clamped = parse_macro_script("delay 1\ndelay 999999\nslide 0 0 1 1 5\nslide 0 0 1 1 999999");
        assert!(clamped.errors.is_empty());
        assert_eq!(
            clamped.press_ops,
            vec![
                MacroOp::Delay { duration_ms: 10 },
                MacroOp::Delay { duration_ms: 15_000 },
                MacroOp::Slide { x1: 0.0, y1: 0.0, x2: 1.0, y2: 1.0, duration_ms: 20 },
                MacroOp::Slide { x1: 0.0, y1: 0.0, x2: 1.0, y2: 1.0, duration_ms: 5000 },
            ]
        );

        let overflow = parse_macro_script("delay 9999999999999999999999\nslide 0 0 1 1 9999999999999999999999");
        assert_eq!(overflow.errors.len(), 2);
        assert!(overflow.press_ops.is_empty());

        let upper = parse_macro_script("CLICK 1 2\nMULTICLICK 1 2 3 4\nSLIDE 1 2 3 4 50\nDELAY 50\nLOOP 1\nENDLOOP\nRELEASE\nCLICK 9 9");
        assert!(upper.errors.is_empty());
        assert_eq!(upper.press_ops.len(), 5);
        assert_eq!(upper.release_ops.len(), 1);

        let non_finite = parse_macro_script("click NaN 100\nmulticlick Infinity 1 2 3\nslide 0 0 NaN 100 50");
        assert_eq!(non_finite.errors.len(), 3);
        assert!(non_finite.press_ops.is_empty());
    }

    #[test]
    fn enforces_byte_line_loop_and_budget_limits() {
        let long_line = format!("click 1 2 # {}", "a".repeat(520));
        assert!(parse_macro_script(&long_line)
            .errors
            .iter()
            .any(|e| e.contains("maximum length")));

        let big_ascii = "a".repeat(MAX_SCRIPT_BYTES + 10);
        assert!(parse_macro_script(&big_ascii)
            .errors
            .iter()
            .any(|e| e.contains("maximum size")));

        let big_utf8 = "\u{4E2D}".repeat(12_000); // 12k chars < 32768, 36000 UTF-8 bytes > 32768
        assert!(parse_macro_script(&big_utf8)
            .errors
            .iter()
            .any(|e| e.contains("maximum size")));

        let ops_over = format!(
            "loop 1000\n{}endloop",
            "click 1 1\n".repeat(11)
        );
        assert!(parse_macro_script(&ops_over)
            .errors
            .iter()
            .any(|e| e.contains("expanded operation budget")));

        let dur_over = "loop 1000\ndelay 1000\nendloop";
        assert!(parse_macro_script(dur_over)
            .errors
            .iter()
            .any(|e| e.contains("estimated duration")));

        assert!(!parse_macro_script("loop 1001\nclick 1 1\nendloop").errors.is_empty());
        assert!(parse_macro_script("loop 1000\nclick 1 1\nendloop").errors.is_empty());

        let too_many_lines = "click 1 1\n".repeat(MAX_SCRIPT_LINES + 25);
        let parsed = parse_macro_script(&too_many_lines);
        assert!(parsed.errors.iter().any(|e| e.contains("maximum")));
        assert_eq!(parsed.press_ops.len(), MAX_SCRIPT_LINES);
    }

    #[test]
    fn extracts_visual_overlay_in_interleaved_order_and_clamps_zero_bounds() {
        let script = r#"
            click 1200 540
            slide 240 108 1200 540 100
            multiclick 600 270 1800 810
            loop 2
              click 2400 1080
            endloop
            release
            click 0 0
        "#;
        let ov = extract_visual_overlay(script, 2400, 1080);
        assert_eq!(ov.points.len(), 5);
        assert_eq!(ov.swipes.len(), 1);
        assert_eq!(ov.steps.len(), 6);
        assert!(matches!(ov.steps[0], MacroVisualStep::Point { .. }));
        assert!(matches!(ov.steps[1], MacroVisualStep::Swipe { .. }));
        assert_eq!(ov.points[1].label, "M3.1");
        assert!(ov.points[1].is_multi);
        assert_eq!(ov.points[2].label, "M3.2");
        assert!(ov.points[2].is_multi);
        assert!((ov.points[0].norm_x - 0.5).abs() < 1e-4);
        assert!((ov.points[0].norm_y - 0.5).abs() < 1e-4);

        let zero = extract_visual_overlay("click 100 100", 0, 0);
        assert!((zero.points[0].norm_x - 1.0).abs() < 1e-4);
        assert!((zero.points[0].norm_y - 1.0).abs() < 1e-4);
    }

    #[test]
    fn detects_immediate_hold_loops() {
        let click = MacroOp::Click { x: 100.0, y: 100.0 };
        assert!(has_immediate_hold_loop(&[MacroOp::Loop {
            count: -1,
            body: vec![click.clone()]
        }]));
        assert!(has_immediate_hold_loop(&[MacroOp::Loop {
            count: 2,
            body: vec![MacroOp::Loop {
                count: -1,
                body: vec![click.clone()]
            }]
        }]));
        assert!(!has_immediate_hold_loop(&[MacroOp::Loop {
            count: 2,
            body: vec![click.clone()]
        }]));
        assert!(!has_immediate_hold_loop(&[MacroOp::Loop {
            count: -2,
            body: vec![click]
        }]));
    }
}
