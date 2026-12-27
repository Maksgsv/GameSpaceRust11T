use gamespace_hardware::guard::daemon::{GuardConfig, WatchdogDaemon};
use gamespace_hardware::kernel::encode_telemetry_snapshot;
use gamespace_hardware::kernel::display::{
    parse_baseline_action, BaselineRestoreAction, DisplayController, MIN_RR_BASELINE_NAME,
    UNSET_SENTINEL,
};
use gamespace_hardware::kernel::fpsgo::{
    BALANCED_WRITES, FBT_DOWN_THROTTLE, FBT_THRM_ACTIVATE_FPS, FPSGO_FORCE_OFF, FPSGO_FREE,
    FSTB_MARGIN_MODE, FSTB_MARGIN_MODE_GPU, STOCK_FBT_DOWN_THROTTLE, STOCK_FBT_THRM_ACTIVATE_FPS,
    STOCK_FBT_THRM_LIMIT_CPU, STOCK_GPU_BLOCK_BOOST,
};
use gamespace_hardware::kernel::io::{
    cached_first_node, cmdline_matches_cli_subcommand, compute_lowered_oom_score_adj,
    is_cgroup_top_app, is_zombie_or_dead_state, parse_battery_temp_c,
    parse_proc_stat_state_and_starttime, parse_thermal_zone_temp_c, probe_first_node,
    read_first_node, scan_packages_status, select_foreground_package, write_atomic_secure,
    write_if_exists, ProcCheckResult, ProcessIdentity, ThermalZones,
};
use gamespace_hardware::kernel::power::{
    evaluate_charge_stop_safety, parse_battery_capacity, ChargeStopSafetyAction, PowerController,
    PowerSafetyConfig, INPUT_SUSPEND_NODE,
};
use gamespace_hardware::kernel::ppm::{
    discover_cpufreq_policy_dirs, parse_ppm_policy_indices, throttle_policy_writes,
};
use gamespace_hardware::kernel::snapshot::{KernelSnapshot, NodeEntry};
use gamespace_hardware::kernel::thermal::{
    parse_clabcct_target_mc, sanitize_sspm_value, BYPASS_CLABCCT, BYPASS_CLABCCT_LCMOFF,
    BYPASS_CLBCCT, SSPM_THERMAL_THROTTLE, STOCK_CLABCCT, STOCK_CLABCCT_LCMOFF, STOCK_CLBCCT,
};
use gamespace_hardware::kernel::touch::{
    fallback_reset_modes, is_valid_query_mode, plan_snapshot_restore, TouchPreset, TouchSnapshot,
    IOCTL_GET_CUR_VALUE, IOCTL_RESET_MODE, IOCTL_SET_CUR_VALUE, MODE_ACTIVE_MODE, MODE_EDGE_FILTER,
    MODE_GAME_MODE, MODE_PANEL_ORIENTATION, MODE_UP_THRESHOLD, SNAPSHOT_MODES,
};
use gamespace_hardware::kernel::uclamp::{
    is_uclamp_value_clean, sanitize_stock_uclamp, UclampManager, MAX_CLEAN_FG_UCLAMP,
    MAX_CLEAN_TOP_APP_UCLAMP, STOCK_FG_MIN, STOCK_TOP_APP_MIN,
};
use gamespace_hardware::kernel::uinput::parse_command_line;
use gamespace_hardware::kernel::{
    parse_gpufreq_var_dump_freq_khz, parse_gpufreq_var_dump_load_pct, TelemetrySnapshot,
};
use gamespace_hardware::{KernelManager, PerformanceLevel, TuningOptions};

use std::collections::BTreeMap;
use std::fs;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

static TEST_DIR_SEQ: AtomicU64 = AtomicU64::new(0);

fn temp_test_dir(tag: &str) -> PathBuf {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_nanos();
    let seq = TEST_DIR_SEQ.fetch_add(1, Ordering::Relaxed);
    let dir = std::env::temp_dir().join(format!(
        "gamespace_rust_test_{}_{}_{}_{}",
        tag,
        std::process::id(),
        seq,
        nanos
    ));
    fs::create_dir_all(&dir).unwrap();
    dir
}

#[test]
fn test_battery_temp_parsing_no_20c_bug() {
    let cold = parse_battery_temp_c("195\n").unwrap();
    assert!((cold - 19.5).abs() < 0.01, "Expected 19.5C, got {}", cold);

    let normal = parse_battery_temp_c("333").unwrap();
    assert!((normal - 33.3).abs() < 0.01);

    let hot = parse_battery_temp_c("480").unwrap();
    assert!((hot - 48.0).abs() < 0.01);
}

#[test]
fn test_soc_thermal_zone_millidegree_parsing() {
    let ap = parse_thermal_zone_temp_c("36039\n").unwrap();
    assert!((ap - 36.039).abs() < 0.01);

    let cpu = parse_thermal_zone_temp_c("85000").unwrap();
    assert!((cpu - 85.0).abs() < 0.01);
}

#[test]
fn test_kernel_c_parser_contracts() {
    assert_eq!(BYPASS_CLBCCT, "0 -1 -1 -1");
    assert_eq!(STOCK_CLBCCT, "0 1000 500 0");

    for payload in [BYPASS_CLABCCT, STOCK_CLABCCT] {
        let tokens: Vec<i64> = payload
            .split_whitespace()
            .map(|t| t.parse::<i64>().expect("clabcct token must parse as i64"))
            .collect();
        assert!(tokens.len() >= 6, "clabcct needs >= 6 ints");
    }

    for payload in [BYPASS_CLABCCT_LCMOFF, STOCK_CLABCCT_LCMOFF] {
        let tokens: Vec<i64> = payload
            .split_whitespace()
            .map(|t| {
                t.parse::<i64>()
                    .expect("clabcct_lcmoff token must parse as i64")
            })
            .collect();
        assert!(tokens.len() >= 7, "clabcct_lcmoff needs >= 7 ints");
    }

    assert_eq!(STOCK_FBT_THRM_LIMIT_CPU, "-1");
    assert_eq!(STOCK_GPU_BLOCK_BOOST, "-1");
    assert_eq!(FPSGO_FORCE_OFF, "0");
    assert_eq!(FPSGO_FREE, "2");
}

#[test]
fn test_panel_touch_ioctl_numbers_and_clamping() {
    assert_eq!(IOCTL_SET_CUR_VALUE, 0xC400_5400);
    assert_eq!(IOCTL_GET_CUR_VALUE, 0xC400_5401);
    assert_eq!(IOCTL_RESET_MODE, 0xC400_5406);

    let def = TouchPreset::default();
    assert_eq!(def.tap_sensitivity, 3);
    assert_eq!(def.follow_response, 3);
    assert_eq!(def.aim_sensitivity, 3);
    assert_eq!(def.tap_stability, 3);
    assert_eq!(def.edge_filter, 0);
    assert_eq!(def.panel_orientation, 1);

    let over = TouchPreset {
        name: "Invalid".into(),
        game_mode: true,
        tap_sensitivity: 99,
        follow_response: -4,
        aim_sensitivity: 10,
        tap_stability: 0,
        edge_filter: 99,
        panel_orientation: 99,
    }
    .clamped();

    assert_eq!(over.tap_sensitivity, 5);
    assert_eq!(over.follow_response, 1);
    assert_eq!(over.aim_sensitivity, 5);
    assert_eq!(over.tap_stability, 1);
    assert_eq!(over.edge_filter, 3);
    assert_eq!(over.panel_orientation, 3);
}

