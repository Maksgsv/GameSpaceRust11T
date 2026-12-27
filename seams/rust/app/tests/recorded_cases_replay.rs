//! Post-lift pure-Rust CI replay suite.
//!
//! Directly replays all 8,929 golden cases recorded from the original Kotlin 2.5.0 / JDK 17
//! seams across all 52 exported functions in `seams::{config, root, macro_dsl, mapping, telemetry}`
//! with zero JVM or JNI bridge required.

use std::collections::BTreeSet;
use std::fs::File;
use std::io::{BufRead, BufReader};
use std::path::PathBuf;

use serde_json::Value;

fn cases_path(unit_dir: &str) -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("..")
        .join(unit_dir)
        .join("cases.jsonl")
}

fn is_undefined(v: &Value) -> bool {
    v.is_null()
        || v.as_object()
            .and_then(|o| o.get("$undefined"))
            .and_then(Value::as_bool)
            .unwrap_or(false)
}

fn as_str(v: &Value) -> String {
    v.as_str()
        .unwrap_or_else(|| panic!("expected string arg, got {v}"))
        .to_string()
}

fn as_opt_str(v: &Value) -> Option<String> {
    if is_undefined(v) {
        None
    } else {
        Some(as_str(v))
    }
}

fn as_bool(v: &Value) -> bool {
    v.as_bool()
        .unwrap_or_else(|| panic!("expected bool arg, got {v}"))
}

fn as_i64(v: &Value) -> i64 {
    if let Some(i) = v.as_i64() {
        i
    } else if let Some(u) = v.as_u64() {
        u as i64
    } else {
        panic!("expected i64 arg, got {v}");
    }
}

fn as_f64(v: &Value) -> f64 {
    if let Some(f) = v.as_f64() {
        return f;
    }
    if let Some(tag) = v
        .as_object()
        .and_then(|o| o.get("$num"))
        .and_then(Value::as_str)
    {
        return match tag {
            "-0" => -0.0_f64,
            "NaN" => f64::NAN,
            "Infinity" => f64::INFINITY,
            "-Infinity" => f64::NEG_INFINITY,
            other => panic!("unknown $num sentinel: {other}"),
        };
    }
    panic!("expected f64 arg, got {v}");
}

fn as_vec_str(v: &Value) -> Vec<String> {
    v.as_array()
        .unwrap_or_else(|| panic!("expected string array, got {v}"))
        .iter()
        .map(as_str)
        .collect()
}

fn as_vec_i64(v: &Value) -> Vec<i64> {
    v.as_array()
        .unwrap_or_else(|| panic!("expected i64 array, got {v}"))
        .iter()
        .map(as_i64)
        .collect()
}

fn as_vec_f64(v: &Value) -> Vec<f64> {
    v.as_array()
        .unwrap_or_else(|| panic!("expected f64 array, got {v}"))
        .iter()
        .map(as_f64)
        .collect()
}

fn assert_f64_exact(actual: f64, expected: f64, ctx: &str) {
    if expected.is_nan() {
        assert!(actual.is_nan(), "{ctx}: expected NaN, got {actual}");
    } else {
        assert_eq!(
            actual.to_bits(),
            expected.to_bits(),
            "{ctx}: expected {expected:?} (bits={:#x}), got {actual:?} (bits={:#x})",
            expected.to_bits(),
            actual.to_bits()
        );
    }
}

fn assert_vec_f64_exact(actual: &[f64], expected: &[f64], ctx: &str) {
    assert_eq!(actual.len(), expected.len(), "{ctx}: length mismatch");
    for (idx, (&a, &e)) in actual.iter().zip(expected.iter()).enumerate() {
        assert_f64_exact(a, e, &format!("{ctx}[{idx}]"));
    }
}

