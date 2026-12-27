use std::fs;
use std::path::{Path, PathBuf};

use crate::error::Result;
use crate::kernel::io::{node_exists, read_node, write_if_exists};

pub const PPM_ENABLED: &str = "/proc/ppm/enabled";
pub const PPM_POLICY_STATUS: &str = "/proc/ppm/policy_status";
pub const PPM_HARD_USERLIMIT_MIN_CPU_FREQ: &str = "/proc/ppm/policy/hard_userlimit_min_cpu_freq";
pub const PPM_HARD_USERLIMIT_MAX_CPU_FREQ: &str = "/proc/ppm/policy/hard_userlimit_max_cpu_freq";

pub const CLUSTER_LITTLE_MAX_KHZ: i32 = 2_000_000;
pub const CLUSTER_BIG_MAX_KHZ: i32 = 2_600_000;
pub const CLUSTER_PRIME_MAX_KHZ: i32 = 3_000_000;

pub const THROTTLE_POLICIES: [i32; 3] = [3, 4, 5];
const POLICY_HARD_USER_LIMIT: i32 = 6;
const CLUSTER_FALLBACK_MAX_KHZ: [i32; 3] = [
    CLUSTER_LITTLE_MAX_KHZ,
    CLUSTER_BIG_MAX_KHZ,
    CLUSTER_PRIME_MAX_KHZ,
];
const CPUFREQ_CLUSTER_FALLBACK_DIRS: [&str; 3] = [
    "/sys/devices/system/cpu/cpu0/cpufreq",
    "/sys/devices/system/cpu/cpu4/cpufreq",
    "/sys/devices/system/cpu/cpu7/cpufreq",
];

pub fn throttle_policy_writes(thermal_bypass: bool) -> [(i32, i32); 3] {
    let flag = i32::from(!thermal_bypass);
    [
        (THROTTLE_POLICIES[0], flag),
        (THROTTLE_POLICIES[1], flag),
        (THROTTLE_POLICIES[2], flag),
    ]
}

/// Parses `/proc/ppm/policy_status` lines like `[3] PPM_POLICY_PWR_THRO: enabled`
/// into `(throttle_indices, hard_userlimit_index)` so both OSS (3,4,5 / 6) and
/// Lineage 4.19 (1,2,3 / None) map accurately without touching LCM_OFF/SYS_BOOST/HICA.
pub fn parse_ppm_policy_indices(status_text: &str) -> (Vec<i32>, Option<i32>) {
    let mut throttle = Vec::with_capacity(3);
    let mut hard_userlimit = None;

    for line in status_text.lines() {
        let trimmed = line.trim();
        let Some(rest) = trimmed.strip_prefix('[') else {
            continue;
        };
        let Some((idx_raw, tail)) = rest.split_once(']') else {
            continue;
        };
        let Ok(idx) = idx_raw.trim().parse::<i32>() else {
            continue;
        };
        if tail.contains("PWR_THRO") || tail.contains("THERMAL") || tail.contains("DLPT") {
            if !throttle.contains(&idx) {
                throttle.push(idx);
            }
        } else if tail.contains("HARD_USER_LIMIT") {
            hard_userlimit = Some(idx);
        }
    }
    (throttle, hard_userlimit)
}

fn live_ppm_policies() -> (Vec<i32>, Option<i32>) {
    if let Ok(raw) = read_node(PPM_POLICY_STATUS) {
        let (throttle, hard_user) = parse_ppm_policy_indices(&raw);
        if !throttle.is_empty() {
            return (throttle, hard_user);
        }
    }
    let hard_user =
        node_exists(PPM_HARD_USERLIMIT_MIN_CPU_FREQ).then_some(POLICY_HARD_USER_LIMIT);
    (THROTTLE_POLICIES.to_vec(), hard_user)
}

pub fn discover_cpufreq_policy_dirs() -> Vec<PathBuf> {
    // Desktop hosts can expose real CPU policies. Only Android owns the
    // device tuning path, including when the CLI is exercised from tests.
    if !cfg!(target_os = "android") {
        return Vec::new();
    }
    let mut indexed: Vec<(u32, PathBuf)> = Vec::new();
    if let Ok(entries) = fs::read_dir("/sys/devices/system/cpu/cpufreq") {
        for entry in entries.flatten() {
            let name = entry.file_name();
            if let Some(idx) = name
                .to_str()
                .and_then(|s| s.strip_prefix("policy"))
                .and_then(|n| n.parse::<u32>().ok())
            {
                indexed.push((idx, entry.path()));
            }
        }
    }
    indexed.sort_by_key(|(idx, _)| *idx);
    if !indexed.is_empty() {
        return indexed.into_iter().map(|(_, p)| p).collect();
    }
    CPUFREQ_CLUSTER_FALLBACK_DIRS
        .iter()
        .map(PathBuf::from)
        .filter(|p| p.exists())
        .collect()
}

