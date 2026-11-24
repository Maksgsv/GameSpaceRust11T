use std::env;
use std::process;

use gamespace_agate::guard::daemon::{GuardConfig, WatchdogDaemon};

fn init_logging() {
    #[cfg(target_os = "android")]
    android_logger::init_once(
        android_logger::Config::default()
            .with_max_level(log::LevelFilter::Info)
            .with_tag("GameSpaceGuard"),
    );
}

fn parse_args() -> GuardConfig {
    let mut cfg = GuardConfig::default();
    let args: Vec<String> = env::args().collect();
    let mut i = 1;
    let mut pos_idx = 0;

    while i < args.len() {
        match args[i].as_str() {
            "--pid" => {
                if let Some(v) = args.get(i + 1).and_then(|s| s.parse::<i32>().ok()) {
                    cfg.app_pid = Some(v);
                }
                i += 2;
            }
            "--floor" => {
                if let Some(v) = args.get(i + 1).and_then(|s| s.parse::<u8>().ok()) {
                    cfg.battery_floor_percent = v;
                }
                i += 2;
            }
            "--bat-max" => {
                if let Some(v) = args.get(i + 1).and_then(|s| s.parse::<f32>().ok()) {
                    cfg.max_battery_temp_c = v;
                }
                i += 2;
            }
            "--soc-max" => {
                if let Some(v) = args.get(i + 1).and_then(|s| s.parse::<f32>().ok()) {
                    cfg.max_soc_temp_c = v;
                }
                i += 2;
            }
            "--timeout" => {
                if let Some(v) = args.get(i + 1).and_then(|s| s.parse::<u64>().ok()) {
                    cfg.heartbeat_timeout_secs = v;
                }
                i += 2;
            }
            arg => {
                match pos_idx {
                    0 => cfg.app_pid = arg.parse::<i32>().ok(),
                    1 => {
                        if let Ok(v) = arg.parse::<u8>() {
                            cfg.battery_floor_percent = v;
                        }
                    }
                    2 => {
                        if let Ok(v) = arg.parse::<f32>() {
                            cfg.max_battery_temp_c = v;
                        }
                    }
                    3 => {
                        if let Ok(v) = arg.parse::<f32>() {
                            cfg.max_soc_temp_c = v;
                        }
                    }
                    _ => {}
                }
                pos_idx += 1;
                i += 1;
            }
        }
    }

    cfg
}

fn main() {
    init_logging();
    let cfg = parse_args();
    let mut daemon = WatchdogDaemon::new(cfg);
    if let Err(e) = daemon.run() {
        log::error!("Watchdog daemon terminated with error: {}", e);
        process::exit(1);
    }
}
