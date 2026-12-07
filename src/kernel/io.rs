#[cfg(unix)]
use std::ffi::CString;
use std::fs::{self, OpenOptions};
use std::io::{ErrorKind, Write};
#[cfg(unix)]
use std::os::unix::ffi::OsStrExt;
#[cfg(unix)]
use std::os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt};
#[cfg(unix)]
use std::os::unix::io::AsRawFd;
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};

use crate::error::{GameSpaceError, Result};

static ATOMIC_TMP_SEQ: AtomicU64 = AtomicU64::new(0);

#[cfg(unix)]
const ANDROID_APP_UID_START: u32 = 10_000;

fn map_io_error(path: &str, err: std::io::Error) -> GameSpaceError {
    match err.kind() {
        ErrorKind::NotFound => GameSpaceError::NodeNotFound(path.to_string()),
        ErrorKind::PermissionDenied => GameSpaceError::PermissionDenied(path.to_string()),
        _ => GameSpaceError::KernelIo(path.to_string(), err),
    }
}

pub fn ensure_secure_dir(dir: &Path) -> Result<()> {
    if dir.as_os_str().is_empty() {
        return Ok(());
    }
    let dir_display = dir.to_string_lossy().into_owned();
    match fs::symlink_metadata(dir) {
        Ok(meta) => {
            if meta.file_type().is_symlink() {
                return Err(GameSpaceError::InvalidConfiguration(format!(
                    "Refusing symlink directory: {}",
                    dir_display
                )));
            }
            if !meta.is_dir() {
                return Err(GameSpaceError::KernelIo(
                    dir_display,
                    std::io::Error::new(ErrorKind::AlreadyExists, "path is not a directory"),
                ));
            }
        }
        Err(e) if e.kind() == ErrorKind::NotFound => {
            #[cfg(unix)]
            {
                let mut builder = fs::DirBuilder::new();
                builder.recursive(true).mode(0o700);
                builder
                    .create(dir)
                    .map_err(|err| map_io_error(&dir_display, err))?;
            }
            #[cfg(not(unix))]
            {
                fs::create_dir_all(dir).map_err(|err| map_io_error(&dir_display, err))?;
            }
        }
        Err(e) => return Err(map_io_error(&dir_display, e)),
    }

    #[cfg(unix)]
    {
        let c_path = CString::new(dir.as_os_str().as_bytes()).map_err(|_| {
            GameSpaceError::InvalidConfiguration(format!("Invalid path NUL: {}", dir_display))
        })?;
        let fd = unsafe {
            libc::open(
                c_path.as_ptr(),
                libc::O_RDONLY | libc::O_DIRECTORY | libc::O_NOFOLLOW | libc::O_CLOEXEC,
            )
        };
        if fd < 0 {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() == Some(libc::ELOOP) {
                return Err(GameSpaceError::InvalidConfiguration(format!(
                    "Refusing symlink directory: {}",
                    dir_display
                )));
            }
            return Err(map_io_error(&dir_display, err));
        }
        let rc = unsafe { libc::fchmod(fd, 0o700 as libc::mode_t) };
        let chmod_err = if rc != 0 {
            Some(std::io::Error::last_os_error())
        } else {
            None
        };
        unsafe {
            libc::close(fd);
        }
        if let Some(err) = chmod_err {
            return Err(map_io_error(&dir_display, err));
        }
    }
    Ok(())
}

pub fn write_atomic_secure(path: &Path, content: &str, mode: u32) -> Result<()> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            ensure_secure_dir(parent)?;
        }
    }
    let file_name = path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("state");
    let seq = ATOMIC_TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_path = path.with_file_name(format!(".{}.tmp.{}.{}", file_name, std::process::id(), seq));
    let tmp_display = tmp_path.to_string_lossy().into_owned();
    let masked_mode = mode & 0o777;

    let mut opts = OpenOptions::new();
    opts.write(true).create_new(true);
    #[cfg(unix)]
    {
        opts.mode(masked_mode)
            .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC);
    }

    let mut file = opts
        .open(&tmp_path)
        .map_err(|e| map_io_error(&tmp_display, e))?;

    let write_res = (|| -> Result<()> {
        file.write_all(content.as_bytes())
            .map_err(|e| map_io_error(&tmp_display, e))?;

        #[cfg(unix)]
        {
            let rc = unsafe { libc::fchmod(file.as_raw_fd(), masked_mode as libc::mode_t) };
            if rc != 0 {
                let err = std::io::Error::last_os_error();
                return Err(map_io_error(&tmp_display, err));
            }
        }
        #[cfg(not(unix))]
        let _ = masked_mode;

        file.sync_all().map_err(|e| map_io_error(&tmp_display, e))?;
        Ok(())
    })();

    drop(file);

    if let Err(e) = write_res {
        let _ = fs::remove_file(&tmp_path);
        return Err(e);
    }

    if let Err(e) = fs::rename(&tmp_path, path) {
        let _ = fs::remove_file(&tmp_path);
        return Err(map_io_error(&path.to_string_lossy(), e));
    }
    Ok(())
}

