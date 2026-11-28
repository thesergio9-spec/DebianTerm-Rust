//! Terminal 259-color palette scheme, X11 color string parser, and luminance math.
//!
//! Replaces `TerminalColorScheme.java` and `TerminalColors.java`, eliminating Java's
//! unchecked `color<N>` property indexing (`BUG-P2-04`) and removing all `android.graphics.Color`
//! dependencies so color luminance runs deterministically on host Linux and Android.

use crate::terminal::style::{
    COLOR_INDEX_BACKGROUND, COLOR_INDEX_CURSOR, COLOR_INDEX_FOREGROUND, NUM_INDEXED_COLORS,
};

/// Default Termux 259-color palette matching `TerminalColorScheme.DEFAULT_COLORSCHEME`.
pub const DEFAULT_COLORSCHEME_COLORS: [u32; NUM_INDEXED_COLORS] = build_default_scheme();

const fn build_default_scheme() -> [u32; NUM_INDEXED_COLORS] {
    let mut c = [0xFF00_0000u32; NUM_INDEXED_COLORS];
    // 16 ANSI colors (from TerminalColorScheme.java).
    c[0] = 0xFF00_0000;
    c[1] = 0xFFCD_0000;
    c[2] = 0xFF00_CD00;
    c[3] = 0xFFCD_CD00;
    c[4] = 0xFF00_00EE;
    c[5] = 0xFFCD_00CD;
    c[6] = 0xFF00_CDCD;
    c[7] = 0xFFE5_E5E5;
    c[8] = 0xFF7F_7F7F;
    c[9] = 0xFFFF_0000;
    c[10] = 0xFF00_FF00;
    c[11] = 0xFFFF_FF00;
    c[12] = 0xFF5C_5CFF;
    c[13] = 0xFFFF_00FF;
    c[14] = 0xFF00_FFFF;
    c[15] = 0xFFFF_FFFF;

    // 216-color RGB cube (indices 16..=231).
    let mut i = 16usize;
    while i < 232 {
        let idx = i - 16;
        let b_idx = idx % 6;
        let g_idx = (idx / 6) % 6;
        let r_idx = idx / 36;
        let r = if r_idx == 0 { 0 } else { r_idx * 40 + 55 };
        let g = if g_idx == 0 { 0 } else { g_idx * 40 + 55 };
        let b = if b_idx == 0 { 0 } else { b_idx * 40 + 55 };
        c[i] = 0xFF00_0000u32 | ((r as u32) << 16) | ((g as u32) << 8) | (b as u32);
        i += 1;
    }

    // 24 grayscale shades (indices 232..=255).
    let mut g = 232usize;
    while g < 256 {
        let gray = ((g - 232) * 10 + 8) as u32;
        c[g] = 0xFF00_0000u32 | (gray << 16) | (gray << 8) | gray;
        g += 1;
    }

    c[COLOR_INDEX_FOREGROUND as usize] = 0xFFFF_FFFF;
    c[COLOR_INDEX_BACKGROUND as usize] = 0xFF00_0000;
    c[COLOR_INDEX_CURSOR as usize] = 0xFFFF_FFFF;
    c
}

/// Active mutable terminal color palette (`259` ARGB_8888 entries).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TerminalColors {
    /// Baseline scheme ARGB palette slots restored on `reset()` / `OSC 104`.
    pub default_colors: [u32; NUM_INDEXED_COLORS],
    /// Current ARGB palette slots (`0..=255` indexed, `256` fg, `257` bg, `258` cursor).
    pub current_colors: [u32; NUM_INDEXED_COLORS],
}

impl Default for TerminalColors {
    fn default() -> Self {
        Self::new()
    }
}

impl TerminalColors {
    /// Initializes a color table populated with `DEFAULT_COLORSCHEME_COLORS`.
    pub const fn new() -> Self {
        Self {
            default_colors: DEFAULT_COLORSCHEME_COLORS,
            current_colors: DEFAULT_COLORSCHEME_COLORS,
        }
    }

    /// Resets a single palette index back to its scheme default, ignoring out-of-range indices.
    pub fn reset_index(&mut self, index: usize) {
        if index < NUM_INDEXED_COLORS {
            self.current_colors[index] = self.default_colors[index];
        }
    }

    /// Resets the entire 259-entry palette to scheme default values.
    pub fn reset(&mut self) {
        self.current_colors = self.default_colors;
    }

    /// Updates baseline default palette entries and resets active colors from `colors`.
    pub fn set_default_palette(&mut self, colors: &[u32]) {
        let count = colors.len().min(NUM_INDEXED_COLORS);
        self.default_colors[..count].copy_from_slice(&colors[..count]);
        self.current_colors[..count].copy_from_slice(&colors[..count]);
    }

