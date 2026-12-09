//! CSI (`ESC [`), CSI `>`, CSI `$`, CSI ` `, and CSI `!` dispatch handlers.

use super::{
    DECSET_BIT_INSERT_MODE, DECSET_BIT_ORIGIN_MODE, EscState, MAX_ESCAPE_PARAMETERS,
    TerminalEmulator, TerminalOutputSink,
};

impl<O: TerminalOutputSink> TerminalEmulator<O> {
    #[inline]
    pub(crate) fn get_arg(&self, index: usize, default_val: i32, treat_zero_as_default: bool) -> i32 {
        let mut val = *self.args.get(index).unwrap_or(&-1);
        if val < 0 || (val == 0 && treat_zero_as_default) {
            val = default_val;
        }
        val
    }

    #[inline]
    pub(crate) fn get_arg0(&self, default_val: i32) -> i32 {
        self.get_arg(0, default_val, true)
    }

    #[inline]
    pub(crate) fn get_arg1(&self, default_val: i32) -> i32 {
        self.get_arg(1, default_val, true)
    }

    pub(crate) fn parse_arg(&mut self, b: u8) -> bool {
        if b.is_ascii_digit() {
            if self.arg_index < MAX_ESCAPE_PARAMETERS {
                let digit = (b - b'0') as i32;
                let cur = self.args[self.arg_index];
                let next = if cur >= 0 {
                    cur.saturating_mul(10).saturating_add(digit)
                } else {
                    digit
                };
                self.args[self.arg_index] = next.min(9999);
            }
            self.continue_sequence = true;
            true
        } else if b == b';' {
            if self.arg_index < MAX_ESCAPE_PARAMETERS {
                self.arg_index += 1;
            }
            self.continue_sequence = true;
            true
        } else {
            false
        }
    }

