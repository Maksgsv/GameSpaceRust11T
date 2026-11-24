use std::fmt;

#[derive(Debug)]
pub enum GameSpaceError {
    Io(std::io::Error),
    Json(serde_json::Error),
    HardwareNodeNotFound(String),
    PermissionDenied(String),
    ThermalTrip { temp_c: f32, threshold_c: f32 },
    BatteryFloorReached { capacity: u32, floor: u32 },
    InvalidConfiguration(String),
    ExecutionFailed(String),
    KernelIo(String, std::io::Error),
    NodeNotFound(String),
    Parse(String),
}

impl fmt::Display for GameSpaceError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(e) => write!(f, "I/O error: {}", e),
            Self::Json(e) => write!(f, "JSON error: {}", e),
            Self::HardwareNodeNotFound(path) => write!(f, "Hardware node not found: {}", path),
            Self::PermissionDenied(msg) => write!(f, "Permission denied: {}", msg),
            Self::ThermalTrip { temp_c, threshold_c } => {
                write!(f, "Thermal safety trip! Temp: {:.1}°C exceeded threshold: {:.1}°C", temp_c, threshold_c)
            }
            Self::BatteryFloorReached { capacity, floor } => {
                write!(f, "Battery safety floor reached! Capacity: {}% <= floor: {}%", capacity, floor)
            }
            Self::InvalidConfiguration(msg) => write!(f, "Invalid configuration: {}", msg),
            Self::ExecutionFailed(msg) => write!(f, "Command execution failed: {}", msg),
            Self::KernelIo(path, e) => write!(f, "Kernel node I/O error at {}: {}", path, e),
            Self::NodeNotFound(path) => write!(f, "Node not found: {}", path),
            Self::Parse(msg) => write!(f, "Parse error: {}", msg),
        }
    }
}

impl std::error::Error for GameSpaceError {}

impl From<std::io::Error> for GameSpaceError {
    fn from(err: std::io::Error) -> Self {
        Self::Io(err)
    }
}

impl From<serde_json::Error> for GameSpaceError {
    fn from(err: serde_json::Error) -> Self {
        Self::Json(err)
    }
}

pub type Result<T> = std::result::Result<T, GameSpaceError>;
