//! Streaming DEC VT340 / XTerm Sixel graphics decoder producing `ARGB_8888` bitmaps.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::sixel::{SixelConfig, SixelDecoder, generate_demo_sixel_sequence};
//!
//! let demo = generate_demo_sixel_sequence();
//! let start = demo.find('q').unwrap() + 1;
//! let end = demo.rfind("\x1b\\").unwrap();
//! let mut dec = SixelDecoder::new(SixelConfig::transparent(0xFF00_0000));
//! dec.feed_bytes(&demo.as_bytes()[start..end]);
//! let img = dec.finish().expect("demo image");
//! assert_eq!((img.width_px, img.height_px), (240, 72));
//! ```

pub mod decoder;
pub mod palette;

pub use decoder::SixelDecoder;
pub use palette::MAX_COLOR_REGISTERS;

/// Maximum decoded Sixel bitmap width in pixels (safety cap matching DebianTerm).
pub const MAX_WIDTH: usize = 2048;
/// Maximum decoded Sixel bitmap height in pixels (safety cap matching DebianTerm).
pub const MAX_HEIGHT: usize = 2048;

/// Decoder background handling options.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SixelConfig {
    /// When `true`, unpainted pixels stay `0x0000_0000`; when `false`, they use `default_bg_argb`.
    pub transparent_bg: bool,
    /// Fallback opaque fill color (`0xFFRRGGBB`) when `transparent_bg` is `false`.
    pub default_bg_argb: u32,
}

impl SixelConfig {
    /// Creates a transparent-background Sixel configuration.
    #[must_use]
    pub const fn transparent(default_bg_argb: u32) -> Self {
        Self {
            transparent_bg: true,
            default_bg_argb: default_bg_argb | 0xFF00_0000,
        }
    }

    /// Creates an opaque-background Sixel configuration filled with `default_bg_argb`.
    #[must_use]
    pub const fn opaque(default_bg_argb: u32) -> Self {
        Self {
            transparent_bg: false,
            default_bg_argb: default_bg_argb | 0xFF00_0000,
        }
    }
}

/// Decoded inline Sixel graphic in `ARGB_8888` pixel layout.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SixelImage {
    /// Image width in pixels.
    pub width_px: usize,
    /// Image height in pixels.
    pub height_px: usize,
    /// `ARGB_8888` pixel buffer of length `width_px * height_px`.
    pub pixels: Vec<u32>,
    /// Monotonic document row coordinate where the top-left corner anchors.
    pub anchor_absolute_row: i64,
    /// 0-based terminal column where the image starts.
    pub anchor_col: usize,
    /// Logical terminal rows spanned vertically.
    pub row_span: usize,
    /// Logical terminal columns spanned horizontally.
    pub col_span: usize,
}

impl SixelImage {
    /// Constructs a new [`SixelImage`] enforcing `>= 1` row/column span invariants.
    #[must_use]
    pub fn new(
        width_px: usize,
        height_px: usize,
        pixels: Vec<u32>,
        anchor_absolute_row: i64,
        anchor_col: usize,
        row_span: usize,
        col_span: usize,
    ) -> Self {
        Self {
            width_px,
            height_px,
            pixels,
            anchor_absolute_row,
            anchor_col,
            row_span: row_span.max(1),
            col_span: col_span.max(1),
        }
    }
}

/// Generates the compact 240x72 DebianTerm Sixel graphic for quick in-terminal testing.
#[must_use]
pub fn generate_demo_sixel_sequence() -> String {
    let mut sb = String::with_capacity(640);
    sb.push_str("\x1bP0;1q\"1;1;240;72");
    sb.push_str("#1;2;84;4;33");
    sb.push_str("#2;2;96;32;30");
    sb.push_str("#3;2;25;73;31");
    sb.push_str("#4;2;35;65;100");
    sb.push_str("#5;2;95;78;25");
    sb.push_str("#6;2;22;78;82");
    sb.push_str("#7;2;13;17;23");
    sb.push_str("#1!240~-#1!240~-");
    for _ in 0..8 {
        sb.push_str("#7!12~");
        sb.push_str("#1!36~#2!36~#3!36~#4!36~#5!36~#6!36~");
        sb.push_str("#7!12~-");
    }
    sb.push_str("#1!240~-#1!240~");
    sb.push_str("\x1b\\");
    sb
}
