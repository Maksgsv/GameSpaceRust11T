use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use crate::error::{GameSpaceError, Result};
use crate::kernel::io::{node_exists, set_mode_and_owner, write_atomic_secure};

pub const TOUCH_DEV_PATH: &str = "/dev/xiaomi-touch";
pub const DEFAULT_TOUCH_SNAPSHOT_PATH: &str = "/data/adb/agate/touch_snapshot.json";

const TOUCH_MAGIC: u32 = b'T' as u32;
const IOCTL_BUF_INTS: usize = 256;
const IOCTL_BUF_BYTES: u32 = (IOCTL_BUF_INTS * std::mem::size_of::<i32>()) as u32;

const fn iowr_touch(nr: u32) -> u32 {
    (3u32 << 30) | (IOCTL_BUF_BYTES << 16) | (TOUCH_MAGIC << 8) | nr
}

pub const IOCTL_SET_CUR_VALUE: u32 = iowr_touch(0);
pub const IOCTL_GET_CUR_VALUE: u32 = iowr_touch(1);
pub const IOCTL_RESET_MODE: u32 = iowr_touch(6);

pub const MODE_GAME_MODE: i32 = 0;
pub const MODE_ACTIVE_MODE: i32 = 1;
pub const MODE_UP_THRESHOLD: i32 = 2;
pub const MODE_TOLERANCE: i32 = 3;
pub const MODE_AIM_SENSITIVITY: i32 = 4;
pub const MODE_TAP_STABILITY: i32 = 5;
pub const MODE_EDGE_FILTER: i32 = 7;
pub const MODE_PANEL_ORIENTATION: i32 = 8;

const SNAPSHOT_MODES: [i32; 7] = [
    MODE_GAME_MODE,
    MODE_UP_THRESHOLD,
    MODE_TOLERANCE,
    MODE_AIM_SENSITIVITY,
    MODE_TAP_STABILITY,
    MODE_EDGE_FILTER,
    MODE_PANEL_ORIENTATION,
];

fn default_preset_name() -> String {
    "Default".to_string()
}

fn default_true() -> bool {
    true
}

fn default_touch_level() -> i32 {
    3
}

