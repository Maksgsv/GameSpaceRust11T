use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use crate::error::{GameSpaceError, Result};
use crate::kernel::fpsgo::{
    FBT_DOWN_THROTTLE, FBT_THRM_ACTIVATE_FPS, FBT_THRM_LIMIT_CPU, FBT_ULTRA_RESCUE,
    FPSGO_ENABLE, FPSGO_FORCE_ONOFF, FPSGO_GPU_BLOCK_BOOST, FSTB_MARGIN_MODE,
    FSTB_MARGIN_MODE_GPU, GBE_ENABLE1, GBE_ENABLE2, STOCK_FBT_DOWN_THROTTLE,
    STOCK_FBT_THRM_ACTIVATE_FPS, STOCK_FBT_THRM_LIMIT_CPU, STOCK_FBT_ULTRA_RESCUE,
    STOCK_FPSGO_ENABLE, STOCK_FPSGO_FORCE_ONOFF, STOCK_FSTB_MARGIN_MODE,
    STOCK_FSTB_MARGIN_MODE_GPU, STOCK_GBE_ENABLE, STOCK_GPU_BLOCK_BOOST,
};
use crate::kernel::io::{node_exists, read_node, set_mode_and_owner, write_if_exists};
use crate::kernel::power::INPUT_SUSPEND_NODE;
use crate::kernel::ppm::{
    PPM_ENABLED, PPM_HARD_USERLIMIT_MAX_CPU_FREQ, PPM_HARD_USERLIMIT_MIN_CPU_FREQ, PPM_POLICY_STATUS,
};
use crate::kernel::thermal::{
    CLABCCT, CLABCCT_LCMOFF, CLBCCT, PPM_THERMAL_LIMIT, SSPM_THERMAL_THROTTLE, STOCK_CLABCCT,
    STOCK_CLABCCT_LCMOFF, STOCK_CLBCCT, STOCK_PPM_THERMAL_LIMIT, STOCK_SSPM_THERMAL_THROTTLE,
};
use crate::kernel::uclamp::{UclampManager, STOCK_FG_MIN, STOCK_LATENCY_SENSITIVE, STOCK_TOP_APP_MIN};

pub const DEFAULT_AGATE_DIR: &str = "/data/adb/agate";
pub const BOOT_ID_PATH: &str = "/proc/sys/kernel/random/boot_id";

/// Single scalar kernel node baseline entry with exact stock POSIX mode & ownership.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NodeEntry {
    pub path: String,
    pub value: String,
    pub existed: bool,
    pub is_readable: bool,
    pub mode: u32,
    pub uid: Option<u32>,
    pub gid: Option<u32>,
}

/// Complete clean-boot kernel snapshot covering all tuned scalar & write-command nodes.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct KernelSnapshot {
    pub boot_id: String,
    pub timestamp_epoch: u64,
    pub top_app_uclamp_min: String,
    pub fg_uclamp_min: String,
    pub scalar_nodes: BTreeMap<String, NodeEntry>,
}

const SCALAR_STOCK_DEFAULTS: [(&str, &str); 14] = [
    ("/dev/cpuctl/top-app/cpu.uclamp.min", STOCK_TOP_APP_MIN),
    ("/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive", STOCK_LATENCY_SENSITIVE),
    ("/dev/cpuctl/foreground/cpu.uclamp.min", STOCK_FG_MIN),
    ("/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive", STOCK_LATENCY_SENSITIVE),
    (FPSGO_ENABLE, STOCK_FPSGO_ENABLE),
    (FSTB_MARGIN_MODE, STOCK_FSTB_MARGIN_MODE),
    (FSTB_MARGIN_MODE_GPU, STOCK_FSTB_MARGIN_MODE_GPU),
    (FBT_DOWN_THROTTLE, STOCK_FBT_DOWN_THROTTLE),
    (FBT_THRM_ACTIVATE_FPS, STOCK_FBT_THRM_ACTIVATE_FPS),
    (FBT_THRM_LIMIT_CPU, STOCK_FBT_THRM_LIMIT_CPU),
    (FBT_ULTRA_RESCUE, STOCK_FBT_ULTRA_RESCUE),
    (GBE_ENABLE1, STOCK_GBE_ENABLE),
    (GBE_ENABLE2, STOCK_GBE_ENABLE),
    (PPM_ENABLED, "1"),
];

