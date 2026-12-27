use crate::config::{
    normalize_refresh_rate, normalize_saturation_boost, sanitize_battery_floor,
    sanitize_max_battery_temp_c, JsonConfigStore, TelemetryData, TouchProfile,
};
use crate::detector::{
    build_check_guard_alive_command, build_prepare_state_dir_command,
    build_stop_old_guard_pid_snippet, extract_last_json_line, parse_proc_check_response,
    ParsedProcCheck, DEFAULT_AGATE_DIR,
};
use crate::logger::{format_file_timestamp_ms, LiveLogger};
use crate::root_shell::{
    build_usage_monitor_setup_command, quote_shell_arg, CommandRunner,
};
use crate::telemetry::{
    build_apply_json_payload, build_posix_ere_surface_pattern, build_restore_setting_command,
    build_scoped_frame_dump_pattern, compute_centered_portrait_freeform_bounds,
    compute_frame_dump_fps, has_am_start_succeeded, is_verified_screen_record_cmdline,
    parse_display_dimensions, parse_freeform_task_id, parse_latency_output,
    parse_mem_available_mb, parse_reconcile_reverted, resolve_max_brightness,
    resolve_throttling_disabled, sanitize_finite_f32, select_target_layer,
    should_trip_charge_stop_fail_closed, should_trip_from_status_json, ApplyProfileRequest,
    JniCircuitBreaker,
};
use gamespace_hardware::kernel::encode_telemetry_snapshot;
use gamespace_hardware::KernelManager;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashSet};
use std::fs;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

pub const CLI_LIB_NAME: &str = "libgamespace_cli.so";
pub const SETUP_DEBOUNCE_MS: u64 = 60_000;
const OLD_GUARD_WAIT_ATTEMPTS: usize = 20;
const OLD_GUARD_WAIT_SLICE_MS: u64 = 100;
const NEW_GUARD_VERIFY_ATTEMPTS: usize = 5;
const NEW_GUARD_VERIFY_SLICE_MS: u64 = 100;
const RECORDING_SIGINT_POLL_ATTEMPTS: usize = 24;
const RECORDING_SIGTERM_POLL_ATTEMPTS: usize = 4;
const RECORDING_POLL_SLICE_MS: u64 = 150;
const RECORDING_APP_VERIFY_WAIT_MS: u64 = 350;
const RECORDING_FALLBACK_VERIFY_WAIT_MS: u64 = 150;
const MULTI_WINDOW_KEYS: [&str; 3] = [
    "enable_freeform_support",
    "force_resizable_activities",
    "enable_non_resizable_multi_window",
];

// SurfaceFlinger reports presentation timestamps on the system monotonic clock.
// Instant::elapsed() is only suitable for deltas within this process.
#[cfg(unix)]
fn presentation_now_ns() -> Option<i64> {
    let mut ts = libc::timespec { tv_sec: 0, tv_nsec: 0 };
    // SAFETY: ts is valid writable storage for the duration of this call.
    if unsafe { libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut ts) } != 0 {
        return None;
    }
    i64::try_from(i128::from(ts.tv_sec) * 1_000_000_000 + i128::from(ts.tv_nsec)).ok()
}

#[cfg(not(unix))]
fn presentation_now_ns() -> Option<i64> {
    None
}
const ROOT_RECORDER_MAIN_CLASS: &str = "com.agate.gamebooster.recorder.RootScreenRecorderMain";

