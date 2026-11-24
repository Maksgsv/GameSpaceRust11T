use crate::error::Result;
use std::fs;
use std::path::Path;

pub const PPM_POLICY_STATUS: &str = "/proc/ppm/policy_status";
pub const PPM_HARD_USERLIMIT_MIN_FREQ: &str = "/proc/ppm/policy/hard_userlimit_min_cpu_freq";

pub const POLICY_PWR_THRO: u32 = 3;
pub const POLICY_THERMAL: u32 = 4;
pub const POLICY_DLPT: u32 = 5;

// Dimensity 1200 CPU frequencies (in KHz)
pub const CLUSTER0_MAX_FREQ_KHZ: u32 = 2_000_000; // 4x A55 @ 2.0GHz
pub const CLUSTER1_MAX_FREQ_KHZ: u32 = 2_600_000; // 3x A78 @ 2.6GHz
pub const CLUSTER2_MAX_FREQ_KHZ: u32 = 3_000_000; // 1x A78 @ 3.0GHz (Prime)

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PerfLevel {
    Extreme,   // 3.0 GHz prime lock + no throttling
    Balanced,  // Dynamic EAS scaling with policies disabled
    Powersave, // Restored stock governor with full dynamic throttling
}

pub struct PpmController;

impl PpmController {
    /// Sets a PPM policy active (1) or inactive (0).
    pub fn set_policy(policy_idx: u32, enabled: bool) -> Result<()> {
        if Path::new(PPM_POLICY_STATUS).exists() {
            let val = if enabled { 1 } else { 0 };
            let cmd = format!("{} {}\n", policy_idx, val);
            fs::write(PPM_POLICY_STATUS, cmd.as_bytes())?;
        }
        Ok(())
    }

    /// Disables internal PPM throttling policies 3, 4, 5.
    pub fn disable_throttling_policies() -> Result<()> {
        Self::set_policy(POLICY_PWR_THRO, false)?;
        Self::set_policy(POLICY_THERMAL, false)?;
        Self::set_policy(POLICY_DLPT, false)?;
        Ok(())
    }

    /// Re-enables internal PPM throttling policies 3, 4, 5.
    pub fn enable_throttling_policies() -> Result<()> {
        Self::set_policy(POLICY_PWR_THRO, true)?;
        Self::set_policy(POLICY_THERMAL, true)?;
        Self::set_policy(POLICY_DLPT, true)?;
        Ok(())
    }

    /// Locks CPU clusters at maximum sustained frequencies for Dimensity 1200.
    pub fn lock_max_frequencies() -> Result<()> {
        if Path::new(PPM_HARD_USERLIMIT_MIN_FREQ).exists() {
            Self::disable_throttling_policies()?;
            fs::write(PPM_HARD_USERLIMIT_MIN_FREQ, format!("0 {}\n", CLUSTER0_MAX_FREQ_KHZ).as_bytes())?;
            fs::write(PPM_HARD_USERLIMIT_MIN_FREQ, format!("1 {}\n", CLUSTER1_MAX_FREQ_KHZ).as_bytes())?;
            fs::write(PPM_HARD_USERLIMIT_MIN_FREQ, format!("2 {}\n", CLUSTER2_MAX_FREQ_KHZ).as_bytes())?;
        }
        Ok(())
    }

    /// Clears frequency locks, restoring dynamic governor scaling (-1).
    pub fn clear_frequency_limits() -> Result<()> {
        if Path::new(PPM_HARD_USERLIMIT_MIN_FREQ).exists() {
            fs::write(PPM_HARD_USERLIMIT_MIN_FREQ, b"0 -1\n")?;
            fs::write(PPM_HARD_USERLIMIT_MIN_FREQ, b"1 -1\n")?;
            fs::write(PPM_HARD_USERLIMIT_MIN_FREQ, b"2 -1\n")?;
        }
        Ok(())
    }

    /// Restores default governor settings (clears limits and re-enables throttling policies).
    pub fn restore_default_governor() -> Result<()> {
        Self::clear_frequency_limits()?;
        Self::enable_throttling_policies()?;
        Ok(())
    }

    /// Applies requested performance level.
    pub fn apply_level(level: PerfLevel) -> Result<()> {
        match level {
            PerfLevel::Extreme => Self::lock_max_frequencies()?,
            PerfLevel::Balanced => {
                Self::clear_frequency_limits()?;
                Self::disable_throttling_policies()?;
            }
            PerfLevel::Powersave => Self::restore_default_governor()?,
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_frequencies() {
        assert_eq!(CLUSTER0_MAX_FREQ_KHZ, 2000000);
        assert_eq!(CLUSTER1_MAX_FREQ_KHZ, 2600000);
        assert_eq!(CLUSTER2_MAX_FREQ_KHZ, 3000000);
    }
}
