use crate::error::Result;
use crate::kernel::io::write_if_exists;

pub const PPM_ENABLED: &str = "/proc/ppm/enabled";
pub const PPM_POLICY_STATUS: &str = "/proc/ppm/policy_status";
pub const PPM_HARD_USERLIMIT_MIN_CPU_FREQ: &str = "/proc/ppm/policy/hard_userlimit_min_cpu_freq";
pub const PPM_HARD_USERLIMIT_MAX_CPU_FREQ: &str = "/proc/ppm/policy/hard_userlimit_max_cpu_freq";

// MediaTek Dimensity 1200 (MT6893 / agate) cluster ceiling frequencies in kHz.
pub const CLUSTER_LITTLE_MAX_KHZ: i32 = 2_000_000;
pub const CLUSTER_BIG_MAX_KHZ: i32 = 2_600_000;
pub const CLUSTER_PRIME_MAX_KHZ: i32 = 3_000_000;

// PPM policy indices from /proc/ppm/policy_status:
// 3 = PPM_POLICY_PWR_THRO, 4 = PPM_POLICY_THERMAL, 5 = PPM_POLICY_DLPT, 6 = PPM_POLICY_HARD_USER_LIMIT
const THROTTLE_POLICIES: [i32; 3] = [3, 4, 5];
const POLICY_HARD_USER_LIMIT: i32 = 6;

pub struct PpmController;

impl PpmController {
    /// Ensures PPM is enabled and locks all 3 Dimensity 1200 clusters to maximum frequency.
    pub fn lock_max_frequencies() -> Result<()> {
        write_if_exists(PPM_ENABLED, "1\n")?;
        for idx in THROTTLE_POLICIES {
            write_if_exists(PPM_POLICY_STATUS, &format!("{} 0\n", idx))?;
        }
        // Policy 6 must be enabled so hard_userlimit_min/max_cpu_freq takes effect.
        write_if_exists(PPM_POLICY_STATUS, &format!("{} 1\n", POLICY_HARD_USER_LIMIT))?;

        for (cluster, freq) in [
            (0, CLUSTER_LITTLE_MAX_KHZ),
            (1, CLUSTER_BIG_MAX_KHZ),
            (2, CLUSTER_PRIME_MAX_KHZ),
        ] {
            write_if_exists(PPM_HARD_USERLIMIT_MAX_CPU_FREQ, &format!("{} {}\n", cluster, freq))?;
            write_if_exists(PPM_HARD_USERLIMIT_MIN_CPU_FREQ, &format!("{} {}\n", cluster, freq))?;
        }

        log::info!("Locked Dimensity 1200 PPM min/max clocks across clusters 0..2");
        Ok(())
    }

    /// Disables hardware power/thermal PPM throttling policies (`3,4,5`) without locking freqs.
    pub fn disable_throttling_policies_only() -> Result<()> {
        write_if_exists(PPM_ENABLED, "1\n")?;
        for idx in THROTTLE_POLICIES {
            write_if_exists(PPM_POLICY_STATUS, &format!("{} 0\n", idx))?;
        }
        log::info!("Disabled PPM power/thermal throttling policies (3, 4, 5)");
        Ok(())
    }

    /// Releases hard min frequency locks while keeping hardware power/thermal throttling
    /// policies disabled so balanced gaming avoids sudden thermal clock cliffs.
    pub fn apply_balanced_frequencies() -> Result<()> {
        Self::disable_throttling_policies_only()?;
        write_if_exists(PPM_POLICY_STATUS, &format!("{} 1\n", POLICY_HARD_USER_LIMIT))?;
        for cluster in 0..3 {
            write_if_exists(PPM_HARD_USERLIMIT_MAX_CPU_FREQ, &format!("{} -1\n", cluster))?;
            write_if_exists(PPM_HARD_USERLIMIT_MIN_CPU_FREQ, &format!("{} -1\n", cluster))?;
        }
        log::info!("Applied Balanced PPM frequency policy (dynamic scaling, limits cleared)");
        Ok(())
    }

    /// Best-effort restoration of stock PPM limits (`-1` across clusters 0..2) and re-enables
    /// stock PPM policies (`0..7, 9 enabled`, `8 disabled`).
    pub fn restore_default_governor() -> Result<()> {
        let mut first_err = None;
        for cluster in 0..3 {
            for path in [PPM_HARD_USERLIMIT_MIN_CPU_FREQ, PPM_HARD_USERLIMIT_MAX_CPU_FREQ] {
                if let Err(e) = write_if_exists(path, &format!("{} -1\n", cluster)) {
                    log::warn!("PPM clear limit warning at {} (cluster {}): {}", path, cluster, e);
                    if first_err.is_none() {
                        first_err = Some(e);
                    }
                }
            }
        }

        for idx in THROTTLE_POLICIES {
            if let Err(e) = write_if_exists(PPM_POLICY_STATUS, &format!("{} 1\n", idx)) {
                log::warn!("PPM policy {} re-enable warning: {}", idx, e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
        }
        let _ = write_if_exists(PPM_POLICY_STATUS, &format!("{} 1\n", POLICY_HARD_USER_LIMIT));

        match first_err {
            Some(e) => Err(e),
            None => {
                log::info!("Restored stock PPM frequency limits and throttling policies");
                Ok(())
            }
        }
    }
}
