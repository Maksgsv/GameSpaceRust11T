use std::fs;
use std::io::ErrorKind;
use std::path::{Path, PathBuf};

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::{
    ensure_secure_dir, node_exists, parse_battery_temp_c, read_node, set_mode_and_owner,
    write_atomic_secure, write_node,
};
use crate::kernel::snapshot::DEFAULT_AGATE_DIR;

pub const INPUT_SUSPEND_NODE: &str = "/sys/class/power_supply/battery/input_suspend";
pub const BATTERY_CAPACITY_NODE: &str = "/sys/class/power_supply/battery/capacity";
pub const BATTERY_TEMP_NODE: &str = "/sys/class/power_supply/battery/temp";
pub const BATTERY_STATUS_NODE: &str = "/sys/class/power_supply/battery/status";
pub const BATTERY_CURRENT_NOW_NODE: &str = "/sys/class/power_supply/battery/current_now";

const TRIPPED_FILE_NAME: &str = "battery_floor.tripped";

const SYSTEM_UID: u32 = 1000;
const SYSTEM_GID: u32 = 1000;
const INPUT_SUSPEND_MODE: u32 = 0o660;

#[derive(Debug, Clone)]
pub struct PowerSafetyConfig {
    pub floor_percent: u8,
    pub hysteresis_percent: u8,
    pub max_battery_temp_c: f32,
}

