use std::fs;
use std::path::{Path, PathBuf};
use std::thread;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use crate::error::Result;
#[cfg(unix)]
use crate::kernel::io::signal_cli_subcommand;
use crate::kernel::io::{
    is_package_process_alive, is_pid_alive, set_process_oom_score_adj, write_atomic_secure,
};
use crate::kernel::power::PowerSafetyConfig;
use crate::kernel::snapshot::{KernelSnapshot, DEFAULT_AGATE_DIR};
use crate::kernel::KernelManager;

pub const HEARTBEAT_FILE: &str = "guard.heartbeat";
pub const STOP_FILE: &str = "guard.stop";
pub const PID_FILE: &str = "guard.pid";

#[derive(Debug, Clone)]
pub struct GuardConfig {
    pub app_pid: Option<i32>,
    pub game_package: Option<String>,
    pub state_dir: PathBuf,
    pub battery_floor_percent: u8,
    pub battery_hysteresis_percent: u8,
    pub max_battery_temp_c: f32,
    pub max_soc_temp_c: f32,
    pub poll_interval_secs: u64,
    pub heartbeat_timeout_secs: u64,
    pub app_death_grace_secs: u64,
}

impl Default for GuardConfig {
    fn default() -> Self {
        Self {
            app_pid: None,
            game_package: None,
            state_dir: PathBuf::from(DEFAULT_AGATE_DIR),
            battery_floor_percent: 20,
            battery_hysteresis_percent: 5,
            max_battery_temp_c: 48.0,
            max_soc_temp_c: 85.0,
            poll_interval_secs: 5,
            heartbeat_timeout_secs: 25,
            app_death_grace_secs: 90,
        }
    }
}

impl GuardConfig {

