use crate::error::Result;
use std::fs;
use std::path::Path;
use std::process::Command;

pub const SSPM_THERMAL_THROTTLE: &str = "/proc/driver/thermal/sspm_thermal_throttle";
pub const CLBCCT: &str = "/proc/driver/thermal/clbcct";
pub const CLABCCT: &str = "/proc/driver/thermal/clabcct";
pub const CLABCCT_LCMOFF: &str = "/proc/driver/thermal/clabcct_lcmoff";
pub const PPM_THERMAL_LIMIT: &str = "/proc/ppm/policy/thermal_limit";

pub const BATTERY_TEMP_NODE: &str = "/sys/class/power_supply/battery/temp";

pub struct ThermalController;

impl ThermalController {
    fn write_if_exists(path: &str, val: &str) -> Result<()> {
        if Path::new(path).exists() {
            fs::write(path, val.as_bytes())?;
        }
        Ok(())
    }

    /// Stops userspace thermal daemons with SIGSTOP.
    pub fn pause_thermal_daemons() {
        let _ = Command::new("killall")
            .args(["-STOP", "mi_thermald", "thermalloadalgod"])
            .output();
    }

    /// Resumes userspace thermal daemons with SIGCONT.
    pub fn resume_thermal_daemons() {
        let _ = Command::new("killall")
            .args(["-CONT", "mi_thermald", "thermalloadalgod"])
            .output();
    }

    /// Disables all kernel thermal throttling limits for active gaming session.
    pub fn disable_thermal_throttling() -> Result<()> {
        Self::pause_thermal_daemons();
        Self::write_if_exists(SSPM_THERMAL_THROTTLE, "0\n")?;
        Self::write_if_exists(CLBCCT, "0 0 0 0\n")?;
        Self::write_if_exists(CLABCCT, "0\n")?;
        Self::write_if_exists(CLABCCT_LCMOFF, "0\n")?;
        Self::write_if_exists(PPM_THERMAL_LIMIT, "0\n")?;
        Ok(())
    }

    /// Restores stock kernel thermal throttling parameters and unpauses daemons.
    pub fn restore_thermal_defaults() -> Result<()> {
        Self::resume_thermal_daemons();
        Self::write_if_exists(SSPM_THERMAL_THROTTLE, "0\n")?;
        Self::write_if_exists(CLBCCT, "0 1000 500 0\n")?;
        Self::write_if_exists(CLABCCT, "1\n")?;
        Self::write_if_exists(CLABCCT_LCMOFF, "1\n")?;
        Self::write_if_exists(PPM_THERMAL_LIMIT, "0\n")?;
        Ok(())
    }

    /// Finds SoC and CPU thermal zone temperature paths dynamically.
    pub fn find_thermal_zones() -> (Option<String>, Option<String>) {
        let mut tz_soc = None;
        let mut tz_cpu = None;

        for i in 0..30 {
            let type_path = format!("/sys/class/thermal/thermal_zone{}/type", i);
            let temp_path = format!("/sys/class/thermal/thermal_zone{}/temp", i);
            if let Ok(t) = fs::read_to_string(&type_path) {
                let name = t.trim();
                if name == "mtktsAP" && tz_soc.is_none() {
                    tz_soc = Some(temp_path);
                } else if name == "mtktscpu" && tz_cpu.is_none() {
                    tz_cpu = Some(temp_path);
                }
            }
        }

        (tz_soc, tz_cpu)
    }

    /// Returns the maximum SoC / CPU temperature in degrees Celsius (°C).
    pub fn get_soc_temp_c() -> f32 {
        let (tz_soc, tz_cpu) = Self::find_thermal_zones();
        let mut max_temp = 0.0f32;

        if let Some(path) = tz_soc {
            if let Ok(s) = fs::read_to_string(&path) {
                if let Ok(raw) = s.trim().parse::<f32>() {
                    let temp = raw / 1000.0;
                    if temp > max_temp {
                        max_temp = temp;
                    }
                }
            }
        }

        if let Some(path) = tz_cpu {
            if let Ok(s) = fs::read_to_string(&path) {
                if let Ok(raw) = s.trim().parse::<f32>() {
                    let temp = raw / 1000.0;
                    if temp > max_temp {
                        max_temp = temp;
                    }
                }
            }
        }

        max_temp
    }

    /// Returns the battery temperature in degrees Celsius (°C).
    pub fn get_battery_temp_c() -> f32 {
        if let Ok(s) = fs::read_to_string(BATTERY_TEMP_NODE) {
            if let Ok(raw) = s.trim().parse::<f32>() {
                return raw / 10.0;
            }
        }
        0.0
    }
}
