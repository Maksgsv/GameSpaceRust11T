use gamespace_core::bridge::EngineOrchestrator;
use gamespace_core::config::{
    AppConfig, CrosshairConfig, JsonConfigStore, PerGameConfig, QuickToolSlot, TouchProfile,
};
use gamespace_core::gyro::GyroRateEstimator;
use gamespace_core::logger::LiveLogger;
use gamespace_core::mapping::JsonProfileManager;
use gamespace_core::root_shell::RootShellSession;
use gamespace_core::touch_engine::{DisplayBounds, TouchEngine, UinputPipeInjector};
use gamespace_hardware::KernelManager;
use serde::Deserialize;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, Once, OnceLock};

static LOGGER_INIT: Once = Once::new();
static RUNTIME: OnceLock<Arc<AgateRuntime>> = OnceLock::new();

pub fn init_android_logger() {
    LOGGER_INIT.call_once(|| {
        #[cfg(target_os = "android")]
        {
            android_logger::init_once(
                android_logger::Config::default()
                    .with_max_level(log::LevelFilter::Info)
                    .with_tag("GameSpaceRust"),
            );
        }
    });
}

pub struct AgateRuntime {
    pub root_shell: Arc<RootShellSession>,
    pub orchestrator: EngineOrchestrator,
    pub kernel: Mutex<KernelManager>,
    pub config: Mutex<Option<Arc<JsonConfigStore>>>,
    pub mapping_store: Mutex<Option<JsonProfileManager>>,
    pub uinput_injector: Arc<UinputPipeInjector>,
    pub touch_bounds: Arc<Mutex<DisplayBounds>>,
    pub touch_engine: Mutex<Option<TouchEngine>>,
    pub gyro_estimator: Mutex<GyroRateEstimator>,
    pub live_logger: LiveLogger,
}

impl AgateRuntime {
    fn new() -> Self {
        let root_shell = Arc::new(RootShellSession::default());
        let orchestrator = EngineOrchestrator::new(root_shell.clone());
        let touch_bounds = Arc::new(Mutex::new(DisplayBounds::default()));
        let uinput_injector = Arc::new(UinputPipeInjector::new(Arc::clone(&touch_bounds)));
        Self {
            root_shell,
            orchestrator,
            kernel: Mutex::new(KernelManager::new()),
            config: Mutex::new(None),
            mapping_store: Mutex::new(None),
            uinput_injector,
            touch_bounds,
            touch_engine: Mutex::new(None),
            gyro_estimator: Mutex::new(GyroRateEstimator::default()),
            live_logger: LiveLogger::new(),
        }
    }

    pub fn bootstrap(
        &self,
        native_lib_dir: &str,
        files_dir: &str,
        log_dir: &str,
        is_debuggable: bool,
    ) {
        self.root_shell.set_verbose(is_debuggable);
        if !native_lib_dir.trim().is_empty() {
            self.orchestrator.set_native_lib_dir(native_lib_dir.trim());
            let cli_path = self.orchestrator.resolve_cli_path();
            self.uinput_injector.set_cli_path(cli_path);
        }
        if !files_dir.trim().is_empty() {
            let base = PathBuf::from(files_dir.trim());
            let cfg_store = Arc::new(JsonConfigStore::open(&base));
            let log_enabled = cfg_store.snapshot().live_log_enabled;
            *self.config.lock().unwrap_or_else(|e| e.into_inner()) = Some(cfg_store);
            *self.mapping_store.lock().unwrap_or_else(|e| e.into_inner()) =
                Some(JsonProfileManager::new(base.join("touch_mappings")));
            if !log_dir.trim().is_empty() {
                self.live_logger
                    .init(PathBuf::from(log_dir.trim()), log_enabled);
            }
        } else if !log_dir.trim().is_empty() {
            self.live_logger.init(PathBuf::from(log_dir.trim()), true);
        }
    }

    pub fn ensure_touch_engine(&self) {
        let mut guard = self
            .touch_engine
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if guard.is_none() {
            *guard = Some(TouchEngine::new(
                self.uinput_injector.clone(),
                Arc::clone(&self.touch_bounds),
            ));
        }
    }