pub fn node_exists(path: &str) -> bool {
    Path::new(path).exists()
}

pub fn read_node(path: &str) -> Result<String> {
    fs::read_to_string(path).map_err(|e| map_io_error(path, e))
}

pub fn write_if_exists(path: &str, value: &str) -> Result<bool> {
    let mut opts = OpenOptions::new();
    opts.write(true).truncate(true);
    #[cfg(unix)]
    opts.custom_flags(libc::O_CLOEXEC);

    let mut file = match opts.open(path) {
        Ok(f) => f,
        Err(e) if e.kind() == ErrorKind::NotFound => return Ok(false),
        Err(e) => return Err(map_io_error(path, e)),
    };
    file.write_all(value.as_bytes())
        .map_err(|e| map_io_error(path, e))?;
    Ok(true)
}

pub fn write_node(path: &str, value: &str) -> Result<()> {
    fs::write(path, value).map_err(|e| map_io_error(path, e))
}

pub fn set_mode_and_owner(
    path: &str,
    mode: Option<u32>,
    uid: Option<u32>,
    gid: Option<u32>,
) -> Result<()> {
    #[cfg(unix)]
    {
        if mode.is_none() && uid.is_none() && gid.is_none() {
            return Ok(());
        }
        let meta = fs::symlink_metadata(path).map_err(|e| map_io_error(path, e))?;
        if meta.file_type().is_symlink() {
            return Err(GameSpaceError::InvalidConfiguration(format!(
                "Refusing chmod/chown on symlink: {}",
                path
            )));
        }

        let c_path = CString::new(path).map_err(|_| {
            GameSpaceError::InvalidConfiguration(format!("Invalid path NUL: {}", path))
        })?;

        let mut fd = unsafe {
            libc::open(
                c_path.as_ptr(),
                libc::O_RDONLY | libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_CLOEXEC,
            )
        };
        if fd < 0 && std::io::Error::last_os_error().raw_os_error() == Some(libc::EACCES) {
            fd = unsafe {
                libc::open(
                    c_path.as_ptr(),
                    libc::O_WRONLY | libc::O_NOFOLLOW | libc::O_NONBLOCK | libc::O_CLOEXEC,
                )
            };
        }
        if fd < 0 {
            let err = std::io::Error::last_os_error();
            if err.raw_os_error() == Some(libc::ELOOP) {
                return Err(GameSpaceError::InvalidConfiguration(format!(
                    "Refusing chmod/chown on symlink: {}",
                    path
                )));
            }
            return Err(map_io_error(path, err));
        }

        let res = (|| -> Result<()> {
            if uid.is_some() || gid.is_some() {
                let raw_uid = uid.map(|u| u as libc::uid_t).unwrap_or(!0 as libc::uid_t);
                let raw_gid = gid.map(|g| g as libc::gid_t).unwrap_or(!0 as libc::gid_t);
                let rc = unsafe { libc::fchown(fd, raw_uid, raw_gid) };
                if rc != 0 {
                    let err = std::io::Error::last_os_error();
                    log::warn!("fchown({}, {:?}:{:?}) failed: {}", path, uid, gid, err);
                    return Err(map_io_error(path, err));
                }
            }

            if let Some(m) = mode {
                let masked = m & 0o777;
                let rc = unsafe { libc::fchmod(fd, masked as libc::mode_t) };
                if rc != 0 {
                    let err = std::io::Error::last_os_error();
                    log::warn!("fchmod({}, {:o}) failed: {}", path, masked, err);
                    return Err(map_io_error(path, err));
                }
            }
            Ok(())
        })();

        unsafe {
            libc::close(fd);
        }
        res
    }
    #[cfg(not(unix))]
    {
        let _ = (path, mode, uid, gid);
        Ok(())
    }
}

pub fn parse_proc_stat_state_and_starttime(stat: &str) -> Option<(char, u64)> {
    let close_paren = stat.rfind(')')?;
    let rest = stat.get(close_paren + 1..)?;
    let mut parts = rest.split_whitespace();
    let state = parts.next()?.chars().next()?;
    // After field 3 (state), field 22 (starttime) is 19 tokens later (0-based index 18).
    let starttime = parts.nth(18)?.parse::<u64>().ok()?;
    Some((state, starttime))
}

pub fn is_zombie_or_dead_state(state: char) -> bool {
    matches!(state, 'Z' | 'X' | 'x')
}

