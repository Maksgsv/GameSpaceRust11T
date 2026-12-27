use std::io::{BufRead, BufReader, Write};
use std::process::{Child, ChildStdin, Command, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{mpsc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

pub const LEGACY_SERVICE_CLASS: &str = "com.agate.gamebooster.service.GameDetectorService";
pub const DEFAULT_SHELL_TIMEOUT_SECS: u64 = 10;
pub const PER_USER_RANGE: i32 = 100_000;

static CMD_SEQ: AtomicU64 = AtomicU64::new(1);

pub fn quote_shell_arg(arg: &str) -> String {
    let mut out = String::with_capacity(arg.len() + 2);
    out.push('\'');
    for ch in arg.chars() {
        if ch == '\0' {
            continue;
        }
        if ch == '\'' {
            out.push_str("'\"'\"'");
        } else {
            out.push(ch);
        }
    }
    out.push('\'');
    out
}

pub fn resolve_current_user_id(uid: i32) -> i32 {
    if uid >= 0 {
        uid / PER_USER_RANGE
    } else {
        0
    }
}

pub fn build_usage_monitor_setup_command(package_name: &str, user_id: i32) -> String {
    let trimmed = package_name.trim();
    let safe_pkg = if trimmed.is_empty() {
        "com.agate.gamebooster"
    } else {
        trimmed
    };
    let safe_user_id = user_id.max(0);
    let q_pkg = quote_shell_arg(safe_pkg);
    let legacy_svc = format!("{}/{}", safe_pkg, LEGACY_SERVICE_CLASS);
    let q_legacy_svc = quote_shell_arg(&legacy_svc);

    format!(
        "pkill -f 'agate_watchdog\\.sh' 2>/dev/null || true\n\
rm -f /data/adb/agate/agate_watchdog.sh /data/adb/service.d/agate_watchdog.sh /data/local/tmp/agate_watchdog.sh 2>/dev/null\n\
\n\
LEGACY_SVC={q_legacy_svc}\n\
CUR=$(settings --user {safe_user_id} get secure enabled_accessibility_services 2>/dev/null)\n\
case \":$CUR:\" in\n\
    *:\"$LEGACY_SVC\":*)\n\
        KEPT=\"\"\n\
        OLD_IFS=\"$IFS\"\n\
        set -f\n\
        IFS=\":\"\n\
        for svc in $CUR; do\n\
            if [ -n \"$svc\" ] && [ \"$svc\" != \"null\" ] && [ \"$svc\" != \"$LEGACY_SVC\" ]; then\n\
                if [ -z \"$KEPT\" ]; then\n\
                    KEPT=\"$svc\"\n\
                else\n\
                    KEPT=\"$KEPT:$svc\"\n\
                fi\n\
            fi\n\
        done\n\
        IFS=\"$OLD_IFS\"\n\
        set +f\n\
        if [ -n \"$KEPT\" ]; then\n\
            settings --user {safe_user_id} put secure enabled_accessibility_services \"$KEPT\"\n\
        else\n\
            settings --user {safe_user_id} put secure enabled_accessibility_services \"\"\n\
            settings --user {safe_user_id} put secure accessibility_enabled 0\n\
        fi\n\
        ;;\n\
esac\n\
\n\
CORE_OK=0\n\
cmd appops set --user {safe_user_id} {q_pkg} GET_USAGE_STATS allow 2>/dev/null || CORE_OK=1\n\
cmd appops set --user {safe_user_id} {q_pkg} SYSTEM_ALERT_WINDOW allow 2>/dev/null || CORE_OK=1\n\
cmd appops set --user {safe_user_id} {q_pkg} RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true\n\
dumpsys deviceidle whitelist +{q_pkg} >/dev/null 2>&1 || true\n\
pm grant --user {safe_user_id} {q_pkg} android.permission.POST_NOTIFICATIONS 2>/dev/null || true\n\
[ \"$CORE_OK\" -eq 0 ]"
    )
}

#[derive(Debug, Clone)]
pub struct ShellExecResult {
    pub success: bool,
    pub exit_code: i32,
    pub stdout: Vec<String>,
    pub stderr: Vec<String>,
}

impl Default for ShellExecResult {
    fn default() -> Self {
        Self {
            success: false,
            exit_code: -1,
            stdout: Vec::new(),
            stderr: Vec::new(),
        }
    }
}

impl ShellExecResult {
    pub fn merged(&self) -> Vec<String> {
        if self.stderr.is_empty() {
            return self.stdout.clone();
        }
        let mut out = Vec::with_capacity(self.stdout.len() + self.stderr.len());
        out.extend(self.stdout.iter().cloned());
        out.extend(self.stderr.iter().cloned());
        out
    }
}

pub trait CommandRunner: Send + Sync {
    fn is_root_granted(&self) -> bool;
    fn run_command(&self, command: &str) -> ShellExecResult;

    fn execute(&self, command: &str) -> bool {
        if !self.is_root_granted() {
            return false;
        }
        self.run_command(command).success
    }

    fn read_command(&self, command: &str) -> String {
        if !self.is_root_granted() {
            return String::new();
        }
        self.run_command(command)
            .stdout
            .first()
            .map(|s| s.trim().to_string())
            .unwrap_or_default()
    }

    fn execute_and_get_output(&self, command: &str) -> Vec<String> {
        if !self.is_root_granted() {
            return Vec::new();
        }
        self.run_command(command).stdout
    }

    fn execute_merged(&self, command: &str) -> Vec<String> {
        if !self.is_root_granted() {
            return Vec::new();
        }
        self.run_command(command).merged()
    }
}

pub fn should_probe_next_su_path(err_kind: std::io::ErrorKind) -> bool {
    matches!(
        err_kind,
        std::io::ErrorKind::NotFound | std::io::ErrorKind::PermissionDenied
    )
}

struct LiveShell {
    child: Child,
    stdin: ChildStdin,
    stdout_rx: mpsc::Receiver<Option<String>>,
    stderr_rx: mpsc::Receiver<Option<String>>,
    is_root: bool,
}

impl LiveShell {
    fn spawn(program: &str, args: &[&str], timeout: Duration) -> Result<Self, (bool, String)> {
        let mut cmd = Command::new(program);
        cmd.args(args)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped());
        #[cfg(unix)]
        {
            use std::os::unix::process::CommandExt;
            cmd.process_group(0);
        }
        let mut child = cmd.spawn().map_err(|e| {
            let can_fallback = should_probe_next_su_path(e.kind());
            (can_fallback, format!("spawn {} failed: {}", program, e))
        })?;

        let stdin = child
            .stdin
            .take()
            .ok_or_else(|| (false, "shell missing stdin".to_string()))?;
        let stdout = child
            .stdout
            .take()
            .ok_or_else(|| (false, "shell missing stdout".to_string()))?;
        let stderr = child
            .stderr
            .take()
            .ok_or_else(|| (false, "shell missing stderr".to_string()))?;

        let (out_tx, stdout_rx) = mpsc::channel();
        thread::Builder::new()
            .name("AgateShell-Out".to_string())
            .spawn(move || {
                let mut reader = BufReader::new(stdout);
                let mut raw = Vec::new();
                loop {
                    raw.clear();
                    match reader.read_until(b'\n', &mut raw) {
                        Ok(0) => {
                            let _ = out_tx.send(None);
                            break;
                        }
                        Ok(_) => {
                            while matches!(raw.last(), Some(b'\n' | b'\r')) {
                                raw.pop();
                            }
                            let trimmed = String::from_utf8_lossy(&raw).into_owned();
                            if out_tx.send(Some(trimmed)).is_err() {
                                break;
                            }
                        }
                        Err(_) => {
                            let _ = out_tx.send(None);
                            break;
                        }
                    }
                }
            })
            .map_err(|e| (false, format!("spawn stdout reader: {e}")))?;

        let (err_tx, stderr_rx) = mpsc::channel();
        thread::Builder::new()
            .name("AgateShell-Err".to_string())
            .spawn(move || {
                let mut reader = BufReader::new(stderr);
                let mut raw = Vec::new();
                loop {
                    raw.clear();
                    match reader.read_until(b'\n', &mut raw) {
                        Ok(0) => {
                            let _ = err_tx.send(None);
                            break;
                        }
                        Ok(_) => {
                            while matches!(raw.last(), Some(b'\n' | b'\r')) {
                                raw.pop();
                            }
                            let trimmed = String::from_utf8_lossy(&raw).into_owned();
                            if err_tx.send(Some(trimmed)).is_err() {
                                break;
                            }
                        }
                        Err(_) => {
                            let _ = err_tx.send(None);
                            break;
                        }
                    }
                }
            })
            .map_err(|e| (false, format!("spawn stderr reader: {e}")))?;

        let mut shell = Self {
            child,
            stdin,
            stdout_rx,
            stderr_rx,
            is_root: false,
        };
        let probe = shell.exec_framed("id -u", timeout).map_err(|e| (false, e))?;
        let uid_str = probe.stdout.first().map(|s| s.trim()).unwrap_or("");
        shell.is_root = probe.success && uid_str == "0";
        Ok(shell)
    }

    fn generate_nonce_hex(seq: u64) -> String {
        #[cfg(unix)]
        {
            if let Ok(mut f) = std::fs::File::open("/dev/urandom") {
                use std::io::Read;
                let mut bytes = [0u8; 16];
                if f.read_exact(&mut bytes).is_ok() {
                    return bytes.iter().map(|b| format!("{b:02x}")).collect();
                }
            }
        }
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        let pid = u128::from(std::process::id());
        let mix = nanos ^ (pid << 64) ^ (u128::from(seq).wrapping_mul(0x9e37_79b9_7f4a_7c15));
        format!("{mix:032x}")
    }

    fn exec_framed(&mut self, command: &str, timeout: Duration) -> Result<ShellExecResult, String> {
        let seq = CMD_SEQ.fetch_add(1, Ordering::Relaxed);
        let nonce = Self::generate_nonce_hex(seq);
        let out_marker = format!("__AGATE_OUT_{nonce}_{seq}_RC:");
        let err_marker = format!("__AGATE_ERR_{nonce}_{seq}__");
        let sanitized_cmd = if command.contains('\0') {
            std::borrow::Cow::Owned(command.replace('\0', ""))
        } else {
            std::borrow::Cow::Borrowed(command)
        };
        let payload = format!(
            "{}\n__agate_rc=$?\necho \"{}${{__agate_rc}}\"\necho \"{}\" >&2\n",
            sanitized_cmd, out_marker, err_marker
        );
        self.stdin
            .write_all(payload.as_bytes())
            .and_then(|_| self.stdin.flush())
            .map_err(|e| format!("shell stdin write failed: {e}"))?;

        let deadline = Instant::now() + timeout;
        let mut stdout = Vec::new();
        let mut exit_code: Option<i32> = None;

        while exit_code.is_none() {
            let now = Instant::now();
            if now >= deadline {
                return Err("shell stdout timed out".to_string());
            }
            let wait = (deadline - now).min(Duration::from_millis(200));
            match self.stdout_rx.recv_timeout(wait) {
                Ok(Some(line)) => {
                    if let Some((prefix, rc)) = parse_stdout_sentinel(&line, &out_marker) {
                        if !prefix.is_empty() {
                            stdout.push(prefix.to_string());
                        }
                        exit_code = Some(rc);
                    } else {
                        stdout.push(line);
                    }
                }
                Ok(None) => return Err("shell stdout EOF".to_string()),
                Err(mpsc::RecvTimeoutError::Timeout) => {}
                Err(mpsc::RecvTimeoutError::Disconnected) => {
                    return Err("shell stdout channel closed".to_string());
                }
            }
        }

        let mut stderr = Vec::new();
        let mut err_done = false;
        while !err_done {
            let now = Instant::now();
            if now >= deadline {
                return Err("shell stderr timed out".to_string());
            }
            let wait = (deadline - now).min(Duration::from_millis(200));
            match self.stderr_rx.recv_timeout(wait) {
                Ok(Some(line)) => {
                    if let Some(prefix) = parse_stderr_sentinel(&line, &err_marker) {
                        if !prefix.is_empty() {
                            stderr.push(prefix.to_string());
                        }
                        err_done = true;
                    } else {
                        stderr.push(line);
                    }
                }
                Ok(None) => return Err("shell stderr EOF".to_string()),
                Err(mpsc::RecvTimeoutError::Timeout) => {}
                Err(mpsc::RecvTimeoutError::Disconnected) => {
                    return Err("shell stderr channel closed".to_string());
                }
            }
        }

        let code = exit_code.unwrap_or(1);
        Ok(ShellExecResult {
            success: code == 0,
            exit_code: code,
            stdout,
            stderr,
        })
    }

    fn kill_and_reap(mut self) {
        drop(self.stdin);
        #[cfg(unix)]
        {
            let pgid = self.child.id() as libc::pid_t;
            if pgid > 1 {
                // SAFETY: sending SIGKILL to our dedicated child process group created via process_group(0).
                unsafe {
                    libc::kill(-pgid, libc::SIGKILL);
                }
            }
        }
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

pub fn parse_stdout_sentinel<'a>(line: &'a str, marker_prefix: &str) -> Option<(&'a str, i32)> {
    let idx = line.rfind(marker_prefix)?;
    let rc_str = line.get(idx + marker_prefix.len()..)?.trim();
    let rc = rc_str.parse::<i32>().ok()?;
    Some((&line[..idx], rc))
}

pub fn parse_stderr_sentinel<'a>(line: &'a str, marker: &str) -> Option<&'a str> {
    line.strip_suffix(marker)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RootState {
    Unknown,
    Granted,
    Denied,
}

pub struct RootShellSession {
    state: Mutex<RootShellInner>,
    timeout: Duration,
    verbose: AtomicBool,
}

struct RootShellInner {
    status: RootState,
    shell: Option<LiveShell>,
}

impl Default for RootShellSession {
    fn default() -> Self {
        Self::new(Duration::from_secs(DEFAULT_SHELL_TIMEOUT_SECS))
    }
}

impl RootShellSession {
    pub fn new(timeout: Duration) -> Self {
        Self {
            state: Mutex::new(RootShellInner {
                status: RootState::Unknown,
                shell: None,
            }),
            timeout,
            verbose: AtomicBool::new(false),
        }
    }

    pub fn set_verbose(&self, verbose: bool) {
        self.verbose.store(verbose, Ordering::Relaxed);
    }

    pub fn status(&self) -> RootState {
        self.state
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .status
    }

    fn spawn_su_shell(timeout: Duration) -> Result<LiveShell, String> {
        let candidates = [
            "su",
            "/system/bin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/su/bin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
        ];
        let mut last_err = String::from("su binary not found");
        for bin in candidates {
            match LiveShell::spawn(bin, &[], timeout) {
                Ok(shell) => {
                    if shell.is_root {
                        return Ok(shell);
                    }
                    shell.kill_and_reap();
                    return Err(format!("{} did not grant uid 0", bin));
                }
                Err((true, e)) => {
                    // Continue probing fallback su paths when execve failed with NotFound or
                    // PermissionDenied (e.g. Android 16 PATH search hitting 0750 /system/xbin).
                    // Once an actual su binary spawns and denies uid 0, Err((false, _)) stops
                    // immediately to avoid duplicate root manager prompts.
                    last_err = e;
                }
                Err((false, e)) => {
                    return Err(e);
                }
            }
        }
        Err(last_err)
    }

    pub fn request_root(&self) -> bool {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(ref mut shell) = guard.shell {
            if shell.is_root && shell.exec_framed("true", self.timeout).is_ok() {
                guard.status = RootState::Granted;
                return true;
            }
            if let Some(old) = guard.shell.take() {
                old.kill_and_reap();
            }
        }
        match Self::spawn_su_shell(self.timeout) {
            Ok(shell) => {
                guard.status = RootState::Granted;
                guard.shell = Some(shell);
                true
            }
            Err(e) => {
                if self.verbose.load(Ordering::Relaxed) {
                    log::warn!("RootShellSession request_root failed: {}", e);
                }
                guard.status = RootState::Denied;
                guard.shell = None;
                false
            }
        }
    }

    pub fn close(&self) {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(old) = guard.shell.take() {
            old.kill_and_reap();
        }
    }
}

impl CommandRunner for RootShellSession {
    fn is_root_granted(&self) -> bool {
        self.status() == RootState::Granted
    }

    fn run_command(&self, command: &str) -> ShellExecResult {
        let mut guard = self.state.lock().unwrap_or_else(|e| e.into_inner());
        if guard.status != RootState::Granted {
            return ShellExecResult::default();
        }
        if guard.shell.is_none() {
            match Self::spawn_su_shell(self.timeout) {
                Ok(shell) => guard.shell = Some(shell),
                Err(e) => {
                    log::warn!("RootShellSession reconnect failed: {}", e);
                    guard.status = RootState::Denied;
                    return ShellExecResult::default();
                }
            }
        }
        if let Some(ref mut shell) = guard.shell {
            let pre_exited = shell.child.try_wait().ok().flatten().is_some();
            if !pre_exited {
                match shell.exec_framed(command, self.timeout) {
                    Ok(res) => return res,
                    Err(e) => {
                        log::warn!("RootShellSession exec error (will drop shell): {}", e);
                        if let Some(dead) = guard.shell.take() {
                            dead.kill_and_reap();
                        }
                        // Only retry automatically if failure happened before command execution (broken pipe on write).
                        if !e.starts_with("shell stdin write failed:") {
                            return ShellExecResult::default();
                        }
                    }
                }
            } else if let Some(dead) = guard.shell.take() {
                dead.kill_and_reap();
            }
        }
        // Single clean retry on fresh shell only when previous shell was already dead before command ran
        match Self::spawn_su_shell(self.timeout) {
            Ok(mut fresh) => {
                if let Ok(res) = fresh.exec_framed(command, self.timeout) {
                    guard.shell = Some(fresh);
                    return res;
                }
                fresh.kill_and_reap();
            }
            Err(_) => {
                guard.status = RootState::Denied;
            }
        }
        ShellExecResult::default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn quote_shell_arg_handles_quotes_metachars_empty_and_nul() {
        assert_eq!(quote_shell_arg("simple"), "'simple'");
        assert_eq!(quote_shell_arg("a'b"), "'a'\"'\"'b'");
        assert_eq!(
            quote_shell_arg("$(rm -rf /);`id`"),
            "'$(rm -rf /);`id`'"
        );
        assert_eq!(
            quote_shell_arg("com.pkg/com.pkg.Main$Inner"),
            "'com.pkg/com.pkg.Main$Inner'"
        );
        assert_eq!(quote_shell_arg(""), "''");
        assert_eq!(quote_shell_arg("line1\nline2\ttab"), "'line1\nline2\ttab'");
        assert_eq!(quote_shell_arg("abc\0def"), "'abcdef'");
        assert_eq!(quote_shell_arg("\0\0"), "''");
        assert_eq!(quote_shell_arg("a\0'b\0"), "'a'\"'\"'b'");
    }

    #[test]
    fn usage_monitor_setup_command_uses_set_f_and_dynamic_package_and_user() {
        assert_eq!(resolve_current_user_id(10_234), 0);
        assert_eq!(resolve_current_user_id(1_010_234), 10);
        assert_eq!(resolve_current_user_id(-1), 0);

        let cmd = build_usage_monitor_setup_command("com.agate.gamebooster.debug", 10);
        assert!(cmd.contains("set -f"));
        assert!(cmd.contains("set +f"));
        assert!(cmd.contains(
            "'com.agate.gamebooster.debug/com.agate.gamebooster.service.GameDetectorService'"
        ));
        assert!(cmd.contains(
            "cmd appops set --user 10 'com.agate.gamebooster.debug' GET_USAGE_STATS allow"
        ));
        assert!(cmd.contains(
            "cmd appops set --user 10 'com.agate.gamebooster.debug' SYSTEM_ALERT_WINDOW allow"
        ));
        assert!(cmd.contains(
            "pm grant --user 10 'com.agate.gamebooster.debug' android.permission.POST_NOTIFICATIONS"
        ));
        assert!(cmd.contains("settings --user 10 get secure enabled_accessibility_services"));
        assert!(!cmd.contains("'com.agate.gamebooster/"));
    }

    #[test]
    fn sentinel_parsing_handles_inline_and_standalone_lines() {
        assert_eq!(
            parse_stdout_sentinel("__AGATE_OUT_7_RC:0", "__AGATE_OUT_7_RC:"),
            Some(("", 0))
        );
        assert_eq!(
            parse_stdout_sentinel("no_newline__AGATE_OUT_7_RC:127", "__AGATE_OUT_7_RC:"),
            Some(("no_newline", 127))
        );
        assert_eq!(
            parse_stdout_sentinel("normal output", "__AGATE_OUT_7_RC:"),
            None
        );
        assert_eq!(
            parse_stderr_sentinel("warn__AGATE_ERR_7__", "__AGATE_ERR_7__"),
            Some("warn")
        );
        assert_eq!(
            parse_stderr_sentinel("__AGATE_ERR_7__", "__AGATE_ERR_7__"),
            Some("")
        );
        assert_eq!(
            parse_stderr_sentinel("err line", "__AGATE_ERR_7__"),
            None
        );
    }

    #[test]
    fn shell_exec_result_merged_orders_stdout_before_stderr() {
        let res = ShellExecResult {
            success: true,
            exit_code: 0,
            stdout: vec!["out1".to_string(), "out2".to_string()],
            stderr: vec!["err1".to_string()],
        };
        assert_eq!(res.merged(), vec!["out1", "out2", "err1"]);
    }

    #[test]
    fn su_fallback_allows_not_found_and_permission_denied_only() {
        assert!(should_probe_next_su_path(std::io::ErrorKind::NotFound));
        assert!(should_probe_next_su_path(
            std::io::ErrorKind::PermissionDenied
        ));
        assert!(!should_probe_next_su_path(std::io::ErrorKind::TimedOut));
        assert!(!should_probe_next_su_path(std::io::ErrorKind::BrokenPipe));
        assert!(!should_probe_next_su_path(std::io::ErrorKind::Other));
    }
}
