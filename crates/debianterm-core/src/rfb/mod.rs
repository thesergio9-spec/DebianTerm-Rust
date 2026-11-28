//! RFB 3.3 / 3.7 / 3.8 VNC client protocol, framebuffer, and persistent Zlib decoding.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::rfb::protocol::vnc_auth_encrypt;
//!
//! let resp = vnc_auth_encrypt("secret", &[0u8; 16]);
//! assert_eq!(resp.len(), 16);
//! ```

pub mod framebuffer;
mod handshake;
pub mod protocol;
pub mod session;

pub use framebuffer::{FrameRect, Framebuffer, decode_bgrx_into_argb};
pub use session::RfbSession;

/// RFB Raw rectangle encoding (`0`).
pub const ENCODING_RAW: i32 = 0;
/// RFB CopyRect rectangle encoding (`1`).
pub const ENCODING_COPYRECT: i32 = 1;
/// RFB persistent-stream Zlib rectangle encoding (`6`).
pub const ENCODING_ZLIB: i32 = 6;
/// RFB DesktopSize pseudo-encoding (`-223`).
pub const ENCODING_DESKTOP_SIZE: i32 = -223;
/// RFB ExtendedDesktopSize pseudo-encoding (`-308`).
pub const ENCODING_EXTENDED_DESKTOP_SIZE: i32 = -308;

/// High-level events emitted by [`RfbSession`] while reading server messages.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RfbEvent {
    /// Server resized the framebuffer via `DesktopSize` or `ExtendedDesktopSize`.
    FramebufferResize {
        /// New framebuffer width in pixels.
        width: usize,
        /// New framebuffer height in pixels.
        height: usize,
    },
    /// A framebuffer sub-rectangle was decoded or copied into [`Framebuffer`].
    FrameUpdated {
        /// Destination X coordinate in framebuffer pixels.
        x: usize,
        /// Destination Y coordinate in framebuffer pixels.
        y: usize,
        /// Rectangle width in pixels.
        width: usize,
        /// Rectangle height in pixels.
        height: usize,
    },
    /// Server clipboard text notification (`ServerCutText`).
    ServerCutText(String),
    /// Server bell notification (`Bell`).
    Bell,
}

/// Connection metadata established during the RFB handshake.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RfbSessionInfo {
    /// Initial framebuffer width in pixels.
    pub width: usize,
    /// Initial framebuffer height in pixels.
    pub height: usize,
    /// UTF-8 desktop name reported in `ServerInit`.
    pub desktop_name: String,
    /// Negotiated RFB protocol minor version (`3`, `7`, or `8`).
    pub protocol_minor: u8,
}
