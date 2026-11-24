//! Game Detection and Lifecycle Monitor
//!
//! Tracks foreground applications, applies 2.5-second anti-jitter grace
//! periods during app switching, and triggers performance profiles.

use crate::config::AppConfig;
use crate::error::Result;
use crate::guard::WatchdogDaemon;
use crate::kernel::KernelManager;
use std::time::{Duration, Instant};

pub struct GameDetector {
    kernel: KernelManager,
    config: AppConfig,
    active_game: Option<String>,
    pending_exit: Option<Instant>,
    grace_period: Duration,
}

impl GameDetector {
    pub fn new() -> Self {
        Self {
            kernel: KernelManager::new(),
            config: AppConfig::load_or_default(),
            active_game: None,
            pending_exit: None,
            grace_period: Duration::from_millis(2500),
        }
    }

    pub fn set_grace_period(&mut self, millis: u64) {
        self.grace_period = Duration::from_millis(millis);
    }

    /// Called by Accessibility Service or JNI hook when top package changes
    pub fn on_foreground_package_changed(&mut self, pkg: &str) -> Result<()> {
        let is_registered_game = self.config.games.contains_key(pkg);

        if is_registered_game {
            // Cancel any pending exit grace timer
            self.pending_exit = None;

            if self.active_game.as_deref() != Some(pkg) {
                log::info!("Game detected: {}", pkg);
                self.active_game = Some(pkg.to_string());

                // Update heartbeat
                let _ = WatchdogDaemon::ping_heartbeat();

                // Apply profile
                if let Some(profile) = self.config.games.get(pkg) {
                    match profile.get_perf_level() {
                        crate::kernel::PerformanceLevel::Extreme => {
                            self.kernel.apply_extreme_mode()?;
                        }
                        crate::kernel::PerformanceLevel::Balanced => {
                            self.kernel.apply_balanced_mode()?;
                        }
                        crate::kernel::PerformanceLevel::Powersave => {
                            self.kernel.restore_default_mode()?;
                        }
                    }
                }
            }
        } else {
            // Non-game package in foreground
            if self.active_game.is_some() {
                if self.pending_exit.is_none() {
                    log::info!("Foreground left game; starting grace period timer...");
                    self.pending_exit = Some(Instant::now());
                }
            }
        }

        Ok(())
    }

    /// Tick function called periodically (e.g. every 500ms) to evaluate grace period
    pub fn tick(&mut self) -> Result<()> {
        if let Some(exit_time) = self.pending_exit {
            if exit_time.elapsed() >= self.grace_period {
                log::info!("Grace period expired. Reverting kernel back to default mode.");
                self.active_game = None;
                self.pending_exit = None;
                self.kernel.restore_default_mode()?;
            }
        } else if self.active_game.is_some() {
            // Keep heartbeat alive while game is actively running
            let _ = WatchdogDaemon::ping_heartbeat();
        }

        Ok(())
    }

    pub fn is_game_active(&self) -> bool {
        self.active_game.is_some()
    }

    pub fn current_game(&self) -> Option<&str> {
        self.active_game.as_deref()
    }
}