pub fn is_pid_alive(pid: i32) -> bool {
    if pid <= 1 {
        return false;
    }
    #[cfg(unix)]
    {
        let rc = unsafe { libc::kill(pid as libc::pid_t, 0) };
        let exists = rc == 0
            || matches!(
                std::io::Error::last_os_error().raw_os_error(),
                Some(libc::EPERM)
            );
        if !exists {
            return false;
        }
        if let Ok(stat) = fs::read_to_string(format!("/proc/{pid}/stat")) {
            if let Some((state, _)) = parse_proc_stat_state_and_starttime(&stat) {
                if is_zombie_or_dead_state(state) {
                    return false;
                }
            }
        }
        true
    }
    #[cfg(not(unix))]
    {
        let _ = pid;
        false
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProcessIdentity {
    pub pid: i32,
    pub starttime: Option<u64>,
    pub cmdline: Option<Vec<u8>>,
}

impl ProcessIdentity {
    pub fn capture(pid: i32) -> Option<Self> {
        if !is_pid_alive(pid) {
            return None;
        }
        let starttime = fs::read_to_string(format!("/proc/{pid}/stat"))
            .ok()
            .and_then(|s| parse_proc_stat_state_and_starttime(&s))
            .and_then(|(state, st)| (!is_zombie_or_dead_state(state)).then_some(st));
        let cmdline = fs::read(format!("/proc/{pid}/cmdline"))
            .ok()
            .filter(|b| !b.is_empty());
        Some(Self {
            pid,
            starttime,
            cmdline,
        })
    }

    pub fn matches_snapshot(&self, stat_raw: Option<&str>, cmdline_raw: Option<&[u8]>) -> bool {
        if let Some(stat) = stat_raw {
            if let Some((state, current_start)) = parse_proc_stat_state_and_starttime(stat) {
                if is_zombie_or_dead_state(state) {
                    return false;
                }
                if let Some(expected_start) = self.starttime {
                    if current_start != expected_start {
                        return false;
                    }
                }
            } else if self.starttime.is_some() {
                return false;
            }
        } else if self.starttime.is_some() {
            return false;
        }

        if let Some(ref expected_cmd) = self.cmdline {
            match cmdline_raw {
                Some(current_cmd) if current_cmd == expected_cmd.as_slice() => {}
                _ => return false,
            }
        }

        true
    }

    pub fn is_same_process_alive(&self) -> bool {
        if !is_pid_alive(self.pid) {
            return false;
        }
        let stat = fs::read_to_string(format!("/proc/{}/stat", self.pid)).ok();
        let cmdline = fs::read(format!("/proc/{}/cmdline", self.pid)).ok();
        self.matches_snapshot(stat.as_deref(), cmdline.as_deref())
    }
}

pub fn is_cli_subcommand_pid_alive(pid: i32, subcommand: &str) -> bool {
    if !is_pid_alive(pid) {
        return false;
    }
    fs::read(format!("/proc/{pid}/cmdline"))
        .map(|bytes| cmdline_matches_cli_subcommand(&bytes, subcommand))
        .unwrap_or(false)
}

#[cfg(unix)]
fn process_matches_name(pid: i32, target_name: &str) -> bool {
    let cmd_path = format!("/proc/{}/cmdline", pid);
    if let Ok(bytes) = fs::read(&cmd_path) {
        let first_arg = bytes.split(|&b| b == 0).next().unwrap_or(&[]);
        if !first_arg.is_empty() {
            let arg_str = String::from_utf8_lossy(first_arg);
            return Path::new(arg_str.as_ref())
                .file_name()
                .and_then(|s| s.to_str())
                == Some(target_name);
        }
    }

    let exe_path = format!("/proc/{}/exe", pid);
    if let Ok(target) = fs::read_link(&exe_path) {
        if target.file_name().and_then(|s| s.to_str()) == Some(target_name) {
            return true;
        }
    }

    // Linux truncates /proc/<pid>/comm to 15 bytes (TASK_COMM_LEN - 1).
    if target_name.len() <= 15 {
        let comm_path = format!("/proc/{}/comm", pid);
        if let Ok(comm) = fs::read_to_string(&comm_path) {
            return comm.trim() == target_name;
        }
    }

    false
}

#[cfg(unix)]
fn is_system_uid_process(pid: i32) -> bool {
    fs::metadata(format!("/proc/{pid}"))
        .map(|m| m.uid() < ANDROID_APP_UID_START)
        .unwrap_or(false)
}

#[cfg(unix)]
fn signal_matching_processes(target_name: &str, signal: i32, require_system_uid: bool) -> usize {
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
        if require_system_uid && !is_system_uid_process(pid) {
            continue;
        }
        if process_matches_name(pid, target_name) {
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

pub fn signal_processes_by_name(target_name: &str, signal: i32) -> usize {
    #[cfg(unix)]
    {
        signal_matching_processes(target_name, signal, false)
    }
    #[cfg(not(unix))]
    {
        let _ = (target_name, signal);
        0
    }
}

pub fn signal_system_processes_by_name(target_name: &str, signal: i32) -> usize {
    #[cfg(unix)]
    {
        signal_matching_processes(target_name, signal, true)
    }
    #[cfg(not(unix))]
    {
        let _ = (target_name, signal);
        0
    }
}

pub fn is_system_process_stopped(target_name: &str) -> bool {
    #[cfg(unix)]
    {
        let Ok(entries) = fs::read_dir("/proc") else {
            return false;
        };
        for entry in entries.flatten() {
            let fname = entry.file_name();
            let Some(pid_str) = fname.to_str() else {
                continue;
            };
            let Ok(pid) = pid_str.parse::<i32>() else {
                continue;
            };
            if pid <= 1 || !is_system_uid_process(pid) || !process_matches_name(pid, target_name) {
                continue;
            }
            if let Ok(stat) = fs::read_to_string(format!("/proc/{pid}/stat")) {
                if let Some((state, _)) = parse_proc_stat_state_and_starttime(&stat) {
                    if matches!(state, 'T' | 't') {
                        return true;
                    }
                }
            }
        }
        false
    }
    #[cfg(not(unix))]
    {
        let _ = target_name;
        false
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
        if pid <= 1 {
            continue;
        }
        let cmdline_path = entry.path().join("cmdline");
        if let Ok(cmdline) = std::fs::read(&cmdline_path) {
            if cmdline_matches_package(&cmdline, trimmed) {
                if let Ok(stat) = std::fs::read_to_string(entry.path().join("stat")) {
                    if let Some((state, _)) = parse_proc_stat_state_and_starttime(&stat) {
                        if is_zombie_or_dead_state(state) {
                            continue;
                        }
                    }
                }
                return true;
            }
        }
    }
    false
}

pub fn compute_lowered_oom_score_adj(current: i32, target: i32) -> Option<i32> {
    let clamped = target.clamp(-1000, 1000);
    if current > clamped {
        Some(clamped)
    } else {
        None
    }
}

pub fn set_process_oom_score_adj(pid: i32, score_adj: i32) -> bool {
    if pid <= 1 {
        return false;
    }
    let path = format!("/proc/{pid}/oom_score_adj");
    let Ok(current_raw) = std::fs::read_to_string(&path) else {
        return false;
    };
    let Ok(current) = current_raw.trim().parse::<i32>() else {
        return false;
    };
    match compute_lowered_oom_score_adj(current, score_adj) {
        Some(next) => std::fs::write(&path, next.to_string()).is_ok(),
        None => true,
    }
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

const MIN_VALID_TEMP_C: f64 = -40.0;
const MAX_VALID_TEMP_C: f64 = 150.0;

pub fn parse_thermal_zone_temp_c(raw_str: &str) -> Result<f32> {
    let trimmed = raw_str.trim();
    let raw = trimmed
        .parse::<f64>()
        .map_err(|e| GameSpaceError::Parse(format!("thermal temp '{}': {}", trimmed, e)))?;
    if !raw.is_finite() {
        return Err(GameSpaceError::Parse(format!(
            "thermal temp non-finite '{}'",
            trimmed
        )));
    }
    // Linux thermal_zone*/temp reports signed millidegrees Celsius (e.g. 900 -> 0.9C, -5000 -> -5.0C).
    let celsius = raw / 1000.0;
    if !(MIN_VALID_TEMP_C..=MAX_VALID_TEMP_C).contains(&celsius) {
        return Err(GameSpaceError::Parse(format!(
            "thermal temp out of range '{}': {:.3}C",
            trimmed, celsius
        )));
    }
    Ok(celsius as f32)
}

pub fn parse_battery_temp_c(raw_str: &str) -> Result<f32> {
    let trimmed = raw_str.trim();
    let raw = trimmed
        .parse::<f64>()
        .map_err(|e| GameSpaceError::Parse(format!("battery temp '{}': {}", trimmed, e)))?;
    if !raw.is_finite() {
        return Err(GameSpaceError::Parse(format!(
            "battery temp non-finite '{}'",
            trimmed
        )));
    }
    let celsius = raw / 10.0;
    if !(MIN_VALID_TEMP_C..=MAX_VALID_TEMP_C).contains(&celsius) {
        return Err(GameSpaceError::Parse(format!(
            "battery temp out of range '{}': {:.1}C",
            trimmed, celsius
        )));
    }
    Ok(celsius as f32)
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
            if lines.next().map(str::trim) == Some(boot_id.as_str()) {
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
            && ensure_secure_dir(state_dir).is_ok()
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
