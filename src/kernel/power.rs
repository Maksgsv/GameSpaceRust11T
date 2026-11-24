use std::fs;
use std::path::{Path, PathBuf};

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::{
    node_exists, parse_battery_temp_c, read_node, set_mode_and_owner, write_node,
};

pub const INPUT_SUSPEND_NODE: &str = "/sys/class/power_supply/battery/input_suspend";
pub const BATTERY_CAPACITY_NODE: &str = "/sys/class/power_supply/battery/capacity";
pub const BATTERY_TEMP_NODE: &str = "/sys/class/power_supply/battery/temp";
pub const BATTERY_STATUS_NODE: &str = "/sys/class/power_supply/battery/status";
pub const BATTERY_CURRENT_NOW_NODE: &str = "/sys/class/power_supply/battery/current_now";

pub const DEFAULT_STATE_DIR: &str = "/data/adb/agate";
const TRIPPED_FILE_NAME: &str = "battery_floor.tripped";

// Verified stock ownership and permissions for battery/input_suspend (crw/rw-rw---- system:system)
const SYSTEM_UID: u32 = 1000;
const SYSTEM_GID: u32 = 1000;
const INPUT_SUSPEND_MODE: u32 = 0o660;

#[derive(Debug, Clone)]
pub struct PowerSafetyConfig {
    /// Battery floor percentage where charge-stop automatically re-enables charging.
    pub floor_percent: u8,
    /// Hysteresis margin above floor_percent before charge-stop is permitted to re-engage.
    pub hysteresis_percent: u8,
    /// Maximum battery temperature in Celsius before safety cutoff.
    pub max_battery_temp_c: f32,
}

impl Default for PowerSafetyConfig {
    fn default() -> Self {
        Self {
            floor_percent: 20,
            hysteresis_percent: 5,
            max_battery_temp_c: 48.0,
        }
    }
}

pub struct PowerController {
    config: PowerSafetyConfig,
    state_dir: PathBuf,
    tripped_in_memory: bool,
}

impl Default for PowerController {
    fn default() -> Self {
        Self::new(PowerSafetyConfig::default())
    }
}

impl PowerController {
    pub fn new(config: PowerSafetyConfig) -> Self {
        Self::with_state_dir(config, Path::new(DEFAULT_STATE_DIR))
    }

    pub fn with_state_dir(config: PowerSafetyConfig, state_dir: &Path) -> Self {
        Self {
            config,
            state_dir: state_dir.to_path_buf(),
            tripped_in_memory: false,
        }
    }

    pub fn is_supported(&self) -> bool {
        node_exists(INPUT_SUSPEND_NODE)
    }

    /// Queries the live sysfs `input_suspend` node (`1` = charging suspended).
    pub fn is_suspended(&self) -> bool {
        read_node(INPUT_SUSPEND_NODE)
            .map(|s| s.trim() == "1")
            .unwrap_or(false)
    }

    /// Reads battery percentage `[0..=100]` cleanly without guessing defaults on error.
    pub fn read_battery_capacity(&self) -> Result<u8> {
        let content = read_node(BATTERY_CAPACITY_NODE)?;
        content
            .trim()
            .parse::<u8>()
            .map_err(|e| GameSpaceError::Parse(format!("battery capacity: {}", e)))
    }

    /// Reads battery temperature in Celsius (`raw / 10.0`).
    pub fn read_battery_temperature(&self) -> Result<f32> {
        let content = read_node(BATTERY_TEMP_NODE)?;
        parse_battery_temp_c(&content)
    }

    pub fn read_battery_status(&self) -> Result<String> {
        Ok(read_node(BATTERY_STATUS_NODE)?.trim().to_string())
    }

    pub fn read_current_now_ua(&self) -> Result<i64> {
        let content = read_node(BATTERY_CURRENT_NOW_NODE)?;
        content
            .trim()
            .parse::<i64>()
            .map_err(|e| GameSpaceError::Parse(format!("current_now: {}", e)))
    }

    fn tripped_marker_path(&self) -> PathBuf {
        self.state_dir.join(TRIPPED_FILE_NAME)
    }

    pub fn is_tripped(&self) -> bool {
        self.tripped_in_memory || self.tripped_marker_path().exists()
    }