    pub fn config_store(&self) -> Option<Arc<JsonConfigStore>> {
        self.config.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn config_snapshot(&self) -> AppConfig {
        self.config_store().as_deref().map(JsonConfigStore::snapshot).unwrap_or_default()
    }

    pub fn update_config<F, R>(&self, f: F) -> Result<R, String>
    where
        F: FnOnce(&mut AppConfig) -> R,
    {
        let guard = self.config.lock().unwrap_or_else(|e| e.into_inner());
        let Some(store) = guard.as_ref() else {
            return Err("config store not initialized".to_string());
        };
        store.update(f)
    }
}

pub fn runtime() -> &'static Arc<AgateRuntime> {
    init_android_logger();
    RUNTIME.get_or_init(|| Arc::new(AgateRuntime::new()))
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConfigPatch {
    pub auto_game_detection: Option<bool>,
    pub thermal_bypass_enabled: Option<bool>,
    pub telemetry_shield_enabled: Option<bool>,
    pub background_killer_enabled: Option<bool>,
    pub global_cpu_lock_default: Option<bool>,
    pub global_bypass_default: Option<bool>,
    pub battery_protection_floor: Option<i32>,
    pub thermal_threshold_battery: Option<i32>,
    pub thermal_threshold_soc: Option<i32>,
    pub global_touch_profile: Option<TouchProfile>,
    pub sidebar_edge: Option<String>,
    pub sidebar_handle_y_fraction: Option<f32>,
    pub sidebar_shortcuts_customized: Option<bool>,
    pub sidebar_shortcut_packages: Option<Vec<String>>,
    pub color_palette_mode: Option<String>,
    pub live_log_enabled: Option<bool>,
    pub live_log_last_exit_ts: Option<i64>,
    pub legacy_migrated: Option<bool>,
    pub crosshair: Option<CrosshairConfig>,
    pub right_panel_tools: Option<Vec<QuickToolSlot>>,
}

impl ConfigPatch {
    pub fn apply(self, cfg: &mut AppConfig) {
        if let Some(v) = self.auto_game_detection {
            cfg.auto_game_detection = v;
        }
        if let Some(v) = self.thermal_bypass_enabled {
            cfg.thermal_bypass_enabled = v;
        }
        if let Some(v) = self.telemetry_shield_enabled {
            cfg.telemetry_shield_enabled = v;
        }
        if let Some(v) = self.background_killer_enabled {
            cfg.background_killer_enabled = v;
        }
        if let Some(v) = self.global_cpu_lock_default {
            cfg.global_cpu_lock_default = v;
        }
        if let Some(v) = self.global_bypass_default {
            cfg.global_bypass_default = v;
        }
        if let Some(v) = self.battery_protection_floor {
            cfg.battery_protection_floor = v;
        }
        if let Some(v) = self.thermal_threshold_battery {
            cfg.thermal_threshold_battery = v;
        }
        if let Some(v) = self.thermal_threshold_soc {
            cfg.thermal_threshold_soc = v;
        }
        if let Some(v) = self.global_touch_profile {
            cfg.global_touch_profile = v;
        }
        if let Some(v) = self.sidebar_edge {
            cfg.sidebar_edge = v;
        }
        if let Some(v) = self.sidebar_handle_y_fraction {
            cfg.sidebar_handle_y_fraction = v;
        }
        if let Some(v) = self.sidebar_shortcuts_customized {
            cfg.sidebar_shortcuts_customized = v;
        }
        if let Some(v) = self.sidebar_shortcut_packages {
            cfg.sidebar_shortcut_packages = v;
        }
        if let Some(v) = self.color_palette_mode {
            cfg.color_palette_mode = v;
        }
        if let Some(v) = self.live_log_enabled {
            cfg.live_log_enabled = v;
        }
        if let Some(v) = self.live_log_last_exit_ts {
            cfg.live_log_last_exit_ts = v;
        }
        if let Some(v) = self.legacy_migrated {
            cfg.legacy_migrated = v;
        }
        if let Some(v) = self.crosshair {
            cfg.crosshair = v;
        }
        if let Some(v) = self.right_panel_tools {
            cfg.right_panel_tools = v;
        }
    }
}

#[derive(Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct GameProfilePatch {
    pub perf_level: Option<String>,
    pub cpu_lock_enabled: Option<bool>,
    pub refresh_rate: Option<i32>,
    pub bypass_enabled: Option<bool>,
    pub overlay_enabled: Option<bool>,
    pub gyro_lock_enabled: Option<bool>,
    pub fpsgo_disabled: Option<bool>,
    pub custom_touch_profile: Option<TouchProfile>,
    pub mapping_enabled: Option<bool>,
    pub saturation_boost: Option<f32>,
}

impl GameProfilePatch {
    pub fn apply(self, game: &mut PerGameConfig) {
        if let Some(level) = self.perf_level {
            let norm = gamespace_core::config::normalize_perf_level(Some(&level), "extreme");
            game.cpu_lock_enabled = Some(norm == "extreme");
            game.perf_level = Some(norm);
        }
        if let Some(v) = self.cpu_lock_enabled {
            game.cpu_lock_enabled = Some(v);
        }
        if let Some(v) = self.refresh_rate {
            game.refresh_rate = Some(gamespace_core::config::normalize_refresh_rate(v));
        }
        if let Some(v) = self.bypass_enabled {
            game.bypass_enabled = Some(v);
        }
        if let Some(v) = self.overlay_enabled {
            game.overlay_enabled = Some(v);
        }
        if let Some(v) = self.gyro_lock_enabled {
            game.gyro_lock_enabled = Some(v);
        }
        if let Some(v) = self.fpsgo_disabled {
            game.fpsgo_disabled = Some(v);
        }
        if let Some(v) = self.custom_touch_profile {
            game.custom_touch_profile = Some(v.sanitized());
        }
        if let Some(v) = self.mapping_enabled {
            game.mapping_enabled = Some(v);
        }
        if let Some(v) = self.saturation_boost {
            game.saturation_boost = Some(gamespace_core::config::normalize_saturation_boost(v));
        }
    }
}
