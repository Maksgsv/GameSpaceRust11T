use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

use crate::error::Result;
use crate::kernel::display::{
    EXTREME_RR_BASELINE_NAME, MIN_RR_BASELINE_NAME, PEAK_RR_BASELINE_NAME, SATURATION_ACTIVE_NAME,
    USER_RR_BASELINE_NAME,
};
use crate::kernel::fpsgo::{
    FBT_DOWN_THROTTLE, FBT_THRM_ACTIVATE_FPS, FBT_THRM_LIMIT_CPU, FBT_ULTRA_RESCUE, FPSGO_ENABLE,
    FPSGO_FORCE_ONOFF, FPSGO_GPU_BLOCK_BOOST, FSTB_MARGIN_MODE, FSTB_MARGIN_MODE_GPU, GBE_ENABLE1,
    GBE_ENABLE2, STOCK_FBT_DOWN_THROTTLE, STOCK_FBT_THRM_ACTIVATE_FPS, STOCK_FBT_THRM_LIMIT_CPU,
    STOCK_FBT_ULTRA_RESCUE, STOCK_FPSGO_ENABLE, STOCK_FPSGO_FORCE_ONOFF, STOCK_FSTB_MARGIN_MODE,
    STOCK_FSTB_MARGIN_MODE_GPU, STOCK_GBE_ENABLE, STOCK_GPU_BLOCK_BOOST,
};
use crate::kernel::io::{
    ensure_secure_dir as io_ensure_secure_dir, node_exists, read_node, set_mode_and_owner,
    write_atomic_secure, write_if_exists,
};
use crate::kernel::power::INPUT_SUSPEND_NODE;
use crate::kernel::ppm::{
    PPM_ENABLED, PPM_HARD_USERLIMIT_MAX_CPU_FREQ, PPM_HARD_USERLIMIT_MIN_CPU_FREQ,
    PPM_POLICY_STATUS,
};
use crate::kernel::thermal::{
    sanitize_sspm_value, CLABCCT, CLABCCT_LCMOFF, CLBCCT, PPM_THERMAL_LIMIT,
    SSPM_THERMAL_THROTTLE, STOCK_CLABCCT, STOCK_CLABCCT_LCMOFF, STOCK_CLBCCT,
    STOCK_PPM_THERMAL_LIMIT, STOCK_SSPM_THERMAL_THROTTLE,
};
use crate::kernel::uclamp::{
    UclampManager, STOCK_FG_MIN, STOCK_LATENCY_SENSITIVE, STOCK_TOP_APP_MIN,
};

pub const DEFAULT_AGATE_DIR: &str = "/data/adb/agate";
pub const BOOT_ID_PATH: &str = "/proc/sys/kernel/random/boot_id";

const INPUT_SUSPEND_MODE: u32 = 0o660;
const SYSTEM_UID: u32 = 1000;
const SYSTEM_GID: u32 = 1000;
const LEGACY_UNKNOWN_BOOT_ID: &str = "unknown-boot";

static FALLBACK_BOOT_ID: OnceLock<String> = OnceLock::new();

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

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct KernelSnapshot {
    pub boot_id: String,
    pub timestamp_epoch: u64,
    pub top_app_uclamp_min: String,
    pub fg_uclamp_min: String,
    pub scalar_nodes: BTreeMap<String, NodeEntry>,
}

const SCALAR_STOCK_DEFAULTS: [(&str, &str); 17] = [
    ("/dev/cpuctl/top-app/cpu.uclamp.min", STOCK_TOP_APP_MIN),
    (
        "/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive",
        STOCK_LATENCY_SENSITIVE,
    ),
    ("/dev/cpuctl/foreground/cpu.uclamp.min", STOCK_FG_MIN),
    (
        "/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive",
        STOCK_LATENCY_SENSITIVE,
    ),
    (FPSGO_FORCE_ONOFF, STOCK_FPSGO_FORCE_ONOFF),
    (FPSGO_ENABLE, STOCK_FPSGO_ENABLE),
    (FPSGO_GPU_BLOCK_BOOST, STOCK_GPU_BLOCK_BOOST),
    (FSTB_MARGIN_MODE, STOCK_FSTB_MARGIN_MODE),
    (FSTB_MARGIN_MODE_GPU, STOCK_FSTB_MARGIN_MODE_GPU),
    (FBT_DOWN_THROTTLE, STOCK_FBT_DOWN_THROTTLE),
    (FBT_THRM_ACTIVATE_FPS, STOCK_FBT_THRM_ACTIVATE_FPS),
    (FBT_THRM_LIMIT_CPU, STOCK_FBT_THRM_LIMIT_CPU),
    (FBT_ULTRA_RESCUE, STOCK_FBT_ULTRA_RESCUE),
    (GBE_ENABLE1, STOCK_GBE_ENABLE),
    (GBE_ENABLE2, STOCK_GBE_ENABLE),
    (PPM_ENABLED, "1"),
    (SSPM_THERMAL_THROTTLE, STOCK_SSPM_THERMAL_THROTTLE),
];