    fn set_tripped(&mut self, tripped: bool) {
        self.tripped_in_memory = tripped;
        let path = self.tripped_marker_path();
        if tripped {
            if let Some(parent) = path.parent() {
                let _ = fs::create_dir_all(parent);
                let _ = set_mode_and_owner(&parent.to_string_lossy(), Some(0o700), None, None);
            }
            let _ = fs::write(&path, "1\n");
            let _ = set_mode_and_owner(&path.to_string_lossy(), Some(0o600), None, None);
        } else if path.exists() {
            let _ = fs::remove_file(&path);
        }
    }

    /// Clears persisted battery floor hysteresis marker when leaving a game session cleanly.
    pub fn reset_hysteresis(&mut self) {
        self.set_tripped(false);
    }

    /// Enables Charge-Stop Thermal Protection (`input_suspend = 1`) only if battery capacity,
    /// hysteresis threshold, and battery temperature all pass safety checks.
    pub fn enable_charge_stop(&mut self) -> Result<bool> {
        if !self.is_supported() {
            return Err(GameSpaceError::NodeNotFound(INPUT_SUSPEND_NODE.to_string()));
        }

        // Fail closed if battery capacity cannot be read.
        let cap = self.read_battery_capacity()?;
        let resume_threshold = self
            .config
            .floor_percent
            .saturating_add(self.config.hysteresis_percent);

        if self.is_tripped() {
            if cap < resume_threshold {
                log::warn!(
                    "Charge-stop locked out by battery hysteresis ({}% < {}%)",
                    cap,
                    resume_threshold
                );
                return Ok(false);
            }
            self.set_tripped(false);
        }

        if cap <= self.config.floor_percent {
            self.set_tripped(true);
            log::warn!(
                "Charge-stop refused: battery at {}% (floor {}%)",
                cap,
                self.config.floor_percent
            );
            return Ok(false);
        }

        if let Ok(temp_c) = self.read_battery_temperature() {
            if temp_c >= self.config.max_battery_temp_c {
                log::warn!(
                    "Charge-stop refused: battery temp {:.1}C >= {:.1}C",
                    temp_c,
                    self.config.max_battery_temp_c
                );
                return Ok(false);
            }
        }

        write_node(INPUT_SUSPEND_NODE, "1\n")?;
        log::info!(
            "Enabled Charge-Stop Thermal Protection (battery {}%, floor {}%)",
            cap,
            self.config.floor_percent
        );
        Ok(true)
    }

    /// Restores stock charging (`input_suspend = 0`) and restores `0660 system:system` metadata.
    pub fn disable_charge_stop(&mut self) -> Result<()> {
        if !self.is_supported() {
            return Ok(());
        }

        write_node(INPUT_SUSPEND_NODE, "0\n")?;
        if let Err(e) = set_mode_and_owner(
            INPUT_SUSPEND_NODE,
            Some(INPUT_SUSPEND_MODE),
            Some(SYSTEM_UID),
            Some(SYSTEM_GID),
        ) {
            log::warn!("Could not restore input_suspend ownership/mode: {}", e);
        }
        log::info!("Restored stock battery charging (input_suspend=0, 0660 system:system)");
        Ok(())
    }

    /// Evaluates live safety limits; returns `Ok(true)` if a safety cutoff just tripped and re-enabled charging.
    pub fn tick_safety_monitor(&mut self) -> Result<bool> {
        let cap = self.read_battery_capacity()?;
        let temp_c = self.read_battery_temperature().unwrap_or(0.0);
        let currently_suspended = self.is_suspended();

        if currently_suspended {
            if cap <= self.config.floor_percent {
                log::warn!(
                    "SAFETY TRIP: Battery reached {}% (floor {}%), re-enabling charging",
                    cap,
                    self.config.floor_percent
                );
                self.set_tripped(true);
                self.disable_charge_stop()?;
                return Ok(true);
            }

            if temp_c >= self.config.max_battery_temp_c {
                log::warn!(
                    "SAFETY TRIP: Battery temperature {:.1}C exceeded {:.1}C, re-enabling charging",
                    temp_c,
                    self.config.max_battery_temp_c
                );
                self.disable_charge_stop()?;
                return Ok(true);
            }
        } else if self.is_tripped()
            && cap
                >= self
                    .config
                    .floor_percent
                    .saturating_add(self.config.hysteresis_percent)
        {
            self.set_tripped(false);
        }

        Ok(false)
    }
}
