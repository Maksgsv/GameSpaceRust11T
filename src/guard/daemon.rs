use std::fs;
use std::path::{Path, PathBuf};
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::error::Result;
use crate::kernel::io::{is_pid_alive, set_mode_and_owner};
use crate::kernel::power::PowerSafetyConfig;
use crate::kernel::snapshot::{KernelSnapshot, DEFAULT_AGATE_DIR};
use crate::kernel::KernelManager;

pub const HEARTBEAT_FILE: &str = "guard.heartbeat";
pub const STOP_FILE: &str = "guard.stop";
pub const PID_FILE: &str = "guard.pid";

#[derive(Debug, Clone)]
pub struct GuardConfig {
    /// Monitored Android application PID (if set, exit + revert immediately if PID dies).
    pub app_pid: Option<i32>,
    /// Root-only state directory (`0o700`), defaulting to `/data/adb/agate`.
    pub state_dir: PathBuf,
    pub battery_floor_percent: u8,
    pub battery_hysteresis_percent: u8,
    pub max_battery_temp_c: f32,
    pub max_soc_temp_c: f32,
    /// Poll interval in seconds.
    pub poll_interval_secs: u64,
    /// Maximum age of heartbeat before assuming app crashed/frozen.
    pub heartbeat_timeout_secs: u64,
}

impl Default for GuardConfig {
    fn default() -> Self {
        Self {
            app_pid: None,
            state_dir: PathBuf::from(DEFAULT_AGATE_DIR),
            battery_floor_percent: 20,
            battery_hysteresis_percent: 5,
            max_battery_temp_c: 48.0,
            max_soc_temp_c: 85.0,
            poll_interval_secs: 5,
            heartbeat_timeout_secs: 20,
        }
    }
}

pub struct WatchdogDaemon {
    config: GuardConfig,
    kernel: KernelManager,
}

impl WatchdogDaemon {
    pub fn new(mut config: GuardConfig) -> Self {
        // Enforce sane physical safety bounds (battery 45-55C, SoC 78-95C) so Dimensity 1200 load spikes (~70-73C) never false-trip.
        config.battery_floor_percent = config.battery_floor_percent.clamp(10, 50);
        config.max_battery_temp_c = config.max_battery_temp_c.clamp(45.0, 55.0);
        config.max_soc_temp_c = config.max_soc_temp_c.clamp(78.0, 95.0);

        let mut kernel = KernelManager::with_state_dir(&config.state_dir);
        kernel.power = crate::kernel::power::PowerController::with_state_dir(
            PowerSafetyConfig {
                floor_percent: config.battery_floor_percent,
                hysteresis_percent: config.battery_hysteresis_percent,
                max_battery_temp_c: config.max_battery_temp_c,
            },
            &config.state_dir,
        );
        Self { config, kernel }
    }

    pub fn config(&self) -> &GuardConfig {
        &self.config
    }

    pub fn heartbeat_path(dir: &Path) -> PathBuf {
        dir.join(HEARTBEAT_FILE)
    }

    pub fn stop_path(dir: &Path) -> PathBuf {
        dir.join(STOP_FILE)
    }

    pub fn pid_path(dir: &Path) -> PathBuf {
        dir.join(PID_FILE)
    }

    /// Writes a fresh heartbeat timestamp in `/data/adb/agate/guard.heartbeat` (mode `0600`).
    pub fn touch_heartbeat(dir: &Path) -> Result<()> {
        KernelSnapshot::ensure_secure_dir(dir)?;
        let path = Self::heartbeat_path(dir);
        let now = current_epoch_secs();
        fs::write(&path, format!("{}\n", now))
            .map_err(|e| crate::error::GameSpaceError::KernelIo(path.to_string_lossy().into_owned(), e))?;
        let _ = set_mode_and_owner(&path.to_string_lossy(), Some(0o600), None, None);
        Ok(())
    }

    /// Signals a running guard daemon to stop cleanly (removes stop/pid files carefully).
    pub fn request_stop(dir: &Path) -> Result<()> {
        KernelSnapshot::ensure_secure_dir(dir)?;
        let path = Self::stop_path(dir);
        fs::write(&path, "1\n")
            .map_err(|e| crate::error::GameSpaceError::KernelIo(path.to_string_lossy().into_owned(), e))?;
        let _ = set_mode_and_owner(&path.to_string_lossy(), Some(0o600), None, None);
        Ok(())
    }