fn replay_unit<F>(unit_dir: &str, expected_cases: usize, expected_fns: usize, mut dispatch: F)
where
    F: FnMut(&str, &[Value], &Value, usize),
{
    let path = cases_path(unit_dir);
    let file =
        File::open(&path).unwrap_or_else(|e| panic!("failed to open {}: {e}", path.display()));
    let reader = BufReader::new(file);
    let mut count = 0usize;
    let mut seen_fns = BTreeSet::new();

    for (idx, line) in reader.lines().enumerate() {
        let line = line.unwrap_or_else(|e| panic!("read error at {unit_dir}:{idx}: {e}"));
        if line.trim().is_empty() {
            continue;
        }
        let rec: Value = serde_json::from_str(&line)
            .unwrap_or_else(|e| panic!("invalid json at {unit_dir}:{}: {e}", idx + 1));
        let fn_name = rec["fn"]
            .as_str()
            .unwrap_or_else(|| panic!("missing fn at {unit_dir}:{}", idx + 1));
        let args = rec["args"]
            .as_array()
            .unwrap_or_else(|| panic!("missing args at {unit_dir}:{}", idx + 1));
        let ok = &rec["ok"];
        dispatch(fn_name, args, ok, idx + 1);
        seen_fns.insert(fn_name.to_string());
        count += 1;
    }

    assert_eq!(
        count, expected_cases,
        "{unit_dir}: expected {expected_cases} recorded cases, replayed {count}"
    );
    assert_eq!(
        seen_fns.len(),
        expected_fns,
        "{unit_dir}: expected {expected_fns} distinct functions, saw {:?}",
        seen_fns
    );
}

