//! Power and Charge-Stop Controller for Xiaomi 11T (agate)
//!
//! Manages battery charge suspension (`input_suspend`) to prevent device
//! heating during intensive gaming sessions. Implements battery safety floor
//! and hysteresis to prevent battery deep-discharge under heavy load.

use crate::error::{GameSpaceError, Result};
use std::fs;
use std::path::Path;

pub const INPUT_SUSPEND_NODE: &str = "/sys/class/power_supply/battery/input_suspend";
pub const BATTERY_CAPACITY_NODE: &str = "/sys/class/power_supply/battery/capacity";
pub const BATTERY_STATUS_NODE: &str = "/sys/class/power_supply/battery/status";
pub const BATTERY_CURRENT_NODE: &str = "/sys/class/power_supply/battery/current_now";
pub const BATTERY_TEMP_NODE: &str = "/sys/class/power_supply/battery/temp";

/// Battery protection configuration
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PowerConfig {
    /// Battery floor percentage below which charge suspension is forcibly disabled
    pub floor_percent: u32,
    /// Hysteresis buffer percentage required before re-engaging charge suspension
    pub hysteresis_percent: u32,
}

impl Default for PowerConfig {
    fn default() -> Self {
        Self {
            floor_percent: 20,
            hysteresis_percent: 5,
        }
    }
}

/// Power controller managing battery bypass and thermal protection
pub struct PowerController {
    config: PowerConfig,
    is_suspended: bool,
    tripped_by_low_battery: bool,
}

impl PowerController {
    pub fn new(config: PowerConfig) -> Self {
        Self {
            config,
            is_suspended: false,
            tripped_by_low_battery: false,
        }
    }

    /// Read current battery percentage (0..100)
    pub fn read_battery_capacity(&self) -> Result<u32> {
        let content = fs::read_to_string(BATTERY_CAPACITY_NODE)
            .map_err(|e| GameSpaceError::KernelIo(BATTERY_CAPACITY_NODE.to_string(), e))?;
        content
            .trim()
            .parse::<u32>()
            .map_err(|e| GameSpaceError::Parse(e.to_string()))
    }

    /// Read battery charging status (e.g., "Charging", "Discharging", "Full", "Not charging")
    pub fn read_battery_status(&self) -> Result<String> {
        let content = fs::read_to_string(BATTERY_STATUS_NODE)
            .map_err(|e| GameSpaceError::KernelIo(BATTERY_STATUS_NODE.to_string(), e))?;
        Ok(content.trim().to_string())
    }

    /// Read battery current in microamperes or milliamperes (depending on kernel)
    pub fn read_battery_current(&self) -> Result<i32> {
        let content = fs::read_to_string(BATTERY_CURRENT_NODE)
            .map_err(|e| GameSpaceError::KernelIo(BATTERY_CURRENT_NODE.to_string(), e))?;
        content
            .trim()
            .parse::<i32>()
            .map_err(|e| GameSpaceError::Parse(e.to_string()))
    }

    /// Read battery temperature in tenths of degree Celsius (e.g. 350 = 35.0 C)
    pub fn read_battery_temperature(&self) -> Result<f32> {
        let content = fs::read_to_string(BATTERY_TEMP_NODE)
            .map_err(|e| GameSpaceError::KernelIo(BATTERY_TEMP_NODE.to_string(), e))?;
        let raw = content
            .trim()
            .parse::<f32>()
            .map_err(|e| GameSpaceError::Parse(e.to_string()))?;
        if raw > 200.0 {
            Ok(raw / 10.0)
        } else {
            Ok(raw)
        }
    }

    /// Check if charge suspension hardware node exists
    pub fn is_supported(&self) -> bool {
        Path::new(INPUT_SUSPEND_NODE).exists()
    }

    /// Engage charge-stop bypass charging.
    /// Returns Ok(true) if engaged, Ok(false) if blocked by low battery floor.
    pub fn enable_charge_stop(&mut self) -> Result<bool> {
        if !self.is_supported() {
            return Err(GameSpaceError::NodeNotFound(INPUT_SUSPEND_NODE.to_string()));
        }

        let cap = self.read_battery_capacity().unwrap_or(50);
        if cap <= self.config.floor_percent {
            log::warn!(
                "Charge suspension blocked: Battery is {}% (<= floor {}%)",
                cap,
                self.config.floor_percent
            );
            self.tripped_by_low_battery = true;
            return Ok(false);
        }

        // Write 1 to suspend charging
        fs::write(INPUT_SUSPEND_NODE, "1\n")
            .map_err(|e| GameSpaceError::KernelIo(INPUT_SUSPEND_NODE.to_string(), e))?;
        self.is_suspended = true;
        self.tripped_by_low_battery = false;
        log::info!("Charge suspension successfully engaged (input_suspend = 1)");
        Ok(true)
    }

    /// Disengage charge-stop and resume normal battery charging.
    pub fn disable_charge_stop(&mut self) -> Result<()> {
        if !self.is_supported() {
            return Ok(());
        }

        fs::write(INPUT_SUSPEND_NODE, "0\n")
            .map_err(|e| GameSpaceError::KernelIo(INPUT_SUSPEND_NODE.to_string(), e))?;
        self.is_suspended = false;
        self.tripped_by_low_battery = false;
        log::info!("Charge suspension disengaged (input_suspend = 0)");
        Ok(())
    }

    /// Periodic safety check to evaluate battery floor and hysteresis.
    /// If suspended and capacity falls below floor, automatically disable.
    /// If tripped and capacity rises above floor + hysteresis, can re-arm.
    pub fn tick_safety_monitor(&mut self) -> Result<bool> {
        if !self.is_supported() {
            return Ok(false);
        }

        let cap = match self.read_battery_capacity() {
            Ok(c) => c,
            Err(_) => return Ok(self.is_suspended),
        };

        if self.is_suspended {
            if cap <= self.config.floor_percent {
                log::warn!(
                    "Battery level {}% <= floor {}%. Disabling charge-stop for safety.",
                    cap,
                    self.config.floor_percent
                );
                self.disable_charge_stop()?;
                self.tripped_by_low_battery = true;
            }
        } else if self.tripped_by_low_battery {
            let rearm_threshold = self.config.floor_percent + self.config.hysteresis_percent;
            if cap >= rearm_threshold {
                log::info!(
                    "Battery level reached {}% (>= rearm threshold {}%). Re-engaging charge-stop.",
                    cap,
                    rearm_threshold
                );
                self.enable_charge_stop()?;
            }
        }

        Ok(self.is_suspended)
    }

    pub fn is_suspended(&self) -> bool {
        self.is_suspended
    }
}
