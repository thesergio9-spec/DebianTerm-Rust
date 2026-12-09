//! UTF-8 byte decoder, escape dispatch, and C0 control stream loop for [`TerminalEmulator`].

use super::{
    DECSET_BIT_APPLICATION_KEYPAD, DECSET_BIT_AUTOWRAP, DECSET_BIT_INSERT_MODE,
    DECSET_BIT_SYNCHRONIZED_OUTPUT, EscState, TerminalEmulator, TerminalOutputSink,
};

impl<O: TerminalOutputSink> TerminalEmulator<O> {
    /// Feeds raw PTY bytes into the VT100/UTF-8 emulator state machine.
    pub fn append(&mut self, buffer: &[u8]) {
        let mut i = 0usize;
        let len = buffer.len();
        while i < len {
            let line_draw = if self.use_g1 { self.g1_line_drawing } else { self.g0_line_drawing };
            if self.esc_state == EscState::None
                && self.utf8_to_follow == 0
                && !self.is_decset_internal_bit_set(DECSET_BIT_INSERT_MODE)
                && !line_draw
                && !self.about_to_auto_wrap
                && (0x20..=0x7E).contains(&buffer[i])
            {
                let autowrap = self.is_decset_internal_bit_set(DECSET_BIT_AUTOWRAP);
                let avail = if autowrap {
                    self.right_margin.saturating_sub(self.cursor_col)
                } else {
                    self.right_margin.saturating_sub(1).saturating_sub(self.cursor_col)
                };
                if avail > 1 {
                    let mut run = 1usize;
                    while run < avail
                        && i + run < len
                        && (0x20..=0x7E).contains(&buffer[i + run])
                    {
                        run += 1;
                    }
                    let style = self.style();
                    let cr = self.cursor_row as i32;
                    let cc = self.cursor_col;
                    if self
                        .active_screen_mut()
                        .allocate_full_line(cr)
                        .try_set_ascii_run(cc, &buffer[i..i + run], style)
                    {
                        if cc + run >= self.right_margin {
                            self.about_to_auto_wrap = true;
                            self.cursor_col = self.right_margin - 1;
                        } else {
                            self.cursor_col += run;
                        }
                        i += run;
                        continue;
                    }
                }
            }
            self.process_byte(buffer[i]);
            i += 1;
        }
        let now = Self::monotonic_ns();
        if self.is_decset_internal_bit_set(DECSET_BIT_SYNCHRONIZED_OUTPUT) {
            self.sync_last_write_ns = now;
        }
        if self.erase_settle_started_ns != 0 {
            self.erase_settle_last_ns = now;
        }
    }

    pub(crate) fn process_byte(&mut self, byte: u8) {
        if byte == 0x18 || byte == 0x1A {
            self.utf8_to_follow = 0;
            self.utf8_index = 0;
            self.esc_state = EscState::None;
            return;
        }

        if self.utf8_to_follow > 0 {
            if (byte & 0b1100_0000) == 0b1000_0000 {
                self.utf8_buf[self.utf8_index] = byte;
                self.utf8_index += 1;
                self.utf8_to_follow -= 1;
                if self.utf8_to_follow == 0 {
                    let cp = match self.utf8_index {
                        2 => ((self.utf8_buf[0] as u32 & 0x1F) << 6) | (self.utf8_buf[1] as u32 & 0x3F),
                        3 => {
                            let v = ((self.utf8_buf[0] as u32 & 0x0F) << 12)
                                | ((self.utf8_buf[1] as u32 & 0x3F) << 6)
                                | (self.utf8_buf[2] as u32 & 0x3F);
                            if v < 0x800 || (0xD800..=0xDFFF).contains(&v) { 0xFFFD } else { v }
                        }
                        4 => {
                            let v = ((self.utf8_buf[0] as u32 & 0x07) << 18)
                                | ((self.utf8_buf[1] as u32 & 0x3F) << 12)
                                | ((self.utf8_buf[2] as u32 & 0x3F) << 6)
                                | (self.utf8_buf[3] as u32 & 0x3F);
                            if !(0x10000..=0x10_FFFF).contains(&v) { 0xFFFD } else { v }
                        }
                        _ => 0xFFFD,
                    };
                    if (0x80..0xA0).contains(&cp) {
                        return;
                    }
                    self.utf8_index = 0;
                    self.process_code_point(cp);
                }
                return;
            }
            self.utf8_to_follow = 0;
            self.utf8_index = 0;
            self.emit_code_point(0xFFFD);
        }

        if (byte & 0b1000_0000) == 0 {
            self.process_code_point(byte as u32);
        } else if (byte & 0b1110_0000) == 0b1100_0000 {
            if byte < 0xC2 {
                self.emit_code_point(0xFFFD);
            } else {
                self.utf8_buf[0] = byte;
                self.utf8_index = 1;
                self.utf8_to_follow = 1;
            }
        } else if (byte & 0b1111_0000) == 0b1110_0000 {
            self.utf8_buf[0] = byte;
            self.utf8_index = 1;
            self.utf8_to_follow = 2;
        } else if (byte & 0b1111_1000) == 0b1111_0000 {
            self.utf8_buf[0] = byte;
            self.utf8_index = 1;
            self.utf8_to_follow = 3;
        } else {
            self.emit_code_point(0xFFFD);
        }
    }

