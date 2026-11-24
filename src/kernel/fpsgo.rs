use crate::error::Result;
use std::fs;
use std::path::Path;

pub const FPSGO_ENABLE: &str = "/sys/kernel/fpsgo/common/fpsgo_enable";
pub const FPSGO_FORCE_ONOFF: &str = "/sys/kernel/fpsgo/common/force_onoff";
pub const FPSGO_GPU_BLOCK_BOOST: &str = "/sys/kernel/fpsgo/common/gpu_block_boost";
pub const FSTB_SET_RENDER_NO_CTRL: &str = "/sys/kernel/fpsgo/fstb/set_render_no_ctrl";
pub const FSTB_MARGIN_MODE: &str = "/sys/kernel/fpsgo/fstb/margin_mode";
pub const FSTB_MARGIN_MODE_GPU: &str = "/sys/kernel/fpsgo/fstb/margin_mode_gpu";
pub const FBT_DOWN_THROTTLE: &str = "/sys/kernel/fpsgo/fbt/enable_switch_down_throttle";
pub const FBT_THRM_ACTIVATE_FPS: &str = "/sys/kernel/fpsgo/fbt/thrm_activate_fps";
pub const FBT_THRM_LIMIT_CPU: &str = "/sys/kernel/fpsgo/fbt/thrm_limit_cpu";
pub const FBT_ULTRA_RESCUE: &str = "/sys/kernel/fpsgo/fbt/ultra_rescue";
pub const GBE_ENABLE1: &str = "/sys/kernel/gbe/gbe_enable1";
pub const GBE_ENABLE2: &str = "/sys/kernel/gbe/gbe_enable2";

// Verified enum FPSGO_FORCE from mediatek kernel header fpsgo_base.h
pub const FPSGO_FORCE_OFF: u32 = 0;
pub const FPSGO_FORCE_ON: u32 = 1;
pub const FPSGO_FREE: u32 = 2;

pub struct FpsgoController;

impl FpsgoController {
    fn write_if_exists(path: &str, val: &str) -> Result<()> {
        if Path::new(path).exists() {
            fs::write(path, val.as_bytes())?;
        }
        Ok(())
    }

    /// Disables kernel FPSGO and FSTB frame governors to prevent artificial frame drops and jitter.
    pub fn disable_throttling() -> Result<()> {
        Self::write_if_exists(FPSGO_FORCE_ONOFF, &format!("{}\n", FPSGO_FORCE_OFF))?;
        Self::write_if_exists(FPSGO_ENABLE, "0\n")?;
        Self::write_if_exists(FPSGO_GPU_BLOCK_BOOST, "0\n")?;
        Self::write_if_exists(FSTB_SET_RENDER_NO_CTRL, "1\n")?;
        Self::write_if_exists(FSTB_MARGIN_MODE, "0\n")?;
        Self::write_if_exists(FSTB_MARGIN_MODE_GPU, "0\n")?;
        Self::write_if_exists(FBT_DOWN_THROTTLE, "0\n")?;
        Self::write_if_exists(FBT_THRM_ACTIVATE_FPS, "0\n")?;
        Self::write_if_exists(FBT_THRM_LIMIT_CPU, "0\n")?;
        Self::write_if_exists(FBT_ULTRA_RESCUE, "0\n")?;
        Self::write_if_exists(GBE_ENABLE1, "0\n")?;
        Self::write_if_exists(GBE_ENABLE2, "0\n")?;
        Ok(())
    }

    /// Restores stock kernel frame pacing and FPSGO engine.
    pub fn restore_defaults() -> Result<()> {
        Self::write_if_exists(FPSGO_FORCE_ONOFF, &format!("{}\n", FPSGO_FREE))?;
        Self::write_if_exists(FPSGO_ENABLE, "1\n")?;
        Self::write_if_exists(FPSGO_GPU_BLOCK_BOOST, "-1\n")?;
        Self::write_if_exists(FSTB_SET_RENDER_NO_CTRL, "0\n")?;
        Self::write_if_exists(FSTB_MARGIN_MODE, "0\n")?;
        Self::write_if_exists(FSTB_MARGIN_MODE_GPU, "0\n")?;
        Self::write_if_exists(FBT_DOWN_THROTTLE, "1\n")?;
        Self::write_if_exists(FBT_THRM_ACTIVATE_FPS, "1\n")?;
        Self::write_if_exists(FBT_THRM_LIMIT_CPU, "-1\n")?;
        Self::write_if_exists(FBT_ULTRA_RESCUE, "0\n")?;
        Self::write_if_exists(GBE_ENABLE1, "0\n")?;
        Self::write_if_exists(GBE_ENABLE2, "0\n")?;
        Ok(())
    }

    /// Reads whether FPSGO frame bypass is currently active.
    pub fn is_throttling_disabled() -> bool {
        if let Ok(content) = fs::read_to_string(FPSGO_FORCE_ONOFF) {
            content.trim() == "force off" || content.trim() == "0"
        } else {
            false
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_fpsgo_enum_values() {
        assert_eq!(FPSGO_FORCE_OFF, 0);
        assert_eq!(FPSGO_FORCE_ON, 1);
        assert_eq!(FPSGO_FREE, 2);
    }
}