fn read_khz_file(path: &Path) -> Option<i32> {
    read_node(&path.to_string_lossy())
        .ok()?
        .trim()
        .parse::<i32>()
        .ok()
        .filter(|&v| v > 0)
}

fn apply_cpufreq_cluster_limits(lock_max: bool, first_err: &mut Option<crate::error::GameSpaceError>) {
    for (cluster_idx, dir) in discover_cpufreq_policy_dirs().into_iter().enumerate() {
        let min_path = dir.join("scaling_min_freq").to_string_lossy().into_owned();
        let max_path = dir.join("scaling_max_freq").to_string_lossy().into_owned();
        let info_max = read_khz_file(&dir.join("cpuinfo_max_freq"))
            .or_else(|| CLUSTER_FALLBACK_MAX_KHZ.get(cluster_idx).copied());
        let info_min = read_khz_file(&dir.join("cpuinfo_min_freq"));

        let mut write_step = |path: &str, khz: i32| {
            if let Err(e) = write_if_exists(path, &format!("{}\n", khz)) {
                log::warn!("cpufreq limit warning at {}: {}", path, e);
                if first_err.is_none() {
                    *first_err = Some(e);
                }
            }
        };

        if lock_max {
            if let Some(max_khz) = info_max {
                // Raise max before raising min so scaling_min_freq never exceeds scaling_max_freq.
                write_step(&max_path, max_khz);
                write_step(&min_path, max_khz);
            }
        } else {
            if let Some(min_khz) = info_min {
                // Lower min before lowering/restoring max to keep min <= max.
                write_step(&min_path, min_khz);
            }
            if let Some(max_khz) = info_max {
                write_step(&max_path, max_khz);
            }
        }
    }
}

pub struct PpmController;

impl PpmController {
    pub fn set_throttling_policies_enabled(enabled: bool) -> Result<()> {
        if enabled {
            return Self::restore_ppm_with(false, live_ppm_policies, write_if_exists);
        }
        write_if_exists(PPM_ENABLED, "1\n")?;
        let (policies, _) = live_ppm_policies();
        for idx in policies {
            write_if_exists(PPM_POLICY_STATUS, &format!("{} 0\n", idx))?;
        }
        log::info!("Disabled PPM power/thermal/DLPT throttling policies");
        Ok(())
    }

    fn apply_frequency_mode(thermal_bypass: bool, lock_max: bool) -> Result<()> {
        Self::set_throttling_policies_enabled(!thermal_bypass)?;
        let (_, hard_user_idx) = live_ppm_policies();

        if node_exists(PPM_HARD_USERLIMIT_MAX_CPU_FREQ) || hard_user_idx.is_some() {
            let policy_idx = hard_user_idx.unwrap_or(POLICY_HARD_USER_LIMIT);
            write_if_exists(PPM_POLICY_STATUS, &format!("{} 1\n", policy_idx))?;
            for (cluster, max_khz) in CLUSTER_FALLBACK_MAX_KHZ.iter().enumerate() {
                let target = if lock_max { *max_khz } else { -1 };
                write_if_exists(
                    PPM_HARD_USERLIMIT_MAX_CPU_FREQ,
                    &format!("{} {}\n", cluster, target),
                )?;
                write_if_exists(
                    PPM_HARD_USERLIMIT_MIN_CPU_FREQ,
                    &format!("{} {}\n", cluster, target),
                )?;
            }
        } else {
            // Lineage 4.19 removes hard_user_limit in favor of Linux freq_qos on cpufreq policies.
            let mut err = None;
            apply_cpufreq_cluster_limits(lock_max, &mut err);
            if let Some(e) = err {
                return Err(e);
            }
        }

        log::info!(
            "Applied {} CPU frequency policy (thermal_bypass={})",
            if lock_max { "Extreme max-lock" } else { "Balanced dynamic" },
            thermal_bypass
        );
        Ok(())
    }

    pub fn lock_max_frequencies_with_thermal_bypass(thermal_bypass: bool) -> Result<()> {
        Self::apply_frequency_mode(thermal_bypass, true)
    }

    pub fn lock_max_frequencies() -> Result<()> {
        Self::apply_frequency_mode(false, true)
    }

    pub fn disable_throttling_policies_only() -> Result<()> {
        Self::set_throttling_policies_enabled(false)
    }

    pub fn apply_balanced_frequencies_with_thermal_bypass(thermal_bypass: bool) -> Result<()> {
        Self::apply_frequency_mode(thermal_bypass, false)
    }

    pub fn apply_balanced_frequencies() -> Result<()> {
        Self::apply_frequency_mode(false, false)
    }

    pub fn restore_default_governor() -> Result<()> {
        Self::restore_ppm_with(true, live_ppm_policies, write_if_exists)
    }

