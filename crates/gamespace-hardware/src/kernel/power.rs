use std::fs;
use std::io::ErrorKind;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::{
    cached_first_node, ensure_secure_dir, parse_battery_temp_c, read_node, set_mode_and_owner,
    write_atomic_secure, write_node,
};
use crate::kernel::snapshot::DEFAULT_AGATE_DIR;

pub const INPUT_SUSPEND_NODE: &str = "/sys/class/power_supply/battery/input_suspend";
pub const BATTERY_CAPACITY_NODE: &str = "/sys/class/power_supply/battery/capacity";
pub const BATTERY_TEMP_NODE: &str = "/sys/class/power_supply/battery/temp";
pub const BATTERY_STATUS_NODE: &str = "/sys/class/power_supply/battery/status";
pub const BATTERY_CURRENT_NOW_NODE: &str = "/sys/class/power_supply/battery/current_now";
pub const BATTERY_VOLTAGE_NOW_NODE: &str = "/sys/class/power_supply/battery/voltage_now";

const INPUT_SUSPEND_CANDIDATES: &[&str] = &[
    INPUT_SUSPEND_NODE,
    "/sys/class/power_supply/charger/input_suspend",
    "/sys/class/power_supply/usb/input_suspend",
    "/sys/class/power_supply/battery/charging_enabled",
];
const CAPACITY_CANDIDATES: &[&str] = &[
    BATTERY_CAPACITY_NODE,
    "/sys/class/power_supply/bms/capacity",
];
const TEMP_CANDIDATES: &[&str] = &[BATTERY_TEMP_NODE, "/sys/class/power_supply/bms/temp"];
const STATUS_CANDIDATES: &[&str] = &[BATTERY_STATUS_NODE, "/sys/class/power_supply/bms/status"];
const CURRENT_CANDIDATES: &[&str] = &[
    BATTERY_CURRENT_NOW_NODE,
    "/sys/class/power_supply/bms/current_now",
];
const VOLTAGE_CANDIDATES: &[&str] = &[
    BATTERY_VOLTAGE_NOW_NODE,
    "/sys/class/power_supply/bms/voltage_now",
];

static PROBED_SUSPEND: OnceLock<Option<&'static str>> = OnceLock::new();
static PROBED_CAPACITY: OnceLock<Option<&'static str>> = OnceLock::new();
static PROBED_TEMP: OnceLock<Option<&'static str>> = OnceLock::new();
static PROBED_STATUS: OnceLock<Option<&'static str>> = OnceLock::new();
static PROBED_CURRENT: OnceLock<Option<&'static str>> = OnceLock::new();
static PROBED_VOLTAGE: OnceLock<Option<&'static str>> = OnceLock::new();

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

