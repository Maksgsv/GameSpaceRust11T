use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::{ensure_secure_dir, write_atomic_secure};
use crate::kernel::snapshot::DEFAULT_AGATE_DIR;

pub const MIN_RR_BASELINE_NAME: &str = "display_min_rr.baseline";
pub const EXTREME_RR_BASELINE_NAME: &str = "display_extreme_rr.baseline";
pub const PEAK_RR_BASELINE_NAME: &str = "display_peak_rr.baseline";
pub const USER_RR_BASELINE_NAME: &str = "display_user_rr.baseline";
pub const UNSET_SENTINEL: &str = "__UNSET__";

pub const ALL_BASELINE_NAMES: [&str; 4] = [
    MIN_RR_BASELINE_NAME,
    PEAK_RR_BASELINE_NAME,
    USER_RR_BASELINE_NAME,
    EXTREME_RR_BASELINE_NAME,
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
        if val.is_empty() || val == "null" {
            Ok(None)
        } else {
            Ok(Some(val))
        }
    }

    /// Captures a baseline value if not already stored.
    /// Returns `Ok(true)` if a new baseline file was created, `Ok(false)` if one already existed.
    fn capture_baseline_once(
        state_dir: &Path,
        file_name: &str,
        setting_key: &str,
        allowed: Option<&[&str]>,
        require_int: bool,
    ) -> Result<bool> {
        let path = Self::baseline_path(state_dir, file_name);
        if path.exists() {
            return Ok(false);
        }
        match Self::read_system_setting(setting_key)? {
            Some(val) => {
                if !is_valid_refresh_setting_value(&val, allowed, require_int) {
                    return Err(GameSpaceError::Parse(format!(
                        "Unexpected display setting {}='{}'; refusing to overwrite without valid baseline",
                        setting_key, val
                    )));
                }
                ensure_secure_dir(state_dir)?;
                write_atomic_secure(&path, &val, 0o600)?;
                Ok(true)
            }
            None => {
                ensure_secure_dir(state_dir)?;
                write_atomic_secure(&path, UNSET_SENTINEL, 0o600)?;
                Ok(true)
            }
        }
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

        // Capture mandatory baselines before writing any key; abort on read failure so
        // we never overwrite a refresh rate we cannot later restore.
        let min_created = Self::capture_baseline_once(
            state_dir,
            MIN_RR_BASELINE_NAME,
            "min_refresh_rate",
            None,
            false,
        )?;
        let peak_created = match Self::capture_baseline_once(
            state_dir,
            PEAK_RR_BASELINE_NAME,
            "peak_refresh_rate",
            None,
            false,
        ) {
            Ok(created) => created,
            Err(e) => {
                if min_created {
                    let _ = fs::remove_file(Self::baseline_path(state_dir, MIN_RR_BASELINE_NAME));
                }
                return Err(e);
            }
        };

        let rate_str = format!("{}.0", hz);
        if let Err(e) = Self::run_settings(&["put", "system", "min_refresh_rate", &rate_str]) {
            if min_created {
                let _ = fs::remove_file(Self::baseline_path(state_dir, MIN_RR_BASELINE_NAME));
            }
            if peak_created {
                let _ = fs::remove_file(Self::baseline_path(state_dir, PEAK_RR_BASELINE_NAME));
            }
            return Err(e);
        }

        if let Err(e) = Self::run_settings(&["put", "system", "peak_refresh_rate", &rate_str]) {
            let _ = Self::restore_setting_from_baseline(
                state_dir,
                MIN_RR_BASELINE_NAME,
                "min_refresh_rate",
                None,
                false,
            );
            if peak_created {
                let _ = fs::remove_file(Self::baseline_path(state_dir, PEAK_RR_BASELINE_NAME));
            }
            return Err(e);
        }

        match Self::capture_baseline_once(
            state_dir,
            USER_RR_BASELINE_NAME,
            "user_refresh_rate",
            None,
            true,
        ) {
            Ok(user_created) => {
                if Self::run_settings(&["put", "system", "user_refresh_rate", &hz.to_string()])
                    .is_err()
                    && user_created
                {
                    let _ = fs::remove_file(Self::baseline_path(state_dir, USER_RR_BASELINE_NAME));
                }
            }
            Err(e) => log::debug!("Skipping optional user_refresh_rate baseline: {}", e),
        }

        match Self::capture_baseline_once(
            state_dir,
            EXTREME_RR_BASELINE_NAME,
            "extreme_refresh_rate",
            Some(&["0", "1"]),
            false,
        ) {
            Ok(extreme_created) => {
                let extreme_path = Self::baseline_path(state_dir, EXTREME_RR_BASELINE_NAME);
                let mut wrote_extreme = false;
                if let Ok(saved) = fs::read_to_string(&extreme_path) {
                    let trimmed = saved.trim();
                    if trimmed == "0" || trimmed == "1" {
                        let extreme_flag = if hz >= 120 { "1" } else { "0" };
                        wrote_extreme = Self::run_settings(&[
                            "put",
                            "system",
                            "extreme_refresh_rate",
                            extreme_flag,
                        ])
                        .is_ok();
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

    fn restore_setting_from_baseline(
        state_dir: &Path,
        file_name: &str,
        setting_key: &str,
        allowed: Option<&[&str]>,
        require_int: bool,
    ) -> Result<()> {
        let path = Self::baseline_path(state_dir, file_name);
        let saved = fs::read_to_string(&path).ok();
        let action = parse_baseline_action(saved.as_deref(), allowed, require_int);
        match action {
            BaselineRestoreAction::RestoreValue(val) => {
                Self::run_settings(&["put", "system", setting_key, &val])?;
                let _ = fs::remove_file(&path);
            }
            BaselineRestoreAction::DeleteKey => {
                Self::run_settings(&["delete", "system", setting_key])?;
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
        let results = [
            Self::restore_setting_from_baseline(
                state_dir,
                MIN_RR_BASELINE_NAME,
                "min_refresh_rate",
                None,
                false,
            ),
            Self::restore_setting_from_baseline(
                state_dir,
                PEAK_RR_BASELINE_NAME,
                "peak_refresh_rate",
                None,
                false,
            ),
            Self::restore_setting_from_baseline(
                state_dir,
                USER_RR_BASELINE_NAME,
                "user_refresh_rate",
                None,
                true,
            ),
            Self::restore_setting_from_baseline(
                state_dir,
                EXTREME_RR_BASELINE_NAME,
                "extreme_refresh_rate",
                Some(&["0", "1"]),
                false,
            ),
        ];

        let mut first_err = None;
        for res in results {
            if let Err(e) = res {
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
}
