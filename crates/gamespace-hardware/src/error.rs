use std::fmt;
use std::io;

#[derive(Debug)]
pub enum GameSpaceError {
    KernelIo(String, io::Error),
    NodeNotFound(String),
    PermissionDenied(String),
    IoctlFailed(String, i32),
    Parse(String),
    Serialization(serde_json::Error),
    ExecutionFailed(String),
    InvalidConfiguration(String),
}

impl fmt::Display for GameSpaceError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            GameSpaceError::KernelIo(path, err) => {
                write!(f, "Kernel I/O error at {}: {}", path, err)
            }
            GameSpaceError::NodeNotFound(path) => write!(f, "Kernel node not found: {}", path),
            GameSpaceError::PermissionDenied(path) => {
                write!(f, "Permission denied accessing: {}", path)
            }
            GameSpaceError::IoctlFailed(path, code) => {
                write!(f, "ioctl failed on {} (errno {})", path, code)
            }
            GameSpaceError::Parse(msg) => write!(f, "Parse error: {}", msg),
            GameSpaceError::Serialization(err) => write!(f, "JSON error: {}", err),
            GameSpaceError::ExecutionFailed(msg) => write!(f, "Execution failed: {}", msg),
            GameSpaceError::InvalidConfiguration(msg) => {
                write!(f, "Invalid configuration: {}", msg)
            }
        }
    }
}

impl std::error::Error for GameSpaceError {}

impl From<serde_json::Error> for GameSpaceError {
    fn from(err: serde_json::Error) -> Self {
        GameSpaceError::Serialization(err)
    }
}

pub type Result<T> = std::result::Result<T, GameSpaceError>;
