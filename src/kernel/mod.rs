//! Kernel Hardware Engine for Xiaomi 11T (agate)
//!
//! Exposes unified control across EAS scheduling, MediaTek PPM governors,
//! FPSGO frame tracking, thermal mitigation bypass, power management,
//! and display touch responsiveness.

pub mod fpsgo;
pub mod power;
pub mod ppm;
pub mod snapshot;
pub mod thermal;
pub mod touch;
pub mod uclamp;

use crate::error::Result;
use fpsgo::FpsgoController;
use power::{PowerConfig, PowerController};
use ppm::PpmController;
use snapshot::KernelSnapshot;
use thermal::ThermalController;
use touch::{TouchController, TouchPreset};
use uclamp::UclampManager;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PerformanceLevel {
    Powersave,
    Balanced,
    Extreme,
}

pub struct KernelManager {
    pub power: PowerController,
    pub touch: TouchController,
    pub snapshot: Option<KernelSnapshot>,
    pub current_level: PerformanceLevel,
}

impl KernelManager {
    pub fn new() -> Self {
        let mut mgr = Self {
            power: PowerController::new(PowerConfig::default()),
            touch: TouchController::new(),
            snapshot: None,
            current_level: PerformanceLevel::Balanced,
        };

        if let Ok(Some(snap)) = KernelSnapshot::load_if_valid_boot() {
            mgr.snapshot = Some(snap);
        }

        mgr
    }

    /// Ensure baseline snapshot exists before modifying any kernel nodes
    pub fn ensure_snapshot(&mut self) -> Result<()> {
        if self.snapshot.is_some() {
            return Ok(());
        }

        let boot_id = KernelSnapshot::read_current_boot_id().unwrap_or_else(|_| "unknown".into());
        let mut snap = KernelSnapshot::new(boot_id);

        // Capture uclamp nodes
        snap.capture_node(uclamp::TOP_APP_UCLAMP_MIN);
        snap.capture_node(uclamp::TOP_APP_LATENCY_SENSITIVE);
        snap.capture_node(uclamp::FOREGROUND_UCLAMP_MIN);
        snap.capture_node(uclamp::FOREGROUND_LATENCY_SENSITIVE);

        // Capture PPM nodes
        snap.capture_node(ppm::PPM_POLICY_STATUS);
        snap.capture_node(ppm::PPM_HARD_USERLIMIT_MIN_FREQ);

        // Capture FPSGO nodes
        snap.capture_node(fpsgo::FPSGO_FORCE_ONOFF);
        snap.capture_node(fpsgo::FPSGO_GPU_BLOCK_BOOST);

        // Capture thermal nodes
        snap.capture_node(thermal::CLBCCT);
        snap.capture_node(thermal::SSPM_THERMAL_THROTTLE);

        // Capture power nodes
        snap.capture_node(power::INPUT_SUSPEND_NODE);

        let _ = snap.persist();
        self.snapshot = Some(snap);
        Ok(())
    }

    /// Apply Extreme Performance Mode
    pub fn apply_extreme_mode(&mut self) -> Result<()> {
        self.ensure_snapshot()?;

        // 1. EAS uclamp boost
        UclampManager::apply_gaming_mode()?;

        // 2. Lock CPU frequencies for Dimensity 1200
        PpmController::lock_max_frequencies()?;

        // 3. FPSGO optimization
        FpsgoController::disable_throttling()?;

        // 4. Thermal bypass for game sessions
        ThermalController::disable_thermal_throttling()?;

        // 5. Touch response optimization
        let _ = self.touch.apply_preset(TouchPreset::extreme());

        // 6. Charge-stop protection
        let _ = self.power.enable_charge_stop();

        self.current_level = PerformanceLevel::Extreme;
        log::info!("Applied Extreme Performance Mode to Xiaomi 11T");
        Ok(())
    }

    /// Apply Balanced Performance Mode
    pub fn apply_balanced_mode(&mut self) -> Result<()> {
        self.ensure_snapshot()?;

        UclampManager::restore_stock(Some("20.00"), Some("20.00"))?;
        PpmController::restore_default_governor()?;
        FpsgoController::restore_defaults()?;
        ThermalController::restore_thermal_defaults()?;
        let _ = self.touch.apply_preset(TouchPreset::balanced());
        let _ = self.power.disable_charge_stop();

        self.current_level = PerformanceLevel::Balanced;
        log::info!("Applied Balanced Mode");
        Ok(())
    }

    /// Revert all hardware settings back to clean stock state
    pub fn restore_default_mode(&mut self) -> Result<()> {
        // Disengage thermal bypass first
        ThermalController::restore_thermal_defaults()?;

        // Restore charging
        let _ = self.power.disable_charge_stop();

        // Restore touch
        let _ = self.touch.restore_stock();

        // Restore CPU governors
        PpmController::restore_default_governor()?;

        // Restore uclamp defaults for agate
        UclampManager::restore_stock(None, None)?;

        // Revert all snapshot nodes if available
        if let Some(snap) = &self.snapshot {
            let _ = snap.revert_all();
        }

        self.current_level = PerformanceLevel::Balanced;
        log::info!("Fully restored stock defaults across all hardware subsystems");
        Ok(())
    }
}
