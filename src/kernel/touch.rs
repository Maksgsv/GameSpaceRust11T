use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::{node_exists, set_mode_and_owner};

pub const XIAOMI_TOUCH_DEV: &str = "/dev/xiaomi-touch";
pub const DEFAULT_TOUCH_SNAPSHOT_PATH: &str = "/data/adb/agate/touch_snapshot.json";

// drivers/input/touchscreen/xiaomi/xiaomi_touch.h & xiaomi_touch_ctl.c ioctl contract
const TOUCH_MAGIC: u32 = b'T' as u32;
const IOCTL_BUF_INTS: usize = 256;
const IOCTL_BUF_BYTES: u32 = (IOCTL_BUF_INTS * std::mem::size_of::<i32>()) as u32;

const fn iowr_touch(nr: u32) -> u32 {
    (3u32 << 30) | (IOCTL_BUF_BYTES << 16) | (TOUCH_MAGIC << 8) | nr
}

pub const IOCTL_SET_CUR_VALUE: u32 = iowr_touch(0);
pub const IOCTL_GET_CUR_VALUE: u32 = iowr_touch(1);
pub const IOCTL_RESET_MODE: u32 = iowr_touch(6);

// drivers/input/touchscreen/xiaomi/xiaomi_touch.h Touch_Mode enum values verified on agate (ST FTS V521)
pub const MODE_GAME_MODE: i32 = 0;
pub const MODE_ACTIVE_MODE: i32 = 1;
pub const MODE_UP_THRESHOLD: i32 = 2; // Tap sensitivity (1..5)
pub const MODE_TOLERANCE: i32 = 3; // Follow/response (1..5)
pub const MODE_AIM_SENSITIVITY: i32 = 4; // Aim sensitivity (1..5)
pub const MODE_TAP_STABILITY: i32 = 5; // Tap stability (1..5)
pub const MODE_EDGE_FILTER: i32 = 7; // Grip / edge rejection (0..3, stock=2)
pub const MODE_REPORT_RATE: i32 = 9; // Optional report rate mode (device-dependent)

const SNAPSHOT_MODES: [i32; 6] = [
    MODE_GAME_MODE,
    MODE_UP_THRESHOLD,
    MODE_TOLERANCE,
    MODE_AIM_SENSITIVITY,
    MODE_TAP_STABILITY,
    MODE_EDGE_FILTER,
];

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TouchPreset {
    pub name: String,
    pub game_mode: bool,
    pub tap_sensitivity: i32,
    pub follow_response: i32,
    pub aim_sensitivity: i32,
    pub tap_stability: i32,
    pub edge_filter: i32,
    pub report_rate_boost: bool,
}

impl Default for TouchPreset {
    fn default() -> Self {
        Self::balanced()
    }
}

impl TouchPreset {
    /// Clamped Extreme preset within ST FTS V521 kernel valid bounds (`1..=5`, edge `0..=3`).
    pub fn extreme() -> Self {
        Self {
            name: "Extreme".to_string(),
            game_mode: true,
            tap_sensitivity: 5,
            follow_response: 5,
            aim_sensitivity: 5,
            tap_stability: 1,
            edge_filter: 0,
            report_rate_boost: true,
        }
    }

    pub fn balanced() -> Self {
        Self {
            name: "Balanced".to_string(),
            game_mode: true,
            tap_sensitivity: 4,
            follow_response: 4,
            aim_sensitivity: 4,
            tap_stability: 2,
            edge_filter: 1,
            report_rate_boost: false,
        }
    }

