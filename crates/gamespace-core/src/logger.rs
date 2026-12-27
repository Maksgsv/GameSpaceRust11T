use std::collections::VecDeque;
use std::fs::{self, OpenOptions};
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

pub const LIVE_LOG_FILE: &str = "gamespace_live.log";
pub const LIVE_LOG_BACKUP_FILE: &str = "gamespace_live.log.1";
pub const MAX_LOG_BYTES: u64 = 512 * 1024;

#[derive(Debug, Clone, Copy)]
pub struct CivilDateTime {
    pub year: i32,
    pub month: u32,
    pub day: u32,
    pub hour: u32,
    pub minute: u32,
    pub second: u32,
    pub millis: u32,
}

pub fn now_civil_datetime() -> CivilDateTime {
    let dur = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default();
    let total_secs = dur.as_secs() as i64;
    let millis = dur.subsec_millis();

    #[cfg(unix)]
    {
        let t = total_secs as libc::time_t;
        let mut tm: libc::tm = unsafe { std::mem::zeroed() };
        let ptr = unsafe { libc::localtime_r(&t, &mut tm) };
        if !ptr.is_null() {
            return CivilDateTime {
                year: tm.tm_year + 1900,
                month: (tm.tm_mon + 1) as u32,
                day: tm.tm_mday as u32,
                hour: tm.tm_hour as u32,
                minute: tm.tm_min as u32,
                second: tm.tm_sec as u32,
                millis,
            };
        }
    }

    // Howard Hinnant UTC civil-from-days fallback (Windows & fallback)
    let days = total_secs.div_euclid(86_400);
    let rem = total_secs.rem_euclid(86_400) as u32;
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    let year = (y + if m <= 2 { 1 } else { 0 }) as i32;
    CivilDateTime {
        year,
        month: m,
        day: d,
        hour: rem / 3600,
        minute: (rem % 3600) / 60,
        second: rem % 60,
        millis,
    }
}

pub fn format_log_timestamp() -> String {
    let dt = now_civil_datetime();
    format!(
        "{:02}-{:02} {:02}:{:02}:{:02}.{:03}",
        dt.month, dt.day, dt.hour, dt.minute, dt.second, dt.millis
    )
}

pub fn format_file_timestamp() -> String {
    let dt = now_civil_datetime();
    format!(
        "{:04}{:02}{:02}_{:02}{:02}{:02}",
        dt.year, dt.month, dt.day, dt.hour, dt.minute, dt.second
    )
}

pub fn format_file_timestamp_ms() -> String {
    let dt = now_civil_datetime();
    format!(
        "{:04}{:02}{:02}_{:02}{:02}{:02}_{:03}",
        dt.year, dt.month, dt.day, dt.hour, dt.minute, dt.second, dt.millis
    )
}

pub struct LiveLogger {
    dir: Mutex<Option<PathBuf>>,
    io_lock: Mutex<()>,
    enabled: AtomicBool,
    revision: AtomicU64,
}

impl Default for LiveLogger {
    fn default() -> Self {
        Self::new()
    }
}

impl LiveLogger {
    pub fn new() -> Self {
        Self {
            dir: Mutex::new(None),
            io_lock: Mutex::new(()),
            enabled: AtomicBool::new(true),
            revision: AtomicU64::new(0),
        }
    }

    pub fn init(&self, log_dir: PathBuf, enabled: bool) {
        let _ = fs::create_dir_all(&log_dir);
        *self.dir.lock().unwrap_or_else(|e| e.into_inner()) = Some(log_dir);
        self.enabled.store(enabled, Ordering::Relaxed);
    }

    pub fn is_enabled(&self) -> bool {
        self.enabled.load(Ordering::Relaxed)
    }

    pub fn set_enabled(&self, enabled: bool) {
        self.enabled.store(enabled, Ordering::Relaxed);
        self.revision.fetch_add(1, Ordering::Relaxed);
    }

    pub fn revision(&self) -> u64 {
        self.revision.load(Ordering::Relaxed)
    }

