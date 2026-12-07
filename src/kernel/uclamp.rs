use std::path::Path;

use crate::error::Result;
use crate::kernel::display::DisplayController;
use crate::kernel::fpsgo::{FPSGO_ENABLE, FPSGO_FORCE_ONOFF, STOCK_FPSGO_FORCE_ONOFF};
use crate::kernel::io::{read_node, write_if_exists};
use crate::kernel::power::INPUT_SUSPEND_NODE;
use crate::kernel::snapshot::DEFAULT_AGATE_DIR;
use crate::kernel::thermal::ThermalController;

const TOP_APP_UCLAMP_MIN: &str = "/dev/cpuctl/top-app/cpu.uclamp.min";
const TOP_APP_LATENCY_SENSITIVE: &str = "/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive";
const FG_UCLAMP_MIN: &str = "/dev/cpuctl/foreground/cpu.uclamp.min";
const FG_LATENCY_SENSITIVE: &str = "/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive";
const TUNING_ACTIVE_FILE_NAME: &str = "tuning.active";

pub const STOCK_TOP_APP_MIN: &str = "10.00";
pub const STOCK_FG_MIN: &str = "15.00";
pub const STOCK_LATENCY_SENSITIVE: &str = "1";

fn is_strict_unsigned_decimal(s: &str) -> bool {
    if s.is_empty() {
        return false;
    }
    let mut parts = s.split('.');
    let Some(int_part) = parts.next() else {
        return false;
    };
    if int_part.is_empty() || !int_part.bytes().all(|b| b.is_ascii_digit()) {
        return false;
    }
    match (parts.next(), parts.next()) {
        (None, _) => true,
        (Some(frac_part), None) => {
            !frac_part.is_empty() && frac_part.bytes().all(|b| b.is_ascii_digit())
        }
        (Some(_), Some(_)) => false,
    }
}

pub fn sanitize_stock_uclamp<'a>(raw: Option<&'a str>, fallback: &'a str) -> &'a str {
    let Some(trimmed) = raw.map(str::trim).filter(|s| !s.is_empty()) else {
        return fallback;
    };
    // Reject "-0.0", "+10", "1e1", ".5", "5.", etc., which kernel uclamp rejects with -EINVAL.
    if !is_strict_unsigned_decimal(trimmed) {
        return fallback;
    }
    match trimmed.parse::<f64>() {
        Ok(v) if v.is_finite() && (0.0..=20.0).contains(&v) => trimmed,
        _ => fallback,
    }
}

fn is_uclamp_node_clean(path: &str) -> bool {
    let Ok(val) = read_node(path) else {
        return true;
    };
    let t = val.trim();
    if t == "max" {
        return false;
    }
    if let Ok(num) = t.parse::<f64>() {
        if !num.is_finite() || num > 20.0 {
            return false;
        }
    }
    true
}

pub struct UclampManager;

impl UclampManager {
    pub fn sanitize_stock_uclamp<'a>(raw: Option<&'a str>, fallback: &'a str) -> &'a str {
        sanitize_stock_uclamp(raw, fallback)
    }

    pub fn is_clean_baseline() -> bool {
        Self::is_clean_baseline_in(Path::new(DEFAULT_AGATE_DIR))
    }

    pub fn is_clean_baseline_in(state_dir: &Path) -> bool {
        if state_dir.join(TUNING_ACTIVE_FILE_NAME).exists() {
            return false;
        }
        if DisplayController::has_any_baseline(state_dir) {
            return false;
        }
        if !is_uclamp_node_clean(TOP_APP_UCLAMP_MIN) || !is_uclamp_node_clean(FG_UCLAMP_MIN) {
            return false;
        }
        if let Ok(val) = read_node(FPSGO_ENABLE) {
            if val.trim() != "1" {
                return false;
            }
        }
        if let Ok(val) = read_node(FPSGO_FORCE_ONOFF) {
            if val.trim() != STOCK_FPSGO_FORCE_ONOFF {
                return false;
            }
        }
        if let Ok(val) = read_node(INPUT_SUSPEND_NODE) {
            if val.trim() != "0" {
                return false;
            }
        }
        !ThermalController::is_bypass_active_live()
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
