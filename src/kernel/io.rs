#[cfg(unix)]
use std::ffi::CString;
use std::fs;
use std::io::ErrorKind;
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};

use crate::error::{GameSpaceError, Result};

static ATOMIC_TMP_SEQ: AtomicU64 = AtomicU64::new(0);

pub fn write_atomic_secure(path: &Path, content: &str, mode: u32) -> Result<()> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() && !parent.exists() {
            fs::create_dir_all(parent)
                .map_err(|e| GameSpaceError::KernelIo(parent.to_string_lossy().into_owned(), e))?;
        }
    }
    let file_name = path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("state");
    let seq = ATOMIC_TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_path = path.with_file_name(format!(".{}.tmp.{}.{}", file_name, std::process::id(), seq));

    if let Err(e) = fs::write(&tmp_path, content) {
        let _ = fs::remove_file(&tmp_path);
        return Err(GameSpaceError::KernelIo(
            tmp_path.to_string_lossy().into_owned(),
            e,
        ));
    }
    let _ = set_mode_and_owner(&tmp_path.to_string_lossy(), Some(mode), None, None);
    if let Err(e) = fs::rename(&tmp_path, path) {
        let _ = fs::remove_file(&tmp_path);
        return Err(GameSpaceError::KernelIo(
            path.to_string_lossy().into_owned(),
            e,
        ));
    }
    Ok(())
}

pub fn node_exists(path: &str) -> bool {
    Path::new(path).exists()
}

pub fn read_node(path: &str) -> Result<String> {
    match fs::read_to_string(path) {
        Ok(content) => Ok(content),
        Err(e) if e.kind() == ErrorKind::NotFound => {
            Err(GameSpaceError::NodeNotFound(path.to_string()))
        }
        Err(e) if e.kind() == ErrorKind::PermissionDenied => {
            Err(GameSpaceError::PermissionDenied(path.to_string()))
        }
        Err(e) => Err(GameSpaceError::KernelIo(path.to_string(), e)),
    }
}

pub fn write_if_exists(path: &str, value: &str) -> Result<bool> {
    if !node_exists(path) {
        return Ok(false);
    }
    write_node(path, value)?;
    Ok(true)
}

pub fn write_node(path: &str, value: &str) -> Result<()> {
    match fs::write(path, value) {
        Ok(()) => Ok(()),
        Err(e) if e.kind() == ErrorKind::NotFound => {
            Err(GameSpaceError::NodeNotFound(path.to_string()))
        }
        Err(e) if e.kind() == ErrorKind::PermissionDenied => {
            Err(GameSpaceError::PermissionDenied(path.to_string()))
        }
        Err(e) => Err(GameSpaceError::KernelIo(path.to_string(), e)),
    }
}