    pub fn from_args(args: &[String]) -> Self {
        let mut cfg = Self::default();
        let mut i = 0;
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
                "--game-pkg" => {
                    if let Some(pkg) = args.get(i + 1) {
                        let trimmed = pkg.trim();
                        if !trimmed.is_empty() {
                            cfg.game_package = Some(trimmed.to_string());
                        }
                    }
                    i += 2;
                }
                "--app-grace" => {
                    if let Some(v) = args.get(i + 1).and_then(|s| s.parse::<u64>().ok()) {
                        cfg.app_death_grace_secs = v;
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
}

pub struct WatchdogDaemon {
    config: GuardConfig,
    kernel: KernelManager,
}

impl WatchdogDaemon {
    pub fn new(mut config: GuardConfig) -> Self {
        config.app_pid = config.app_pid.filter(|&pid| pid > 1);
        config.battery_floor_percent = config.battery_floor_percent.clamp(10, 50);
        let bat = if config.max_battery_temp_c.is_finite() {
            config.max_battery_temp_c
        } else {
            48.0
        };
        let soc = if config.max_soc_temp_c.is_finite() {
            config.max_soc_temp_c
        } else {
            85.0
        };
        config.max_battery_temp_c = bat.clamp(45.0, 55.0);
        config.max_soc_temp_c = soc.clamp(78.0, 95.0);
        config.heartbeat_timeout_secs = config.heartbeat_timeout_secs.clamp(10, 120);
        config.app_death_grace_secs = config.app_death_grace_secs.clamp(15, 300);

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

    pub fn touch_heartbeat(dir: &Path) -> Result<()> {
        KernelSnapshot::ensure_secure_dir(dir)?;
        let path = Self::heartbeat_path(dir);
        let now = current_epoch_secs();
        write_atomic_secure(&path, &format!("{}\n", now), 0o600)?;
        Ok(())
    }

    pub fn request_stop(dir: &Path) -> Result<()> {
        KernelSnapshot::ensure_secure_dir(dir)?;
        let path = Self::stop_path(dir);
        write_atomic_secure(&path, "1\n", 0o600)?;
        Ok(())
    }

    pub fn run(&mut self) -> Result<()> {
        KernelSnapshot::ensure_secure_dir(&self.config.state_dir)?;
        let stop_path = Self::stop_path(&self.config.state_dir);
        let pid_path = Self::pid_path(&self.config.state_dir);
        let _ = fs::remove_file(&stop_path);

        let my_pid = std::process::id();
        let _ = write_atomic_secure(&pid_path, &format!("{}\n", my_pid), 0o600);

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
        let mut app_vanished_since: Option<u64> = None;

        loop {

            if stop_path.exists() {
                log::info!("Stop file detected; exiting watchdog cleanly");
                let _ = fs::remove_file(&stop_path);
                let _ = fs::remove_file(Self::heartbeat_path(&self.config.state_dir));
                break;
            }

            let now = current_epoch_secs();
            let mut in_restart_grace = false;
            if let Some(pid) = self.config.app_pid {
                if is_pid_alive(pid) {
                    app_vanished_since = None;
                    let _ = set_process_oom_score_adj(pid, 50);
                } else {
                    let game_alive = self
                        .config
                        .game_package
                        .as_deref()
                        .map(is_package_process_alive)
                        .unwrap_or(false);
                    if game_alive {
                        let vanished_at = *app_vanished_since.get_or_insert(now);
                        let vanished_elapsed = now.saturating_sub(vanished_at);
                        if vanished_elapsed >= self.config.app_death_grace_secs {
                            log::warn!(
                                "App PID {} vanished for {}s >= grace {}s; executing emergency stock revert",
                                pid,
                                vanished_elapsed,
                                self.config.app_death_grace_secs
                            );
                            self.emergency_revert();
                            break;
                        }
                        if vanished_elapsed == 0 {
                            log::warn!(
                                "App PID {} vanished while game alive; holding tuning for {}s restart grace",
                                pid,
                                self.config.app_death_grace_secs
                            );
                        }
                        in_restart_grace = true;
                    } else {
                        log::warn!("App PID {} vanished; executing emergency stock revert", pid);
                        self.emergency_revert();
                        break;
                    }
                }
            }

            if !in_restart_grace {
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
            }

            if let Err(e) = self.kernel.power.tick_safety_monitor() {
                log::debug!("Power tick skipped/unavailable: {}", e);
            }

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

        if fs::read_to_string(&pid_path)
            .ok()
            .and_then(|s| s.trim().parse::<u32>().ok())
            == Some(my_pid)
        {
            let _ = fs::remove_file(&pid_path);
        }
        Ok(())
    }

    pub fn evaluate_heartbeat_age_secs(hb_path: &Path, now_mono: u64, started_mono: u64) -> u64 {
        let since_start = now_mono.saturating_sub(started_mono);
        if let Ok(raw) = fs::read_to_string(hb_path) {
            if let Ok(last_beat) = raw.trim().parse::<u64>() {
                if last_beat <= now_mono.saturating_add(2) {
                    let effective_beat = last_beat.max(started_mono);
                    return now_mono.saturating_sub(effective_beat);
                }
            }
            if let Ok(meta) = fs::metadata(hb_path) {
                if let Ok(modified) = meta.modified() {
                    if let Ok(elapsed) = SystemTime::now().duration_since(modified) {
                        return elapsed.as_secs().min(since_start);
                    }
                }
            }
        }
        since_start
    }

    fn heartbeat_age_secs(&self, now_mono: u64, started_mono: u64) -> Option<u64> {
        let hb_path = Self::heartbeat_path(&self.config.state_dir);
        Some(Self::evaluate_heartbeat_age_secs(
            &hb_path,
            now_mono,
            started_mono,
        ))
    }

    fn emergency_revert(&mut self) {
        #[cfg(unix)]
        {
            let killed = signal_cli_subcommand("uinput-daemon", libc::SIGTERM);
            if killed > 0 {
                thread::sleep(Duration::from_millis(150));
                signal_cli_subcommand("uinput-daemon", libc::SIGKILL);
            }
        }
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
    #[cfg(unix)]
    {
        let mut ts = libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        };
        let rc = unsafe { libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut ts) };
        if rc == 0 && ts.tv_sec >= 0 {
            return (ts.tv_sec as u64).max(1);
        }
    }
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs().max(1))
        .unwrap_or(1)
}
