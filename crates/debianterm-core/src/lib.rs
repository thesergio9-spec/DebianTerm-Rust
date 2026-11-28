//! # DebianTerm Core (`debianterm-core`)
//!
//! 100% Safe Rust (`#![forbid(unsafe_code)]`) implementations of DebianTerm's
//! performance-critical engines:
//!
//! - [`sixel`]: Streaming DEC VT340 / XTerm Sixel graphics decoder (`ARGB_8888`).
//! - [`tar`]: Streaming USTAR / GNU-LongName / POSIX PAX / XZ archive extractor with
//!   path-traversal and symlink-escape defenses.
//! - [`rfb`]: Synchronous RFB 3.3 / 3.7 / 3.8 VNC protocol client supporting VNCAuth (DES),
//!   persistent Zlib streams, CopyRect, and dynamic DesktopSize resizing.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::sixel::{SixelConfig, SixelDecoder};
//!
//! let mut decoder = SixelDecoder::new(SixelConfig::transparent(0xFF00_0000));
//! decoder.feed_bytes(b"\"1;1;2;6#1;2;100;0;0#1!2~");
//! let image = decoder.finish().expect("valid sixel bitmap");
//! assert_eq!((image.width_px, image.height_px), (2, 6));
//! assert!(image.pixels.iter().all(|&p| p == 0xFFFF_0000));
//! ```

#![forbid(unsafe_code)]
#![warn(missing_docs)]

pub mod error;
pub mod rfb;
pub mod sixel;
pub mod tar;
pub mod terminal;

pub use error::CoreError;
