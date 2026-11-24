//! Root Watchdog and Safety Daemon
//!
//! Operates independently in elevated background context to guarantee device
//! safety: monitors heartbeat, thermal thresholds, battery floor, and
//! automatically executes hardware rollback if host application terminates.

use crate::config::AppConfig;
use crate::error::Result;
use crate::kernel::thermal::ThermalController;
use crate::kernel::KernelManager;
use std::fs;
use std::path::Path;
use std::thread::sleep;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const HEARTBEAT_FILE: &str = "/data/adb/agate/heartbeat";
pub const STOP_GUARD_FILE: &str = "/data/adb/agate/stop_guard";
pub const HEARTBEAT_TIMEOUT_SECS: u64 = 30;

pub struct WatchdogDaemon {
    kernel: KernelManager,
    config: AppConfig,
    is_active: bool,
}

impl WatchdogDaemon {
    pub fn new() -> Self {
        Self {
            kernel: KernelManager::new(),
            config: AppConfig::load_or_default(),
            is_active: true,
        }
    }

    /// Update or create heartbeat file
    pub fn ping_heartbeat() -> Result<()> {
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap_or_default()
            .as_secs();

        if let Some(parent) = Path::new(HEARTBEAT_FILE).parent() {
            let _ = fs::create_dir_all(parent);
        }

        let _ = fs::write(HEARTBEAT_FILE, format!("{}\n", now));
        Ok(())
    }

    /// Read last heartbeat timestamp
    pub fn read_heartbeat_timestamp() -> u64 {
        if let Ok(content) = fs::read_to_string(HEARTBEAT_FILE) {
            if let Ok(ts) = content.trim().parse::<u64>() {
                return ts;
            }
        }
        0
    }

    /// Run daemon loop synchronously (intended for standalone binary or background thread)
    pub fn run_loop(&mut self) {
        log::info!("GameSpace Root Watchdog Daemon started.");
        println!("GameSpace Root Watchdog Daemon started.");

        // Clear stop flag if present
        let _ = fs::remove_file(STOP_GUARD_FILE);

        let mut tick_counter: u64 = 0;

        while self.is_active {
            sleep(Duration::from_secs(1));
            tick_counter += 1;

            // 1. Check for explicit stop signal
            if Path::new(STOP_GUARD_FILE).exists() {
                log::info!("Stop signal detected. Reverting hardware and exiting watchdog.");
                println!("Stop signal detected. Reverting hardware and exiting watchdog.");
                let _ = self.kernel.restore_default_mode();
                let _ = fs::remove_file(STOP_GUARD_FILE);
                let _ = fs::remove_file(HEARTBEAT_FILE);
                break;
            }

            // 2. Heartbeat check (every 5 seconds)
            if tick_counter % 5 == 0 {
                let last_beat = Self::read_heartbeat_timestamp();
                let now = SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .unwrap_or_default()
                    .as_secs();

                if last_beat > 0 && now > last_beat + HEARTBEAT_TIMEOUT_SECS {
                    log::warn!(
                        "Heartbeat timed out! Last beat was {}s ago (threshold {}s). Initiating emergency rollback.",
                        now.saturating_sub(last_beat),
                        HEARTBEAT_TIMEOUT_SECS
                    );
                    println!("Heartbeat timeout! Initiating emergency rollback.");
                    let _ = self.kernel.restore_default_mode();
                    let _ = fs::remove_file(HEARTBEAT_FILE);
                    break;
                }
            }

            // 3. Thermal safety net (every second)
            let battery_temp = self.kernel.power.read_battery_temperature().unwrap_or_else(|_| ThermalController::get_battery_temp_c());
            let soc_temp = ThermalController::get_soc_temp_c();

            if battery_temp > self.config.global_thermal_safety_temp
                || soc_temp > self.config.global_soc_safety_temp
            {
                log::warn!(
                    "SAFETY TRIP: Battery {:.1} C (limit {:.1}), SoC {:.1} C (limit {:.1}). Disengaging bypass.",
                    battery_temp,
                    self.config.global_thermal_safety_temp,
                    soc_temp,
                    self.config.global_soc_safety_temp
                );
                let _ = ThermalController::restore_thermal_defaults();
                let _ = self.kernel.power.disable_charge_stop();
            }

            // 4. Battery floor monitor
            let _ = self.kernel.power.tick_safety_monitor();
        }

        log::info!("Watchdog daemon terminated safely.");
    }
}
