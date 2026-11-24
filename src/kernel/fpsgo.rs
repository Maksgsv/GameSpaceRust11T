use crate::error::Result;
use crate::kernel::io::{read_node, write_if_exists};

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

// force_onoff store integer contract verified live on Xiaomi 11T (agate):
// 0 = force off (fpsgo_enable=0), 1 = force on, 2 = free (stock dynamic)
pub const FPSGO_FORCE_OFF: &str = "0";
pub const FPSGO_FORCE_ON: &str = "1";
pub const FPSGO_FREE: &str = "2";

// Verified stock values from Xiaomi 11T (agate) clean boot
pub const STOCK_FPSGO_ENABLE: &str = "1";
pub const STOCK_FPSGO_FORCE_ONOFF: &str = FPSGO_FREE;
pub const STOCK_GPU_BLOCK_BOOST: &str = "-1";
pub const STOCK_FSTB_MARGIN_MODE: &str = "0";
pub const STOCK_FSTB_MARGIN_MODE_GPU: &str = "0";
pub const STOCK_FBT_DOWN_THROTTLE: &str = "1";
pub const STOCK_FBT_THRM_ACTIVATE_FPS: &str = "1";
pub const STOCK_FBT_THRM_LIMIT_CPU: &str = "-1";
pub const STOCK_FBT_ULTRA_RESCUE: &str = "0";
pub const STOCK_GBE_ENABLE: &str = "0";

pub struct FpsgoController;

impl FpsgoController {
    /// Checks whether FPSGO engine is currently disabled (`fpsgo_enable == 0`).
    pub fn is_throttling_disabled() -> bool {
        read_node(FPSGO_ENABLE)
            .map(|v| v.trim() == "0")
            .unwrap_or(false)
    }

    /// Disables FPSGO/FBT frame-cap throttling while keeping `thrm_limit_cpu = -1` and
    /// `gpu_block_boost = -1` (note: in thermal_aware.c, any value != -1 enables CPU thermal limiting!).
    pub fn disable_throttling() -> Result<()> {
        write_if_exists(FPSGO_FORCE_ONOFF, &format!("{}\n", FPSGO_FORCE_OFF))?;
        write_if_exists(FPSGO_ENABLE, "0\n")?;
        write_if_exists(FPSGO_GPU_BLOCK_BOOST, "-1\n")?;
        write_if_exists(FSTB_MARGIN_MODE, "0\n")?;
        write_if_exists(FSTB_MARGIN_MODE_GPU, "0\n")?;
        write_if_exists(FBT_DOWN_THROTTLE, "0\n")?;
        write_if_exists(FBT_THRM_ACTIVATE_FPS, "0\n")?;
        write_if_exists(FBT_THRM_LIMIT_CPU, "-1\n")?;
        write_if_exists(FBT_ULTRA_RESCUE, "0\n")?;
        write_if_exists(GBE_ENABLE1, "0\n")?;
        write_if_exists(GBE_ENABLE2, "0\n")?;
        log::info!("Disabled FPSGO throttling (thrm_limit_cpu=-1, gpu_block_boost=-1)");
        Ok(())
    }

    /// Enables balanced GBE + FPSGO dynamic boost without forcing FPSGO completely off.
    pub fn apply_balanced() -> Result<()> {
        write_if_exists(FPSGO_FORCE_ONOFF, &format!("{}\n", FPSGO_FORCE_ON))?;
        write_if_exists(FPSGO_ENABLE, "1\n")?;
        write_if_exists(FPSGO_GPU_BLOCK_BOOST, "0\n")?;
        write_if_exists(FBT_THRM_LIMIT_CPU, "-1\n")?;
        write_if_exists(FBT_ULTRA_RESCUE, "1\n")?;
        write_if_exists(GBE_ENABLE1, "1\n")?;
        write_if_exists(GBE_ENABLE2, "1\n")?;
        log::info!("Applied Balanced FPSGO profile");
        Ok(())
    }

    /// Best-effort restoration of stock FPSGO/FSTB/FBT/GBE defaults.
    pub fn restore_defaults() -> Result<()> {
        let writes = [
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

        let mut first_err = None;
        for (path, val) in writes {
            if let Err(e) = write_if_exists(path, &format!("{}\n", val)) {
                log::warn!("FPSGO restore warning at {}: {}", path, e);
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
        }

        match first_err {
            Some(e) => Err(e),
            None => {
                log::info!("Restored stock FPSGO defaults");
                Ok(())
            }
        }
    }
}
