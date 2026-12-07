use std::fs;
use std::path::{Path, PathBuf};
#[cfg(unix)]
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

#[cfg(unix)]
use crate::error::GameSpaceError;
use crate::error::Result;
#[cfg(unix)]
use crate::kernel::io::signal_cli_subcommand;
use crate::kernel::io::{
    ensure_secure_dir, is_package_process_alive, set_process_oom_score_adj, write_atomic_secure,
    ProcessIdentity,
};
use crate::kernel::power::PowerSafetyConfig;
use crate::kernel::snapshot::DEFAULT_AGATE_DIR;
use crate::kernel::KernelManager;

pub const HEARTBEAT_FILE: &str = "guard.heartbeat";
pub const STOP_FILE: &str = "guard.stop";
pub const PID_FILE: &str = "guard.pid";
pub const LOCK_FILE: &str = "guard.lock";

const SLEEP_SLICE_MS: u64 = 250;
const GUARD_SELF_OOM_SCORE_ADJ: i32 = -500;

#[cfg(unix)]
static GUARD_STOP_REQUESTED: AtomicBool = AtomicBool::new(false);

#[cfg(unix)]
extern "C" fn handle_guard_stop_signal(_sig: libc::c_int) {
    GUARD_STOP_REQUESTED.store(true, Ordering::SeqCst);
}

#[cfg(unix)]
fn install_guard_signal_handlers() {
    GUARD_STOP_REQUESTED.store(false, Ordering::SeqCst);
    unsafe {
        let mut act: libc::sigaction = std::mem::zeroed();
        act.sa_sigaction = handle_guard_stop_signal as *const () as usize;
        libc::sigemptyset(&mut act.sa_mask);
        act.sa_flags = 0;
        libc::sigaction(libc::SIGTERM, &act, std::ptr::null_mut());
        libc::sigaction(libc::SIGINT, &act, std::ptr::null_mut());
    }
}

#[cfg(not(unix))]
fn install_guard_signal_handlers() {}

fn is_signal_stop_requested() -> bool {
    #[cfg(unix)]
    {
        GUARD_STOP_REQUESTED.load(Ordering::Relaxed)
    }
    #[cfg(not(unix))]
    {
        false
    }
}

struct GuardLockGuard {
    #[cfg(unix)]
    fd: i32,
}

impl GuardLockGuard {
    fn try_acquire(lock_path: &Path) -> Result<Self> {
        #[cfg(unix)]
        {
            use std::ffi::CString;
            use std::os::unix::ffi::OsStrExt;

            let display = lock_path.to_string_lossy().into_owned();
            let c_path = CString::new(lock_path.as_os_str().as_bytes()).map_err(|_| {
                GameSpaceError::InvalidConfiguration(format!("Invalid lock path NUL: {}", display))
            })?;
            let fd = unsafe {
                libc::open(
                    c_path.as_ptr(),
                    libc::O_CREAT | libc::O_RDWR | libc::O_NOFOLLOW | libc::O_CLOEXEC,
                    0o600 as libc::c_uint,
                )
            };
            if fd < 0 {
                let err = std::io::Error::last_os_error();
                return Err(GameSpaceError::KernelIo(display, err));
            }
            let _ = unsafe { libc::fchmod(fd, 0o600 as libc::mode_t) };
            let rc = unsafe { libc::flock(fd, libc::LOCK_EX | libc::LOCK_NB) };
            if rc != 0 {
                let err = std::io::Error::last_os_error();
                unsafe {
                    libc::close(fd);
                }
                if err.raw_os_error() == Some(libc::EWOULDBLOCK) {
                    return Err(GameSpaceError::ExecutionFailed(format!(
                        "Another watchdog daemon already holds {}",
                        display
                    )));
                }
                return Err(GameSpaceError::KernelIo(display, err));
            }
            Ok(Self { fd })
        }
        #[cfg(not(unix))]
        {
            let _ = fs::OpenOptions::new()
                .create(true)
                .truncate(false)
                .write(true)
                .open(lock_path);
            Ok(Self {})
        }
    }
}

impl Drop for GuardLockGuard {
    fn drop(&mut self) {
        #[cfg(unix)]
        unsafe {
            libc::flock(self.fd, libc::LOCK_UN);
            libc::close(self.fd);
        }
    }
}

#[derive(Debug, Clone)]
pub struct GuardConfig {
    pub app_pid: Option<i32>,
    pub game_package: Option<String>,
    pub state_dir: PathBuf,
    pub battery_floor_percent: u8,
    pub battery_hysteresis_percent: u8,
    pub max_battery_temp_c: f32,
    pub max_soc_temp_c: f32,
    pub poll_interval_secs: u64,
    pub heartbeat_timeout_secs: u64,
    pub app_death_grace_secs: u64,
}

