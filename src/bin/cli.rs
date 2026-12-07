use std::env;
use std::io::Write;
use std::path::Path;
use std::process;

use serde::Serialize;

use gamespace_agate::guard::daemon::{GuardConfig, WatchdogDaemon};
use gamespace_agate::kernel::display::DisplayController;
use gamespace_agate::kernel::fpsgo::FpsgoController;
use gamespace_agate::kernel::io::{is_cli_subcommand_pid_alive, read_node};
use gamespace_agate::kernel::ppm::PpmController;
use gamespace_agate::kernel::snapshot::{KernelSnapshot, DEFAULT_AGATE_DIR};
use gamespace_agate::kernel::thermal::ThermalController;
use gamespace_agate::kernel::touch::{is_valid_query_mode, TouchPreset};
use gamespace_agate::kernel::uclamp::UclampManager;
use gamespace_agate::kernel::uinput::{
    run_uinput_daemon, DEFAULT_PANEL_HEIGHT, DEFAULT_PANEL_WIDTH,
};
use gamespace_agate::{GameSpaceError, KernelManager, PerformanceLevel, Result, TuningOptions};

const CLI_VERSION: &str = env!("CARGO_PKG_VERSION");

fn init_logging(tag: &'static str) {
    #[cfg(target_os = "android")]
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag(tag),
    );
    #[cfg(not(target_os = "android"))]
    let _ = tag;
}

fn parse_bool_flag(s: &str) -> bool {
    let t = s.trim();
    t == "1"
        || t.eq_ignore_ascii_case("true")
        || t.eq_ignore_ascii_case("on")
        || t.eq_ignore_ascii_case("yes")
}

fn parse_optional_refresh_rate(raw: Option<&String>) -> Result<Option<u32>> {
    let Some(s) = raw.map(|v| v.trim()).filter(|v| !v.is_empty()) else {
        return Ok(None);
    };
    let hz = s.parse::<u32>().map_err(|_| {
        GameSpaceError::InvalidConfiguration(format!("Invalid refresh rate: '{}'", s))
    })?;
    if hz == 0 {
        return Ok(None);
    }
    if !matches!(hz, 60 | 90 | 120) {
        return Err(GameSpaceError::InvalidConfiguration(format!(
            "Unsupported refresh rate {} Hz (supported: 60, 90, 120, or 0 for adaptive)",
            hz
        )));
    }
    Ok(Some(hz))
}

fn parse_optional_floor_u8(raw: Option<&String>) -> Result<Option<u8>> {
    let Some(s) = raw.map(|v| v.trim()).filter(|v| !v.is_empty()) else {
        return Ok(None);
    };
    let floor = s.parse::<u8>().map_err(|_| {
        GameSpaceError::InvalidConfiguration(format!(
            "Invalid battery floor '{}': expected integer 0..=100",
            s
        ))
    })?;
    if floor > 100 {
        return Err(GameSpaceError::InvalidConfiguration(format!(
            "Battery floor {} out of range (expected 0..=100)",
            floor
        )));
    }
    Ok(Some(floor))
}

fn parse_optional_bat_max(raw: Option<&String>) -> Result<Option<f32>> {
    let Some(s) = raw.map(|v| v.trim()).filter(|v| !v.is_empty()) else {
        return Ok(None);
    };
    let temp = s.parse::<f32>().map_err(|_| {
        GameSpaceError::InvalidConfiguration(format!("Invalid max battery temp '{}'", s))
    })?;
    if !temp.is_finite() {
        return Err(GameSpaceError::InvalidConfiguration(format!(
            "Non-finite max battery temp '{}'",
            s
        )));
    }
    Ok(Some(temp))
}

