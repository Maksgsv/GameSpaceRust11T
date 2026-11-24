use crate::error::Result;
use crate::kernel::io::{
    read_node, signal_processes_by_name, write_if_exists, ThermalZones,
};

pub const SSPM_THERMAL_THROTTLE: &str = "/proc/driver/thermal/sspm_thermal_throttle";
pub const CLBCCT: &str = "/proc/driver/thermal/clbcct";
pub const CLABCCT: &str = "/proc/driver/thermal/clabcct";
pub const CLABCCT_LCMOFF: &str = "/proc/driver/thermal/clabcct_lcmoff";
pub const PPM_THERMAL_LIMIT: &str = "/proc/ppm/policy/thermal_limit";

// Verified clean-boot stock values from Xiaomi 11T (agate) & mtk_cooler_bcct.c parser contracts:
// - clbcct write format: "<klog_on> <limit0> <limit1> <limit2>" (-1 disables cooler limiting)
// - clabcct write format: ">=6 ints: target_temp kp ki kd max_cur min_cur input_lim_on min_input hw_sol poll_mult"
// - clabcct_lcmoff write format: ">=7 ints: lcmoff_enable target_temp kp ki kd max_cur min_cur"
pub const STOCK_SSPM_THERMAL_THROTTLE: &str = "0";
pub const STOCK_CLBCCT: &str = "0 1000 500 0";
pub const BYPASS_CLBCCT: &str = "0 -1 -1 -1";
pub const STOCK_CLABCCT: &str = "48000 1000 3000 10000 3000 200 0 3000 200 1";
pub const BYPASS_CLABCCT: &str = "99000 1000 3000 10000 10000 10000 0 3000 200 1";
pub const STOCK_CLABCCT_LCMOFF: &str = "0 48000 1000 3000 10000 3000 200";
pub const BYPASS_CLABCCT_LCMOFF: &str = "0 99000 1000 3000 10000 10000 10000";
pub const STOCK_PPM_THERMAL_LIMIT: &str = "0";

#[cfg(unix)]
const SIGSTOP: i32 = libc::SIGSTOP;
#[cfg(unix)]
const SIGCONT: i32 = libc::SIGCONT;
#[cfg(not(unix))]
const SIGSTOP: i32 = 19;
#[cfg(not(unix))]
const SIGCONT: i32 = 18;

pub struct ThermalController;

impl ThermalController {
    /// Pauses vendor thermal daemons (`SIGSTOP`) via direct `/proc` scan.
    pub fn pause_thermal_daemons() {
        for daemon in ["mi_thermald", "thermalloadalgod"] {
            let count = signal_processes_by_name(daemon, SIGSTOP);
            if count > 0 {
                log::debug!("Paused {} ({} process(es))", daemon, count);
            }
        }
    }

    /// Resumes vendor thermal daemons (`SIGCONT`) via direct `/proc` scan.
    pub fn resume_thermal_daemons() {
        for daemon in ["mi_thermald", "thermalloadalgod"] {
            let count = signal_processes_by_name(daemon, SIGCONT);
            if count > 0 {
                log::debug!("Resumed {} ({} process(es))", daemon, count);
            }
        }
    }

    /// Disables kernel thermal current/frequency limiters for active gaming sessions.
    pub fn disable_thermal_throttling() -> Result<()> {
        Self::pause_thermal_daemons();
        write_if_exists(SSPM_THERMAL_THROTTLE, "0\n")?;
        write_if_exists(CLBCCT, &format!("{}\n", BYPASS_CLBCCT))?;
        write_if_exists(CLABCCT, &format!("{}\n", BYPASS_CLABCCT))?;
        write_if_exists(CLABCCT_LCMOFF, &format!("{}\n", BYPASS_CLABCCT_LCMOFF))?;
        write_if_exists(PPM_THERMAL_LIMIT, "0\n")?;
        log::info!("Thermal throttling limits disabled for active game session");
        Ok(())
    }

    /// Best-effort restoration of all kernel thermal limiters and unpauses vendor daemons.
    /// Continues through every node even if a single write fails, returning the first error if any.
    pub fn restore_thermal_defaults() -> Result<()> {
        Self::resume_thermal_daemons();

        let results = [
            write_if_exists(SSPM_THERMAL_THROTTLE, &format!("{}\n", STOCK_SSPM_THERMAL_THROTTLE)),
            write_if_exists(CLBCCT, &format!("{}\n", STOCK_CLBCCT)),
            write_if_exists(CLABCCT, &format!("{}\n", STOCK_CLABCCT)),
            write_if_exists(CLABCCT_LCMOFF, &format!("{}\n", STOCK_CLABCCT_LCMOFF)),
            write_if_exists(PPM_THERMAL_LIMIT, &format!("{}\n", STOCK_PPM_THERMAL_LIMIT)),
        ];

        Self::verify_clabcct_target(48000);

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
            let first_line = content.lines().next().unwrap_or("");
            let tokens: Vec<&str> = first_line.split_whitespace().collect();
            if let Some(target_str) = tokens.get(1) {
                if let Ok(actual) = target_str.parse::<i32>() {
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

    /// Reads maximum SoC temperature in Celsius using discovered thermal zones (fallback one-shot scan).
    pub fn read_max_soc_temp_c() -> Option<f32> {
        ThermalZones::discover().max_soc_temp_c()
    }
}