impl Default for GuardConfig {
    fn default() -> Self {
        Self {
            app_pid: None,
            game_package: None,
            state_dir: PathBuf::from(DEFAULT_AGATE_DIR),
            battery_floor_percent: 20,
            battery_hysteresis_percent: 5,
            max_battery_temp_c: 48.0,
            max_soc_temp_c: 85.0,
            poll_interval_secs: 5,
            heartbeat_timeout_secs: 25,
            app_death_grace_secs: 90,
        }
    }
}

fn next_flag_value(args: &[String], flag_idx: usize) -> Option<&str> {
    let val = args.get(flag_idx + 1)?.as_str();
    if val.starts_with("--") {
        None
    } else {
        Some(val)
    }
}

fn parse_floor_saturating(raw: &str) -> Option<u8> {
    raw.trim()
        .parse::<u32>()
        .ok()
        .map(|v| v.min(u8::MAX as u32) as u8)
}

impl GuardConfig {
    pub fn from_args(args: &[String]) -> Self {
        let mut cfg = Self::default();
        let mut i = 0;
        let mut pos_idx = 0;

        while i < args.len() {
            match args[i].as_str() {
                "--pid" => {
                    if let Some(raw) = next_flag_value(args, i) {
                        if let Ok(v) = raw.parse::<i32>() {
                            cfg.app_pid = Some(v);
                        }
                        i += 2;
                    } else {
                        i += 1;
                    }
                }
                "--floor" => {
                    if let Some(raw) = next_flag_value(args, i) {
                        if let Some(v) = parse_floor_saturating(raw) {
                            cfg.battery_floor_percent = v;
                        }
                        i += 2;
                    } else {
                        i += 1;
                    }
                }
                "--bat-max" => {
                    if let Some(raw) = next_flag_value(args, i) {
                        if let Ok(v) = raw.parse::<f32>() {
                            if v.is_finite() {
                                cfg.max_battery_temp_c = v;
                            }
                        }
                        i += 2;
                    } else {
                        i += 1;
                    }
                }
                "--soc-max" => {
                    if let Some(raw) = next_flag_value(args, i) {
                        if let Ok(v) = raw.parse::<f32>() {
                            if v.is_finite() {
                                cfg.max_soc_temp_c = v;
                            }
                        }
                        i += 2;
                    } else {
                        i += 1;
                    }
                }
                "--timeout" => {
                    if let Some(raw) = next_flag_value(args, i) {
                        if let Ok(v) = raw.parse::<u64>() {
                            cfg.heartbeat_timeout_secs = v;
                        }
                        i += 2;
                    } else {
                        i += 1;
                    }
                }
                "--game-pkg" => {
                    if let Some(pkg) = next_flag_value(args, i) {
                        let trimmed = pkg.trim();
                        if !trimmed.is_empty() {
                            cfg.game_package = Some(trimmed.to_string());
                        }
                        i += 2;
                    } else {
                        i += 1;
                    }
                }
                "--app-grace" => {
                    if let Some(raw) = next_flag_value(args, i) {
                        if let Ok(v) = raw.parse::<u64>() {
                            cfg.app_death_grace_secs = v;
                        }
                        i += 2;
                    } else {
                        i += 1;
                    }
                }
                arg if arg.starts_with('-') => {
                    log::debug!("Ignoring unknown watchdog flag: {}", arg);
                    i += 1;
                }
                arg => {
                    match pos_idx {
                        0 => {
                            if let Ok(v) = arg.parse::<i32>() {
                                cfg.app_pid = Some(v);
                            }
                        }
                        1 => {
                            if let Some(v) = parse_floor_saturating(arg) {
                                cfg.battery_floor_percent = v;
                            }
                        }
                        2 => {
                            if let Ok(v) = arg.parse::<f32>() {
                                if v.is_finite() {
                                    cfg.max_battery_temp_c = v;
                                }
                            }
                        }
                        3 => {
                            if let Ok(v) = arg.parse::<f32>() {
                                if v.is_finite() {
                                    cfg.max_soc_temp_c = v;
                                }
                            }
                        }
                        _ => {}
                    }
                    pos_idx += 1;
                    i += 1;
                }
            }
        }

        cfg
    }
}

pub struct WatchdogDaemon {
    config: GuardConfig,
    kernel: KernelManager,
}

