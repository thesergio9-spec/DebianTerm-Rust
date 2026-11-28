//! Streaming Sixel byte-stream state machine.
//!
//! # Examples
//!
//! ```
//! use debianterm_core::sixel::{SixelConfig, SixelDecoder};
//!
//! let mut dec = SixelDecoder::new(SixelConfig::transparent(0xFF00_0000));
//! dec.feed_bytes(b"\"1;1;4;6#1;2;100;0;0#1!4~");
//! let img = dec.finish().unwrap();
//! assert_eq!((img.width_px, img.height_px), (4, 6));
//! assert_eq!(img.pixels[0], 0xFFFF_0000);
//! ```

use super::palette::{
    MAX_COLOR_REGISTERS, default_palette, rgb_percent_to_argb, vt340_hls_to_argb,
};
use super::{MAX_HEIGHT, MAX_WIDTH, SixelConfig, SixelImage};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum State {
    Data,
    Param,
}

/// Streaming DEC VT340 / XTerm Sixel decoder producing [`SixelImage`].
#[derive(Debug, Clone)]
pub struct SixelDecoder {
    config: SixelConfig,
    palette: [u32; MAX_COLOR_REGISTERS],
    state: State,
    param_cmd: u8,
    params: [i32; 8],
    param_count: usize,
    current_param_val: i32,
    has_current_param: bool,
    pending_repeat: usize,
    current_color: u32,
    cursor_x: usize,
    cursor_y: usize,
    raster_w: usize,
    raster_h: usize,
    max_painted_x: usize,
    max_painted_y: usize,
    alloc_w: usize,
    alloc_h: usize,
    canvas: Vec<u32>,
}

impl SixelDecoder {
    /// Creates a new streaming Sixel decoder with the specified background configuration.
    #[must_use]
    pub fn new(config: SixelConfig) -> Self {
        let palette = default_palette();
        let current_color = palette[7];
        Self {
            config,
            palette,
            state: State::Data,
            param_cmd: 0,
            params: [0; 8],
            param_count: 0,
            current_param_val: 0,
            has_current_param: false,
            pending_repeat: 1,
            current_color,
            cursor_x: 0,
            cursor_y: 0,
            raster_w: 0,
            raster_h: 0,
            max_painted_x: 0,
            max_painted_y: 0,
            alloc_w: 0,
            alloc_h: 0,
            canvas: Vec::new(),
        }
    }

    /// Feeds a slice of Sixel payload bytes (between `DCS q` and `ST`).
    ///
    /// Uses a fast inner loop for contiguous Sixel pixel bytes (`0x3F..=0x7E`) in data state.
    pub fn feed_bytes(&mut self, bytes: &[u8]) {
        let mut i = 0usize;
        while i < bytes.len() {
            let b = bytes[i];
            if self.state == State::Data && (0x3F..=0x7E).contains(&b) {
                self.paint_sixel_byte(b - 0x3F);
                i += 1;
                continue;
            }
            self.feed_byte(b);
            i += 1;
        }
    }

    /// Feeds a single character/byte of Sixel payload data.
    pub fn feed_byte(&mut self, ch: u8) {
        if matches!(ch, b' ' | b'\t' | b'\r' | b'\n') {
            return;
        }
        if self.state == State::Param {
            if ch.is_ascii_digit() {
                if !self.has_current_param {
                    self.has_current_param = true;
                    self.current_param_val = 0;
                }
                self.current_param_val =
                    99_999.min(self.current_param_val * 10 + i32::from(ch - b'0'));
                return;
            }
            if ch == b';' {
                self.push_current_param(0);
                return;
            }
            self.flush_param_command();
            self.state = State::Data;
        }

        match ch {
            b'"' | b'#' | b'!' => self.start_param_command(ch),
            b'$' => {
                self.pending_repeat = 1;
                self.cursor_x = 0;
            }
            b'-' => {
                self.pending_repeat = 1;
                self.cursor_x = 0;
                if self.cursor_y < MAX_HEIGHT {
                    self.cursor_y = MAX_HEIGHT.min(self.cursor_y + 6);
                }
            }
            0x3F..=0x7E => self.paint_sixel_byte(ch - 0x3F),
            _ => {}
        }
    }

    fn start_param_command(&mut self, cmd: u8) {
        self.state = State::Param;
        self.param_cmd = cmd;
        self.param_count = 0;
        self.current_param_val = 0;
        self.has_current_param = false;
        self.params.fill(0);
    }

    fn push_current_param(&mut self, default_val: i32) {
        if self.param_count < self.params.len() {
            self.params[self.param_count] = if self.has_current_param {
                self.current_param_val
            } else {
                default_val
            };
            self.param_count += 1;
        }
        self.current_param_val = 0;
        self.has_current_param = false;
    }