#[test]
fn replay_all_config_model_cases() {
    replay_unit("config-model-rs", 1_516, 12, |fn_name, args, ok, line| {
        let ctx = format!("config-model-rs:{line} {fn_name}");
        match fn_name {
            "normalizePerfLevel" => {
                let actual =
                    seams::config::normalize_perf_level(as_opt_str(&args[0]), as_str(&args[1]))
                        .unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "normalizeRefreshRate" => {
                let actual = seams::config::normalize_refresh_rate(as_i64(&args[0])).unwrap();
                assert_eq!(actual, as_i64(ok), "{ctx}");
            }
            "normalizeSidebarEdge" => {
                let actual = seams::config::normalize_sidebar_edge(as_opt_str(&args[0])).unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "sanitizeHandleYFraction" => {
                let actual = seams::config::sanitize_handle_y_fraction(as_f64(&args[0])).unwrap();
                assert_f64_exact(actual, as_f64(ok), &ctx);
            }
            "isActiveSessionValid" => {
                let actual = seams::config::is_active_session_valid(
                    as_opt_str(&args[0]),
                    as_str(&args[1]),
                    as_i64(&args[2]),
                    as_i64(&args[3]),
                    as_i64(&args[4]),
                    as_i64(&args[5]),
                    as_i64(&args[6]),
                )
                .unwrap();
                assert_eq!(actual, as_bool(ok), "{ctx}");
            }
            "clampBatteryFloor" => {
                let actual = seams::config::clamp_battery_floor(as_i64(&args[0])).unwrap();
                assert_eq!(actual, as_i64(ok), "{ctx}");
            }
            "clampThermalThresholdBattery" => {
                let actual =
                    seams::config::clamp_thermal_threshold_battery(as_i64(&args[0])).unwrap();
                assert_eq!(actual, as_i64(ok), "{ctx}");
            }
            "clampThermalThresholdSoc" => {
                let actual = seams::config::clamp_thermal_threshold_soc(as_i64(&args[0])).unwrap();
                assert_eq!(actual, as_i64(ok), "{ctx}");
            }
            "clampTouchProfile" => {
                let actual = seams::config::clamp_touch_profile(
                    as_bool(&args[0]),
                    as_i64(&args[1]),
                    as_i64(&args[2]),
                    as_i64(&args[3]),
                    as_i64(&args[4]),
                    as_i64(&args[5]),
                    as_i64(&args[6]),
                )
                .unwrap();
                assert_eq!(actual, as_vec_i64(ok), "{ctx}");
            }
            "touchProfileSummary" => {
                let actual = seams::config::touch_profile_summary(
                    as_bool(&args[0]),
                    as_i64(&args[1]),
                    as_i64(&args[2]),
                    as_i64(&args[3]),
                    as_i64(&args[4]),
                    as_i64(&args[5]),
                    as_i64(&args[6]),
                )
                .unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "parseColorPaletteMode" => {
                let actual =
                    seams::config::parse_color_palette_mode(as_opt_str(&args[0]), as_i64(&args[1]))
                        .unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "formatActiveFeatureSummary" => {
                let actual = seams::config::format_active_feature_summary(
                    as_str(&args[0]),
                    as_bool(&args[1]),
                    as_bool(&args[2]),
                    as_bool(&args[3]),
                    as_bool(&args[4]),
                    as_bool(&args[5]),
                )
                .unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            other => panic!("unexpected config function: {other}"),
        }
    });
}

#[test]
fn replay_all_root_shell_cases() {
    replay_unit("root-shell-rs", 1_508, 8, |fn_name, args, ok, line| {
        let ctx = format!("root-shell-rs:{line} {fn_name}");
        match fn_name {
            "quoteShellArg" => {
                let actual = seams::root::quote_shell_arg(as_str(&args[0])).unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "resolveCurrentUserId" => {
                let actual = seams::root::resolve_current_user_id(as_i64(&args[0])).unwrap();
                assert_eq!(actual, as_i64(ok), "{ctx}");
            }
            "buildSetupCommand" => {
                let actual =
                    seams::root::build_setup_command(as_str(&args[0]), as_i64(&args[1])).unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "buildPrepareStateDirCommand" => {
                let actual =
                    seams::root::build_prepare_state_dir_command(as_str(&args[0])).unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "buildStopOldGuardPidSnippet" => {
                let actual =
                    seams::root::build_stop_old_guard_pid_snippet(as_str(&args[0])).unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "buildCheckGuardAliveCommand" => {
                let actual = seams::root::build_check_guard_alive_command(
                    as_i64(&args[0]),
                    as_vec_i64(&args[1]),
                    as_bool(&args[2]),
                    as_str(&args[3]),
                )
                .unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "buildRestoreSettingCommand" => {
                let actual = seams::root::build_restore_setting_command(
                    as_str(&args[0]),
                    as_str(&args[1]),
                    as_opt_str(&args[2]),
                )
                .unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "extractLastJsonLine" => {
                let actual = seams::root::extract_last_json_line(as_vec_str(&args[0])).unwrap();
                assert_eq!(actual, as_opt_str(ok), "{ctx}");
            }
            other => panic!("unexpected root function: {other}"),
        }
    });
}

#[test]
fn replay_all_macro_dsl_cases() {
    replay_unit("macro-dsl-rs", 891, 4, |fn_name, args, ok, line| {
        let ctx = format!("macro-dsl-rs:{line} {fn_name}");
        match fn_name {
            "exceedsUtf8ByteLimit" => {
                let actual =
                    seams::macro_dsl::exceeds_utf8_byte_limit(as_str(&args[0]), as_i64(&args[1]))
                        .unwrap();
                assert_eq!(actual, as_bool(ok), "{ctx}");
            }
            "validateMacroScript" => {
                let actual = seams::macro_dsl::validate_macro_script(as_str(&args[0])).unwrap();
                assert_eq!(actual, as_vec_str(ok), "{ctx}");
            }
            "parseMacroSummary" => {
                let actual = seams::macro_dsl::parse_macro_summary(as_str(&args[0])).unwrap();
                assert_eq!(actual, as_vec_str(ok), "{ctx}");
            }
            "extractVisualOverlayLines" => {
                let actual = seams::macro_dsl::extract_visual_overlay_lines(
                    as_str(&args[0]),
                    as_i64(&args[1]),
                    as_i64(&args[2]),
                )
                .unwrap();
                assert_eq!(actual, as_vec_str(ok), "{ctx}");
            }
            other => panic!("unexpected macro_dsl function: {other}"),
        }
    });
}

#[test]
fn replay_all_mapping_touch_cases() {
    replay_unit("mapping-touch-rs", 1_517, 9, |fn_name, args, ok, line| {
        let ctx = format!("mapping-touch-rs:{line} {fn_name}");
        match fn_name {
            "sanitizePackageFilename" => {
                let actual = seams::mapping::sanitize_package_filename(as_str(&args[0])).unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "clampBaseDim" => {
                let actual = seams::mapping::clamp_base_dim(as_i64(&args[0])).unwrap();
                assert_eq!(actual, as_i64(ok), "{ctx}");
            }
            "uniqueProfileId" => {
                let actual = seams::mapping::unique_profile_id(
                    as_str(&args[0]),
                    as_vec_str(&args[1]),
                    as_str(&args[2]),
                )
                .unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            "screenToRawPanelCoords" => {
                let actual = seams::mapping::screen_to_raw_panel_coords(
                    as_f64(&args[0]),
                    as_f64(&args[1]),
                    as_i64(&args[2]),
                    as_i64(&args[3]),
                    as_i64(&args[4]),
                    as_i64(&args[5]),
                    as_i64(&args[6]),
                )
                .unwrap();
                assert_eq!(actual, as_vec_i64(ok), "{ctx}");
            }
            "parseReadyDimensions" => {
                let actual = seams::mapping::parse_ready_dimensions(as_str(&args[0])).unwrap();
                assert_eq!(actual, as_vec_i64(ok), "{ctx}");
            }
            "isInFailureCooldown" => {
                let actual = seams::mapping::is_in_failure_cooldown(
                    as_i64(&args[0]),
                    as_i64(&args[1]),
                    as_bool(&args[2]),
                    as_i64(&args[3]),
                )
                .unwrap();
                assert_eq!(actual, as_bool(ok), "{ctx}");
            }
            "scaleMacroCoords" => {
                let actual = seams::mapping::scale_macro_coords(
                    as_f64(&args[0]),
                    as_f64(&args[1]),
                    as_i64(&args[2]),
                    as_i64(&args[3]),
                    as_i64(&args[4]),
                    as_i64(&args[5]),
                )
                .unwrap();
                assert_vec_f64_exact(&actual, &as_vec_f64(ok), &ctx);
            }
            "normToScreenPx" => {
                let actual = seams::mapping::norm_to_screen_px(
                    as_f64(&args[0]),
                    as_f64(&args[1]),
                    as_i64(&args[2]),
                    as_i64(&args[3]),
                )
                .unwrap();
                assert_vec_f64_exact(&actual, &as_vec_f64(ok), &ctx);
            }
            "formatOrientationLabel" => {
                let actual = seams::mapping::format_orientation_label(as_i64(&args[0])).unwrap();
                assert_eq!(actual, as_str(ok), "{ctx}");
            }
            other => panic!("unexpected mapping function: {other}"),
        }
    });
}

#[test]
fn replay_all_telemetry_detector_cases() {
    replay_unit(
        "telemetry-detector-rs",
        3_497,
        19,
        |fn_name, args, ok, line| {
            let ctx = format!("telemetry-detector-rs:{line} {fn_name}");
            match fn_name {
                "escapePosixEre" => {
                    let actual = seams::telemetry::escape_posix_ere(as_str(&args[0])).unwrap();
                    assert_eq!(actual, as_str(ok), "{ctx}");
                }
                "buildPosixEreSurfacePattern" => {
                    let actual =
                        seams::telemetry::build_posix_ere_surface_pattern(as_opt_str(&args[0]))
                            .unwrap();
                    assert_eq!(actual, as_str(ok), "{ctx}");
                }
                "buildScopedFrameDumpPattern" => {
                    let actual = seams::telemetry::build_scoped_frame_dump_pattern(
                        as_opt_str(&args[0]),
                        as_opt_str(&args[1]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_str(ok), "{ctx}");
                }
                "unwrapLayerName" => {
                    let actual = seams::telemetry::unwrap_layer_name(as_str(&args[0])).unwrap();
                    assert_eq!(actual, as_str(ok), "{ctx}");
                }
                "isRenderableGameLayer" => {
                    let actual =
                        seams::telemetry::is_renderable_game_layer(as_str(&args[0])).unwrap();
                    assert_eq!(actual, as_bool(ok), "{ctx}");
                }
                "parseLatencyOutput" => {
                    let actual = seams::telemetry::parse_latency_output(
                        as_vec_str(&args[0]),
                        as_i64(&args[1]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_vec_i64(ok), "{ctx}");
                }
                "computeFrameDumpFps" => {
                    let actual = seams::telemetry::compute_frame_dump_fps(
                        as_i64(&args[0]),
                        as_i64(&args[1]),
                        as_i64(&args[2]),
                        as_i64(&args[3]),
                        as_i64(&args[4]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_vec_i64(ok), "{ctx}");
                }
                "computePowerWatt" => {
                    let actual =
                        seams::telemetry::compute_power_watt(as_f64(&args[0]), as_f64(&args[1]))
                            .unwrap();
                    assert_f64_exact(actual, as_f64(ok), &ctx);
                }
                "parseMemAvailableMb" => {
                    let actual =
                        seams::telemetry::parse_mem_available_mb(as_vec_str(&args[0])).unwrap();
                    assert_eq!(actual, as_i64(ok), "{ctx}");
                }
                "isThermalReadingValid" => {
                    let actual =
                        seams::telemetry::is_thermal_reading_valid(as_f64(&args[0])).unwrap();
                    assert_eq!(actual, as_bool(ok), "{ctx}");
                }
                "isThermalThresholdExceeded" => {
                    let actual = seams::telemetry::is_thermal_threshold_exceeded(
                        as_f64(&args[0]),
                        as_f64(&args[1]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_bool(ok), "{ctx}");
                }
                "computeUsageEventWindowStart" => {
                    let actual = seams::telemetry::compute_usage_event_window_start(
                        as_i64(&args[0]),
                        as_i64(&args[1]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_i64(ok), "{ctx}");
                }
                "isIgnoredTransitionPackageName" => {
                    let actual =
                        seams::telemetry::is_ignored_transition_package_name(as_str(&args[0]))
                            .unwrap();
                    assert_eq!(actual, as_bool(ok), "{ctx}");
                }
                "selectLatestForegroundEvent" => {
                    let actual = seams::telemetry::select_latest_foreground_event(
                        as_vec_str(&args[0]),
                        as_vec_i64(&args[1]),
                        as_i64(&args[2]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_vec_str(ok), "{ctx}");
                }
                "estimateGyroRateSeries" => {
                    let actual = seams::telemetry::estimate_gyro_rate_series(
                        as_vec_i64(&args[0]),
                        as_i64(&args[1]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_vec_i64(ok), "{ctx}");
                }
                "sanitizeMaxBatteryTempC" => {
                    let actual =
                        seams::telemetry::sanitize_max_battery_temp_c(as_f64(&args[0])).unwrap();
                    assert_f64_exact(actual, as_f64(ok), &ctx);
                }
                "shouldTripChargeStopFailClosed" => {
                    let actual = seams::telemetry::should_trip_charge_stop_fail_closed(
                        as_bool(&args[0]),
                        as_i64(&args[1]),
                        as_i64(&args[2]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_bool(ok), "{ctx}");
                }
                "exitReasonName" => {
                    let actual = seams::telemetry::exit_reason_name(as_i64(&args[0])).unwrap();
                    assert_eq!(actual, as_str(ok), "{ctx}");
                }
                "resolveRustPerfLevel" => {
                    let actual = seams::telemetry::resolve_rust_perf_level(
                        as_str(&args[0]),
                        as_bool(&args[1]),
                    )
                    .unwrap();
                    assert_eq!(actual, as_str(ok), "{ctx}");
                }
                other => panic!("unexpected telemetry function: {other}"),
            }
        },
    );
}