impl WatchdogDaemon {
    pub fn new(mut config: GuardConfig) -> Self {
        config.app_pid = config.app_pid.filter(|&pid| pid > 1);
        config.battery_floor_percent = config.battery_floor_percent.clamp(10, 50);
        let bat = if config.max_battery_temp_c.is_finite() {
            config.max_battery_temp_c
        } else {
            48.0
        };
        let soc = if config.max_soc_temp_c.is_finite() {
            config.max_soc_temp_c
        } else {
            85.0
        };
        config.max_battery_temp_c = bat.clamp(45.0, 55.0);
        config.max_soc_temp_c = soc.clamp(78.0, 95.0);
        config.heartbeat_timeout_secs = config.heartbeat_timeout_secs.clamp(10, 120);
        config.app_death_grace_secs = config.app_death_grace_secs.clamp(15, 300);

        let mut kernel = KernelManager::with_state_dir(&config.state_dir);
        kernel.power = crate::kernel::power::PowerController::with_state_dir(
            PowerSafetyConfig {
                floor_percent: config.battery_floor_percent,
                hysteresis_percent: config.battery_hysteresis_percent,
                max_battery_temp_c: config.max_battery_temp_c,
            },
            &config.state_dir,
        );
        Self { config, kernel }
    }

    pub fn config(&self) -> &GuardConfig {
        &self.config
    }

    pub fn heartbeat_path(dir: &Path) -> PathBuf {
        dir.join(HEARTBEAT_FILE)
    }

    pub fn stop_path(dir: &Path) -> PathBuf {
        dir.join(STOP_FILE)
    }

    pub fn pid_path(dir: &Path) -> PathBuf {
        dir.join(PID_FILE)
    }

    pub fn lock_path(dir: &Path) -> PathBuf {
        dir.join(LOCK_FILE)
    }

    pub fn touch_heartbeat(dir: &Path) -> Result<()> {
        ensure_secure_dir(dir)?;
        let path = Self::heartbeat_path(dir);
        let now = current_epoch_secs();
        write_atomic_secure(&path, &format!("{}\n", now), 0o600)?;
        Ok(())
    }

    pub fn request_stop(dir: &Path) -> Result<()> {
        ensure_secure_dir(dir)?;
        let path = Self::stop_path(dir);
        write_atomic_secure(&path, "1\n", 0o600)?;
        Ok(())
    }

    fn sleep_interruptible(duration: Duration, stop_path: &Path) {
        let deadline = Instant::now() + duration;
        let slice = Duration::from_millis(SLEEP_SLICE_MS);
        loop {
            if is_signal_stop_requested() || stop_path.exists() {
                break;
            }
            let now = Instant::now();
            if now >= deadline {
                break;
            }
            thread::sleep((deadline - now).min(slice));
        }
    }

    pub fn run(&mut self) -> Result<()> {
        self.run_with_start_epoch(current_epoch_secs())
    }

