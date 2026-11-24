use crate::error::Result;
use crate::kernel::io::{read_node, write_if_exists};

const TOP_APP_UCLAMP_MIN: &str = "/dev/cpuctl/top-app/cpu.uclamp.min";
const TOP_APP_LATENCY_SENSITIVE: &str = "/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive";
const FG_UCLAMP_MIN: &str = "/dev/cpuctl/foreground/cpu.uclamp.min";
const FG_LATENCY_SENSITIVE: &str = "/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive";

// Verified clean-boot baseline values from physical Xiaomi 11T (agate).
pub const STOCK_TOP_APP_MIN: &str = "10.00";
pub const STOCK_FG_MIN: &str = "15.00";
pub const STOCK_LATENCY_SENSITIVE: &str = "1";

pub struct UclampManager;

impl UclampManager {
    /// Checks if current `top-app/cpu.uclamp.min` is still unmodified (not `"max"` or `"100.00"`).
    pub fn is_clean_baseline() -> bool {
        match read_node(TOP_APP_UCLAMP_MIN) {
            Ok(val) => {
                let t = val.trim();
                t != "max" && t != "100" && t != "100.00"
            }
            Err(_) => true,
        }
    }

    /// Boosts EAS uclamp floor and latency sensitivity for the foreground/top-app game threads.
    pub fn apply_gaming_mode() -> Result<()> {
        write_if_exists(TOP_APP_UCLAMP_MIN, "max\n")?;
        write_if_exists(TOP_APP_LATENCY_SENSITIVE, "1\n")?;
        write_if_exists(FG_UCLAMP_MIN, "50\n")?;
        write_if_exists(FG_LATENCY_SENSITIVE, "1\n")?;
        log::info!("Applied Extreme EAS uclamp parameters");
        Ok(())
    }

    /// Applies moderate EAS uclamp boost for balanced mode.
    pub fn apply_balanced_mode() -> Result<()> {
        write_if_exists(TOP_APP_UCLAMP_MIN, "40\n")?;
        write_if_exists(TOP_APP_LATENCY_SENSITIVE, "1\n")?;
        write_if_exists(FG_UCLAMP_MIN, "20\n")?;
        write_if_exists(FG_LATENCY_SENSITIVE, "1\n")?;
        log::info!("Applied Balanced EAS uclamp parameters");
        Ok(())
    }

    /// Restores stock EAS uclamp configuration (`10.00` top-app, `15.00` foreground) and verifies readback.
    pub fn restore_stock(top_app_min: Option<&str>, fg_min: Option<&str>) -> Result<()> {
        let top_val = format!("{}\n", top_app_min.unwrap_or(STOCK_TOP_APP_MIN).trim());
        let fg_val = format!("{}\n", fg_min.unwrap_or(STOCK_FG_MIN).trim());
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
                log::warn!("uclamp readback mismatch at {}: got '{}', expected '{}'", path, actual.trim(), expected);
            }
        }
    }
}