impl KernelSnapshot {
    /// Reads `/proc/sys/kernel/random/boot_id` or returns `"unknown-boot"` on non-Linux hosts.
    pub fn read_boot_id() -> String {
        fs::read_to_string(BOOT_ID_PATH)
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "unknown-boot".to_string())
    }

    /// Ensures the root-only state directory (`/data/adb/agate`) exists with strict `0700` mode.
    pub fn ensure_secure_dir(dir: &Path) -> Result<()> {
        if !dir.exists() {
            fs::create_dir_all(dir)
                .map_err(|e| GameSpaceError::KernelIo(dir.to_string_lossy().into_owned(), e))?;
        }
        let _ = set_mode_and_owner(&dir.to_string_lossy(), Some(0o700), None, None);
        Ok(())
    }

    pub fn load_or_capture(dir: &Path) -> Result<Self> {
        Self::ensure_secure_dir(dir)?;
        let snapshot_path = dir.join("baseline.json");
        let current_boot_id = Self::read_boot_id();

        if snapshot_path.exists() {
            if let Ok(raw) = fs::read_to_string(&snapshot_path) {
                if let Ok(existing) = serde_json::from_str::<KernelSnapshot>(&raw) {
                    if existing.boot_id == current_boot_id {
                        return Ok(existing);
                    }
                    log::info!(
                        "New boot detected ({} -> {}), recapturing kernel baseline",
                        existing.boot_id,
                        current_boot_id
                    );
                }
            }
        }

        let snap = Self::capture_clean_or_stock_table(&current_boot_id);
        snap.save_to_dir(dir)?;
        Self::write_revert_script(dir)?;
        Ok(snap)
    }

    /// Captures live scalar nodes when the kernel is in a clean unmodified state;
    /// falls back to the verified clean-boot stock table if values are already modified.
    pub fn capture_clean_or_stock_table(boot_id: &str) -> Self {
        let is_clean = UclampManager::is_clean_baseline();
        let mut scalar_nodes = BTreeMap::new();

        for (path, stock_default) in SCALAR_STOCK_DEFAULTS {
            let entry = Self::probe_scalar_node(path, stock_default, is_clean);
            scalar_nodes.insert(path.to_string(), entry);
        }

        // Track input_suspend cleanly (always force stock=0, mode 0o660 system:system on restore)
        let mut input_entry = Self::probe_scalar_node(INPUT_SUSPEND_NODE, "0", is_clean);
        input_entry.value = "0".to_string();
        if input_entry.mode == 0 {
            input_entry.mode = 0o660;
        }
        scalar_nodes.insert(INPUT_SUSPEND_NODE.to_string(), input_entry);

        let top_app_uclamp_min = scalar_nodes
            .get("/dev/cpuctl/top-app/cpu.uclamp.min")
            .map(|e| e.value.clone())
            .unwrap_or_else(|| STOCK_TOP_APP_MIN.to_string());
        let fg_uclamp_min = scalar_nodes
            .get("/dev/cpuctl/foreground/cpu.uclamp.min")
            .map(|e| e.value.clone())
            .unwrap_or_else(|| STOCK_FG_MIN.to_string());

        let timestamp_epoch = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);

        Self {
            boot_id: boot_id.to_string(),
            timestamp_epoch,
            top_app_uclamp_min,
            fg_uclamp_min,
            scalar_nodes,
        }
    }

    fn probe_scalar_node(path: &str, stock_default: &str, use_live_if_clean: bool) -> NodeEntry {
        let existed = node_exists(path);
        let (mode, uid, gid) = Self::stat_node(path);

        if !existed {
            return NodeEntry {
                path: path.to_string(),
                value: stock_default.to_string(),
                existed: false,
                is_readable: false,
                mode,
                uid,
                gid,
            };
        }

        match read_node(path) {
            Ok(raw) => {
                let live_val = raw.trim();
                let val = if use_live_if_clean && !live_val.is_empty() && !live_val.contains('\n') {
                    live_val.to_string()
                } else {
                    stock_default.to_string()
                };
                NodeEntry {
                    path: path.to_string(),
                    value: val,
                    existed: true,
                    is_readable: true,
                    mode,
                    uid,
                    gid,
                }
            }
            Err(_) => NodeEntry {
                path: path.to_string(),
                value: stock_default.to_string(),
                existed: true,
                is_readable: false,
                mode,
                uid,
                gid,
            },
        }
    }

    fn stat_node(path: &str) -> (u32, Option<u32>, Option<u32>) {
        #[cfg(unix)]
        {
            use std::os::unix::fs::MetadataExt;
            if let Ok(meta) = fs::metadata(path) {
                return (meta.mode() & 0o777, Some(meta.uid()), Some(meta.gid()));
            }
            (0o644, None, None)
        }
        #[cfg(not(unix))]
        {
            let _ = path;
            (0o644, None, None)
        }
    }

    pub fn save_to_dir(&self, dir: &Path) -> Result<()> {
        Self::ensure_secure_dir(dir)?;
        let snapshot_path = dir.join("baseline.json");
        let json = serde_json::to_string_pretty(self)?;
        fs::write(&snapshot_path, json)
            .map_err(|e| GameSpaceError::KernelIo(snapshot_path.to_string_lossy().into_owned(), e))?;
        let _ = set_mode_and_owner(&snapshot_path.to_string_lossy(), Some(0o600), None, None);
        Ok(())
    }

    /// Restores every scalar node's baseline value and original POSIX mode/owner.
    pub fn revert_all(&self) -> Result<()> {
        let mut first_err = None;
        for entry in self.scalar_nodes.values() {
            if !entry.existed {
                continue;
            }
            if let Err(e) = write_if_exists(&entry.path, &format!("{}\n", entry.value)) {
                log::warn!("Snapshot revert warning for {}: {}", entry.path, e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
                continue;
            }
            if entry.mode > 0 {
                let _ = set_mode_and_owner(&entry.path, Some(entry.mode), entry.uid, entry.gid);
            }
        }

        // Readback verification for readable scalar nodes
        for entry in self.scalar_nodes.values() {
            if entry.existed && entry.is_readable {
                if let Ok(actual) = read_node(&entry.path) {
                    if actual.trim() != entry.value {
                        log::warn!(
                            "Post-revert readback mismatch at {}: got '{}', expected '{}'",
                            entry.path,
                            actual.trim(),
                            entry.value
                        );
                    }
                }
            }
        }

        match first_err {
            Some(e) => Err(e),
            None => Ok(()),
        }
    }

    /// Generates an emergency shell revert script covering all stock subsystems, permissions,
    /// thermal daemons, PPM, FPSGO, uclamp, charging, and display refresh rate.
    pub fn write_revert_script(dir: &Path) -> Result<PathBuf> {
        Self::ensure_secure_dir(dir)?;
        let script_path = dir.join("revert_emergency.sh");
        let content = format!(
            "#!/system/bin/sh\n\
# Emergency Xiaomi 11T (agate) stock baseline recovery script\n\
killall -CONT mi_thermald thermalloadalgod 2>/dev/null\n\
[ -e \"{sspm}\" ] && printf \"{sspm_v}\\n\" > \"{sspm}\"\n\
[ -e \"{clbcct}\" ] && printf \"{clbcct_v}\\n\" > \"{clbcct}\"\n\
[ -e \"{clabcct}\" ] && printf \"{clabcct_v}\\n\" > \"{clabcct}\"\n\
[ -e \"{clabcct_lcm}\" ] && printf \"{clabcct_lcm_v}\\n\" > \"{clabcct_lcm}\"\n\
[ -e \"{ppm_therm}\" ] && printf \"{ppm_therm_v}\\n\" > \"{ppm_therm}\"\n\
for p in 0 1 2 3 4 5 6 7 9; do\n\
  [ -e \"{ppm_pol}\" ] && printf \"$p 1\\n\" > \"{ppm_pol}\"\n\
done\n\
[ -e \"{ppm_pol}\" ] && printf \"8 0\\n\" > \"{ppm_pol}\"\n\
for c in 0 1 2; do\n\
  [ -e \"{ppm_min}\" ] && printf \"$c -1\\n\" > \"{ppm_min}\"\n\
  [ -e \"{ppm_max}\" ] && printf \"$c -1\\n\" > \"{ppm_max}\"\n\
done\n\
[ -e \"{fpsgo_force}\" ] && printf \"{fpsgo_force_v}\\n\" > \"{fpsgo_force}\"\n\
[ -e \"{fpsgo_en}\" ] && printf \"1\\n\" > \"{fpsgo_en}\"\n\
[ -e \"{gpu_boost}\" ] && printf \"{gpu_boost_v}\\n\" > \"{gpu_boost}\"\n\
[ -e \"{thrm_lim}\" ] && printf \"{thrm_lim_v}\\n\" > \"{thrm_lim}\"\n\
[ -e \"{thrm_fps}\" ] && printf \"1\\n\" > \"{thrm_fps}\"\n\
[ -e \"{down_thr}\" ] && printf \"1\\n\" > \"{down_thr}\"\n\
[ -e \"{ultra}\" ] && printf \"0\\n\" > \"{ultra}\"\n\
[ -e \"{gbe1}\" ] && printf \"0\\n\" > \"{gbe1}\"\n\
[ -e \"{gbe2}\" ] && printf \"0\\n\" > \"{gbe2}\"\n\
[ -e \"/dev/cpuctl/top-app/cpu.uclamp.min\" ] && printf \"{top_min}\\n\" > \"/dev/cpuctl/top-app/cpu.uclamp.min\"\n\
[ -e \"/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive\" ] && printf \"1\\n\" > \"/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive\"\n\
[ -e \"/dev/cpuctl/foreground/cpu.uclamp.min\" ] && printf \"{fg_min}\\n\" > \"/dev/cpuctl/foreground/cpu.uclamp.min\"\n\
[ -e \"{input_susp}\" ] && printf \"0\\n\" > \"{input_susp}\" && chmod 660 \"{input_susp}\" && chown 1000:1000 \"{input_susp}\"\n\
settings delete system min_refresh_rate 2>/dev/null\n",
            sspm = SSPM_THERMAL_THROTTLE,
            sspm_v = STOCK_SSPM_THERMAL_THROTTLE,
            clbcct = CLBCCT,
            clbcct_v = STOCK_CLBCCT,
            clabcct = CLABCCT,
            clabcct_v = STOCK_CLABCCT,
            clabcct_lcm = CLABCCT_LCMOFF,
            clabcct_lcm_v = STOCK_CLABCCT_LCMOFF,
            ppm_therm = PPM_THERMAL_LIMIT,
            ppm_therm_v = STOCK_PPM_THERMAL_LIMIT,
            ppm_pol = PPM_POLICY_STATUS,
            ppm_min = PPM_HARD_USERLIMIT_MIN_CPU_FREQ,
            ppm_max = PPM_HARD_USERLIMIT_MAX_CPU_FREQ,
            fpsgo_force = FPSGO_FORCE_ONOFF,
            fpsgo_force_v = STOCK_FPSGO_FORCE_ONOFF,
            fpsgo_en = FPSGO_ENABLE,
            gpu_boost = FPSGO_GPU_BLOCK_BOOST,
            gpu_boost_v = STOCK_GPU_BLOCK_BOOST,
            thrm_lim = FBT_THRM_LIMIT_CPU,
            thrm_lim_v = STOCK_FBT_THRM_LIMIT_CPU,
            thrm_fps = FBT_THRM_ACTIVATE_FPS,
            down_thr = FBT_DOWN_THROTTLE,
            ultra = FBT_ULTRA_RESCUE,
            gbe1 = GBE_ENABLE1,
            gbe2 = GBE_ENABLE2,
            top_min = STOCK_TOP_APP_MIN,
            fg_min = STOCK_FG_MIN,
            input_susp = INPUT_SUSPEND_NODE,
        );

        fs::write(&script_path, content)
            .map_err(|e| GameSpaceError::KernelIo(script_path.to_string_lossy().into_owned(), e))?;
        let _ = set_mode_and_owner(&script_path.to_string_lossy(), Some(0o700), None, None);
        Ok(script_path)
    }
}