    fn run_with_start_epoch(&mut self, started_epoch: u64) -> Result<()> {
        ensure_secure_dir(&self.config.state_dir)?;
        let lock_path = Self::lock_path(&self.config.state_dir);
        // Acquire exclusive non-blocking lock BEFORE touching guard.stop or guard.pid
        // so a concurrently spawned daemon can never delete an active daemon's stop file.
        let _lock_guard = GuardLockGuard::try_acquire(&lock_path)?;

        install_guard_signal_handlers();

        let stop_path = Self::stop_path(&self.config.state_dir);
        let pid_path = Self::pid_path(&self.config.state_dir);
        let _ = fs::remove_file(&stop_path);

        let my_pid = std::process::id();
        let _ = set_process_oom_score_adj(my_pid as i32, GUARD_SELF_OOM_SCORE_ADJ);
        let _ = write_atomic_secure(&pid_path, &format!("{}\n", my_pid), 0o600);

        let app_identity = self.config.app_pid.and_then(ProcessIdentity::capture);

        log::info!(
            "Watchdog daemon started (pid={}, app_pid={:?}, floor={}%, bat_max={:.1}C, soc_max={:.1}C, hb_timeout={}s)",
            my_pid,
            self.config.app_pid,
            self.config.battery_floor_percent,
            self.config.max_battery_temp_c,
            self.config.max_soc_temp_c,
            self.config.heartbeat_timeout_secs
        );

        let poll_dur = Duration::from_secs(self.config.poll_interval_secs.max(1));
        let mut app_vanished_since: Option<u64> = None;

        loop {
            if is_signal_stop_requested() {
                log::info!("Termination signal received; exiting watchdog cleanly");
                break;
            }
            if stop_path.exists() {
                log::info!("Stop file detected; exiting watchdog cleanly");
                let _ = fs::remove_file(&stop_path);
                let _ = fs::remove_file(Self::heartbeat_path(&self.config.state_dir));
                break;
            }

            let now = current_epoch_secs();
            let mut in_restart_grace = false;
            if let Some(pid) = self.config.app_pid {
                let same_app_alive = app_identity
                    .as_ref()
                    .is_some_and(ProcessIdentity::is_same_process_alive);
                if same_app_alive {
                    app_vanished_since = None;
                    let _ = set_process_oom_score_adj(pid, 50);
                } else {
                    let game_alive = self
                        .config
                        .game_package
                        .as_deref()
                        .map(is_package_process_alive)
                        .unwrap_or(false);
                    if game_alive {
                        let vanished_at = *app_vanished_since.get_or_insert(now);
                        let vanished_elapsed = now.saturating_sub(vanished_at);
                        if vanished_elapsed >= self.config.app_death_grace_secs {
                            log::warn!(
                                "App PID {} vanished for {}s >= grace {}s; executing emergency stock revert",
                                pid,
                                vanished_elapsed,
                                self.config.app_death_grace_secs
                            );
                            self.emergency_revert();
                            break;
                        }
                        if vanished_elapsed == 0 {
                            log::warn!(
                                "App PID {} vanished while game alive; holding tuning for {}s restart grace",
                                pid,
                                self.config.app_death_grace_secs
                            );
                        }
                        in_restart_grace = true;
                    } else {
                        log::warn!("App PID {} vanished; executing emergency stock revert", pid);
                        self.emergency_revert();
                        break;
                    }
                }
            }

            if !in_restart_grace {
                if let Some(age) = self.heartbeat_age_secs(now, started_epoch) {
                    if age > self.config.heartbeat_timeout_secs {
                        log::warn!(
                            "Heartbeat stale ({}s > {}s); executing emergency stock revert",
                            age,
                            self.config.heartbeat_timeout_secs
                        );
                        self.emergency_revert();
                        break;
                    }
                }
            }

            if let Err(e) = self.kernel.power.tick_safety_monitor() {
                log::debug!("Power tick skipped/unavailable: {}", e);
            }

            if let Some(soc_temp) = self.kernel.read_max_soc_temp_c() {
                if soc_temp >= self.config.max_soc_temp_c {
                    log::warn!(
                        "CRITICAL SoC THERMAL TRIP: {:.1}C >= {:.1}C; restoring stock kernel defaults",
                        soc_temp,
                        self.config.max_soc_temp_c
                    );
                    self.emergency_revert();
                    break;
                }
            }

            if let Ok(bat_temp) = self.kernel.power.read_battery_temperature() {
                if bat_temp >= self.config.max_battery_temp_c {
                    log::warn!(
                        "CRITICAL BATTERY THERMAL TRIP: {:.1}C >= {:.1}C; restoring stock kernel defaults",
                        bat_temp,
                        self.config.max_battery_temp_c
                    );
                    self.emergency_revert();
                    break;
                }
            }

            Self::sleep_interruptible(poll_dur, &stop_path);
        }

        if fs::read_to_string(&pid_path)
            .ok()
            .and_then(|s| s.trim().parse::<u32>().ok())
            == Some(my_pid)
        {
            let _ = fs::remove_file(&pid_path);
        }
        Ok(())
    }

    pub fn evaluate_heartbeat_age_secs(hb_path: &Path, now_mono: u64, started_mono: u64) -> u64 {
        let since_start = now_mono.saturating_sub(started_mono);
        if let Ok(raw) = fs::read_to_string(hb_path) {
            if let Ok(last_beat) = raw.trim().parse::<u64>() {
                if last_beat <= now_mono.saturating_add(2) {
                    let effective_beat = last_beat.max(started_mono);
                    return now_mono.saturating_sub(effective_beat);
                }
            }
            if let Ok(meta) = fs::metadata(hb_path) {
                if let Ok(modified) = meta.modified() {
                    if let Ok(elapsed) = SystemTime::now().duration_since(modified) {
                        return elapsed.as_secs().min(since_start);
                    }
                }
            }
        }
        since_start
    }

    fn heartbeat_age_secs(&self, now_mono: u64, started_mono: u64) -> Option<u64> {
        let hb_path = Self::heartbeat_path(&self.config.state_dir);
        Some(Self::evaluate_heartbeat_age_secs(
            &hb_path,
            now_mono,
            started_mono,
        ))
    }