fn default_panel_orientation() -> i32 {
    1
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TouchPreset {
    #[serde(default = "default_preset_name")]
    pub name: String,
    #[serde(default = "default_true")]
    pub game_mode: bool,
    #[serde(default = "default_touch_level")]
    pub tap_sensitivity: i32,
    #[serde(default = "default_touch_level")]
    pub follow_response: i32,
    #[serde(default = "default_touch_level")]
    pub aim_sensitivity: i32,
    #[serde(default = "default_touch_level")]
    pub tap_stability: i32,
    #[serde(default)]
    pub edge_filter: i32,
    #[serde(default = "default_panel_orientation")]
    pub panel_orientation: i32,
}

impl Default for TouchPreset {

    fn default() -> Self {
        Self {
            name: "Default".to_string(),
            game_mode: true,
            tap_sensitivity: 3,
            follow_response: 3,
            aim_sensitivity: 3,
            tap_stability: 3,
            edge_filter: 0,
            panel_orientation: 1,
        }
    }
}

impl TouchPreset {
    pub fn with_orientation(mut self, orientation: i32) -> Self {
        self.panel_orientation = orientation.clamp(0, 3);
        self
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
            panel_orientation: self.panel_orientation.clamp(0, 3),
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
            device_path: TOUCH_DEV_PATH.to_string(),
            snapshot_path: Path::new(DEFAULT_TOUCH_SNAPSHOT_PATH).to_path_buf(),
        }
    }

    pub fn with_state_dir(state_dir: &Path) -> Self {
        Self {
            device_path: TOUCH_DEV_PATH.to_string(),
            snapshot_path: state_dir.join("touch_snapshot.json"),
        }
    }

    pub fn snapshot_path(&self) -> &Path {
        &self.snapshot_path
    }

    pub fn is_supported(&self) -> bool {
        node_exists(&self.device_path)
    }

    pub fn is_game_mode_active(&self) -> bool {
        if !self.is_supported() {
            return false;
        }
        self.get_mode(MODE_GAME_MODE).unwrap_or(0) != 0
    }

    pub fn get_mode(&self, mode: i32) -> Result<i32> {
        let fd = self.open_device()?;
        let res = Self::ioctl_get(&self.device_path, fd.raw(), mode);
        drop(fd);
        res
    }

    pub fn set_mode(&self, mode: i32, value: i32) -> Result<()> {
        let fd = self.open_device()?;
        Self::ioctl_set(&self.device_path, fd.raw(), mode, value)?;
        log::debug!("Touch ioctl SET mode={} value={}", mode, value);
        Ok(())
    }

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
            write_atomic_secure(&self.snapshot_path, &json, 0o600)?;
        }
        Ok(())
    }

    pub fn set_panel_orientation(&self, orientation: i32) -> Result<()> {
        self.set_mode(MODE_PANEL_ORIENTATION, orientation.clamp(0, 3))
    }

    pub fn apply_preset(&self, preset: TouchPreset) -> Result<()> {
        if !self.is_supported() {
            return Err(GameSpaceError::NodeNotFound(self.device_path.clone()));
        }
        let _ = self.ensure_snapshot();

        let p = preset.clamped();
        let fd = self.open_device()?;
        let raw_fd = fd.raw();

        Self::ioctl_set(
            &self.device_path,
            raw_fd,
            MODE_PANEL_ORIENTATION,
            p.panel_orientation,
        )?;
        Self::ioctl_set(
            &self.device_path,
            raw_fd,
            MODE_GAME_MODE,
            if p.game_mode { 1 } else { 0 },
        )?;
        Self::ioctl_set(
            &self.device_path,
            raw_fd,
            MODE_UP_THRESHOLD,
            p.tap_sensitivity,
        )?;
        Self::ioctl_set(&self.device_path, raw_fd, MODE_TOLERANCE, p.follow_response)?;
        Self::ioctl_set(
            &self.device_path,
            raw_fd,
            MODE_AIM_SENSITIVITY,
            p.aim_sensitivity,
        )?;
        Self::ioctl_set(
            &self.device_path,
            raw_fd,
            MODE_TAP_STABILITY,
            p.tap_stability,
        )?;
        Self::ioctl_set(&self.device_path, raw_fd, MODE_EDGE_FILTER, p.edge_filter)?;

        log::info!(
            "Applied TouchPreset '{}' via panel touch ioctl (game={}, tap={}, follow={}, aim={}, stab={}, edge={}, orientation={})",
            p.name,
            p.game_mode,
            p.tap_sensitivity,
            p.follow_response,
            p.aim_sensitivity,
            p.tap_stability,
            p.edge_filter,
            p.panel_orientation
        );
        Ok(())
    }

    pub fn restore_stock(&self) -> Result<()> {
        if !self.is_supported() {
            return Ok(());
        }

        let fd = self.open_device()?;
        let raw_fd = fd.raw();

        let mut first_err = None;
        let mut restored_from_snapshot = false;

        if let Ok(json) = fs::read_to_string(&self.snapshot_path) {
            if let Ok(snap) = serde_json::from_str::<TouchSnapshot>(&json) {
                for (mode, val) in snap.modes {
                    if mode == MODE_ACTIVE_MODE {
                        continue;
                    }
                    if let Err(e) = Self::ioctl_set(&self.device_path, raw_fd, mode, val) {
                        if first_err.is_none() {
                            first_err = Some(e);
                        }
                    } else {
                        restored_from_snapshot = true;
                    }
                }
            }
        }

        if !restored_from_snapshot {
            if let Err(e) = Self::ioctl_reset(&self.device_path, raw_fd, MODE_GAME_MODE) {
                log::debug!("Touch reset ioctl fallback: {}", e);
                for (mode, val) in [(MODE_GAME_MODE, 0), (MODE_EDGE_FILTER, 2)] {
                    if let Err(err) = Self::ioctl_set(&self.device_path, raw_fd, mode, val) {
                        if first_err.is_none() {
                            first_err = Some(err);
                        }
                    }
                }
            }
            let _ = Self::ioctl_set(&self.device_path, raw_fd, MODE_PANEL_ORIENTATION, 0);
        } else {
            if let Err(e) = Self::ioctl_set(&self.device_path, raw_fd, MODE_GAME_MODE, 0) {
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
        }

        if first_err.is_none() {
            let _ = fs::remove_file(&self.snapshot_path);
        }

        match first_err {
            Some(e) => Err(e),
            None => {
                log::info!("Restored stock panel touch parameters via panel touch ioctl");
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
        buf[0] = 0;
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
        Self::ioctl_query(path, fd, IOCTL_GET_CUR_VALUE, mode)
    }

    #[cfg(not(unix))]
    fn ioctl_get(path: &str, _fd: i32, _mode: i32) -> Result<i32> {
        Err(GameSpaceError::NodeNotFound(path.to_string()))
    }

    #[cfg(unix)]
    fn ioctl_query(path: &str, fd: i32, request: u32, mode: i32) -> Result<i32> {
        let mut buf = [0i32; IOCTL_BUF_INTS];
        buf[0] = 0;
        buf[1] = mode;
        let rc = unsafe { libc::ioctl(fd, request as libc::Ioctl, buf.as_mut_ptr()) };
        if rc < 0 {
            let errno = std::io::Error::last_os_error().raw_os_error().unwrap_or(-1);
            return Err(GameSpaceError::IoctlFailed(path.to_string(), errno));
        }
        Ok(buf[0])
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