    pub(crate) fn process_code_point(&mut self, b: u32) {
        if self.esc_state == EscState::DcsSixel {
            if b == 0x1B || b == 0x9C || b == 0x18 || b == 0x1A {
                if b == 0x1B {
                    self.esc_state = EscState::Dcs;
                    self.finish_sixel();
                    self.esc_state = EscState::DcsEsc;
                    return;
                }
                self.finish_sixel();
                self.esc_state = EscState::None;
                return;
            }
            if let Some(dec) = self.sixel_decoder.as_mut() {
                if b <= 0xFF {
                    dec.feed_byte(b as u8);
                }
            }
            return;
        }

        match b {
            0 => {}
            0x07 => {
                if self.esc_state == EscState::Osc {
                    self.do_osc(0x07);
                } else {
                    self.output.on_bell();
                }
            }
            0x08 => self.set_cursor_col(self.cursor_col.saturating_sub(1)),
            0x09 => {
                let next_tab = ((self.cursor_col + 1)..self.columns)
                    .find(|&c| self.tab_stop.get(c).copied().unwrap_or(false))
                    .unwrap_or(self.columns - 1);
                self.set_cursor_col(next_tab);
            }
            0x0A..=0x0C => {
                let r = self.cursor_row as i32;
                self.active_screen_mut().clear_line_wrap(r);
                self.do_linefeed();
            }
            0x0D => {
                self.set_cursor_col(self.left_margin);
                self.about_to_auto_wrap = false;
            }
            0x0E => self.use_g1 = true,
            0x0F => self.use_g1 = false,
            0x1B => {
                if self.esc_state == EscState::Osc || self.esc_state == EscState::Dcs || self.esc_state == EscState::Apc {
                    self.esc_state = match self.esc_state {
                        EscState::Osc => EscState::OscEsc,
                        EscState::Dcs => EscState::DcsEsc,
                        EscState::Apc => EscState::ApcEsc,
                        _ => EscState::Esc,
                    };
                } else {
                    self.continue_sequence = false;
                    self.esc_state = EscState::Esc;
                    self.args.fill(-1);
                    self.args_sub.fill(-1);
                    self.arg_index = 0;
                    self.osc_args.clear();
                }
            }
            _ => {
                if b <= 0x1F {
                    return;
                }
                let state = self.esc_state;
                self.continue_sequence = false;
                let byte = if b < 128 { b as u8 } else { 0 };
                match state {
                    EscState::None => self.emit_code_point(b),
                    EscState::Esc => self.do_esc(byte),
                    EscState::EscPound => {
                        if byte == b'8' {
                            let style = self.style();
                            let cols = self.columns;
                            let rows = self.rows;
                            self.active_screen_mut().block_set(0, 0, cols, rows, 'E' as u32, style);
                        }
                        self.finish_sequence();
                    }
                    EscState::EscSelectLeftParen => {
                        self.g0_line_drawing = byte == b'0';
                        self.finish_sequence();
                    }
                    EscState::EscSelectRightParen => {
                        self.g1_line_drawing = byte == b'0';
                        self.finish_sequence();
                    }
                    EscState::Csi => self.do_csi(byte),
                    EscState::CsiQuestionMark => self.do_csi_question_mark(byte),
                    EscState::CsiExclamation => self.do_csi_exclamation(byte),
                    EscState::CsiQuestionMarkDollar => self.do_csi_question_mark_dollar(byte),
                    EscState::CsiQuestionMarkHash | EscState::CsiPercent | EscState::CsiQuote => self.finish_sequence(),
                    EscState::CsiDollar => self.do_csi_dollar(byte),
                    EscState::CsiGreater => self.do_csi_greater(byte),
                    EscState::CsiSpace => self.do_csi_space(byte),
                    EscState::Osc | EscState::OscEsc => self.do_osc(b as u8),
                    EscState::Dcs | EscState::DcsEsc => {
                        self.do_device_control(b);
                    }
                    EscState::Apc | EscState::ApcEsc | EscState::Pm => {
                        if byte == b'\\' && state == EscState::ApcEsc {
                            self.finish_sequence();
                        }
                    }
                    EscState::DcsSixel => {}
                }
                if !self.continue_sequence {
                    self.esc_state = match self.esc_state {
                        EscState::Osc | EscState::OscEsc | EscState::Dcs | EscState::DcsEsc | EscState::DcsSixel | EscState::Apc | EscState::ApcEsc => self.esc_state,
                        _ => EscState::None,
                    };
                }
            }
        }
    }

