use gamespace_agate::config::settings::{AppConfig, GameProfile};
use gamespace_agate::detector::monitor::GameDetector;
use gamespace_agate::guard::daemon::{GuardConfig, WatchdogDaemon};
use gamespace_agate::kernel::fpsgo::{
    FPSGO_FORCE_OFF, FPSGO_FREE, STOCK_FBT_THRM_LIMIT_CPU, STOCK_GPU_BLOCK_BOOST,
};
use gamespace_agate::kernel::io::{parse_battery_temp_c, parse_thermal_zone_temp_c};
use gamespace_agate::kernel::snapshot::KernelSnapshot;
use gamespace_agate::kernel::thermal::{
    BYPASS_CLABCCT, BYPASS_CLABCCT_LCMOFF, BYPASS_CLBCCT, STOCK_CLABCCT, STOCK_CLABCCT_LCMOFF,
    STOCK_CLBCCT,
};
use gamespace_agate::kernel::touch::{
    TouchPreset, IOCTL_GET_CUR_VALUE, IOCTL_RESET_MODE, IOCTL_SET_CUR_VALUE,
};
use gamespace_agate::kernel::uclamp::{STOCK_FG_MIN, STOCK_TOP_APP_MIN};
use gamespace_agate::KernelManager;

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
    // Previously raw <= 200.0 returned raw unscaled (e.g. 195 -> 195.0C!).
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
    // mtk_cooler_bcct.c: clbcct uses -1 for unlimited
    assert_eq!(BYPASS_CLBCCT, "0 -1 -1 -1");
    assert_eq!(STOCK_CLBCCT, "0 1000 500 0");

    // clabcct requires >= 6 integers
    for payload in [BYPASS_CLABCCT, STOCK_CLABCCT] {
        let tokens: Vec<i64> = payload
            .split_whitespace()
            .map(|t| t.parse::<i64>().expect("clabcct token must parse as i64"))
            .collect();
        assert!(tokens.len() >= 6, "clabcct needs >= 6 ints");
    }

    // clabcct_lcmoff requires >= 7 integers
    for payload in [BYPASS_CLABCCT_LCMOFF, STOCK_CLABCCT_LCMOFF] {
        let tokens: Vec<i64> = payload
            .split_whitespace()
            .map(|t| t.parse::<i64>().expect("clabcct_lcmoff token must parse as i64"))
            .collect();
        assert!(tokens.len() >= 7, "clabcct_lcmoff needs >= 7 ints");
    }

    // thermal_aware.c: -1 disables CPU thermal limiting (0 enables it!)
    assert_eq!(STOCK_FBT_THRM_LIMIT_CPU, "-1");
    assert_eq!(STOCK_GPU_BLOCK_BOOST, "-1");
    assert_eq!(FPSGO_FORCE_OFF, "0");
    assert_eq!(FPSGO_FREE, "2");
}

#[test]
fn test_xiaomi_touch_ioctl_numbers_and_clamping() {
    assert_eq!(IOCTL_SET_CUR_VALUE, 0xC400_5400);
    assert_eq!(IOCTL_GET_CUR_VALUE, 0xC400_5401);
    assert_eq!(IOCTL_RESET_MODE, 0xC400_5406);

    let over = TouchPreset {
        name: "Invalid".into(),
        game_mode: true,
        tap_sensitivity: 99,
        follow_response: -4,
        aim_sensitivity: 10,
        tap_stability: 0,
        edge_filter: 99,
        report_rate_boost: true,
    }
    .clamped();

    assert_eq!(over.tap_sensitivity, 5);
    assert_eq!(over.follow_response, 1);
    assert_eq!(over.aim_sensitivity, 5);
    assert_eq!(over.tap_stability, 1);
    assert_eq!(over.edge_filter, 3);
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
    assert!(script_text.contains("chmod 660"));
    assert!(script_text.contains("chown 1000:1000"));

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_config_starts_empty_without_dummy_games() {
    let cfg = AppConfig::new();
    assert!(cfg.profiles.is_empty(), "Default config must not inject dummy games");
    assert_eq!(cfg.battery_floor_percent, 20);

    let dir = temp_test_dir("cfg");
    let path = dir.join("config.json");
    let mut saved = AppConfig::new();
    saved.add_or_update_profile(GameProfile::default_for_package("com.example.game", "Example Game"));
    saved.save(&path).unwrap();

    let loaded = AppConfig::load_or_create(&path).unwrap();
    assert_eq!(loaded.profiles.len(), 1);
    let prof = loaded.profiles.get("com.example.game").unwrap();
    assert!(prof.is_added_to_library);
    assert!(prof.thermal_bypass_enabled);
    assert!(prof.charge_stop_enabled);

    let _ = fs::remove_dir_all(dir);
}

#[test]
fn test_detector_transient_packages_and_watchdog_files() {
    assert!(GameDetector::is_transient_package("com.agate.gamebooster"));
    assert!(GameDetector::is_transient_package("com.android.systemui"));
    assert!(!GameDetector::is_transient_package("com.example.game"));

    let dir = temp_test_dir("guard");
    let km = KernelManager::with_state_dir(&dir);
    let mut detector = GameDetector::new(AppConfig::new(), km);
    // Transient package with no game leaves active_game = None
    detector.on_window_state_changed("com.agate.gamebooster").unwrap();
    assert!(detector.active_game.is_none());

    WatchdogDaemon::touch_heartbeat(&dir).unwrap();
    let hb = fs::read_to_string(WatchdogDaemon::heartbeat_path(&dir)).unwrap();
    assert!(hb.trim().parse::<u64>().unwrap() > 0);

    WatchdogDaemon::request_stop(&dir).unwrap();
    assert!(WatchdogDaemon::stop_path(&dir).exists());

    // Corrupted low thermal thresholds must be clamped to safe Dimensity 1200 operating floor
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
