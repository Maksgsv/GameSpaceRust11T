use std::process::Command;

use crate::error::{GameSpaceError, Result};

pub struct DisplayController;

impl DisplayController {
    /// Forces minimum refresh rate (e.g. `120` or `60` Hz) via Android system settings.
    pub fn apply_refresh_rate(hz: u32) -> Result<()> {
        let rate_str = format!("{}.0", hz);
        let status = Command::new("/system/bin/settings")
            .args(["put", "system", "min_refresh_rate", &rate_str])
            .status()
            .map_err(|e| GameSpaceError::ExecutionFailed(format!("settings command: {}", e)))?;

        if !status.success() {
            return Err(GameSpaceError::ExecutionFailed(format!(
                "settings put min_refresh_rate exited with {}",
                status
            )));
        }

        let _ = Command::new("/system/bin/settings")
            .args(["put", "system", "user_refresh_rate", &hz.to_string()])
            .status();

        log::info!("Set display min_refresh_rate to {} Hz", hz);
        Ok(())
    }

    /// Restores adaptive stock refresh rate by removing `min_refresh_rate` override.
    pub fn restore_default_refresh_rate() -> Result<()> {
        let status = Command::new("/system/bin/settings")
            .args(["delete", "system", "min_refresh_rate"])
            .status()
            .map_err(|e| GameSpaceError::ExecutionFailed(format!("settings command: {}", e)))?;

        if !status.success() {
            return Err(GameSpaceError::ExecutionFailed(format!(
                "settings delete min_refresh_rate exited with {}",
                status
            )));
        }

        let _ = Command::new("/system/bin/settings")
            .args(["put", "system", "user_refresh_rate", "120"])
            .status();

        log::info!("Restored stock display adaptive refresh rate (deleted min_refresh_rate)");
        Ok(())
    }
}
