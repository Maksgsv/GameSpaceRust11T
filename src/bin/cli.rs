use std::env;
use std::path::Path;
use std::process;

use gamespace_agate::guard::daemon::WatchdogDaemon;
use gamespace_agate::kernel::display::DisplayController;
use gamespace_agate::kernel::fpsgo::FpsgoController;
use gamespace_agate::kernel::io::read_node;
use gamespace_agate::kernel::ppm::PpmController;
use gamespace_agate::kernel::snapshot::DEFAULT_AGATE_DIR;
use gamespace_agate::kernel::thermal::ThermalController;
use gamespace_agate::kernel::touch::TouchPreset;
use gamespace_agate::kernel::uclamp::UclampManager;
use gamespace_agate::{KernelManager, PerformanceLevel, TuningOptions};

fn init_logging() {
    #[cfg(target_os = "android")]
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("GameSpaceCLI"),
    );
}

fn parse_bool_flag(s: &str) -> bool {
    matches!(s, "1" | "true" | "on" | "yes")
}

fn print_usage() {
    println!("GameSpace Rust CLI for Xiaomi 11T (agate)");
    println!("Commands:");
    println!("  extreme                               Apply full Extreme Performance Mode");
    println!("  balanced                              Apply Balanced Gaming Mode");
    println!("  apply <level> <therm 0/1> <fpsgo_off 0/1> <chg_stop 0/1> <touch 0/1> [hz]");
    println!("  apply-json <json>                     Apply full TuningOptions JSON");
    println!("  restore                               Restore full stock kernel defaults");
    println!("  reconcile <active_game 0/1>           Clean dirty boot/crash state unless game active");
    println!("  thermal <on|off>                      Toggle thermal bypass cleanly (snapshot-guarded)");
    println!("  fpsgo <off|balanced|restore>          Configure MediaTek FPSGO engine");
    println!("  ppm <extreme|balanced|unthrottle|restore>  Configure Dimensity 1200 PPM & policies");
    println!("  uclamp <extreme|balanced|restore>     Configure EAS uclamp top-app/foreground floors");
    println!("  charge-stop <on|off>                  Toggle Charge-Stop Thermal Protection");
    println!("  touch apply <game> <tap> <follow> <aim> <stab> <edge> [report]");
    println!("  touch reset                           Restore stock /dev/xiaomi-touch modes");
    println!("  touch get <mode>                      Read live /dev/xiaomi-touch mode via ioctl");
    println!("  refresh <hz|restore>                  Set min_refresh_rate or restore stock adaptive");
    println!("  guard heartbeat                       Update watchdog heartbeat timestamp");
    println!("  guard stop                            Signal watchdog daemon to stop cleanly");
    println!("  status [--json]                       Print live kernel and telemetry readout");
}

