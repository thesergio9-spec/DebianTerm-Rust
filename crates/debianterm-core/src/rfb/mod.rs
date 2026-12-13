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
mod types;

pub use framebuffer::{FrameRect, Framebuffer, decode_bgrx_into_argb};
pub use session::RfbSession;
pub use types::{
    ENCODING_COPYRECT, ENCODING_DESKTOP_SIZE, ENCODING_EXTENDED_DESKTOP_SIZE, ENCODING_RAW,
    ENCODING_ZLIB, RfbEvent, RfbSessionInfo,
};
