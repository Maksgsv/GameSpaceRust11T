use std::env;
use std::path::Path;
use std::process;

use serde::Serialize;

use gamespace_agate::guard::daemon::{GuardConfig, WatchdogDaemon};
use gamespace_agate::kernel::display::DisplayController;
use gamespace_agate::kernel::fpsgo::FpsgoController;
use gamespace_agate::kernel::io::read_node;
use gamespace_agate::kernel::ppm::PpmController;
use gamespace_agate::kernel::snapshot::DEFAULT_AGATE_DIR;
use gamespace_agate::kernel::thermal::ThermalController;
use gamespace_agate::kernel::touch::TouchPreset;
use gamespace_agate::kernel::uclamp::UclampManager;
use gamespace_agate::kernel::uinput::{
    run_uinput_daemon, DEFAULT_PANEL_HEIGHT, DEFAULT_PANEL_WIDTH,
};
use gamespace_agate::{KernelManager, PerformanceLevel, TuningOptions};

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
    matches!(s, "1" | "true" | "on" | "yes")
}

fn print_usage() {
    println!("GameSpace Kernel CLI (agate)");
    println!("Commands:");
    println!("  extreme                               Apply full Extreme Performance Mode");
    println!("  balanced                              Apply Balanced Gaming Mode");
    println!("  apply <level> <therm 0/1> <fpsgo_off 0/1> <chg_stop 0/1> <touch 0/1> [hz]");
    println!("  apply-json <json>                     Apply full TuningOptions JSON");
    println!("  restore                               Restore full stock kernel defaults");
    println!(
        "  reconcile <active_game 0/1>           Clean dirty boot/crash state unless game active"
    );
    println!(
        "  thermal <on|off>                      Toggle thermal bypass cleanly (snapshot-guarded)"
    );
    println!("  fpsgo <off|balanced|restore>          Configure FPSGO frame pacing engine");
    println!(
        "  ppm <extreme|balanced|unthrottle|restore>  Configure CPU PPM frequencies and policies"
    );
    println!(
        "  uclamp <extreme|balanced|restore>     Configure EAS uclamp top-app/foreground floors"
    );
    println!("  charge-stop <on|off> [floor] [bat_max] Toggle Charge-Stop Thermal Protection");
    println!("  touch apply <game> <tap> <follow> <aim> <stab> <edge> [orientation]");
    println!("  touch orientation <0..3>              Set panel orientation (0=port, 1/3=land)");
    println!("  touch reset                           Restore stock panel touch modes");
    println!("  touch get <mode>                      Read live panel touch mode via ioctl");
    println!(
        "  refresh <hz|restore>                  Set min_refresh_rate or restore stock adaptive"
    );
    println!("  guard <heartbeat|stop>                Manage watchdog heartbeat or stop signal");
    println!("  guard-daemon [pid floor bat soc]      Run detached watchdog safety daemon");
    println!("  uinput-daemon [width height]          Run persistent virtual multi-touch daemon");
    println!("  status [--json]                       Print live kernel and telemetry readout");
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
    guard_pid: Option<i32>,
}

fn cmd_status(km: &mut KernelManager, as_json: bool) {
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
    let guard_pid_path = WatchdogDaemon::pid_path(Path::new(DEFAULT_AGATE_DIR));
    let guard_pid = std::fs::read_to_string(guard_pid_path)
        .ok()
        .and_then(|s| s.trim().parse::<i32>().ok())
        .filter(|&pid| gamespace_agate::kernel::io::is_pid_alive(pid));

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
            guard_pid,
        };
        if let Ok(json) = serde_json::to_string(&payload) {
            println!("{}", json);
        }
        return;
    }

    println!("GameSpace Kernel Status (agate):");
    println!(
        "  SoC Max Temp    : {}",
        soc_temp
            .map(|t| format!("{:.1} C", t))
            .unwrap_or_else(|| "Unavailable".into())
    );
    println!(
        "  Battery         : {} ({:.1} C, status={}, current={} uA)",
        cap.map(|c| format!("{}%", c))
            .unwrap_or_else(|| "N/A".into()),
        bat_temp.unwrap_or(-1.0),
        bat_status,
        current_ua.unwrap_or(0)
    );
    println!(
        "  Charge-Stop     : {}",
        if input_suspend { "ACTIVE" } else { "OFF" }
    );
    println!("  top-app uclamp  : {}", uclamp_top);
    println!(
        "  FPSGO enable    : {} (thrm_limit_cpu={})",
        fpsgo_en, thrm_lim_cpu
    );
    println!("  Tuning Active   : {}", tuning_active);
    println!("  Guard PID       : {:?}", guard_pid);
}

