#[cfg(unix)]
use std::ffi::CString;
use std::fs;
use std::io::ErrorKind;
use std::path::Path;

use crate::error::{GameSpaceError, Result};

/// Checks whether a sysfs/procfs/dev node exists.
pub fn node_exists(path: &str) -> bool {
    Path::new(path).exists()
}

/// Reads and trims a kernel sysfs/procfs node cleanly.
pub fn read_node(path: &str) -> Result<String> {
    match fs::read_to_string(path) {
        Ok(content) => Ok(content),
        Err(e) if e.kind() == ErrorKind::NotFound => Err(GameSpaceError::NodeNotFound(path.to_string())),
        Err(e) if e.kind() == ErrorKind::PermissionDenied => {
            Err(GameSpaceError::PermissionDenied(path.to_string()))
        }
        Err(e) => Err(GameSpaceError::KernelIo(path.to_string(), e)),
    }
}

/// Writes a string to an existing kernel node, returning `Ok(false)` if the node does not exist.
pub fn write_if_exists(path: &str, value: &str) -> Result<bool> {
    if !node_exists(path) {
        return Ok(false);
    }
    write_node(path, value)?;
    Ok(true)
}

/// Writes a string to a mandatory kernel node.
pub fn write_node(path: &str, value: &str) -> Result<()> {
    match fs::write(path, value) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == ErrorKind::NotFound => Err(GameSpaceError::NodeNotFound(path.to_string())),
        Err(e) if e.kind() == ErrorKind::PermissionDenied => {
            Err(GameSpaceError::PermissionDenied(path.to_string()))
        }
        Err(e) => Err(GameSpaceError::KernelIo(path.to_string(), e)),
    }
}

/// Sets POSIX file permissions and optional uid/gid ownership without invoking external tools.
pub fn set_mode_and_owner(
    path: &str,
    mode: Option<u32>,
    uid: Option<u32>,
    gid: Option<u32>,
) -> Result<()> {
    #[cfg(unix)]
    {
        let c_path = CString::new(path)
            .map_err(|_| GameSpaceError::InvalidConfiguration(format!("Invalid path NUL: {}", path)))?;

        if let (Some(u), Some(g)) = (uid, gid) {
            let rc = unsafe { libc::chown(c_path.as_ptr(), u as libc::uid_t, g as libc::gid_t) };
            if rc != 0 {
                let err = std::io::Error::last_os_error();
                log::warn!("chown({}, {}:{}) failed: {}", path, u, g, err);
                return Err(GameSpaceError::KernelIo(path.to_string(), err));
            }
        }

        if let Some(m) = mode {
            let rc = unsafe { libc::chmod(c_path.as_ptr(), m as libc::mode_t) };
            if rc != 0 {
                let err = std::io::Error::last_os_error();
                log::warn!("chmod({}, {:o}) failed: {}", path, m, err);
                return Err(GameSpaceError::KernelIo(path.to_string(), err));
            }
        }
        Ok(())
    }
    #[cfg(not(unix))]
    {
        let _ = (path, mode, uid, gid);
        Ok(())
    }
}

/// Checks if a PID is still alive in the kernel process table (`kill(pid, 0)`).
pub fn is_pid_alive(pid: i32) -> bool {
    if pid <= 1 {
        return false;
    }
    #[cfg(unix)]
    {
        let rc = unsafe { libc::kill(pid as libc::pid_t, 0) };
        if rc == 0 {
            return true;
        }
        matches!(
            std::io::Error::last_os_error().raw_os_error(),
            Some(libc::EPERM)
        )
    }
    #[cfg(not(unix))]
    {
        let _ = pid;
        false
    }
}

