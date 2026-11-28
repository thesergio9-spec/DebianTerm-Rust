//! Unified error definitions for `debianterm-core`.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::CoreError;
//!
//! let err = CoreError::InvalidDimensions { width: 0, height: 10 };
//! assert!(err.to_string().contains("invalid dimensions"));
//! ```

use std::fmt;
use std::io;

/// Unified error type returned by Sixel, Tar/XZ, and RFB operations.
#[derive(Debug)]
pub enum CoreError {
    /// Underlying I/O error from filesystem, stream, or TCP socket.
    Io(io::Error),
    /// Malformed or truncated tar header or metadata block.
    InvalidTarHeader(String),
    /// Tar entry attempted path traversal or symlink escape outside target root.
    PathTraversal(String),
    /// Caller-requested cancellation via atomic flag.
    Cancelled,
    /// Malformed RFB/VNC protocol frame, version, or unexpected server message.
    InvalidRfbProtocol(String),
    /// VNC authentication failed or no supported security scheme was offered.
    RfbAuthFailed(String),
    /// Server sent an unsupported RFB rectangle encoding.
    UnsupportedRfbEncoding(i32),
    /// Zlib decompression stream failed or ended prematurely.
    ZlibError(String),
    /// Checked arithmetic overflow on wire sizes or dimensions.
    IntegerOverflow,
    /// Framebuffer or raster dimensions outside valid bounds.
    InvalidDimensions {
        /// Requested width in pixels.
        width: u32,
        /// Requested height in pixels.
        height: u32,
    },
}

impl fmt::Display for CoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Io(err) => write!(f, "I/O error: {err}"),
            Self::InvalidTarHeader(msg) => write!(f, "invalid tar header: {msg}"),
            Self::PathTraversal(path) => write!(f, "path traversal blocked: {path}"),
            Self::Cancelled => write!(f, "operation cancelled by caller"),
            Self::InvalidRfbProtocol(msg) => write!(f, "invalid RFB protocol: {msg}"),
            Self::RfbAuthFailed(msg) => write!(f, "RFB authentication failed: {msg}"),
            Self::UnsupportedRfbEncoding(enc) => {
                write!(f, "unsupported RFB encoding: {enc}")
            }
            Self::ZlibError(msg) => write!(f, "RFB zlib error: {msg}"),
            Self::IntegerOverflow => write!(f, "checked integer overflow"),
            Self::InvalidDimensions { width, height } => {
                write!(f, "invalid dimensions: {width}x{height}")
            }
        }
    }
}

impl std::error::Error for CoreError {
    fn source(&self) -> Option<&(dyn std::error::Error + 'static)> {
        match self {
            Self::Io(err) => Some(err),
            _ => None,
        }
    }
}

impl From<io::Error> for CoreError {
    fn from(err: io::Error) -> Self {
        Self::Io(err)
    }
}
