use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::OnceLock;

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::{cached_first_node, ensure_secure_dir, read_u64_node, write_atomic_secure};
use crate::kernel::snapshot::DEFAULT_AGATE_DIR;

pub const MIN_RR_BASELINE_NAME: &str = "display_min_rr.baseline";
pub const EXTREME_RR_BASELINE_NAME: &str = "display_extreme_rr.baseline";
pub const PEAK_RR_BASELINE_NAME: &str = "display_peak_rr.baseline";
pub const USER_RR_BASELINE_NAME: &str = "display_user_rr.baseline";
pub const SATURATION_ACTIVE_NAME: &str = "display_saturation.active";
pub const UNSET_SENTINEL: &str = "__UNSET__";

pub const MIN_SATURATION_LEVEL: f32 = 1.0;
pub const MAX_SATURATION_LEVEL: f32 = 2.0;
pub const DEFAULT_SATURATION_LEVEL: f32 = 1.0;
pub const SATURATION_ACTIVE_THRESHOLD: f32 = 1.001;

pub const ALL_BASELINE_NAMES: [&str; 4] = [
    MIN_RR_BASELINE_NAME,
    PEAK_RR_BASELINE_NAME,
    USER_RR_BASELINE_NAME,
    EXTREME_RR_BASELINE_NAME,
];

const DYNAMIC_FPS_CANDIDATES: &[&str] = &[
    "/sys/devices/virtual/mi_display/disp_feature/disp-DSI-0/dynamic_fps",
    "/sys/class/mi_display/disp_feature/disp-DSI-0/dynamic_fps",
    "/sys/devices/virtual/mi_display/disp_feature/dynamic_fps",
    "/sys/class/mi_display/disp_feature/dynamic_fps",
];
static PROBED_DYNAMIC_FPS: OnceLock<Option<&'static str>> = OnceLock::new();

struct SettingSpec {
    file_name: &'static str,
    key: &'static str,
    allowed: Option<&'static [&'static str]>,
    require_int: bool,
}

