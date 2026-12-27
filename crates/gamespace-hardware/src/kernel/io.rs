use std::collections::{hash_map::Entry, HashMap};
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
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;

use serde::Serialize;

use crate::error::{GameSpaceError, Result};

static ATOMIC_TMP_SEQ: AtomicU64 = AtomicU64::new(0);

#[cfg(unix)]
const ANDROID_APP_UID_START: u32 = 10_000;
const MIN_VALID_TEMP_C: f64 = -40.0;
const MAX_VALID_TEMP_C: f64 = 150.0;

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
        let chmod_err = (rc != 0).then(std::io::Error::last_os_error);
        unsafe { libc::close(fd) };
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
    let file_name = path.file_name().and_then(|s| s.to_str()).unwrap_or("state");
    let seq = ATOMIC_TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp_path = path.with_file_name(format!(".{}.tmp.{}.{}", file_name, std::process::id(), seq));
    let tmp_display = tmp_path.to_string_lossy().into_owned();
    let masked_mode = mode & 0o777;

    let mut opts = OpenOptions::new();
    opts.write(true).create_new(true);
    #[cfg(unix)]
    opts.mode(masked_mode)
        .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC);

    let mut file = opts
        .open(&tmp_path)
        .map_err(|e| map_io_error(&tmp_display, e))?;

    let write_res = (|| -> Result<()> {
        file.write_all(content.as_bytes())
            .map_err(|e| map_io_error(&tmp_display, e))?;
        #[cfg(unix)]
        if unsafe { libc::fchmod(file.as_raw_fd(), masked_mode as libc::mode_t) } != 0 {
            return Err(map_io_error(&tmp_display, std::io::Error::last_os_error()));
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

/// Returns the first existing sysfs/procfs path from `candidates`.
pub fn probe_first_node<'a>(candidates: &[&'a str]) -> Option<&'a str> {
    candidates.iter().copied().find(|p| node_exists(p))
}

/// Caches the first existing path from `candidates` in `cache`.
pub fn cached_first_node(
    cache: &OnceLock<Option<&'static str>>,
    candidates: &'static [&'static str],
) -> Option<&'static str> {
    *cache.get_or_init(|| probe_first_node(candidates))
}

/// Reads the first readable path from `candidates`, returning NodeNotFound if none exist.
pub fn read_first_node(candidates: &[&str]) -> Result<String> {
    let mut last_err = None;
    for path in candidates {
        match read_node(path) {
            Ok(val) => return Ok(val),
            Err(GameSpaceError::NodeNotFound(_)) => continue,
            Err(e) => last_err = Some(e),
        }
    }
    Err(last_err.unwrap_or_else(|| {
        GameSpaceError::NodeNotFound(candidates.first().copied().unwrap_or("").to_string())
    }))
}

pub fn read_u64_node(path: &str) -> Option<u64> {
    read_node(path).ok()?.trim().parse::<u64>().ok()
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
                if unsafe { libc::fchown(fd, raw_uid, raw_gid) } != 0 {
                    let err = std::io::Error::last_os_error();
                    log::warn!("fchown({}, {:?}:{:?}) failed: {}", path, uid, gid, err);
                    return Err(map_io_error(path, err));
                }
            }
            if let Some(m) = mode {
                let masked = m & 0o777;
                if unsafe { libc::fchmod(fd, masked as libc::mode_t) } != 0 {
                    let err = std::io::Error::last_os_error();
                    log::warn!("fchmod({}, {:o}) failed: {}", path, masked, err);
                    return Err(map_io_error(path, err));
                }
            }
            Ok(())
        })();

        unsafe { libc::close(fd) };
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
    let rest = close_paren.checked_add(1).and_then(|i| stat.get(i..))?;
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
                if self
                    .starttime
                    .is_some_and(|expected_start| current_start != expected_start)
                {
                    return false;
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
    is_pid_alive(pid)
        && fs::read(format!("/proc/{pid}/cmdline"))
            .map(|bytes| cmdline_matches_cli_subcommand(&bytes, subcommand))
            .unwrap_or(false)
}