impl PowerSafetyConfig {
    pub fn sanitized(mut self) -> Self {
        self.floor_percent = self.floor_percent.clamp(10, 50);
        self.hysteresis_percent = self.hysteresis_percent.min(30);
        self.max_battery_temp_c = if self.max_battery_temp_c.is_finite() {
            self.max_battery_temp_c.clamp(45.0, 55.0)
        } else {
            48.0
        };
        self
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChargeStopSafetyAction {
    KeepCurrent,
    TripFloorAndRestore,
    TripSafetyAndRestore,
    ClearHysteresis,
}

pub fn parse_battery_capacity(raw: &str) -> Result<u8> {
    let cap = raw
        .trim()
        .parse::<u8>()
        .map_err(|e| GameSpaceError::Parse(format!("battery capacity: {}", e)))?;
    if cap > 100 {
        return Err(GameSpaceError::Parse(format!(
            "battery capacity out of range: {}",
            cap
        )));
    }
    Ok(cap)
}

pub fn evaluate_charge_stop_safety(
    currently_suspended: bool,
    is_tripped: bool,
    capacity: Option<u8>,
    temp_c: Option<f32>,
    config: &PowerSafetyConfig,
) -> ChargeStopSafetyAction {
    if currently_suspended {
        let Some(cap) = capacity else {
            return ChargeStopSafetyAction::TripSafetyAndRestore;
        };
        if cap <= config.floor_percent {
            return ChargeStopSafetyAction::TripFloorAndRestore;
        }
        return match temp_c {
            Some(t) if t.is_finite() && t < config.max_battery_temp_c => {
                ChargeStopSafetyAction::KeepCurrent
            }
            _ => ChargeStopSafetyAction::TripSafetyAndRestore,
        };
    }

    if is_tripped {
        if let Some(cap) = capacity {
            if cap
                >= config
                    .floor_percent
                    .saturating_add(config.hysteresis_percent)
            {
                return ChargeStopSafetyAction::ClearHysteresis;
            }
        }
    }

    ChargeStopSafetyAction::KeepCurrent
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
    marker_write_failed: bool,
}

impl Default for PowerController {
    fn default() -> Self {
        Self::new(PowerSafetyConfig::default())
    }
}

impl PowerController {
    pub fn new(config: PowerSafetyConfig) -> Self {
        Self::with_state_dir(config, Path::new(DEFAULT_AGATE_DIR))
    }

    pub fn with_state_dir(config: PowerSafetyConfig, state_dir: &Path) -> Self {
        Self {
            config: config.sanitized(),
            state_dir: state_dir.to_path_buf(),
            tripped_in_memory: false,
            marker_write_failed: false,
        }
    }

    pub fn config(&self) -> &PowerSafetyConfig {
        &self.config
    }

    pub fn update_safety_config(
        &mut self,
        floor_percent: Option<u8>,
        max_battery_temp_c: Option<f32>,
    ) {
        if let Some(floor) = floor_percent {
            self.config.floor_percent = floor.clamp(10, 50);
        }
        if let Some(max_temp) = max_battery_temp_c {
            if max_temp.is_finite() {
                self.config.max_battery_temp_c = max_temp.clamp(45.0, 55.0);
            }
        }
    }

    pub fn is_supported(&self) -> bool {
        node_exists(INPUT_SUSPEND_NODE)
    }

    pub fn read_suspended_opt(&self) -> Option<bool> {
        read_node(INPUT_SUSPEND_NODE).ok().map(|s| s.trim() == "1")
    }

    pub fn is_suspended(&self) -> bool {
        self.read_suspended_opt().unwrap_or(false)
    }

    pub fn read_battery_capacity(&self) -> Result<u8> {
        let content = read_node(BATTERY_CAPACITY_NODE)?;
        parse_battery_capacity(&content)
    }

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

    pub fn tripped_marker_path(&self) -> PathBuf {
        self.state_dir.join(TRIPPED_FILE_NAME)
    }

    pub fn is_tripped(&self) -> bool {
        let path = self.tripped_marker_path();
        match fs::metadata(&path) {
            Ok(_) => true,
            Err(e) if e.kind() == ErrorKind::NotFound => {
                // Treat the marker file as the source of truth when state_dir is accessible
                // (so an external `gamespace_cli restore` clears long-lived processes too).
                if self.marker_write_failed {
                    self.tripped_in_memory
                } else {
                    false
                }
            }
            Err(_) => self.tripped_in_memory,
        }
    }

    fn set_tripped(&mut self, tripped: bool) {
        let path = self.tripped_marker_path();
        if tripped {
            let persisted = ensure_secure_dir(&self.state_dir)
                .and_then(|()| write_atomic_secure(&path, "1\n", 0o600));
            match persisted {
                Ok(()) => {
                    self.tripped_in_memory = true;
                    self.marker_write_failed = false;
                }
                Err(GameSpaceError::PermissionDenied(_)) => {
                    // Never latch in-memory state when running unprivileged without state_dir access.
                    self.marker_write_failed = false;
                }
                Err(_) => {
                    self.tripped_in_memory = true;
                    self.marker_write_failed = true;
                }
            }
        } else {
            self.tripped_in_memory = false;
            self.marker_write_failed = false;
            if let Err(e) = fs::remove_file(&path) {
                if e.kind() != ErrorKind::NotFound {
                    log::debug!("Could not remove battery hysteresis marker: {}", e);
                }
            }
        }
    }

    pub fn reset_hysteresis(&mut self) {
        self.set_tripped(false);
    }

    pub fn enable_charge_stop(&mut self) -> Result<bool> {
        if !self.is_supported() {
            return Err(GameSpaceError::NodeNotFound(INPUT_SUSPEND_NODE.to_string()));
        }

        let cap = match self.read_battery_capacity() {
            Ok(c) => c,
            Err(e) => {
                if self.is_suspended() {
                    let _ = self.disable_charge_stop();
                }
                return Err(e);
            }
        };
        let resume_threshold = self
            .config
            .floor_percent
            .saturating_add(self.config.hysteresis_percent);

        if self.is_tripped() {
            if cap < resume_threshold {
                if self.is_suspended() {
                    let _ = self.disable_charge_stop();
                }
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
            if self.is_suspended() {
                self.disable_charge_stop()?;
            }
            self.set_tripped(true);
            log::warn!(
                "Charge-stop refused: battery at {}% (floor {}%)",
                cap,
                self.config.floor_percent
            );
            return Ok(false);
        }

        match self.read_battery_temperature() {
            Ok(temp_c) => {
                if temp_c >= self.config.max_battery_temp_c {
                    if self.is_suspended() {
                        let _ = self.disable_charge_stop();
                    }
                    log::warn!(
                        "Charge-stop refused: battery temp {:.1}C >= {:.1}C",
                        temp_c,
                        self.config.max_battery_temp_c
                    );
                    return Ok(false);
                }
            }
            Err(e) => {
                if self.is_suspended() {
                    let _ = self.disable_charge_stop();
                }
                log::warn!(
                    "Charge-stop refused (fail-closed): battery temp unreadable ({})",
                    e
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

    pub fn tick_safety_monitor(&mut self) -> Result<bool> {
        let cap_res = self.read_battery_capacity();
        let temp_res = self.read_battery_temperature();
        let currently_suspended = match self.read_suspended_opt() {
            Some(v) => v,
            None => self.is_supported(),
        };

        let action = evaluate_charge_stop_safety(
            currently_suspended,
            self.is_tripped(),
            cap_res.as_ref().ok().copied(),
            temp_res.as_ref().ok().copied(),
            &self.config,
        );

        match action {
            ChargeStopSafetyAction::TripFloorAndRestore => {
                let cap = cap_res.unwrap_or(0);
                log::warn!(
                    "SAFETY TRIP: Battery reached {}% (floor {}%), re-enabling charging",
                    cap,
                    self.config.floor_percent
                );
                // Re-enable charging BEFORE persisting/latching tripped state so unprivileged
                // PermissionDenied callers never poison tripped_in_memory.
                self.disable_charge_stop()?;
                self.set_tripped(true);
                Ok(true)
            }
            ChargeStopSafetyAction::TripSafetyAndRestore => {
                match (&cap_res, &temp_res) {
                    (Err(e), _) => log::warn!(
                        "SAFETY TRIP (fail-closed): Battery capacity unreadable while charge-stop active ({}), re-enabling charging",
                        e
                    ),
                    (_, Err(e)) => log::warn!(
                        "SAFETY TRIP (fail-closed): Battery temperature unreadable while charge-stop active ({}), re-enabling charging",
                        e
                    ),
                    (_, Ok(temp_c)) => log::warn!(
                        "SAFETY TRIP: Battery temperature {:.1}C exceeded {:.1}C, re-enabling charging",
                        temp_c,
                        self.config.max_battery_temp_c
                    ),
                }
                self.disable_charge_stop()?;
                Ok(true)
            }
            ChargeStopSafetyAction::ClearHysteresis => {
                self.set_tripped(false);
                Ok(false)
            }
            ChargeStopSafetyAction::KeepCurrent => {
                if !currently_suspended {
                    cap_res?;
                }
                Ok(false)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    static SEQ: AtomicU64 = AtomicU64::new(0);

    #[test]
    fn test_marker_file_is_source_of_truth_after_external_removal() {
        let dir = std::env::temp_dir().join(format!(
            "gamespace_power_marker_{}_{}",
            std::process::id(),
            SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir_all(&dir).unwrap();

        let mut power = PowerController::with_state_dir(PowerSafetyConfig::default(), &dir);
        assert!(!power.is_tripped());

        power.set_tripped(true);
        assert!(power.is_tripped());
        assert!(power.tripped_marker_path().exists());

        // Simulate external `gamespace_cli restore` removing the marker file.
        fs::remove_file(power.tripped_marker_path()).unwrap();
        assert!(
            !power.is_tripped(),
            "long-lived PowerController must clear tripped status once marker file is removed"
        );

        let _ = fs::remove_dir_all(dir);
    }
}
