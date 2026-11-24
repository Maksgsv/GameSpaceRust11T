use crate::error::Result;
use std::fs;
use std::path::Path;

pub const TOP_APP_UCLAMP_MIN: &str = "/dev/cpuctl/top-app/cpu.uclamp.min";
pub const TOP_APP_LATENCY_SENSITIVE: &str = "/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive";
pub const FOREGROUND_UCLAMP_MIN: &str = "/dev/cpuctl/foreground/cpu.uclamp.min";
pub const FOREGROUND_LATENCY_SENSITIVE: &str = "/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive";

pub const STOCK_TOP_APP_MIN: &str = "10.00";
pub const STOCK_TOP_APP_LS: &str = "1";
pub const STOCK_FOREGROUND_MIN: &str = "15.00";
pub const STOCK_FOREGROUND_LS: &str = "1";

pub const GAMING_TOP_APP_MIN: &str = "max";
pub const GAMING_TOP_APP_LS: &str = "1";
pub const GAMING_FOREGROUND_MIN: &str = "max";
pub const GAMING_FOREGROUND_LS: &str = "1";

pub struct UclampManager;

impl UclampManager {
    /// Writes a value to a sysfs/cgroup node safely.
    pub fn write_node(path: &str, value: &str) -> Result<()> {
        if Path::new(path).exists() {
            fs::write(path, value.as_bytes())?;
        }
        Ok(())
    }

    /// Reads a string value from a node safely.
    pub fn read_node(path: &str) -> Result<String> {
        if Path::new(path).exists() {
            let content = fs::read_to_string(path)?;
            Ok(content.trim().to_string())
        } else {
            Ok(String::new())
        }
    }

    /// Applies extreme EAS gaming scheduling floor.
    pub fn apply_gaming_mode() -> Result<()> {
        Self::write_node(TOP_APP_UCLAMP_MIN, GAMING_TOP_APP_MIN)?;
        Self::write_node(TOP_APP_LATENCY_SENSITIVE, GAMING_TOP_APP_LS)?;
        Self::write_node(FOREGROUND_UCLAMP_MIN, GAMING_FOREGROUND_MIN)?;
        Self::write_node(FOREGROUND_LATENCY_SENSITIVE, GAMING_FOREGROUND_LS)?;
        Ok(())
    }

    /// Restores clean baseline stock EAS scheduler values.
    pub fn restore_stock(top_app_min: Option<&str>, fg_min: Option<&str>) -> Result<()> {
        Self::write_node(TOP_APP_UCLAMP_MIN, top_app_min.unwrap_or(STOCK_TOP_APP_MIN))?;
        Self::write_node(TOP_APP_LATENCY_SENSITIVE, STOCK_TOP_APP_LS)?;
        Self::write_node(FOREGROUND_UCLAMP_MIN, fg_min.unwrap_or(STOCK_FOREGROUND_MIN))?;
        Self::write_node(FOREGROUND_LATENCY_SENSITIVE, STOCK_FOREGROUND_LS)?;
        Ok(())
    }

    /// Checks if top-app uclamp is currently boosted to max.
    pub fn is_boosted() -> bool {
        match Self::read_node(TOP_APP_UCLAMP_MIN) {
            Ok(val) => val.eq_ignore_ascii_case("max") || val.starts_with("100"),
            Err(_) => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_constants() {
        assert_eq!(STOCK_TOP_APP_MIN, "10.00");
        assert_eq!(STOCK_FOREGROUND_MIN, "15.00");
        assert_eq!(GAMING_TOP_APP_MIN, "max");
    }
}
