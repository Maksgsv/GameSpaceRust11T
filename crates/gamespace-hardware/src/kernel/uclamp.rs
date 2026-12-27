use std::path::Path;

use crate::error::Result;
use crate::kernel::display::DisplayController;
use crate::kernel::fpsgo::{is_stock_force_onoff, FPSGO_ENABLE, FPSGO_FORCE_ONOFF};
use crate::kernel::io::{node_exists, read_node, write_if_exists};
use crate::kernel::power::INPUT_SUSPEND_NODE;
use crate::kernel::ppm::discover_cpufreq_policy_dirs;
use crate::kernel::snapshot::DEFAULT_AGATE_DIR;
use crate::kernel::thermal::ThermalController;

const TOP_APP_UCLAMP_MIN: &str = "/dev/cpuctl/top-app/cpu.uclamp.min";
const TOP_APP_LATENCY_SENSITIVE: &str = "/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive";
const FG_UCLAMP_MIN: &str = "/dev/cpuctl/foreground/cpu.uclamp.min";
const FG_LATENCY_SENSITIVE: &str = "/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive";

const TOP_APP_STUNE_BOOST: &str = "/dev/stune/top-app/schedtune.boost";
const TOP_APP_STUNE_PREFER_IDLE: &str = "/dev/stune/top-app/schedtune.prefer_idle";
const FG_STUNE_BOOST: &str = "/dev/stune/foreground/schedtune.boost";
const FG_STUNE_PREFER_IDLE: &str = "/dev/stune/foreground/schedtune.prefer_idle";

const TUNING_ACTIVE_FILE_NAME: &str = "tuning.active";

pub const STOCK_TOP_APP_MIN: &str = "10.00";
pub const STOCK_FG_MIN: &str = "15.00";
pub const STOCK_LATENCY_SENSITIVE: &str = "1";
/// Android 16 PowerHAL on agate sets idle/interactive `top-app` to `60.00` and `foreground` to
/// `30.00`, while Extreme gaming mode writes `max` (`100.00`) and `50.00`.
pub const MAX_CLEAN_TOP_APP_UCLAMP: f64 = 90.0;
pub const MAX_CLEAN_FG_UCLAMP: f64 = 45.0;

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
    let limit = match fallback {
        STOCK_TOP_APP_MIN => MAX_CLEAN_TOP_APP_UCLAMP,
        STOCK_FG_MIN => MAX_CLEAN_FG_UCLAMP,
        _ => 20.0,
    };
    raw.map(str::trim)
        .filter(|value| is_uclamp_value_clean(value, limit))
        .unwrap_or(fallback)
}

pub fn is_uclamp_value_clean(raw: &str, max_clean: f64) -> bool {
    let value = raw.trim();
    is_strict_unsigned_decimal(value)
        && value.parse::<f64>().is_ok_and(|v| v.is_finite() && (0.0..=max_clean).contains(&v))
}

fn is_uclamp_node_clean(path: &str, max_clean: f64) -> bool {
    let Ok(val) = read_node(path) else {
        return true;
    };
    is_uclamp_value_clean(&val, max_clean)
}