#[test]
fn test_snapshot_roundtrip_and_emergency_script() {
    let dir = temp_test_dir("snap");
    let mut snap = KernelSnapshot::capture_clean_or_stock_table_in("boot-abc-123", &dir);
    assert_eq!(snap.top_app_uclamp_min, STOCK_TOP_APP_MIN);
    assert_eq!(snap.fg_uclamp_min, STOCK_FG_MIN);
    assert!(snap.scalar_nodes.contains_key(SSPM_THERMAL_THROTTLE));

    snap.top_app_uclamp_min = "0.00".to_string();
    snap.fg_uclamp_min = "5.00".to_string();
    if let Some(sspm_entry) = snap.scalar_nodes.get_mut(SSPM_THERMAL_THROTTLE) {
        sspm_entry.value = "1".to_string();
    }

    snap.save_to_dir(&dir).unwrap();
    let script = KernelSnapshot::write_revert_script_with_snapshot(&dir, Some(&snap)).unwrap();
    let script_text = fs::read_to_string(script).unwrap();

    let cont_pos = script_text
        .find("killall -CONT mi_thermald thermalloadalgod")
        .expect("script must resume thermal daemons");
    for node_marker in [
        "sspm_thermal_throttle",
        "clbcct",
        "clabcct",
        "clabcct_lcmoff",
        "thermal_limit",
        "for p in 3 4 5 6; do",
    ] {
        let pos = script_text
            .find(node_marker)
            .unwrap_or_else(|| panic!("script missing '{}'", node_marker));
        assert!(
            pos < cont_pos,
            "'{}' (pos {}) must be restored BEFORE killall -CONT (pos {})",
            node_marker,
            pos,
            cont_pos
        );
    }

    assert!(!script_text.contains("printf \"8 0\\n\""));
    assert!(script_text.contains("printf \"1\\n\" > \"/proc/driver/thermal/sspm_thermal_throttle\""));
    assert!(script_text.contains("printf \"0.00\\n\" > \"/dev/cpuctl/top-app/cpu.uclamp.min\""));
    assert!(script_text.contains("printf \"5.00\\n\" > \"/dev/cpuctl/foreground/cpu.uclamp.min\""));
    assert!(script_text.contains("/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive"));
    assert!(script_text.contains(FSTB_MARGIN_MODE));
    assert!(script_text.contains(FSTB_MARGIN_MODE_GPU));
    assert!(script_text.contains("/proc/ppm/enabled"));
    assert!(script_text.contains(&dir.to_string_lossy().replace('\'', "'\\''")));
    assert!(script_text.contains("0 1000 500 0"));
    assert!(script_text.contains("48000 1000 3000 10000 3000 200"));
    assert!(script_text.contains("thrm_limit_cpu"));
    assert!(script_text.contains("display_min_rr.baseline:min_refresh_rate"));
    assert!(script_text.contains("display_peak_rr.baseline:peak_refresh_rate"));
    assert!(script_text.contains("display_user_rr.baseline:user_refresh_rate"));
    assert!(script_text.contains("display_extreme_rr.baseline:extreme_refresh_rate"));
    assert!(script_text.contains("display_saturation.active"));
    assert!(script_text.contains("/system/bin/service call SurfaceFlinger 1022 f 1.0"));
    assert!(script_text.contains("__UNSET__"));
    assert!(script_text.contains("chmod 660"));
    assert!(script_text.contains("chown 1000:1000"));

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_watchdog_files_and_clamping() {
    let dir = temp_test_dir("guard");

    WatchdogDaemon::touch_heartbeat(&dir).unwrap();
    let hb = fs::read_to_string(WatchdogDaemon::heartbeat_path(&dir)).unwrap();
    assert!(hb.trim().parse::<u64>().unwrap() > 0);

    WatchdogDaemon::request_stop(&dir).unwrap();
    assert!(WatchdogDaemon::stop_path(&dir).exists());

    let daemon = WatchdogDaemon::new(GuardConfig {
        battery_floor_percent: 20,
        max_battery_temp_c: 30.0,
        max_soc_temp_c: 35.0,
        ..Default::default()
    });
    assert!((daemon.config().max_battery_temp_c - 45.0).abs() < 0.01);
    assert!((daemon.config().max_soc_temp_c - 78.0).abs() < 0.01);

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_apply_json_tuning_options_contract_and_safety_fields() {
    let payload = r#"{
        "level": "Extreme",
        "thermal_bypass": true,
        "fpsgo_off": true,
        "charge_stop": true,
        "touch_boost": true,
        "touch_preset": {
            "name": "Custom",
            "game_mode": true,
            "tap_sensitivity": 5,
            "follow_response": 4,
            "aim_sensitivity": 3,
            "tap_stability": 2,
            "edge_filter": 0,
            "panel_orientation": 3
        },
        "target_refresh_rate": 120,
        "battery_floor_percent": 30,
        "max_battery_temp_c": 46.5
    }"#;

    let opts: TuningOptions = serde_json::from_str(payload).unwrap();
    assert_eq!(opts.level, PerformanceLevel::Extreme);
    assert!(opts.thermal_bypass);
    assert!(opts.fpsgo_off);
    assert!(opts.charge_stop);
    assert!(opts.touch_boost);
    assert_eq!(opts.target_refresh_rate, Some(120));
    assert_eq!(opts.battery_floor_percent, Some(30));
    assert!((opts.max_battery_temp_c.unwrap() - 46.5).abs() < 0.01);
    assert_eq!(opts.touch_preset.name, "Custom");
    assert_eq!(opts.touch_preset.aim_sensitivity, 3);
    assert_eq!(opts.touch_preset.edge_filter, 0);
    assert_eq!(opts.touch_preset.panel_orientation, 3);

    let legacy_payload = r#"{
        "level": "Balanced",
        "thermal_bypass": false,
        "fpsgo_off": true,
        "charge_stop": false,
        "touch_boost": false,
        "touch_preset": {
            "name": "Default",
            "game_mode": false,
            "tap_sensitivity": 3,
            "follow_response": 3,
            "aim_sensitivity": 3,
            "tap_stability": 3,
            "edge_filter": 0,
            "panel_orientation": 1
        },
        "target_refresh_rate": null
    }"#;
    let legacy_opts: TuningOptions = serde_json::from_str(legacy_payload).unwrap();
    assert_eq!(legacy_opts.battery_floor_percent, None);
    assert_eq!(legacy_opts.max_battery_temp_c, None);
    assert_eq!(legacy_opts.saturation_boost, None);
}

#[test]
fn test_power_controller_safety_config_clamping_and_nan_guard() {
    let mut power = PowerController::default();
    assert_eq!(power.config().floor_percent, 20);
    assert!((power.config().max_battery_temp_c - 48.0).abs() < 0.01);

    power.update_safety_config(Some(35), Some(51.5));
    assert_eq!(power.config().floor_percent, 35);
    assert!((power.config().max_battery_temp_c - 51.5).abs() < 0.01);

    power.update_safety_config(Some(2), Some(99.0));
    assert_eq!(power.config().floor_percent, 10);
    assert!((power.config().max_battery_temp_c - 55.0).abs() < 0.01);

    power.update_safety_config(Some(95), Some(f32::NAN));
    assert_eq!(power.config().floor_percent, 50);
    assert!((power.config().max_battery_temp_c - 55.0).abs() < 0.01);
}

