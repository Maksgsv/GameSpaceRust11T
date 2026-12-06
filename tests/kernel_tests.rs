use gamespace_agate::guard::daemon::{GuardConfig, WatchdogDaemon};
use gamespace_agate::kernel::display::{
    parse_baseline_action, BaselineRestoreAction, DisplayController, UNSET_SENTINEL,
};
use gamespace_agate::kernel::fpsgo::{
    FPSGO_FORCE_OFF, FPSGO_FREE, STOCK_FBT_THRM_LIMIT_CPU, STOCK_GPU_BLOCK_BOOST,
};
use gamespace_agate::kernel::io::{
    cmdline_matches_cli_subcommand, parse_battery_temp_c, parse_thermal_zone_temp_c,
    write_atomic_secure,
};
use gamespace_agate::kernel::power::{
    evaluate_charge_stop_safety, parse_battery_capacity, ChargeStopSafetyAction, PowerController,
    PowerSafetyConfig, INPUT_SUSPEND_NODE,
};
use gamespace_agate::kernel::snapshot::{KernelSnapshot, NodeEntry};
use gamespace_agate::kernel::thermal::{
    BYPASS_CLABCCT, BYPASS_CLABCCT_LCMOFF, BYPASS_CLBCCT, STOCK_CLABCCT, STOCK_CLABCCT_LCMOFF,
    STOCK_CLBCCT,
};
use gamespace_agate::kernel::touch::{
    TouchPreset, IOCTL_GET_CUR_VALUE, IOCTL_RESET_MODE, IOCTL_SET_CUR_VALUE,
};
use gamespace_agate::kernel::uclamp::{sanitize_stock_uclamp, STOCK_FG_MIN, STOCK_TOP_APP_MIN};
use gamespace_agate::kernel::uinput::parse_command_line;
use gamespace_agate::{KernelManager, PerformanceLevel, TuningOptions};

use std::fs;
use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};

fn temp_test_dir(tag: &str) -> PathBuf {
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap()
        .as_nanos();
    let dir = std::env::temp_dir().join(format!("gamespace_rust_test_{}_{}", tag, nanos));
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
    let snap = KernelSnapshot::capture_clean_or_stock_table("boot-abc-123");
    assert_eq!(snap.top_app_uclamp_min, STOCK_TOP_APP_MIN);
    assert_eq!(snap.fg_uclamp_min, STOCK_FG_MIN);

    snap.save_to_dir(&dir).unwrap();
    let script = KernelSnapshot::write_revert_script(&dir).unwrap();
    let script_text = fs::read_to_string(script).unwrap();

    assert!(script_text.contains("killall -CONT mi_thermald thermalloadalgod"));
    assert!(script_text.contains("clbcct"));
    assert!(script_text.contains("0 1000 500 0"));
    assert!(script_text.contains("48000 1000 3000 10000 3000 200"));
    assert!(script_text.contains("thrm_limit_cpu"));
    assert!(script_text.contains("settings delete system min_refresh_rate"));
    assert!(script_text.contains("display_peak_rr.baseline:peak_refresh_rate"));
    assert!(script_text.contains("display_user_rr.baseline:user_refresh_rate"));
    assert!(script_text.contains("display_extreme_rr.baseline:extreme_refresh_rate"));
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
    use gamespace_agate::kernel::io::cmdline_matches_package;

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
fn test_charge_stop_safety_evaluator_fails_closed_on_missing_capacity_and_temp() {
    let cfg = PowerSafetyConfig::default();

    assert_eq!(
        evaluate_charge_stop_safety(true, false, None, Some(35.0), &cfg),
        ChargeStopSafetyAction::TripSafetyAndRestore
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(60), None, &cfg),
        ChargeStopSafetyAction::TripSafetyAndRestore
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(60), Some(f32::NAN), &cfg),
        ChargeStopSafetyAction::TripSafetyAndRestore
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(20), Some(35.0), &cfg),
        ChargeStopSafetyAction::TripFloorAndRestore
    );
    assert_eq!(
        evaluate_charge_stop_safety(true, false, Some(60), Some(48.0), &cfg),
        ChargeStopSafetyAction::TripSafetyAndRestore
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
    assert_eq!(sanitize_stock_uclamp(Some("80.0"), STOCK_TOP_APP_MIN), STOCK_TOP_APP_MIN);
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
}