fn print_usage<W: Write>(out: &mut W) {
    let _ = writeln!(out, "GameSpace Kernel CLI (agate) {}", CLI_VERSION);
    let _ = writeln!(out, "Commands:");
    let _ = writeln!(
        out,
        "  extreme                               Apply full Extreme Performance Mode"
    );
    let _ = writeln!(
        out,
        "  balanced                              Apply Balanced Gaming Mode"
    );
    let _ = writeln!(
        out,
        "  apply <level> <therm 0/1> <fpsgo_off 0/1> <chg_stop 0/1> <touch 0/1> [hz]"
    );
    let _ = writeln!(
        out,
        "  apply-json <json>                     Apply full TuningOptions JSON"
    );
    let _ = writeln!(
        out,
        "  snapshot                              Capture or verify current-boot baseline snapshot"
    );
    let _ = writeln!(
        out,
        "  restore                               Restore full stock kernel defaults"
    );
    let _ = writeln!(
        out,
        "  reconcile <active_game 0/1>           Clean dirty boot/crash state unless game active"
    );
    let _ = writeln!(
        out,
        "  thermal <on|off>                      Toggle thermal bypass cleanly (snapshot-guarded)"
    );
    let _ = writeln!(
        out,
        "  fpsgo <off|balanced|restore>          Configure FPSGO frame pacing engine"
    );
    let _ = writeln!(
        out,
        "  ppm <extreme|balanced|unthrottle|restore> [thermal_bypass 0/1]  Configure CPU PPM"
    );
    let _ = writeln!(
        out,
        "  uclamp <extreme|balanced|restore>     Configure EAS uclamp top-app/foreground floors"
    );
    let _ = writeln!(
        out,
        "  charge-stop <on|off> [floor] [bat_max] Toggle Charge-Stop Thermal Protection"
    );
    let _ = writeln!(
        out,
        "  touch apply <game> <tap> <follow> <aim> <stab> <edge> [orientation]"
    );
    let _ = writeln!(
        out,
        "  touch orientation <0..3>              Set panel orientation (0=port, 1/3=land)"
    );
    let _ = writeln!(
        out,
        "  touch reset                           Restore stock panel touch modes"
    );
    let _ = writeln!(
        out,
        "  touch get <mode>                      Read live panel touch mode via ioctl"
    );
    let _ = writeln!(
        out,
        "  refresh <hz|restore>                  Set refresh rate lock or restore stock adaptive"
    );
    let _ = writeln!(
        out,
        "  guard <heartbeat|stop>                Manage watchdog heartbeat or stop signal"
    );
    let _ = writeln!(
        out,
        "  guard-daemon [pid floor bat soc]      Run detached watchdog safety daemon"
    );
    let _ = writeln!(
        out,
        "  uinput-daemon [width height]          Run persistent virtual multi-touch daemon"
    );
    let _ = writeln!(
        out,
        "  status [--json]                       Print live kernel and telemetry readout"
    );
    let _ = writeln!(
        out,
        "  --version, -V                         Print CLI version"
    );
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CliStatusJson {
    soc_temp_c: Option<f32>,
    bat_temp_c: Option<f32>,
    battery_pct: Option<u8>,
    battery_status: String,
    current_now_ua: Option<i64>,
    voltage_now_uv: Option<u64>,
    charge_stop: bool,
    cpu_little_mhz: Option<u64>,
    cpu_big_mhz: Option<u64>,
    cpu_prime_mhz: Option<u64>,
    gpu_mhz: Option<u64>,
    gpu_load_pct: Option<u64>,
    display_fps: Option<u64>,
    uclamp_top_app_min: String,
    fpsgo_enable: String,
    thrm_limit_cpu: String,
    tuning_active: bool,
    thermal_bypass_active: bool,
    guard_pid: Option<i32>,
}

fn cmd_status<W: Write>(km: &mut KernelManager, as_json: bool, out: &mut W) -> Result<()> {
    let snap = km.read_telemetry_snapshot();
    let soc_temp = snap.soc_temp_c;
    let bat_temp = snap.bat_temp_c;
    let cap = snap.battery_pct;
    let bat_status = km
        .power
        .read_battery_status()
        .unwrap_or_else(|_| "Unknown".into());
    let current_ua = snap.current_now_ua;
    let voltage_uv = snap.voltage_now_uv;
    let input_suspend = snap.charge_stop.unwrap_or(false);
    let cpu_little_mhz = snap.cpu_little_mhz;
    let cpu_big_mhz = snap.cpu_big_mhz;
    let cpu_prime_mhz = snap.cpu_prime_mhz;
    let gpu_mhz = snap.gpu_mhz;
    let gpu_load_pct = snap.gpu_load_pct;
    let display_fps = snap.display_fps;
    let uclamp_top = read_node("/dev/cpuctl/top-app/cpu.uclamp.min")
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|_| "N/A".into());
    let fpsgo_en = read_node("/sys/kernel/fpsgo/common/fpsgo_enable")
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|_| "N/A".into());
    let thrm_lim_cpu = read_node("/sys/kernel/fpsgo/fbt/thrm_limit_cpu")
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|_| "N/A".into());
    let tuning_active = km.is_tuning_active();
    let thermal_bypass_active = km.is_thermal_bypass_active();
    let guard_pid_path = WatchdogDaemon::pid_path(km.state_dir());
    let guard_pid = std::fs::read_to_string(guard_pid_path)
        .ok()
        .and_then(|s| s.trim().parse::<i32>().ok())
        .filter(|&pid| is_cli_subcommand_pid_alive(pid, "guard-daemon"));

    if as_json {
        let payload = CliStatusJson {
            soc_temp_c: soc_temp.map(|v| (v * 10.0).round() / 10.0),
            bat_temp_c: bat_temp.map(|v| (v * 10.0).round() / 10.0),
            battery_pct: cap,
            battery_status: bat_status,
            current_now_ua: current_ua,
            voltage_now_uv: voltage_uv,
            charge_stop: input_suspend,
            cpu_little_mhz,
            cpu_big_mhz,
            cpu_prime_mhz,
            gpu_mhz,
            gpu_load_pct,
            display_fps,
            uclamp_top_app_min: uclamp_top,
            fpsgo_enable: fpsgo_en,
            thrm_limit_cpu: thrm_lim_cpu,
            tuning_active,
            thermal_bypass_active,
            guard_pid,
        };
        let json = serde_json::to_string(&payload)?;
        writeln!(out, "{}", json).map_err(|e| GameSpaceError::KernelIo("stdout".into(), e))?;
        return Ok(());
    }

    let _ = writeln!(out, "GameSpace Kernel Status (agate):");
    let _ = writeln!(
        out,
        "  SoC Max Temp    : {}",
        soc_temp
            .map(|t| format!("{:.1} C", t))
            .unwrap_or_else(|| "Unavailable".into())
    );
    let _ = writeln!(
        out,
        "  Battery         : {} ({:.1} C, status={}, current={} uA)",
        cap.map(|c| format!("{}%", c))
            .unwrap_or_else(|| "N/A".into()),
        bat_temp.unwrap_or(-1.0),
        bat_status,
        current_ua.unwrap_or(0)
    );
    let _ = writeln!(
        out,
        "  Charge-Stop     : {}",
        if input_suspend { "ACTIVE" } else { "OFF" }
    );
    let _ = writeln!(out, "  top-app uclamp  : {}", uclamp_top);
    let _ = writeln!(
        out,
        "  FPSGO enable    : {} (thrm_limit_cpu={})",
        fpsgo_en, thrm_lim_cpu
    );
    let _ = writeln!(out, "  Tuning Active   : {}", tuning_active);
    let _ = writeln!(out, "  Thermal Bypass  : {}", thermal_bypass_active);
    let _ = writeln!(out, "  Guard PID       : {:?}", guard_pid);
    Ok(())
}

