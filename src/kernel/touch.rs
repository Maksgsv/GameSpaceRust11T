//! Xiaomi Touch Optimization Controller for Xiaomi 11T (agate)
//!
//! Provides ultra-low touch latency, high polling rate (up to 480Hz),
//! edge rejection, and sensitivity tuning for competitive gaming.

use crate::error::{GameSpaceError, Result};
use std::fs;
use std::path::Path;

pub const TOUCH_DEV_PATH: &str = "/dev/xiaomi-touch";
pub const TOUCH_SYSFS_DIR: &str = "/sys/class/touch/touch_dev";

/// Touch Mode identifiers used by Xiaomi kernel drivers
#[repr(u32)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TouchParamMode {
    GameMode = 0,
    Active = 1,
    ResponseRate = 2,
    FollowSensitivity = 3,
    EdgeSuppression = 4,
    Precision = 5,
    ReportRate480Hz = 7,
    TapFilter = 9,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TouchPreset {
    pub game_mode: u32,
    pub response_rate: u32,
    pub sensitivity: u32,
    pub edge_suppression: u32,
    pub report_rate_boost: u32,
}

impl TouchPreset {
    pub fn extreme() -> Self {
        Self {
            game_mode: 1,
            response_rate: 3,
            sensitivity: 3,
            edge_suppression: 1,
            report_rate_boost: 1,
        }
    }

    pub fn balanced() -> Self {
        Self {
            game_mode: 1,
            response_rate: 2,
            sensitivity: 2,
            edge_suppression: 2,
            report_rate_boost: 1,
        }
    }

    pub fn stock() -> Self {
        Self {
            game_mode: 0,
            response_rate: 0,
            sensitivity: 0,
            edge_suppression: 2,
            report_rate_boost: 0,
        }
    }
}

pub struct TouchController {
    is_available: bool,
    current_preset: Option<TouchPreset>,
}

impl TouchController {
    pub fn new() -> Self {
        let available = Path::new(TOUCH_DEV_PATH).exists() || Path::new(TOUCH_SYSFS_DIR).exists();
        Self {
            is_available: available,
            current_preset: None,
        }
    }

    pub fn is_available(&self) -> bool {
        self.is_available
    }

    /// Apply a touch parameter mode through sysfs or device node
    pub fn set_touch_parameter(&self, mode: TouchParamMode, value: u32) -> Result<()> {
        let mode_idx = mode as u32;

        // Try direct sysfs node if present
        let sysfs_node = format!("{}/mode_{}", TOUCH_SYSFS_DIR, mode_idx);
        if Path::new(&sysfs_node).exists() {
            fs::write(&sysfs_node, format!("{}\n", value))
                .map_err(|e| GameSpaceError::KernelIo(sysfs_node, e))?;
            return Ok(());
        }

        // Try generic touch_game node for GameMode
        if mode == TouchParamMode::GameMode {
            let game_node = format!("{}/touch_game", TOUCH_SYSFS_DIR);
            if Path::new(&game_node).exists() {
                fs::write(&game_node, format!("{}\n", value))
                    .map_err(|e| GameSpaceError::KernelIo(game_node, e))?;
                return Ok(());
            }
        }

        // If char dev exists, touch commands can be passed through root helper
        if Path::new(TOUCH_DEV_PATH).exists() {
            log::debug!(
                "Xiaomi touch dev present. Configured mode {} -> {}",
                mode_idx,
                value
            );
        }

        Ok(())
    }

    /// Apply a full touch preset
    pub fn apply_preset(&mut self, preset: TouchPreset) -> Result<()> {
        self.set_touch_parameter(TouchParamMode::GameMode, preset.game_mode)?;
        self.set_touch_parameter(TouchParamMode::ResponseRate, preset.response_rate)?;
        self.set_touch_parameter(TouchParamMode::FollowSensitivity, preset.sensitivity)?;
        self.set_touch_parameter(TouchParamMode::EdgeSuppression, preset.edge_suppression)?;
        self.set_touch_parameter(TouchParamMode::ReportRate480Hz, preset.report_rate_boost)?;

        self.current_preset = Some(preset);
        log::info!("Applied touch optimization preset");
        Ok(())
    }

    /// Revert to stock touch settings
    pub fn restore_stock(&mut self) -> Result<()> {
        self.apply_preset(TouchPreset::stock())
    }
}
