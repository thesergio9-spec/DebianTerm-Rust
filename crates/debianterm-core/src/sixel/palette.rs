//! Color palette definitions and RGB/HLS conversion matching VT340 and XTerm Sixel.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::sixel::palette::{default_palette, rgb_percent_to_argb, vt340_hls_to_argb};
//!
//! let pal = default_palette();
//! assert_eq!(pal[0], 0xFF00_0000);
//! assert_eq!(rgb_percent_to_argb(100, 0, 0), 0xFFFF_0000);
//! assert_eq!(vt340_hls_to_argb(240, 50, 100), 0xFF00_FF00);
//! ```

/// Number of color registers supported by [`crate::sixel::SixelDecoder`].
pub const MAX_COLOR_REGISTERS: usize = 256;

/// Standard 16-color DEC VT340 initial palette in `ARGB_8888` format.
pub const VT340_PALETTE_16: [u32; 16] = [
    0xFF00_0000, // 0 Black
    0xFF33_33CC, // 1 Blue
    0xFFCC_2222, // 2 Red
    0xFF33_CC33, // 3 Green
    0xFFCC_33CC, // 4 Magenta
    0xFF33_CCCC, // 5 Cyan
    0xFFCC_CC33, // 6 Yellow
    0xFF88_8888, // 7 Gray 50%
    0xFF44_4444, // 8 Gray 25%
    0xFF55_55FF, // 9 Bright Blue
    0xFFFF_5555, // 10 Bright Red
    0xFF55_FF55, // 11 Bright Green
    0xFFFF_55FF, // 12 Bright Magenta
    0xFF55_FFFF, // 13 Bright Cyan
    0xFFFF_FF55, // 14 Bright Yellow
    0xFFFF_FFFF, // 15 White
];

const CUBE_STEPS: [u32; 6] = [0, 95, 135, 175, 215, 255];

/// Builds the 256-entry default Sixel palette (VT340 16 + XTerm 6x6x6 cube + 24-step grayscale).
#[must_use]
pub fn default_palette() -> [u32; MAX_COLOR_REGISTERS] {
    let mut pal = [0xFF00_0000; MAX_COLOR_REGISTERS];
    pal[..16].copy_from_slice(&VT340_PALETTE_16);

    let mut idx = 16;
    for &r in &CUBE_STEPS {
        for &g in &CUBE_STEPS {
            for &b in &CUBE_STEPS {
                pal[idx] = 0xFF00_0000 | (r << 16) | (g << 8) | b;
                idx += 1;
            }
        }
    }

    for i in 0..24 {
        let gray = 8 + (i as u32) * 10;
        pal[232 + i] = 0xFF00_0000 | (gray << 16) | (gray << 8) | gray;
    }

    pal
}

/// Rounds a non-negative `f32` using Java's `Math.round(float)` (`floor(x + 0.5)`) clamped to `0..=255`.
#[inline]
fn round_clamp_u8(val: f32) -> u32 {
    if val <= 0.0_f32 {
        return 0;
    }
    ((val + 0.5_f32).floor() as i32).clamp(0, 255) as u32
}

/// Converts percentage-based RGB components (`0..=100`) to `0xFFRRGGBB`.
#[must_use]
pub fn rgb_percent_to_argb(px: i32, py: i32, pz: i32) -> u32 {
    let r = round_clamp_u8((px.clamp(0, 100) as f32) * 255.0_f32 / 100.0_f32);
    let g = round_clamp_u8((py.clamp(0, 100) as f32) * 255.0_f32 / 100.0_f32);
    let b = round_clamp_u8((pz.clamp(0, 100) as f32) * 255.0_f32 / 100.0_f32);
    0xFF00_0000 | (r << 16) | (g << 8) | b
}

/// Converts VT340 HLS (`H: 0..360` with `0=blue, 120=red, 240=green`, `L: 0..100`, `S: 0..100`) to `0xFFRRGGBB`.
#[must_use]
pub fn vt340_hls_to_argb(raw_hue: i32, raw_light: i32, raw_sat: i32) -> u32 {
    let vt_hue = raw_hue.rem_euclid(360);
    let hue_deg = ((vt_hue + 240) % 360) as f32;
    let h = hue_deg / 360.0_f32;
    let l = (raw_light.clamp(0, 100) as f32) / 100.0_f32;
    let s = (raw_sat.clamp(0, 100) as f32) / 100.0_f32;

    let (r, g, b) = if s <= 0.0_f32 {
        (l, l, l)
    } else {
        let q = if l < 0.5_f32 {
            l * (1.0_f32 + s)
        } else {
            l + s - l * s
        };
        let p = 2.0_f32 * l - q;
        (
            hue_to_rgb(p, q, h + 1.0_f32 / 3.0_f32),
            hue_to_rgb(p, q, h),
            hue_to_rgb(p, q, h - 1.0_f32 / 3.0_f32),
        )
    };

    0xFF00_0000
        | (round_clamp_u8(r * 255.0_f32) << 16)
        | (round_clamp_u8(g * 255.0_f32) << 8)
        | round_clamp_u8(b * 255.0_f32)
}

#[inline]
fn hue_to_rgb(p: f32, q: f32, mut t: f32) -> f32 {
    if t < 0.0_f32 {
        t += 1.0_f32;
    }
    if t > 1.0_f32 {
        t -= 1.0_f32;
    }
    if t < 1.0_f32 / 6.0_f32 {
        return p + (q - p) * 6.0_f32 * t;
    }
    if t < 0.5_f32 {
        return q;
    }
    if t < 2.0_f32 / 3.0_f32 {
        return p + (q - p) * (2.0_f32 / 3.0_f32 - t) * 6.0_f32;
    }
    p
}
