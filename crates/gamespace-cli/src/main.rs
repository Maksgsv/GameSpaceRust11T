use std::env;
use std::io::Write;
use std::path::Path;
use std::process;

use serde::Serialize;

use gamespace_hardware::guard::daemon::{GuardConfig, WatchdogDaemon};
use gamespace_hardware::kernel::display::{
    validate_saturation_level, DisplayController, SATURATION_ACTIVE_THRESHOLD,
};
use gamespace_hardware::kernel::fpsgo::FpsgoController;
use gamespace_hardware::kernel::io::{
    is_cli_subcommand_pid_alive, read_first_node, read_node, scan_packages_status,
};
use gamespace_hardware::kernel::ppm::PpmController;
use gamespace_hardware::kernel::snapshot::{KernelSnapshot, DEFAULT_AGATE_DIR};
use gamespace_hardware::kernel::thermal::ThermalController;
use gamespace_hardware::kernel::touch::{is_valid_query_mode, TouchPreset};
use gamespace_hardware::kernel::uclamp::UclampManager;
use gamespace_hardware::kernel::uinput::{
    run_uinput_daemon, DEFAULT_PANEL_HEIGHT, DEFAULT_PANEL_WIDTH,
};
use gamespace_hardware::{GameSpaceError, KernelManager, PerformanceLevel, Result, TuningOptions};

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
    t == "1" || t.eq_ignore_ascii_case("true") || t.eq_ignore_ascii_case("on") || t.eq_ignore_ascii_case("yes")
}

fn parse_opt<T: std::str::FromStr>(raw: Option<&String>, label: &str) -> Result<Option<T>> {
    let Some(s) = raw.map(|v| v.trim()).filter(|v| !v.is_empty()) else {
        return Ok(None);
    };
    s.parse::<T>()
        .map(Some)
        .map_err(|_| GameSpaceError::InvalidConfiguration(format!("Invalid {}: '{}'", label, s)))
}

fn parse_optional_refresh_rate(raw: Option<&String>) -> Result<Option<u32>> {
    match parse_opt::<u32>(raw, "refresh rate")? {
        None | Some(0) => Ok(None),
        Some(hz) if matches!(hz, 60 | 90 | 120) => Ok(Some(hz)),
        Some(hz) => Err(GameSpaceError::InvalidConfiguration(format!(
            "Unsupported refresh rate {} Hz (supported: 60, 90, 120, or 0 for adaptive)",
            hz
        ))),
    }
}

fn parse_optional_floor_u8(raw: Option<&String>) -> Result<Option<u8>> {
    match parse_opt::<u8>(raw, "battery floor")? {
        Some(floor) if floor > 100 => Err(GameSpaceError::InvalidConfiguration(format!(
            "Battery floor {} out of range (expected 0..=100)",
            floor
        ))),
        other => Ok(other),
    }
}

fn parse_optional_bat_max(raw: Option<&String>) -> Result<Option<f32>> {
    match parse_opt::<f32>(raw, "max battery temp")? {
        Some(temp) if !temp.is_finite() => Err(GameSpaceError::InvalidConfiguration(
            "Non-finite max battery temp".into(),
        )),
        other => Ok(other),
    }
}

