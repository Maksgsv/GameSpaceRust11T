//! Configuration and Per-Game Profile Management

use crate::error::{GameSpaceError, Result};
use crate::kernel::PerformanceLevel;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::path::Path;

pub const CONFIG_FILE_PATH: &str = "/data/adb/agate/games_config.json";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct GameProfile {
    pub package_name: String,
    pub display_name: String,
    pub performance_level: String, // "extreme", "balanced", "powersave"
    pub charge_stop_enabled: bool,
    pub thermal_bypass_enabled: bool,
    pub target_refresh_rate: u32,  // 60, 90, 120
    pub touch_response_boost: bool,
}

impl GameProfile {
    pub fn default_for(package_name: &str, display_name: &str) -> Self {
        Self {
            package_name: package_name.to_string(),
            display_name: display_name.to_string(),
            performance_level: "extreme".to_string(),
            charge_stop_enabled: true,
            thermal_bypass_enabled: true,
            target_refresh_rate: 120,
            touch_response_boost: true,
        }
    }

    pub fn get_perf_level(&self) -> PerformanceLevel {
        match self.performance_level.to_lowercase().as_str() {
            "extreme" => PerformanceLevel::Extreme,
            "powersave" => PerformanceLevel::Powersave,
            _ => PerformanceLevel::Balanced,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AppConfig {
    pub global_thermal_safety_temp: f32, // default 48.0 C battery
    pub global_soc_safety_temp: f32,     // default 85.0 C SoC
    pub battery_floor_percent: u32,      // default 20%
    pub games: HashMap<String, GameProfile>,
}

impl Default for AppConfig {
    fn default() -> Self {
        let mut games = HashMap::new();
        // Common popular competitive games preconfigured
        games.insert(
            "com.mobile.legends".to_string(),
            GameProfile::default_for("com.mobile.legends", "Mobile Legends: Bang Bang"),
        );
        games.insert(
            "com.dts.freefireth".to_string(),
            GameProfile::default_for("com.dts.freefireth", "Free Fire"),
        );
        games.insert(
            "com.tencent.ig".to_string(),
            GameProfile::default_for("com.tencent.ig", "PUBG Mobile"),
        );
        games.insert(
            "com.miHoYo.GenshinImpact".to_string(),
            GameProfile::default_for("com.miHoYo.GenshinImpact", "Genshin Impact"),
        );

        Self {
            global_thermal_safety_temp: 48.0,
            global_soc_safety_temp: 85.0,
            battery_floor_percent: 20,
            games,
        }
    }
}

impl AppConfig {
    pub fn load_or_default() -> Self {
        if Path::new(CONFIG_FILE_PATH).exists() {
            if let Ok(content) = fs::read_to_string(CONFIG_FILE_PATH) {
                if let Ok(cfg) = serde_json::from_str::<Self>(&content) {
                    return cfg;
                }
            }
        }
        Self::default()
    }

    pub fn save(&self) -> Result<()> {
        let serialized = serde_json::to_string_pretty(self)
            .map_err(|e| GameSpaceError::Parse(e.to_string()))?;

        if let Some(parent) = Path::new(CONFIG_FILE_PATH).parent() {
            let _ = fs::create_dir_all(parent);
        }

        fs::write(CONFIG_FILE_PATH, serialized)
            .map_err(|e| GameSpaceError::KernelIo(CONFIG_FILE_PATH.to_string(), e))?;

        Ok(())
    }
}
