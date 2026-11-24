pub mod display;
pub mod fpsgo;
pub mod io;
pub mod ppm;
pub mod power;
pub mod snapshot;
pub mod thermal;
pub mod touch;
pub mod uclamp;

use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

use self::display::DisplayController;
use self::fpsgo::FpsgoController;
use self::io::{set_mode_and_owner, ThermalZones};
use self::ppm::PpmController;
use self::power::{PowerController, PowerSafetyConfig};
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
}

impl Default for TuningOptions {
    fn default() -> Self {
        Self {
            level: PerformanceLevel::Extreme,
            thermal_bypass: true,
            fpsgo_off: true,
            charge_stop: true,
            touch_boost: true,
            touch_preset: TouchPreset::extreme(),
            target_refresh_rate: Some(120),
        }
    }
}

pub struct KernelManager {
    pub snapshot: Option<KernelSnapshot>,
    pub touch: TouchController,
    pub power: PowerController,
    pub zones: ThermalZones,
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
            zones: ThermalZones::discover(),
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

    /// Loads existing clean-boot snapshot for the current boot ID, or captures one before writes.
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

    /// Reconciles startup kernel state after app relaunch; skips if a game is actively running
    /// in the foreground so opening the dashboard mid-game never reverts active tuning.
    pub fn reconcile_startup_state(&mut self, active_game_running: bool) -> Result<bool> {
        if active_game_running {
            log::info!("Startup reconcile skipped: active game session detected");
            return Ok(false);
        }

        let needs_revert = self.is_tuning_active()
            || !UclampManager::is_clean_baseline()
            || self.power.is_suspended();

        if needs_revert {
            log::warn!("Detected dirty kernel state from prior session; restoring stock defaults");
            self.restore_default_mode()?;
            return Ok(true);
        }
        Ok(false)
    }

    /// Applies full custom profile options atomically (snapshot first, rollback on core failure).
    pub fn apply_profile(&mut self, opts: &TuningOptions) -> Result<()> {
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
                UclampManager::apply_gaming_mode()?;
                PpmController::lock_max_frequencies()?;
                if opts.fpsgo_off {
                    FpsgoController::disable_throttling()?;
                } else {
                    FpsgoController::apply_balanced()?;
                }
                if opts.thermal_bypass {
                    ThermalController::disable_thermal_throttling()?;
                } else {
                    ThermalController::restore_thermal_defaults()?;
                }
            }
            PerformanceLevel::Balanced => {
                UclampManager::apply_balanced_mode()?;
                PpmController::apply_balanced_frequencies()?;
                FpsgoController::apply_balanced()?;
                if opts.thermal_bypass {
                    ThermalController::disable_thermal_throttling()?;
                } else {
                    ThermalController::restore_thermal_defaults()?;
                }
            }
            PerformanceLevel::BatterySaver => {
                self.restore_default_mode()?;
                self.mark_tuning_active(false);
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

    /// Convenience preset matching full-performance Extreme mode defaults.
    pub fn apply_extreme_mode(&mut self) -> Result<()> {
        self.apply_profile(&TuningOptions::default())?;
        log::info!("Applied Extreme Performance Mode to Xiaomi 11T");
        Ok(())
    }

    /// Convenience preset matching Balanced gaming mode defaults.
    pub fn apply_balanced_mode(&mut self) -> Result<()> {
        let opts = TuningOptions {
            level: PerformanceLevel::Balanced,
            thermal_bypass: false,
            fpsgo_off: false,
            charge_stop: false,
            touch_boost: true,
            touch_preset: TouchPreset::balanced(),
            target_refresh_rate: Some(120),
        };
        self.apply_profile(&opts)?;
        log::info!("Applied Balanced Mode to Xiaomi 11T");
        Ok(())
    }

    /// Best-effort restoration across every tuned hardware subsystem and baseline snapshot.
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

        track(ThermalController::restore_thermal_defaults());
        track(FpsgoController::restore_defaults());
        track(PpmController::restore_default_governor());

        let (top_min, fg_min) = self
            .snapshot
            .as_ref()
            .map(|s| (Some(s.top_app_uclamp_min.as_str()), Some(s.fg_uclamp_min.as_str())))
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
        log::info!("Restored full Xiaomi 11T stock defaults across all subsystems");

        match first_err {
            Some(e) => Err(e),
            None => Ok(()),
        }
    }

    /// Reads maximum SoC temperature in Celsius using cached zone paths.
    pub fn read_max_soc_temp_c(&mut self) -> Option<f32> {
        if self.zones.cpu_zone_temp_path.is_none() && self.zones.ap_zone_temp_path.is_none() {
            self.zones = ThermalZones::discover();
        }
        self.zones.max_soc_temp_c()
    }
}