    fn flush_param_command(&mut self) {
        if self.has_current_param || self.param_count > 0 {
            self.push_current_param(0);
        }
        match self.param_cmd {
            b'"' => {
                if self.param_count >= 4 {
                    self.raster_w = self.params[2].clamp(0, MAX_WIDTH as i32) as usize;
                    self.raster_h = self.params[3].clamp(0, MAX_HEIGHT as i32) as usize;
                    if self.raster_w > 0 && self.raster_h > 0 {
                        self.ensure_capacity(self.raster_w, self.raster_h);
                    }
                }
            }
            b'#' => {
                let pc = if self.param_count >= 1 {
                    self.params[0].max(0) as usize % MAX_COLOR_REGISTERS
                } else {
                    0
                };
                if self.param_count >= 5 {
                    let pu = self.params[1];
                    if pu == 2 {
                        self.palette[pc] =
                            rgb_percent_to_argb(self.params[2], self.params[3], self.params[4]);
                    } else if pu == 1 {
                        self.palette[pc] =
                            vt340_hls_to_argb(self.params[2], self.params[3], self.params[4]);
                    }
                }
                self.current_color = self.palette[pc];
            }
            b'!' => {
                let rep = if self.param_count >= 1 && self.params[0] > 0 {
                    self.params[0] as usize
                } else {
                    1
                };
                self.pending_repeat = rep.min(MAX_WIDTH);
            }
            _ => {}
        }
        self.param_cmd = 0;
    }

    fn paint_sixel_byte(&mut self, bits: u8) {
        let repeat = self.pending_repeat.max(1);
        self.pending_repeat = 1;

        let start_x = self.cursor_x;
        let end_x = MAX_WIDTH.min(start_x.saturating_add(repeat));
        let count = end_x.saturating_sub(start_x);

        if bits != 0 && count > 0 && self.cursor_y < MAX_HEIGHT {
            let highest_bit = (7 - (bits & 0x3F).leading_zeros()) as usize;
            let needed_h = MAX_HEIGHT.min(self.cursor_y + highest_bit + 1);
            self.ensure_capacity(end_x, needed_h);

            let max_x = end_x.min(self.alloc_w);
            if start_x < max_x {
                for b in 0..6 {
                    if (bits & (1 << b)) == 0 {
                        continue;
                    }
                    let py = self.cursor_y + b;
                    if py >= self.alloc_h {
                        break;
                    }
                    let row_start = py * self.alloc_w + start_x;
                    let row_end = py * self.alloc_w + max_x;
                    self.canvas[row_start..row_end].fill(self.current_color);
                }
            }
            self.max_painted_x = self.max_painted_x.max(end_x);
            self.max_painted_y = self.max_painted_y.max(needed_h);
        }

        self.cursor_x = MAX_WIDTH.min(start_x.saturating_add(repeat));
    }

    fn ensure_capacity(&mut self, needed_w: usize, needed_h: usize) {
        let req_w = MAX_WIDTH.min(needed_w.max(1));
        let req_h = MAX_HEIGHT.min(needed_h.max(1));
        if !self.canvas.is_empty() && req_w <= self.alloc_w && req_h <= self.alloc_h {
            return;
        }
        let new_w = if self.alloc_w == 0 {
            MAX_WIDTH.min(req_w.max(64))
        } else {
            MAX_WIDTH.min(req_w.max(self.alloc_w * 2))
        };
        let new_h = if self.alloc_h == 0 {
            MAX_HEIGHT.min(req_h.max(36))
        } else {
            MAX_HEIGHT.min(req_h.max(self.alloc_h * 2))
        };

        let mut next = vec![0u32; new_w * new_h];
        if !self.canvas.is_empty() && self.alloc_w > 0 && self.alloc_h > 0 {
            let copy_w = self.alloc_w.min(new_w);
            let copy_h = self.alloc_h.min(new_h);
            for y in 0..copy_h {
                let src_row = y * self.alloc_w;
                let dst_row = y * new_w;
                next[dst_row..dst_row + copy_w]
                    .copy_from_slice(&self.canvas[src_row..src_row + copy_w]);
            }
        }
        self.canvas = next;
        self.alloc_w = new_w;
        self.alloc_h = new_h;
    }

    /// Finalizes the Sixel stream and returns the decoded [`SixelImage`], or `None` if empty.
    #[must_use]
    pub fn finish(mut self) -> Option<SixelImage> {
        if self.state == State::Param {
            self.flush_param_command();
            self.state = State::Data;
        }
        let final_w = MAX_WIDTH.min(self.raster_w.max(self.max_painted_x));
        let final_h = MAX_HEIGHT.min(self.raster_h.max(self.max_painted_y));
        if final_w == 0 || final_h == 0 {
            return None;
        }

        let fill_pixel = if self.config.transparent_bg {
            0x0000_0000
        } else {
            self.config.default_bg_argb
        };

        let out = if !self.canvas.is_empty() && self.alloc_w == final_w && self.alloc_h == final_h {
            for px in &mut self.canvas {
                if *px == 0 {
                    *px = fill_pixel;
                }
            }
            self.canvas
        } else {
            let mut out = vec![fill_pixel; final_w * final_h];
            if !self.canvas.is_empty() && self.alloc_w > 0 && self.alloc_h > 0 {
                let copy_w = final_w.min(self.alloc_w);
                let copy_h = final_h.min(self.alloc_h);
                for y in 0..copy_h {
                    let src_row = &self.canvas[y * self.alloc_w..y * self.alloc_w + copy_w];
                    let dst_row = &mut out[y * final_w..y * final_w + copy_w];
                    for (dst, &px) in dst_row.iter_mut().zip(src_row.iter()) {
                        if px != 0 {
                            *dst = px;
                        }
                    }
                }
            }
            out
        };
        Some(SixelImage::new(final_w, final_h, out, 0, 0, 1, 1))
    }
}