fn stock_default_for_path(path: &str) -> Option<&'static str> {
    if path == INPUT_SUSPEND_NODE {
        return Some("0");
    }
    SCALAR_STOCK_DEFAULTS
        .iter()
        .find(|(p, _)| *p == path)
        .map(|(_, v)| *v)
}

fn is_strict_signed_int(s: &str) -> bool {
    let digits = s.strip_prefix('-').unwrap_or(s);
    !digits.is_empty() && digits.bytes().all(|b| b.is_ascii_digit())
}

fn shell_single_quote(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 2);
    out.push('\'');
    for ch in s.chars() {
        if ch == '\'' {
            out.push_str("'\\''");
        } else {
            out.push(ch);
        }
    }
    out.push('\'');
    out
}

impl KernelSnapshot {
    pub fn read_boot_id() -> String {
        if let Some(id) = fs::read_to_string(BOOT_ID_PATH)
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty() && s != LEGACY_UNKNOWN_BOOT_ID)
        {
            return id;
        }
        FALLBACK_BOOT_ID
            .get_or_init(|| {
                let nanos = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_nanos())
                    .unwrap_or(0);
                format!("unknown-boot-{}-{}", std::process::id(), nanos)
            })
            .clone()
    }

    pub fn is_allowed_snapshot_path(path: &str) -> bool {
        stock_default_for_path(path).is_some()
    }

    pub fn ensure_secure_dir(dir: &Path) -> Result<()> {
        io_ensure_secure_dir(dir)
    }

    pub fn load_existing_for_current_boot(dir: &Path) -> Option<Self> {
        let snapshot_path = dir.join("baseline.json");
        let current_boot_id = Self::read_boot_id();
        let raw = fs::read_to_string(&snapshot_path).ok()?;
        let existing = serde_json::from_str::<KernelSnapshot>(&raw).ok()?;
        (existing.boot_id != LEGACY_UNKNOWN_BOOT_ID && existing.boot_id == current_boot_id)
            .then_some(existing)
    }

    pub fn load_or_capture(dir: &Path) -> Result<Self> {
        Self::ensure_secure_dir(dir)?;
        let snapshot_path = dir.join("baseline.json");
        let current_boot_id = Self::read_boot_id();

        if snapshot_path.exists() {
            if let Ok(raw) = fs::read_to_string(&snapshot_path) {
                if let Ok(existing) = serde_json::from_str::<KernelSnapshot>(&raw) {
                    if existing.boot_id != LEGACY_UNKNOWN_BOOT_ID
                        && existing.boot_id == current_boot_id
                    {
                        return Ok(existing);
                    }
                    log::info!(
                        "New boot detected ({} -> {}), recapturing kernel baseline",
                        existing.boot_id,
                        current_boot_id
                    );
                } else {
                    log::warn!("Corrupt baseline.json detected; recapturing clean/stock baseline");
                }
            }
        }

        let snap = Self::capture_clean_or_stock_table_in(&current_boot_id, dir);
        snap.save_to_dir(dir)?;
        Self::write_revert_script_with_snapshot(dir, Some(&snap))?;
        Ok(snap)
    }

    pub fn capture_clean_or_stock_table(boot_id: &str) -> Self {
        Self::capture_clean_or_stock_table_in(boot_id, Path::new(DEFAULT_AGATE_DIR))
    }

    pub fn capture_clean_or_stock_table_in(boot_id: &str, state_dir: &Path) -> Self {
        let is_clean = UclampManager::is_clean_baseline_in(state_dir);
        let mut scalar_nodes = BTreeMap::new();

        for (path, stock_default) in SCALAR_STOCK_DEFAULTS {
            let entry = Self::probe_scalar_node(path, stock_default, is_clean);
            scalar_nodes.insert(path.to_string(), entry);
        }

        let mut input_entry = Self::probe_scalar_node(INPUT_SUSPEND_NODE, "0", is_clean);
        input_entry.value = "0".to_string();
        input_entry.mode = INPUT_SUSPEND_MODE;
        input_entry.uid = Some(SYSTEM_UID);
        input_entry.gid = Some(SYSTEM_GID);
        scalar_nodes.insert(INPUT_SUSPEND_NODE.to_string(), input_entry);

        let top_app_uclamp_min = scalar_nodes
            .get("/dev/cpuctl/top-app/cpu.uclamp.min")
            .map(|e| UclampManager::sanitize_stock_uclamp(Some(&e.value), STOCK_TOP_APP_MIN))
            .unwrap_or(STOCK_TOP_APP_MIN)
            .to_string();
        let fg_uclamp_min = scalar_nodes
            .get("/dev/cpuctl/foreground/cpu.uclamp.min")
            .map(|e| UclampManager::sanitize_stock_uclamp(Some(&e.value), STOCK_FG_MIN))
            .unwrap_or(STOCK_FG_MIN)
            .to_string();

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

    pub fn sspm_thermal_throttle_value(&self) -> &str {
        let raw = self
            .scalar_nodes
            .get(SSPM_THERMAL_THROTTLE)
            .map(|e| e.value.as_str());
        sanitize_sspm_value(raw)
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
        }
        #[cfg(not(unix))]
        let _ = path;
        (0, None, None)
    }

    pub fn save_to_dir(&self, dir: &Path) -> Result<()> {
        Self::ensure_secure_dir(dir)?;
        let snapshot_path = dir.join("baseline.json");
        let json = serde_json::to_string_pretty(self)?;
        write_atomic_secure(&snapshot_path, &json, 0o600)?;
        Ok(())
    }

    pub fn safe_revert_value(entry: &NodeEntry) -> &str {
        let trimmed = entry.value.trim();
        match entry.path.as_str() {
            INPUT_SUSPEND_NODE => "0",
            "/dev/cpuctl/top-app/cpu.uclamp.min" => {
                UclampManager::sanitize_stock_uclamp(Some(trimmed), STOCK_TOP_APP_MIN)
            }
            "/dev/cpuctl/foreground/cpu.uclamp.min" => {
                UclampManager::sanitize_stock_uclamp(Some(trimmed), STOCK_FG_MIN)
            }
            SSPM_THERMAL_THROTTLE => sanitize_sspm_value(Some(trimmed)),
            FPSGO_FORCE_ONOFF => match trimmed {
                "0" | "1" | "2" => trimmed,
                _ => STOCK_FPSGO_FORCE_ONOFF,
            },
            "/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive"
            | "/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive"
            | FPSGO_ENABLE
            | FSTB_MARGIN_MODE
            | FSTB_MARGIN_MODE_GPU
            | FBT_DOWN_THROTTLE
            | FBT_THRM_ACTIVATE_FPS
            | FBT_ULTRA_RESCUE
            | GBE_ENABLE1
            | GBE_ENABLE2
            | PPM_ENABLED => {
                let fallback = stock_default_for_path(&entry.path).unwrap_or("0");
                match trimmed {
                    "0" | "1" => trimmed,
                    _ => fallback,
                }
            }
            FPSGO_GPU_BLOCK_BOOST | FBT_THRM_LIMIT_CPU => {
                let fallback = stock_default_for_path(&entry.path).unwrap_or("-1");
                if is_strict_signed_int(trimmed) && trimmed.parse::<i32>().is_ok() {
                    trimmed
                } else {
                    fallback
                }
            }
            _ => "",
        }
    }

    pub fn safe_revert_mode_and_owner(
        entry: &NodeEntry,
    ) -> (Option<u32>, Option<u32>, Option<u32>) {
        if entry.path == INPUT_SUSPEND_NODE {
            return (
                Some(INPUT_SUSPEND_MODE),
                Some(SYSTEM_UID),
                Some(SYSTEM_GID),
            );
        }
        if entry.mode > 0 && entry.mode <= 0o777 && (entry.uid.is_some() || entry.gid.is_some()) {
            (Some(entry.mode), entry.uid, entry.gid)
        } else {
            (None, None, None)
        }
    }

    pub fn revert_all(&self) -> Result<()> {
        let mut first_err = None;
        for entry in self.scalar_nodes.values() {
            if !entry.existed || !Self::is_allowed_snapshot_path(&entry.path) {
                if entry.existed {
                    log::warn!("Ignoring non-allowlisted path in baseline.json: {}", entry.path);
                }
                continue;
            }
            let val = Self::safe_revert_value(entry);
            if let Err(e) = write_if_exists(&entry.path, &format!("{}\n", val)) {
                log::warn!("Snapshot revert warning for {}: {}", entry.path, e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
                continue;
            }
            let (mode, uid, gid) = Self::safe_revert_mode_and_owner(entry);
            if mode.is_some() || uid.is_some() || gid.is_some() {
                let _ = set_mode_and_owner(&entry.path, mode, uid, gid);
            }
        }

        for entry in self.scalar_nodes.values() {
            if entry.existed
                && entry.is_readable
                && Self::is_allowed_snapshot_path(&entry.path)
            {
                let val = Self::safe_revert_value(entry);
                if let Ok(actual) = read_node(&entry.path) {
                    let matched = if entry.path == super::fpsgo::FPSGO_FORCE_ONOFF
                        && super::fpsgo::is_stock_force_onoff(val)
                    {
                        super::fpsgo::is_stock_force_onoff(&actual)
                    } else if entry.path == super::thermal::SSPM_THERMAL_THROTTLE {
                        super::thermal::sanitize_sspm_value(Some(&actual)) == val
                    } else {
                        actual.trim() == val
                    };
                    if !matched {
                        log::warn!(
                            "Post-revert readback mismatch at {}: got '{}', expected '{}'",
                            entry.path,
                            actual.trim(),
                            val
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

    pub fn write_revert_script(dir: &Path) -> Result<PathBuf> {
        Self::write_revert_script_with_snapshot(dir, None)
    }

    pub fn write_revert_script_with_snapshot(
        dir: &Path,
        snap: Option<&KernelSnapshot>,
    ) -> Result<PathBuf> {
        Self::ensure_secure_dir(dir)?;
        let script_path = dir.join("revert_emergency.sh");
        let sspm_v = snap
            .map(KernelSnapshot::sspm_thermal_throttle_value)
            .unwrap_or(STOCK_SSPM_THERMAL_THROTTLE);
        let top_min = UclampManager::sanitize_stock_uclamp(
            snap.map(|s| s.top_app_uclamp_min.as_str()),
            STOCK_TOP_APP_MIN,
        );
        let fg_min = UclampManager::sanitize_stock_uclamp(
            snap.map(|s| s.fg_uclamp_min.as_str()),
            STOCK_FG_MIN,
        );
        let state_dir_quoted = shell_single_quote(&dir.to_string_lossy());

        let content = format!(
            "#!/system/bin/sh\n\
AGATE_DIR={agate_dir_q}\n\
[ -e \"{sspm}\" ] && printf \"{sspm_v}\\n\" > \"{sspm}\"\n\
[ -e \"{clbcct}\" ] && printf \"{clbcct_v}\\n\" > \"{clbcct}\"\n\
[ -e \"{clabcct}\" ] && printf \"{clabcct_v}\\n\" > \"{clabcct}\"\n\
[ -e \"{clabcct_lcm}\" ] && printf \"{clabcct_lcm_v}\\n\" > \"{clabcct_lcm}\"\n\
[ -e \"{ppm_therm}\" ] && printf \"{ppm_therm_v}\\n\" > \"{ppm_therm}\"\n\
[ -e \"{ppm_en}\" ] && printf \"1\\n\" > \"{ppm_en}\"\n\
for c in 0 1 2; do\n\
  [ -e \"{ppm_min}\" ] && printf \"$c -1\\n\" > \"{ppm_min}\"\n\
  [ -e \"{ppm_max}\" ] && printf \"$c -1\\n\" > \"{ppm_max}\"\n\
done\n\
if [ ! -e \"{ppm_min}\" ]; then\n\
  for d in /sys/devices/system/cpu/cpufreq/policy*; do\n\
    [ -f \"$d/cpuinfo_min_freq\" ] && [ -f \"$d/scaling_min_freq\" ] && cat \"$d/cpuinfo_min_freq\" > \"$d/scaling_min_freq\"\n\
    [ -f \"$d/cpuinfo_max_freq\" ] && [ -f \"$d/scaling_max_freq\" ] && cat \"$d/cpuinfo_max_freq\" > \"$d/scaling_max_freq\"\n\
    [ -f \"$d/scaling_governor\" ] && printf \"schedutil\\n\" > \"$d/scaling_governor\" 2>/dev/null\n\
  done\n\
fi\n\
if [ -e \"{ppm_pol}\" ]; then\n\
  if grep -qE '^\\[1\\] PPM_POLICY_(PWR_THRO|THERMAL)' \"{ppm_pol}\" 2>/dev/null; then\n\
    printf \"1 1\\n\" > \"{ppm_pol}\"\n\
    printf \"2 1\\n\" > \"{ppm_pol}\"\n\
    printf \"3 1\\n\" > \"{ppm_pol}\"\n\
  else\n\
    for p in 3 4 5 6; do\n\
      printf \"$p 1\\n\" > \"{ppm_pol}\"\n\
    done\n\
  fi\n\
fi\n\
[ -e \"{fpsgo_force}\" ] && printf \"{fpsgo_force_v}\\n\" > \"{fpsgo_force}\"\n\
[ -e \"{fpsgo_en}\" ] && printf \"{fpsgo_en_v}\\n\" > \"{fpsgo_en}\"\n\
[ -e \"{gpu_boost}\" ] && printf \"{gpu_boost_v}\\n\" > \"{gpu_boost}\"\n\
[ -e \"{margin_mode}\" ] && printf \"{margin_mode_v}\\n\" > \"{margin_mode}\"\n\
[ -e \"{margin_mode_gpu}\" ] && printf \"{margin_mode_gpu_v}\\n\" > \"{margin_mode_gpu}\"\n\
[ -e \"{thrm_lim}\" ] && printf \"{thrm_lim_v}\\n\" > \"{thrm_lim}\"\n\
[ -e \"{thrm_fps}\" ] && printf \"{thrm_fps_v}\\n\" > \"{thrm_fps}\"\n\
[ -e \"{down_thr}\" ] && printf \"{down_thr_v}\\n\" > \"{down_thr}\"\n\
[ -e \"{ultra}\" ] && printf \"{ultra_v}\\n\" > \"{ultra}\"\n\
[ -e \"{gbe1}\" ] && printf \"{gbe_v}\\n\" > \"{gbe1}\"\n\
[ -e \"{gbe2}\" ] && printf \"{gbe_v}\\n\" > \"{gbe2}\"\n\
[ -e \"/dev/cpuctl/top-app/cpu.uclamp.min\" ] && printf \"{top_min}\\n\" > \"/dev/cpuctl/top-app/cpu.uclamp.min\"\n\
[ -e \"/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive\" ] && printf \"{lat_sens}\\n\" > \"/dev/cpuctl/top-app/cpu.uclamp.latency_sensitive\"\n\
[ -e \"/dev/cpuctl/foreground/cpu.uclamp.min\" ] && printf \"{fg_min}\\n\" > \"/dev/cpuctl/foreground/cpu.uclamp.min\"\n\
[ -e \"/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive\" ] && printf \"{lat_sens}\\n\" > \"/dev/cpuctl/foreground/cpu.uclamp.latency_sensitive\"\n\
[ -e \"/dev/stune/top-app/schedtune.boost\" ] && printf \"0\\n\" > \"/dev/stune/top-app/schedtune.boost\"\n\
[ -e \"/dev/stune/top-app/schedtune.prefer_idle\" ] && printf \"0\\n\" > \"/dev/stune/top-app/schedtune.prefer_idle\"\n\
[ -e \"/dev/stune/foreground/schedtune.boost\" ] && printf \"0\\n\" > \"/dev/stune/foreground/schedtune.boost\"\n\
[ -e \"/dev/stune/foreground/schedtune.prefer_idle\" ] && printf \"0\\n\" > \"/dev/stune/foreground/schedtune.prefer_idle\"\n\
[ -e \"{input_susp}\" ] && printf \"0\\n\" > \"{input_susp}\" && chmod 660 \"{input_susp}\" && chown 1000:1000 \"{input_susp}\"\n\
[ -e \"/sys/class/power_supply/battery/charging_enabled\" ] && printf \"1\\n\" > \"/sys/class/power_supply/battery/charging_enabled\"\n\
killall -CONT mi_thermald thermalloadalgod 2>/dev/null\n\
for pair in \"{min_rr_f}:min_refresh_rate\" \"{peak_rr_f}:peak_refresh_rate\" \"{user_rr_f}:user_refresh_rate\" \"{extreme_rr_f}:extreme_refresh_rate\"; do\n\
  f=\"$AGATE_DIR/${{pair%%:*}}\"\n\
  k=\"${{pair#*:}}\"\n\
  if [ -f \"$f\" ]; then\n\
    v=\"$(cat \"$f\" 2>/dev/null)\"\n\
    if [ \"$v\" = \"__UNSET__\" ]; then\n\
      settings delete system \"$k\" >/dev/null 2>&1 && rm -f \"$f\"\n\
    elif [ -n \"$v\" ]; then\n\
      settings put system \"$k\" \"$v\" >/dev/null 2>&1 && rm -f \"$f\"\n\
    fi\n\
  fi\n\
done\n\
if [ -f \"$AGATE_DIR/{sat_active_f}\" ]; then\n\
  /system/bin/service call SurfaceFlinger 1022 f 1.0 >/dev/null 2>&1 && rm -f \"$AGATE_DIR/{sat_active_f}\"\n\
fi\n\
rm -f \"$AGATE_DIR/tuning.active\" \"$AGATE_DIR/thermal_bypass.active\" 2>/dev/null\n",
            agate_dir_q = state_dir_quoted,
            sspm = SSPM_THERMAL_THROTTLE,
            sspm_v = sspm_v,
            clbcct = CLBCCT,
            clbcct_v = STOCK_CLBCCT,
            clabcct = CLABCCT,
            clabcct_v = STOCK_CLABCCT,
            clabcct_lcm = CLABCCT_LCMOFF,
            clabcct_lcm_v = STOCK_CLABCCT_LCMOFF,
            ppm_therm = PPM_THERMAL_LIMIT,
            ppm_therm_v = STOCK_PPM_THERMAL_LIMIT,
            ppm_en = PPM_ENABLED,
            ppm_pol = PPM_POLICY_STATUS,
            ppm_min = PPM_HARD_USERLIMIT_MIN_CPU_FREQ,
            ppm_max = PPM_HARD_USERLIMIT_MAX_CPU_FREQ,
            fpsgo_force = FPSGO_FORCE_ONOFF,
            fpsgo_force_v = STOCK_FPSGO_FORCE_ONOFF,
            fpsgo_en = FPSGO_ENABLE,
            fpsgo_en_v = STOCK_FPSGO_ENABLE,
            gpu_boost = FPSGO_GPU_BLOCK_BOOST,
            gpu_boost_v = STOCK_GPU_BLOCK_BOOST,
            margin_mode = FSTB_MARGIN_MODE,
            margin_mode_v = STOCK_FSTB_MARGIN_MODE,
            margin_mode_gpu = FSTB_MARGIN_MODE_GPU,
            margin_mode_gpu_v = STOCK_FSTB_MARGIN_MODE_GPU,
            thrm_lim = FBT_THRM_LIMIT_CPU,
            thrm_lim_v = STOCK_FBT_THRM_LIMIT_CPU,
            thrm_fps = FBT_THRM_ACTIVATE_FPS,
            thrm_fps_v = STOCK_FBT_THRM_ACTIVATE_FPS,
            down_thr = FBT_DOWN_THROTTLE,
            down_thr_v = STOCK_FBT_DOWN_THROTTLE,
            ultra = FBT_ULTRA_RESCUE,
            ultra_v = STOCK_FBT_ULTRA_RESCUE,
            gbe1 = GBE_ENABLE1,
            gbe2 = GBE_ENABLE2,
            gbe_v = STOCK_GBE_ENABLE,
            top_min = top_min,
            fg_min = fg_min,
            lat_sens = STOCK_LATENCY_SENSITIVE,
            input_susp = INPUT_SUSPEND_NODE,
            min_rr_f = MIN_RR_BASELINE_NAME,
            peak_rr_f = PEAK_RR_BASELINE_NAME,
            user_rr_f = USER_RR_BASELINE_NAME,
            extreme_rr_f = EXTREME_RR_BASELINE_NAME,
            sat_active_f = SATURATION_ACTIVE_NAME,
        );

        write_atomic_secure(&script_path, &content, 0o700)?;
        Ok(script_path)
    }
}
