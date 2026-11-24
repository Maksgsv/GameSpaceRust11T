//! GameSpace Agate: 100% Pure Rust Hardware Engine for Xiaomi 11T
//!
//! Provides ultra-low overhead, direct kernel sysfs tuning, PPM cluster
//! management, FPSGO gaming scheduler optimizations, dynamic thermal bypass,
//! and standalone root watchdog safety daemons.

pub mod config;
pub mod detector;
pub mod error;
pub mod guard;
pub mod jni;
pub mod kernel;

pub use config::{AppConfig, GameProfile};
pub use detector::GameDetector;
pub use error::{GameSpaceError, Result};
pub use guard::WatchdogDaemon;
pub use kernel::{KernelManager, PerformanceLevel};