    pub(crate) fn do_esc(&mut self, b: u8) {
        match b {
            b'#' => { self.esc_state = EscState::EscPound; self.continue_sequence = true; }
            b'(' => { self.esc_state = EscState::EscSelectLeftParen; self.continue_sequence = true; }
            b')' => { self.esc_state = EscState::EscSelectRightParen; self.continue_sequence = true; }
            b'7' => self.save_cursor(),
            b'8' => self.restore_cursor(),
            b'=' => self.dec_flags |= DECSET_BIT_APPLICATION_KEYPAD,
            b'>' => self.dec_flags &= !DECSET_BIT_APPLICATION_KEYPAD,
            b'D' => self.do_linefeed(),
            b'E' => {
                self.set_cursor_col(self.left_margin);
                self.do_linefeed();
            }
            b'H' => if self.cursor_col < self.tab_stop.len() { self.tab_stop[self.cursor_col] = true; },
            b'M' => {
                if self.cursor_row <= self.top_margin {
                    let s = self.style();
                    let w = self.right_margin - self.left_margin;
                    let h = self.bottom_margin.saturating_sub(self.top_margin + 1);
                    let lm = self.left_margin;
                    let tm = self.top_margin as i32;
                    self.active_screen_mut().block_copy(lm, tm, w, h, lm, tm + 1);
                    self.active_screen_mut().block_set(lm, tm, w, 1, ' ' as u32, s);
                } else {
                    self.cursor_row -= 1;
                }
            }
            b'P' => { self.osc_args.clear(); self.esc_state = EscState::Dcs; self.continue_sequence = true; }
            b'[' => { self.esc_state = EscState::Csi; self.continue_sequence = true; }
            b']' => { self.osc_args.clear(); self.esc_state = EscState::Osc; self.continue_sequence = true; }
            b'^' => { self.osc_args.clear(); self.esc_state = EscState::Pm; self.continue_sequence = true; }
            b'_' => { self.osc_args.clear(); self.esc_state = EscState::Apc; self.continue_sequence = true; }
            b'c' => {
                self.reset();
                self.main_buffer.clear_all_sixel_images();
                self.alt_buffer.clear_all_sixel_images();
                self.main_buffer.clear_transcript();
                self.scroll_counter = 0;
                self.pin_viewport_to_bottom();
            }
            _ => {}
        }
    }

    pub(crate) fn finish_sequence(&mut self) {
        self.esc_state = EscState::None;
        self.continue_sequence = false;
    }
}