pub fn set_mode_and_owner(
    path: &str,
    mode: Option<u32>,
    uid: Option<u32>,
    gid: Option<u32>,
) -> Result<()> {
    #[cfg(unix)]
    {
        let c_path = CString::new(path).map_err(|_| {
            GameSpaceError::InvalidConfiguration(format!("Invalid path NUL: {}", path))
        })?;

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

pub fn cmdline_matches_cli_subcommand(cmdline_bytes: &[u8], subcommand: &str) -> bool {
    let mut parts = cmdline_bytes.split(|&b| b == 0).filter(|p| !p.is_empty());
    let Some(argv0) = parts.next() else {
        return false;
    };
    let Some(argv1) = parts.next() else {
        return false;
    };
    let argv0_str = String::from_utf8_lossy(argv0);
    let bin_name = Path::new(argv0_str.as_ref())
        .file_name()
        .and_then(|s| s.to_str());
    matches!(bin_name, Some("libgamespace_cli.so" | "gamespace_cli"))
        && argv1 == subcommand.as_bytes()
}

pub fn cmdline_matches_package(cmdline_bytes: &[u8], package_name: &str) -> bool {
    let trimmed = package_name.trim();
    if trimmed.is_empty() {
        return false;
    }
    let Some(argv0) = cmdline_bytes.split(|&b| b == 0).find(|p| !p.is_empty()) else {
        return false;
    };
    let pkg_bytes = trimmed.as_bytes();
    argv0 == pkg_bytes
        || (argv0.len() > pkg_bytes.len()
            && argv0.starts_with(pkg_bytes)
            && argv0[pkg_bytes.len()] == b':')
}

pub fn is_package_process_alive(package_name: &str) -> bool {
    let trimmed = package_name.trim();
    if trimmed.is_empty() {
        return false;
    }
    let Ok(entries) = std::fs::read_dir("/proc") else {
        return false;
    };
    for entry in entries.flatten() {
        let name = entry.file_name();
        let Some(name_str) = name.to_str() else {
            continue;
        };
        if !name_str.bytes().all(|b| b.is_ascii_digit()) {
            continue;
        }
        let Ok(pid) = name_str.parse::<i32>() else {
            continue;
        };
        if pid <= 0 {
            continue;
        }
        let cmdline_path = entry.path().join("cmdline");
        if let Ok(cmdline) = std::fs::read(&cmdline_path) {
            if cmdline_matches_package(&cmdline, trimmed) {
                return true;
            }
        }
    }
    false
}

pub fn set_process_oom_score_adj(pid: i32, score_adj: i32) -> bool {
    if pid <= 0 {
        return false;
    }
    let clamped = score_adj.clamp(-1000, 1000);
    let path = format!("/proc/{pid}/oom_score_adj");
    if let Ok(current) = std::fs::read_to_string(&path) {
        if current.trim().parse::<i32>().ok() == Some(clamped) {
            return true;
        }
    }
    std::fs::write(&path, clamped.to_string()).is_ok()
}

pub fn signal_cli_subcommand(subcommand: &str, signal: i32) -> usize {
    #[cfg(unix)]
    {
        let self_pid = std::process::id() as i32;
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
            if pid <= 1 || pid == self_pid {
                continue;
            }
            let cmd_path = format!("/proc/{}/cmdline", pid);
            if let Ok(bytes) = fs::read(&cmd_path) {
                if cmdline_matches_cli_subcommand(&bytes, subcommand) {
                    let rc = unsafe { libc::kill(pid as libc::pid_t, signal as libc::c_int) };
                    if rc == 0 {
                        signaled += 1;
                    }
                }
            }
        }
        signaled
    }
    #[cfg(not(unix))]
    {
        let _ = (subcommand, signal);
        0
    }
}

pub fn parse_thermal_zone_temp_c(raw_str: &str) -> Result<f32> {
    let raw = raw_str
        .trim()
        .parse::<f32>()
        .map_err(|e| GameSpaceError::Parse(format!("thermal temp '{}': {}", raw_str.trim(), e)))?;
    if !raw.is_finite() {
        return Err(GameSpaceError::Parse(format!(
            "thermal temp non-finite '{}'",
            raw_str.trim()
        )));
    }
    if raw > 1000.0 {
        Ok(raw / 1000.0)
    } else if raw > 150.0 {
        Ok(raw / 10.0)
    } else {
        Ok(raw)
    }
}

pub fn parse_battery_temp_c(raw_str: &str) -> Result<f32> {
    let raw = raw_str
        .trim()
        .parse::<f32>()
        .map_err(|e| GameSpaceError::Parse(format!("battery temp '{}': {}", raw_str.trim(), e)))?;
    if !raw.is_finite() {
        return Err(GameSpaceError::Parse(format!(
            "battery temp non-finite '{}'",
            raw_str.trim()
        )));
    }
    Ok(raw / 10.0)
}

#[derive(Debug, Clone, Default)]
pub struct ThermalZones {
    pub cpu_zone_temp_path: Option<String>,
    pub ap_zone_temp_path: Option<String>,
}

impl ThermalZones {

    pub fn load_cached_or_discover(state_dir: &Path) -> Self {
        let cache_path = state_dir.join("thermal_zones.cache");
        let boot_id = crate::kernel::snapshot::KernelSnapshot::read_boot_id();

        if let Ok(raw) = fs::read_to_string(&cache_path) {
            let mut lines = raw.lines();
            if lines.next().map(|s| s.trim()) == Some(boot_id.as_str()) {
                let cpu = lines
                    .next()
                    .map(str::trim)
                    .filter(|s| !s.is_empty() && Path::new(s).exists())
                    .map(str::to_string);
                let ap = lines
                    .next()
                    .map(str::trim)
                    .filter(|s| !s.is_empty() && Path::new(s).exists())
                    .map(str::to_string);
                if cpu.is_some() || ap.is_some() {
                    return Self {
                        cpu_zone_temp_path: cpu,
                        ap_zone_temp_path: ap,
                    };
                }
            }
        }

        let discovered = Self::discover();
        if (discovered.cpu_zone_temp_path.is_some() || discovered.ap_zone_temp_path.is_some())
            && crate::kernel::snapshot::KernelSnapshot::ensure_secure_dir(state_dir).is_ok()
        {
            let payload = format!(
                "{}\n{}\n{}\n",
                boot_id,
                discovered.cpu_zone_temp_path.as_deref().unwrap_or(""),
                discovered.ap_zone_temp_path.as_deref().unwrap_or("")
            );
            let _ = write_atomic_secure(&cache_path, &payload, 0o600);
        }
        discovered
    }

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