#[test]
fn test_display_baseline_restore_actions() {
    assert_eq!(
        parse_baseline_action(None, None, false),
        BaselineRestoreAction::NoOp
    );
    assert_eq!(
        parse_baseline_action(Some(UNSET_SENTINEL), None, false),
        BaselineRestoreAction::DeleteKey
    );
    assert_eq!(
        parse_baseline_action(Some("60.0\n"), None, false),
        BaselineRestoreAction::RestoreValue("60.0".to_string())
    );
    assert_eq!(
        parse_baseline_action(Some("90"), None, true),
        BaselineRestoreAction::RestoreValue("90".to_string())
    );
    assert_eq!(
        parse_baseline_action(Some("90.5"), None, true),
        BaselineRestoreAction::NoOp
    );
    assert_eq!(
        parse_baseline_action(Some("1"), Some(&["0", "1"]), false),
        BaselineRestoreAction::RestoreValue("1".to_string())
    );
    assert_eq!(
        parse_baseline_action(Some("2"), Some(&["0", "1"]), false),
        BaselineRestoreAction::NoOp
    );
    assert_eq!(
        parse_baseline_action(Some("NaN"), None, false),
        BaselineRestoreAction::NoOp
    );
}

#[test]
fn test_cmdline_matches_cli_subcommand_strict_argv() {
    assert!(cmdline_matches_cli_subcommand(
        b"/data/app/x/lib/arm64/libgamespace_cli.so\0uinput-daemon\x0010800\x0024000\0",
        "uinput-daemon"
    ));
    assert!(cmdline_matches_cli_subcommand(
        b"gamespace_cli\0uinput-daemon\0",
        "uinput-daemon"
    ));
    assert!(!cmdline_matches_cli_subcommand(
        b"/system/bin/sh\0-c\0echo uinput-daemon\0",
        "uinput-daemon"
    ));
    assert!(!cmdline_matches_cli_subcommand(
        b"/usr/bin/other\0uinput-daemon\0",
        "uinput-daemon"
    ));
    assert!(!cmdline_matches_cli_subcommand(
        b"/data/app/x/libgamespace_cli.so\0guard-daemon\0",
        "uinput-daemon"
    ));
    assert!(!cmdline_matches_cli_subcommand(
        b"/data/app/x/libgamespace_cli.so\0",
        "uinput-daemon"
    ));
}

#[test]
fn test_guard_config_from_args_and_lazy_thermal_zones() {
    let args = vec![
        "1234".to_string(),
        "25".to_string(),
        "49.5".to_string(),
        "88.0".to_string(),
    ];
    let cfg = GuardConfig::from_args(&args);
    assert_eq!(cfg.app_pid, Some(1234));
    assert_eq!(cfg.battery_floor_percent, 25);
    assert!((cfg.max_battery_temp_c - 49.5).abs() < 0.01);
    assert!((cfg.max_soc_temp_c - 88.0).abs() < 0.01);
    assert_eq!(GuardConfig::default().heartbeat_timeout_secs, 25);

    let dir = temp_test_dir("tz_cache");
    let boot_id = KernelSnapshot::read_boot_id();
    let dummy_cpu = dir.join("cpu_temp");
    fs::write(&dummy_cpu, "41000\n").unwrap();
    let payload = format!("{}\n{}\n\n", boot_id, dummy_cpu.to_string_lossy());
    fs::write(dir.join("thermal_zones.cache"), payload).unwrap();

    let mut km = KernelManager::with_state_dir(&dir);
    assert!(
        km.zones.cpu_zone_temp_path.is_none(),
        "KernelManager::with_state_dir must stay lazy"
    );
    let temp = km.read_max_soc_temp_c();
    assert!((temp.unwrap() - 41.0).abs() < 0.01);

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_watchdog_nan_sanitization_and_refresh_rate_validation() {
    let daemon = WatchdogDaemon::new(GuardConfig {
        battery_floor_percent: 5,
        max_battery_temp_c: f32::NAN,
        max_soc_temp_c: f32::NAN,
        heartbeat_timeout_secs: 0,
        ..Default::default()
    });
    assert_eq!(daemon.config().battery_floor_percent, 10);
    assert!((daemon.config().max_battery_temp_c - 48.0).abs() < 0.01);
    assert!((daemon.config().max_soc_temp_c - 85.0).abs() < 0.01);
    assert_eq!(daemon.config().heartbeat_timeout_secs, 10);

    assert!(DisplayController::apply_refresh_rate(75).is_err());
    assert!(DisplayController::apply_refresh_rate(0).is_err());
}

#[test]
fn test_cmdline_matches_package_and_guard_grace_config() {
    use gamespace_hardware::kernel::io::cmdline_matches_package;

    assert!(cmdline_matches_package(
        b"com.miHoYo.GenshinImpact\0",
        "com.miHoYo.GenshinImpact"
    ));
    assert!(cmdline_matches_package(
        b"com.miHoYo.GenshinImpact:UnityKillsMe\0",
        "com.miHoYo.GenshinImpact"
    ));
    assert!(!cmdline_matches_package(
        b"com.miHoYo.GenshinImpact.helper\0",
        "com.miHoYo.GenshinImpact"
    ));
    assert!(!cmdline_matches_package(b"\0", "com.miHoYo.GenshinImpact"));
    assert!(!cmdline_matches_package(b"com.miHoYo.GenshinImpact\0", "   "));

    assert_eq!(GuardConfig::default().app_death_grace_secs, 90);
    assert!(GuardConfig::default().game_package.is_none());

    let args = vec![
        "4321".to_string(),
        "20".to_string(),
        "48.0".to_string(),
        "85.0".to_string(),
        "--game-pkg".to_string(),
        " flar2.devcheck ".to_string(),
        "--app-grace".to_string(),
        "120".to_string(),
    ];
    let parsed = GuardConfig::from_args(&args);
    assert_eq!(parsed.app_pid, Some(4321));
    assert_eq!(parsed.game_package.as_deref(), Some("flar2.devcheck"));
    assert_eq!(parsed.app_death_grace_secs, 120);

    let low_daemon = WatchdogDaemon::new(GuardConfig {
        app_death_grace_secs: 5,
        ..Default::default()
    });
    assert_eq!(low_daemon.config().app_death_grace_secs, 15);

    let high_daemon = WatchdogDaemon::new(GuardConfig {
        app_death_grace_secs: 999,
        ..Default::default()
    });
    assert_eq!(high_daemon.config().app_death_grace_secs, 300);
}

#[test]
fn test_non_finite_temp_strings_rejected_fail_closed() {
    for bad in ["NaN", "nan", "inf", "-inf", "infinity", "-Infinity"] {
        assert!(
            parse_thermal_zone_temp_c(bad).is_err(),
            "expected thermal parser to reject '{}'",
            bad
        );
        assert!(
            parse_battery_temp_c(bad).is_err(),
            "expected battery parser to reject '{}'",
            bad
        );
    }
}

#[test]
fn test_power_controller_with_state_dir_sanitizes_invalid_and_nan_config() {
    let dir = temp_test_dir("power_cfg");
    let power = PowerController::with_state_dir(
        PowerSafetyConfig {
            floor_percent: 3,
            hysteresis_percent: 99,
            max_battery_temp_c: f32::NAN,
        },
        &dir,
    );
    assert_eq!(power.config().floor_percent, 10);
    assert_eq!(power.config().hysteresis_percent, 30);
    assert!((power.config().max_battery_temp_c - 48.0).abs() < 0.01);

    let clamped_hi = PowerController::with_state_dir(
        PowerSafetyConfig {
            floor_percent: 90,
            hysteresis_percent: 5,
            max_battery_temp_c: 80.0,
        },
        &dir,
    );
    assert_eq!(clamped_hi.config().floor_percent, 50);
    assert_eq!(clamped_hi.config().hysteresis_percent, 5);
    assert!((clamped_hi.config().max_battery_temp_c - 55.0).abs() < 0.01);

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_charge_stop_safety_evaluator_fails_closed_on_missing_capacity_and_ignores_temp() {
    let cfg = PowerSafetyConfig::default();

    assert_eq!(
        evaluate_charge_stop_safety(true, false, None, Some(35.0), &cfg),
        ChargeStopSafetyAction::TripSafetyAndRestore
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(60), None, &cfg),
        ChargeStopSafetyAction::KeepCurrent
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(60), Some(f32::NAN), &cfg),
        ChargeStopSafetyAction::KeepCurrent
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(20), Some(35.0), &cfg),
        ChargeStopSafetyAction::TripFloorAndRestore
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(60), Some(48.0), &cfg),
        ChargeStopSafetyAction::KeepCurrent
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(60), Some(42.5), &cfg),
        ChargeStopSafetyAction::KeepCurrent
    );
    assert_eq!(
        evaluate_charge_stop_safety(false, true, Some(24), Some(35.0), &cfg),
        ChargeStopSafetyAction::KeepCurrent
    );
    assert_eq!(
        evaluate_charge_stop_safety(false, true, Some(25), Some(35.0), &cfg),
        ChargeStopSafetyAction::ClearHysteresis
    );
}

