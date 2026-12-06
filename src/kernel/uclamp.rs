use std::path::Path;

use crate::error::Result;
use crate::kernel::io::{read_node, write_if_exists};

const TOP_APP_UCLAMP_MIN: &str = "/dev/cpuctl/top-app/cpu.uclamp.min";
const TOP_APP_LATENCY_SENSITIVE: &str = "/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive";
const FG_UCLAMP_MIN: &str = "/dev/cpuctl/foreground/cpu.uclamp.min";
const FG_LATENCY_SENSITIVE: &str = "/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive";
const FPSGO_ENABLE_NODE: &str = "/sys/kernel/fpsgo/common/fpsgo_enable";
const BATTERY_INPUT_SUSPEND_NODE: &str = "/sys/class/power_supply/battery/input_suspend";
const TUNING_ACTIVE_FLAG_NODE: &str = "/data/adb/agate/tuning.active";

pub const STOCK_TOP_APP_MIN: &str = "10.00";
pub const STOCK_FG_MIN: &str = "15.00";
pub const STOCK_LATENCY_SENSITIVE: &str = "1";

pub fn sanitize_stock_uclamp<'a>(raw: Option<&'a str>, fallback: &'a str) -> &'a str {
    let Some(trimmed) = raw.map(str::trim).filter(|s| !s.is_empty()) else {
        return fallback;
    };
    match trimmed.parse::<f32>() {
        Ok(v) if v.is_finite() && (0.0..=20.0).contains(&v) => trimmed,
        _ => fallback,
    }
}

pub struct UclampManager;

impl UclampManager {
    pub fn sanitize_stock_uclamp<'a>(raw: Option<&'a str>, fallback: &'a str) -> &'a str {
        sanitize_stock_uclamp(raw, fallback)
    }

    pub fn is_clean_baseline() -> bool {
        if Path::new(TUNING_ACTIVE_FLAG_NODE).exists() {
            return false;
        }
        if let Ok(val) = read_node(TOP_APP_UCLAMP_MIN) {
            let t = val.trim();
            if t == "max" {
                return false;
            }
            if let Ok(num) = t.parse::<f32>() {
                if !num.is_finite() || num > 20.0 {
                    return false;
                }
            }
        }
        if let Ok(val) = read_node(FPSGO_ENABLE_NODE) {
            if val.trim() != "1" {
                return false;
            }
        }
        if let Ok(val) = read_node(BATTERY_INPUT_SUSPEND_NODE) {
            if val.trim() != "0" {
                return false;
            }
        }
        true
    }

    pub fn apply_gaming_mode() -> Result<()> {
        write_if_exists(TOP_APP_UCLAMP_MIN, "max\n")?;
        write_if_exists(TOP_APP_LATENCY_SENSITIVE, "1\n")?;
        write_if_exists(FG_UCLAMP_MIN, "50\n")?;
        write_if_exists(FG_LATENCY_SENSITIVE, "1\n")?;
        log::info!("Applied Extreme EAS uclamp parameters");
        Ok(())
    }

    pub fn apply_balanced_mode() -> Result<()> {
        write_if_exists(TOP_APP_UCLAMP_MIN, "40\n")?;
        write_if_exists(TOP_APP_LATENCY_SENSITIVE, "1\n")?;
        write_if_exists(FG_UCLAMP_MIN, "20\n")?;
        write_if_exists(FG_LATENCY_SENSITIVE, "1\n")?;
        log::info!("Applied Balanced EAS uclamp parameters");
        Ok(())
    }

    pub fn restore_stock(top_app_min: Option<&str>, fg_min: Option<&str>) -> Result<()> {
        let top_val = format!(
            "{}\n",
            Self::sanitize_stock_uclamp(top_app_min, STOCK_TOP_APP_MIN)
        );
        let fg_val = format!("{}\n", Self::sanitize_stock_uclamp(fg_min, STOCK_FG_MIN));
        let lat_val = format!("{}\n", STOCK_LATENCY_SENSITIVE);

        let top_res = write_if_exists(TOP_APP_UCLAMP_MIN, &top_val);
        let lat_top_res = write_if_exists(TOP_APP_LATENCY_SENSITIVE, &lat_val);
        let fg_res = write_if_exists(FG_UCLAMP_MIN, &fg_val);
        let lat_fg_res = write_if_exists(FG_LATENCY_SENSITIVE, &lat_val);

        Self::verify_readback(TOP_APP_UCLAMP_MIN, top_val.trim());
        Self::verify_readback(FG_UCLAMP_MIN, fg_val.trim());

        top_res?;
        lat_top_res?;
        fg_res?;
        lat_fg_res?;
        log::info!("Restored stock EAS uclamp parameters");
        Ok(())
    }

    fn verify_readback(path: &str, expected: &str) {
        if let Ok(actual) = read_node(path) {
            if actual.trim() != expected {
                log::warn!(
                    "uclamp readback mismatch at {}: got '{}', expected '{}'",
                    path,
                    actual.trim(),
                    expected
                );
            }
        }
    }
}