    pub fn log_dir(&self) -> Option<PathBuf> {
        self.dir.lock().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn append(&self, level: &str, tag: &str, msg: &str, force: bool) {
        if !force && !self.is_enabled() {
            return;
        }
        let Some(dir) = self.log_dir() else {
            return;
        };
        let _guard = self.io_lock.lock().unwrap_or_else(|e| e.into_inner());
        let _ = fs::create_dir_all(&dir);
        let active = dir.join(LIVE_LOG_FILE);
        if fs::metadata(&active)
            .map(|m| m.len() >= MAX_LOG_BYTES)
            .unwrap_or(false)
        {
            let backup = dir.join(LIVE_LOG_BACKUP_FILE);
            let _ = fs::remove_file(&backup);
            let _ = fs::rename(&active, &backup);
        }
        if let Ok(mut f) = OpenOptions::new().create(true).append(true).open(&active) {
            let line = format!("{} {}/{}: {}\n", format_log_timestamp(), level, tag, msg);
            let _ = f.write_all(line.as_bytes());
            let _ = f.flush();
            self.revision.fetch_add(1, Ordering::Relaxed);
        }
    }

    pub fn read_tail(&self, max_lines: usize) -> Vec<String> {
        let cap = max_lines.clamp(1, 200);
        let Some(dir) = self.log_dir() else {
            return Vec::new();
        };
        let _guard = self.io_lock.lock().unwrap_or_else(|e| e.into_inner());
        let active = dir.join(LIVE_LOG_FILE);
        let Ok(file) = fs::File::open(&active) else {
            return Vec::new();
        };
        let reader = BufReader::new(file);
        let mut ring: VecDeque<String> = VecDeque::with_capacity(cap);
        for line in reader.lines().map_while(Result::ok) {
            if ring.len() == cap {
                ring.pop_front();
            }
            ring.push_back(line);
        }
        ring.into_iter().collect()
    }

    pub fn total_bytes(&self) -> u64 {
        let Some(dir) = self.log_dir() else {
            return 0;
        };
        let _guard = self.io_lock.lock().unwrap_or_else(|e| e.into_inner());
        let Ok(entries) = fs::read_dir(&dir) else {
            return 0;
        };
        entries
            .flatten()
            .filter_map(|e| e.metadata().ok())
            .filter(|m| m.is_file())
            .map(|m| m.len())
            .sum()
    }

    pub fn clear_logs(&self) {
        let Some(dir) = self.log_dir() else {
            return;
        };
        let _guard = self.io_lock.lock().unwrap_or_else(|e| e.into_inner());
        if let Ok(entries) = fs::read_dir(&dir) {
            for e in entries.flatten() {
                if e.path().is_file() {
                    let _ = fs::remove_file(e.path());
                }
            }
        }
        self.revision.fetch_add(1, Ordering::Relaxed);
    }

    pub fn write_crash(&self, header: &str, stacktrace: &str) -> Option<PathBuf> {
        let dir = self.log_dir()?;
        let _guard = self.io_lock.lock().unwrap_or_else(|e| e.into_inner());
        let _ = fs::create_dir_all(&dir);
        let ts = format_file_timestamp();
        let crash_path = dir.join(format!("crash_{}.log", ts));
        let content = format!("{}\n\n{}\n", header.trim_end(), stacktrace);
        let _ = fs::write(&crash_path, content);

        let active = dir.join(LIVE_LOG_FILE);
        if let Ok(mut f) = OpenOptions::new().create(true).append(true).open(&active) {
            let first_line = stacktrace.lines().next().unwrap_or("Uncaught exception");
            let line = format!(
                "{} E/Uncaught: {} (saved to {})\n",
                format_log_timestamp(),
                first_line,
                crash_path
                    .file_name()
                    .and_then(|n| n.to_str())
                    .unwrap_or("crash.log")
            );
            let _ = f.write_all(line.as_bytes());
            let _ = f.flush();
        }
        self.revision.fetch_add(1, Ordering::Relaxed);
        Some(crash_path)
    }

    pub fn write_capture_bundle(&self, body: &str) -> Option<PathBuf> {
        let dir = self.log_dir()?;
        let _guard = self.io_lock.lock().unwrap_or_else(|e| e.into_inner());
        let _ = fs::create_dir_all(&dir);
        let path = dir.join(format!("capture_{}.log", format_file_timestamp()));
        fs::write(&path, body).ok()?;
        self.revision.fetch_add(1, Ordering::Relaxed);
        Some(path)
    }

    pub fn active_log_path(&self) -> Option<PathBuf> {
        self.log_dir().map(|d| d.join(LIVE_LOG_FILE))
    }

    pub fn exit_reason_name(reason: i32) -> String {
        match reason {
            1 => "EXIT_SELF".to_string(),
            2 => "SIGNALED".to_string(),
            3 => "LOW_MEMORY".to_string(),
            4 => "CRASH".to_string(),
            5 => "CRASH_NATIVE".to_string(),
            6 => "ANR".to_string(),
            7 => "INITIALIZATION_FAILURE".to_string(),
            8 => "PERMISSION_CHANGE".to_string(),
            9 => "EXCESSIVE_RESOURCE_USAGE".to_string(),
            10 => "USER_REQUESTED".to_string(),
            11 => "USER_STOPPED".to_string(),
            12 => "DEPENDENCY_DIED".to_string(),
            13 => "OTHER".to_string(),
            14 => "FREEZER".to_string(),
            15 => "PACKAGE_STATE_CHANGE".to_string(),
            16 => "PACKAGE_UPDATED".to_string(),
            other => format!("REASON_{}", other),
        }
    }
}

pub fn unique_test_dir(prefix: &str) -> PathBuf {
    static SEQ: AtomicU64 = AtomicU64::new(0);
    let p = std::env::temp_dir().join(format!(
        "{}_{}_{}",
        prefix,
        std::process::id(),
        SEQ.fetch_add(1, Ordering::Relaxed)
    ));
    let _ = fs::remove_dir_all(&p);
    let _ = fs::create_dir_all(&p);
    p
}

pub fn file_size(path: &Path) -> u64 {
    fs::metadata(path).map(|m| m.len()).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn logger_rotates_reads_tail_writes_crash_and_clears() {
        let dir = unique_test_dir("agate_log_test");
        let logger = LiveLogger::new();
        logger.init(dir.clone(), true);

        for i in 1..=25 {
            logger.append("I", "Test", &format!("entry {}", i), false);
        }
        let tail = logger.read_tail(5);
        assert_eq!(tail.len(), 5);
        assert!(tail[0].contains("entry 21"));
        assert!(tail[4].contains("entry 25"));

        // Force rotation by exceeding 512 KiB
        let big_payload = "x".repeat(MAX_LOG_BYTES as usize + 64);
        fs::write(dir.join(LIVE_LOG_FILE), big_payload).unwrap();
        logger.append("W", "Rotate", "after rotation", false);
        assert!(dir.join(LIVE_LOG_BACKUP_FILE).is_file());
        let after_rot = logger.read_tail(5);
        assert_eq!(after_rot.len(), 1);
        assert!(after_rot[0].contains("after rotation"));

        let crash = logger.write_crash("time=now pid=1", "RuntimeException: boom").unwrap();
        assert!(crash.is_file());
        assert!(logger.total_bytes() > 0);

        let bundle = logger.write_capture_bundle("=== CAPTURE ===\n").unwrap();
        assert!(bundle.is_file());

        logger.clear_logs();
        assert_eq!(logger.total_bytes(), 0);
        assert!(logger.read_tail(10).is_empty());

        assert_eq!(LiveLogger::exit_reason_name(14), "FREEZER");
        assert_eq!(LiveLogger::exit_reason_name(99), "REASON_99");

        let _ = fs::remove_dir_all(dir);
    }
}
