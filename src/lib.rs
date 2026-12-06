pub mod error;
pub mod guard;
pub mod jni;
pub mod kernel;

pub use error::{GameSpaceError, Result};
pub use guard::daemon::{GuardConfig, WatchdogDaemon};
pub use kernel::touch::{TouchController, TouchPreset};
pub use kernel::{KernelManager, PerformanceLevel, TuningOptions};
