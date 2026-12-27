use crate::error::Result;
use crate::kernel::io::{node_exists, read_node, write_if_exists};

pub const FPSGO_ENABLE: &str = "/sys/kernel/fpsgo/common/fpsgo_enable";
pub const FPSGO_FORCE_ONOFF: &str = "/sys/kernel/fpsgo/common/force_onoff";
pub const FPSGO_GPU_BLOCK_BOOST: &str = "/sys/kernel/fpsgo/common/gpu_block_boost";
pub const FSTB_MARGIN_MODE: &str = "/sys/kernel/fpsgo/fstb/margin_mode";
pub const FSTB_MARGIN_MODE_GPU: &str = "/sys/kernel/fpsgo/fstb/margin_mode_gpu";
pub const FBT_DOWN_THROTTLE: &str = "/sys/kernel/fpsgo/fbt/down_throttle_enable";
pub const FBT_THRM_ACTIVATE_FPS: &str = "/sys/kernel/fpsgo/fbt/thrm_activate_fps";
pub const FBT_THRM_LIMIT_CPU: &str = "/sys/kernel/fpsgo/fbt/thrm_limit_cpu";
pub const FBT_ULTRA_RESCUE: &str = "/sys/kernel/fpsgo/fbt/ultra_rescue";
pub const GBE_ENABLE1: &str = "/sys/kernel/gbe/gbe_enable1";
pub const GBE_ENABLE2: &str = "/sys/kernel/gbe/gbe_enable2";

pub const FPSGO_FORCE_OFF: &str = "0";
pub const FPSGO_FORCE_ON: &str = "1";
pub const FPSGO_FREE: &str = "2";

pub const STOCK_FPSGO_ENABLE: &str = "1";
pub const STOCK_FPSGO_FORCE_ONOFF: &str = FPSGO_FREE;

/// Kernel `force_onoff` accepts `"0"`/`"1"`/`"2"` on write, while readback prints
/// `"free"` in stock unforced mode on MTK FPSGO kernels.
pub fn is_stock_force_onoff(raw: &str) -> bool {
    let t = raw.trim();
    t == STOCK_FPSGO_FORCE_ONOFF || t.eq_ignore_ascii_case("free")
}
pub const STOCK_GPU_BLOCK_BOOST: &str = "-1";
pub const STOCK_FSTB_MARGIN_MODE: &str = "0";
pub const STOCK_FSTB_MARGIN_MODE_GPU: &str = "0";
pub const STOCK_FBT_DOWN_THROTTLE: &str = "1";
pub const STOCK_FBT_THRM_ACTIVATE_FPS: &str = "1";
pub const STOCK_FBT_THRM_LIMIT_CPU: &str = "-1";
pub const STOCK_FBT_ULTRA_RESCUE: &str = "0";
pub const STOCK_GBE_ENABLE: &str = "0";

pub const BALANCED_WRITES: [(&str, &str); 11] = [
    (FPSGO_FORCE_ONOFF, FPSGO_FORCE_ON),
    (FPSGO_ENABLE, STOCK_FPSGO_ENABLE),
    (FPSGO_GPU_BLOCK_BOOST, "0"),
    (FSTB_MARGIN_MODE, STOCK_FSTB_MARGIN_MODE),
    (FSTB_MARGIN_MODE_GPU, STOCK_FSTB_MARGIN_MODE_GPU),
    (FBT_DOWN_THROTTLE, STOCK_FBT_DOWN_THROTTLE),
    (FBT_THRM_ACTIVATE_FPS, STOCK_FBT_THRM_ACTIVATE_FPS),
    (FBT_THRM_LIMIT_CPU, STOCK_FBT_THRM_LIMIT_CPU),
    (FBT_ULTRA_RESCUE, "1"),
    (GBE_ENABLE1, "1"),
    (GBE_ENABLE2, "1"),
];

const DISABLE_WRITES: [(&str, &str); 11] = [
    (FPSGO_FORCE_ONOFF, FPSGO_FORCE_OFF),
    (FPSGO_ENABLE, "0"),
    (FPSGO_GPU_BLOCK_BOOST, "-1"),
    (FSTB_MARGIN_MODE, "0"),
    (FSTB_MARGIN_MODE_GPU, "0"),
    (FBT_DOWN_THROTTLE, "0"),
    (FBT_THRM_ACTIVATE_FPS, "0"),
    (FBT_THRM_LIMIT_CPU, "-1"),
    (FBT_ULTRA_RESCUE, "0"),
    (GBE_ENABLE1, "0"),
    (GBE_ENABLE2, "0"),
];

const STOCK_WRITES: [(&str, &str); 11] = [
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
];

fn write_pairs(pairs: &[(&str, &str)], collect_errors: bool) -> Result<()> {
    let mut first_err = None;
    for &(path, val) in pairs {
        if let Err(e) = write_if_exists(path, &format!("{}\n", val)) {
            if !collect_errors {
                return Err(e);
            }
            log::warn!("FPSGO write warning at {}: {}", path, e);
            if first_err.is_none() {
                first_err = Some(e);
            }
        }
    }
    match first_err {
        Some(e) => Err(e),
        None => Ok(()),
    }
}

pub struct FpsgoController;

impl FpsgoController {
    pub fn is_supported() -> bool {
        node_exists(FPSGO_ENABLE)
    }

    pub fn is_throttling_disabled() -> bool {
        read_node(FPSGO_ENABLE)
            .map(|v| v.trim() == "0")
            .unwrap_or(false)
    }

    pub fn disable_throttling() -> Result<()> {
        write_pairs(&DISABLE_WRITES, false)?;
        log::info!("Disabled FPSGO throttling (thrm_limit_cpu=-1, gpu_block_boost=-1)");
        Ok(())
    }

    pub fn apply_balanced() -> Result<()> {
        write_pairs(&BALANCED_WRITES, false)?;
        log::info!("Applied Balanced FPSGO profile");
        Ok(())
    }

    pub fn restore_defaults() -> Result<()> {
        write_pairs(&STOCK_WRITES, true)?;
        log::info!("Restored stock FPSGO defaults");
        Ok(())
    }
}