const RESTORE_SPECS: [SettingSpec; 4] = [
    SettingSpec {
        file_name: MIN_RR_BASELINE_NAME,
        key: "min_refresh_rate",
        allowed: None,
        require_int: false,
    },
    SettingSpec {
        file_name: PEAK_RR_BASELINE_NAME,
        key: "peak_refresh_rate",
        allowed: None,
        require_int: false,
    },
    SettingSpec {
        file_name: USER_RR_BASELINE_NAME,
        key: "user_refresh_rate",
        allowed: None,
        require_int: true,
    },
    SettingSpec {
        file_name: EXTREME_RR_BASELINE_NAME,
        key: "extreme_refresh_rate",
        allowed: Some(&["0", "1"]),
        require_int: false,
    },
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BaselineRestoreAction {
    RestoreValue(String),
    DeleteKey,
    NoOp,
}

fn is_valid_refresh_setting_value(
    raw: &str,
    allowed: Option<&[&str]>,
    require_int: bool,
) -> bool {
    if let Some(allowed_vals) = allowed {
        return allowed_vals.contains(&raw);
    }
    if raw.is_empty() {
        return false;
    }
    if require_int {
        return raw.bytes().all(|b| b.is_ascii_digit())
            && raw.parse::<u32>().is_ok_and(|v| v <= 1000);
    }
    let mut parts = raw.split('.');
    let Some(int_part) = parts.next() else {
        return false;
    };
    if int_part.is_empty() || !int_part.bytes().all(|b| b.is_ascii_digit()) {
        return false;
    }
    let shape_ok = match (parts.next(), parts.next()) {
        (None, _) => true,
        (Some(frac), None) => !frac.is_empty() && frac.bytes().all(|b| b.is_ascii_digit()),
        (Some(_), Some(_)) => false,
    };
    shape_ok
        && raw
            .parse::<f64>()
            .is_ok_and(|v| v.is_finite() && (0.0..=1000.0).contains(&v))
}

pub fn parse_baseline_action(
    saved: Option<&str>,
    allowed: Option<&[&str]>,
    require_int: bool,
) -> BaselineRestoreAction {
    let Some(raw) = saved.map(str::trim).filter(|s| !s.is_empty()) else {
        return BaselineRestoreAction::NoOp;
    };
    if raw == UNSET_SENTINEL {
        return BaselineRestoreAction::DeleteKey;
    }
    if is_valid_refresh_setting_value(raw, allowed, require_int) {
        BaselineRestoreAction::RestoreValue(raw.to_string())
    } else {
        BaselineRestoreAction::NoOp
    }
}

pub fn validate_saturation_level(level: f32) -> Result<f32> {
    if !level.is_finite() || !(MIN_SATURATION_LEVEL..=MAX_SATURATION_LEVEL).contains(&level) {
        return Err(GameSpaceError::InvalidConfiguration(format!(
            "Unsupported display saturation {} (expected finite 1.0..=2.0)",
            level
        )));
    }
    Ok(level)
}

pub fn format_saturation_arg(level: f32) -> String {
    if !level.is_finite() || level <= SATURATION_ACTIVE_THRESHOLD {
        "1.0".to_string()
    } else {
        format!(
            "{:.2}",
            level.clamp(MIN_SATURATION_LEVEL, MAX_SATURATION_LEVEL)
        )
    }
}

pub struct DisplayController;

impl DisplayController {
    fn baseline_path(state_dir: &Path, name: &str) -> PathBuf {
        state_dir.join(name)
    }

    pub fn has_any_baseline(state_dir: &Path) -> bool {
        ALL_BASELINE_NAMES
            .iter()
            .any(|name| Self::baseline_path(state_dir, name).exists())
    }

    pub fn read_current_fps() -> Option<u64> {
        let node = cached_first_node(&PROBED_DYNAMIC_FPS, DYNAMIC_FPS_CANDIDATES)?;
        read_u64_node(node)
    }

    fn read_system_setting(key: &str) -> Result<Option<String>> {
        let out = Command::new("/system/bin/settings")
            .args(["get", "system", key])
            .stdin(Stdio::null())
            .stderr(Stdio::null())
            .output()
            .map_err(|e| {
                GameSpaceError::ExecutionFailed(format!("settings get system {}: {}", key, e))
            })?;
        if !out.status.success() {
            return Err(GameSpaceError::ExecutionFailed(format!(
                "settings get system {} exited with {}",
                key, out.status
            )));
        }
        let val = String::from_utf8_lossy(&out.stdout).trim().to_string();
        Ok((!val.is_empty() && val != "null").then_some(val))
    }

    fn capture_baseline_once(state_dir: &Path, spec: &SettingSpec) -> Result<bool> {
        let path = Self::baseline_path(state_dir, spec.file_name);
        if path.exists() {
            return Ok(false);
        }
        let val = match Self::read_system_setting(spec.key)? {
            Some(v) => {
                if !is_valid_refresh_setting_value(&v, spec.allowed, spec.require_int) {
                    return Err(GameSpaceError::Parse(format!(
                        "Unexpected display setting {}='{}'; refusing to overwrite without valid baseline",
                        spec.key, v
                    )));
                }
                v
            }
            None => UNSET_SENTINEL.to_string(),
        };
        ensure_secure_dir(state_dir)?;
        write_atomic_secure(&path, &val, 0o600)?;
        Ok(true)
    }

    fn run_settings(args: &[&str]) -> Result<()> {
        let status = Command::new("/system/bin/settings")
            .args(args)
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
            .map_err(|e| GameSpaceError::ExecutionFailed(format!("settings command: {}", e)))?;

        if !status.success() {
            return Err(GameSpaceError::ExecutionFailed(format!(
                "settings {} exited with {}",
                args.join(" "),
                status
            )));
        }
        Ok(())
    }

    pub fn apply_refresh_rate(hz: u32) -> Result<()> {
        Self::apply_refresh_rate_in(hz, Path::new(DEFAULT_AGATE_DIR))
    }

    pub fn apply_refresh_rate_in(hz: u32, state_dir: &Path) -> Result<()> {
        if !matches!(hz, 60 | 90 | 120) {
            return Err(GameSpaceError::InvalidConfiguration(format!(
                "Unsupported refresh rate {} Hz (supported: 60, 90, 120)",
                hz
            )));
        }

        let min_spec = &RESTORE_SPECS[0];
        let peak_spec = &RESTORE_SPECS[1];
        let user_spec = &RESTORE_SPECS[2];
        let extreme_spec = &RESTORE_SPECS[3];

        // Capture mandatory baselines before writing any key; abort on read failure so
        // we never overwrite a refresh rate we cannot later restore.
        let min_created = Self::capture_baseline_once(state_dir, min_spec)?;
        let peak_created = match Self::capture_baseline_once(state_dir, peak_spec) {
            Ok(created) => created,
            Err(e) => {
                if min_created {
                    let _ = fs::remove_file(Self::baseline_path(state_dir, min_spec.file_name));
                }
                return Err(e);
            }
        };

        let rate_str = format!("{}.0", hz);
        if let Err(e) = Self::run_settings(&["put", "system", min_spec.key, &rate_str]) {
            if min_created {
                let _ = fs::remove_file(Self::baseline_path(state_dir, min_spec.file_name));
            }
            if peak_created {
                let _ = fs::remove_file(Self::baseline_path(state_dir, peak_spec.file_name));
            }
            return Err(e);
        }

        if let Err(e) = Self::run_settings(&["put", "system", peak_spec.key, &rate_str]) {
            let _ = Self::restore_setting_from_baseline(state_dir, min_spec);
            if peak_created {
                let _ = fs::remove_file(Self::baseline_path(state_dir, peak_spec.file_name));
            }
            return Err(e);
        }

        match Self::capture_baseline_once(state_dir, user_spec) {
            Ok(user_created) => {
                if Self::run_settings(&["put", "system", user_spec.key, &hz.to_string()]).is_err()
                    && user_created
                {
                    let _ = fs::remove_file(Self::baseline_path(state_dir, user_spec.file_name));
                }
            }
            Err(e) => log::debug!("Skipping optional user_refresh_rate baseline: {}", e),
        }

        match Self::capture_baseline_once(state_dir, extreme_spec) {
            Ok(extreme_created) => {
                let extreme_path = Self::baseline_path(state_dir, extreme_spec.file_name);
                let mut wrote_extreme = false;
                if let Ok(saved) = fs::read_to_string(&extreme_path) {
                    let trimmed = saved.trim();
                    if trimmed == "0" || trimmed == "1" {
                        let flag = if hz >= 120 { "1" } else { "0" };
                        wrote_extreme =
                            Self::run_settings(&["put", "system", extreme_spec.key, flag]).is_ok();
                    }
                }
                if !wrote_extreme && extreme_created {
                    let _ = fs::remove_file(&extreme_path);
                }
            }
            Err(e) => log::debug!("Skipping optional extreme_refresh_rate baseline: {}", e),
        }

        log::info!("Set display min/peak refresh rate to {} Hz", hz);
        Ok(())
    }

    fn restore_setting_from_baseline(state_dir: &Path, spec: &SettingSpec) -> Result<()> {
        let path = Self::baseline_path(state_dir, spec.file_name);
        let saved = fs::read_to_string(&path).ok();
        match parse_baseline_action(saved.as_deref(), spec.allowed, spec.require_int) {
            BaselineRestoreAction::RestoreValue(val) => {
                Self::run_settings(&["put", "system", spec.key, &val])?;
                let _ = fs::remove_file(&path);
            }
            BaselineRestoreAction::DeleteKey => {
                Self::run_settings(&["delete", "system", spec.key])?;
                let _ = fs::remove_file(&path);
            }
            BaselineRestoreAction::NoOp => {
                if saved.is_some() {
                    let _ = fs::remove_file(&path);
                }
            }
        }
        Ok(())
    }

    pub fn restore_default_refresh_rate() -> Result<()> {
        Self::restore_default_refresh_rate_in(Path::new(DEFAULT_AGATE_DIR))
    }

    pub fn restore_default_refresh_rate_in(state_dir: &Path) -> Result<()> {
        let mut first_err = None;
        for spec in &RESTORE_SPECS {
            if let Err(e) = Self::restore_setting_from_baseline(state_dir, spec) {
                log::warn!("Display refresh restore warning: {}", e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
        }

        match first_err {
            Some(e) => Err(e),
            None => {
                log::info!("Restored stock display adaptive refresh rate");
                Ok(())
            }
        }
    }

    pub fn has_saturation_baseline(state_dir: &Path) -> bool {
        Self::baseline_path(state_dir, SATURATION_ACTIVE_NAME).exists()
    }

    fn run_surface_flinger_saturation(value_str: &str) -> Result<()> {
        let status = Command::new("/system/bin/service")
            .args(["call", "SurfaceFlinger", "1022", "f", value_str])
            .stdin(Stdio::null())
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .status()
            .map_err(|e| {
                GameSpaceError::ExecutionFailed(format!(
                    "service call SurfaceFlinger 1022 f {}: {}",
                    value_str, e
                ))
            })?;

        if !status.success() {
            return Err(GameSpaceError::ExecutionFailed(format!(
                "service call SurfaceFlinger 1022 f {} exited with {}",
                value_str, status
            )));
        }
        Ok(())
    }

    pub fn apply_saturation(level: f32) -> Result<()> {
        Self::apply_saturation_in(level, Path::new(DEFAULT_AGATE_DIR))
    }

    pub fn apply_saturation_in(level: f32, state_dir: &Path) -> Result<()> {
        Self::apply_saturation_in_with(level, state_dir, Self::run_surface_flinger_saturation)
    }

    fn apply_saturation_in_with<F>(level: f32, state_dir: &Path, exec: F) -> Result<()>
    where
        F: FnOnce(&str) -> Result<()>,
    {
        let valid = validate_saturation_level(level)?;
        let marker_path = Self::baseline_path(state_dir, SATURATION_ACTIVE_NAME);
        if valid > SATURATION_ACTIVE_THRESHOLD {
            let arg = format_saturation_arg(valid);
            exec(&arg)?;
            ensure_secure_dir(state_dir)?;
            write_atomic_secure(&marker_path, &format!("{}\n", arg), 0o600)?;
            log::info!("Set display saturation boost to {}x", arg);
        } else {
            exec("1.0")?;
            if marker_path.exists() {
                let _ = fs::remove_file(&marker_path);
            }
            log::info!("Restored stock display saturation (1.0)");
        }
        Ok(())
    }

    pub fn restore_default_saturation() -> Result<()> {
        Self::restore_default_saturation_in(Path::new(DEFAULT_AGATE_DIR))
    }

    pub fn restore_default_saturation_in(state_dir: &Path) -> Result<()> {
        Self::restore_default_saturation_in_with(state_dir, Self::run_surface_flinger_saturation)
    }

    fn restore_default_saturation_in_with<F>(state_dir: &Path, exec: F) -> Result<()>
    where
        F: FnOnce(&str) -> Result<()>,
    {
        let marker_path = Self::baseline_path(state_dir, SATURATION_ACTIVE_NAME);
        exec("1.0")?;
        if marker_path.exists() {
            let _ = fs::remove_file(&marker_path);
        }
        log::info!("Restored stock display saturation (1.0)");
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::sync::atomic::{AtomicU64, Ordering};

    static SAT_TEST_SEQ: AtomicU64 = AtomicU64::new(0);

    fn temp_sat_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "gamespace_sat_test_{}_{}_{}",
            tag,
            std::process::id(),
            SAT_TEST_SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn test_saturation_validation_and_formatting() {
        assert!(validate_saturation_level(1.0).is_ok());
        assert!(validate_saturation_level(1.45).is_ok());
        assert!(validate_saturation_level(2.0).is_ok());

        for bad in [0.0, 0.99, -1.0, 2.01, 5.0, f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
            assert!(
                validate_saturation_level(bad).is_err(),
                "expected {} to be rejected",
                bad
            );
        }

        assert_eq!(format_saturation_arg(1.0), "1.0");
        assert_eq!(format_saturation_arg(1.001), "1.0");
        assert_eq!(format_saturation_arg(1.05), "1.05");
        assert_eq!(format_saturation_arg(1.4), "1.40");
        assert_eq!(format_saturation_arg(1.45), "1.45");
        assert_eq!(format_saturation_arg(2.0), "2.00");
        assert_eq!(format_saturation_arg(9.0), "2.00");
        assert_eq!(format_saturation_arg(f32::NAN), "1.0");
    }

    #[test]
    fn test_saturation_marker_lifecycle_and_error_safety() {
        let dir = temp_sat_dir("marker");
        let calls: RefCell<Vec<String>> = RefCell::new(Vec::new());

        assert!(!DisplayController::has_saturation_baseline(&dir));

        // Invalid input never invokes exec or creates marker
        let err = DisplayController::apply_saturation_in_with(2.5, &dir, |arg| {
            calls.borrow_mut().push(arg.to_string());
            Ok(())
        });
        assert!(err.is_err());
        assert!(calls.borrow().is_empty());
        assert!(!DisplayController::has_saturation_baseline(&dir));

        // Exec failure does not write marker
        let fail = DisplayController::apply_saturation_in_with(1.45, &dir, |arg| {
            calls.borrow_mut().push(arg.to_string());
            Err(GameSpaceError::ExecutionFailed("sf failed".into()))
        });
        assert!(fail.is_err());
        assert!(!DisplayController::has_saturation_baseline(&dir));

        // Valid boost > 1.001 writes marker and formats to 2 decimals
        DisplayController::apply_saturation_in_with(1.45, &dir, |arg| {
            calls.borrow_mut().push(arg.to_string());
            Ok(())
        })
        .unwrap();
        assert!(DisplayController::has_saturation_baseline(&dir));
        assert_eq!(
            fs::read_to_string(dir.join(SATURATION_ACTIVE_NAME))
                .unwrap()
                .trim(),
            "1.45"
        );
        assert_eq!(calls.borrow().last().map(String::as_str), Some("1.45"));

        // Setting <= 1.001 calls 1.0 and deletes marker
        DisplayController::apply_saturation_in_with(1.0, &dir, |arg| {
            calls.borrow_mut().push(arg.to_string());
            Ok(())
        })
        .unwrap();
        assert!(!DisplayController::has_saturation_baseline(&dir));
        assert_eq!(calls.borrow().last().map(String::as_str), Some("1.0"));

        // Re-boost then restore_default_saturation_in_with clears marker
        DisplayController::apply_saturation_in_with(1.75, &dir, |_| Ok(())).unwrap();
        assert!(DisplayController::has_saturation_baseline(&dir));

        // Failed restore keeps marker intact for retry
        let restore_fail = DisplayController::restore_default_saturation_in_with(&dir, |_| {
            Err(GameSpaceError::ExecutionFailed("sf busy".into()))
        });
        assert!(restore_fail.is_err());
        assert!(DisplayController::has_saturation_baseline(&dir));

        // Successful restore invokes 1.0 and removes marker
        DisplayController::restore_default_saturation_in_with(&dir, |arg| {
            calls.borrow_mut().push(arg.to_string());
            Ok(())
        })
        .unwrap();
        assert!(!DisplayController::has_saturation_baseline(&dir));
        assert_eq!(calls.borrow().last().map(String::as_str), Some("1.0"));

        let _ = fs::remove_dir_all(dir);
    }
}