/// Sends a POSIX signal (`SIGSTOP`, `SIGCONT`, etc.) to all processes matching `target_name` via `/proc`.
pub fn signal_processes_by_name(target_name: &str, signal: i32) -> usize {
    #[cfg(unix)]
    {
        let mut signaled = 0usize;
        let Ok(entries) = fs::read_dir("/proc") else {
            return 0;
        };

        for entry in entries.flatten() {
            let fname = entry.file_name();
            let Some(pid_str) = fname.to_str() else {
                continue;
            };
            let Ok(pid) = pid_str.parse::<i32>() else {
                continue;
            };
            if pid <= 1 {
                continue;
            }

            let comm_path = format!("/proc/{}/comm", pid);
            let comm_match = fs::read_to_string(&comm_path)
                .map(|c| c.trim() == target_name)
                .unwrap_or(false);

            let cmdline_match = if !comm_match {
                let cmd_path = format!("/proc/{}/cmdline", pid);
                fs::read(&cmd_path)
                    .map(|bytes| {
                        let first_arg = bytes.split(|&b| b == 0).next().unwrap_or(&[]);
                        let arg_str = String::from_utf8_lossy(first_arg);
                        Path::new(arg_str.as_ref())
                            .file_name()
                            .and_then(|s| s.to_str())
                            == Some(target_name)
                    })
                    .unwrap_or(false)
            } else {
                false
            };

            if comm_match || cmdline_match {
                let rc = unsafe { libc::kill(pid as libc::pid_t, signal as libc::c_int) };
                if rc == 0 {
                    signaled += 1;
                } else {
                    log::debug!(
                        "kill({}, {}) returned error: {}",
                        pid,
                        signal,
                        std::io::Error::last_os_error()
                    );
                }
            }
        }
        signaled
    }
    #[cfg(not(unix))]
    {
        let _ = (target_name, signal);
        0
    }
}

/// Parses thermal zone raw temperature into Celsius.
/// MediaTek thermal zones (`mtktscpu`, `mtktsAP`) report millidegrees (`39100`),
/// while some sensors or battery gauges report decidegrees (`330`).
/// Any value `> 1000.0` is millidegrees; values in `100.0..=1000.0` are decidegrees (impossible
/// for >100C SoC/battery to be mistaken for 100.0C decidegree unless literally 1000, wait: 100.0C = 100000 mC!).
pub fn parse_thermal_zone_temp_c(raw_str: &str) -> Result<f32> {
    let raw = raw_str
        .trim()
        .parse::<f32>()
        .map_err(|e| GameSpaceError::Parse(format!("thermal temp '{}': {}", raw_str.trim(), e)))?;
    if raw > 1000.0 {
        Ok(raw / 1000.0)
    } else if raw > 150.0 {
        Ok(raw / 10.0)
    } else {
        Ok(raw)
    }
}

/// Parses `/sys/class/power_supply/battery/temp`, which Android/Linux power_supply always
/// reports in tenths of a degree Celsius (`330` -> `33.0°C`, `195` -> `19.5°C`).
pub fn parse_battery_temp_c(raw_str: &str) -> Result<f32> {
    let raw = raw_str
        .trim()
        .parse::<f32>()
        .map_err(|e| GameSpaceError::Parse(format!("battery temp '{}': {}", raw_str.trim(), e)))?;
    Ok(raw / 10.0)
}

/// Cached thermal sysfs node paths resolved once from `/sys/class/thermal/thermal_zone*`.
#[derive(Debug, Clone, Default)]
pub struct ThermalZones {
    pub cpu_zone_temp_path: Option<String>,
    pub ap_zone_temp_path: Option<String>,
}

impl ThermalZones {
    /// Scans `/sys/class/thermal/thermal_zone*` once and caches `mtktscpu` and `mtktsAP` paths.
    pub fn discover() -> Self {
        let mut zones = Self::default();
        let Ok(entries) = fs::read_dir("/sys/class/thermal") else {
            return zones;
        };

        for entry in entries.flatten() {
            let name = entry.file_name();
            let Some(name_str) = name.to_str() else {
                continue;
            };
            if !name_str.starts_with("thermal_zone") {
                continue;
            }
            let type_path = entry.path().join("type");
            let temp_path = entry.path().join("temp");
            if let Ok(ztype) = fs::read_to_string(&type_path) {
                let ztype = ztype.trim();
                let temp_str = temp_path.to_string_lossy().into_owned();
                if ztype == "mtktscpu" {
                    zones.cpu_zone_temp_path = Some(temp_str);
                } else if ztype == "mtktsAP" {
                    zones.ap_zone_temp_path = Some(temp_str);
                }
            }
        }
        zones
    }

    /// Reads the maximum SoC temperature in Celsius across cached `mtktscpu` and `mtktsAP` zones.
    pub fn max_soc_temp_c(&self) -> Option<f32> {
        let mut max_temp: Option<f32> = None;
        for path in [&self.cpu_zone_temp_path, &self.ap_zone_temp_path]
            .into_iter()
            .flatten()
        {
            if let Ok(raw) = fs::read_to_string(path) {
                if let Ok(celsius) = parse_thermal_zone_temp_c(&raw) {
                    max_temp = Some(match max_temp {
                        Some(prev) => prev.max(celsius),
                        None => celsius,
                    });
                }
            }
        }
        max_temp
    }
}