    /// Runs the safety monitor loop. Blocks until stop file, PID exit, heartbeat timeout, or thermal trip.
    pub fn run(&mut self) -> Result<()> {
        KernelSnapshot::ensure_secure_dir(&self.config.state_dir)?;
        let stop_path = Self::stop_path(&self.config.state_dir);
        let pid_path = Self::pid_path(&self.config.state_dir);
        let _ = fs::remove_file(&stop_path);

        let my_pid = std::process::id();
        let _ = fs::write(&pid_path, format!("{}\n", my_pid));
        let _ = set_mode_and_owner(&pid_path.to_string_lossy(), Some(0o600), None, None);

        let started_epoch = current_epoch_secs();
        log::info!(
            "Watchdog daemon started (pid={}, app_pid={:?}, floor={}%, bat_max={:.1}C, soc_max={:.1}C, hb_timeout={}s)",
            my_pid,
            self.config.app_pid,
            self.config.battery_floor_percent,
            self.config.max_battery_temp_c,
            self.config.max_soc_temp_c,
            self.config.heartbeat_timeout_secs
        );

        let poll_dur = Duration::from_secs(self.config.poll_interval_secs.max(1));

        loop {
            // 1. Clean exit requested via stop file
            if stop_path.exists() {
                log::info!("Stop file detected; exiting watchdog cleanly");
                let _ = fs::remove_file(&stop_path);
                break;
            }

            // 2. Monitored app process exit / force-stop detection
            if let Some(pid) = self.config.app_pid {
                if !is_pid_alive(pid) {
                    log::warn!("App PID {} vanished; executing emergency stock revert", pid);
                    self.emergency_revert();
                    break;
                }
            }

            // 3. Heartbeat timeout check (covers frozen process or stale orphaned tuning)
            let now = current_epoch_secs();
            if let Some(age) = self.heartbeat_age_secs(now, started_epoch) {
                if age > self.config.heartbeat_timeout_secs {
                    log::warn!(
                        "Heartbeat stale ({}s > {}s); executing emergency stock revert",
                        age,
                        self.config.heartbeat_timeout_secs
                    );
                    self.emergency_revert();
                    break;
                }
            }

            // 4. Battery floor & battery temperature safety check (charge-stop cutoff)
            if let Err(e) = self.kernel.power.tick_safety_monitor() {
                log::debug!("Power tick skipped/unavailable: {}", e);
            }

            // 5. SoC thermal safety net using cached thermal zones (mtktscpu / mtktsAP)
            if let Some(soc_temp) = self.kernel.read_max_soc_temp_c() {
                if soc_temp >= self.config.max_soc_temp_c {
                    log::warn!(
                        "CRITICAL SoC THERMAL TRIP: {:.1}C >= {:.1}C; restoring stock kernel defaults",
                        soc_temp,
                        self.config.max_soc_temp_c
                    );
                    self.emergency_revert();
                    break;
                }
            }

            // 6. Battery severe overheat safety net -> full revert
            if let Ok(bat_temp) = self.kernel.power.read_battery_temperature() {
                if bat_temp >= self.config.max_battery_temp_c {
                    log::warn!(
                        "CRITICAL BATTERY THERMAL TRIP: {:.1}C >= {:.1}C; restoring stock kernel defaults",
                        bat_temp,
                        self.config.max_battery_temp_c
                    );
                    self.emergency_revert();
                    break;
                }
            }

            thread::sleep(poll_dur);
        }

        let _ = fs::remove_file(&pid_path);
        Ok(())
    }

    fn heartbeat_age_secs(&self, now_epoch: u64, started_epoch: u64) -> Option<u64> {
        let hb_path = Self::heartbeat_path(&self.config.state_dir);
        if let Ok(raw) = fs::read_to_string(&hb_path) {
            if let Ok(last_beat) = raw.trim().parse::<u64>() {
                return Some(now_epoch.saturating_sub(last_beat));
            }
            if let Ok(meta) = fs::metadata(&hb_path) {
                if let Ok(modified) = meta.modified() {
                    if let Ok(elapsed) = SystemTime::now().duration_since(modified) {
                        return Some(elapsed.as_secs());
                    }
                }
            }
        }
        // If no heartbeat file was ever written since guard started, enforce startup grace timeout
        if self.config.app_pid.is_none() {
            return Some(now_epoch.saturating_sub(started_epoch));
        }
        Some(now_epoch.saturating_sub(started_epoch))
    }

    fn emergency_revert(&mut self) {
        if let Err(e) = self.kernel.restore_default_mode() {
            log::error!("Emergency restore finished with warning: {}", e);
        } else {
            log::info!("Emergency stock kernel revert completed");
        }
        let hb_path = Self::heartbeat_path(&self.config.state_dir);
        let _ = fs::remove_file(&hb_path);
    }
}

pub fn current_epoch_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}
