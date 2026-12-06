pub mod display;
pub mod fpsgo;
pub mod io;
pub mod power;
pub mod ppm;
pub mod snapshot;
pub mod thermal;
pub mod touch;
pub mod uclamp;
pub mod uinput;

use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

use self::display::DisplayController;
use self::fpsgo::FpsgoController;
use self::io::{set_mode_and_owner, ThermalZones};
use self::power::{PowerController, PowerSafetyConfig};
use self::ppm::PpmController;
use self::snapshot::{KernelSnapshot, DEFAULT_AGATE_DIR};
use self::thermal::ThermalController;
use self::touch::{TouchController, TouchPreset};
use self::uclamp::UclampManager;
use crate::error::Result;

const TUNING_ACTIVE_FILE: &str = "tuning.active";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum PerformanceLevel {
    BatterySaver,
    Balanced,
    Extreme,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TuningOptions {
    pub level: PerformanceLevel,
    pub thermal_bypass: bool,
    pub fpsgo_off: bool,
    pub charge_stop: bool,
    pub touch_boost: bool,
    pub touch_preset: TouchPreset,
    pub target_refresh_rate: Option<u32>,
    #[serde(default)]
    pub battery_floor_percent: Option<u8>,
    #[serde(default)]
    pub max_battery_temp_c: Option<f32>,
}

impl Default for TuningOptions {
    fn default() -> Self {
        Self {
            level: PerformanceLevel::Extreme,
            thermal_bypass: true,
            fpsgo_off: true,
            charge_stop: true,
            touch_boost: true,
            touch_preset: TouchPreset::default(),
            target_refresh_rate: Some(120),
            battery_floor_percent: None,
            max_battery_temp_c: None,
        }
    }
}

pub struct KernelManager {
    pub snapshot: Option<KernelSnapshot>,
    pub touch: TouchController,
    pub power: PowerController,
    pub zones: ThermalZones,
    zones_probed: bool,
    pub current_level: PerformanceLevel,
    state_dir: PathBuf,
}

impl Default for KernelManager {
    fn default() -> Self {
        Self::new()
    }
}

impl KernelManager {
    pub fn new() -> Self {
        Self::with_state_dir(Path::new(DEFAULT_AGATE_DIR))
    }

    pub fn with_state_dir(state_dir: &Path) -> Self {
        Self {
            snapshot: None,
            touch: TouchController::new(),
            power: PowerController::with_state_dir(PowerSafetyConfig::default(), state_dir),
            zones: ThermalZones::default(),
            zones_probed: false,
            current_level: PerformanceLevel::Balanced,
            state_dir: state_dir.to_path_buf(),
        }
    }

    fn tuning_active_path(&self) -> PathBuf {
        self.state_dir.join(TUNING_ACTIVE_FILE)
    }

    pub fn is_tuning_active(&self) -> bool {
        self.tuning_active_path().exists()
    }

    fn mark_tuning_active(&self, active: bool) {
        let path = self.tuning_active_path();
        if active {
            let _ = KernelSnapshot::ensure_secure_dir(&self.state_dir);
            let _ = fs::write(&path, "1\n");
            let _ = set_mode_and_owner(&path.to_string_lossy(), Some(0o600), None, None);
        } else if path.exists() {
            let _ = fs::remove_file(&path);
        }
    }

    pub fn ensure_snapshot(&mut self) -> Result<()> {
        if let Some(existing) = &self.snapshot {
            if existing.boot_id == KernelSnapshot::read_boot_id() {
                return Ok(());
            }
        }
        let snap = KernelSnapshot::load_or_capture(&self.state_dir)?;
        self.snapshot = Some(snap);
        Ok(())
    }

    pub fn reconcile_startup_state(&mut self, active_game_running: bool) -> Result<bool> {
        if active_game_running {
            log::info!("Startup reconcile skipped: active game session detected");
            return Ok(false);
        }

        let needs_revert = self.is_tuning_active()
            || !UclampManager::is_clean_baseline()
            || self.power.is_suspended()
            || self.touch.is_game_mode_active();

        if needs_revert {
            log::warn!("Detected dirty kernel state from prior session; restoring stock defaults");
            self.restore_default_mode()?;
            return Ok(true);
        }
        Ok(false)
    }

    pub fn apply_profile(&mut self, opts: &TuningOptions) -> Result<()> {
        self.power
            .update_safety_config(opts.battery_floor_percent, opts.max_battery_temp_c);
        self.ensure_snapshot()?;
        self.mark_tuning_active(true);

        if let Err(err) = self.apply_profile_inner(opts) {
            log::error!("Tuning application failed ({}); rolling back to stock", err);
            let _ = self.restore_default_mode();
            return Err(err);
        }

        self.current_level = opts.level;
        Ok(())
    }

    fn apply_profile_inner(&mut self, opts: &TuningOptions) -> Result<()> {
        match opts.level {
            PerformanceLevel::Extreme => {
                if opts.thermal_bypass {
                    ThermalController::disable_thermal_throttling()?;
                } else {
                    ThermalController::restore_thermal_defaults()?;
                }
                UclampManager::apply_gaming_mode()?;
                PpmController::lock_max_frequencies()?;
                if opts.fpsgo_off {
                    FpsgoController::disable_throttling()?;
                } else {
                    FpsgoController::apply_balanced()?;
                }
            }
            PerformanceLevel::Balanced => {
                if opts.thermal_bypass {
                    ThermalController::disable_thermal_throttling()?;
                } else {
                    ThermalController::restore_thermal_defaults()?;
                }
                UclampManager::apply_balanced_mode()?;
                PpmController::apply_balanced_frequencies()?;
                if opts.fpsgo_off {
                    FpsgoController::disable_throttling()?;
                } else {
                    FpsgoController::apply_balanced()?;
                }
            }
            PerformanceLevel::BatterySaver => {
                self.restore_default_mode()?;
                if let Some(hz) = opts.target_refresh_rate {
                    if hz > 0 {
                        if let Err(e) = DisplayController::apply_refresh_rate(hz) {
                            log::warn!("Refresh rate setting skipped in BatterySaver: {}", e);
                        } else {
                            self.mark_tuning_active(true);
                        }
                    }
                }
                return Ok(());
            }
        }

        if opts.touch_boost {
            if let Err(e) = self.touch.apply_preset(opts.touch_preset.clone()) {
                log::warn!("Touch preset skipped/non-fatal: {}", e);
            }
        } else {
            let _ = self.touch.restore_stock();
        }

        if opts.charge_stop {
            match self.power.enable_charge_stop() {
                Ok(true) => {}
                Ok(false) => log::info!("Charge-stop skipped due to battery safety floor/temp"),
                Err(e) => log::warn!("Charge-stop non-fatal error: {}", e),
            }
        } else {
            let _ = self.power.disable_charge_stop();
        }

        if let Some(hz) = opts.target_refresh_rate {
            if hz > 0 {
                if let Err(e) = DisplayController::apply_refresh_rate(hz) {
                    log::warn!("Refresh rate setting skipped: {}", e);
                }
            }
        }

        Ok(())
    }

    pub fn apply_extreme_mode(&mut self) -> Result<()> {
        self.apply_profile(&TuningOptions::default())?;
        log::info!("Applied Extreme Performance Mode");
        Ok(())
    }

    pub fn apply_balanced_mode(&mut self) -> Result<()> {
        let opts = TuningOptions {
            level: PerformanceLevel::Balanced,
            thermal_bypass: false,
            fpsgo_off: false,
            charge_stop: false,
            touch_boost: true,
            touch_preset: TouchPreset::default(),
            target_refresh_rate: Some(120),
            battery_floor_percent: None,
            max_battery_temp_c: None,
        };
        self.apply_profile(&opts)?;
        log::info!("Applied Balanced Mode");
        Ok(())
    }

    pub fn restore_default_mode(&mut self) -> Result<()> {
        if self.snapshot.is_none() {
            if let Ok(snap) = KernelSnapshot::load_or_capture(&self.state_dir) {
                self.snapshot = Some(snap);
            }
        }

        let mut first_err: Option<crate::error::GameSpaceError> = None;
        let mut track = |res: Result<()>| {
            if let Err(e) = res {
                log::warn!("Restore step reported warning: {}", e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
        };

        track(PpmController::restore_default_governor());
        track(ThermalController::restore_thermal_defaults());
        track(FpsgoController::restore_defaults());

        let (top_min, fg_min) = self
            .snapshot
            .as_ref()
            .map(|s| {
                (
                    Some(s.top_app_uclamp_min.as_str()),
                    Some(s.fg_uclamp_min.as_str()),
                )
            })
            .unwrap_or((None, None));
        track(UclampManager::restore_stock(top_min, fg_min));

        let _ = self.touch.restore_stock();
        let _ = self.power.disable_charge_stop();
        self.power.reset_hysteresis();
        let _ = DisplayController::restore_default_refresh_rate();

        if let Some(snap) = &self.snapshot {
            track(snap.revert_all());
        }

        self.mark_tuning_active(false);
        self.current_level = PerformanceLevel::Balanced;
        log::info!("Restored full stock kernel defaults across all subsystems");

        match first_err {
            Some(e) => Err(e),
            None => Ok(()),
        }
    }

    pub fn read_max_soc_temp_c(&mut self) -> Option<f32> {
        if !self.zones_probed
            && self.zones.cpu_zone_temp_path.is_none()
            && self.zones.ap_zone_temp_path.is_none()
        {
            self.zones = ThermalZones::load_cached_or_discover(&self.state_dir);
            self.zones_probed = true;
        }
        self.zones.max_soc_temp_c()
    }

    pub fn read_telemetry_snapshot(&mut self) -> TelemetrySnapshot {
        let cpu_little_mhz =
            read_u64_sysfs("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq")
                .map(|k| k / 1000);
        let cpu_big_mhz = read_u64_sysfs("/sys/devices/system/cpu/cpu4/cpufreq/scaling_cur_freq")
            .map(|k| k / 1000);
        let cpu_prime_mhz = read_u64_sysfs("/sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq")
            .map(|k| k / 1000)
            .or(cpu_big_mhz)
            .or(cpu_little_mhz);

        TelemetrySnapshot {
            soc_temp_c: self.read_max_soc_temp_c(),
            bat_temp_c: self.power.read_battery_temperature().ok(),
            battery_pct: self.power.read_battery_capacity().ok(),
            voltage_now_uv: read_u64_sysfs("/sys/class/power_supply/battery/voltage_now"),
            current_now_ua: self.power.read_current_now_ua().ok(),
            charge_stop: self.power.read_suspended_opt(),
            cpu_little_mhz,
            cpu_big_mhz,
            cpu_prime_mhz,
            gpu_mhz: read_gpu_freq_mhz(),
            gpu_load_pct: read_gpu_load_pct(),
            display_fps: read_u64_sysfs(
                "/sys/devices/virtual/mi_display/disp_feature/disp-DSI-0/dynamic_fps",
            ),
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct TelemetrySnapshot {
    pub soc_temp_c: Option<f32>,
    pub bat_temp_c: Option<f32>,
    pub battery_pct: Option<u8>,
    pub voltage_now_uv: Option<u64>,
    pub current_now_ua: Option<i64>,
    pub charge_stop: Option<bool>,
    pub cpu_little_mhz: Option<u64>,
    pub cpu_big_mhz: Option<u64>,
    pub cpu_prime_mhz: Option<u64>,
    pub gpu_mhz: Option<u64>,
    pub gpu_load_pct: Option<u64>,
    pub display_fps: Option<u64>,
}

fn read_u64_sysfs(path: &str) -> Option<u64> {
    crate::kernel::io::read_node(path)
        .ok()?
        .trim()
        .parse::<u64>()
        .ok()
}

fn read_gpu_freq_mhz() -> Option<u64> {

    let raw = crate::kernel::io::read_node("/sys/kernel/ged/hal/current_freqency").ok()?;
    let mut parts = raw.split_whitespace();
    let first = parts.next()?.parse::<u64>().ok()?;
    let khz = parts
        .next()
        .and_then(|s| s.parse::<u64>().ok())
        .unwrap_or(first);
    Some(khz / 1000)
}

fn read_gpu_load_pct() -> Option<u64> {
    let gpu_loading = crate::kernel::io::read_node("/sys/module/ged/parameters/gpu_loading")
        .ok()
        .and_then(|raw| raw.trim().parse::<u64>().ok());
    if let Some(v) = gpu_loading {
        if v > 0 {
            return Some(v.min(100));
        }
    }
    if let Ok(raw) = crate::kernel::io::read_node("/sys/kernel/ged/hal/gpu_utilization") {
        if let Some(v) = raw
            .split_whitespace()
            .next()
            .and_then(|s| s.parse::<u64>().ok())
        {
            return Some(v.min(100));
        }
    }
    gpu_loading.map(|v| v.min(100))
}
