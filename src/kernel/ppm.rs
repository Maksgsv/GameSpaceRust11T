use crate::error::Result;
use crate::kernel::io::write_if_exists;

pub const PPM_ENABLED: &str = "/proc/ppm/enabled";
pub const PPM_POLICY_STATUS: &str = "/proc/ppm/policy_status";
pub const PPM_HARD_USERLIMIT_MIN_CPU_FREQ: &str = "/proc/ppm/policy/hard_userlimit_min_cpu_freq";
pub const PPM_HARD_USERLIMIT_MAX_CPU_FREQ: &str = "/proc/ppm/policy/hard_userlimit_max_cpu_freq";

pub const CLUSTER_LITTLE_MAX_KHZ: i32 = 2_000_000;
pub const CLUSTER_BIG_MAX_KHZ: i32 = 2_600_000;
pub const CLUSTER_PRIME_MAX_KHZ: i32 = 3_000_000;

pub const THROTTLE_POLICIES: [i32; 3] = [3, 4, 5];
const POLICY_HARD_USER_LIMIT: i32 = 6;

pub fn throttle_policy_writes(thermal_bypass: bool) -> [(i32, i32); 3] {
    let flag = if thermal_bypass { 0 } else { 1 };
    [
        (THROTTLE_POLICIES[0], flag),
        (THROTTLE_POLICIES[1], flag),
        (THROTTLE_POLICIES[2], flag),
    ]
}

pub struct PpmController;

impl PpmController {
    pub fn set_throttling_policies_enabled(enabled: bool) -> Result<()> {
        write_if_exists(PPM_ENABLED, "1\n")?;
        for (idx, flag) in throttle_policy_writes(!enabled) {
            write_if_exists(PPM_POLICY_STATUS, &format!("{} {}\n", idx, flag))?;
        }
        if enabled {
            log::info!("Enabled PPM power/thermal/DLPT throttling policies (3, 4, 5)");
        } else {
            log::info!("Disabled PPM power/thermal/DLPT throttling policies (3, 4, 5)");
        }
        Ok(())
    }

    pub fn lock_max_frequencies_with_thermal_bypass(thermal_bypass: bool) -> Result<()> {
        Self::set_throttling_policies_enabled(!thermal_bypass)?;

        write_if_exists(
            PPM_POLICY_STATUS,
            &format!("{} 1\n", POLICY_HARD_USER_LIMIT),
        )?;

        for (cluster, freq) in [
            (0, CLUSTER_LITTLE_MAX_KHZ),
            (1, CLUSTER_BIG_MAX_KHZ),
            (2, CLUSTER_PRIME_MAX_KHZ),
        ] {
            write_if_exists(
                PPM_HARD_USERLIMIT_MAX_CPU_FREQ,
                &format!("{} {}\n", cluster, freq),
            )?;
            write_if_exists(
                PPM_HARD_USERLIMIT_MIN_CPU_FREQ,
                &format!("{} {}\n", cluster, freq),
            )?;
        }

        log::info!(
            "Locked SoC PPM min/max clocks across clusters 0..2 (thermal_bypass={})",
            thermal_bypass
        );
        Ok(())
    }

    pub fn lock_max_frequencies() -> Result<()> {
        Self::lock_max_frequencies_with_thermal_bypass(false)
    }

    pub fn disable_throttling_policies_only() -> Result<()> {
        Self::set_throttling_policies_enabled(false)
    }

    pub fn apply_balanced_frequencies_with_thermal_bypass(thermal_bypass: bool) -> Result<()> {
        Self::set_throttling_policies_enabled(!thermal_bypass)?;
        write_if_exists(
            PPM_POLICY_STATUS,
            &format!("{} 1\n", POLICY_HARD_USER_LIMIT),
        )?;
        for cluster in 0..3 {
            write_if_exists(
                PPM_HARD_USERLIMIT_MAX_CPU_FREQ,
                &format!("{} -1\n", cluster),
            )?;
            write_if_exists(
                PPM_HARD_USERLIMIT_MIN_CPU_FREQ,
                &format!("{} -1\n", cluster),
            )?;
        }
        log::info!(
            "Applied Balanced PPM frequency policy (dynamic scaling, thermal_bypass={})",
            thermal_bypass
        );
        Ok(())
    }

    pub fn apply_balanced_frequencies() -> Result<()> {
        Self::apply_balanced_frequencies_with_thermal_bypass(false)
    }

    pub fn restore_default_governor() -> Result<()> {
        let mut first_err = None;
        if let Err(e) = write_if_exists(PPM_ENABLED, "1\n") {
            log::warn!("PPM enable warning: {}", e);
            first_err = Some(e);
        }

        for cluster in 0..3 {
            for path in [
                PPM_HARD_USERLIMIT_MIN_CPU_FREQ,
                PPM_HARD_USERLIMIT_MAX_CPU_FREQ,
            ] {
                if let Err(e) = write_if_exists(path, &format!("{} -1\n", cluster)) {
                    log::warn!(
                        "PPM clear limit warning at {} (cluster {}): {}",
                        path,
                        cluster,
                        e
                    );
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
        let _ = write_if_exists(
            PPM_POLICY_STATUS,
            &format!("{} 1\n", POLICY_HARD_USER_LIMIT),
        );

        match first_err {
            Some(e) => Err(e),
            None => {
                log::info!("Restored stock PPM frequency limits and throttling policies");
                Ok(())
            }
        }
    }
}