pub const DIAGNOSTIC_OPT_OUT_KEYS: &[(&str, &str)] = &[
    ("global", "usage_and_diagnostics_enabled"),
    ("global", "checkin_usage_logging_enabled"),
    ("global", "send_action_app_error"),
    ("secure", "send_action_app_error"),
];

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VerificationItem {
    pub name: String,
    pub category: String,
    pub is_blocked: bool,
    pub status: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TelemetryVerificationReport {
    pub items: Vec<VerificationItem>,
    pub total_blocked: usize,
    pub total_checked: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CleanResult {
    pub reclaimed_mb: i64,
    pub processes_stopped: i32,
    pub available_ram_mb: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RepairResult {
    pub ok: bool,
    pub changes: Vec<String>,
}

#[derive(Debug, Default)]
struct SessionOverrides {
    brightness_mode_prev: Option<String>,
    zen_mode_prev: Option<String>,
}

#[derive(Debug, Default)]
struct RecordingState {
    pid: Option<i32>,
    path: Option<String>,
    stop_file: Option<String>,
}

#[derive(Debug, Default)]
struct TelemetryFpsState {
    cached_layer_pkg: Option<String>,
    cached_layer_name: Option<String>,
    unsupported_latency_layer: Option<String>,
    layer_refresh_counter: u64,
    latency_tick: u64,
    frame_dump_tick: u64,
    last_frame_count: i64,
    last_sample_time_ms: i64,
    current_fps: i32,
}

pub struct EngineOrchestrator {
    runner: Arc<dyn CommandRunner>,
    cli_path: Mutex<Option<String>>,
    agate_dir: String,
    prepared: AtomicBool,
    tuning_lock: Mutex<()>,
    guard_lock: Mutex<()>,
    setup_lock: Mutex<Option<Instant>>,
    backup_lock: Mutex<()>,
    overrides_lock: Mutex<SessionOverrides>,
    record_lock: Mutex<RecordingState>,
    cached_max_brightness: Mutex<Option<i32>>,
    jni_breaker: Mutex<JniCircuitBreaker>,
    fps_state: Mutex<TelemetryFpsState>,
    epoch: Instant,
}

impl EngineOrchestrator {
    pub fn new(runner: Arc<dyn CommandRunner>) -> Self {
        Self::with_agate_dir(runner, DEFAULT_AGATE_DIR.to_string())
    }

    pub fn with_agate_dir(runner: Arc<dyn CommandRunner>, agate_dir: String) -> Self {
        Self {
            runner,
            cli_path: Mutex::new(None),
            agate_dir,
            prepared: AtomicBool::new(false),
            tuning_lock: Mutex::new(()),
            guard_lock: Mutex::new(()),
            setup_lock: Mutex::new(None),
            backup_lock: Mutex::new(()),
            overrides_lock: Mutex::new(SessionOverrides::default()),
            record_lock: Mutex::new(RecordingState::default()),
            cached_max_brightness: Mutex::new(None),
            jni_breaker: Mutex::new(JniCircuitBreaker::default()),
            fps_state: Mutex::new(TelemetryFpsState::default()),
            epoch: Instant::now(),
        }
    }

    pub fn set_native_lib_dir(&self, native_lib_dir: &str) {
        let candidate = Path::new(native_lib_dir).join(CLI_LIB_NAME);
        if candidate.is_file() {
            *self.cli_path.lock().unwrap_or_else(|e| e.into_inner()) =
                Some(candidate.to_string_lossy().into_owned());
        } else {
            *self.cli_path.lock().unwrap_or_else(|e| e.into_inner()) = None;
        }
    }

    pub fn set_cli_path_direct(&self, path: Option<String>) {
        *self.cli_path.lock().unwrap_or_else(|e| e.into_inner()) = path;
    }

    pub fn resolve_cli_path(&self) -> Option<String> {
        let p = self
            .cli_path
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()?;
        if Path::new(&p).is_file() {
            Some(p)
        } else {
            None
        }
    }

    pub fn ensure_binaries_ready(&self) -> bool {
        if self.resolve_cli_path().is_none() {
            return false;
        }
        if self.prepared.load(Ordering::Acquire) {
            return true;
        }
        let cmd = build_prepare_state_dir_command(&self.agate_dir);
        let ok = self.runner.execute(&cmd);
        if ok {
            self.prepared.store(true, Ordering::Release);
        }
        ok
    }

    pub fn exec_cli_args(&self, args: &[&str]) -> bool {
        if !self.ensure_binaries_ready() {
            return false;
        }
        let Some(bin) = self.resolve_cli_path() else {
            return false;
        };
        let mut cmd = quote_shell_arg(&bin);
        for arg in args {
            cmd.push(' ');
            cmd.push_str(&quote_shell_arg(arg));
        }
        self.runner.execute(&cmd)
    }

    pub fn exec_cli_args_output(&self, args: &[&str]) -> Vec<String> {
        if !self.ensure_binaries_ready() {
            return Vec::new();
        }
        let Some(bin) = self.resolve_cli_path() else {
            return Vec::new();
        };
        let mut cmd = quote_shell_arg(&bin);
        for arg in args {
            cmd.push(' ');
            cmd.push_str(&quote_shell_arg(arg));
        }
        self.runner.execute_and_get_output(&cmd)
    }

    pub fn exec_status_json(&self) -> Option<Value> {
        let lines = self.exec_cli_args_output(&["status", "--json"]);
        let raw = extract_last_json_line(&lines)?;
        serde_json::from_str::<Value>(&raw).ok()
    }

    pub fn ensure_permissions_and_clean_legacy(&self, package_name: &str, user_id: i32, force: bool) -> bool {
        let mut guard = self.setup_lock.lock().unwrap_or_else(|e| e.into_inner());
        if !force {
            if let Some(last) = *guard {
                if last.elapsed() < Duration::from_millis(SETUP_DEBOUNCE_MS) {
                    return true;
                }
            }
        }
        if !self.runner.is_root_granted() {
            return false;
        }
        let cmd = build_usage_monitor_setup_command(package_name, user_id);
        let ok = self.runner.execute(&cmd);
        if ok {
            *guard = Some(Instant::now());
        }
        ok
    }

    pub fn is_guard_daemon_alive(
        &self,
        expected_pid: Option<i32>,
        exclude_pids: &[i32],
        include_process_scan: bool,
    ) -> bool {
        let cmd = build_check_guard_alive_command(
            expected_pid,
            exclude_pids,
            include_process_scan,
            &self.agate_dir,
        );
        self.runner
            .execute_and_get_output(&cmd)
            .iter()
            .any(|l| l.trim() == "ALIVE")
    }

    pub fn start_guard_daemon(
        &self,
        app_pid: i32,
        battery_floor: i32,
        max_bat_temp_c: f32,
        max_soc_temp_c: f32,
        game_package: Option<&str>,
        app_death_grace_secs: i32,
    ) -> bool {
        let _glock = self.guard_lock.lock().unwrap_or_else(|e| e.into_inner());
        if !self.ensure_binaries_ready() {
            return false;
        }
        let Some(bin) = self.resolve_cli_path() else {
            return false;
        };

        let _ = self.exec_cli_args(&["guard", "heartbeat"]);
        let stop_snippet = build_stop_old_guard_pid_snippet(&self.agate_dir);
        let stop_all_cmd = format!(
            "{}; for P in $(pgrep -f \"libgamespace_cli\\.so guard-daemon\" 2>/dev/null); do \
case \"$P\" in ''|*[!0-9]*) continue ;; esac; \
[ \"$P\" -gt 1 ] || continue; \
if [ -r \"/proc/$P/cmdline\" ]; then \
CMDLINE=$(tr '\\000' ' ' < \"/proc/$P/cmdline\" 2>/dev/null); \
case \"$CMDLINE\" in *gamespace_cli*guard-daemon*) echo \"OLD_PID=$P\"; kill -TERM \"$P\" 2>/dev/null || true; echo SIGNALED ;; esac; \
fi; done",
            stop_snippet
        );
        let stop_out = self.runner.execute_and_get_output(&stop_all_cmd);
        let mut old_pids = HashSet::new();
        let mut signaled = false;
        for line in &stop_out {
            let t = line.trim();
            if t == "SIGNALED" {
                signaled = true;
            } else if let Some(rest) = t.strip_prefix("OLD_PID=") {
                if let Ok(p) = rest.trim().parse::<i32>() {
                    if p > 1 {
                        old_pids.insert(p);
                    }
                }
            }
        }
        if signaled || !old_pids.is_empty() {
            for _ in 0..OLD_GUARD_WAIT_ATTEMPTS {
                if !self.is_guard_daemon_alive(None, &[], true) {
                    break;
                }
                thread::sleep(Duration::from_millis(OLD_GUARD_WAIT_SLICE_MS));
            }
        }

        let pid = if app_pid > 1 {
            app_pid
        } else {
            std::process::id() as i32
        };
        let floor = sanitize_battery_floor(battery_floor);
        let safe_bat = sanitize_max_battery_temp_c(max_bat_temp_c);
        let safe_soc = if max_soc_temp_c.is_finite() {
            max_soc_temp_c.clamp(78.0, 95.0)
        } else {
            85.0
        };
        let grace = app_death_grace_secs.clamp(15, 300);
        let pkg_flag = match game_package.map(str::trim).filter(|s| !s.is_empty()) {
            Some(pkg) => format!(" --game-pkg {} --app-grace {}", quote_shell_arg(pkg), grace),
            None => String::new(),
        };
        let q_stop = quote_shell_arg(&format!("{}/guard.stop", self.agate_dir));
        let q_bin = quote_shell_arg(&bin);
        let daemon_args = format!(
            "guard-daemon {} {} {:.1} {:.1}{}",
            pid, floor, safe_bat, safe_soc, pkg_flag
        );
        let spawn_cmd = format!(
            "rm -f {q_stop} && \
if command -v setsid >/dev/null 2>&1; then \
setsid {q_bin} {daemon_args} </dev/null >/dev/null 2>&1 & \
elif command -v nohup >/dev/null 2>&1; then \
nohup {q_bin} {daemon_args} </dev/null >/dev/null 2>&1 & \
else \
{q_bin} {daemon_args} </dev/null >/dev/null 2>&1 & \
fi; echo $!"
        );
        let spawn_out = self.runner.execute_and_get_output(&spawn_cmd);
        let spawned_pid = spawn_out
            .iter()
            .rev()
            .find_map(|l| l.trim().parse::<i32>().ok())
            .filter(|&p| p > 1);
        let verify_excludes: Vec<i32> = old_pids
            .into_iter()
            .filter(|&p| Some(p) != spawned_pid)
            .collect();
        for _ in 0..NEW_GUARD_VERIFY_ATTEMPTS {
            if self.is_guard_daemon_alive(spawned_pid, &verify_excludes, false) {
                return true;
            }
            thread::sleep(Duration::from_millis(NEW_GUARD_VERIFY_SLICE_MS));
        }
        false
    }

    pub fn touch_guard_heartbeat(&self) -> bool {
        self.exec_cli_args(&["guard", "heartbeat"])
    }

    pub fn stop_guard_daemon(&self) -> bool {
        let _glock = self.guard_lock.lock().unwrap_or_else(|e| e.into_inner());
        self.exec_cli_args(&["guard", "stop"])
    }

    // --- Kernel Tuner operations ---

    pub fn ensure_snapshot(&self) -> bool {
        self.exec_cli_args(&["snapshot"])
    }

    pub fn restore_all_to_stock(&self) -> bool {
        self.exec_cli_args(&["restore"])
    }

    pub fn set_display_refresh_rate(&self, hz: i32) -> bool {
        let _lock = self.tuning_lock.lock().unwrap_or_else(|e| e.into_inner());
        if hz > 0 {
            let safe = normalize_refresh_rate(hz).to_string();
            self.exec_cli_args(&["refresh", &safe])
        } else {
            self.exec_cli_args(&["refresh", "restore"])
        }
    }

    pub fn set_display_saturation(&self, level: f32) -> bool {
        let _lock = self.tuning_lock.lock().unwrap_or_else(|e| e.into_inner());
        let safe = normalize_saturation_boost(level);
        if safe > 1.001 {
            let arg = format!("{:.2}", safe);
            self.exec_cli_args(&["saturation", &arg])
        } else {
            self.exec_cli_args(&["saturation", "restore"])
        }
    }

    pub fn apply_profile(&self, req: &ApplyProfileRequest) -> bool {
        let payload = build_apply_json_payload(req).to_string();
        let _lock = self.tuning_lock.lock().unwrap_or_else(|e| e.into_inner());
        self.exec_cli_args(&["apply-json", &payload])
    }

    pub fn apply_profile_with_saturation(
        &self,
        req: &ApplyProfileRequest,
        saturation_boost: Option<f32>,
    ) -> bool {
        let mut patched = req.clone();
        if let Some(sat) = saturation_boost {
            patched.saturation_boost = normalize_saturation_boost(sat);
        }
        self.apply_profile(&patched)
    }

    pub fn restore_default_mode(&self) -> bool {
        let restored = {
            let _lock = self.tuning_lock.lock().unwrap_or_else(|e| e.into_inner());
            self.restore_all_to_stock()
        };
        if restored {
            let _ = self.stop_guard_daemon();
        }
        restored
    }

    pub fn restore_default_governor(&self) -> bool {
        let _lock = self.tuning_lock.lock().unwrap_or_else(|e| e.into_inner());
        let uclamp_ok = self.exec_cli_args(&["uclamp", "restore"]);
        let ppm_ok = self.exec_cli_args(&["ppm", "restore"]);
        uclamp_ok && ppm_ok
    }

    pub fn set_thermal_disabled(&self, disabled: bool) -> bool {
        let _lock = self.tuning_lock.lock().unwrap_or_else(|e| e.into_inner());
        if disabled {
            self.exec_cli_args(&["thermal", "on"])
        } else {
            self.exec_cli_args(&["thermal", "off"])
        }
    }

    pub fn reconcile_startup(&self, active_game: bool) -> bool {
        let _lock = self.tuning_lock.lock().unwrap_or_else(|e| e.into_inner());
        let arg = if active_game { "1" } else { "0" };
        let out = self.exec_cli_args_output(&["reconcile", arg]);
        parse_reconcile_reverted(&out)
    }

    pub fn set_panel_orientation(&self, orientation: i32) -> bool {
        let val = orientation.clamp(0, 3).to_string();
        self.exec_cli_args(&["touch", "orientation", &val])
    }

    pub fn apply_touch_profile(&self, profile: &TouchProfile, orientation: i32) -> bool {
        let eff = profile.effective();
        let game = if eff.game_mode != 0 { "1" } else { "0" };
        let tap = eff.tap_sensitivity.to_string();
        let follow = eff.follow_performance.to_string();
        let aim = eff.aim_sensitivity.to_string();
        let stab = eff.tap_stability.to_string();
        let edge = eff.edge_filter.to_string();
        let orient = orientation.clamp(0, 3).to_string();
        self.exec_cli_args(&["touch", "apply", game, &tap, &follow, &aim, &stab, &edge, &orient])
    }

    // --- PowerController operations ---

    pub fn get_battery_capacity(&self, km: &mut KernelManager) -> i32 {
        let now_ms = self.epoch.elapsed().as_millis() as i64;
        let can_jni = self
            .jni_breaker
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_allowed(now_ms);
        if can_jni {
            if let Ok(cap) = km.power.read_battery_capacity() {
                if cap <= 100 {
                    self.jni_breaker
                        .lock()
                        .unwrap_or_else(|e| e.into_inner())
                        .record_success();
                    return cap as i32;
                }
            }
            self.jni_breaker
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .record_failure(now_ms);
        }
        self.exec_status_json()
            .and_then(|v| v.get("batteryPct").and_then(Value::as_i64))
            .map(|v| v as i32)
            .unwrap_or(-1)
    }

    pub fn is_bypass_active(&self, km: &mut KernelManager) -> bool {
        let now_ms = self.epoch.elapsed().as_millis() as i64;
        let can_jni = self
            .jni_breaker
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_allowed(now_ms);
        if can_jni {
            let snap = km.read_telemetry_snapshot();
            let buf = encode_telemetry_snapshot(&snap);
            if buf[6] > 0 && buf[10] >= 0 {
                self.jni_breaker
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .record_success();
                return buf[10] == 1;
            }
            self.jni_breaker
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .record_failure(now_ms);
        }
        self.exec_status_json()
            .and_then(|v| v.get("chargeStop").and_then(Value::as_bool))
            .unwrap_or(false)
    }

    pub fn restore_normal_charging(&self) -> bool {
        self.exec_cli_args(&["charge-stop", "off"])
    }

    pub fn set_bypass_charging(
        &self,
        km: &mut KernelManager,
        enable: bool,
        floor: i32,
        max_bat_temp_c: f32,
    ) -> bool {
        let safe_floor = sanitize_battery_floor(floor);
        let safe_bat = sanitize_max_battery_temp_c(max_bat_temp_c);
        if !enable {
            let _ = self.restore_normal_charging();
            return self.is_bypass_active(km);
        }
        let cap = self.get_battery_capacity(km);
        if !(0..=100).contains(&cap) || cap <= safe_floor {
            let _ = self.restore_normal_charging();
            return false;
        }
        let floor_s = safe_floor.to_string();
        let bat_s = format!("{:.1}", safe_bat);
        let out = self.exec_cli_args_output(&["charge-stop", "on", &floor_s, &bat_s]);
        extract_last_json_line(&out)
            .and_then(|raw| serde_json::from_str::<Value>(&raw).ok())
            .and_then(|v| v.get("engaged").and_then(Value::as_bool))
            .unwrap_or(false)
    }

    pub fn check_and_enforce_floor(
        &self,
        km: &mut KernelManager,
        floor: i32,
        max_bat_temp_c: f32,
        prefetched_status: Option<&Value>,
        has_prefetched: bool,
    ) -> bool {
        let safe_floor = sanitize_battery_floor(floor);
        let safe_bat = sanitize_max_battery_temp_c(max_bat_temp_c);

        if !has_prefetched {
            let now_ms = self.epoch.elapsed().as_millis() as i64;
            let can_jni = self
                .jni_breaker
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .is_allowed(now_ms);
            if can_jni {
                if let Ok(cap) = km.power.read_battery_capacity() {
                    if cap <= 100 {
                        self.jni_breaker
                            .lock()
                            .unwrap_or_else(|e| e.into_inner())
                            .record_success();
                        km.power
                            .update_safety_config(Some(safe_floor as u8), Some(safe_bat));
                        let tripped = km.power.tick_safety_monitor().unwrap_or(false);
                        if tripped
                            || should_trip_charge_stop_fail_closed(
                                self.is_bypass_active(km),
                                cap as i32,
                                -1.0,
                                safe_floor,
                                safe_bat,
                            )
                        {
                            let _ = self.restore_normal_charging();
                            return true;
                        }
                        return false;
                    }
                }
                self.jni_breaker
                    .lock()
                    .unwrap_or_else(|e| e.into_inner())
                    .record_failure(now_ms);
            }
        }

        let fetched;
        let status_ref = if has_prefetched {
            prefetched_status
        } else {
            fetched = self.exec_status_json();
            fetched.as_ref()
        };
        if should_trip_from_status_json(status_ref, safe_floor, safe_bat) {
            let _ = self.restore_normal_charging();
            true
        } else {
            false
        }
    }

    // --- Proc Check ---

    pub fn proc_check(&self, packages: &[String]) -> Option<ParsedProcCheck> {
        let refs: Vec<&str> = std::iter::once("proc-check")
            .chain(packages.iter().map(|s| s.as_str()))
            .collect();
        let out = self.exec_cli_args_output(&refs);
        parse_proc_check_response(&out)
    }

    pub fn is_package_visible_via_root(&self, pkg: &str) -> bool {
        let trimmed = pkg.trim();
        if trimmed.is_empty() || !self.runner.is_root_granted() {
            return false;
        }
        self.proc_check(&[trimmed.to_string()])
            .is_some_and(|res| res.foreground.as_deref() == Some(trimmed))
    }

    // --- Diagnostics & Background RAM Cleaner ---

    // A failed read is not evidence that a key was unset.
    fn read_setting(&self, ns: &str, key: &str) -> Option<String> {
        let res = self.runner.run_command(&format!("settings get {} {} 2>/dev/null", ns, key));
        if !res.success || res.stdout.len() != 1 {
            return None;
        }
        match res.stdout[0].trim() {
            "null" => Some("__UNSET__".into()),
            "" => None,
            v => Some(v.to_string()),
        }
    }

    pub fn disable_all_telemetry(&self, config_store: &JsonConfigStore) -> bool {
        if !self.runner.is_root_granted() {
            return false;
        }
        let _guard = self.backup_lock.lock().unwrap_or_else(|e| e.into_inner());
        let saved = config_store.snapshot().telemetry_settings_backup;
        let mut backup = saved.clone().unwrap_or_default();
        for &(ns, key) in DIAGNOSTIC_OPT_OUT_KEYS {
            if let std::collections::btree_map::Entry::Vacant(entry) =
                backup.entry(format!("{}_{}", ns, key))
            {
                let Some(raw) = self.read_setting(ns, key) else { return false };
                entry.insert(raw);
            }
        }
        if saved.as_ref() != Some(&backup) &&
            config_store.update(|c| c.telemetry_settings_backup = Some(backup.clone())).is_err()
        {
            return false;
        }
        let cmds: Vec<_> = DIAGNOSTIC_OPT_OUT_KEYS.iter()
            .map(|&(ns, key)| format!("settings put {} {} 0 2>/dev/null", ns, key))
            .collect();
        if self.runner.execute(&cmds.join(" && ")) {
            return true;
        }
        // A failed write may have changed a prefix of the settings.
        let _ = self.restore_diagnostics_locked(config_store, Some(backup), false);
        false
    }

    pub fn restore_telemetry(&self, config_store: &JsonConfigStore) -> bool {
        let _guard = self.backup_lock.lock().unwrap_or_else(|e| e.into_inner());
        let backup = config_store.snapshot().telemetry_settings_backup;
        self.restore_diagnostics_locked(config_store, backup, false).ok
    }

    pub fn repair_legacy_telemetry(&self, config_store: &JsonConfigStore) -> RepairResult {
        if !self.runner.is_root_granted() {
            return RepairResult {
                ok: false,
                changes: Vec::new(),
            };
        }
        let _guard = self.backup_lock.lock().unwrap_or_else(|e| e.into_inner());
        let backup = config_store.snapshot().telemetry_settings_backup;
        self.restore_diagnostics_locked(config_store, backup, true)
    }

    fn restore_diagnostics_locked(
        &self,
        config_store: &JsonConfigStore,
        backup: Option<BTreeMap<String, String>>,
        legacy_reset: bool,
    ) -> RepairResult {
        if !self.runner.is_root_granted() || (!legacy_reset && backup.is_none()) {
            return RepairResult { ok: false, changes: Vec::new() };
        }
        let mut script = String::from("ALL_OK=0\n");
        let mut changes = Vec::new();
        for &(ns, key) in DIAGNOSTIC_OPT_OUT_KEYS {
            let map_key = format!("{}_{}", ns, key);
            let prev = backup.as_ref().and_then(|m| m.get(&map_key)).map(String::as_str);
            // Only the explicit legacy repair may reset missing keys to ROM defaults.
            if prev.is_none() && !legacy_reset {
                continue;
            }
            let cmd = build_restore_setting_command(ns, key, prev);
            script.push_str(&cmd);
            script.push_str(" || ALL_OK=1\n");
            match prev.map(str::trim) {
                None | Some("") | Some("__UNSET__") | Some("null") => {
                    changes.push(format!(
                        "Deleted {} setting: {} (reverted to ROM default)",
                        ns, key
                    ));
                }
                Some(v) => {
                    changes.push(format!("Restored {} setting: {}={}", ns, key, v));
                }
            }
        }
        script.push_str("[ \"$ALL_OK\" -eq 0 ]");
        let ok = self.runner.execute(&script)
            && config_store.update(|c| c.telemetry_settings_backup = None).is_ok();
        RepairResult { ok, changes }
    }

    pub fn run_live_verification(&self) -> TelemetryVerificationReport {
        let mut items = Vec::with_capacity(DIAGNOSTIC_OPT_OUT_KEYS.len());
        let mut blocked = 0usize;
        for &(ns, key) in DIAGNOSTIC_OPT_OUT_KEYS {
            let res = self
                .runner
                .read_command(&format!("settings get {} {} 2>/dev/null", ns, key));
            let is_blocked = res == "0";
            if is_blocked {
                blocked += 1;
            }
            let name = match key {
                "usage_and_diagnostics_enabled" => "Usage & Diagnostics".to_string(),
                "checkin_usage_logging_enabled" => "Check-in Usage Logging".to_string(),
                "send_action_app_error" => format!("App Error Reporting ({})", ns),
                other => format!("{} ({})", other, ns),
            };
            let status = if is_blocked {
                "Disabled (Value=0)".to_string()
            } else {
                let shown = if res.is_empty() { "unset" } else { &res };
                format!("ROM Default ({})", shown)
            };
            items.push(VerificationItem {
                name,
                category: format!("OS Diagnostics ({})", ns),
                is_blocked,
                status,
            });
        }
        TelemetryVerificationReport {
            total_checked: items.len(),
            total_blocked: blocked,
            items,
        }
    }

    pub fn get_available_ram_mb(&self) -> i64 {
        if let Ok(raw) = fs::read_to_string("/proc/meminfo") {
            return parse_mem_available_mb(raw.lines());
        }
        if self.runner.is_root_granted() {
            let lines = self
                .runner
                .execute_and_get_output("cat /proc/meminfo 2>/dev/null");
            let refs: Vec<&str> = lines.iter().map(String::as_str).collect();
            return parse_mem_available_mb(refs);
        }
        0
    }

    pub fn clear_background_processes(&self) -> CleanResult {
        let initial_free = self.get_available_ram_mb();
        let before_cnt = self
            .runner
            .read_command("ps -A -o PID= 2>/dev/null | wc -l")
            .parse::<i32>()
            .unwrap_or(-1);
        let _ = self.runner.execute(
            "am kill-all 2>/dev/null; [ -w /sys/block/zram0/compact ] && echo 1 > /sys/block/zram0/compact 2>/dev/null || true",
        );
        let after_cnt = self
            .runner
            .read_command("ps -A -o PID= 2>/dev/null | wc -l")
            .parse::<i32>()
            .unwrap_or(-1);
        let final_free = self.get_available_ram_mb();
        let stopped = if before_cnt > 0 && after_cnt >= 0 {
            (before_cnt - after_cnt).max(0)
        } else {
            0
        };
        CleanResult {
            reclaimed_mb: (final_free - initial_free).max(0),
            processes_stopped: stopped,
            available_ram_mb: final_free,
        }
    }

    // --- Sidebar Tools (Root System Controls) ---

    fn detect_max_brightness(&self, resource_max: Option<i32>, current_raw: Option<i32>) -> i32 {
        let mut cache = self
            .cached_max_brightness
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(existing) = *cache {
            if current_raw.is_none_or(|c| c <= existing) {
                return existing;
            }
        }
        let sysfs_str = self.runner.read_command(
            "for p in /sys/class/leds/lcd-backlight/max_brightness /sys/class/backlight/*/max_brightness; do if [ -r \"$p\" ]; then cat \"$p\" 2>/dev/null; break; fi; done",
        );
        let sysfs_max = sysfs_str.parse::<i32>().ok();
        let resolved = resolve_max_brightness(sysfs_max, resource_max, current_raw);
        *cache = Some(resolved);
        resolved
    }

    pub fn read_brightness_fraction(&self, resource_max: Option<i32>) -> f32 {
        let raw_s = self
            .runner
            .read_command("settings get system screen_brightness 2>/dev/null");
        let Ok(raw) = raw_s.parse::<i32>() else {
            return 0.7;
        };
        let max_val = self.detect_max_brightness(resource_max, Some(raw)).max(255);
        if (0..=max_val).contains(&raw) {
            (raw as f32 / max_val as f32).clamp(0.05, 1.0)
        } else {
            0.7
        }
    }

    pub fn set_brightness_fraction(&self, fraction: f32, resource_max: Option<i32>) -> bool {
        if !self.runner.is_root_granted() {
            return false;
        }
        let safe_frac = if fraction.is_finite() {
            fraction.clamp(0.05, 1.0)
        } else {
            0.7
        };
        let max_val = self.detect_max_brightness(resource_max, None).max(255);
        let min_val = ((max_val as f32) * 0.05).round().max(1.0) as i32;
        let value = ((safe_frac * max_val as f32).round() as i32).clamp(min_val, max_val);
        {
            let mut ov = self
                .overrides_lock
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if ov.brightness_mode_prev.is_none() {
                let prev = self
                    .runner
                    .read_command("settings get system screen_brightness_mode 2>/dev/null");
                ov.brightness_mode_prev = Some(if prev.is_empty() {
                    "null".to_string()
                } else {
                    prev
                });
            }
        }
        self.runner.execute(&format!(
            "settings put system screen_brightness_mode 0 2>/dev/null; settings put system screen_brightness {} 2>/dev/null",
            value
        ))
    }

    pub fn is_dnd_enabled(&self) -> bool {
        self.runner
            .read_command("settings get global zen_mode 2>/dev/null")
            .parse::<i32>()
            .unwrap_or(0)
            != 0
    }

    pub fn set_dnd_enabled(&self, enable: bool) -> bool {
        if !self.runner.is_root_granted() {
            return false;
        }
        {
            let mut ov = self
                .overrides_lock
                .lock()
                .unwrap_or_else(|e| e.into_inner());
            if ov.zen_mode_prev.is_none() {
                let prev = self
                    .runner
                    .read_command("settings get global zen_mode 2>/dev/null");
                ov.zen_mode_prev = Some(if prev.is_empty() {
                    "0".to_string()
                } else {
                    prev
                });
            }
        }
        let mode = if enable { "on" } else { "off" };
        self.runner
            .execute(&format!("cmd notification set_dnd {} 2>/dev/null", mode))
    }

    pub fn capture_clean_screenshot(&self, screenshots_dir: &str) -> Option<String> {
        if !self.runner.is_root_granted() {
            return None;
        }
        let ts = format_file_timestamp_ms();
        let file_path = format!("{}/GameSpace_{}.png", screenshots_dir.trim_end_matches('/'), ts);
        let q_dir = quote_shell_arg(screenshots_dir);
        let q_path = quote_shell_arg(&file_path);
        let cmd = format!(
            "mkdir -p {q_dir} && screencap -p {q_path} && if [ -s {q_path} ]; then echo OK; else rm -f {q_path}; fi"
        );
        let out = self.runner.execute_and_get_output(&cmd);
        if out.iter().any(|l| l.trim() == "OK") {
            Some(file_path)
        } else {
            None
        }
    }

    fn is_tracked_recording_pid_alive(&self, pid: i32) -> bool {
        if pid <= 1 {
            return false;
        }
        let cmdline = self.runner.read_command(&format!(
            "if kill -0 {} 2>/dev/null && [ -r /proc/{}/cmdline ]; then tr '\\000' ' ' < /proc/{}/cmdline 2>/dev/null; fi",
            pid, pid, pid
        ));
        is_verified_screen_record_cmdline(&cmdline)
    }

    pub fn is_screen_record_running(&self) -> (bool, Option<String>) {
        let mut st = self.record_lock.lock().unwrap_or_else(|e| e.into_inner());
        let Some(pid) = st.pid else {
            return (false, None);
        };
        if self.is_tracked_recording_pid_alive(pid) {
            return (true, None);
        }
        st.pid = None;
        if let Some(sf) = st.stop_file.take() {
            let _ = self
                .runner
                .execute(&format!("rm -f {} 2>/dev/null || true", quote_shell_arg(&sf)));
        }
        let finished = st.path.take();
        (false, finished)
    }

    pub fn start_screen_record(&self, movies_dir: &str) -> Option<String> {
        self.start_screen_record_with_app(movies_dir, "", "")
    }

    pub fn start_screen_record_with_app(
        &self,
        movies_dir: &str,
        apk_path: &str,
        active_pkg: &str,
    ) -> Option<String> {
        if !self.runner.is_root_granted() {
            return None;
        }
        let mut st = self.record_lock.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(pid) = st.pid {
            if self.is_tracked_recording_pid_alive(pid) {
                return st.path.clone();
            }
            st.pid = None;
            st.path = None;
            if let Some(sf) = st.stop_file.take() {
                let _ = self
                    .runner
                    .execute(&format!("rm -f {} 2>/dev/null || true", quote_shell_arg(&sf)));
            }
        }

        let ts = format_file_timestamp_ms();
        let dir_clean = movies_dir.trim_end_matches('/');
        let file_path = format!("{}/GameSpace_{}.mp4", dir_clean, ts);
        let q_dir = quote_shell_arg(movies_dir);
        let q_path = quote_shell_arg(&file_path);
        let apk_trimmed = apk_path.trim();

        // Strategy 1: Root app_process recorder with internal gameplay audio & anti-lag scheduling
        if !apk_trimmed.is_empty() {
            let stop_file = format!("{}/.gamespace_rec_{}.stop", dir_clean, ts);
            let q_apk = quote_shell_arg(apk_trimmed);
            let q_stop = quote_shell_arg(&stop_file);
            let pkg_flag = match active_pkg.trim() {
                "" => String::new(),
                pkg => format!(" --pkg {}", quote_shell_arg(pkg)),
            };
            let app_cmd = format!(
                "mkdir -p {q_dir} && rm -f {q_stop} && \
SCHED=\"\"; \
command -v taskset >/dev/null 2>&1 && SCHED=\"taskset 7f\"; \
command -v nice >/dev/null 2>&1 && SCHED=\"$SCHED nice -n 10\"; \
if command -v setsid >/dev/null 2>&1; then \
CLASSPATH={q_apk} setsid $SCHED app_process / {ROOT_RECORDER_MAIN_CLASS} \
--output {q_path} --stop-file {q_stop} --max-dim 1280 --bitrate 7000000 --fps 60 --audio internal{pkg_flag} </dev/null >/dev/null 2>&1 & \
else \
CLASSPATH={q_apk} $SCHED app_process / {ROOT_RECORDER_MAIN_CLASS} \
--output {q_path} --stop-file {q_stop} --max-dim 1280 --bitrate 7000000 --fps 60 --audio internal{pkg_flag} </dev/null >/dev/null 2>&1 & \
fi; echo $!"
            );
            let out = self.runner.execute_and_get_output(&app_cmd);
            let pid = out
                .iter()
                .rev()
                .find_map(|l| l.trim().parse::<i32>().ok())
                .filter(|&p| p > 1);
            if let Some(pid) = pid {
                thread::sleep(Duration::from_millis(RECORDING_APP_VERIFY_WAIT_MS));
                if self.is_tracked_recording_pid_alive(pid) {
                    st.pid = Some(pid);
                    st.path = Some(file_path.clone());
                    st.stop_file = Some(stop_file);
                    return Some(file_path);
                }
                let _ = self.runner.execute(&format!(
                    "rm -f {} {} 2>/dev/null || true",
                    q_stop, q_path
                ));
            }
        }

        // Strategy 2: Anti-lag stock screenrecord fallback (pinned off Prime core + nice +10)
        let fallback_cmd = format!(
            "mkdir -p {q_dir} && \
SCHED=\"\"; \
command -v taskset >/dev/null 2>&1 && SCHED=\"taskset 7f\"; \
command -v nice >/dev/null 2>&1 && SCHED=\"$SCHED nice -n 10\"; \
if command -v setsid >/dev/null 2>&1; then \
setsid $SCHED screenrecord --time-limit 180 --size 1280x720 --bit-rate 6000000 {q_path} </dev/null >/dev/null 2>&1 & \
else \
$SCHED screenrecord --time-limit 180 --size 1280x720 --bit-rate 6000000 {q_path} </dev/null >/dev/null 2>&1 & \
fi; echo $!"
        );
        let out = self.runner.execute_and_get_output(&fallback_cmd);
        let pid = out
            .iter()
            .rev()
            .find_map(|l| l.trim().parse::<i32>().ok())
            .filter(|&p| p > 1)?;
        thread::sleep(Duration::from_millis(RECORDING_FALLBACK_VERIFY_WAIT_MS));
        if self.is_tracked_recording_pid_alive(pid) {
            st.pid = Some(pid);
            st.path = Some(file_path.clone());
            st.stop_file = None;
            Some(file_path)
        } else {
            None
        }
    }

    pub fn stop_screen_record(&self) -> Option<String> {
        let mut st = self.record_lock.lock().unwrap_or_else(|e| e.into_inner());
        let pid = st.pid?;
        let stop_file = st.stop_file.clone();
        if self.is_tracked_recording_pid_alive(pid) {
            let stop_cmd = match stop_file.as_deref() {
                Some(sf) => {
                    let q_sf = quote_shell_arg(sf);
                    format!(
                        "(touch {q_sf} 2>/dev/null || : > {q_sf} 2>/dev/null || true); kill -INT {pid} 2>/dev/null || true"
                    )
                }
                None => format!("kill -INT {} 2>/dev/null || true", pid),
            };
            let _ = self.runner.execute(&stop_cmd);
            for _ in 0..RECORDING_SIGINT_POLL_ATTEMPTS {
                thread::sleep(Duration::from_millis(RECORDING_POLL_SLICE_MS));
                if !self.is_tracked_recording_pid_alive(pid) {
                    break;
                }
            }
        }
        if self.is_tracked_recording_pid_alive(pid) {
            let _ = self
                .runner
                .execute(&format!("kill -TERM {} 2>/dev/null || true", pid));
            for _ in 0..RECORDING_SIGTERM_POLL_ATTEMPTS {
                thread::sleep(Duration::from_millis(RECORDING_POLL_SLICE_MS));
                if !self.is_tracked_recording_pid_alive(pid) {
                    break;
                }
            }
        }
        if self.is_tracked_recording_pid_alive(pid) {
            return None;
        }
        if let Some(sf) = stop_file.as_deref() {
            let _ = self
                .runner
                .execute(&format!("rm -f {} 2>/dev/null || true", quote_shell_arg(sf)));
        }
        st.pid = None;
        st.stop_file = None;
        st.path.take()
    }

    pub fn prepare_multi_window(&self, store: &JsonConfigStore) -> bool {
        if !self.runner.is_root_granted() {
            return false;
        }
        let mut ov = self.overrides_lock.lock().unwrap_or_else(|e| e.into_inner());
        let mut commands = Vec::new();
        let mut backup = store.snapshot().multi_window_backup;
        for key in MULTI_WINDOW_KEYS {
            let Some(value) = self.read_setting("global", key) else { return false };
            if value != "1" {
                backup.entry(key.to_string()).or_insert(value);
                commands.push(format!("settings put global {} 1 2>/dev/null", key));
            }
        }
        if commands.is_empty() {
            return true;
        }
        if store.update(|cfg| cfg.multi_window_backup = backup).is_err() {
            return false;
        }
        if self.runner.execute(&commands.join(" && ")) {
            return true;
        }
        self.restore_overrides_locked(store, &mut ov, true);
        false
    }

    pub fn restore_multi_window(&self, store: &JsonConfigStore) -> bool {
        let mut ov = self.overrides_lock.lock().unwrap_or_else(|e| e.into_inner());
        self.restore_overrides_locked(store, &mut ov, true)
    }

    pub fn launch_freeform_component(&self, store: &JsonConfigStore, component_name: &str) -> bool {
        if component_name.trim().is_empty() || !self.prepare_multi_window(store) {
            return false;
        }
        let out = self.runner.execute_merged(&format!(
            "am start --windowingMode 5 -n {}",
            quote_shell_arg(component_name)
        ));
        if !has_am_start_succeeded(&out) {
            self.restore_multi_window(store);
            return false;
        }

        // Best-effort polish: resize the launched freeform task to clean centered portrait bounds
        let pkg = component_name.split('/').next().unwrap_or("").trim();
        if !pkg.is_empty() {
            let dim_lines = self.runner.execute_and_get_output(
                "dumpsys window displays 2>/dev/null | grep -m1 'cur='; wm size 2>/dev/null",
            );
            if let Some((sw, sh)) = parse_display_dimensions(&dim_lines) {
                let (left, top, right, bottom) = compute_centered_portrait_freeform_bounds(sw, sh);
                let q_pkg = quote_shell_arg(pkg);
                let task_lines = self.runner.execute_and_get_output(&format!(
                    "(dumpsys activity tasks 2>/dev/null | grep -E 'Task\\{{|taskId='; am stack list 2>/dev/null) | grep -F {q_pkg} | head -n 8"
                ));
                if let Some(task_id) = parse_freeform_task_id(&task_lines, pkg) {
                    let _ = self.runner.execute(&format!(
                        "am task resize {} {} {} {} {} 2>/dev/null || true",
                        task_id, left, top, right, bottom
                    ));
                }
            }
        }
        true
    }

    pub fn restore_session_tool_overrides(&self, store: &JsonConfigStore) -> bool {
        let mut ov = self.overrides_lock.lock().unwrap_or_else(|e| e.into_inner());
        self.restore_overrides_locked(store, &mut ov, false)
    }

    fn restore_overrides_locked(&self, store: &JsonConfigStore, ov: &mut SessionOverrides, windows_only: bool) -> bool {
        let mut cmds = Vec::new();
        let backup = store.snapshot().multi_window_backup;
        for key in MULTI_WINDOW_KEYS {
            if let Some(value) = backup.get(key) {
                cmds.push(build_restore_setting_command("global", key, Some(value)));
            }
        }
        if !windows_only {
            if let Some(v) = &ov.brightness_mode_prev {
                cmds.push(build_restore_setting_command("system", "screen_brightness_mode", Some(v)));
            }
            if let Some(v) = &ov.zen_mode_prev {
                if v == "0" {
                    cmds.push("cmd notification set_dnd off 2>/dev/null".to_string());
                } else {
                    cmds.push(build_restore_setting_command("global", "zen_mode", Some(v)));
                }
            }
        }
        if cmds.is_empty() {
            return true;
        }
        let script = format!("rc=0\n{} || rc=1\n[ \"$rc\" -eq 0 ]", cmds.join(" || rc=1\n"));
        if !self.runner.execute(&script) {
            return false;
        }
        if !backup.is_empty() && store.update(|cfg| cfg.multi_window_backup.clear()).is_err() {
            return false;
        }
        if !windows_only {
            ov.brightness_mode_prev = None;
            ov.zen_mode_prev = None;
        }
        true
    }

    // --- Full Telemetry Collection ---

    pub fn collect_telemetry(
        &self,
        km: &mut KernelManager,
        active_pkg: Option<&str>,
        session_thermal_bypass_applied: bool,
        is_thermal_bypass_tripped: bool,
        screen_interactive: bool,
    ) -> Option<TelemetryData> {
        if !screen_interactive {
            return None;
        }
        let now_ms = self.epoch.elapsed().as_millis() as i64;

        let mut jni_attempted = false;
        let mut buf = [-1i64; 12];
        buf[8] = i64::MIN;
        let mut jni_ok = false;

        let can_jni = self
            .jni_breaker
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .is_allowed(now_ms);
        if can_jni {
            jni_attempted = true;
            let snap = km.read_telemetry_snapshot();
            buf = encode_telemetry_snapshot(&snap);
            jni_ok = true;
        }

        let core_selinux_denied = !jni_ok
            || buf[5] <= 0
            || buf[6] <= 0
            || buf[10] < 0
            || (buf[3] < 0 && self.runner.is_root_granted());
        let needs_cli = core_selinux_denied || buf[3] < 0;

        if jni_attempted {
            let mut cb = self.jni_breaker.lock().unwrap_or_else(|e| e.into_inner());
            if core_selinux_denied {
                cb.record_failure(now_ms);
            } else {
                cb.record_success();
            }
        }

        let status_json = if needs_cli && self.runner.is_root_granted() {
            self.exec_status_json()
        } else {
            None
        };

        let read_cpu_sysfs = |idx: u32| -> i32 {
            fs::read_to_string(format!(
                "/sys/devices/system/cpu/cpu{}/cpufreq/scaling_cur_freq",
                idx
            ))
            .ok()
            .and_then(|s| s.trim().parse::<i64>().ok())
            .map(|khz| (khz / 1000) as i32)
            .unwrap_or(0)
        };

        let cpu_little = if buf[0] > 0 {
            buf[0] as i32
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("cpuLittleMhz").and_then(Value::as_i64))
                .filter(|&v| v > 0)
                .map(|v| v as i32)
                .unwrap_or_else(|| read_cpu_sysfs(0))
        };
        let cpu_big = if buf[1] > 0 {
            buf[1] as i32
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("cpuBigMhz").and_then(Value::as_i64))
                .filter(|&v| v > 0)
                .map(|v| v as i32)
                .unwrap_or_else(|| read_cpu_sysfs(4))
        };
        let cpu_prime = if buf[2] > 0 {
            buf[2] as i32
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("cpuPrimeMhz").and_then(Value::as_i64))
                .filter(|&v| v > 0)
                .map(|v| v as i32)
                .unwrap_or_else(|| {
                    let s = read_cpu_sysfs(7);
                    if s > 0 {
                        s
                    } else if cpu_big > 0 {
                        cpu_big
                    } else {
                        cpu_little
                    }
                })
        };

        let gpu_mhz = if buf[3] >= 0 {
            buf[3] as i32
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("gpuMhz").and_then(Value::as_i64))
                .map(|v| v as i32)
                .unwrap_or(0)
        };
        let gpu_load_pct = if buf[4] >= 0 {
            buf[4] as i32
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("gpuLoadPct").and_then(Value::as_i64))
                .map(|v| v as i32)
                .unwrap_or(0)
        };

        let temp_soc = if buf[5] > 0 {
            sanitize_finite_f32(buf[5] as f64 / 1000.0, 0.0)
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("socTempC").and_then(Value::as_f64))
                .map(|v| sanitize_finite_f32(v, 0.0))
                .unwrap_or(0.0)
        };
        let temp_battery = if buf[6] > 0 {
            sanitize_finite_f32(buf[6] as f64 / 10.0, 0.0)
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("batTempC").and_then(Value::as_f64))
                .map(|v| sanitize_finite_f32(v, 0.0))
                .unwrap_or(0.0)
        };

        let volt_uv = if buf[7] > 0 {
            buf[7] as f64
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("voltageNowUv").and_then(Value::as_f64))
                .unwrap_or(0.0)
        };
        let curr_ua = if buf[8] != i64::MIN {
            buf[8] as f64
        } else {
            status_json
                .as_ref()
                .and_then(|v| v.get("currentNowUa").and_then(Value::as_f64))
                .unwrap_or(0.0)
        };
        let power_watt = if volt_uv > 0.0 {
            sanitize_finite_f32(((volt_uv / 1_000_000.0) * (curr_ua / 1_000_000.0)).abs(), 0.0)
        } else {
            0.0
        };

        let is_bypass = match buf[10] {
            1 => true,
            0 => false,
            _ => status_json
                .as_ref()
                .and_then(|v| v.get("chargeStop").and_then(Value::as_bool))
                .unwrap_or(false),
        };
        let is_throttling_disabled = resolve_throttling_disabled(
            status_json.as_ref(),
            session_thermal_bypass_applied,
            is_thermal_bypass_tripped,
        );

        let fps = self.sample_fps(active_pkg, now_ms);
        let frame_time_ms = if fps > 0 { 1000.0 / fps as f32 } else { 0.0 };

        Some(TelemetryData {
            fps,
            frame_time_ms,
            cpu_little_mhz: cpu_little,
            cpu_big_mhz: cpu_big,
            cpu_prime_mhz: cpu_prime,
            cpu_temp: temp_soc,
            gpu_mhz,
            gpu_load_pct,
            temp_soc,
            temp_battery,
            power_watt,
            is_bypass_charging: is_bypass,
            is_throttling_disabled,
        })
    }

    fn sample_fps(&self, active_pkg: Option<&str>, now_ms: i64) -> i32 {
        if !self.runner.is_root_granted() {
            return 0;
        }
        let mut st = self.fps_state.lock().unwrap_or_else(|e| e.into_inner());
        let pkg_norm = active_pkg.map(str::trim).filter(|s| !s.is_empty());
        let pkg_changed = st.cached_layer_pkg.as_deref() != pkg_norm;

        if pkg_changed || st.layer_refresh_counter % 5 == 0 {
            let list_out = self
                .runner
                .execute_and_get_output("dumpsys SurfaceFlinger --list 2>/dev/null");
            let selected = select_target_layer(&list_out, pkg_norm);
            if pkg_changed || selected != st.cached_layer_name {
                st.cached_layer_pkg = pkg_norm.map(ToString::to_string);
                st.cached_layer_name = selected;
                st.unsupported_latency_layer = None;
                st.last_frame_count = 0;
                st.last_sample_time_ms = 0;
                st.current_fps = 0;
            }
        }
        st.layer_refresh_counter = st.layer_refresh_counter.wrapping_add(1);

        if let Some(layer) = st.cached_layer_name.clone() {
            let skip_latency = st.unsupported_latency_layer.as_deref() == Some(layer.as_str())
                && st.latency_tick % 5 != 0;
            st.latency_tick = st.latency_tick.wrapping_add(1);
            if !skip_latency {
                let lat_cmd = format!(
                    "dumpsys SurfaceFlinger --latency {} 2>/dev/null",
                    quote_shell_arg(&layer)
                );
                let lat_out = self.runner.execute_and_get_output(&lat_cmd);
                let parsed = parse_latency_output(&lat_out, presentation_now_ns().unwrap_or(0));
                if parsed.mark_unsupported {
                    st.unsupported_latency_layer = Some(layer);
                } else {
                    st.unsupported_latency_layer = None;
                    st.current_fps = parsed.fps;
                    return parsed.fps;
                }
            }
        }

        // Frame-dump fallback
        st.frame_dump_tick = st.frame_dump_tick.wrapping_add(1);
        if st.frame_dump_tick % 2 == 1
            && st.last_sample_time_ms > 0
            && (now_ms - st.last_sample_time_ms) <= 2500
        {
            return st.current_fps;
        }
        let pat = build_scoped_frame_dump_pattern(st.cached_layer_name.as_deref(), pkg_norm);
        let max_frame = self.query_frame_dump_max(&pat).or_else(|| {
            if st.cached_layer_name.is_some() && pkg_norm.is_some() {
                let broad = build_posix_ere_surface_pattern(pkg_norm);
                self.query_frame_dump_max(&broad)
            } else {
                None
            }
        });
        let res = compute_frame_dump_fps(
            max_frame.unwrap_or(0),
            now_ms,
            st.last_frame_count,
            st.last_sample_time_ms,
            st.current_fps,
        );
        st.current_fps = res.next_current_fps;
        st.last_frame_count = res.next_last_frame_count;
        st.last_sample_time_ms = res.next_last_sample_time_ms;
        res.fps
    }

    fn query_frame_dump_max(&self, ere_pattern: &str) -> Option<i64> {
        let cmd = format!(
            "dumpsys SurfaceFlinger 2>/dev/null | grep -A 2 -E -i {} | grep -oE 'frame=[0-9]+'",
            quote_shell_arg(ere_pattern)
        );
        let lines = self.runner.execute_and_get_output(&cmd);
        let mut best: Option<i64> = None;
        for line in lines {
            if let Some(num) = line.trim().strip_prefix("frame=") {
                if let Ok(v) = num.parse::<i64>() {
                    best = Some(best.map_or(v, |b| b.max(v)));
                }
            }
        }
        best
    }

    pub fn capture_diagnostic_bundle(
        &self,
        logger: &LiveLogger,
        header: &str,
        exit_reasons_section: &str,
    ) -> Option<String> {
        let mut body = String::with_capacity(8192);
        body.push_str("=== AGATE GAME SPACE CAPTURE ===\n");
        body.push_str(header);
        if !header.ends_with('\n') {
            body.push('\n');
        }
        body.push_str(&format!("rootGranted={}\n\n", self.runner.is_root_granted()));
        if !exit_reasons_section.is_empty() {
            body.push_str("=== APPLICATION EXIT REASONS ===\n");
            body.push_str(exit_reasons_section);
            body.push_str("\n\n");
        }
        body.push_str("=== LIVE LOG TAIL (150) ===\n");
        for line in logger.read_tail(150) {
            body.push_str(&line);
            body.push('\n');
        }
        if self.runner.is_root_granted() {
            body.push_str("\n=== CLI STATUS ===\n");
            for l in self.exec_cli_args_output(&["status", "--json"]) {
                body.push_str(&l);
                body.push('\n');
            }
            body.push_str("\n=== PPM POLICY ===\n");
            for l in self
                .runner
                .execute_and_get_output("cat /proc/ppm/policy_status 2>/dev/null")
            {
                body.push_str(&l);
                body.push('\n');
            }
            body.push_str("\n=== THERMAL CLABCCT ===\n");
            body.push_str(
                &self
                    .runner
                    .read_command("head -n 1 /proc/driver/thermal/clabcct 2>/dev/null"),
            );
            body.push('\n');
            body.push_str("\n=== LOGCAT (200) ===\n");
            for l in self
                .runner
                .execute_and_get_output("logcat -d -v time -t 200 2>/dev/null")
            {
                body.push_str(&l);
                body.push('\n');
            }
            body.push_str("\n=== DMESG (60) ===\n");
            for l in self
                .runner
                .execute_and_get_output("dmesg 2>/dev/null | tail -n 60")
            {
                body.push_str(&l);
                body.push('\n');
            }
        }
        logger
            .write_capture_bundle(&body)
            .map(|p| p.to_string_lossy().into_owned())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::logger::unique_test_dir;
    use crate::root_shell::ShellExecResult;

    struct MockRunner {
        root: bool,
        commands: Mutex<Vec<String>>,
        handler: Box<dyn Fn(&str) -> ShellExecResult + Send + Sync>,
    }

    impl CommandRunner for MockRunner {
        fn is_root_granted(&self) -> bool {
            self.root
        }
        fn run_command(&self, command: &str) -> ShellExecResult {
            self.commands.lock().unwrap().push(command.to_string());
            (self.handler)(command)
        }
    }

    #[test]
    fn failed_backup_never_changes_settings_or_erases_defaults() {
        let dir = unique_test_dir("diagnostics_unwritable");
        fs::create_dir_all(&dir).unwrap();
        let blocked = dir.join("not-a-directory");
        fs::write(&blocked, "original").unwrap();
        let store = JsonConfigStore::open(&blocked);
        let runner = Arc::new(MockRunner {
            root: true,
            commands: Mutex::new(Vec::new()),
            handler: Box::new(|cmd| {
                assert!(cmd.starts_with("settings get "));
                ShellExecResult { success: true, stdout: vec!["1".into()], ..Default::default() }
            }),
        });
        let engine = EngineOrchestrator::new(runner.clone());
        assert!(!engine.disable_all_telemetry(&store));
        assert!(!engine.restore_telemetry(&store));
        assert_eq!(runner.commands.lock().unwrap().len(), 4);
        assert!(store.snapshot().telemetry_settings_backup.is_none());
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn invalid_config_cannot_be_replaced_by_default_settings() {
        let dir = unique_test_dir("config_preserve");
        let path = JsonConfigStore::open(&dir).path().to_owned();
        fs::write(&path, "{incomplete").unwrap();
        let store = JsonConfigStore::open(&dir);
        assert!(store.update(|cfg| cfg.multi_window_backup.clear()).is_err());
        assert_eq!(fs::read_to_string(&path).unwrap(), "{incomplete");
        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn window_restore_retries_without_losing_originals() {
        let fail = Arc::new(AtomicBool::new(true));
        let failed_once = fail.clone();
        let runner = Arc::new(MockRunner {
            root: true,
            commands: Mutex::new(Vec::new()),
            handler: Box::new(move |cmd| {
                let mut result = ShellExecResult { success: true, ..Default::default() };
                if cmd.starts_with("settings get global ") {
                    result.stdout.push(if cmd.contains("freeform") { "null" } else { "0" }.into());
                }
                if cmd.starts_with("rc=0") {
                    result.success = !failed_once.swap(false, Ordering::SeqCst);
                }
                result
            }),
        });
        let engine = EngineOrchestrator::new(runner.clone());
        let dir = unique_test_dir("window_recovery");
        let store = JsonConfigStore::open(&dir);
        assert!(engine.prepare_multi_window(&store));
        assert!(!engine.restore_multi_window(&store));
        // Simulate OS process death before the next attempt.
        let store = JsonConfigStore::open(&dir);
        let engine = EngineOrchestrator::new(runner.clone());
        assert_eq!(store.snapshot().multi_window_backup.len(), 3);
        assert!(engine.restore_session_tool_overrides(&store));
        assert!(engine.restore_multi_window(&store));
        assert!(JsonConfigStore::open(&dir).snapshot().multi_window_backup.is_empty());
        let _ = fs::remove_dir_all(dir);
        let cmds = runner.commands.lock().unwrap();
        let retries: Vec<_> = cmds.iter().filter(|cmd| cmd.starts_with("rc=0")).collect();
        assert_eq!(retries.len(), 2);
        assert_eq!(retries[0], retries[1]);
        assert!(retries[0].contains("delete global enable_freeform_support"));
        assert!(retries[0].contains("put global enable_non_resizable_multi_window '0'"));
        assert!(retries[0].contains("put global force_resizable_activities '0'"));
    }

    #[test]
    fn diagnostics_backup_verify_and_restore_round_trip() {
        let dir = unique_test_dir("agate_diag_test");
        let store = JsonConfigStore::open(&dir);
        let settings = Arc::new(Mutex::new(BTreeMap::from([
            ("global:usage_and_diagnostics_enabled".to_string(), "1".to_string()),
            ("global:checkin_usage_logging_enabled".to_string(), "null".to_string()),
            ("global:send_action_app_error".to_string(), "1".to_string()),
            ("secure:send_action_app_error".to_string(), "null".to_string()),
        ])));
        let s_clone = Arc::clone(&settings);
        let runner = Arc::new(MockRunner {
            root: true,
            commands: Mutex::new(Vec::new()),
            handler: Box::new(move |cmd| {
                if let Some(rest) = cmd.strip_prefix("settings get ") {
                    let parts: Vec<&str> = rest.split_whitespace().collect();
                    let k = format!("{}:{}", parts[0], parts[1]);
                    let val = s_clone.lock().unwrap().get(&k).cloned().unwrap_or_default();
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec![val],
                        stderr: vec![],
                    };
                }
                if cmd.contains("settings put") && cmd.contains(" 0 ") {
                    let mut map = s_clone.lock().unwrap();
                    for v in map.values_mut() {
                        *v = "0".to_string();
                    }
                }
                ShellExecResult {
                    success: true,
                    exit_code: 0,
                    stdout: vec![],
                    stderr: vec![],
                }
            }),
        });

        let orch = EngineOrchestrator::new(runner.clone());
        assert!(orch.disable_all_telemetry(&store));
        assert!(store.snapshot().telemetry_settings_backup.is_some());

        let report = orch.run_live_verification();
        assert_eq!(report.total_checked, 4);
        assert_eq!(report.total_blocked, 4);

        let repair = orch.repair_legacy_telemetry(&store);
        assert!(repair.ok);
        assert_eq!(repair.changes.len(), 4);
        assert!(repair.changes[0].contains("Restored global setting"));
        assert!(repair.changes[1].contains("Deleted global setting"));
        assert!(store.snapshot().telemetry_settings_backup.is_none());

        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn sidebar_overrides_capture_once_and_restore_cleanly() {
        let runner = Arc::new(MockRunner {
            root: true,
            commands: Mutex::new(Vec::new()),
            handler: Box::new(|cmd| {
                if cmd.starts_with("settings get global") && !cmd.contains("zen_mode") {
                    return ShellExecResult { success: true, stdout: vec!["null".into()], ..Default::default() };
                }
                if cmd.contains("max_brightness") {
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["4095".to_string()],
                        stderr: vec![],
                    };
                }
                if cmd.contains("screen_brightness_mode") && cmd.starts_with("settings get") {
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["1".to_string()],
                        stderr: vec![],
                    };
                }
                if cmd.contains("zen_mode") && cmd.starts_with("settings get") {
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["0".to_string()],
                        stderr: vec![],
                    };
                }
                if cmd.starts_with("am start --windowingMode 5") {
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["Starting: Intent { cmp=com.app/.Main }".to_string()],
                        stderr: vec![],
                    };
                }
                ShellExecResult {
                    success: true,
                    exit_code: 0,
                    stdout: vec![],
                    stderr: vec![],
                }
            }),
        });
        let orch = EngineOrchestrator::new(runner.clone());
        assert!(orch.set_brightness_fraction(0.5, Some(255)));
        assert!(orch.set_dnd_enabled(true));
        let dir = unique_test_dir("freeform_overrides");
        let store = JsonConfigStore::open(&dir);
        assert!(orch.launch_freeform_component(&store, "com.app/.Main"));
        assert!(orch.restore_session_tool_overrides(&store));
        let _ = fs::remove_dir_all(dir);

        let cmds = runner.commands.lock().unwrap();
        let restore_cmd = cmds.last().unwrap();
        assert!(restore_cmd.contains("settings put system screen_brightness_mode '1'"));
        assert!(restore_cmd.contains("cmd notification set_dnd off"));
        assert!(restore_cmd.contains("settings delete global enable_freeform_support"));
    }

    #[test]
    fn set_display_saturation_routes_cli_boost_and_restore() {
        let dir = unique_test_dir("agate_sat_bridge_test");
        let fake_cli = dir.join(CLI_LIB_NAME);
        fs::write(&fake_cli, b"cli").unwrap();

        let runner = Arc::new(MockRunner {
            root: true,
            commands: Mutex::new(Vec::new()),
            handler: Box::new(|_| ShellExecResult {
                success: true,
                exit_code: 0,
                stdout: vec![],
                stderr: vec![],
            }),
        });
        let orch = EngineOrchestrator::new(runner.clone());
        orch.set_native_lib_dir(dir.to_str().unwrap());

        assert!(orch.set_display_saturation(1.45));
        assert!(orch.set_display_saturation(1.0));
        assert!(orch.set_display_saturation(f32::NAN));
        assert!(orch.set_display_saturation(2.5));

        let cmds = runner.commands.lock().unwrap();
        assert!(cmds.iter().any(|c| c.contains("'saturation' '1.45'")));
        assert!(cmds.iter().any(|c| c.contains("'saturation' 'restore'")));
        assert!(cmds.iter().any(|c| c.contains("'saturation' '2.00'")));

        let _ = fs::remove_dir_all(dir);
    }

    #[test]
    fn screen_record_with_app_launches_root_recorder_and_cleanly_stops() {
        let alive = Arc::new(AtomicBool::new(false));
        let alive_c = Arc::clone(&alive);
        let runner = Arc::new(MockRunner {
            root: true,
            commands: Mutex::new(Vec::new()),
            handler: Box::new(move |cmd| {
                if cmd.contains("RootScreenRecorderMain") && cmd.contains("app_process") {
                    alive_c.store(true, Ordering::SeqCst);
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["4242".to_string()],
                        stderr: vec![],
                    };
                }
                if cmd.contains("/proc/4242/cmdline") {
                    let stdout = if alive_c.load(Ordering::SeqCst) {
                        vec![
                            "/system/bin/app_process64 / com.agate.gamebooster.recorder.RootScreenRecorderMain --output /sdcard/Movies/GameSpace.mp4".to_string(),
                        ]
                    } else {
                        vec![]
                    };
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout,
                        stderr: vec![],
                    };
                }
                if cmd.contains("kill -INT 4242") {
                    alive_c.store(false, Ordering::SeqCst);
                }
                ShellExecResult {
                    success: true,
                    exit_code: 0,
                    stdout: vec![],
                    stderr: vec![],
                }
            }),
        });

        let orch = EngineOrchestrator::new(runner.clone());
        let path = orch
            .start_screen_record_with_app(
                "/sdcard/Movies/GameSpace",
                "/data/app/base.apk",
                "com.miHoYo.GenshinImpact",
            )
            .expect("expected RootScreenRecorderMain start to succeed");
        assert!(path.starts_with("/sdcard/Movies/GameSpace/GameSpace_"));
        assert!(path.ends_with(".mp4"));
        assert_eq!(orch.is_screen_record_running(), (true, None));

        let stopped = orch.stop_screen_record().expect("expected stop to return path");
        assert_eq!(stopped, path);
        assert_eq!(orch.is_screen_record_running(), (false, None));

        let cmds = runner.commands.lock().unwrap();
        let launch_cmd = cmds
            .iter()
            .find(|c| c.contains("RootScreenRecorderMain"))
            .expect("missing app_process launch command");
        assert!(launch_cmd.contains("taskset 7f"));
        assert!(launch_cmd.contains("nice -n 10"));
        assert!(launch_cmd.contains("CLASSPATH='/data/app/base.apk'"));
        assert!(launch_cmd.contains("--max-dim 1280 --bitrate 7000000 --fps 60 --audio internal"));
        assert!(launch_cmd.contains("--pkg 'com.miHoYo.GenshinImpact'"));
        assert!(launch_cmd.contains("--stop-file '/sdcard/Movies/GameSpace/.gamespace_rec_"));

        let stop_cmd = cmds
            .iter()
            .find(|c| c.contains("kill -INT 4242"))
            .expect("missing stop command");
        assert!(stop_cmd.contains("touch '/sdcard/Movies/GameSpace/.gamespace_rec_"));

        let cleanup_cmd = cmds
            .iter()
            .rev()
            .find(|c| c.contains("rm -f '/sdcard/Movies/GameSpace/.gamespace_rec_"))
            .expect("missing stop-file cleanup on completion");
        assert!(cleanup_cmd.contains(".stop'"));
    }

    #[test]
    fn screen_record_with_app_falls_back_to_antilag_screenrecord_when_app_recorder_dies() {
        let fb_alive = Arc::new(AtomicBool::new(false));
        let fb_c = Arc::clone(&fb_alive);
        let runner = Arc::new(MockRunner {
            root: true,
            commands: Mutex::new(Vec::new()),
            handler: Box::new(move |cmd| {
                if cmd.contains("RootScreenRecorderMain") {
                    // Simulate app_process returning a PID that exits immediately before verification
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["5100".to_string()],
                        stderr: vec![],
                    };
                }
                if cmd.contains("/proc/5100/cmdline") {
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec![],
                        stderr: vec![],
                    };
                }
                if cmd.contains("screenrecord --time-limit 180 --size 1280x720 --bit-rate 6000000") {
                    fb_c.store(true, Ordering::SeqCst);
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["5200".to_string()],
                        stderr: vec![],
                    };
                }
                if cmd.contains("/proc/5200/cmdline") {
                    let stdout = if fb_c.load(Ordering::SeqCst) {
                        vec!["/system/bin/screenrecord --time-limit 180 --size 1280x720 --bit-rate 6000000 /sdcard/out.mp4".to_string()]
                    } else {
                        vec![]
                    };
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout,
                        stderr: vec![],
                    };
                }
                if cmd.contains("kill -INT 5200") {
                    fb_c.store(false, Ordering::SeqCst);
                }
                ShellExecResult {
                    success: true,
                    exit_code: 0,
                    stdout: vec![],
                    stderr: vec![],
                }
            }),
        });

        let orch = EngineOrchestrator::new(runner.clone());
        let path = orch
            .start_screen_record_with_app("/sdcard/Movies", "/data/app/base.apk", "")
            .expect("expected screenrecord fallback to succeed");
        assert!(path.ends_with(".mp4"));
        assert_eq!(orch.stop_screen_record(), Some(path));

        let cmds = runner.commands.lock().unwrap();
        let fb_cmd = cmds
            .iter()
            .find(|c| c.contains("screenrecord --time-limit 180 --size 1280x720 --bit-rate 6000000"))
            .expect("expected fallback screenrecord command");
        assert!(fb_cmd.contains("taskset 7f"));
        assert!(fb_cmd.contains("nice -n 10"));
    }

    #[test]
    fn launch_freeform_component_best_effort_resizes_to_centered_portrait_bounds() {
        let runner = Arc::new(MockRunner {
            root: true,
            commands: Mutex::new(Vec::new()),
            handler: Box::new(|cmd| {
                if cmd.starts_with("settings get global") {
                    return ShellExecResult { success: true, stdout: vec!["1".into()], ..Default::default() };
                }
                if cmd.starts_with("am start --windowingMode 5") {
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["Starting: Intent { cmp=com.whatsapp/.Main }".to_string()],
                        stderr: vec![],
                    };
                }
                if cmd.contains("dumpsys window displays") {
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["init=1080x2400 cur=2400x1080".to_string()],
                        stderr: vec![],
                    };
                }
                if cmd.contains("dumpsys activity tasks") {
                    return ShellExecResult {
                        success: true,
                        exit_code: 0,
                        stdout: vec!["  Task{12ab #77 type=standard A=10123:com.whatsapp}".to_string()],
                        stderr: vec![],
                    };
                }
                ShellExecResult {
                    success: true,
                    exit_code: 0,
                    stdout: vec![],
                    stderr: vec![],
                }
            }),
        });

        let orch = EngineOrchestrator::new(runner.clone());
        let dir = unique_test_dir("freeform_bounds");
        assert!(orch.launch_freeform_component(&JsonConfigStore::open(&dir), "com.whatsapp/.Main"));
        let _ = fs::remove_dir_all(dir);

        let cmds = runner.commands.lock().unwrap();
        let resize_cmd = cmds
            .iter()
            .find(|c| c.starts_with("am task resize 77 "))
            .expect("expected am task resize for task 77");
        let (l, t, r, b) = compute_centered_portrait_freeform_bounds(2400, 1080);
        assert!(resize_cmd.contains(&format!("am task resize 77 {} {} {} {}", l, t, r, b)));
    }
}
