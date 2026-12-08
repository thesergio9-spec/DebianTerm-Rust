//! Cell emission, linefeeds, cursor bounds helpers, and save/restore for [`TerminalEmulator`].

use crate::terminal::wcwidth::wcwidth;

use super::{DECSET_BIT_AUTOWRAP, DECSET_BIT_INSERT_MODE, SavedScreenState, TerminalEmulator, TerminalOutputSink};

impl<O: TerminalOutputSink> TerminalEmulator<O> {
    pub(crate) fn do_linefeed(&mut self) {
        let below_scrolling = self.cursor_row >= self.bottom_margin;
        let new_row = self.cursor_row + 1;
        if below_scrolling {
            if self.cursor_row + 1 < self.rows {
                self.set_cursor_row(new_row);
            }
        } else if new_row == self.bottom_margin {
            let tm = self.top_margin;
            let bm = self.bottom_margin;
            let st = self.style();
            let lm = self.left_margin;
            let rm = self.right_margin;
            let cols = self.columns;
            if lm == 0 && rm == cols {
                self.active_screen_mut().scroll_down_one_line(tm, bm, st);
            } else {
                let h = bm.saturating_sub(tm + 1);
                self.active_screen_mut().block_copy(lm, tm as i32 + 1, rm - lm, h, lm, tm as i32);
                self.active_screen_mut().block_set(lm, bm as i32 - 1, rm - lm, 1, ' ' as u32, st);
            }
            let full_scroll = tm == 0 && bm == self.rows && lm == 0 && rm == cols;
            if full_scroll {
                self.scroll_counter = self.scroll_counter.saturating_add(1);
                if !self.using_alt_buffer {
                    self.last_output_scroll_ns = Self::monotonic_ns();
                }
            }
        } else {
            self.set_cursor_row(new_row);
        }
        self.about_to_auto_wrap = false;
    }

    pub(crate) fn emit_code_point(&mut self, mut code_point: u32) {
        let use_line = if self.use_g1 { self.g1_line_drawing } else { self.g0_line_drawing };
        if use_line {
            code_point = match code_point {
                0x60 => '◆' as u32,
                0x61 => '▒' as u32,
                0x6A => '┘' as u32,
                0x6B => '┐' as u32,
                0x6C => '┌' as u32,
                0x6D => '└' as u32,
                0x6E => '┼' as u32,
                0x71 => '─' as u32,
                0x74 => '├' as u32,
                0x75 => '┤' as u32,
                0x76 => '┴' as u32,
                0x77 => '┬' as u32,
                0x78 => '│' as u32,
                _ => code_point,
            };
        }
        let width = wcwidth(code_point);
        if width == 0 {
            let mut col = self.cursor_col;
            if col > 0 && !self.about_to_auto_wrap {
                col -= 1;
            }
            let r = self.cursor_row as i32;
            let st = self.style();
            self.active_screen_mut().set_char(col, r, code_point, st);
            return;
        }
        if self.about_to_auto_wrap {
            if self.is_decset_internal_bit_set(DECSET_BIT_AUTOWRAP) {
                let r = self.cursor_row as i32;
                self.active_screen_mut().set_line_wrap(r);
                self.cursor_col = self.left_margin;
                if self.cursor_row + 1 < self.bottom_margin {
                    self.cursor_row += 1;
                } else {
                    self.do_linefeed();
                }
            } else {
                self.cursor_col = self.right_margin.saturating_sub(1);
            }
            self.about_to_auto_wrap = false;
        }
        if width == 2 && self.cursor_col + 1 >= self.right_margin {
            if self.is_decset_internal_bit_set(DECSET_BIT_AUTOWRAP) {
                let r = self.cursor_row as i32;
                self.active_screen_mut().set_line_wrap(r);
                self.cursor_col = self.left_margin;
                if self.cursor_row + 1 < self.bottom_margin {
                    self.cursor_row += 1;
                } else {
                    self.do_linefeed();
                }
            } else {
                return;
            }
        }
        if self.is_decset_internal_bit_set(DECSET_BIT_INSERT_MODE) {
            let cc = self.cursor_col;
            let cr = self.cursor_row as i32;
            let rm = self.right_margin;
            if cc + width < rm {
                self.active_screen_mut().block_copy(cc, cr, rm - cc - width, 1, cc + width, cr);
            }
        }
        let r = self.cursor_row as i32;
        let c = self.cursor_col;
        let st = self.style();
        self.active_screen_mut().set_char(c, r, code_point, st);
        if self.is_decset_internal_bit_set(DECSET_BIT_AUTOWRAP) {
            self.about_to_auto_wrap = c == self.right_margin.saturating_sub(width);
        }
        self.cursor_col = (c + width).min(self.right_margin.saturating_sub(1));
    }

    pub(crate) fn save_cursor(&mut self) {
        let s = SavedScreenState {
            cursor_row: self.cursor_row,
            cursor_col: self.cursor_col,
            fore_color: self.fore_color,
            back_color: self.back_color,
            effect: self.effect,
            dec_flags: self.dec_flags,
            use_g1: self.use_g1,
            g0_line_drawing: self.g0_line_drawing,
            g1_line_drawing: self.g1_line_drawing,
        };
        if self.using_alt_buffer {
            self.saved_alt = s;
        } else {
            self.saved_main = s;
        }
    }

    pub(crate) fn restore_cursor(&mut self) {
        let s = if self.using_alt_buffer {
            self.saved_alt.clone()
        } else {
            self.saved_main.clone()
        };
        self.cursor_row = s.cursor_row.min(self.rows - 1);
        self.cursor_col = s.cursor_col.min(self.columns - 1);
        self.fore_color = s.fore_color;
        self.back_color = s.back_color;
        self.effect = s.effect;
        self.use_g1 = s.use_g1;
        self.g0_line_drawing = s.g0_line_drawing;
        self.g1_line_drawing = s.g1_line_drawing;
    }

    #[inline]
    pub(crate) fn set_cursor_row(&mut self, row: usize) {
        self.cursor_row = row.min(self.rows - 1);
        self.about_to_auto_wrap = false;
    }

    #[inline]
    pub(crate) fn set_cursor_col(&mut self, col: usize) {
        self.cursor_col = col.min(self.columns - 1);
        self.about_to_auto_wrap = false;
    }

    #[inline]
    pub(crate) fn set_cursor_row_col(&mut self, row: usize, col: usize) {
        self.cursor_row = row.clamp(0, self.rows - 1);
        self.cursor_col = col.clamp(0, self.columns - 1);
        self.about_to_auto_wrap = false;
    }
}