    // A failed write must not prevent restoring the remaining clusters or policies.
    // A standalone thermal toggle must leave the current frequency limits intact.
    fn restore_ppm_with(
        reset_limits: bool,
        probe: impl FnOnce() -> (Vec<i32>, Option<i32>),
        mut write: impl FnMut(&str, &str) -> Result<bool>,
    ) -> Result<()> {
        let mut first_err = write(PPM_ENABLED, "1\n").err();
        let (throttle_policies, hard_user_idx) = probe();
        if reset_limits {
            if hard_user_idx.is_some() || node_exists(PPM_HARD_USERLIMIT_MAX_CPU_FREQ) {
                for cluster in 0..CLUSTER_FALLBACK_MAX_KHZ.len() {
                    let value = format!("{} -1\n", cluster);
                    for path in [
                        PPM_HARD_USERLIMIT_MIN_CPU_FREQ,
                        PPM_HARD_USERLIMIT_MAX_CPU_FREQ,
                    ] {
                        if let Err(e) = write(path, &value) {
                            first_err.get_or_insert(e);
                        }
                    }
                }
            } else {
                apply_cpufreq_cluster_limits(false, &mut first_err);
            }
        }

        let hard_policy = hard_user_idx.filter(|_| reset_limits);
        for idx in throttle_policies.into_iter().chain(hard_policy) {
            if let Err(e) = write(PPM_POLICY_STATUS, &format!("{} 1\n", idx)) {
                first_err.get_or_insert(e);
            }
        }

        if let Some(e) = first_err {
            return Err(e);
        }
        log::info!("Restored PPM throttling policies (reset_limits={})", reset_limits);
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::GameSpaceError;

    #[test]
    #[cfg(not(target_os = "android"))]
    fn host_does_not_discover_live_cpu_policies() {
        assert!(super::discover_cpufreq_policy_dirs().is_empty());
    }

    #[test]
    fn restore_attempts_all_clusters_and_policies_after_errors() {
        let mut writes = Vec::new();
        let result = PpmController::restore_ppm_with(
            true,
            || (vec![3, 4, 5], Some(6)),
            |path, value| {
                writes.push((path.to_owned(), value.to_owned()));
                match writes.len() {
                    2 => Err(GameSpaceError::PermissionDenied(path.to_owned())),
                    8 => Err(GameSpaceError::ExecutionFailed("policy".into())),
                    _ => Ok(true),
                }
            },
        );
        assert!(matches!(
            result,
            Err(GameSpaceError::PermissionDenied(path)) if path == PPM_HARD_USERLIMIT_MIN_CPU_FREQ
        ));
        let mut expected = vec![(PPM_ENABLED.to_owned(), "1\n".to_owned())];
        for cluster in 0..3 {
            for path in [PPM_HARD_USERLIMIT_MIN_CPU_FREQ, PPM_HARD_USERLIMIT_MAX_CPU_FREQ] {
                expected.push((path.to_owned(), format!("{} -1\n", cluster)));
            }
        }
        for idx in 3..=6 {
            expected.push((PPM_POLICY_STATUS.to_owned(), format!("{} 1\n", idx)));
        }
        assert_eq!(writes, expected);
    }

    #[test]
    fn thermal_restore_attempts_every_policy_without_resetting_frequencies() {
        let mut writes = Vec::new();
        let result = PpmController::restore_ppm_with(
            false,
            || (vec![3, 4, 5], Some(6)),
            |path, value| {
                if path == PPM_ENABLED {
                    return Err(GameSpaceError::PermissionDenied(path.to_owned()));
                }
                assert_eq!(path, PPM_POLICY_STATUS);
                writes.push(value.to_owned());
                Ok(true)
            },
        );
        assert!(result.is_err());
        assert_eq!(writes, ["3 1\n", "4 1\n", "5 1\n"]);
    }

    #[test]
    fn test_parse_ppm_policy_indices_oss_and_lineage() {
        let oss = "\
[0] PPM_POLICY_PTPOD: enabled
[1] PPM_POLICY_UT: enabled
[2] PPM_POLICY_FORCE_LIMIT: enabled
[3] PPM_POLICY_PWR_THRO: enabled
[4] PPM_POLICY_THERMAL: enabled
[5] PPM_POLICY_DLPT: enabled
[6] PPM_POLICY_HARD_USER_LIMIT: enabled
[7] PPM_POLICY_USER_LIMIT: enabled
";
        let (thr_oss, hard_oss) = parse_ppm_policy_indices(oss);
        assert_eq!(thr_oss, vec![3, 4, 5]);
        assert_eq!(hard_oss, Some(6));

        let lineage = "\
[0] PPM_POLICY_PTPOD: enabled
[1] PPM_POLICY_PWR_THRO: enabled
[2] PPM_POLICY_THERMAL: enabled
[3] PPM_POLICY_DLPT: enabled
[4] PPM_POLICY_LCM_OFF: enabled
[5] PPM_POLICY_SYS_BOOST: enabled
[6] PPM_POLICY_HICA: enabled
";
        let (thr_lin, hard_lin) = parse_ppm_policy_indices(lineage);
        assert_eq!(thr_lin, vec![1, 2, 3]);
        assert_eq!(hard_lin, None);
    }
}