impl Default for PowerSafetyConfig {
    fn default() -> Self {
        Self {
            floor_percent: 20,
            hysteresis_percent: 5,
            max_battery_temp_c: 48.0,
        }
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
    _temp_c: Option<f32>,
    config: &PowerSafetyConfig,
) -> ChargeStopSafetyAction {
    if currently_suspended {
        let Some(cap) = capacity else {
            return ChargeStopSafetyAction::TripSafetyAndRestore;
        };
        if cap <= config.floor_percent {
            return ChargeStopSafetyAction::TripFloorAndRestore;
        }
        return ChargeStopSafetyAction::KeepCurrent;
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

fn is_charging_enabled_node(path: &str) -> bool {
    path.ends_with("/charging_enabled")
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

    fn suspend_node(&self) -> Option<&'static str> {
        cached_first_node(&PROBED_SUSPEND, INPUT_SUSPEND_CANDIDATES)
    }

    pub fn is_supported(&self) -> bool {
        self.suspend_node().is_some()
    }

    pub fn read_suspended_opt(&self) -> Option<bool> {
        let node = self.suspend_node()?;
        let val = read_node(node).ok()?;
        let trimmed = val.trim();
        Some(if is_charging_enabled_node(node) {
            trimmed == "0"
        } else {
            trimmed == "1"
        })
    }

    pub fn is_suspended(&self) -> bool {
        self.read_suspended_opt().unwrap_or(false)
    }

    fn read_probed(
        cache: &OnceLock<Option<&'static str>>,
        candidates: &'static [&'static str],
    ) -> Result<String> {
        let Some(node) = cached_first_node(cache, candidates) else {
            return Err(GameSpaceError::NodeNotFound(
                candidates.first().copied().unwrap_or("").to_string(),
            ));
        };
        read_node(node)
    }

    pub fn read_battery_capacity(&self) -> Result<u8> {
        parse_battery_capacity(&Self::read_probed(&PROBED_CAPACITY, CAPACITY_CANDIDATES)?)
    }

    pub fn read_battery_temperature(&self) -> Result<f32> {
        parse_battery_temp_c(&Self::read_probed(&PROBED_TEMP, TEMP_CANDIDATES)?)
    }

    pub fn read_battery_status(&self) -> Result<String> {
        Ok(Self::read_probed(&PROBED_STATUS, STATUS_CANDIDATES)?
            .trim()
            .to_string())
    }

    pub fn read_current_now_ua(&self) -> Result<i64> {
        let content = Self::read_probed(&PROBED_CURRENT, CURRENT_CANDIDATES)?;
        content
            .trim()
            .parse::<i64>()
            .map_err(|e| GameSpaceError::Parse(format!("current_now: {}", e)))
    }

    pub fn read_voltage_now_uv(&self) -> Result<u64> {
        let content = Self::read_probed(&PROBED_VOLTAGE, VOLTAGE_CANDIDATES)?;
        let raw = content
            .trim()
            .parse::<u64>()
            .map_err(|e| GameSpaceError::Parse(format!("voltage_now: {}", e)))?;
        // Normalize mV readings (< 20_000) to uV when a fuel gauge reports millivolts.
        Ok(if raw > 0 && raw < 20_000 {
            raw.saturating_mul(1000)
        } else {
            raw
        })
    }

    pub fn tripped_marker_path(&self) -> PathBuf {
        self.state_dir.join(TRIPPED_FILE_NAME)
    }

    pub fn is_tripped(&self) -> bool {
        match fs::metadata(self.tripped_marker_path()) {
            Ok(_) => true,
            Err(e) if e.kind() == ErrorKind::NotFound => {
                // Marker file is source of truth when state_dir is accessible.
                self.marker_write_failed && self.tripped_in_memory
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

    fn ensure_resumed_if_suspended(&mut self) {
        if self.is_suspended() {
            let _ = self.disable_charge_stop();
        }
    }

    pub fn enable_charge_stop(&mut self) -> Result<bool> {
        let Some(node) = self.suspend_node() else {
            return Err(GameSpaceError::NodeNotFound(INPUT_SUSPEND_NODE.to_string()));
        };

        let cap = match self.read_battery_capacity() {
            Ok(c) => c,
            Err(e) => {
                self.ensure_resumed_if_suspended();
                return Err(e);
            }
        };
        let resume_threshold = self
            .config
            .floor_percent
            .saturating_add(self.config.hysteresis_percent);

        if self.is_tripped() {
            if cap < resume_threshold {
                self.ensure_resumed_if_suspended();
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

        let suspend_val = if is_charging_enabled_node(node) {
            "0\n"
        } else {
            "1\n"
        };
        write_node(node, suspend_val)?;
        log::info!(
            "Enabled Charge-Stop Thermal Protection via {} (battery {}%, floor {}%)",
            node,
            cap,
            self.config.floor_percent
        );
        Ok(true)
    }

    pub fn disable_charge_stop(&mut self) -> Result<()> {
        let Some(node) = self.suspend_node() else {
            return Ok(());
        };
        let resume_val = if is_charging_enabled_node(node) {
            "1\n"
        } else {
            "0\n"
        };
        write_node(node, resume_val)?;
        if !is_charging_enabled_node(node) {
            if let Err(e) = set_mode_and_owner(
                node,
                Some(INPUT_SUSPEND_MODE),
                Some(SYSTEM_UID),
                Some(SYSTEM_GID),
            ) {
                log::warn!("Could not restore input_suspend ownership/mode: {}", e);
            }
        }
        log::info!("Restored stock battery charging ({}={})", node, resume_val.trim());
        Ok(())
    }

    pub fn tick_safety_monitor(&mut self) -> Result<bool> {
        let cap_res = self.read_battery_capacity();
        let currently_suspended = match self.read_suspended_opt() {
            Some(v) => v,
            None => self.is_supported(),
        };

        let action = evaluate_charge_stop_safety(
            currently_suspended,
            self.is_tripped(),
            cap_res.as_ref().ok().copied(),
            None,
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
                self.disable_charge_stop()?;
                self.set_tripped(true);
                Ok(true)
            }
            ChargeStopSafetyAction::TripSafetyAndRestore => {
                if let Err(e) = &cap_res {
                    log::warn!(
                        "SAFETY TRIP (fail-closed): Battery capacity unreadable while charge-stop active ({}), re-enabling charging",
                        e
                    );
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

        fs::remove_file(power.tripped_marker_path()).unwrap();
        assert!(!power.is_tripped());

        let _ = fs::remove_dir_all(dir);
    }
}