#[test]
fn test_atomic_secure_file_write_replaces_existing_without_leaving_temp() {
    let dir = temp_test_dir("atomic_write");
    let target = dir.join("state.json");

    write_atomic_secure(&target, "{\"step\":1}\n", 0o600).unwrap();
    assert_eq!(fs::read_to_string(&target).unwrap(), "{\"step\":1}\n");

    write_atomic_secure(&target, "{\"step\":2}\n", 0o600).unwrap();
    assert_eq!(fs::read_to_string(&target).unwrap(), "{\"step\":2}\n");

    let names: Vec<String> = fs::read_dir(&dir)
        .unwrap()
        .flatten()
        .filter_map(|e| e.file_name().into_string().ok())
        .collect();
    assert_eq!(names, vec!["state.json".to_string()]);

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_kernel_manager_restore_clears_tuning_active_atomically() {
    let dir = temp_test_dir("km_restore_atomic");
    let mut km = KernelManager::with_state_dir(&dir);

    assert!(!km.is_tuning_active());
    km.apply_balanced_mode().unwrap();
    assert!(km.is_tuning_active());

    let leftover_tmps: Vec<String> = fs::read_dir(&dir)
        .unwrap()
        .flatten()
        .filter_map(|e| e.file_name().into_string().ok())
        .filter(|name| name.contains(".tmp."))
        .collect();
    assert!(
        leftover_tmps.is_empty(),
        "unexpected temp files after apply: {:?}",
        leftover_tmps
    );

    km.restore_default_mode().unwrap();
    assert!(!km.is_tuning_active());

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_uinput_parse_command_line_edge_cases() {
    assert_eq!(parse_command_line("   # comment line  ").unwrap(), None);
    assert_eq!(parse_command_line("   ").unwrap(), None);
    assert!(parse_command_line("M 10 100 200").is_err());
    assert!(parse_command_line("U 10").is_err());
    assert!(parse_command_line("D 0 100").is_err());
    assert!(parse_command_line("B D:0:10:20;BAD").is_err());
    assert!(parse_command_line("UNKNOWN 1 2").is_err());
}

#[test]
fn test_watchdog_heartbeat_age_and_invalid_pid_sanitization() {
    let dir = temp_test_dir("guard_hb_age");
    let hb_path = WatchdogDaemon::heartbeat_path(&dir);

    // Prior-session stale heartbeat (100 < started_mono 5000) should clamp to started_mono
    fs::write(&hb_path, "100\n").unwrap();
    assert_eq!(
        WatchdogDaemon::evaluate_heartbeat_age_secs(&hb_path, 5002, 5000),
        2
    );
    assert_eq!(
        WatchdogDaemon::evaluate_heartbeat_age_secs(&hb_path, 5030, 5000),
        30
    );

    // Fresh monotonic heartbeat
    fs::write(&hb_path, "5020\n").unwrap();
    assert_eq!(
        WatchdogDaemon::evaluate_heartbeat_age_secs(&hb_path, 5024, 5000),
        4
    );

    // Wall-clock / future timestamp (> now_mono + 2) falls back to file mtime bounded by since_start
    fs::write(&hb_path, "1796581880\n").unwrap();
    let age = WatchdogDaemon::evaluate_heartbeat_age_secs(&hb_path, 200, 100);
    assert!(
        age <= 5,
        "expected fresh wall-clock fallback age <= 5s, got {}",
        age
    );

    // Invalid PIDs (<= 1) are filtered to None, valid PID > 1 preserved
    let d_zero = WatchdogDaemon::new(GuardConfig {
        app_pid: Some(0),
        ..Default::default()
    });
    assert_eq!(d_zero.config().app_pid, None);

    let d_neg = WatchdogDaemon::new(GuardConfig {
        app_pid: Some(-1),
        ..Default::default()
    });
    assert_eq!(d_neg.config().app_pid, None);

    let d_init = WatchdogDaemon::new(GuardConfig {
        app_pid: Some(1),
        ..Default::default()
    });
    assert_eq!(d_init.config().app_pid, None);

    let d_valid = WatchdogDaemon::new(GuardConfig {
        app_pid: Some(4321),
        ..Default::default()
    });
    assert_eq!(d_valid.config().app_pid, Some(4321));

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_touch_controller_with_state_dir_uses_custom_snapshot_path() {
    let dir = temp_test_dir("touch_state_dir");
    let km = KernelManager::with_state_dir(&dir);
    assert_eq!(km.touch.snapshot_path(), dir.join("touch_snapshot.json"));
    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_battery_capacity_rejects_above_100_and_invalid() {
    assert_eq!(parse_battery_capacity("0").unwrap(), 0);
    assert_eq!(parse_battery_capacity(" 85\n").unwrap(), 85);
    assert_eq!(parse_battery_capacity("100").unwrap(), 100);
    assert!(parse_battery_capacity("101").is_err());
    assert!(parse_battery_capacity("255").is_err());
    assert!(parse_battery_capacity("").is_err());
    assert!(parse_battery_capacity("-1").is_err());
}

#[test]
fn test_uclamp_stock_sanitization_and_snapshot_safe_revert_never_suspends_charging() {
    assert_eq!(sanitize_stock_uclamp(Some("10.00"), STOCK_TOP_APP_MIN), "10.00");
    assert_eq!(sanitize_stock_uclamp(Some("0"), STOCK_TOP_APP_MIN), "0");
    assert_eq!(sanitize_stock_uclamp(Some("max"), STOCK_TOP_APP_MIN), STOCK_TOP_APP_MIN);
    assert_eq!(sanitize_stock_uclamp(Some("NaN"), STOCK_TOP_APP_MIN), STOCK_TOP_APP_MIN);
    assert_eq!(sanitize_stock_uclamp(Some(""), STOCK_TOP_APP_MIN), STOCK_TOP_APP_MIN);
    assert_eq!(sanitize_stock_uclamp(Some("90.01"), STOCK_TOP_APP_MIN), STOCK_TOP_APP_MIN);
    assert_eq!(sanitize_stock_uclamp(Some("45.01"), STOCK_FG_MIN), STOCK_FG_MIN);
    assert_eq!(sanitize_stock_uclamp(Some("60.00"), STOCK_TOP_APP_MIN), "60.00");
    assert_eq!(sanitize_stock_uclamp(Some("30.00"), STOCK_FG_MIN), "30.00");
    assert_eq!(sanitize_stock_uclamp(Some("-1"), STOCK_FG_MIN), STOCK_FG_MIN);

    let tampered_input_suspend = NodeEntry {
        path: INPUT_SUSPEND_NODE.to_string(),
        value: "1".to_string(),
        existed: true,
        is_readable: true,
        mode: 0o660,
        uid: Some(1000),
        gid: Some(1000),
    };
    assert_eq!(KernelSnapshot::safe_revert_value(&tampered_input_suspend), "0");

    let tampered_uclamp = NodeEntry {
        path: "/dev/cpuctl/top-app/cpu.uclamp.min".to_string(),
        value: "max".to_string(),
        existed: true,
        is_readable: true,
        mode: 0o644,
        uid: None,
        gid: None,
    };
    assert_eq!(KernelSnapshot::safe_revert_value(&tampered_uclamp), STOCK_TOP_APP_MIN);
    for (group, value) in [("top-app", "60.00"), ("foreground", "30.00")] {
        let mut entry = tampered_uclamp.clone();
        entry.path = format!("/dev/cpuctl/{group}/cpu.uclamp.min");
        entry.value = value.into();
        assert_eq!(KernelSnapshot::safe_revert_value(&entry), value);
    }
}

#[test]
fn test_thermal_zone_cold_subzero_and_sentinel_parsing() {
    // 900 mC is +0.9C, NOT 90.0C!
    let near_zero = parse_thermal_zone_temp_c("900").unwrap();
    assert!((near_zero - 0.9).abs() < 0.001, "got {}", near_zero);

    let zero = parse_thermal_zone_temp_c("0").unwrap();
    assert!((zero - 0.0).abs() < 0.001);

    let subzero = parse_thermal_zone_temp_c("-5000\n").unwrap();
    assert!((subzero - (-5.0)).abs() < 0.001, "got {}", subzero);

    let min_ok = parse_thermal_zone_temp_c("-40000").unwrap();
    assert!((min_ok - (-40.0)).abs() < 0.001);

    let max_ok = parse_thermal_zone_temp_c("150000").unwrap();
    assert!((max_ok - 150.0).abs() < 0.001);

    // MediaTek invalid sensor sentinel & out-of-range values must be rejected.
    for bad in ["-127000", "-274000", "-40001", "150001", "999999"] {
        assert!(
            parse_thermal_zone_temp_c(bad).is_err(),
            "expected thermal parser to reject '{}'",
            bad
        );
    }

    let bat_cold = parse_battery_temp_c("-50").unwrap();
    assert!((bat_cold - (-5.0)).abs() < 0.01);
    assert!(parse_battery_temp_c("-1270").is_err());
    assert!(parse_battery_temp_c("1501").is_err());
}

#[test]
fn test_ppm_and_fpsgo_policy_tables_and_thermal_helpers() {
    assert_eq!(throttle_policy_writes(false), [(3, 1), (4, 1), (5, 1)]);
    assert_eq!(throttle_policy_writes(true), [(3, 0), (4, 0), (5, 0)]);

    assert!(BALANCED_WRITES.contains(&(FBT_DOWN_THROTTLE, STOCK_FBT_DOWN_THROTTLE)));
    assert!(BALANCED_WRITES.contains(&(FBT_THRM_ACTIVATE_FPS, STOCK_FBT_THRM_ACTIVATE_FPS)));
    assert!(BALANCED_WRITES.contains(&(FSTB_MARGIN_MODE, "0")));
    assert!(BALANCED_WRITES.contains(&(FSTB_MARGIN_MODE_GPU, "0")));

    assert_eq!(sanitize_sspm_value(Some("0")), "0");
    assert_eq!(sanitize_sspm_value(Some(" 1\n")), "1");
    assert_eq!(sanitize_sspm_value(Some("2")), "0");
    assert_eq!(sanitize_sspm_value(None), "0");

    assert_eq!(parse_clabcct_target_mc("99000 1000 3000"), Some(99000));
    assert_eq!(parse_clabcct_target_mc("1 48000 1000"), Some(48000));
    assert_eq!(parse_clabcct_target_mc("target 99000"), Some(99000));
    assert_eq!(parse_clabcct_target_mc("1 500"), None);
}

#[test]
fn test_snapshot_boot_rotation_corrupt_recovery_allowlist_and_mode_sanitization() {
    let dir = temp_test_dir("snap_hardening");
    let current_boot = KernelSnapshot::read_boot_id();

    // Legacy "unknown-boot" or stale boot ID rotates on load_or_capture.
    let mut old_snap = KernelSnapshot::capture_clean_or_stock_table_in("old-boot-id", &dir);
    old_snap.top_app_uclamp_min = "3.00".to_string();
    old_snap.save_to_dir(&dir).unwrap();
    let rotated = KernelSnapshot::load_or_capture(&dir).unwrap();
    assert_eq!(rotated.boot_id, current_boot);
    assert_eq!(rotated.top_app_uclamp_min, STOCK_TOP_APP_MIN);

    // Same boot ID preserves captured snapshot.
    let mut same_boot = KernelSnapshot::capture_clean_or_stock_table_in(&current_boot, &dir);
    same_boot.top_app_uclamp_min = "2.50".to_string();
    same_boot.save_to_dir(&dir).unwrap();
    let reloaded = KernelSnapshot::load_or_capture(&dir).unwrap();
    assert_eq!(reloaded.top_app_uclamp_min, "2.50");

    // Legacy "unknown-boot" literal is rejected even if stored on disk.
    let legacy = KernelSnapshot::capture_clean_or_stock_table_in("unknown-boot", &dir);
    legacy.save_to_dir(&dir).unwrap();
    assert!(KernelSnapshot::load_existing_for_current_boot(&dir).is_none());

    // Corrupt baseline.json recovers cleanly.
    fs::write(dir.join("baseline.json"), "{ not valid json").unwrap();
    let recovered = KernelSnapshot::load_or_capture(&dir).unwrap();
    assert_eq!(recovered.boot_id, current_boot);

    // revert_all() must refuse non-allowlisted arbitrary paths.
    let victim = dir.join("victim.txt");
    fs::write(&victim, "original").unwrap();
    let mut tampered = KernelSnapshot::capture_clean_or_stock_table_in(&current_boot, &dir);
    tampered.scalar_nodes.insert(
        victim.to_string_lossy().into_owned(),
        NodeEntry {
            path: victim.to_string_lossy().into_owned(),
            value: "pwned".to_string(),
            existed: true,
            is_readable: true,
            mode: 0o644,
            uid: None,
            gid: None,
        },
    );
    tampered.revert_all().unwrap();
    assert_eq!(fs::read_to_string(&victim).unwrap(), "original");
    assert!(!KernelSnapshot::is_allowed_snapshot_path(
        &victim.to_string_lossy()
    ));

    // input_suspend mode/owner is always sanitized to 0660 1000:1000 even if stat failed.
    let bad_mode_input = NodeEntry {
        path: INPUT_SUSPEND_NODE.to_string(),
        value: "1".to_string(),
        existed: true,
        is_readable: false,
        mode: 0o644,
        uid: None,
        gid: None,
    };
    assert_eq!(
        KernelSnapshot::safe_revert_mode_and_owner(&bad_mode_input),
        (Some(0o660), Some(1000), Some(1000))
    );

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_proc_stat_zombie_pid_reuse_and_oom_lowering_only() {
    // comm containing spaces and nested parentheses
    let stat_running = "4321 (my (game) proc) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 987654 19 20";
    assert_eq!(
        parse_proc_stat_state_and_starttime(stat_running),
        Some(('S', 987654))
    );
    assert!(!is_zombie_or_dead_state('S'));
    assert!(is_zombie_or_dead_state('Z'));
    assert!(is_zombie_or_dead_state('X'));

    let id = ProcessIdentity {
        pid: 4321,
        starttime: Some(987654),
        cmdline: Some(b"com.agate.gamebooster\0".to_vec()),
    };
    assert!(id.matches_snapshot(Some(stat_running), Some(b"com.agate.gamebooster\0")));

    // Zombie process rejected
    let stat_zombie = "4321 (my (game) proc) Z 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 987654 19 20";
    assert!(!id.matches_snapshot(Some(stat_zombie), Some(b"com.agate.gamebooster\0")));

    // Recycled PID with different starttime rejected
    let stat_reused = "4321 (system_server) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 999999 19 20";
    assert!(!id.matches_snapshot(Some(stat_reused), Some(b"com.agate.gamebooster\0")));

    // Different cmdline rejected
    assert!(!id.matches_snapshot(Some(stat_running), Some(b"system_server\0")));

    // oom_score_adj only lowered when current > target (never weaken system/foreground procs)
    assert_eq!(compute_lowered_oom_score_adj(-900, 50), None);
    assert_eq!(compute_lowered_oom_score_adj(0, 50), None);
    assert_eq!(compute_lowered_oom_score_adj(50, 50), None);
    assert_eq!(compute_lowered_oom_score_adj(200, 50), Some(50));
    assert_eq!(compute_lowered_oom_score_adj(0, -500), Some(-500));
    assert_eq!(compute_lowered_oom_score_adj(-900, -500), None);
}

#[test]
fn test_guard_config_from_args_handles_unknown_and_missing_flag_values() {
    let args: Vec<String> = [
        "--pid",
        "4321",
        "--unknown-flag",
        "--floor",
        "--bat-max",
        "51.5",
        "--soc-max",
        "NaN",
    ]
    .iter()
    .map(|s| (*s).to_string())
    .collect();
    let cfg = GuardConfig::from_args(&args);
    assert_eq!(cfg.app_pid, Some(4321), "unknown flag must not wipe --pid");
    assert_eq!(cfg.battery_floor_percent, 20);
    assert!((cfg.max_battery_temp_c - 51.5).abs() < 0.01);
    assert!((cfg.max_soc_temp_c - 85.0).abs() < 0.01);

    let overflow_args: Vec<String> = ["--floor", "300"].iter().map(|s| (*s).to_string()).collect();
    let daemon = WatchdogDaemon::new(GuardConfig::from_args(&overflow_args));
    assert_eq!(daemon.config().battery_floor_percent, 50);
}

#[test]
fn test_display_baseline_allows_zero_and_isolates_state_dir() {
    assert_eq!(
        parse_baseline_action(Some("0"), None, true),
        BaselineRestoreAction::RestoreValue("0".to_string())
    );
    assert_eq!(
        parse_baseline_action(Some("0.0"), None, false),
        BaselineRestoreAction::RestoreValue("0.0".to_string())
    );
    assert_eq!(
        parse_baseline_action(Some("-60.0"), None, false),
        BaselineRestoreAction::NoOp
    );
    assert_eq!(
        parse_baseline_action(Some("+60.0"), None, false),
        BaselineRestoreAction::NoOp
    );
    assert_eq!(
        parse_baseline_action(Some("1e2"), None, false),
        BaselineRestoreAction::NoOp
    );

    let dir = temp_test_dir("display_iso");
    assert!(!DisplayController::has_any_baseline(&dir));
    assert!(UclampManager::is_clean_baseline_in(&dir));
    // With no baseline files present, restore skips /system/bin/settings and returns Ok.
    DisplayController::restore_default_refresh_rate_in(&dir).unwrap();

    fs::write(dir.join(MIN_RR_BASELINE_NAME), "0.0").unwrap();
    assert!(DisplayController::has_any_baseline(&dir));
    assert!(!UclampManager::is_clean_baseline_in(&dir));

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_touch_snapshot_plan_allowlist_order_fallback_and_partial_serde() {
    let partial: TouchPreset = serde_json::from_str("{}").unwrap();
    let def = TouchPreset::default();
    assert_eq!(partial.name, def.name);
    assert_eq!(partial.game_mode, def.game_mode);
    assert_eq!(partial.tap_sensitivity, def.tap_sensitivity);
    assert_eq!(partial.follow_response, def.follow_response);
    assert_eq!(partial.aim_sensitivity, def.aim_sensitivity);
    assert_eq!(partial.tap_stability, def.tap_stability);
    assert_eq!(partial.edge_filter, def.edge_filter);
    assert_eq!(partial.panel_orientation, def.panel_orientation);

    assert!(is_valid_query_mode(MODE_GAME_MODE));
    assert!(is_valid_query_mode(MODE_ACTIVE_MODE));
    assert!(is_valid_query_mode(MODE_PANEL_ORIENTATION));
    assert!(!is_valid_query_mode(-1));
    assert!(!is_valid_query_mode(6));
    assert!(!is_valid_query_mode(99));

    let mut modes = BTreeMap::new();
    modes.insert(MODE_GAME_MODE, 1); // tampered active game mode must still write 0 last
    modes.insert(MODE_ACTIVE_MODE, 1); // disallowed in snapshot restore
    modes.insert(99, 7); // arbitrary key disallowed
    modes.insert(-5, 3); // negative key disallowed
    modes.insert(MODE_UP_THRESHOLD, 2);
    modes.insert(MODE_EDGE_FILTER, 2);

    let snap = TouchSnapshot {
        boot_id: "boot-xyz".to_string(),
        modes,
    };
    assert!(plan_snapshot_restore(&snap, "other-boot").is_empty());
    let legacy = TouchSnapshot {
        boot_id: "unknown-boot".to_string(),
        modes: snap.modes.clone(),
    };
    assert!(plan_snapshot_restore(&legacy, "unknown-boot").is_empty());

    let plan = plan_snapshot_restore(&snap, "boot-xyz");
    assert_eq!(
        plan,
        vec![
            (MODE_UP_THRESHOLD, 2),
            (MODE_EDGE_FILTER, 2),
            (MODE_GAME_MODE, 0),
        ]
    );

    let fb = fallback_reset_modes();
    assert_eq!(fb.len(), SNAPSHOT_MODES.len());
    assert_eq!(*fb.last().unwrap(), MODE_GAME_MODE);
    for m in SNAPSHOT_MODES {
        assert!(fb.contains(&m));
    }
}

#[test]
fn test_uclamp_strict_decimal_rejection() {
    for bad in ["-0.0", "+10", "+0", "1e1", "1E1", ".5", "5.", "1.2.3", "90.01"] {
        assert_eq!(
            sanitize_stock_uclamp(Some(bad), STOCK_TOP_APP_MIN),
            STOCK_TOP_APP_MIN,
            "expected '{}' to be rejected",
            bad
        );
    }
    for ok in ["0", "0.0", "0.00", "10.00", "20", "20.00"] {
        assert_eq!(sanitize_stock_uclamp(Some(ok), STOCK_TOP_APP_MIN), ok);
    }

    // Android 16 PowerHAL stock idle/interactive uclamp must not trigger false-positive reconcile,
    // while Extreme gaming values ("max" / 100.00 top-app, 50.00 foreground) stay flagged dirty.
    assert!(is_uclamp_value_clean("10.00", MAX_CLEAN_TOP_APP_UCLAMP));
    assert!(is_uclamp_value_clean("60.00\n", MAX_CLEAN_TOP_APP_UCLAMP));
    assert!(!is_uclamp_value_clean("max\n", MAX_CLEAN_TOP_APP_UCLAMP));
    assert!(!is_uclamp_value_clean("100.00", MAX_CLEAN_TOP_APP_UCLAMP));

    assert!(is_uclamp_value_clean("15.00", MAX_CLEAN_FG_UCLAMP));
    assert!(is_uclamp_value_clean("30.00\n", MAX_CLEAN_FG_UCLAMP));
    assert!(!is_uclamp_value_clean("50", MAX_CLEAN_FG_UCLAMP));
    assert!(!is_uclamp_value_clean("50.00", MAX_CLEAN_FG_UCLAMP));
    assert!(!is_uclamp_value_clean("max", MAX_CLEAN_FG_UCLAMP));
}

#[test]
fn test_jni_telemetry_snapshot_12_slot_encoding() {
    let empty = encode_telemetry_snapshot(&TelemetrySnapshot::default());
    assert_eq!(empty[0..8], [-1; 8]);
    assert_eq!(empty[8], i64::MIN);
    assert_eq!(empty[9..12], [-1; 3]);

    let full = TelemetrySnapshot {
        cpu_little_mhz: Some(2000),
        cpu_big_mhz: Some(2600),
        cpu_prime_mhz: Some(3000),
        gpu_mhz: Some(886),
        gpu_load_pct: Some(72),
        soc_temp_c: Some(45.678),
        bat_temp_c: Some(34.5),
        voltage_now_uv: Some(u64::MAX), // overflows i64 -> must map to -1, not wrap!
        current_now_ua: Some(-450_000),
        battery_pct: Some(84),
        charge_stop: Some(true),
        display_fps: Some(120),
    };
    let encoded = encode_telemetry_snapshot(&full);
    assert_eq!(encoded[0], 2000);
    assert_eq!(encoded[1], 2600);
    assert_eq!(encoded[2], 3000);
    assert_eq!(encoded[3], 886);
    assert_eq!(encoded[4], 72);
    assert_eq!(encoded[5], 45678);
    assert_eq!(encoded[6], 345);
    assert_eq!(encoded[7], -1);
    assert_eq!(encoded[8], -450_000);
    assert_eq!(encoded[9], 84);
    assert_eq!(encoded[10], 1);
    assert_eq!(encoded[11], 120);

    let nan_temps = TelemetrySnapshot {
        soc_temp_c: Some(f32::NAN),
        bat_temp_c: Some(f32::INFINITY),
        charge_stop: Some(false),
        ..Default::default()
    };
    let nan_enc = encode_telemetry_snapshot(&nan_temps);
    assert_eq!(nan_enc[5], -1);
    assert_eq!(nan_enc[6], -1);
    assert_eq!(nan_enc[10], 0);
}

#[test]
fn test_power_hysteresis_marker_persistence_and_reset() {
    let dir = temp_test_dir("power_hyst");
    let mut p1 = PowerController::with_state_dir(PowerSafetyConfig::default(), &dir);
    assert!(!p1.is_tripped());

    fs::write(p1.tripped_marker_path(), "1\n").unwrap();
    assert!(p1.is_tripped());

    let p2 = PowerController::with_state_dir(PowerSafetyConfig::default(), &dir);
    assert!(p2.is_tripped());

    p1.reset_hysteresis();
    assert!(!p1.is_tripped());
    assert!(!p2.is_tripped());

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_kernel_manager_thermal_bypass_marker_invalid_hz_and_write_if_exists() {
    let dir = temp_test_dir("km_flags");
    let mut km = KernelManager::with_state_dir(&dir);

    let bad_opts = TuningOptions {
        target_refresh_rate: Some(75),
        ..Default::default()
    };
    assert!(km.apply_profile(&bad_opts).is_err());
    assert!(!km.is_tuning_active());

    km.apply_extreme_mode().unwrap();
    assert!(km.is_tuning_active());
    assert!(km.is_thermal_bypass_active());

    km.apply_balanced_mode().unwrap();
    assert!(km.is_tuning_active());
    assert!(!km.is_thermal_bypass_active());

    km.restore_default_mode().unwrap();
    assert!(!km.is_tuning_active());
    assert!(!km.is_thermal_bypass_active());

    // Stale thermal_bypass.active from a prior boot does not falsely report active or trigger revert.
    fs::write(dir.join("thermal_bypass.active"), "previous-boot-id\n").unwrap();
    assert!(!km.is_thermal_bypass_active());
    assert!(!km.reconcile_startup_state(false).unwrap());
    assert!(!dir.join("thermal_bypass.active").exists());

    // write_if_exists skips missing files without creating them and truncates shorter writes.
    let missing = dir.join("does_not_exist");
    assert!(!write_if_exists(&missing.to_string_lossy(), "1\n").unwrap());
    assert!(!missing.exists());

    let existing = dir.join("node.txt");
    fs::write(&existing, "123456\n").unwrap();
    assert!(write_if_exists(&existing.to_string_lossy(), "0\n").unwrap());
    assert_eq!(fs::read_to_string(&existing).unwrap(), "0\n");

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_revert_emergency_script_resumes_thermal_daemons_after_kernel_nodes() {
    let dir = temp_test_dir("revert_script_order");
    let snap = KernelSnapshot::capture_clean_or_stock_table_in("boot-order", &dir);
    let script_path = KernelSnapshot::write_revert_script_with_snapshot(&dir, Some(&snap)).unwrap();
    let script = fs::read_to_string(&script_path).unwrap();

    let sigcont_idx = script
        .find("killall -CONT mi_thermald thermalloadalgod")
        .expect("revert script must resume thermal daemons");
    for marker in [
        "/proc/driver/thermal/clabcct",
        "/proc/ppm/policy_status",
        "/sys/kernel/fpsgo/fbt/thrm_limit_cpu",
        "/sys/kernel/fpsgo/fbt/down_throttle_enable",
        "/dev/cpuctl/top-app/cpu.uclamp.min",
        "/sys/class/power_supply/battery/input_suspend",
    ] {
        let marker_idx = script
            .rfind(marker)
            .unwrap_or_else(|| panic!("revert script missing {}", marker));
        assert!(
            sigcont_idx > marker_idx,
            "killall -CONT (at {}) must appear AFTER restoring {} (at {})",
            sigcont_idx,
            marker,
            marker_idx
        );
    }

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_dual_kernel_runtime_auto_probe_and_thermal_zones_max() {
    let dir = temp_test_dir("auto_probe");
    let missing = dir.join("missing_node");
    let present_a = dir.join("node_a");
    let present_b = dir.join("node_b");
    fs::write(&present_a, "42000\n").unwrap();
    fs::write(&present_b, "51000\n").unwrap();

    let missing_s = missing.to_string_lossy().into_owned();
    let present_a_s = present_a.to_string_lossy().into_owned();
    let present_b_s = present_b.to_string_lossy().into_owned();

    assert_eq!(
        probe_first_node(&[&missing_s, &present_a_s, &present_b_s]),
        Some(present_a_s.as_str())
    );
    assert_eq!(probe_first_node(&[&missing_s]), None);
    assert_eq!(
        read_first_node(&[&missing_s, &present_b_s]).unwrap().trim(),
        "51000"
    );
    assert!(read_first_node(&[&missing_s]).is_err());

    static MISSING_CACHE: OnceLock<Option<&'static str>> = OnceLock::new();
    assert_eq!(
        cached_first_node(
            &MISSING_CACHE,
            &["/nonexistent/agate/probe_a", "/nonexistent/agate/probe_b"]
        ),
        None
    );

    let cpu_zone = dir.join("cpu_temp");
    let ap_zone = dir.join("ap_temp");
    fs::write(&cpu_zone, "56500\n").unwrap();
    fs::write(&ap_zone, "49200\n").unwrap();
    let boot_id = KernelSnapshot::read_boot_id();
    fs::write(
        dir.join("thermal_zones.cache"),
        format!(
            "{}\n{}\n{}\n",
            boot_id,
            cpu_zone.to_string_lossy(),
            ap_zone.to_string_lossy()
        ),
    )
    .unwrap();
    let zones = ThermalZones::load_cached_or_discover(&dir);
    assert!((zones.max_soc_temp_c().unwrap() - 56.5).abs() < 0.01);

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_ppm_dual_kernel_policy_parser_and_lineage_revert_branch() {
    let oss_status = "\
[0] PPM_POLICY_PTPOD: enabled
[3] PPM_POLICY_PWR_THRO: enabled
[4] PPM_POLICY_THERMAL: disabled
[5] PPM_POLICY_DLPT: enabled
[6] PPM_POLICY_HARD_USER_LIMIT: enabled
";
    assert_eq!(
        parse_ppm_policy_indices(oss_status),
        (vec![3, 4, 5], Some(6))
    );

    let lineage_status = "\
[0] PPM_POLICY_PTPOD: enabled
[1] PPM_POLICY_PWR_THRO: enabled
[1] PPM_POLICY_PWR_THRO: duplicate
[2] PPM_POLICY_THERMAL: enabled
[3] PPM_POLICY_DLPT: enabled
[4] PPM_POLICY_LCM_OFF: enabled
[5] PPM_POLICY_SYS_BOOST: enabled
[6] PPM_POLICY_HICA: enabled
bad line without brackets
[not_int] PPM_POLICY_THERMAL: enabled
";
    assert_eq!(
        parse_ppm_policy_indices(lineage_status),
        (vec![1, 2, 3], None)
    );
    assert_eq!(parse_ppm_policy_indices(""), (Vec::new(), None));

    let _ = discover_cpufreq_policy_dirs();

    let dir = temp_test_dir("lineage_revert");
    let snap = KernelSnapshot::capture_clean_or_stock_table_in("boot-lineage", &dir);
    let script_path = KernelSnapshot::write_revert_script_with_snapshot(&dir, Some(&snap)).unwrap();
    let script = fs::read_to_string(&script_path).unwrap();
    assert!(script.contains("/sys/devices/system/cpu/cpufreq/policy*"));
    assert!(script.contains("PPM_POLICY_(PWR_THRO|THERMAL)"));
    assert!(script.contains("printf \"1 1\\n\""));
    assert!(script.contains("printf \"2 1\\n\""));
    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_thermal_sspm_prefix_clabcct_and_ged_var_dump_parsers() {
    assert_eq!(
        sanitize_sspm_value(Some("tscpu_sspm_thermal_throttle:0\n")),
        "0"
    );
    assert_eq!(
        sanitize_sspm_value(Some("tscpu_sspm_thermal_throttle:1\n")),
        "1"
    );
    assert_eq!(
        sanitize_sspm_value(Some("tscpu_sspm_thermal_throttle: 1")),
        "1"
    );
    assert_eq!(
        sanitize_sspm_value(Some("tscpu_sspm_thermal_throttle:99")),
        "0"
    );

    assert_eq!(
        parse_clabcct_target_mc("48000 1000 3000\nextra line"),
        Some(48000)
    );
    assert_eq!(parse_clabcct_target_mc("0 99000 1000"), Some(99000));
    assert_eq!(parse_clabcct_target_mc("0 9999 1000"), None);
    assert_eq!(parse_clabcct_target_mc(""), None);

    let dump = "idx: 1, freq: 720000, vgpu: 700000\ngpu_loading = 135\n";
    assert_eq!(parse_gpufreq_var_dump_freq_khz(dump), Some(720_000));
    assert_eq!(parse_gpufreq_var_dump_load_pct(dump), Some(100));
    assert_eq!(parse_gpufreq_var_dump_load_pct("gpu_loading: 0"), Some(0));
    assert_eq!(parse_gpufreq_var_dump_load_pct("no_load_field"), None);
    assert_eq!(parse_gpufreq_var_dump_freq_khz("freq: abc"), None);

    let _ = DisplayController::read_current_fps();
    let power = PowerController::default();
    let _ = power.is_supported();
    let _ = power.read_suspended_opt();
    let _ = power.read_voltage_now_uv();
    let _ = power.read_current_now_ua();
    let _ = power.read_battery_status();
}

#[test]
fn test_proc_check_helpers_and_cli_binary_contract() {
    assert!(is_cgroup_top_app("3:cpuset:/top-app\n"));
    assert!(is_cgroup_top_app("0::/uid_10200/top-app\n"));
    assert!(!is_cgroup_top_app("3:cpuset:/restricted\n"));

    let pkgs = vec!["com.game.alpha".to_string(), "com.game.beta".to_string()];
    assert_eq!(
        select_foreground_package(&[(0, false, Some(200)), (1, false, Some(0))], &pkgs).as_deref(),
        Some("com.game.beta")
    );
    assert_eq!(
        select_foreground_package(&[(0, true, Some(50)), (1, false, Some(-100))], &pkgs).as_deref(),
        Some("com.game.alpha")
    );

    let empty_res = scan_packages_status(&["   ".to_string(), "".to_string()]);
    assert_eq!(
        empty_res,
        ProcCheckResult {
            alive: Vec::new(),
            foreground: None
        }
    );
}

#[test]
fn test_fpsgo_is_stock_force_onoff_accepts_numeric_and_kernel_readback() {
    use gamespace_hardware::kernel::fpsgo::is_stock_force_onoff;
    for stock in ["2", "2\n", "free", "free\n", "FREE"] {
        assert!(is_stock_force_onoff(stock), "expected stock for {:?}", stock);
    }
    for dirty in ["0", "1", "force off", "force on", ""] {
        assert!(!is_stock_force_onoff(dirty), "expected non-stock for {:?}", dirty);
    }
}

#[test]
fn test_saturation_boost_tuning_options_validation_and_baseline_detection() {
    use gamespace_hardware::kernel::display::SATURATION_ACTIVE_NAME;

    let payload = r#"{
        "level": "BatterySaver",
        "thermal_bypass": false,
        "fpsgo_off": false,
        "charge_stop": false,
        "touch_boost": false,
        "touch_preset": {
            "name": "Default",
            "game_mode": false,
            "tap_sensitivity": 3,
            "follow_response": 3,
            "aim_sensitivity": 3,
            "tap_stability": 3,
            "edge_filter": 0,
            "panel_orientation": 1
        },
        "target_refresh_rate": null,
        "saturation_boost": 1.45
    }"#;
    let opts: TuningOptions = serde_json::from_str(payload).unwrap();
    assert!((opts.saturation_boost.unwrap() - 1.45).abs() < 1e-4);

    let dir = temp_test_dir("km_sat");
    let mut km = KernelManager::with_state_dir(&dir);

    for bad in [0.5, 2.5, f32::NAN, f32::INFINITY] {
        let bad_opts = TuningOptions {
            saturation_boost: Some(bad),
            ..Default::default()
        };
        assert!(km.apply_profile(&bad_opts).is_err());
        assert!(!km.is_tuning_active());
    }

    assert!(!DisplayController::has_saturation_baseline(&dir));
    fs::write(dir.join(SATURATION_ACTIVE_NAME), "1.45\n").unwrap();
    assert!(DisplayController::has_saturation_baseline(&dir));
    // Active game skips reconcile even if saturation marker is present
    assert!(!km.reconcile_startup_state(true).unwrap());

    let _ = fs::remove_dir_all(dir);
}