    fn emergency_revert(&mut self) {
        #[cfg(unix)]
        {
            let killed = signal_cli_subcommand("uinput-daemon", libc::SIGTERM);
            if killed > 0 {
                thread::sleep(Duration::from_millis(150));
                signal_cli_subcommand("uinput-daemon", libc::SIGKILL);
            }
        }
        if let Err(e) = self.kernel.restore_default_mode() {
            log::error!("Emergency restore finished with warning: {}", e);
        } else {
            log::info!("Emergency stock kernel revert completed");
        }
        let hb_path = Self::heartbeat_path(&self.config.state_dir);
        let _ = fs::remove_file(&hb_path);
    }
}

pub fn current_epoch_secs() -> u64 {
    #[cfg(any(target_os = "linux", target_os = "android"))]
    {
        let mut ts = libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        };
        let rc = unsafe { libc::clock_gettime(libc::CLOCK_BOOTTIME, &mut ts) };
        if rc == 0 && ts.tv_sec >= 0 {
            return (ts.tv_sec as u64).max(1);
        }
        let rc_mono = unsafe { libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut ts) };
        if rc_mono == 0 && ts.tv_sec >= 0 {
            return (ts.tv_sec as u64).max(1);
        }
    }
    #[cfg(all(unix, not(any(target_os = "linux", target_os = "android"))))]
    {
        let mut ts = libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        };
        let rc = unsafe { libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut ts) };
        if rc == 0 && ts.tv_sec >= 0 {
            return (ts.tv_sec as u64).max(1);
        }
    }
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs().max(1))
        .unwrap_or(1)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicU64, Ordering};

    static SEQ: AtomicU64 = AtomicU64::new(0);

    fn temp_guard_dir(tag: &str) -> PathBuf {
        let dir = std::env::temp_dir().join(format!(
            "gamespace_guard_unit_{}_{}_{}",
            tag,
            std::process::id(),
            SEQ.fetch_add(1, Ordering::Relaxed)
        ));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn test_watchdog_run_stops_cleanly_on_stop_file_and_cleans_pid() {
        let dir = temp_guard_dir("stop_file");
        let dir_for_thread = dir.clone();
        let handle = thread::spawn(move || {
            let mut daemon = WatchdogDaemon::new(GuardConfig {
                state_dir: dir_for_thread,
                poll_interval_secs: 5,
                heartbeat_timeout_secs: 30,
                ..Default::default()
            });
            daemon.run().unwrap();
        });

        let pid_path = WatchdogDaemon::pid_path(&dir);
        let wait_deadline = Instant::now() + Duration::from_secs(3);
        while !pid_path.exists() && Instant::now() < wait_deadline {
            thread::sleep(Duration::from_millis(20));
        }
        assert!(pid_path.exists(), "guard.pid should be written on startup");

        let started_stop = Instant::now();
        WatchdogDaemon::request_stop(&dir).unwrap();
        handle.join().unwrap();

        assert!(
            started_stop.elapsed() < Duration::from_secs(2),
            "sliced sleep should wake well before 5s poll_interval_secs"
        );
        assert!(!pid_path.exists(), "guard.pid must be cleaned up on exit");
        assert!(
            !WatchdogDaemon::stop_path(&dir).exists(),
            "guard.stop should be removed after clean exit"
        );

        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn test_watchdog_run_reverts_on_stale_heartbeat_and_removes_pid() {
        let dir = temp_guard_dir("hb_timeout");
        let km = KernelManager::with_state_dir(&dir);
        km.mark_tuning_active(true);
        km.mark_thermal_bypass_active(true);
        assert!(km.is_tuning_active());

        let mut daemon = WatchdogDaemon::new(GuardConfig {
            state_dir: dir.clone(),
            heartbeat_timeout_secs: 10,
            poll_interval_secs: 1,
            ..Default::default()
        });
        let stale_start = current_epoch_secs().saturating_sub(30);
        daemon.run_with_start_epoch(stale_start).unwrap();

        assert!(
            !km.is_tuning_active(),
            "emergency_revert must clear tuning.active on heartbeat timeout"
        );
        assert!(!km.is_thermal_bypass_active());
        assert!(!WatchdogDaemon::pid_path(&dir).exists());

        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn test_watchdog_run_reverts_when_app_pid_missing_without_game() {
        let dir = temp_guard_dir("missing_pid");
        let km = KernelManager::with_state_dir(&dir);
        km.mark_tuning_active(true);

        let mut daemon = WatchdogDaemon::new(GuardConfig {
            app_pid: Some(i32::MAX - 1),
            state_dir: dir.clone(),
            heartbeat_timeout_secs: 60,
            poll_interval_secs: 5,
            ..Default::default()
        });
        daemon.run().unwrap();

        assert!(!km.is_tuning_active());
        assert!(!WatchdogDaemon::pid_path(&dir).exists());

        let _ = fs::remove_dir_all(dir);
    }
}