fn print_usage<W: Write>(out: &mut W) {
    let _ = write!(
        out,
        "GameSpace Kernel CLI (agate) {CLI_VERSION}\nCommands:\n  \
         extreme                               Apply full Extreme Performance Mode\n  \
         balanced                              Apply Balanced Gaming Mode\n  \
         apply <level> <therm 0/1> <fpsgo_off 0/1> <chg_stop 0/1> <touch 0/1> [hz]\n  \
         apply-json <json>                     Apply full TuningOptions JSON\n  \
         snapshot                              Capture or verify current-boot baseline snapshot\n  \
         restore                               Restore full stock kernel defaults\n  \
         reconcile <active_game 0/1>           Clean dirty boot/crash state unless game active\n  \
         thermal <on|off>                      Toggle thermal bypass cleanly (snapshot-guarded)\n  \
         fpsgo <off|balanced|restore>          Configure FPSGO frame pacing engine\n  \
         ppm <extreme|balanced|unthrottle|restore> [thermal_bypass 0/1]  Configure CPU PPM\n  \
         uclamp <extreme|balanced|restore>     Configure EAS uclamp/schedtune/cpufreq floors\n  \
         charge-stop <on|off> [floor] [bat_max] Toggle Charge-Stop Thermal Protection\n  \
         touch apply <game> <tap> <follow> <aim> <stab> <edge> [orientation]\n  \
         touch orientation <0..3>              Set panel orientation (0=port, 1/3=land)\n  \
         touch reset                           Restore stock panel touch modes\n  \
         touch get <mode>                      Read live panel touch mode via ioctl\n  \
         refresh <hz|restore>                  Set refresh rate lock or restore stock adaptive\n  \
         saturation <1.0..2.0|restore|default> Set display saturation boost or restore stock\n  \
         guard <heartbeat|stop>                Manage watchdog heartbeat or stop signal\n  \
         guard-daemon [pid floor bat soc]      Run detached watchdog safety daemon\n  \
         uinput-daemon [width height]          Run persistent virtual multi-touch daemon\n  \
         proc-check <pkg1> [pkg2 ...]          Query alive/foreground game packages as JSON\n  \
         status [--json]                       Print live kernel and telemetry readout\n  \
         --version, -V                         Print CLI version\n"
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

fn read_node_or_na(paths: &[&str]) -> String {
    read_first_node(paths)
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|_| "N/A".into())
}

fn cmd_status<W: Write>(km: &mut KernelManager, as_json: bool, out: &mut W) -> Result<()> {
    let snap = km.read_telemetry_snapshot();
    let bat_status = km.power.read_battery_status().unwrap_or_else(|_| "Unknown".into());
    let charge_stop = snap.charge_stop.unwrap_or(false);
    let uclamp_top = read_node_or_na(&[
        "/dev/cpuctl/top-app/cpu.uclamp.min",
        "/dev/stune/top-app/schedtune.boost",
    ]);
    let fpsgo_en = read_node("/sys/kernel/fpsgo/common/fpsgo_enable")
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|_| "N/A".into());
    let thrm_lim_cpu = read_node("/sys/kernel/fpsgo/fbt/thrm_limit_cpu")
        .map(|s| s.trim().to_string())
        .unwrap_or_else(|_| "N/A".into());
    let tuning_active = km.is_tuning_active();
    let thermal_bypass_active = km.is_thermal_bypass_active();
    let guard_pid = std::fs::read_to_string(WatchdogDaemon::pid_path(km.state_dir()))
        .ok()
        .and_then(|s| s.trim().parse::<i32>().ok())
        .filter(|&pid| is_cli_subcommand_pid_alive(pid, "guard-daemon"));

    if as_json {
        let payload = CliStatusJson {
            soc_temp_c: snap.soc_temp_c.map(|v| (v * 10.0).round() / 10.0),
            bat_temp_c: snap.bat_temp_c.map(|v| (v * 10.0).round() / 10.0),
            battery_pct: snap.battery_pct,
            battery_status: bat_status,
            current_now_ua: snap.current_now_ua,
            voltage_now_uv: snap.voltage_now_uv,
            charge_stop,
            cpu_little_mhz: snap.cpu_little_mhz,
            cpu_big_mhz: snap.cpu_big_mhz,
            cpu_prime_mhz: snap.cpu_prime_mhz,
            gpu_mhz: snap.gpu_mhz,
            gpu_load_pct: snap.gpu_load_pct,
            display_fps: snap.display_fps,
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

    let soc_str = snap
        .soc_temp_c
        .map(|t| format!("{:.1} C", t))
        .unwrap_or_else(|| "Unavailable".into());
    let cap_str = snap
        .battery_pct
        .map(|c| format!("{}%", c))
        .unwrap_or_else(|| "N/A".into());
    let _ = write!(
        out,
        "GameSpace Kernel Status (agate):\n  \
         SoC Max Temp    : {soc_str}\n  \
         Battery         : {cap_str} ({:.1} C, status={bat_status}, current={} uA)\n  \
         Charge-Stop     : {}\n  \
         top-app uclamp  : {uclamp_top}\n  \
         FPSGO enable    : {fpsgo_en} (thrm_limit_cpu={thrm_lim_cpu})\n  \
         Tuning Active   : {tuning_active}\n  \
         Thermal Bypass  : {thermal_bypass_active}\n  \
         Guard PID       : {guard_pid:?}\n",
        snap.bat_temp_c.unwrap_or(-1.0),
        snap.current_now_ua.unwrap_or(0),
        if charge_stop { "ACTIVE" } else { "OFF" },
    );
    Ok(())
}

fn with_snapshot_active(
    km: &mut KernelManager,
    f: impl FnOnce(&mut KernelManager) -> Result<()>,
) -> Result<()> {
    km.ensure_snapshot()?;
    km.mark_tuning_active(true);
    f(km)
}

fn set_thermal_bypass_with(
    enable: bool,
    mut set_thermal_bypass: impl FnMut(bool) -> Result<()>,
    mut set_ppm_enabled: impl FnMut(bool) -> Result<()>,
    mark_bypass: impl FnOnce(bool),
) -> Result<()> {
    let apply_error = if enable {
        // ThermalController rolls back its own writes if this first step fails.
        set_thermal_bypass(true)?;
        match set_ppm_enabled(false) {
            Ok(()) => {
                mark_bypass(true);
                return Ok(());
            }
            Err(e) => Some(e),
        }
    } else {
        None
    };

    // A partial PPM change needs the same recovery as an explicit "thermal off".
    // Always resume the thermal daemons, even if restoring a PPM policy failed.
    let ppm = set_ppm_enabled(true);
    let thermal = set_thermal_bypass(false);
    if let Err(e) = &ppm {
        log::warn!("PPM throttling policy restore warning: {}", e);
    }
    if let Err(e) = &thermal {
        log::warn!("Thermal restore warning: {}", e);
    }
    if ppm.is_ok() && thermal.is_ok() {
        mark_bypass(false);
    }
    match apply_error {
        Some(e) => Err(e),
        None => thermal.and(ppm),
    }
}

fn write_json_line<W: Write>(out: &mut W, line: &str) -> Result<()> {
    writeln!(out, "{}", line).map_err(|e| GameSpaceError::KernelIo("stdout".into(), e))
}

fn run_in_dir<W: Write>(args: &[String], state_dir: &Path, out: &mut W) -> Result<()> {
    let Some(cmd) = args.get(1).map(String::as_str) else {
        print_usage(out);
        return Ok(());
    };
    match cmd {
        "--version" | "-V" => return write_json_line(out, &format!("gamespace_cli {}", CLI_VERSION)),
        "-h" | "--help" | "help" => {
            print_usage(out);
            return Ok(());
        }
        "proc-check" => {
            let res = scan_packages_status(args.get(2..).unwrap_or(&[]));
            let line = serde_json::to_string(&res)
                .unwrap_or_else(|_| r#"{"alive":[],"foreground":null}"#.into());
            return write_json_line(out, &line);
        }
        _ => {}
    }

    let mut km = KernelManager::with_state_dir(state_dir);
    let sub = args.get(2).map(String::as_str).unwrap_or("");
    match cmd {
        "extreme" => km.apply_extreme_mode()?,
        "balanced" => km.apply_balanced_mode()?,
        "snapshot" => km.ensure_snapshot()?,
        "restore" => km.restore_default_mode()?,
        "reconcile" => {
            let active = args.get(2).map(|s| parse_bool_flag(s)).unwrap_or(false);
            let reverted = km.reconcile_startup_state(active)?;
            write_json_line(out, &format!("{{\"reverted\":{}}}", reverted))?;
        }
        "apply-json" => {
            let json = args
                .get(2)
                .ok_or_else(|| GameSpaceError::InvalidConfiguration("Missing JSON argument".into()))?;
            km.apply_profile(&serde_json::from_str::<TuningOptions>(json)?)?;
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
            let flag = |idx: usize| args.get(idx).map(|s| parse_bool_flag(s)).unwrap_or(true);
            km.apply_profile(&TuningOptions {
                level,
                thermal_bypass: flag(3),
                fpsgo_off: flag(4),
                charge_stop: flag(5),
                touch_boost: flag(6),
                touch_preset: TouchPreset::default(),
                target_refresh_rate: parse_optional_refresh_rate(args.get(7))?,
                battery_floor_percent: None,
                max_battery_temp_c: None,
                saturation_boost: None,
            })?;
        }
        "thermal" => {
            let enable = match sub {
                "on" | "bypass" => true,
                "off" | "restore" => false,
                _ => return Err(GameSpaceError::InvalidConfiguration("Usage: gamespace_cli thermal <on|off>".into())),
            };
            let sspm = if enable {
                km.ensure_snapshot()?;
                km.mark_tuning_active(true);
                km.snapshot_sspm_stock()
            } else {
                KernelSnapshot::load_existing_for_current_boot(km.state_dir())
                    .map(|s| s.sspm_thermal_throttle_value().to_string())
            };
            set_thermal_bypass_with(
                enable,
                |bypass| {
                    if bypass {
                        ThermalController::disable_thermal_throttling_with_sspm(sspm.as_deref())
                    } else {
                        ThermalController::restore_thermal_defaults_with_sspm(sspm.as_deref())
                    }
                },
                PpmController::set_throttling_policies_enabled,
                |active| km.mark_thermal_bypass_active(active),
            )?;
        }
        "fpsgo" => match sub {
            "off" | "disable" => with_snapshot_active(&mut km, |_| FpsgoController::disable_throttling())?,
            "balanced" => with_snapshot_active(&mut km, |_| FpsgoController::apply_balanced())?,
            "restore" => FpsgoController::restore_defaults()?,
            _ => return Err(GameSpaceError::InvalidConfiguration("Usage: gamespace_cli fpsgo <off|balanced|restore>".into())),
        },
        "ppm" => {
            let bypass = args.get(3).map(|s| parse_bool_flag(s)).unwrap_or(false);
            match sub {
                "extreme" | "lock" => with_snapshot_active(&mut km, |_| PpmController::lock_max_frequencies_with_thermal_bypass(bypass))?,
                "balanced" => with_snapshot_active(&mut km, |_| PpmController::apply_balanced_frequencies_with_thermal_bypass(bypass))?,
                "unthrottle" => with_snapshot_active(&mut km, |_| PpmController::disable_throttling_policies_only())?,
                "restore" => PpmController::restore_default_governor()?,
                _ => return Err(GameSpaceError::InvalidConfiguration("Usage: gamespace_cli ppm <extreme|balanced|unthrottle|restore>".into())),
            }
        }
        "uclamp" => match sub {
            "extreme" => with_snapshot_active(&mut km, |_| UclampManager::apply_gaming_mode())?,
            "balanced" => with_snapshot_active(&mut km, |_| UclampManager::apply_balanced_mode())?,
            "restore" => {
                let snap = KernelSnapshot::load_existing_for_current_boot(km.state_dir());
                let (top, fg) = snap
                    .as_ref()
                    .map(|s| (Some(s.top_app_uclamp_min.as_str()), Some(s.fg_uclamp_min.as_str())))
                    .unwrap_or((None, None));
                UclampManager::restore_stock(top, fg)?;
            }
            _ => return Err(GameSpaceError::InvalidConfiguration("Usage: gamespace_cli uclamp <extreme|balanced|restore>".into())),
        },
        "charge-stop" => match sub {
            "on" => {
                let floor = parse_optional_floor_u8(args.get(3))?;
                let bat_max = parse_optional_bat_max(args.get(4))?;
                km.ensure_snapshot()?;
                km.power.update_safety_config(floor, bat_max);
                let engaged = km.power.enable_charge_stop()?;
                if engaged {
                    km.mark_tuning_active(true);
                }
                write_json_line(out, &format!("{{\"engaged\":{}}}", engaged))?;
            }
            "off" => km.power.disable_charge_stop()?,
            _ => return Err(GameSpaceError::InvalidConfiguration("Usage: gamespace_cli charge-stop <on|off> [floor] [bat_max]".into())),
        },
        "touch" => match sub {
            "apply" => {
                let [game, tap, follow, aim, stab, edge, rest @ ..] = args.get(3..).unwrap_or(&[]) else {
                    return Err(GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli touch apply <game 0/1> <tap 1..5> <follow 1..5> <aim 1..5> <stab 1..5> <edge 0..3> [orientation 0..3]".into(),
                    ));
                };
                let parse_i32 = |s: &str, name: &str| -> Result<i32> {
                    s.parse::<i32>().map_err(|_| {
                        GameSpaceError::InvalidConfiguration(format!("Invalid {} value: '{}'", name, s))
                    })
                };
                let panel_orientation = match rest.first() {
                    Some(s) => parse_i32(s, "orientation")?,
                    None => 1,
                };
                let preset = TouchPreset {
                    name: "Custom".into(),
                    game_mode: parse_bool_flag(game),
                    tap_sensitivity: parse_i32(tap, "tap")?,
                    follow_response: parse_i32(follow, "follow")?,
                    aim_sensitivity: parse_i32(aim, "aim")?,
                    tap_stability: parse_i32(stab, "stab")?,
                    edge_filter: parse_i32(edge, "edge")?,
                    panel_orientation,
                };
                with_snapshot_active(&mut km, |km| km.touch.apply_preset(preset))?;
            }
            "orientation" => {
                let orient: i32 = args
                    .get(3)
                    .and_then(|s| s.parse().ok())
                    .ok_or_else(|| GameSpaceError::InvalidConfiguration("Usage: gamespace_cli touch orientation <0..3>".into()))?;
                with_snapshot_active(&mut km, |km| km.touch.set_panel_orientation(orient))?;
            }
            "reset" | "restore" => km.touch.restore_stock()?,
            "get" => {
                let mode: i32 = args
                    .get(3)
                    .and_then(|s| s.parse().ok())
                    .ok_or_else(|| GameSpaceError::InvalidConfiguration("Usage: gamespace_cli touch get <mode_int>".into()))?;
                if !is_valid_query_mode(mode) {
                    return Err(GameSpaceError::InvalidConfiguration(format!(
                        "Invalid touch mode: {} (allowed: 0, 1, 2, 3, 4, 5, 7, 8)",
                        mode
                    )));
                }
                let val = km.touch.get_mode(mode)?;
                write_json_line(out, &format!("{{\"mode\":{},\"value\":{}}}", mode, val))?;
            }
            _ => return Err(GameSpaceError::InvalidConfiguration("Usage: gamespace_cli touch <apply|orientation|reset|get> ...".into())),
        },
        "refresh" => {
            let target = args.get(2).map(String::as_str).unwrap_or("restore");
            if target == "restore" || target == "default" {
                DisplayController::restore_default_refresh_rate_in(km.state_dir())?;
            } else {
                let hz = target.parse::<u32>().map_err(|_| {
                    GameSpaceError::InvalidConfiguration(format!("Invalid refresh rate: {}", target))
                })?;
                DisplayController::apply_refresh_rate_in(hz, km.state_dir())?;
                km.mark_tuning_active(true);
            }
        }
        "saturation" => {
            let target = args.get(2).map(String::as_str).unwrap_or("restore");
            if target.eq_ignore_ascii_case("restore") || target.eq_ignore_ascii_case("default") {
                DisplayController::restore_default_saturation_in(km.state_dir())?;
            } else {
                let level = target.parse::<f32>().map_err(|_| {
                    GameSpaceError::InvalidConfiguration(format!(
                        "Invalid saturation level: {}",
                        target
                    ))
                })?;
                let valid = validate_saturation_level(level)?;
                DisplayController::apply_saturation_in(valid, km.state_dir())?;
                if valid > SATURATION_ACTIVE_THRESHOLD {
                    km.mark_tuning_active(true);
                }
            }
        }
        "guard" => match sub {
            "heartbeat" => WatchdogDaemon::touch_heartbeat(km.state_dir())?,
            "stop" => WatchdogDaemon::request_stop(km.state_dir())?,
            _ => return Err(GameSpaceError::InvalidConfiguration("Usage: gamespace_cli guard <heartbeat|stop>".into())),
        },
        "status" => cmd_status(&mut km, sub == "--json", out)?,
        unknown => return Err(GameSpaceError::InvalidConfiguration(format!("Unknown command '{}'", unknown))),
    }
    Ok(())
}

fn run(args: &[String]) -> Result<()> {
    run_in_dir(args, Path::new(DEFAULT_AGATE_DIR), &mut std::io::stdout())
}

fn run_guard_daemon(daemon_args: &[String]) -> ! {
    init_logging("GameSpaceGuard");
    let mut daemon = WatchdogDaemon::new(GuardConfig::from_args(daemon_args));
    if let Err(e) = daemon.run() {
        log::error!("Watchdog daemon terminated with error: {}", e);
        process::exit(1);
    }
    process::exit(0);
}

fn main() {
    let args: Vec<String> = env::args().collect();
    let prog = args
        .first()
        .and_then(|p| Path::new(p).file_name())
        .and_then(|s| s.to_str())
        .unwrap_or("");

    if prog == "gamespace_guard" {
        run_guard_daemon(args.get(1..).unwrap_or(&[]));
    }
    match args.get(1).map(String::as_str) {
        Some("guard-daemon") => run_guard_daemon(args.get(2..).unwrap_or(&[])),
        Some("uinput-daemon") => {
            init_logging("GameSpaceUinput");
            let parse_dim = |idx: usize, fallback: i32| {
                args.get(idx).and_then(|s| s.parse::<i32>().ok()).filter(|&v| v > 0).unwrap_or(fallback)
            };
            if let Err(e) = run_uinput_daemon(parse_dim(2, DEFAULT_PANEL_WIDTH), parse_dim(3, DEFAULT_PANEL_HEIGHT)) {
                eprintln!("uinput-daemon error: {}", e);
                process::exit(1);
            }
            process::exit(0);
        }
        _ => {
            init_logging("GameSpaceCLI");
            if let Err(e) = run(&args) {
                eprintln!("Error: {}", e);
                process::exit(1);
            }
        }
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
    fn thermal_bypass_rolls_back_partial_ppm_failure_and_resumes_daemons_last() {
        for fail_restore in [false, true] {
            let calls = std::cell::RefCell::new(Vec::new());
            let mut marker = None;
            let result = set_thermal_bypass_with(
                true,
                |bypass| {
                    calls.borrow_mut().push(if bypass { "pause" } else { "resume" });
                    Ok(())
                },
                |enabled| {
                    if !enabled {
                        calls.borrow_mut().push("disable PPM");
                        return Err(GameSpaceError::PermissionDenied("apply".into()));
                    }
                    calls.borrow_mut().push("restore PPM");
                    if fail_restore {
                        return Err(GameSpaceError::ExecutionFailed("rollback".into()));
                    }
                    Ok(())
                },
                |active| marker = Some(active),
            );
            assert!(matches!(result, Err(GameSpaceError::PermissionDenied(_))));
            assert_eq!(calls.into_inner(), ["pause", "disable PPM", "restore PPM", "resume"]);
            assert_eq!(marker, (!fail_restore).then_some(false));
        }
    }

    #[test]
    fn thermal_off_does_not_clear_marker_when_a_restore_step_fails() {
        for fail_ppm in [false, true] {
            let mut resumed = false;
            let result = set_thermal_bypass_with(
                false,
                |bypass| {
                    assert!(!bypass);
                    resumed = true;
                    if fail_ppm { Ok(()) } else { Err(GameSpaceError::PermissionDenied("thermal".into())) }
                },
                |enabled| {
                    assert!(enabled);
                    if fail_ppm { Err(GameSpaceError::PermissionDenied("PPM".into())) } else { Ok(()) }
                },
                |_| panic!("incomplete restore must not commit a marker change"),
            );
            assert!(resumed);
            assert!(result.is_err());
        }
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

    #[test]
    fn test_proc_check_empty_and_missing_packages_single_line_json() {
        let dir = temp_cli_dir("proccheck");
        for args in [
            vec!["gamespace_cli", "proc-check"],
            vec!["gamespace_cli", "proc-check", "", "bad/pkg", "com.agate.nonexistent.game"],
        ] {
            let mut buf = Vec::new();
            run_in_dir(&s_args(&args), &dir, &mut buf).unwrap();
            let out = String::from_utf8(buf).unwrap();
            assert_eq!(out.lines().count(), 1, "expected single-line JSON for {:?}", args);
            let parsed: serde_json::Value = serde_json::from_str(out.trim()).unwrap();
            assert_eq!(parsed["alive"], serde_json::json!([]));
            assert!(parsed["foreground"].is_null());
        }
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn test_cli_saturation_validation_and_apply_json_saturation_support() {
        let dir = temp_cli_dir("saturation");
        let mut buf = Vec::new();

        // Usage lists the saturation subcommand
        run_in_dir(&s_args(&["gamespace_cli", "--help"]), &dir, &mut buf).unwrap();
        let help = String::from_utf8(buf.clone()).unwrap();
        assert!(help.contains("saturation <1.0..2.0|restore|default>"));

        // Invalid saturation values fail with InvalidConfiguration before executing SurfaceFlinger
        for bad in ["abc", "0.5", "0.99", "2.01", "3.0", "-1.0", "NaN", "inf"] {
            buf.clear();
            let err = run_in_dir(&s_args(&["gamespace_cli", "saturation", bad]), &dir, &mut buf)
                .unwrap_err();
            assert!(
                matches!(err, GameSpaceError::InvalidConfiguration(_)),
                "expected InvalidConfiguration for '{}', got {:?}",
                bad,
                err
            );
            assert!(!dir.join("tuning.active").exists());
        }

        // apply-json rejects out-of-range saturation_boost cleanly
        let bad_json = r#"{
            "level": "Balanced",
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
            "saturation_boost": 2.5
        }"#;
        let err = run_in_dir(
            &s_args(&["gamespace_cli", "apply-json", bad_json]),
            &dir,
            &mut buf,
        )
        .unwrap_err();
        assert!(matches!(err, GameSpaceError::InvalidConfiguration(_)));

        // apply-json accepts valid saturation_boost (1.0 and 1.45 non-fatal when SF absent on host)
        let ok_json = r#"{
            "level": "Balanced",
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
        run_in_dir(
            &s_args(&["gamespace_cli", "apply-json", ok_json]),
            &dir,
            &mut buf,
        )
        .unwrap();
        assert!(dir.join("tuning.active").exists());

        let _ = std::fs::remove_dir_all(dir);
    }
}