fn run_in_dir<W: Write>(args: &[String], state_dir: &Path, out: &mut W) -> Result<()> {
    if args.len() < 2 {
        print_usage(out);
        return Ok(());
    }

    match args[1].as_str() {
        "--version" | "-V" => {
            writeln!(out, "gamespace_cli {}", CLI_VERSION)
                .map_err(|e| GameSpaceError::KernelIo("stdout".into(), e))?;
            return Ok(());
        }
        "-h" | "--help" | "help" => {
            print_usage(out);
            return Ok(());
        }
        _ => {}
    }

    let mut km = KernelManager::with_state_dir(state_dir);

    match args[1].as_str() {
        "extreme" => km.apply_extreme_mode()?,
        "balanced" => km.apply_balanced_mode()?,
        "snapshot" => km.ensure_snapshot()?,
        "restore" => km.restore_default_mode()?,
        "reconcile" => {
            let active = args.get(2).map(|s| parse_bool_flag(s)).unwrap_or(false);
            let reverted = km.reconcile_startup_state(active)?;
            writeln!(out, "{{\"reverted\":{}}}", reverted)
                .map_err(|e| GameSpaceError::KernelIo("stdout".into(), e))?;
        }
        "apply-json" => {
            let json = args
                .get(2)
                .ok_or_else(|| GameSpaceError::InvalidConfiguration("Missing JSON argument".into()))?;
            let opts: TuningOptions = serde_json::from_str(json)?;
            km.apply_profile(&opts)?;
        }
        "apply" => {
            let level = match args.get(2).map(String::as_str).unwrap_or("extreme") {
                "extreme" => PerformanceLevel::Extreme,
                "balanced" => PerformanceLevel::Balanced,
                "battery_saver" | "powersave" => PerformanceLevel::BatterySaver,
                other => {
                    return Err(GameSpaceError::InvalidConfiguration(format!(
                        "Unknown performance level: {}",
                        other
                    )));
                }
            };
            let thermal_bypass = args.get(3).map(|s| parse_bool_flag(s)).unwrap_or(true);
            let fpsgo_off = args.get(4).map(|s| parse_bool_flag(s)).unwrap_or(true);
            let charge_stop = args.get(5).map(|s| parse_bool_flag(s)).unwrap_or(true);
            let touch_boost = args.get(6).map(|s| parse_bool_flag(s)).unwrap_or(true);
            let target_refresh_rate = parse_optional_refresh_rate(args.get(7))?;

            let opts = TuningOptions {
                level,
                thermal_bypass,
                fpsgo_off,
                charge_stop,
                touch_boost,
                touch_preset: TouchPreset::default(),
                target_refresh_rate,
                battery_floor_percent: None,
                max_battery_temp_c: None,
            };
            km.apply_profile(&opts)?;
        }
        "thermal" => {
            let mode = args.get(2).map(String::as_str).unwrap_or("");
            match mode {
                "on" | "bypass" => {
                    km.ensure_snapshot()?;
                    let sspm = km.snapshot_sspm_stock();
                    km.mark_tuning_active(true);
                    ThermalController::disable_thermal_throttling_with_sspm(sspm.as_deref())?;
                    km.mark_thermal_bypass_active(true);
                }
                "off" | "restore" => {
                    let sspm = KernelSnapshot::load_existing_for_current_boot(km.state_dir())
                        .map(|s| s.sspm_thermal_throttle_value().to_string());
                    ThermalController::restore_thermal_defaults_with_sspm(sspm.as_deref())?;
                    km.mark_thermal_bypass_active(false);
                }
                _ => {
                    return Err(GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli thermal <on|off>".into(),
                    ));
                }
            }
        }
        "fpsgo" => {
            let mode = args.get(2).map(String::as_str).unwrap_or("");
            match mode {
                "off" | "disable" => {
                    km.ensure_snapshot()?;
                    km.mark_tuning_active(true);
                    FpsgoController::disable_throttling()?;
                }
                "balanced" => {
                    km.ensure_snapshot()?;
                    km.mark_tuning_active(true);
                    FpsgoController::apply_balanced()?;
                }
                "restore" => FpsgoController::restore_defaults()?,
                _ => {
                    return Err(GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli fpsgo <off|balanced|restore>".into(),
                    ));
                }
            }
        }
        "ppm" => {
            let mode = args.get(2).map(String::as_str).unwrap_or("");
            let thermal_bypass = args.get(3).map(|s| parse_bool_flag(s)).unwrap_or(false);
            match mode {
                "extreme" | "lock" => {
                    km.ensure_snapshot()?;
                    km.mark_tuning_active(true);
                    PpmController::lock_max_frequencies_with_thermal_bypass(thermal_bypass)?;
                }
                "balanced" => {
                    km.ensure_snapshot()?;
                    km.mark_tuning_active(true);
                    PpmController::apply_balanced_frequencies_with_thermal_bypass(thermal_bypass)?;
                }
                "unthrottle" => {
                    km.ensure_snapshot()?;
                    km.mark_tuning_active(true);
                    PpmController::disable_throttling_policies_only()?;
                }
                "restore" => PpmController::restore_default_governor()?,
                _ => {
                    return Err(GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli ppm <extreme|balanced|unthrottle|restore>".into(),
                    ));
                }
            }
        }
        "uclamp" => {
            let mode = args.get(2).map(String::as_str).unwrap_or("");
            match mode {
                "extreme" => {
                    km.ensure_snapshot()?;
                    km.mark_tuning_active(true);
                    UclampManager::apply_gaming_mode()?;
                }
                "balanced" => {
                    km.ensure_snapshot()?;
                    km.mark_tuning_active(true);
                    UclampManager::apply_balanced_mode()?;
                }
                "restore" => {
                    let snap = KernelSnapshot::load_existing_for_current_boot(km.state_dir());
                    let (top_min, fg_min) = snap
                        .as_ref()
                        .map(|s| {
                            (
                                Some(s.top_app_uclamp_min.as_str()),
                                Some(s.fg_uclamp_min.as_str()),
                            )
                        })
                        .unwrap_or((None, None));
                    UclampManager::restore_stock(top_min, fg_min)?;
                }
                _ => {
                    return Err(GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli uclamp <extreme|balanced|restore>".into(),
                    ));
                }
            }
        }
        "charge-stop" => {
            let mode = args.get(2).map(String::as_str).unwrap_or("");
            match mode {
                "on" => {
                    let floor = parse_optional_floor_u8(args.get(3))?;
                    let bat_max = parse_optional_bat_max(args.get(4))?;
                    km.ensure_snapshot()?;
                    km.power.update_safety_config(floor, bat_max);
                    let engaged = km.power.enable_charge_stop()?;
                    if engaged {
                        km.mark_tuning_active(true);
                    }
                    writeln!(out, "{{\"engaged\":{}}}", engaged)
                        .map_err(|e| GameSpaceError::KernelIo("stdout".into(), e))?;
                }
                "off" => km.power.disable_charge_stop()?,
                _ => {
                    return Err(GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli charge-stop <on|off> [floor] [bat_max]".into(),
                    ));
                }
            }
        }
        "touch" => {
            let sub = args.get(2).map(String::as_str).unwrap_or("");
            match sub {
                "apply" => {
                    if args.len() < 9 {
                        return Err(GameSpaceError::InvalidConfiguration(
                            "Usage: gamespace_cli touch apply <game 0/1> <tap 1..5> <follow 1..5> <aim 1..5> <stab 1..5> <edge 0..3> [orientation 0..3]".into(),
                        ));
                    }
                    let parse_i32 = |s: &str, name: &str| -> Result<i32> {
                        s.parse::<i32>().map_err(|_| {
                            GameSpaceError::InvalidConfiguration(format!(
                                "Invalid {} value: '{}'",
                                name, s
                            ))
                        })
                    };
                    let panel_orientation = match args.get(9) {
                        Some(s) => parse_i32(s, "orientation")?,
                        None => 1,
                    };
                    let preset = TouchPreset {
                        name: "Custom".into(),
                        game_mode: parse_bool_flag(&args[3]),
                        tap_sensitivity: parse_i32(&args[4], "tap")?,
                        follow_response: parse_i32(&args[5], "follow")?,
                        aim_sensitivity: parse_i32(&args[6], "aim")?,
                        tap_stability: parse_i32(&args[7], "stab")?,
                        edge_filter: parse_i32(&args[8], "edge")?,
                        panel_orientation,
                    };
                    km.ensure_snapshot()?;
                    km.touch.apply_preset(preset)?;
                    km.mark_tuning_active(true);
                }
                "orientation" => {
                    let orient: i32 = args
                        .get(3)
                        .and_then(|s| s.parse().ok())
                        .ok_or_else(|| {
                            GameSpaceError::InvalidConfiguration(
                                "Usage: gamespace_cli touch orientation <0..3>".into(),
                            )
                        })?;
                    km.ensure_snapshot()?;
                    km.touch.set_panel_orientation(orient)?;
                    km.mark_tuning_active(true);
                }
                "reset" | "restore" => km.touch.restore_stock()?,
                "get" => {
                    let mode: i32 = args
                        .get(3)
                        .and_then(|s| s.parse().ok())
                        .ok_or_else(|| {
                            GameSpaceError::InvalidConfiguration(
                                "Usage: gamespace_cli touch get <mode_int>".into(),
                            )
                        })?;
                    if !is_valid_query_mode(mode) {
                        return Err(GameSpaceError::InvalidConfiguration(format!(
                            "Invalid touch mode: {} (allowed: 0, 1, 2, 3, 4, 5, 7, 8)",
                            mode
                        )));
                    }
                    let val = km.touch.get_mode(mode)?;
                    writeln!(out, "{{\"mode\":{},\"value\":{}}}", mode, val)
                        .map_err(|e| GameSpaceError::KernelIo("stdout".into(), e))?;
                }
                _ => {
                    return Err(GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli touch <apply|orientation|reset|get> ...".into(),
                    ));
                }
            }
        }
        "refresh" => {
            let sub = args.get(2).map(String::as_str).unwrap_or("restore");
            if sub == "restore" || sub == "default" {
                DisplayController::restore_default_refresh_rate_in(km.state_dir())?;
            } else {
                let hz = sub.parse::<u32>().map_err(|_| {
                    GameSpaceError::InvalidConfiguration(format!("Invalid refresh rate: {}", sub))
                })?;
                DisplayController::apply_refresh_rate_in(hz, km.state_dir())?;
                km.mark_tuning_active(true);
            }
        }
        "guard" => {
            let sub = args.get(2).map(String::as_str).unwrap_or("");
            match sub {
                "heartbeat" => WatchdogDaemon::touch_heartbeat(km.state_dir())?,
                "stop" => WatchdogDaemon::request_stop(km.state_dir())?,
                _ => {
                    return Err(GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli guard <heartbeat|stop>".into(),
                    ));
                }
            }
        }
        "status" => {
            let as_json = args.get(2).map(String::as_str) == Some("--json");
            cmd_status(&mut km, as_json, out)?;
        }
        unknown => {
            return Err(GameSpaceError::InvalidConfiguration(format!(
                "Unknown command '{}'",
                unknown
            )));
        }
    }

    Ok(())
}