    /// Parses an X11 or hex color specification (`#RGB`, `#RRGGBB`, `#RRRRGGGGBBBB`, `rgb:r/g/b`).
    ///
    /// Returns `Some(0xFF_RRGGBB)` on valid input or `None` on malformed strings.
    ///
    /// ```
    /// use debianterm_core::terminal::colors::TerminalColors;
    ///
    /// assert_eq!(TerminalColors::parse("#ff8040"), Some(0xFFFF_8040));
    /// assert_eq!(TerminalColors::parse("#f84"), Some(0xFFF0_8040));
    /// assert_eq!(TerminalColors::parse("rgb:ff/00/7f"), Some(0xFFFF_007F));
    /// assert_eq!(TerminalColors::parse("invalid"), None);
    /// ```
    pub fn parse(c: &str) -> Option<u32> {
        let (skip_chars, hex_only) = if let Some(rest) = c.strip_prefix('#') {
            (rest, true)
        } else {
            let rest = c.strip_prefix("rgb:")?;
            if rest.contains('#') {
                return None;
            }
            (rest, false)
        };

        let mult: f64;
        let (r, g, b): (u32, u32, u32);
        if hex_only {
            let digits_each = match skip_chars.len() {
                3 => 1,
                6 => 2,
                9 => 3,
                12 => 4,
                _ => return None,
            };
            r = u32::from_str_radix(&skip_chars[0..digits_each], 16).ok()?;
            g = u32::from_str_radix(&skip_chars[digits_each..digits_each * 2], 16).ok()?;
            b = u32::from_str_radix(&skip_chars[digits_each * 2..digits_each * 3], 16).ok()?;
            mult = match digits_each {
                1 => 16.0,
                2 => 1.0,
                3 => 1.0 / 16.0,
                4 => 1.0 / 256.0,
                _ => unreachable!(),
            };
        } else {
            let parts: Vec<&str> = skip_chars.split('/').collect();
            if parts.len() != 3 {
                return None;
            }
            if parts[0].len() != parts[1].len() || parts[1].len() != parts[2].len() {
                return None;
            }
            r = u32::from_str_radix(parts[0], 16).ok()?;
            g = u32::from_str_radix(parts[1], 16).ok()?;
            b = u32::from_str_radix(parts[2], 16).ok()?;
            mult = match parts[0].len() {
                1 => 16.0,
                2 => 1.0,
                3 => 1.0 / 16.0,
                4 => 1.0 / 256.0,
                _ => return None,
            };
        }

        let red = ((r as f64) * mult) as u32 & 0xFF;
        let green = ((g as f64) * mult) as u32 & 0xFF;
        let blue = ((b as f64) * mult) as u32 & 0xFF;
        Some(0xFF00_0000 | (red << 16) | (green << 8) | blue)
    }

    /// Parses an OSC color sequence and writes to `index` if valid.
    pub fn try_parse_color(&mut self, index: usize, seq: &str) {
        if index < NUM_INDEXED_COLORS {
            if let Some(parsed) = Self::parse(seq) {
                self.current_colors[index] = parsed;
            }
        }
    }

    /// Updates colors from `(key, value)` pairs matching Termux `colors.properties`,
    /// safely validating `color0..=color255` bounds (`BUG-P2-04`).
    pub fn update_with_pairs<'a, I>(&mut self, pairs: I)
    where
        I: IntoIterator<Item = (&'a str, &'a str)>,
    {
        self.reset();
        let mut cursor_set = false;
        for (key, value) in pairs {
            if let Some(parsed) = Self::parse(value) {
                match key {
                    "foreground" => self.current_colors[COLOR_INDEX_FOREGROUND as usize] = parsed,
                    "background" => self.current_colors[COLOR_INDEX_BACKGROUND as usize] = parsed,
                    "cursor" => {
                        self.current_colors[COLOR_INDEX_CURSOR as usize] = parsed;
                        cursor_set = true;
                    }
                    _ if key.starts_with("color") => {
                        if let Ok(idx) = key["color".len()..].parse::<usize>() {
                            if idx <= 255 {
                                self.current_colors[idx] = parsed;
                            }
                        }
                    }
                    _ => {}
                }
            }
        }
        if !cursor_set {
            self.set_cursor_color_for_background();
        }
    }

    /// Adjusts default cursor contrast against the current background luminance.
    pub fn set_cursor_color_for_background(&mut self) {
        let bg = self.current_colors[COLOR_INDEX_BACKGROUND as usize];
        self.current_colors[COLOR_INDEX_CURSOR as usize] = if perceived_brightness(bg) < 130 {
            0xFFFF_FFFF
        } else {
            0xFF00_0000
        };
    }
}

/// Computes perceived brightness (`0..=255`) using `sqrt(0.241*R^2 + 0.691*G^2 + 0.068*B^2)`.
///
/// ```
/// use debianterm_core::terminal::colors::perceived_brightness;
///
/// assert_eq!(perceived_brightness(0xFF00_0000), 0);
/// assert_eq!(perceived_brightness(0xFFFF_FFFF), 255);
/// ```
#[inline]
pub fn perceived_brightness(argb: u32) -> i32 {
    let r = ((argb >> 16) & 0xFF) as f64;
    let g = ((argb >> 8) & 0xFF) as f64;
    let b = (argb & 0xFF) as f64;
    (r * r * 0.241 + g * g * 0.691 + b * b * 0.068).sqrt() as i32
}
