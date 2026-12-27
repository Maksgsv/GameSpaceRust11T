pub mod display;
pub mod fpsgo;
pub mod io;
pub mod power;
pub mod ppm;
pub mod snapshot;
pub mod thermal;
pub mod touch;
pub mod uclamp;
pub mod uinput;

use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;
use std::time::{Duration, Instant};

use self::display::DisplayController;
use self::fpsgo::FpsgoController;
use self::io::{
    cached_first_node, ensure_secure_dir, read_node, read_u64_node, write_atomic_secure,
    ThermalZones,
};
use self::power::{PowerController, PowerSafetyConfig};
use self::ppm::PpmController;
use self::snapshot::{KernelSnapshot, DEFAULT_AGATE_DIR};
use self::thermal::ThermalController;
use self::touch::{TouchController, TouchPreset};
use self::uclamp::UclampManager;
use crate::error::{GameSpaceError, Result};

const TUNING_ACTIVE_FILE: &str = "tuning.active";
const THERMAL_BYPASS_ACTIVE_FILE: &str = "thermal_bypass.active";
const ZONES_REPROBE_INTERVAL: Duration = Duration::from_secs(30);

const CPU_LITTLE_CANDIDATES: &[&str] = &[
    "/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq",
    "/sys/devices/system/cpu/cpufreq/policy0/scaling_cur_freq",
];
const CPU_BIG_CANDIDATES: &[&str] = &[
    "/sys/devices/system/cpu/cpu4/cpufreq/scaling_cur_freq",
    "/sys/devices/system/cpu/cpufreq/policy4/scaling_cur_freq",
];
const CPU_PRIME_CANDIDATES: &[&str] = &[
    "/sys/devices/system/cpu/cpu7/cpufreq/scaling_cur_freq",
    "/sys/devices/system/cpu/cpufreq/policy7/scaling_cur_freq",
];
const GPU_FREQ_CANDIDATES: &[&str] = &[
    "/sys/kernel/ged/hal/current_freqency",
    "/sys/kernel/ged/hal/current_frequency",
];
const GPU_VAR_DUMP: &str = "/proc/gpufreq/gpufreq_var_dump";

static PROBED_CPU_LITTLE: OnceLock<Option<&'static str>> = OnceLock::new();
static PROBED_CPU_BIG: OnceLock<Option<&'static str>> = OnceLock::new();
static PROBED_CPU_PRIME: OnceLock<Option<&'static str>> = OnceLock::new();
static PROBED_GPU_FREQ: OnceLock<Option<&'static str>> = OnceLock::new();
static GED_DENIED: AtomicBool = AtomicBool::new(false);

fn is_unprivileged_android() -> bool {
    #[cfg(target_os = "android")]
    {
        unsafe { libc::geteuid() != 0 }
    }
    #[cfg(not(target_os = "android"))]
    {
        false
    }
}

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
    #[serde(default)]
    pub battery_floor_percent: Option<u8>,
    #[serde(default)]
    pub max_battery_temp_c: Option<f32>,
    #[serde(default)]
    pub saturation_boost: Option<f32>,
}

impl Default for TuningOptions {
    fn default() -> Self {
        Self {
            level: PerformanceLevel::Extreme,
            thermal_bypass: true,
            fpsgo_off: true,
            charge_stop: true,
            touch_boost: true,
            touch_preset: TouchPreset::default(),
            target_refresh_rate: Some(120),
            battery_floor_percent: None,
            max_battery_temp_c: None,
            saturation_boost: None,
        }
    }
}