fn run(args: &[String]) -> gamespace_agate::Result<()> {
    if args.len() < 2 {
        print_usage();
        return Ok(());
    }

    let mut km = KernelManager::new();

    match args[1].as_str() {
        "extreme" => km.apply_extreme_mode()?,
        "balanced" => km.apply_balanced_mode()?,
        "restore" => km.restore_default_mode()?,
        "reconcile" => {
            let active = args.get(2).map(|s| parse_bool_flag(s)).unwrap_or(false);
            let reverted = km.reconcile_startup_state(active)?;
            println!("{{\"reverted\":{}}}", reverted);
        }
        "apply-json" => {
            let json = args.get(2).ok_or_else(|| {
                gamespace_agate::GameSpaceError::InvalidConfiguration(
                    "Missing JSON argument".into(),
                )
            })?;
            let opts: TuningOptions = serde_json::from_str(json)?;
            km.apply_profile(&opts)?;
        }
        "apply" => {
            let level = match args.get(2).map(String::as_str).unwrap_or("extreme") {
                "extreme" => PerformanceLevel::Extreme,
                "balanced" => PerformanceLevel::Balanced,
                "battery_saver" | "powersave" => PerformanceLevel::BatterySaver,
                other => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                        format!("Unknown performance level: {}", other),
                    ));
                }
            };
            let thermal_bypass = args.get(3).map(|s| parse_bool_flag(s)).unwrap_or(true);
            let fpsgo_off = args.get(4).map(|s| parse_bool_flag(s)).unwrap_or(true);
            let charge_stop = args.get(5).map(|s| parse_bool_flag(s)).unwrap_or(true);
            let touch_boost = args.get(6).map(|s| parse_bool_flag(s)).unwrap_or(true);
            let target_refresh_rate = args
                .get(7)
                .and_then(|s| s.parse::<u32>().ok())
                .filter(|&hz| hz > 0);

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
                    ThermalController::disable_thermal_throttling()?;
                }
                "off" | "restore" => ThermalController::restore_thermal_defaults()?,
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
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
                    FpsgoController::disable_throttling()?;
                }
                "balanced" => {
                    km.ensure_snapshot()?;
                    FpsgoController::apply_balanced()?;
                }
                "restore" => FpsgoController::restore_defaults()?,
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli fpsgo <off|balanced|restore>".into(),
                    ));
                }
            }
        }
        "ppm" => {
            let mode = args.get(2).map(String::as_str).unwrap_or("");
            match mode {
                "extreme" | "lock" => {
                    km.ensure_snapshot()?;
                    PpmController::lock_max_frequencies()?;
                }
                "balanced" => {
                    km.ensure_snapshot()?;
                    PpmController::apply_balanced_frequencies()?;
                }
                "unthrottle" => {
                    km.ensure_snapshot()?;
                    PpmController::disable_throttling_policies_only()?;
                }
                "restore" => PpmController::restore_default_governor()?,
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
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
                    UclampManager::apply_gaming_mode()?;
                }
                "balanced" => {
                    km.ensure_snapshot()?;
                    UclampManager::apply_balanced_mode()?;
                }
                "restore" => UclampManager::restore_stock(None, None)?,
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli uclamp <extreme|balanced|restore>".into(),
                    ));
                }
            }
        }
        "charge-stop" => {
            let mode = args.get(2).map(String::as_str).unwrap_or("");
            match mode {
                "on" => {
                    km.ensure_snapshot()?;
                    let floor = args.get(3).and_then(|s| s.parse::<u8>().ok());
                    let bat_max = args.get(4).and_then(|s| s.parse::<f32>().ok());
                    km.power.update_safety_config(floor, bat_max);
                    let engaged = km.power.enable_charge_stop()?;
                    println!("{{\"engaged\":{}}}", engaged);
                }
                "off" => km.power.disable_charge_stop()?,
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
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
                        return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                            "Usage: gamespace_cli touch apply <game 0/1> <tap 1..5> <follow 1..5> <aim 1..5> <stab 1..5> <edge 0..3> [orientation 0..3]".into(),
                        ));
                    }
                    let parse_i32 = |s: &str, name: &str| -> gamespace_agate::Result<i32> {
                        s.parse::<i32>().map_err(|_| {
                            gamespace_agate::GameSpaceError::InvalidConfiguration(format!(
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
                    km.touch.apply_preset(preset)?;
                }
                "orientation" => {
                    let orient: i32 =
                        args.get(3).and_then(|s| s.parse().ok()).ok_or_else(|| {
                            gamespace_agate::GameSpaceError::InvalidConfiguration(
                                "Usage: gamespace_cli touch orientation <0..3>".into(),
                            )
                        })?;
                    km.touch.set_panel_orientation(orient)?;
                }
                "reset" | "restore" => km.touch.restore_stock()?,
                "get" => {
                    let mode: i32 = args.get(3).and_then(|s| s.parse().ok()).ok_or_else(|| {
                        gamespace_agate::GameSpaceError::InvalidConfiguration(
                            "Usage: gamespace_cli touch get <mode_int>".into(),
                        )
                    })?;
                    let val = km.touch.get_mode(mode)?;
                    println!("{{\"mode\":{},\"value\":{}}}", mode, val);
                }
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli touch <apply|orientation|reset|get> ...".into(),
                    ));
                }
            }
        }
        "refresh" => {
            let sub = args.get(2).map(String::as_str).unwrap_or("restore");
            if sub == "restore" || sub == "default" {
                DisplayController::restore_default_refresh_rate()?;
            } else {
                let hz = sub.parse::<u32>().map_err(|_| {
                    gamespace_agate::GameSpaceError::InvalidConfiguration(format!(
                        "Invalid refresh rate: {}",
                        sub
                    ))
                })?;
                DisplayController::apply_refresh_rate(hz)?;
            }
        }
        "guard" => {
            let sub = args.get(2).map(String::as_str).unwrap_or("");
            let dir = Path::new(DEFAULT_AGATE_DIR);
            match sub {
                "heartbeat" => WatchdogDaemon::touch_heartbeat(dir)?,
                "stop" => WatchdogDaemon::request_stop(dir)?,
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli guard <heartbeat|stop>".into(),
                    ));
                }
            }
        }
        "status" => {
            let as_json = args.get(2).map(String::as_str) == Some("--json");
            cmd_status(&mut km, as_json);
        }
        "-h" | "--help" | "help" => print_usage(),
        unknown => {
            return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                format!("Unknown command '{}'", unknown),
            ));
        }
    }

    Ok(())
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
