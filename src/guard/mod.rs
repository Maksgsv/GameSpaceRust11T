pub mod daemon;

pub use daemon::{
    WatchdogDaemon, HEARTBEAT_FILE, HEARTBEAT_TIMEOUT_SECS, STOP_GUARD_FILE,
};
