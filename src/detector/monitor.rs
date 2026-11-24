use std::time::{Duration, Instant};

use crate::config::settings::AppConfig;
use crate::error::Result;
use crate::kernel::KernelManager;

/// System packages ignored during active game transitions (keyboard, volume, permission prompts, self).
const TRANSIENT_SYSTEM_PACKAGES: [&str; 6] = [
    "com.android.systemui",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.google.android.inputmethod.latin",
    "com.miui.securitycenter",
    "com.agate.gamebooster",
];

pub struct GameDetector {
    pub active_game: Option<String>,
    pub pending_exit: Option<Instant>,
    pub config: AppConfig,
    pub kernel: KernelManager,
}

impl GameDetector {
    pub fn new(config: AppConfig, kernel: KernelManager) -> Self {
        Self {
            active_game: None,
            pending_exit: None,
            config,
            kernel,
        }
    }

    pub fn is_transient_package(package_name: &str) -> bool {
        TRANSIENT_SYSTEM_PACKAGES.contains(&package_name)
    }

    /// Processes a foreground window transition from Android Accessibility / UsageStats.
    pub fn on_window_state_changed(&mut self, package_name: &str) -> Result<()> {
        if package_name.is_empty() || Self::is_transient_package(package_name) {
            // Opening our dashboard or keyboard mid-game must not cancel active game tuning.
            if self.active_game.is_some() {
                self.pending_exit = None;
            }
            return Ok(());
        }

        if let Some(profile) = self.config.profiles.get(package_name).cloned() {
            if profile.is_added_to_library {
                self.pending_exit = None;
                if self.active_game.as_deref() != Some(package_name) {
                    log::info!(
                        "Foreground game detected: {} ({:?})",
                        package_name,
                        profile.performance_level
                    );
                    let opts = profile.to_tuning_options();
                    self.kernel.apply_profile(&opts)?;
                    // Mutate active_game only after kernel profile succeeds.
                    self.active_game = Some(package_name.to_string());
                }
                return Ok(());
            }
        }

        if self.active_game.is_some() && self.pending_exit.is_none() {
            log::debug!(
                "Left game window to {}; scheduling {}s exit grace period",
                package_name,
                self.config.graceful_exit_delay_secs
            );
            self.pending_exit = Some(Instant::now());
        }

        Ok(())
    }

    /// Evaluates grace period expiration and restores stock defaults once expired.
    pub fn tick(&mut self) -> Result<()> {
        if let Some(exit_time) = self.pending_exit {
            if exit_time.elapsed() >= Duration::from_secs(self.config.graceful_exit_delay_secs) {
                log::info!("Graceful exit timer expired; restoring stock defaults");
                let res = self.kernel.restore_default_mode();
                self.active_game = None;
                self.pending_exit = None;
                res?;
            }
        }
        Ok(())
    }
}