    pub(crate) fn do_csi(&mut self, b: u8) {
        if self.parse_arg(b) {
            return;
        }
        match b {
            b' ' => { self.esc_state = EscState::CsiSpace; self.continue_sequence = true; }
            b'!' => { self.esc_state = EscState::CsiExclamation; self.continue_sequence = true; }
            b'"' => { self.esc_state = EscState::CsiQuote; self.continue_sequence = true; }
            b'$' => { self.esc_state = EscState::CsiDollar; self.continue_sequence = true; }
            b'%' => { self.esc_state = EscState::CsiPercent; self.continue_sequence = true; }
            b'>' => { self.esc_state = EscState::CsiGreater; self.continue_sequence = true; }
            b'?' => { self.esc_state = EscState::CsiQuestionMark; self.continue_sequence = true; }
            b'A' => self.set_cursor_row(self.cursor_row.saturating_sub(self.get_arg0(1) as usize).max(self.top_margin)),
            b'B' | b'e' => {
                let new_row = (self.cursor_row + self.get_arg0(1) as usize).min(self.bottom_margin.saturating_sub(1));
                self.set_cursor_row(new_row);
            }
            b'C' | b'a' => {
                let new_col = (self.cursor_col + self.get_arg0(1) as usize).min(self.right_margin.saturating_sub(1));
                self.set_cursor_col(new_col);
            }
            b'D' => self.set_cursor_col(self.cursor_col.saturating_sub(self.get_arg0(1) as usize).max(self.left_margin)),
            b'E' => {
                let r = (self.cursor_row + self.get_arg0(1) as usize).min(self.bottom_margin - 1);
                self.set_cursor_row_col(r, self.left_margin);
            }
            b'F' => {
                let r = self.cursor_row.saturating_sub(self.get_arg0(1) as usize).max(self.top_margin);
                self.set_cursor_row_col(r, self.left_margin);
            }
            b'G' | b'`' => {
                let col = (self.get_arg0(1) as usize).saturating_sub(1).min(self.columns - 1);
                self.set_cursor_col(col);
            }
            b'H' | b'f' => self.set_cursor_position(self.get_arg0(1), self.get_arg1(1)),
            b'I' => {
                let n = self.get_arg0(1);
                for _ in 0..n {
                    let next = ((self.cursor_col + 1)..self.columns)
                        .find(|&c| self.tab_stop.get(c).copied().unwrap_or(false))
                        .unwrap_or(self.columns - 1);
                    self.set_cursor_col(next);
                }
            }
            b'J' => {
                let mode = self.get_arg0(0);
                let st = self.style();
                let cc = self.cursor_col;
                let cr = self.cursor_row;
                let cols = self.columns;
                let rows = self.rows;
                match mode {
                    0 => {
                        if cr + 1 < rows {
                            self.mark_destructive_erase();
                        }
                        self.active_screen_mut().block_set(cc, cr as i32, cols - cc, 1, ' ' as u32, st);
                        if cr + 1 < rows {
                            self.active_screen_mut().block_set(0, cr as i32 + 1, cols, rows - (cr + 1), ' ' as u32, st);
                        }
                        self.active_screen_mut().clear_sixel_images_in_external_range(cr as i32, rows as i32);
                    }
                    1 => {
                        if cr > 0 {
                            self.active_screen_mut().block_set(0, 0, cols, cr, ' ' as u32, st);
                        }
                        self.active_screen_mut().block_set(0, cr as i32, (cc + 1).min(cols), 1, ' ' as u32, st);
                        self.active_screen_mut().clear_sixel_images_in_external_range(0, cr as i32 + 1);
                    }
                    2 => {
                        self.mark_destructive_erase();
                        self.active_screen_mut().block_set(0, 0, cols, rows, ' ' as u32, st);
                        self.active_screen_mut().clear_sixel_images_in_external_range(0, rows as i32);
                    }
                    3 => {
                        self.handle_csi_clear_scrollback();
                    }
                    _ => {}
                }
            }
            b'K' => {
                let mode = self.get_arg0(0);
                let st = self.style();
                let cc = self.cursor_col;
                let cr = self.cursor_row as i32;
                let cols = self.columns;
                match mode {
                    0 => self.active_screen_mut().block_set(cc, cr, cols - cc, 1, ' ' as u32, st),
                    1 => self.active_screen_mut().block_set(0, cr, (cc + 1).min(cols), 1, ' ' as u32, st),
                    2 => self.active_screen_mut().block_set(0, cr, cols, 1, ' ' as u32, st),
                    _ => {}
                }
            }
            b'L' => {
                let lines = (self.get_arg0(1) as usize).min(self.bottom_margin.saturating_sub(self.cursor_row));
                let rows_after = self.bottom_margin - self.cursor_row - lines;
                let w = self.right_margin - self.left_margin;
                let lm = self.left_margin;
                let cr = self.cursor_row as i32;
                let st = self.style();
                self.active_screen_mut().block_copy(lm, cr, w, rows_after, lm, cr + lines as i32);
                self.active_screen_mut().block_set(lm, cr, w, lines, ' ' as u32, st);
            }
            b'M' => {
                let lines = (self.get_arg0(1) as usize).min(self.bottom_margin.saturating_sub(self.cursor_row));
                let rows_after = self.bottom_margin - self.cursor_row - lines;
                let w = self.right_margin - self.left_margin;
                let lm = self.left_margin;
                let cr = self.cursor_row as i32;
                let st = self.style();
                self.active_screen_mut().block_copy(lm, cr + lines as i32, w, rows_after, lm, cr);
                self.active_screen_mut().block_set(lm, cr + rows_after as i32, w, lines, ' ' as u32, st);
            }
            b'P' => {
                let n = (self.get_arg0(1) as usize).min(self.right_margin.saturating_sub(self.cursor_col));
                let left = self.right_margin - self.cursor_col - n;
                let cc = self.cursor_col;
                let cr = self.cursor_row as i32;
                let st = self.style();
                self.active_screen_mut().block_copy(cc + n, cr, left, 1, cc, cr);
                self.active_screen_mut().block_set(cc + left, cr, n, 1, ' ' as u32, st);
            }
            b'@' => {
                let n = (self.get_arg0(1) as usize).min(self.right_margin.saturating_sub(self.cursor_col));
                let left = self.right_margin - self.cursor_col - n;
                let cc = self.cursor_col;
                let cr = self.cursor_row as i32;
                let st = self.style();
                self.active_screen_mut().block_copy(cc, cr, left, 1, cc + n, cr);
                self.active_screen_mut().block_set(cc, cr, n, 1, ' ' as u32, st);
            }
            b'S' => {
                let n = self.get_arg0(1) as usize;
                let tm = self.top_margin;
                let bm = self.bottom_margin;
                let st = self.style();
                let full_scroll = tm == 0
                    && bm == self.rows
                    && self.left_margin == 0
                    && self.right_margin == self.columns;
                for _ in 0..n {
                    self.active_screen_mut().scroll_down_one_line(tm, bm, st);
                }
                if full_scroll && n > 0 {
                    self.scroll_counter = self.scroll_counter.saturating_add(n as i32);
                    if !self.using_alt_buffer {
                        self.last_output_scroll_ns = Self::monotonic_ns();
                    }
                }
            }
            b'T' => {
                let n = (self.get_arg0(1) as usize).min(self.bottom_margin.saturating_sub(self.top_margin));
                let rows_move = self.bottom_margin - self.top_margin - n;
                let lm = self.left_margin;
                let w = self.right_margin - self.left_margin;
                let tm = self.top_margin as i32;
                let st = self.style();
                self.active_screen_mut().block_copy(lm, tm, w, rows_move, lm, tm + n as i32);
                self.active_screen_mut().block_set(lm, tm, w, n, ' ' as u32, st);
            }
            b'X' => {
                let n = (self.get_arg0(1) as usize).min(self.columns - self.cursor_col);
                let cc = self.cursor_col;
                let cr = self.cursor_row as i32;
                let st = self.style();
                self.active_screen_mut().block_set(cc, cr, n, 1, ' ' as u32, st);
            }
            b'c' => {
                if self.get_arg0(0) == 0 {
                    if self.sixel_enabled {
                        self.output.write_bytes(b"\x1b[?64;1;2;4;6;9;15;18;21;22c");
                    } else {
                        self.output.write_bytes(b"\x1b[?64;1;2;6;9;15;18;21;22c");
                    }
                }
            }
            b'd' => {
                let row = (self.get_arg0(1) as usize).saturating_sub(1).min(self.rows - 1);
                self.set_cursor_row(row);
            }
            b'g' => match self.get_arg0(0) {
                0 => if self.cursor_col < self.tab_stop.len() { self.tab_stop[self.cursor_col] = false; },
                3 => self.tab_stop.fill(false),
                _ => {}
            },
            b'h' | b'l' => {
                if self.get_arg0(0) == 4 {
                    if b == b'h' { self.dec_flags |= DECSET_BIT_INSERT_MODE; } else { self.dec_flags &= !DECSET_BIT_INSERT_MODE; }
                }
            }
            b'm' => self.select_graphic_rendition(),
            b'n' => match self.get_arg0(-1) {
                5 => self.output.write_bytes(b"\x1b[0n"),
                6 => {
                    let s = format!("\x1b[{};{}R", self.cursor_row + 1, self.cursor_col + 1);
                    self.output.write_bytes(s.as_bytes());
                }
                _ => {}
            },
            b'r' => {
                let top = (self.get_arg0(1) as usize).saturating_sub(1).min(self.rows - 2);
                let bottom = (self.get_arg1(self.rows as i32) as usize).clamp(top + 2, self.rows);
                self.top_margin = top;
                self.bottom_margin = bottom;
                self.set_cursor_position(1, 1);
            }
            b's' => {
                self.save_cursor();
            }
            b'u' => {
                self.restore_cursor();
            }
            b't' => {
                if self.get_arg0(-1) == 22 && (self.get_arg1(0) == 0 || self.get_arg1(0) == 2) {
                    self.title_stack.push(self.title.clone());
                } else if self.get_arg0(-1) == 23 && (self.get_arg1(0) == 0 || self.get_arg1(0) == 2) {
                    if let Some(prev) = self.title_stack.pop() {
                        let old = std::mem::replace(&mut self.title, prev.clone());
                        self.output.title_changed(&old, &prev);
                    }
                }
            }
            _ => {}
        }
    }

