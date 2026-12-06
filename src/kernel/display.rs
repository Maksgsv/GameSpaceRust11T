use std::fs;
use std::path::Path;
use std::process::Command;

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::write_atomic_secure;
use crate::kernel::snapshot::{KernelSnapshot, DEFAULT_AGATE_DIR};

pub const EXTREME_RR_BASELINE_NAME: &str = "display_extreme_rr.baseline";
pub const PEAK_RR_BASELINE_NAME: &str = "display_peak_rr.baseline";
pub const USER_RR_BASELINE_NAME: &str = "display_user_rr.baseline";
pub const UNSET_SENTINEL: &str = "__UNSET__";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BaselineRestoreAction {
    RestoreValue(String),
    DeleteKey,
    NoOp,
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
    if let Some(allowed_vals) = allowed {
        return if allowed_vals.contains(&raw) {
            BaselineRestoreAction::RestoreValue(raw.to_string())
        } else {
            BaselineRestoreAction::NoOp
        };
    }
    let valid = if require_int {
        raw.parse::<u32>().map(|v| v > 0).unwrap_or(false)
    } else {
        raw.parse::<f32>()
            .map(|v| v.is_finite() && v > 0.0)
            .unwrap_or(false)
    };
    if valid {
        BaselineRestoreAction::RestoreValue(raw.to_string())
    } else {
        BaselineRestoreAction::NoOp
    }
}

pub struct DisplayController;

impl DisplayController {
    fn baseline_path(name: &str) -> std::path::PathBuf {
        Path::new(DEFAULT_AGATE_DIR).join(name)
    }

    fn read_system_setting(key: &str) -> std::result::Result<Option<String>, ()> {
        let out = Command::new("/system/bin/settings")
            .args(["get", "system", key])
            .output()
            .map_err(|_| ())?;
        if !out.status.success() {
            return Err(());
        }
        let val = String::from_utf8_lossy(&out.stdout).trim().to_string();
        if val.is_empty() || val == "null" {
            Ok(None)
        } else {
            Ok(Some(val))
        }
    }

    fn capture_baseline_once(
        file_name: &str,
        setting_key: &str,
        allowed: Option<&[&str]>,
        require_int: bool,
    ) {
        let path = Self::baseline_path(file_name);
        if path.exists() {
            return;
        }
        match Self::read_system_setting(setting_key) {
            Ok(Some(val)) => {
                let valid = if let Some(a) = allowed {
                    a.contains(&val.as_str())
                } else if require_int {
                    val.parse::<u32>().map(|v| v > 0).unwrap_or(false)
                } else {
                    val.parse::<f32>()
                        .map(|v| v.is_finite() && v > 0.0)
                        .unwrap_or(false)
                };
                if valid {
                    let _ = KernelSnapshot::ensure_secure_dir(Path::new(DEFAULT_AGATE_DIR));
                    let _ = write_atomic_secure(&path, &val, 0o600);
                }
            }
            Ok(None) => {
                let _ = KernelSnapshot::ensure_secure_dir(Path::new(DEFAULT_AGATE_DIR));
                let _ = write_atomic_secure(&path, UNSET_SENTINEL, 0o600);
            }
            Err(()) => {}
        }
    }

    fn run_settings(args: &[&str]) -> Result<()> {
        let status = Command::new("/system/bin/settings")
            .args(args)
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
        if !matches!(hz, 60 | 90 | 120) {
            return Err(GameSpaceError::InvalidConfiguration(format!(
                "Unsupported refresh rate {} Hz (supported: 60, 90, 120)",
                hz
            )));
        }
        Self::capture_baseline_once(
            EXTREME_RR_BASELINE_NAME,
            "extreme_refresh_rate",
            Some(&["0", "1"]),
            false,
        );
        Self::capture_baseline_once(PEAK_RR_BASELINE_NAME, "peak_refresh_rate", None, false);
        Self::capture_baseline_once(USER_RR_BASELINE_NAME, "user_refresh_rate", None, true);

        let rate_str = format!("{}.0", hz);
        Self::run_settings(&["put", "system", "min_refresh_rate", &rate_str])?;
        Self::run_settings(&["put", "system", "peak_refresh_rate", &rate_str])?;

        let _ = Self::run_settings(&["put", "system", "user_refresh_rate", &hz.to_string()]);

        let extreme_path = Self::baseline_path(EXTREME_RR_BASELINE_NAME);
        if let Ok(saved) = fs::read_to_string(&extreme_path) {
            let trimmed = saved.trim();
            if trimmed == "0" || trimmed == "1" {
                let extreme_flag = if hz >= 120 { "1" } else { "0" };
                let _ = Self::run_settings(&["put", "system", "extreme_refresh_rate", extreme_flag]);
            }
        }

        log::info!("Set display min/peak refresh rate to {} Hz", hz);
        Ok(())
    }

    fn restore_setting_from_baseline(
        file_name: &str,
        setting_key: &str,
        allowed: Option<&[&str]>,
        require_int: bool,
    ) -> Result<()> {
        let path = Self::baseline_path(file_name);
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
        let results = [
            Self::run_settings(&["delete", "system", "min_refresh_rate"]),
            Self::restore_setting_from_baseline(
                PEAK_RR_BASELINE_NAME,
                "peak_refresh_rate",
                None,
                false,
            ),
            Self::restore_setting_from_baseline(
                USER_RR_BASELINE_NAME,
                "user_refresh_rate",
                None,
                true,
            ),
            Self::restore_setting_from_baseline(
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
