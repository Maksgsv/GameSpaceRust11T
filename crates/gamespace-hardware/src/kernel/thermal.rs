use crate::error::Result;
use crate::kernel::io::{
    is_system_process_stopped, read_node, signal_system_processes_by_name, write_if_exists,
};

pub const SSPM_THERMAL_THROTTLE: &str = "/proc/driver/thermal/sspm_thermal_throttle";
pub const CLBCCT: &str = "/proc/driver/thermal/clbcct";
pub const CLABCCT: &str = "/proc/driver/thermal/clabcct";
pub const CLABCCT_LCMOFF: &str = "/proc/driver/thermal/clabcct_lcmoff";
pub const PPM_THERMAL_LIMIT: &str = "/proc/ppm/policy/thermal_limit";

pub const STOCK_SSPM_THERMAL_THROTTLE: &str = "0";
pub const STOCK_CLBCCT: &str = "0 1000 500 0";
pub const BYPASS_CLBCCT: &str = "0 -1 -1 -1";
pub const STOCK_CLABCCT: &str = "48000 1000 3000 10000 3000 200 0 3000 200 1";
pub const BYPASS_CLABCCT: &str = "99000 1000 3000 10000 10000 10000 0 3000 200 1";
pub const STOCK_CLABCCT_LCMOFF: &str = "0 48000 1000 3000 10000 3000 200";
pub const BYPASS_CLABCCT_LCMOFF: &str = "0 99000 1000 3000 10000 10000 10000";
pub const STOCK_PPM_THERMAL_LIMIT: &str = "0";

const THERMAL_DAEMONS: [&str; 2] = ["mi_thermald", "thermalloadalgod"];
const CLABCCT_BYPASS_THRESHOLD_MC: i32 = 90_000;

#[cfg(unix)]
const SIGSTOP: i32 = libc::SIGSTOP;
#[cfg(unix)]
const SIGCONT: i32 = libc::SIGCONT;
#[cfg(not(unix))]
const SIGSTOP: i32 = 19;
#[cfg(not(unix))]
const SIGCONT: i32 = 18;

pub fn sanitize_sspm_value(raw: Option<&str>) -> &str {
    // Kernel /proc/driver/thermal/sspm_thermal_throttle prints "tscpu_sspm_thermal_throttle:%d\n".
    let trimmed = raw.map(str::trim);
    let val = trimmed
        .and_then(|s| s.strip_prefix("tscpu_sspm_thermal_throttle:"))
        .map(str::trim)
        .or(trimmed);
    match val {
        Some("0") => "0",
        Some("1") => "1",
        _ => STOCK_SSPM_THERMAL_THROTTLE,
    }
}

pub fn parse_clabcct_target_mc(content: &str) -> Option<i32> {
    let first_line = content.lines().next()?;
    let mut tokens = first_line.split_whitespace();
    let first = tokens.next().and_then(|t| t.parse::<i32>().ok());
    if let Some(v) = first.filter(|&v| v >= 10_000) {
        return Some(v);
    }
    tokens
        .next()
        .and_then(|t| t.parse::<i32>().ok())
        .filter(|&v| v >= 10_000)
}

pub struct ThermalController;

impl ThermalController {
    fn signal_daemons(signal: i32, action: &str) {
        for daemon in THERMAL_DAEMONS {
            let count = signal_system_processes_by_name(daemon, signal);
            if count > 0 {
                log::debug!("{} {} ({} process(es))", action, daemon, count);
            }
        }
    }

    pub fn pause_thermal_daemons() {
        Self::signal_daemons(SIGSTOP, "Paused");
    }

    pub fn resume_thermal_daemons() {
        Self::signal_daemons(SIGCONT, "Resumed");
    }

    pub fn is_bypass_active_live() -> bool {
        if let Ok(content) = read_node(CLABCCT) {
            if parse_clabcct_target_mc(&content)
                .is_some_and(|mc| mc >= CLABCCT_BYPASS_THRESHOLD_MC)
            {
                return true;
            }
        }
        THERMAL_DAEMONS
            .iter()
            .any(|name| is_system_process_stopped(name))
    }

    pub fn disable_thermal_throttling() -> Result<()> {
        Self::disable_thermal_throttling_with_sspm(None)
    }

    pub fn disable_thermal_throttling_with_sspm(sspm_stock: Option<&str>) -> Result<()> {
        Self::pause_thermal_daemons();
        let res = (|| -> Result<()> {
            for (path, val) in [
                (SSPM_THERMAL_THROTTLE, "0"),
                (CLBCCT, BYPASS_CLBCCT),
                (CLABCCT, BYPASS_CLABCCT),
                (CLABCCT_LCMOFF, BYPASS_CLABCCT_LCMOFF),
                (PPM_THERMAL_LIMIT, "0"),
            ] {
                write_if_exists(path, &format!("{}\n", val))?;
            }
            Ok(())
        })();
        if res.is_err() {
            let _ = Self::restore_thermal_defaults_with_sspm(sspm_stock);
            return res;
        }
        log::info!("Thermal throttling limits disabled for active game session");
        Ok(())
    }

    pub fn restore_thermal_defaults() -> Result<()> {
        Self::restore_thermal_defaults_with_sspm(None)
    }

    pub fn restore_thermal_defaults_with_sspm(sspm_stock: Option<&str>) -> Result<()> {
        let sspm_val = sanitize_sspm_value(sspm_stock);
        let mut first_err = None;

        // Restore all thermal procfs nodes BEFORE sending SIGCONT so resumed daemons
        // never observe stale 99000 mC bypass values.
        for (path, val) in [
            (SSPM_THERMAL_THROTTLE, sspm_val),
            (CLBCCT, STOCK_CLBCCT),
            (CLABCCT, STOCK_CLABCCT),
            (CLABCCT_LCMOFF, STOCK_CLABCCT_LCMOFF),
            (PPM_THERMAL_LIMIT, STOCK_PPM_THERMAL_LIMIT),
        ] {
            if let Err(e) = write_if_exists(path, &format!("{}\n", val)) {
                log::warn!("Thermal restore node write warning at {}: {}", path, e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
        }

        if let Ok(content) = read_node(CLABCCT) {
            if let Some(actual) = parse_clabcct_target_mc(&content) {
                if actual != 48_000 {
                    log::warn!(
                        "clabcct target_temp readback mismatch: got {}, expected 48000",
                        actual
                    );
                }
            }
        }

        // Unconditionally resume thermal daemons even if one of the node writes failed.
        Self::resume_thermal_daemons();

        match first_err {
            Some(e) => Err(e),
            None => {
                log::info!("Restored stock kernel thermal parameters");
                Ok(())
            }
        }
    }
}
