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
    match raw.map(str::trim) {
        Some("0") => "0",
        Some("1") => "1",
        _ => STOCK_SSPM_THERMAL_THROTTLE,
    }
}

pub fn parse_clabcct_target_mc(content: &str) -> Option<i32> {
    let first_line = content.lines().next()?;
    let mut tokens = first_line.split_whitespace();
    let first = tokens.next();
    let second = tokens.next();
    if let Some(v) = first.and_then(|t| t.parse::<i32>().ok()) {
        if v >= 10_000 {
            return Some(v);
        }
    }
    second
        .and_then(|t| t.parse::<i32>().ok())
        .filter(|&v| v >= 10_000)
}

pub struct ThermalController;

impl ThermalController {
    pub fn pause_thermal_daemons() {
        for daemon in THERMAL_DAEMONS {
            let count = signal_system_processes_by_name(daemon, SIGSTOP);
            if count > 0 {
                log::debug!("Paused {} ({} process(es))", daemon, count);
            }
        }
    }

    pub fn resume_thermal_daemons() {
        for daemon in THERMAL_DAEMONS {
            let count = signal_system_processes_by_name(daemon, SIGCONT);
            if count > 0 {
                log::debug!("Resumed {} ({} process(es))", daemon, count);
            }
        }
    }

    pub fn is_bypass_active_live() -> bool {
        if let Ok(content) = read_node(CLABCCT) {
            if let Some(target_mc) = parse_clabcct_target_mc(&content) {
                if target_mc >= CLABCCT_BYPASS_THRESHOLD_MC {
                    return true;
                }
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
            write_if_exists(SSPM_THERMAL_THROTTLE, "0\n")?;
            write_if_exists(CLBCCT, &format!("{}\n", BYPASS_CLBCCT))?;
            write_if_exists(CLABCCT, &format!("{}\n", BYPASS_CLABCCT))?;
            write_if_exists(CLABCCT_LCMOFF, &format!("{}\n", BYPASS_CLABCCT_LCMOFF))?;
            write_if_exists(PPM_THERMAL_LIMIT, "0\n")?;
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

        // Always restore all kernel thermal procfs nodes BEFORE sending SIGCONT so
        // resumed daemons never observe stale 99000 mC bypass values or have their
        // newly computed throttle budgets overwritten by idle stock defaults.
        let results = [
            write_if_exists(SSPM_THERMAL_THROTTLE, &format!("{}\n", sspm_val)),
            write_if_exists(CLBCCT, &format!("{}\n", STOCK_CLBCCT)),
            write_if_exists(CLABCCT, &format!("{}\n", STOCK_CLABCCT)),
            write_if_exists(CLABCCT_LCMOFF, &format!("{}\n", STOCK_CLABCCT_LCMOFF)),
            write_if_exists(PPM_THERMAL_LIMIT, &format!("{}\n", STOCK_PPM_THERMAL_LIMIT)),
        ];

        Self::verify_clabcct_target(48000);

        // Unconditionally resume thermal daemons even if one of the node writes failed.
        Self::resume_thermal_daemons();

        let mut first_err = None;
        for res in results {
            if let Err(e) = res {
                log::warn!("Thermal restore node write warning: {}", e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
        }

        match first_err {
            Some(e) => Err(e),
            None => {
                log::info!("Restored stock kernel thermal parameters");
                Ok(())
            }
        }
    }

    fn verify_clabcct_target(expected_temp_mc: i32) {
        if let Ok(content) = read_node(CLABCCT) {
            if let Some(actual) = parse_clabcct_target_mc(&content) {
                if actual != expected_temp_mc {
                    log::warn!(
                        "clabcct target_temp readback mismatch: got {}, expected {}",
                        actual,
                        expected_temp_mc
                    );
                }
            }
        }
    }
}