fn iter_proc_pids() -> impl Iterator<Item = (i32, PathBuf)> {
    fs::read_dir("/proc")
        .into_iter()
        .flatten()
        .flatten()
        .filter_map(|entry| {
            let fname = entry.file_name();
            let pid_str = fname.to_str()?;
            if !pid_str.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            let pid = pid_str.parse::<i32>().ok()?;
            (pid > 1).then(|| (pid, entry.path()))
        })
}

#[cfg(unix)]
fn process_matches_name(pid: i32, target_name: &str) -> bool {
    if let Ok(bytes) = fs::read(format!("/proc/{pid}/cmdline")) {
        if let Some(first_arg) = bytes.split(|&b| b == 0).next().filter(|a| !a.is_empty()) {
            let arg_str = String::from_utf8_lossy(first_arg);
            return Path::new(arg_str.as_ref())
                .file_name()
                .and_then(|s| s.to_str())
                == Some(target_name);
        }
    }
    if let Ok(target) = fs::read_link(format!("/proc/{pid}/exe")) {
        if target.file_name().and_then(|s| s.to_str()) == Some(target_name) {
            return true;
        }
    }
    // Linux truncates /proc/<pid>/comm to 15 bytes (TASK_COMM_LEN - 1).
    target_name.len() <= 15
        && fs::read_to_string(format!("/proc/{pid}/comm"))
            .map(|comm| comm.trim() == target_name)
            .unwrap_or(false)
}

#[cfg(unix)]
fn is_system_uid_process(pid: i32) -> bool {
    fs::metadata(format!("/proc/{pid}"))
        .map(|m| m.uid() < ANDROID_APP_UID_START)
        .unwrap_or(false)
}