fn cmd_status(km: &mut KernelManager, as_json: bool) {
    let soc_temp = km.read_max_soc_temp_c();
    let bat_temp = km.power.read_battery_temperature().ok();
    let cap = km.power.read_battery_capacity().ok();
    let bat_status = km.power.read_battery_status().unwrap_or_else(|_| "Unknown".into());
    let current_ua = km.power.read_current_now_ua().ok();
    let input_suspend = km.power.is_suspended();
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
        println!(
            "{{\"socTempC\":{},\"batTempC\":{},\"batteryPct\":{},\"batteryStatus\":{:?},\"currentNowUa\":{},\"chargeStop\":{},\"uclampTopAppMin\":{:?},\"fpsgoEnable\":{:?},\"thrmLimitCpu\":{:?},\"tuningActive\":{},\"guardPid\":{}}}",
            soc_temp.map(|v| format!("{:.1}", v)).unwrap_or_else(|| "null".into()),
            bat_temp.map(|v| format!("{:.1}", v)).unwrap_or_else(|| "null".into()),
            cap.map(|v| v.to_string()).unwrap_or_else(|| "null".into()),
            bat_status,
            current_ua.map(|v| v.to_string()).unwrap_or_else(|| "null".into()),
            input_suspend,
            uclamp_top,
            fpsgo_en,
            thrm_lim_cpu,
            tuning_active,
            guard_pid.map(|p| p.to_string()).unwrap_or_else(|| "null".into()),
        );
        return;
    }

    println!("Xiaomi 11T (agate) Kernel Status:");
    println!(
        "  SoC Max Temp    : {}",
        soc_temp.map(|t| format!("{:.1} C", t)).unwrap_or_else(|| "Unavailable".into())
    );
    println!(
        "  Battery         : {} ({:.1} C, status={}, current={} uA)",
        cap.map(|c| format!("{}%", c)).unwrap_or_else(|| "N/A".into()),
        bat_temp.unwrap_or(-1.0),
        bat_status,
        current_ua.unwrap_or(0)
    );
    println!("  Charge-Stop     : {}", if input_suspend { "ACTIVE" } else { "OFF" });
    println!("  top-app uclamp  : {}", uclamp_top);
    println!("  FPSGO enable    : {} (thrm_limit_cpu={})", fpsgo_en, thrm_lim_cpu);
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
                gamespace_agate::GameSpaceError::InvalidConfiguration("Missing JSON argument".into())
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
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(format!(
                        "Unknown performance level: {}",
                        other
                    )));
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
                touch_preset: if level == PerformanceLevel::Extreme {
                    TouchPreset::extreme()
                } else {
                    TouchPreset::balanced()
                },
                target_refresh_rate,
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
            km.ensure_snapshot()?;
            match mode {
                "off" | "disable" => FpsgoController::disable_throttling()?,
                "balanced" => FpsgoController::apply_balanced()?,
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
            km.ensure_snapshot()?;
            match mode {
                "extreme" | "lock" => PpmController::lock_max_frequencies()?,
                "balanced" => PpmController::apply_balanced_frequencies()?,
                "unthrottle" => PpmController::disable_throttling_policies_only()?,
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
            km.ensure_snapshot()?;
            match mode {
                "extreme" => UclampManager::apply_gaming_mode()?,
                "balanced" => UclampManager::apply_balanced_mode()?,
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
                    let engaged = km.power.enable_charge_stop()?;
                    println!("{{\"engaged\":{}}}", engaged);
                }
                "off" => km.power.disable_charge_stop()?,
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli charge-stop <on|off>".into(),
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
                            "Usage: gamespace_cli touch apply <game 0/1> <tap 1..5> <follow 1..5> <aim 1..5> <stab 1..5> <edge 0..3> [report 0/1]".into(),
                        ));
                    }
                    let preset = TouchPreset {
                        name: "Custom".into(),
                        game_mode: parse_bool_flag(&args[3]),
                        tap_sensitivity: args[4].parse().unwrap_or(5),
                        follow_response: args[5].parse().unwrap_or(5),
                        aim_sensitivity: args[6].parse().unwrap_or(5),
                        tap_stability: args[7].parse().unwrap_or(1),
                        edge_filter: args[8].parse().unwrap_or(0),
                        report_rate_boost: args.get(9).map(|s| parse_bool_flag(s)).unwrap_or(true),
                    };
                    km.touch.apply_preset(preset)?;
                }
                "reset" | "restore" => km.touch.restore_stock()?,
                "get" => {
                    let mode: i32 = args
                        .get(3)
                        .and_then(|s| s.parse().ok())
                        .ok_or_else(|| {
                            gamespace_agate::GameSpaceError::InvalidConfiguration(
                                "Usage: gamespace_cli touch get <mode_int>".into(),
                            )
                        })?;
                    let val = km.touch.get_mode(mode)?;
                    println!("{{\"mode\":{},\"value\":{}}}", mode, val);
                }
                _ => {
                    return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(
                        "Usage: gamespace_cli touch <apply|reset|get> ...".into(),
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
            return Err(gamespace_agate::GameSpaceError::InvalidConfiguration(format!(
                "Unknown command '{}'",
                unknown
            )));
        }
    }

    Ok(())
}

fn main() {
    init_logging();
    let args: Vec<String> = env::args().collect();
    if let Err(e) = run(&args) {
        eprintln!("Error: {}", e);
        process::exit(1);
    }
}