    pub(crate) fn set_cursor_position(&mut self, mut row_1: i32, mut col_1: i32) {
        let origin = self.is_decset_internal_bit_set(DECSET_BIT_ORIGIN_MODE);
        let eff_top = if origin { self.top_margin } else { 0 };
        let eff_bottom = if origin { self.bottom_margin } else { self.rows };
        let eff_left = if origin { self.left_margin } else { 0 };
        let eff_right = if origin { self.right_margin } else { self.columns };
        if row_1 < 1 { row_1 = 1; }
        if col_1 < 1 { col_1 = 1; }
        let r = (eff_top + (row_1 as usize - 1)).min(eff_bottom.saturating_sub(1));
        let c = (eff_left + (col_1 as usize - 1)).min(eff_right.saturating_sub(1));
        self.set_cursor_row_col(r, c);
    }

    pub(crate) fn do_csi_greater(&mut self, b: u8) {
        if self.parse_arg(b) {
            return;
        }
        if b == b'c' {
            self.output.write_bytes(b"\x1b[>41;320;0c");
        }
    }

    pub(crate) fn do_csi_space(&mut self, b: u8) {
        if self.parse_arg(b) {
            return;
        }
        if b == b'q' {
            let arg = self.get_arg0(0);
            self.cursor_style = match arg {
                0..=2 => 0,
                3 | 4 => 1,
                5 | 6 => 2,
                _ => self.cursor_style,
            };
        }
    }

    pub(crate) fn do_csi_dollar(&mut self, b: u8) {
        if self.parse_arg(b) {
            return;
        }
        let _ = b;
    }

    pub(crate) fn do_csi_exclamation(&mut self, b: u8) {
        if b == b'p' {
            self.reset();
        } else {
            self.finish_sequence();
        }
    }
}