pub fn signal_system_processes_by_name(target_name: &str, signal: i32) -> usize {
    #[cfg(unix)]
    {
        let mut signaled = 0usize;
        for (pid, _) in iter_proc_pids() {
            if is_system_uid_process(pid) && process_matches_name(pid, target_name) {
                if unsafe { libc::kill(pid as libc::pid_t, signal as libc::c_int) } == 0 {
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

pub fn is_system_process_stopped(target_name: &str) -> bool {
    #[cfg(unix)]
    {
        for (pid, proc_dir) in iter_proc_pids() {
            if !is_system_uid_process(pid) || !process_matches_name(pid, target_name) {
                continue;
            }
            if let Ok(stat) = fs::read_to_string(proc_dir.join("stat")) {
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
    let (Some(argv0), Some(argv1)) = (parts.next(), parts.next()) else {
        return false;
    };
    let argv0_str = String::from_utf8_lossy(argv0);
    let bin_name = Path::new(argv0_str.as_ref())
        .file_name()
        .and_then(|s| s.to_str());
    matches!(bin_name, Some("libgamespace_cli.so" | "gamespace_cli"))
        && argv1 == subcommand.as_bytes()
}

fn first_argument(cmdline: &[u8]) -> Option<&[u8]> {
    cmdline.split(|&b| b == 0).find(|arg| !arg.is_empty())
}

fn matches_process_name(argv0: &[u8], package: &[u8]) -> bool {
    argv0 == package
        || argv0
            .strip_prefix(package)
            .is_some_and(|rest| rest.starts_with(b":"))
}

pub fn cmdline_matches_package(cmdline_bytes: &[u8], package_name: &str) -> bool {
    let package = package_name.trim().as_bytes();
    !package.is_empty()
        && first_argument(cmdline_bytes).is_some_and(|arg| matches_process_name(arg, package))
}

// Preserve input order for foreground tie-breaking and the alive list.
struct PackageTargets<'a> {
    names: Vec<String>,
    index: Option<HashMap<&'a [u8], usize>>,
}

impl<'a> PackageTargets<'a> {
    fn new(packages: &'a [String]) -> Self {
        // Tiny lists are cheaper to scan. Explicit process names (pkg:worker)
        // require the original first-match semantics if pkg is also supplied.
        let use_index = packages.len() >= 8 && !packages.iter().any(|p| p.contains(':'));
        let mut index = use_index.then(|| HashMap::with_capacity(packages.len()));
        let mut names = Vec::new();
        for raw in packages {
            let name = raw.trim();
            if name.is_empty() {
                continue;
            }
            if let Some(map) = &mut index {
                let Entry::Vacant(slot) = map.entry(name.as_bytes()) else {
                    continue;
                };
                slot.insert(names.len());
            } else if names.iter().any(|existing| existing == name) {
                continue;
            }
            names.push(name.to_owned());
        }
        Self { names, index }
    }

    fn find(&self, cmdline: &[u8]) -> Option<usize> {
        let arg = first_argument(cmdline)?;
        if let Some(index) = &self.index {
            let package = arg.split(|&b| b == b':').next()?;
            return index.get(package).copied();
        }
        self.names
            .iter()
            .position(|p| matches_process_name(arg, p.as_bytes()))
    }
}

fn is_proc_dir_dead(proc_dir: &Path) -> bool {
    fs::read_to_string(proc_dir.join("stat"))
        .ok()
        .and_then(|stat| parse_proc_stat_state_and_starttime(&stat))
        .is_some_and(|(state, _)| is_zombie_or_dead_state(state))
}

pub fn is_package_process_alive(package_name: &str) -> bool {
    let trimmed = package_name.trim();
    if trimmed.is_empty() {
        return false;
    }
    for (_, proc_dir) in iter_proc_pids() {
        if let Ok(cmdline) = fs::read(proc_dir.join("cmdline")) {
            if cmdline_matches_package(&cmdline, trimmed) && !is_proc_dir_dead(&proc_dir) {
                return true;
            }
        }
    }
    false
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize)]
pub struct ProcCheckResult {
    pub alive: Vec<String>,
    pub foreground: Option<String>,
}

pub fn is_cgroup_top_app(cgroup_raw: &str) -> bool {
    cgroup_raw.lines().any(|line| {
        let Some(path) = line.rsplit(':').next() else {
            return false;
        };
        path == "/top-app"
            || path.starts_with("/top-app/")
            || path.contains("/top-app/")
            || path.ends_with("/top-app")
    })
}

/// Picks the best foreground candidate from `(pkg_idx, in_top_app, oom_score_adj)`.
/// Only processes in `top-app` cgroup or with `oom_score_adj <= 0` qualify as foreground.
pub fn select_foreground_package(
    candidates: &[(usize, bool, Option<i32>)],
    packages: &[String],
) -> Option<String> {
    candidates
        .iter()
        .filter(|(_, in_top_app, oom_adj)| *in_top_app || oom_adj.is_some_and(|adj| adj <= 0))
        .min_by_key(|(idx, in_top_app, oom_adj)| (!*in_top_app, oom_adj.unwrap_or(i32::MAX), *idx))
        .and_then(|(idx, _, _)| packages.get(*idx).cloned())
}

/// Scans `/proc` for `packages`, returning alive packages and the foreground package (if any).
pub fn scan_packages_status(packages: &[String]) -> ProcCheckResult {
    let targets = PackageTargets::new(packages);
    if targets.names.is_empty() {
        return ProcCheckResult::default();
    }

    let mut alive_flags = vec![false; targets.names.len()];
    let mut fg_candidates: Vec<(usize, bool, Option<i32>)> = Vec::new();

    for (_, proc_dir) in iter_proc_pids() {
        let Ok(cmdline) = fs::read(proc_dir.join("cmdline")) else {
            continue;
        };
        let Some(pkg_idx) = targets.find(&cmdline) else {
            continue;
        };
        if is_proc_dir_dead(&proc_dir) {
            continue;
        }
        if let Some(flag) = alive_flags.get_mut(pkg_idx) {
            *flag = true;
        }
        let oom_adj = fs::read_to_string(proc_dir.join("oom_score_adj"))
            .ok()
            .and_then(|raw| raw.trim().parse::<i32>().ok());
        let in_top_app = fs::read_to_string(proc_dir.join("cgroup"))
            .map(|cg| is_cgroup_top_app(&cg))
            .unwrap_or(false);
        fg_candidates.push((pkg_idx, in_top_app, oom_adj));
    }

    let alive = targets
        .names
        .iter()
        .zip(alive_flags.iter())
        .filter(|&(_, &is_alive)| is_alive)
        .map(|(pkg, _)| pkg.clone())
        .collect();
    let foreground = select_foreground_package(&fg_candidates, &targets.names);
    ProcCheckResult { alive, foreground }
}

pub fn compute_lowered_oom_score_adj(current: i32, target: i32) -> Option<i32> {
    let clamped = target.clamp(-1000, 1000);
    (current > clamped).then_some(clamped)
}

pub fn set_process_oom_score_adj(pid: i32, score_adj: i32) -> bool {
    if pid <= 1 {
        return false;
    }
    let path = format!("/proc/{pid}/oom_score_adj");
    let Ok(current) = fs::read_to_string(&path)
        .ok()
        .and_then(|raw| raw.trim().parse::<i32>().ok())
        .ok_or(())
    else {
        return false;
    };
    match compute_lowered_oom_score_adj(current, score_adj) {
        Some(next) => fs::write(&path, next.to_string()).is_ok(),
        None => true,
    }
}

pub fn signal_cli_subcommand(subcommand: &str, signal: i32) -> usize {
    #[cfg(unix)]
    {
        let self_pid = std::process::id() as i32;
        let mut signaled = 0usize;
        for (pid, proc_dir) in iter_proc_pids() {
            if pid == self_pid {
                continue;
            }
            if let Ok(bytes) = fs::read(proc_dir.join("cmdline")) {
                if cmdline_matches_cli_subcommand(&bytes, subcommand)
                    && unsafe { libc::kill(pid as libc::pid_t, signal as libc::c_int) } == 0
                {
                    signaled += 1;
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

fn parse_scaled_temp_c(raw_str: &str, divisor: f64, label: &str) -> Result<f32> {
    let trimmed = raw_str.trim();
    let raw = trimmed
        .parse::<f64>()
        .map_err(|e| GameSpaceError::Parse(format!("{} temp '{}': {}", label, trimmed, e)))?;
    if !raw.is_finite() {
        return Err(GameSpaceError::Parse(format!(
            "{} temp non-finite '{}'",
            label, trimmed
        )));
    }
    let celsius = raw / divisor;
    if !(MIN_VALID_TEMP_C..=MAX_VALID_TEMP_C).contains(&celsius) {
        return Err(GameSpaceError::Parse(format!(
            "{} temp out of range '{}': {:.3}C",
            label, trimmed, celsius
        )));
    }
    Ok(celsius as f32)
}

pub fn parse_thermal_zone_temp_c(raw_str: &str) -> Result<f32> {
    // Linux thermal_zone*/temp reports signed millidegrees Celsius (e.g. 900 -> 0.9C, -5000 -> -5.0C).
    parse_scaled_temp_c(raw_str, 1000.0, "thermal")
}

pub fn parse_battery_temp_c(raw_str: &str) -> Result<f32> {
    parse_scaled_temp_c(raw_str, 10.0, "battery")
}

#[derive(Debug, Clone, Default)]
pub struct ThermalZones {
    pub cpu_zone_temp_path: Option<String>,
    pub ap_zone_temp_path: Option<String>,
}

fn classify_cpu_zone_priority(ztype: &str) -> Option<u8> {
    if ztype == "mtktscpu" {
        return Some(0);
    }
    let lower = ztype.to_ascii_lowercase();
    if lower.starts_with("mtktscpu") {
        Some(1)
    } else if lower.contains("cpu_big") || lower.contains("cpu-big") || lower.starts_with("big") {
        Some(2)
    } else if lower.contains("cpu_little")
        || lower.contains("cpu-little")
        || lower.starts_with("little")
    {
        Some(3)
    } else if lower == "cpu-thermal" || lower.starts_with("soc") || lower.starts_with("ts_cpu") {
        Some(4)
    } else if lower.starts_with("gpu") || lower.starts_with("mtktsgpu") {
        Some(5)
    } else {
        None
    }
}

fn classify_ap_zone_priority(ztype: &str) -> Option<u8> {
    if ztype == "mtktsAP" {
        return Some(0);
    }
    let lower = ztype.to_ascii_lowercase();
    if lower.starts_with("mtktsap") {
        Some(1)
    } else if lower == "vtskin-max" {
        Some(2)
    } else if lower == "quiet_therm" || lower.starts_with("ap-") || lower == "ap_therm" {
        Some(3)
    } else {
        None
    }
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
        let mut best_cpu: Option<(u8, String)> = None;
        let mut best_ap: Option<(u8, String)> = None;

        for entry in entries.flatten() {
            let name = entry.file_name();
            if !name
                .to_str()
                .is_some_and(|s| s.starts_with("thermal_zone"))
            {
                continue;
            }
            let Ok(ztype) = fs::read_to_string(entry.path().join("type")) else {
                continue;
            };
            let ztype = ztype.trim();
            let temp_str = entry.path().join("temp").to_string_lossy().into_owned();
            if let Some(prio) = classify_cpu_zone_priority(ztype) {
                if best_cpu.as_ref().is_none_or(|(p, _)| prio < *p) {
                    best_cpu = Some((prio, temp_str.clone()));
                }
            }
            if let Some(prio) = classify_ap_zone_priority(ztype) {
                if best_ap.as_ref().is_none_or(|(p, _)| prio < *p) {
                    best_ap = Some((prio, temp_str));
                }
            }
        }
        zones.cpu_zone_temp_path = best_cpu.map(|(_, p)| p);
        zones.ap_zone_temp_path = best_ap.map(|(_, p)| p);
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn indexed_targets_match_the_first_requested_package() {
        let mut packages = vec!["  org.game  ".into(), "".into(), "org.game".into()];
        packages.extend((0..12).map(|i| format!("org.game{i}")));
        let targets = PackageTargets::new(&packages);
        assert!(targets.index.is_some());
        assert_eq!(targets.names.len(), 13);
        assert_eq!(targets.find(b"\0org.game:worker\0"), Some(0));
        assert_eq!(targets.find(b"org.game10\0--flag"), Some(11));
        assert_eq!(targets.find(b"org.game.extra\0org.game"), None);
        assert_eq!(targets.find(b"\0"), None);
        packages.insert(0, "org.game:worker".into());
        let explicit = PackageTargets::new(&packages);
        assert_eq!(explicit.find(b"org.game:worker\0"), Some(0));
        assert_eq!(explicit.find(b"org.game:other\0"), Some(1));
    }

    #[test]
    fn test_proc_check_foreground_and_cgroup_selection() {
        let pkgs = vec!["com.game.one".to_string(), "com.game.two".to_string()];

        assert!(is_cgroup_top_app("2:cpuset:/top-app\n1:blkio:/\n"));
        assert!(is_cgroup_top_app("0::/uid_10123/top-app/pid_456\n"));
        assert!(!is_cgroup_top_app("2:cpuset:/background\n"));
        assert!(!is_cgroup_top_app("2:cpuset:/top-app-extra\n"));

        // Backgrounded process (oom 900, not top-app) must NOT be treated as foreground
        assert_eq!(select_foreground_package(&[(0, false, Some(900))], &pkgs), None);
        assert_eq!(select_foreground_package(&[(0, false, Some(100))], &pkgs), None);

        // Foreground oom <= 0 or top-app qualifies
        assert_eq!(
            select_foreground_package(&[(0, false, Some(0))], &pkgs).as_deref(),
            Some("com.game.one")
        );
        // top-app beats non-top-app even if oom_score_adj is higher
        assert_eq!(
            select_foreground_package(&[(0, false, Some(0)), (1, true, Some(0))], &pkgs).as_deref(),
            Some("com.game.two")
        );
        // Among top-app matches, lowest oom_score_adj wins
        assert_eq!(
            select_foreground_package(&[(0, true, Some(100)), (1, true, Some(0))], &pkgs).as_deref(),
            Some("com.game.two")
        );
        // Empty input safe
        assert_eq!(
            scan_packages_status(&[]),
            ProcCheckResult {
                alive: Vec::new(),
                foreground: None
            }
        );
    }

    #[test]
    fn test_thermal_zone_classifiers() {
        assert_eq!(classify_cpu_zone_priority("mtktscpu"), Some(0));
        assert_eq!(classify_cpu_zone_priority("cpu_big0"), Some(2));
        assert_eq!(classify_cpu_zone_priority("cpu_little"), Some(3));
        assert_eq!(classify_cpu_zone_priority("gpu_ts"), Some(5));
        assert_eq!(classify_cpu_zone_priority("mtktsbattery"), None);
        assert_eq!(classify_ap_zone_priority("mtktsAP"), Some(0));
        assert_eq!(classify_ap_zone_priority("vtskin-max"), Some(2));
    }
}