pub struct KernelManager {
    pub snapshot: Option<KernelSnapshot>,
    pub touch: TouchController,
    pub power: PowerController,
    pub zones: ThermalZones,
    last_zones_probe: Option<Instant>,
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
            touch: TouchController::with_state_dir(state_dir),
            power: PowerController::with_state_dir(PowerSafetyConfig::default(), state_dir),
            zones: ThermalZones::default(),
            last_zones_probe: None,
            current_level: PerformanceLevel::Balanced,
            state_dir: state_dir.to_path_buf(),
        }
    }

    pub fn state_dir(&self) -> &Path {
        &self.state_dir
    }

    fn write_marker(&self, file_name: &str, active: bool, payload: &str) {
        let path = self.state_dir.join(file_name);
        if active {
            if ensure_secure_dir(&self.state_dir).is_ok() {
                let _ = write_atomic_secure(&path, payload, 0o600);
            }
        } else if path.exists() {
            let _ = fs::remove_file(&path);
        }
    }

    pub fn is_tuning_active(&self) -> bool {
        self.state_dir.join(TUNING_ACTIVE_FILE).exists()
    }

    pub fn mark_tuning_active(&self, active: bool) {
        self.write_marker(TUNING_ACTIVE_FILE, active, "1\n");
    }

    pub fn mark_thermal_bypass_active(&self, active: bool) {
        let payload = if active {
            format!("{}\n", KernelSnapshot::read_boot_id())
        } else {
            String::new()
        };
        self.write_marker(THERMAL_BYPASS_ACTIVE_FILE, active, &payload);
    }

    pub fn is_thermal_bypass_active(&self) -> bool {
        if ThermalController::is_bypass_active_live() {
            return true;
        }
        let path = self.state_dir.join(THERMAL_BYPASS_ACTIVE_FILE);
        fs::read_to_string(&path).is_ok_and(|raw| {
            let saved = raw.trim();
            !saved.is_empty() && saved == KernelSnapshot::read_boot_id()
        })
    }

    pub fn snapshot_sspm_stock(&self) -> Option<String> {
        self.snapshot
            .as_ref()
            .map(|s| s.sspm_thermal_throttle_value().to_string())
    }

    pub fn ensure_snapshot(&mut self) -> Result<()> {
        if let Some(existing) = &self.snapshot {
            if existing.boot_id == KernelSnapshot::read_boot_id() {
                return Ok(());
            }
        }
        self.snapshot = Some(KernelSnapshot::load_or_capture(&self.state_dir)?);
        Ok(())
    }

    pub fn reconcile_startup_state(&mut self, active_game_running: bool) -> Result<bool> {
        if active_game_running {
            log::info!("Startup reconcile skipped: active game session detected");
            return Ok(false);
        }

        let needs_revert = self.is_tuning_active()
            || self.is_thermal_bypass_active()
            || DisplayController::has_any_baseline(&self.state_dir)
            || DisplayController::has_saturation_baseline(&self.state_dir)
            || !UclampManager::is_clean_baseline_in(&self.state_dir)
            || self.power.is_suspended()
            || self.touch.is_game_mode_active();

        if needs_revert {
            log::warn!("Detected dirty kernel state from prior session; restoring stock defaults");
            self.restore_default_mode()?;
            return Ok(true);
        }

        let bypass_path = self.state_dir.join(THERMAL_BYPASS_ACTIVE_FILE);
        if bypass_path.exists() {
            let _ = fs::remove_file(&bypass_path);
        }
        Ok(false)
    }

    pub fn apply_profile(&mut self, opts: &TuningOptions) -> Result<()> {
        if let Some(hz) = opts.target_refresh_rate.filter(|&hz| hz > 0) {
            if !matches!(hz, 60 | 90 | 120) {
                return Err(GameSpaceError::InvalidConfiguration(format!(
                    "Unsupported refresh rate {} Hz (supported: 60, 90, 120)",
                    hz
                )));
            }
        }
        if let Some(sat) = opts.saturation_boost {
            display::validate_saturation_level(sat)?;
        }

        self.power
            .update_safety_config(opts.battery_floor_percent, opts.max_battery_temp_c);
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

    fn apply_refresh_rate_option(&self, target_refresh_rate: Option<u32>) -> Result<bool> {
        if let Some(hz) = target_refresh_rate.filter(|&hz| hz > 0) {
            match DisplayController::apply_refresh_rate_in(hz, &self.state_dir) {
                Ok(()) => Ok(true),
                Err(e @ GameSpaceError::InvalidConfiguration(_)) => Err(e),
                Err(e) => {
                    log::warn!("Refresh rate setting skipped: {}", e);
                    Ok(false)
                }
            }
        } else {
            if DisplayController::has_any_baseline(&self.state_dir) {
                if let Err(e) = DisplayController::restore_default_refresh_rate_in(&self.state_dir)
                {
                    log::warn!("Refresh rate restore skipped when clearing target: {}", e);
                }
            }
            Ok(false)
        }
    }

    fn apply_saturation_option(&self, saturation_boost: Option<f32>) -> Result<bool> {
        if let Some(level) = saturation_boost {
            let valid = display::validate_saturation_level(level)?;
            if valid > display::SATURATION_ACTIVE_THRESHOLD {
                return match DisplayController::apply_saturation_in(valid, &self.state_dir) {
                    Ok(()) => Ok(true),
                    Err(e @ GameSpaceError::InvalidConfiguration(_)) => Err(e),
                    Err(e) => {
                        log::warn!("Display saturation setting skipped: {}", e);
                        Ok(false)
                    }
                };
            }
        }
        if DisplayController::has_saturation_baseline(&self.state_dir) {
            if let Err(e) = DisplayController::restore_default_saturation_in(&self.state_dir) {
                log::warn!("Display saturation restore skipped when clearing target: {}", e);
            }
        }
        Ok(false)
    }

    fn apply_profile_inner(&mut self, opts: &TuningOptions) -> Result<()> {
        let sspm_stock = self.snapshot_sspm_stock();

        if opts.level == PerformanceLevel::BatterySaver {
            self.restore_default_mode()?;
            let mut any_applied = false;
            if opts.touch_boost {
                match self.touch.apply_preset(opts.touch_preset.clone()) {
                    Ok(()) => any_applied = true,
                    Err(e) => log::warn!("Touch preset skipped in BatterySaver: {}", e),
                }
            }
            if opts.charge_stop {
                match self.power.enable_charge_stop() {
                    Ok(true) => any_applied = true,
                    Ok(false) => {
                        log::info!("Charge-stop skipped in BatterySaver due to safety floor/temp")
                    }
                    Err(e) => log::warn!("Charge-stop skipped in BatterySaver: {}", e),
                }
            }
            if self.apply_refresh_rate_option(opts.target_refresh_rate)? {
                any_applied = true;
            }
            if self.apply_saturation_option(opts.saturation_boost)? {
                any_applied = true;
            }
            if any_applied {
                self.mark_tuning_active(true);
            }
            return Ok(());
        }

        if opts.thermal_bypass {
            ThermalController::disable_thermal_throttling_with_sspm(sspm_stock.as_deref())?;
            self.mark_thermal_bypass_active(true);
        }
        if opts.level == PerformanceLevel::Extreme {
            UclampManager::apply_gaming_mode()?;
            PpmController::lock_max_frequencies_with_thermal_bypass(opts.thermal_bypass)?;
        } else {
            UclampManager::apply_balanced_mode()?;
            PpmController::apply_balanced_frequencies_with_thermal_bypass(opts.thermal_bypass)?;
        }
        if opts.fpsgo_off {
            FpsgoController::disable_throttling()?;
        } else {
            FpsgoController::apply_balanced()?;
        }
        if !opts.thermal_bypass {
            // Restore thermal procfs nodes and resume daemons AFTER PPM and FPSGO writes.
            ThermalController::restore_thermal_defaults_with_sspm(sspm_stock.as_deref())?;
            self.mark_thermal_bypass_active(false);
        }

        if opts.touch_boost {
            if let Err(e) = self.touch.apply_preset(opts.touch_preset.clone()) {
                log::warn!("Touch preset skipped/non-fatal: {}", e);
            }
        } else if let Err(e) = self.touch.restore_stock() {
            log::warn!("Touch restore skipped/non-fatal: {}", e);
        }

        if opts.charge_stop {
            match self.power.enable_charge_stop() {
                Ok(true) => {}
                Ok(false) => log::info!("Charge-stop skipped due to battery safety floor/temp"),
                Err(e) => log::warn!("Charge-stop non-fatal error: {}", e),
            }
        } else if let Err(e) = self.power.disable_charge_stop() {
            log::warn!("Charge-stop disable non-fatal error: {}", e);
        }

        let _ = self.apply_refresh_rate_option(opts.target_refresh_rate)?;
        let _ = self.apply_saturation_option(opts.saturation_boost)?;
        Ok(())
    }

    pub fn apply_extreme_mode(&mut self) -> Result<()> {
        self.apply_profile(&TuningOptions::default())?;
        log::info!("Applied Extreme Performance Mode");
        Ok(())
    }

    pub fn apply_balanced_mode(&mut self) -> Result<()> {
        let opts = TuningOptions {
            level: PerformanceLevel::Balanced,
            thermal_bypass: false,
            fpsgo_off: false,
            charge_stop: false,
            touch_boost: true,
            touch_preset: TouchPreset::default(),
            target_refresh_rate: Some(120),
            battery_floor_percent: None,
            max_battery_temp_c: None,
            saturation_boost: None,
        };
        self.apply_profile(&opts)?;
        log::info!("Applied Balanced Mode");
        Ok(())
    }

    pub fn restore_default_mode(&mut self) -> Result<()> {
        if self.snapshot.is_none() {
            if let Some(existing) = KernelSnapshot::load_existing_for_current_boot(&self.state_dir)
            {
                self.snapshot = Some(existing);
            } else if let Ok(snap) = KernelSnapshot::load_or_capture(&self.state_dir) {
                self.snapshot = Some(snap);
            }
        }

        let mut first_err: Option<GameSpaceError> = None;
        let mut track = |res: Result<()>| {
            if let Err(e) = res {
                log::warn!("Restore step reported warning: {}", e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
        };

        track(PpmController::restore_default_governor());
        track(FpsgoController::restore_defaults());

        let (top_min, fg_min, sspm_stock) = self
            .snapshot
            .as_ref()
            .map(|s| {
                (
                    Some(s.top_app_uclamp_min.as_str()),
                    Some(s.fg_uclamp_min.as_str()),
                    Some(s.sspm_thermal_throttle_value().to_string()),
                )
            })
            .unwrap_or((None, None, None));
        track(UclampManager::restore_stock(top_min, fg_min));

        track(self.touch.restore_stock());
        track(self.power.disable_charge_stop());
        self.power.reset_hysteresis();
        track(DisplayController::restore_default_refresh_rate_in(
            &self.state_dir,
        ));
        if DisplayController::has_saturation_baseline(&self.state_dir) {
            track(DisplayController::restore_default_saturation_in(
                &self.state_dir,
            ));
        }

        if let Some(snap) = &self.snapshot {
            track(snap.revert_all());
        }

        // Restore thermal procfs nodes and resume daemons LAST.
        let thermal_res =
            ThermalController::restore_thermal_defaults_with_sspm(sspm_stock.as_deref());
        if thermal_res.is_ok() {
            self.mark_thermal_bypass_active(false);
        }
        track(thermal_res);

        if first_err.is_none() {
            self.mark_tuning_active(false);
        }
        self.current_level = PerformanceLevel::Balanced;
        log::info!("Restored full stock kernel defaults across all subsystems");

        match first_err {
            Some(e) => Err(e),
            None => Ok(()),
        }
    }

    pub fn read_max_soc_temp_c(&mut self) -> Option<f32> {
        let missing_zones =
            self.zones.cpu_zone_temp_path.is_none() && self.zones.ap_zone_temp_path.is_none();
        if missing_zones
            && self
                .last_zones_probe
                .is_none_or(|prev| prev.elapsed() >= ZONES_REPROBE_INTERVAL)
        {
            self.zones = ThermalZones::load_cached_or_discover(&self.state_dir);
            self.last_zones_probe = Some(Instant::now());
        }
        self.zones.max_soc_temp_c()
    }

    pub fn read_telemetry_snapshot(&mut self) -> TelemetrySnapshot {
        let cpu_little_mhz = cached_first_node(&PROBED_CPU_LITTLE, CPU_LITTLE_CANDIDATES)
            .and_then(read_u64_node)
            .map(|k| k / 1000);
        let cpu_big_mhz = cached_first_node(&PROBED_CPU_BIG, CPU_BIG_CANDIDATES)
            .and_then(read_u64_node)
            .map(|k| k / 1000);
        let cpu_prime_mhz = cached_first_node(&PROBED_CPU_PRIME, CPU_PRIME_CANDIDATES)
            .and_then(read_u64_node)
            .map(|k| k / 1000)
            .or(cpu_big_mhz)
            .or(cpu_little_mhz);

        TelemetrySnapshot {
            soc_temp_c: self.read_max_soc_temp_c(),
            bat_temp_c: self.power.read_battery_temperature().ok(),
            battery_pct: self.power.read_battery_capacity().ok(),
            voltage_now_uv: self.power.read_voltage_now_uv().ok(),
            current_now_ua: self.power.read_current_now_ua().ok(),
            charge_stop: self.power.read_suspended_opt(),
            cpu_little_mhz,
            cpu_big_mhz,
            cpu_prime_mhz,
            gpu_mhz: read_gpu_freq_mhz(),
            gpu_load_pct: read_gpu_load_pct(),
            display_fps: DisplayController::read_current_fps(),
        }
    }
}

#[derive(Debug, Clone, Default)]
pub struct TelemetrySnapshot {
    pub soc_temp_c: Option<f32>,
    pub bat_temp_c: Option<f32>,
    pub battery_pct: Option<u8>,
    pub voltage_now_uv: Option<u64>,
    pub current_now_ua: Option<i64>,
    pub charge_stop: Option<bool>,
    pub cpu_little_mhz: Option<u64>,
    pub cpu_big_mhz: Option<u64>,
    pub cpu_prime_mhz: Option<u64>,
    pub gpu_mhz: Option<u64>,
    pub gpu_load_pct: Option<u64>,
    pub display_fps: Option<u64>,
}

pub fn parse_gpufreq_var_dump_freq_khz(raw: &str) -> Option<u64> {
    // Format from mtk_gpufreq_plat.c: "idx: 0, freq: 886000, vgpu: ..."
    let idx = raw.find("freq:")?;
    let after = raw.get(idx + 5..)?;
    after
        .split(|c: char| !c.is_ascii_digit())
        .find(|s| !s.is_empty())
        .and_then(|s| s.parse::<u64>().ok())
}

pub fn parse_gpufreq_var_dump_load_pct(raw: &str) -> Option<u64> {
    let idx = raw.find("gpu_loading")?;
    let after = raw.get(idx + "gpu_loading".len()..)?;
    after
        .split(|c: char| !c.is_ascii_digit())
        .find(|s| !s.is_empty())
        .and_then(|s| s.parse::<u64>().ok())
        .map(|v| v.min(100))
}

fn read_gpu_freq_mhz() -> Option<u64> {
    if is_unprivileged_android() || GED_DENIED.load(Ordering::Relaxed) {
        return None;
    }
    if let Some(node) = cached_first_node(&PROBED_GPU_FREQ, GPU_FREQ_CANDIDATES) {
        match read_node(node) {
            Ok(raw) => {
                let mut parts = raw.split_whitespace();
                if let Some(first) = parts.next().and_then(|s| s.parse::<u64>().ok()) {
                    let khz = parts
                        .next()
                        .and_then(|s| s.parse::<u64>().ok())
                        .unwrap_or(first);
                    return Some(khz / 1000);
                }
            }
            Err(GameSpaceError::PermissionDenied(_)) => {
                GED_DENIED.store(true, Ordering::Relaxed);
                return None;
            }
            Err(_) => {}
        }
    }
    match read_node(GPU_VAR_DUMP) {
        Ok(raw) => {
            if let Some(khz) = parse_gpufreq_var_dump_freq_khz(&raw) {
                return Some(khz / 1000);
            }
        }
        Err(GameSpaceError::PermissionDenied(_)) => {
            GED_DENIED.store(true, Ordering::Relaxed);
        }
        Err(_) => {}
    }
    None
}

fn read_gpu_load_pct() -> Option<u64> {
    if is_unprivileged_android() || GED_DENIED.load(Ordering::Relaxed) {
        return None;
    }
    let gpu_loading = match read_node("/sys/module/ged/parameters/gpu_loading") {
        Ok(raw) => raw
            .split_whitespace()
            .next()
            .and_then(|s| s.parse::<u64>().ok()),
        Err(GameSpaceError::PermissionDenied(_)) => {
            GED_DENIED.store(true, Ordering::Relaxed);
            return None;
        }
        Err(_) => None,
    };
    if let Some(v) = gpu_loading.filter(|&v| v > 0) {
        return Some(v.min(100));
    }
    match read_node("/sys/kernel/ged/hal/gpu_utilization") {
        Ok(raw) => {
            if let Some(v) = raw
                .split_whitespace()
                .next()
                .and_then(|s| s.parse::<u64>().ok())
            {
                return Some(v.min(100));
            }
        }
        Err(GameSpaceError::PermissionDenied(_)) => {
            GED_DENIED.store(true, Ordering::Relaxed);
            return None;
        }
        Err(_) => {}
    }
    if let Some(v) = gpu_loading {
        return Some(v.min(100));
    }
    match read_node(GPU_VAR_DUMP) {
        Ok(raw) => parse_gpufreq_var_dump_load_pct(&raw),
        Err(GameSpaceError::PermissionDenied(_)) => {
            GED_DENIED.store(true, Ordering::Relaxed);
            None
        }
        Err(_) => None,
    }
}

pub fn encode_telemetry_snapshot(snap: &TelemetrySnapshot) -> [i64; 12] {
    let u64_to_i64 = |value: u64| i64::try_from(value).unwrap_or(-1);
    [
        snap.cpu_little_mhz.map(u64_to_i64).unwrap_or(-1),
        snap.cpu_big_mhz.map(u64_to_i64).unwrap_or(-1),
        snap.cpu_prime_mhz.map(u64_to_i64).unwrap_or(-1),
        snap.gpu_mhz.map(u64_to_i64).unwrap_or(-1),
        snap.gpu_load_pct.map(u64_to_i64).unwrap_or(-1),
        snap.soc_temp_c
            .filter(|t| t.is_finite())
            .map(|t| (t * 1000.0).round() as i64)
            .unwrap_or(-1),
        snap.bat_temp_c
            .filter(|t| t.is_finite())
            .map(|t| (t * 10.0).round() as i64)
            .unwrap_or(-1),
        snap.voltage_now_uv.map(u64_to_i64).unwrap_or(-1),
        snap.current_now_ua.unwrap_or(i64::MIN),
        snap.battery_pct.map(|v| v as i64).unwrap_or(-1),
        snap.charge_stop.map(|b| if b { 1 } else { 0 }).unwrap_or(-1),
        snap.display_fps.map(u64_to_i64).unwrap_or(-1),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicU64;

    static SEQ: AtomicU64 = AtomicU64::new(0);

    #[test]
    fn test_thermal_zones_reprobe_after_interval_when_empty() {
        let dir = std::env::temp_dir().join(format!(
            "gamespace_zones_reprobe_{}_{}",
            std::process::id(),
            SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir_all(&dir).unwrap();

        let mut km = KernelManager::with_state_dir(&dir);
        assert!(km.last_zones_probe.is_none());
        let first = km.read_max_soc_temp_c();
        assert!(km.last_zones_probe.is_some());

        if first.is_none() {
            let dummy_cpu = dir.join("cpu_temp");
            fs::write(&dummy_cpu, "43500\n").unwrap();
            let boot_id = KernelSnapshot::read_boot_id();
            fs::write(
                dir.join("thermal_zones.cache"),
                format!("{}\n{}\n\n", boot_id, dummy_cpu.to_string_lossy()),
            )
            .unwrap();

            assert!(km.read_max_soc_temp_c().is_none());

            km.last_zones_probe = Instant::now().checked_sub(ZONES_REPROBE_INTERVAL);
            if km.last_zones_probe.is_some() {
                let temp = km.read_max_soc_temp_c().unwrap();
                assert!((temp - 43.5).abs() < 0.01);
            }
        }

        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn test_parse_gpufreq_var_dump_fallback() {
        let sample = "idx: 2, freq: 886000, vgpu: 750000\n(real) freq: 886000\ngpu_loading = 64\n";
        assert_eq!(parse_gpufreq_var_dump_freq_khz(sample), Some(886000));
        assert_eq!(parse_gpufreq_var_dump_load_pct(sample), Some(64));
        assert_eq!(parse_gpufreq_var_dump_freq_khz("empty"), None);
    }
}