    pub fn clamped(&self) -> Self {
        Self {
            name: self.name.clone(),
            game_mode: self.game_mode,
            tap_sensitivity: self.tap_sensitivity.clamp(1, 5),
            follow_response: self.follow_response.clamp(1, 5),
            aim_sensitivity: self.aim_sensitivity.clamp(1, 5),
            tap_stability: self.tap_stability.clamp(1, 5),
            edge_filter: self.edge_filter.clamp(0, 3),
            report_rate_boost: self.report_rate_boost,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct TouchSnapshot {
    pub modes: BTreeMap<i32, i32>,
}

pub struct TouchController {
    device_path: String,
    snapshot_path: PathBuf,
}

impl Default for TouchController {
    fn default() -> Self {
        Self::new()
    }
}

impl TouchController {
    pub fn new() -> Self {
        Self {
            device_path: XIAOMI_TOUCH_DEV.to_string(),
            snapshot_path: Path::new(DEFAULT_TOUCH_SNAPSHOT_PATH).to_path_buf(),
        }
    }

    pub fn is_supported(&self) -> bool {
        node_exists(&self.device_path)
    }

    /// Reads the current kernel value for a single `Touch_Mode` via `IOCTL_GET_CUR_VALUE`.
    pub fn get_mode(&self, mode: i32) -> Result<i32> {
        let fd = self.open_device()?;
        let res = Self::ioctl_get(&self.device_path, fd.raw(), mode);
        drop(fd);
        res
    }

    /// Sets a single `Touch_Mode` via `IOCTL_SET_CUR_VALUE` (direct `/dev/xiaomi-touch` ioctl).
    pub fn set_mode(&self, mode: i32, value: i32) -> Result<()> {
        let fd = self.open_device()?;
        Self::ioctl_set(&self.device_path, fd.raw(), mode, value)?;
        log::debug!("Touch ioctl SET mode={} value={}", mode, value);
        Ok(())
    }

    /// Snapshots stock touch modes before modification (once per active session).
    pub fn ensure_snapshot(&self) -> Result<()> {
        if !self.is_supported() || self.snapshot_path.exists() {
            return Ok(());
        }
        let fd = self.open_device()?;
        let mut snap = TouchSnapshot::default();
        for mode in SNAPSHOT_MODES {
            if let Ok(val) = Self::ioctl_get(&self.device_path, fd.raw(), mode) {
                snap.modes.insert(mode, val);
            }
        }
        if !snap.modes.is_empty() {
            if let Some(parent) = self.snapshot_path.parent() {
                let _ = fs::create_dir_all(parent);
                let _ = set_mode_and_owner(&parent.to_string_lossy(), Some(0o700), None, None);
            }
            let json = serde_json::to_string_pretty(&snap)?;
            fs::write(&self.snapshot_path, json)
                .map_err(|e| GameSpaceError::KernelIo(self.snapshot_path.to_string_lossy().into_owned(), e))?;
            let _ = set_mode_and_owner(&self.snapshot_path.to_string_lossy(), Some(0o600), None, None);
        }
        Ok(())
    }

    /// Applies a gaming touch preset atomically over a single `/dev/xiaomi-touch` file descriptor.
    pub fn apply_preset(&self, preset: TouchPreset) -> Result<()> {
        if !self.is_supported() {
            return Err(GameSpaceError::NodeNotFound(self.device_path.clone()));
        }
        let _ = self.ensure_snapshot();

        let p = preset.clamped();
        let fd = self.open_device()?;
        let raw_fd = fd.raw();

        Self::ioctl_set(&self.device_path, raw_fd, MODE_GAME_MODE, if p.game_mode { 1 } else { 0 })?;
        Self::ioctl_set(&self.device_path, raw_fd, MODE_ACTIVE_MODE, if p.game_mode { 1 } else { 0 })?;
        Self::ioctl_set(&self.device_path, raw_fd, MODE_UP_THRESHOLD, p.tap_sensitivity)?;
        Self::ioctl_set(&self.device_path, raw_fd, MODE_TOLERANCE, p.follow_response)?;
        Self::ioctl_set(&self.device_path, raw_fd, MODE_AIM_SENSITIVITY, p.aim_sensitivity)?;
        Self::ioctl_set(&self.device_path, raw_fd, MODE_TAP_STABILITY, p.tap_stability)?;
        Self::ioctl_set(&self.device_path, raw_fd, MODE_EDGE_FILTER, p.edge_filter)?;

        if p.report_rate_boost {
            if let Err(e) = Self::ioctl_set(&self.device_path, raw_fd, MODE_REPORT_RATE, 1) {
                log::debug!("Optional touch report rate ioctl skipped: {}", e);
            }
        }

        log::info!(
            "Applied TouchPreset '{}' via /dev/xiaomi-touch ioctl (game={}, tap={}, follow={}, aim={}, stab={}, edge={})",
            p.name,
            p.game_mode,
            p.tap_sensitivity,
            p.follow_response,
            p.aim_sensitivity,
            p.tap_stability,
            p.edge_filter
        );
        Ok(())
    }

    /// Restores stock touch controller configuration from snapshot (plus disabling game mode & resetting edge filter).
    pub fn restore_stock(&self) -> Result<()> {
        if !self.is_supported() {
            return Ok(());
        }

        let fd = self.open_device()?;
        let raw_fd = fd.raw();

        let mut first_err = None;
        if let Ok(json) = fs::read_to_string(&self.snapshot_path) {
            if let Ok(snap) = serde_json::from_str::<TouchSnapshot>(&json) {
                for (mode, val) in snap.modes {
                    if let Err(e) = Self::ioctl_set(&self.device_path, raw_fd, mode, val) {
                        if first_err.is_none() {
                            first_err = Some(e);
                        }
                    }
                }
            }
        }

        // Ensure game/active/edge defaults are restored even without snapshot file
        for (mode, val) in [
            (MODE_ACTIVE_MODE, 0),
            (MODE_GAME_MODE, 0),
            (MODE_EDGE_FILTER, 2),
            (MODE_REPORT_RATE, 0),
        ] {
            if let Err(e) = Self::ioctl_set(&self.device_path, raw_fd, mode, val) {
                if mode != MODE_REPORT_RATE && first_err.is_none() {
                    first_err = Some(e);
                }
            }
        }

        if let Err(e) = Self::ioctl_reset(&self.device_path, raw_fd, MODE_GAME_MODE) {
            log::debug!("Touch reset ioctl returned: {}", e);
        }

        let _ = fs::remove_file(&self.snapshot_path);

        match first_err {
            Some(e) => Err(e),
            None => {
                log::info!("Restored stock Xiaomi touch parameters via /dev/xiaomi-touch ioctl");
                Ok(())
            }
        }
    }

    fn open_device(&self) -> Result<OwnedFdGuard> {
        #[cfg(unix)]
        {
            let c_path = std::ffi::CString::new(self.device_path.as_str())
                .map_err(|_| GameSpaceError::InvalidConfiguration("Invalid touch path".into()))?;
            let fd = unsafe { libc::open(c_path.as_ptr(), libc::O_RDWR) };
            if fd < 0 {
                let err = std::io::Error::last_os_error();
                return match err.kind() {
                    std::io::ErrorKind::NotFound => {
                        Err(GameSpaceError::NodeNotFound(self.device_path.clone()))
                    }
                    std::io::ErrorKind::PermissionDenied => {
                        Err(GameSpaceError::PermissionDenied(self.device_path.clone()))
                    }
                    _ => Err(GameSpaceError::KernelIo(self.device_path.clone(), err)),
                };
            }
            Ok(OwnedFdGuard(fd))
        }
        #[cfg(not(unix))]
        {
            Err(GameSpaceError::NodeNotFound(self.device_path.clone()))
        }
    }

    #[cfg(unix)]
    fn ioctl_set(path: &str, fd: i32, mode: i32, value: i32) -> Result<()> {
        let mut buf = [0i32; IOCTL_BUF_INTS];
        buf[0] = 0; // touch_id
        buf[1] = mode;
        buf[2] = value;
        let rc = unsafe { libc::ioctl(fd, IOCTL_SET_CUR_VALUE as libc::Ioctl, buf.as_mut_ptr()) };
        if rc < 0 {
            let errno = std::io::Error::last_os_error().raw_os_error().unwrap_or(-1);
            return Err(GameSpaceError::IoctlFailed(path.to_string(), errno));
        }
        Ok(())
    }

    #[cfg(not(unix))]
    fn ioctl_set(path: &str, _fd: i32, _mode: i32, _value: i32) -> Result<()> {
        Err(GameSpaceError::NodeNotFound(path.to_string()))
    }

    #[cfg(unix)]
    fn ioctl_get(path: &str, fd: i32, mode: i32) -> Result<i32> {
        let mut buf = [0i32; IOCTL_BUF_INTS];
        buf[0] = 0; // touch_id
        buf[1] = mode;
        let rc = unsafe { libc::ioctl(fd, IOCTL_GET_CUR_VALUE as libc::Ioctl, buf.as_mut_ptr()) };
        if rc < 0 {
            let errno = std::io::Error::last_os_error().raw_os_error().unwrap_or(-1);
            return Err(GameSpaceError::IoctlFailed(path.to_string(), errno));
        }
        Ok(buf[0])
    }

    #[cfg(not(unix))]
    fn ioctl_get(path: &str, _fd: i32, _mode: i32) -> Result<i32> {
        Err(GameSpaceError::NodeNotFound(path.to_string()))
    }

    #[cfg(unix)]
    fn ioctl_reset(path: &str, fd: i32, mode: i32) -> Result<()> {
        let mut buf = [0i32; IOCTL_BUF_INTS];
        buf[0] = 0;
        buf[1] = mode;
        let rc = unsafe { libc::ioctl(fd, IOCTL_RESET_MODE as libc::Ioctl, buf.as_mut_ptr()) };
        if rc < 0 {
            let errno = std::io::Error::last_os_error().raw_os_error().unwrap_or(-1);
            return Err(GameSpaceError::IoctlFailed(path.to_string(), errno));
        }
        Ok(())
    }

    #[cfg(not(unix))]
    fn ioctl_reset(path: &str, _fd: i32, _mode: i32) -> Result<()> {
        Err(GameSpaceError::NodeNotFound(path.to_string()))
    }
}

struct OwnedFdGuard(i32);

impl OwnedFdGuard {
    fn raw(&self) -> i32 {
        self.0
    }
}

impl Drop for OwnedFdGuard {
    fn drop(&mut self) {
        #[cfg(unix)]
        unsafe {
            libc::close(self.0);
        }
    }
}
