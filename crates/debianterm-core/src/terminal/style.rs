//! Packed 64-bit terminal cell style encoding (`TextStyle`).
//!
//! Matches Termux's legacy 64-bit style word bit-for-bit so serialized styles
//! and Android Canvas rendering remain 100% compatible:
//! - Bits `0..=8`: text effect attributes (`BOLD`, `ITALIC`, `UNDERLINE`, ...)
//! - Bit `9`: `TRUECOLOR_FOREGROUND`
//! - Bit `10`: `TRUECOLOR_BACKGROUND`
//! - Bits `16..=39`: 24-bit background RGB or palette index (`0..=258`)
//! - Bits `40..=63`: 24-bit foreground RGB or palette index (`0..=258`)

/// Bold text attribute.
pub const CHARACTER_ATTRIBUTE_BOLD: u32 = 1;
/// Italic text attribute.
pub const CHARACTER_ATTRIBUTE_ITALIC: u32 = 1 << 1;
/// Underlined text attribute.
pub const CHARACTER_ATTRIBUTE_UNDERLINE: u32 = 1 << 2;
/// Blinking text attribute.
pub const CHARACTER_ATTRIBUTE_BLINK: u32 = 1 << 3;
/// Inverse foreground/background attribute.
pub const CHARACTER_ATTRIBUTE_INVERSE: u32 = 1 << 4;
/// Invisible (hidden) text attribute.
pub const CHARACTER_ATTRIBUTE_INVISIBLE: u32 = 1 << 5;
/// Strikethrough text attribute.
pub const CHARACTER_ATTRIBUTE_STRIKETHROUGH: u32 = 1 << 6;
/// Protected cell attribute (DECSCA).
pub const CHARACTER_ATTRIBUTE_PROTECTED: u32 = 1 << 7;
/// Dim/faint text attribute.
pub const CHARACTER_ATTRIBUTE_DIM: u32 = 1 << 8;

/// Bit flag indicating bits `40..=63` hold a 24-bit RGB foreground color.
pub const CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND: u32 = 1 << 9;
/// Bit flag indicating bits `16..=39` hold a 24-bit RGB background color.
pub const CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND: u32 = 1 << 10;

/// Palette index representing the scheme default foreground color.
pub const COLOR_INDEX_FOREGROUND: u32 = 256;
/// Palette index representing the scheme default background color.
pub const COLOR_INDEX_BACKGROUND: u32 = 257;
/// Palette index representing the terminal cursor color.
pub const COLOR_INDEX_CURSOR: u32 = 258;
/// Total number of entries in a terminal palette (`0..=258`).
pub const NUM_INDEXED_COLORS: usize = 259;

/// Default style: default foreground, default background, zero effects.
pub const NORMAL: u64 = encode(COLOR_INDEX_FOREGROUND, COLOR_INDEX_BACKGROUND, 0);

/// Encodes foreground, background, and attribute flags into a 64-bit style word.
///
/// ```
/// use debianterm_core::terminal::style::{
///     encode, decode_fore_color, decode_back_color, decode_effect,
///     CHARACTER_ATTRIBUTE_BOLD, CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND,
/// };
///
/// let style = encode(0xFF11_2233, 4, CHARACTER_ATTRIBUTE_BOLD);
/// assert_eq!(decode_fore_color(style) as u32, 0xFF11_2233);
/// assert_eq!(decode_back_color(style), 4);
/// assert_eq!(
///     decode_effect(style),
///     CHARACTER_ATTRIBUTE_BOLD | CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND
/// );
/// ```
#[inline]
pub const fn encode(foreground: u32, background: u32, effect: u32) -> u64 {
    let mut result: u64 = (effect & 0x1FF) as u64;
    if (foreground & 0xFF00_0000) == 0xFF00_0000 {
        result |= (CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND as u64)
            | (((foreground as u64) & 0x00FF_FFFF) << 40);
    } else {
        result |= ((foreground as u64) & 0x1FF) << 40;
    }
    if (background & 0xFF00_0000) == 0xFF00_0000 {
        result |= (CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND as u64)
            | (((background as u64) & 0x00FF_FFFF) << 16);
    } else {
        result |= ((background as u64) & 0x1FF) << 16;
    }
    result
}

/// Decodes foreground color (either `0xFFRRGGBB` truecolor or palette index `0..=258`).
#[inline]
pub const fn decode_fore_color(style: u64) -> i32 {
    if (style & (CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND as u64)) == 0 {
        ((style >> 40) & 0x1FF) as i32
    } else {
        (0xFF00_0000u32 | (((style >> 40) & 0x00FF_FFFF) as u32)) as i32
    }
}

/// Decodes background color (either `0xFFRRGGBB` truecolor or palette index `0..=258`).
#[inline]
pub const fn decode_back_color(style: u64) -> i32 {
    if (style & (CHARACTER_ATTRIBUTE_TRUECOLOR_BACKGROUND as u64)) == 0 {
        ((style >> 16) & 0x1FF) as i32
    } else {
        (0xFF00_0000u32 | (((style >> 16) & 0x00FF_FFFF) as u32)) as i32
    }
}

/// Decodes low 11 effect bits (`CHARACTER_ATTRIBUTE_*`, preserving truecolor flags if present).
/// Matches legacy `TextStyle.decodeEffect(style) -> (int) (style & 0b11111111111)` when bit 9/10 included,
/// or `style & 0x1FF`? Note legacy Java does `(int) (style & 0b11111111111)`.
#[inline]
pub const fn decode_effect(style: u64) -> u32 {
    (style & 0b111_1111_1111) as u32
}

/// Encodes into `i64` bit pattern directly compatible with Java `long`.
#[inline]
pub const fn encode_i64(foreground: u32, background: u32, effect: u32) -> i64 {
    encode(foreground, background, effect) as i64
}