fn apply_cpufreq_governor_fallback(target_gov: &str, up_us: Option<&str>, down_us: Option<&str>) -> Result<()> {
    for dir in discover_cpufreq_policy_dirs() {
        let avail = read_node(&dir.join("scaling_available_governors").to_string_lossy())
            .unwrap_or_default();
        if avail.split_whitespace().any(|g| g == target_gov) {
            let gov_path = dir.join("scaling_governor").to_string_lossy().into_owned();
            write_if_exists(&gov_path, &format!("{}\n", target_gov))?;
        }
        if let Some(up) = up_us {
            let p = dir.join("schedutil/up_rate_limit_us").to_string_lossy().into_owned();
            let _ = write_if_exists(&p, &format!("{}\n", up));
        }
        if let Some(down) = down_us {
            let p = dir.join("schedutil/down_rate_limit_us").to_string_lossy().into_owned();
            let _ = write_if_exists(&p, &format!("{}\n", down));
        }
    }
    for (p, val) in [
        (
            "/sys/devices/system/cpu/cpufreq/schedutil/up_rate_limit_us",
            up_us,
        ),
        (
            "/sys/devices/system/cpu/cpufreq/schedutil/down_rate_limit_us",
            down_us,
        ),
    ] {
        if let Some(v) = val {
            let _ = write_if_exists(p, &format!("{}\n", v));
        }
    }
    Ok(())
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
        if state_dir.join(TUNING_ACTIVE_FILE_NAME).exists()
            || DisplayController::has_any_baseline(state_dir)
            || !is_uclamp_node_clean(TOP_APP_UCLAMP_MIN, MAX_CLEAN_TOP_APP_UCLAMP)
            || !is_uclamp_node_clean(FG_UCLAMP_MIN, MAX_CLEAN_FG_UCLAMP)
        {
            return false;
        }
        if !node_exists(TOP_APP_UCLAMP_MIN) {
            for dir in discover_cpufreq_policy_dirs() {
                if let Ok(gov) = read_node(&dir.join("scaling_governor").to_string_lossy()) {
                    if gov.trim() == "performance" {
                        let avail = read_node(&dir.join("scaling_available_governors").to_string_lossy())
                            .unwrap_or_default();
                        if avail.split_whitespace().any(|g| g == "schedutil") {
                            return false;
                        }
                    }
                }
            }
        }
        if read_node(FPSGO_ENABLE).is_ok_and(|v| v.trim() != "1")
            || read_node(FPSGO_FORCE_ONOFF).is_ok_and(|v| !is_stock_force_onoff(&v))
            || read_node(INPUT_SUSPEND_NODE).is_ok_and(|v| v.trim() != "0")
        {
            return false;
        }
        !ThermalController::is_bypass_active_live()
    }

    pub fn apply_gaming_mode() -> Result<()> {
        if node_exists(TOP_APP_UCLAMP_MIN) {
            write_if_exists(TOP_APP_UCLAMP_MIN, "max\n")?;
            write_if_exists(TOP_APP_LATENCY_SENSITIVE, "1\n")?;
            write_if_exists(FG_UCLAMP_MIN, "50\n")?;
            write_if_exists(FG_LATENCY_SENSITIVE, "1\n")?;
            log::info!("Applied Extreme EAS uclamp parameters");
        } else {
            let _ = write_if_exists(TOP_APP_STUNE_BOOST, "30\n");
            let _ = write_if_exists(TOP_APP_STUNE_PREFER_IDLE, "1\n");
            let _ = write_if_exists(FG_STUNE_BOOST, "15\n");
            let _ = write_if_exists(FG_STUNE_PREFER_IDLE, "1\n");
            apply_cpufreq_governor_fallback("performance", Some("0"), Some("20000"))?;
            log::info!("Applied Extreme schedutil/cpufreq fallback parameters");
        }
        Ok(())
    }

    pub fn apply_balanced_mode() -> Result<()> {
        if node_exists(TOP_APP_UCLAMP_MIN) {
            write_if_exists(TOP_APP_UCLAMP_MIN, "40\n")?;
            write_if_exists(TOP_APP_LATENCY_SENSITIVE, "1\n")?;
            write_if_exists(FG_UCLAMP_MIN, "20\n")?;
            write_if_exists(FG_LATENCY_SENSITIVE, "1\n")?;
            log::info!("Applied Balanced EAS uclamp parameters");
        } else {
            let _ = write_if_exists(TOP_APP_STUNE_BOOST, "15\n");
            let _ = write_if_exists(TOP_APP_STUNE_PREFER_IDLE, "1\n");
            let _ = write_if_exists(FG_STUNE_BOOST, "0\n");
            let _ = write_if_exists(FG_STUNE_PREFER_IDLE, "0\n");
            apply_cpufreq_governor_fallback("schedutil", Some("500"), Some("5000"))?;
            log::info!("Applied Balanced schedutil/cpufreq fallback parameters");
        }
        Ok(())
    }

    pub fn restore_stock(top_app_min: Option<&str>, fg_min: Option<&str>) -> Result<()> {
        let top_val = format!(
            "{}\n",
            Self::sanitize_stock_uclamp(top_app_min, STOCK_TOP_APP_MIN)
        );
        let fg_val = format!("{}\n", Self::sanitize_stock_uclamp(fg_min, STOCK_FG_MIN));
        let lat_val = format!("{}\n", STOCK_LATENCY_SENSITIVE);

        if node_exists(TOP_APP_UCLAMP_MIN) {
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
        } else {
            for p in [
                TOP_APP_STUNE_BOOST,
                TOP_APP_STUNE_PREFER_IDLE,
                FG_STUNE_BOOST,
                FG_STUNE_PREFER_IDLE,
            ] {
                let _ = write_if_exists(p, "0\n");
            }
            apply_cpufreq_governor_fallback("schedutil", Some("500"), Some("20000"))?;
            log::info!("Restored stock schedutil/cpufreq fallback parameters");
        }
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
