//! Shared RFB wire constants and high-level event/metadata types.
//!
//! Keeping these definitions in a leaf module avoids file-level import cycles
//! between `session`, `handshake`, `protocol`, and `mod`.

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

/// High-level events emitted by [`crate::rfb::RfbSession`] while reading server messages.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RfbEvent {
    /// Server resized the framebuffer via `DesktopSize` or `ExtendedDesktopSize`.
    FramebufferResize {
        /// New framebuffer width in pixels.
        width: usize,
        /// New framebuffer height in pixels.
        height: usize,
    },
    /// A framebuffer sub-rectangle was decoded or copied into [`crate::rfb::Framebuffer`].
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
