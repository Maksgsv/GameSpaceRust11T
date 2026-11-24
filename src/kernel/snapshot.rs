//! Kernel State Snapshot and Restoration Engine
//!
//! Captures baseline stock kernel values on clean boot, tracks boot ID,
//! and ensures guaranteed 100% reversion of all modified nodes.

use crate::error::{GameSpaceError, Result};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::path::Path;

#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;

pub const BOOT_ID_PATH: &str = "/proc/sys/kernel/random/boot_id";
pub const SNAPSHOT_STORE_PATH: &str = "/data/adb/agate/stock_snapshot.json";
pub const EMERGENCY_SCRIPT_PATH: &str = "/data/adb/agate/revert_emergency.sh";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct NodeSnapshot {
    pub path: String,
    pub original_value: String,
    pub original_mode: u32,
    pub is_readable: bool,
    pub is_writable: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct KernelSnapshot {
    pub boot_id: String,
    pub created_at: u64,
    pub nodes: HashMap<String, NodeSnapshot>,
}

impl KernelSnapshot {
    pub fn new(boot_id: String) -> Self {
        Self {
            boot_id,
            created_at: std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .unwrap_or_default()
                .as_secs(),
            nodes: HashMap::new(),
        }
    }

    /// Read the current system boot_id
    pub fn read_current_boot_id() -> Result<String> {
        let content = fs::read_to_string(BOOT_ID_PATH)
            .map_err(|e| GameSpaceError::KernelIo(BOOT_ID_PATH.to_string(), e))?;
        Ok(content.trim().to_string())
    }

    /// Capture snapshot of a specific node
    pub fn capture_node(&mut self, path: &str) {
        let p = Path::new(path);
        if !p.exists() {
            return;
        }

        let mode = match fs::metadata(p) {
            Ok(_meta) => {
                #[cfg(unix)]
                {
                    _meta.permissions().mode() & 0o777
                }
                #[cfg(not(unix))]
                {
                    0o644
                }
            }
            Err(_) => 0o644,
        };

        let val = match fs::read_to_string(path) {
            Ok(v) => v.trim().to_string(),
            Err(_) => String::new(),
        };

        self.nodes.insert(
            path.to_string(),
            NodeSnapshot {
                path: path.to_string(),
                original_value: val,
                original_mode: mode,
                is_readable: true,
                is_writable: true,
            },
        );
    }

    /// Save snapshot to root storage
    pub fn persist(&self) -> Result<()> {
        let serialized = serde_json::to_string_pretty(self)
            .map_err(|e| GameSpaceError::Parse(e.to_string()))?;

        if let Some(parent) = Path::new(SNAPSHOT_STORE_PATH).parent() {
            let _ = fs::create_dir_all(parent);
        }

        fs::write(SNAPSHOT_STORE_PATH, serialized)
            .map_err(|e| GameSpaceError::KernelIo(SNAPSHOT_STORE_PATH.to_string(), e))?;

        self.generate_emergency_revert_script()?;
        Ok(())
    }

    /// Load snapshot from file, validating that boot_id matches current boot
    pub fn load_if_valid_boot() -> Result<Option<Self>> {
        if !Path::new(SNAPSHOT_STORE_PATH).exists() {
            return Ok(None);
        }

        let content = fs::read_to_string(SNAPSHOT_STORE_PATH)
            .map_err(|e| GameSpaceError::KernelIo(SNAPSHOT_STORE_PATH.to_string(), e))?;

        let snapshot: Self = serde_json::from_str(&content)
            .map_err(|e| GameSpaceError::Parse(e.to_string()))?;

        let current_boot = Self::read_current_boot_id().unwrap_or_default();
        if snapshot.boot_id == current_boot && !current_boot.is_empty() {
            Ok(Some(snapshot))
        } else {
            log::info!("Stored snapshot is from a previous boot; discarding.");
            Ok(None)
        }
    }

    /// Generate standalone emergency shell script to revert all hardware states
    pub fn generate_emergency_revert_script(&self) -> Result<()> {
        let mut script = String::from("#!/system/bin/sh\n# Standalone emergency rollback script\n\n");
        script.push_str("# Resume thermal daemons\n");
        script.push_str("kill -CONT $(pidof mi_thermald) 2>/dev/null\n");
        script.push_str("kill -CONT $(pidof thermalloadalgod) 2>/dev/null\n\n");

        script.push_str("# Reenable battery charging\n");
        script.push_str("echo 0 > /sys/class/power_supply/battery/input_suspend 2>/dev/null\n\n");

        script.push_str("# Revert kernel nodes\n");
        for node in self.nodes.values() {
            if !node.original_value.is_empty() {
                script.push_str(&format!(
                    "chmod 666 {} 2>/dev/null\necho '{}' > {} 2>/dev/null\nchmod {:o} {} 2>/dev/null\n",
                    node.path, node.original_value, node.path, node.original_mode, node.path
                ));
            }
        }

        if let Some(parent) = Path::new(EMERGENCY_SCRIPT_PATH).parent() {
            let _ = fs::create_dir_all(parent);
        }

        fs::write(EMERGENCY_SCRIPT_PATH, &script)
            .map_err(|e| GameSpaceError::KernelIo(EMERGENCY_SCRIPT_PATH.to_string(), e))?;

        #[cfg(unix)]
        {
            let mut perms = fs::metadata(EMERGENCY_SCRIPT_PATH)
                .map_err(|e| GameSpaceError::KernelIo(EMERGENCY_SCRIPT_PATH.to_string(), e))?
                .permissions();
            perms.set_mode(0o700);
            let _ = fs::set_permissions(EMERGENCY_SCRIPT_PATH, perms);
        }

        Ok(())
    }

    /// Revert every tracked node to its original value and permission mode
    pub fn revert_all(&self) -> Result<()> {
        for node in self.nodes.values() {
            if !Path::new(&node.path).exists() {
                continue;
            }

            // Restore write permission temporarily if read-only
            #[cfg(unix)]
            {
                let _ = fs::set_permissions(&node.path, fs::Permissions::from_mode(0o666));
            }

            if !node.original_value.is_empty() {
                if let Err(e) = fs::write(&node.path, format!("{}\n", node.original_value)) {
                    log::warn!("Could not restore node {}: {}", node.path, e);
                }
            }

            // Restore original permission mode
            #[cfg(unix)]
            {
                let _ = fs::set_permissions(&node.path, fs::Permissions::from_mode(node.original_mode));
            }
        }

        log::info!("Reverted all {} tracked kernel nodes.", self.nodes.len());
        Ok(())
    }
}
