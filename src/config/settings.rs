use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::path::Path;

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::set_mode_and_owner;
use crate::kernel::touch::TouchPreset;
use crate::kernel::{PerformanceLevel, TuningOptions};

/// Per-application tuning profile separating library membership from feature toggles.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GameProfile {
    pub package_name: String,
    pub label: String,
    pub is_added_to_library: bool,
    pub performance_level: PerformanceLevel,
    pub thermal_bypass_enabled: bool,
    pub fpsgo_off_enabled: bool,
    pub charge_stop_enabled: bool,
    pub touch_response_boost: bool,
    pub touch_preset: TouchPreset,
    pub gyro_boost_enabled: bool,
    pub target_refresh_rate: Option<u32>,
    pub bg_killer_enabled: bool,
    pub telemetry_shield_enabled: bool,
}

impl GameProfile {
    /// Builds a full-performance gaming default profile for a user-added application.
    pub fn default_for_package(package_name: &str, label: &str) -> Self {
        Self {
            package_name: package_name.to_string(),
            label: label.to_string(),
            is_added_to_library: true,
            performance_level: PerformanceLevel::Extreme,
            thermal_bypass_enabled: true,
            fpsgo_off_enabled: false,
            charge_stop_enabled: true,
            touch_response_boost: true,
            touch_preset: TouchPreset::extreme(),
            gyro_boost_enabled: true,
            target_refresh_rate: Some(120),
            bg_killer_enabled: true,
            telemetry_shield_enabled: false,
        }
    }

    pub fn to_tuning_options(&self) -> TuningOptions {
        TuningOptions {
            level: self.performance_level,
            thermal_bypass: self.thermal_bypass_enabled,
            fpsgo_off: self.fpsgo_off_enabled,
            charge_stop: self.charge_stop_enabled,
            touch_boost: self.touch_response_boost,
            touch_preset: self.touch_preset.clone(),
            target_refresh_rate: self.target_refresh_rate,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct AppConfig {
    pub battery_floor_percent: u8,
    pub battery_hysteresis_percent: u8,
    pub max_battery_temp_c: f32,
    pub max_soc_temp_c: f32,
    pub graceful_exit_delay_secs: u64,
    /// Explicit empty collection by default; user adds installed apps cleanly.
    pub profiles: HashMap<String, GameProfile>,
}

impl AppConfig {
    pub fn new() -> Self {
        Self {
            battery_floor_percent: 20,
            battery_hysteresis_percent: 5,
            max_battery_temp_c: 48.0,
            max_soc_temp_c: 85.0,
            graceful_exit_delay_secs: 8,
            profiles: HashMap::new(),
        }
    }

    pub fn add_or_update_profile(&mut self, profile: GameProfile) {
        self.profiles.insert(profile.package_name.clone(), profile);
    }

    pub fn remove_profile(&mut self, package_name: &str) -> Option<GameProfile> {
        self.profiles.remove(package_name)
    }

    pub fn load_or_create<P: AsRef<Path>>(path: P) -> Result<Self> {
        let p = path.as_ref();
        if p.exists() {
            let content = fs::read_to_string(p)
                .map_err(|e| GameSpaceError::KernelIo(p.to_string_lossy().into_owned(), e))?;
            let cfg: AppConfig = serde_json::from_str(&content)?;
            Ok(cfg)
        } else {
            let cfg = Self::new();
            cfg.save(p)?;
            Ok(cfg)
        }
    }

    pub fn save<P: AsRef<Path>>(&self, path: P) -> Result<()> {
        let p = path.as_ref();
        if let Some(parent) = p.parent() {
            fs::create_dir_all(parent)
                .map_err(|e| GameSpaceError::KernelIo(parent.to_string_lossy().into_owned(), e))?;
        }
        let json = serde_json::to_string_pretty(self)?;
        fs::write(p, json)
            .map_err(|e| GameSpaceError::KernelIo(p.to_string_lossy().into_owned(), e))?;
        let _ = set_mode_and_owner(&p.to_string_lossy(), Some(0o600), None, None);
        Ok(())
    }
}