fn run(args: &[String]) -> Result<()> {
    let mut stdout = std::io::stdout();
    run_in_dir(args, Path::new(DEFAULT_AGATE_DIR), &mut stdout)
}

fn run_guard_daemon(daemon_args: &[String]) -> ! {
    init_logging("GameSpaceGuard");
    let cfg = GuardConfig::from_args(daemon_args);
    let mut daemon = WatchdogDaemon::new(cfg);
    if let Err(e) = daemon.run() {
        log::error!("Watchdog daemon terminated with error: {}", e);
        process::exit(1);
    }
    process::exit(0);
}

fn main() {
    let args: Vec<String> = env::args().collect();
    let prog_name = args
        .first()
        .and_then(|p| Path::new(p).file_name())
        .and_then(|s| s.to_str())
        .unwrap_or("");

    if prog_name == "gamespace_guard" {
        run_guard_daemon(args.get(1..).unwrap_or(&[]));
    }
    if args.get(1).map(String::as_str) == Some("guard-daemon") {
        run_guard_daemon(args.get(2..).unwrap_or(&[]));
    }
    if args.get(1).map(String::as_str) == Some("uinput-daemon") {
        init_logging("GameSpaceUinput");
        let w = args
            .get(2)
            .and_then(|s| s.parse::<i32>().ok())
            .filter(|&v| v > 0)
            .unwrap_or(DEFAULT_PANEL_WIDTH);
        let h = args
            .get(3)
            .and_then(|s| s.parse::<i32>().ok())
            .filter(|&v| v > 0)
            .unwrap_or(DEFAULT_PANEL_HEIGHT);
        if let Err(e) = run_uinput_daemon(w, h) {
            eprintln!("uinput-daemon error: {}", e);
            process::exit(1);
        }
        process::exit(0);
    }

    init_logging("GameSpaceCLI");
    if let Err(e) = run(&args) {
        eprintln!("Error: {}", e);
        process::exit(1);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    static CLI_TEST_SEQ: AtomicU64 = AtomicU64::new(0);

    fn temp_cli_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "gamespace_cli_test_{}_{}_{}",
            tag,
            std::process::id(),
            CLI_TEST_SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn s_args(items: &[&str]) -> Vec<String> {
        items.iter().map(|s| (*s).to_string()).collect()
    }

    #[test]
    fn test_version_flags_and_case_insensitive_bool() {
        let dir = temp_cli_dir("ver");
        for flag in ["--version", "-V"] {
            let mut buf = Vec::new();
            run_in_dir(&s_args(&["gamespace_cli", flag]), &dir, &mut buf).unwrap();
            let text = String::from_utf8(buf).unwrap();
            assert_eq!(text.trim(), format!("gamespace_cli {}", CLI_VERSION));
        }

        assert!(parse_bool_flag("TRUE"));
        assert!(parse_bool_flag("On"));
        assert!(parse_bool_flag("YES"));
        assert!(parse_bool_flag(" 1 "));
        assert!(!parse_bool_flag("false"));
        assert!(!parse_bool_flag("0"));

        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn test_snapshot_and_direct_mutating_subcommands_mark_tuning_active() {
        let dir = temp_cli_dir("mutate");
        let mut buf = Vec::new();

        run_in_dir(&s_args(&["gamespace_cli", "snapshot"]), &dir, &mut buf).unwrap();
        assert!(dir.join("baseline.json").exists());
        assert!(dir.join("revert_emergency.sh").exists());
        assert!(!dir.join("tuning.active").exists());

        for cmd in [
            &["gamespace_cli", "thermal", "on"][..],
            &["gamespace_cli", "fpsgo", "off"][..],
            &["gamespace_cli", "fpsgo", "balanced"][..],
            &["gamespace_cli", "ppm", "extreme"][..],
            &["gamespace_cli", "ppm", "balanced"][..],
            &["gamespace_cli", "ppm", "unthrottle"][..],
            &["gamespace_cli", "uclamp", "extreme"][..],
            &["gamespace_cli", "uclamp", "balanced"][..],
        ] {
            let _ = std::fs::remove_file(dir.join("tuning.active"));
            buf.clear();
            run_in_dir(&s_args(cmd), &dir, &mut buf).unwrap();
            assert!(
                dir.join("tuning.active").exists(),
                "expected {:?} to set tuning.active",
                cmd
            );
        }

        // thermal on sets thermalBypassActive; thermal off clears it.
        run_in_dir(&s_args(&["gamespace_cli", "thermal", "on"]), &dir, &mut buf).unwrap();
        buf.clear();
        run_in_dir(
            &s_args(&["gamespace_cli", "status", "--json"]),
            &dir,
            &mut buf,
        )
        .unwrap();
        let v: serde_json::Value = serde_json::from_slice(&buf).unwrap();
        assert_eq!(v["thermalBypassActive"], serde_json::Value::Bool(true));
        assert_eq!(v["tuningActive"], serde_json::Value::Bool(true));
        for key in [
            "socTempC",
            "batTempC",
            "batteryPct",
            "batteryStatus",
            "currentNowUa",
            "voltageNowUv",
            "chargeStop",
            "cpuLittleMhz",
            "cpuBigMhz",
            "cpuPrimeMhz",
            "gpuMhz",
            "gpuLoadPct",
            "displayFps",
            "uclampTopAppMin",
            "fpsgoEnable",
            "thrmLimitCpu",
            "tuningActive",
            "thermalBypassActive",
            "guardPid",
        ] {
            assert!(
                v.get(key).is_some(),
                "status --json missing expected field '{}'",
                key
            );
        }

        run_in_dir(
            &s_args(&["gamespace_cli", "thermal", "off"]),
            &dir,
            &mut buf,
        )
        .unwrap();
        buf.clear();
        run_in_dir(
            &s_args(&["gamespace_cli", "status", "--json"]),
            &dir,
            &mut buf,
        )
        .unwrap();
        let v2: serde_json::Value = serde_json::from_slice(&buf).unwrap();
        assert_eq!(v2["thermalBypassActive"], serde_json::Value::Bool(false));

        // reconcile 0 produces pure single-line JSON without stray stdout text.
        buf.clear();
        run_in_dir(&s_args(&["gamespace_cli", "reconcile", "0"]), &dir, &mut buf).unwrap();
        let rec_out = String::from_utf8(buf).unwrap();
        let rec_json: serde_json::Value = serde_json::from_str(rec_out.trim()).unwrap();
        assert_eq!(rec_json["reverted"], serde_json::Value::Bool(true));
        assert_eq!(rec_out.lines().count(), 1);

        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn test_cli_validation_rejects_overflow_invalid_hz_touch_args_and_negative_mode() {
        let dir = temp_cli_dir("validate");
        let mut buf = Vec::new();

        // u8 overflow / >100 / NaN on charge-stop
        assert!(run_in_dir(
            &s_args(&["gamespace_cli", "charge-stop", "on", "300", "48.0"]),
            &dir,
            &mut buf
        )
        .is_err());
        assert!(run_in_dir(
            &s_args(&["gamespace_cli", "charge-stop", "on", "101", "48.0"]),
            &dir,
            &mut buf
        )
        .is_err());
        assert!(run_in_dir(
            &s_args(&["gamespace_cli", "charge-stop", "on", "20", "NaN"]),
            &dir,
            &mut buf
        )
        .is_err());

        // invalid Hz on apply
        assert!(run_in_dir(
            &s_args(&["gamespace_cli", "apply", "extreme", "1", "1", "0", "0", "75"]),
            &dir,
            &mut buf
        )
        .is_err());
        assert!(run_in_dir(
            &s_args(&["gamespace_cli", "apply", "extreme", "1", "1", "0", "0", "abc"]),
            &dir,
            &mut buf
        )
        .is_err());

        // insufficient arg count on touch apply
        assert!(run_in_dir(
            &s_args(&["gamespace_cli", "touch", "apply", "1", "3", "3"]),
            &dir,
            &mut buf
        )
        .is_err());

        // negative and disallowed modes on touch get
        assert!(run_in_dir(
            &s_args(&["gamespace_cli", "touch", "get", "-1"]),
            &dir,
            &mut buf
        )
        .is_err());
        assert!(run_in_dir(
            &s_args(&["gamespace_cli", "touch", "get", "99"]),
            &dir,
            &mut buf
        )
        .is_err());

        let _ = std::fs::remove_dir_all(dir);
    }
}
