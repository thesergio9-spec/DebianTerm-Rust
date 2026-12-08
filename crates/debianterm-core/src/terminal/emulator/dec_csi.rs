//! CSI `?` (`DECSET`/`DECRST`, `DECSED`/`DECSEL`, `DECXCPR`, `XTSMGRAPHICS`, `DECRQM`) handlers.

use super::{
    DECSET_BIT_APPLICATION_CURSOR_KEYS, DECSET_BIT_APPLICATION_KEYPAD, DECSET_BIT_AUTOWRAP,
    DECSET_BIT_BRACKETED_PASTE_MODE, DECSET_BIT_CURSOR_ENABLED, DECSET_BIT_MOUSE_PROTOCOL_SGR,
    DECSET_BIT_MOUSE_PROTOCOL_URXVT, DECSET_BIT_MOUSE_TRACKING_ANY_EVENT,
    DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT, DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE,
    DECSET_BIT_ORIGIN_MODE, DECSET_BIT_REVERSE_VIDEO,
    DECSET_BIT_SEND_FOCUS_EVENTS, DECSET_BIT_SHOW_CURSOR, DECSET_BIT_SIXEL_SCROLLING,
    DECSET_BIT_SYNCHRONIZED_OUTPUT, EscState, TerminalEmulator, TerminalOutputSink,
};

impl<O: TerminalOutputSink> TerminalEmulator<O> {
    pub(crate) fn do_csi_question_mark(&mut self, b: u8) {
        if self.parse_arg(b) {
            return;
        }
        match b {
            b'$' => {
                self.esc_state = EscState::CsiQuestionMarkDollar;
                self.continue_sequence = true;
            }
            b'#' => {
                self.esc_state = EscState::CsiQuestionMarkHash;
                self.continue_sequence = true;
            }
            b'h' | b'l' => {
                let setting = b == b'h';
                let count = (self.arg_index + 1).min(self.args.len());
                for i in 0..count {
                    let external = self.args[i];
                    if external >= 0 {
                        self.do_dec_set_or_reset(setting, external);
                    }
                }
            }
            b'n' => {
                if self.get_arg0(-1) == 6 {
                    let s = format!("\x1b[?{};{};1R", self.cursor_row + 1, self.cursor_col + 1);
                    self.output.write_bytes(s.as_bytes());
                }
            }
            b'r' => {
                // XTerm restore DEC private mode values (simplified bit restore).
                let count = (self.arg_index + 1).min(self.args.len());
                for i in 0..count {
                    if let Some(bit) = map_dec_bit(self.args[i]) {
                        let was_set = (self.saved_dec_flags & bit) != 0;
                        self.do_dec_set_or_reset(was_set, self.args[i]);
                    }
                }
            }
            b's' => {
                self.saved_dec_flags = self.dec_flags;
            }
            b'S' => {
                let pi = self.get_arg(0, 0, false);
                let pa = self.get_arg(1, 0, false);
                if pi == 1 {
                    if self.sixel_enabled && (1..=3).contains(&pa) {
                        self.output.write_bytes(b"\x1b[?1;0;256S");
                    } else {
                        self.output.write_bytes(b"\x1b[?1;3;0S");
                    }
                } else if pi == 2 {
                    if self.sixel_enabled && (1..=3).contains(&pa) {
                        let px_w = (self.columns * self.cell_width_pixels).max(1);
                        let px_h = (self.rows * self.cell_height_pixels).max(1);
                        let s = format!("\x1b[?2;0;{px_w};{px_h}S");
                        self.output.write_bytes(s.as_bytes());
                    } else {
                        self.output.write_bytes(b"\x1b[?2;3;0S");
                    }
                }
            }
            _ => {}
        }
    }

    pub(crate) fn do_csi_question_mark_dollar(&mut self, b: u8) {
        if self.parse_arg(b) {
            return;
        }
        if b == b'p' {
            let mode = self.get_arg0(-1);
            let value = if mode == 2026 {
                if self.is_decset_internal_bit_set(DECSET_BIT_SYNCHRONIZED_OUTPUT) { 1 } else { 2 }
            } else if let Some(bit) = map_dec_bit(mode) {
                if self.is_decset_internal_bit_set(bit) { 1 } else { 2 }
            } else {
                0
            };
            let s = format!("\x1b[?{mode};{value}$y");
            self.output.write_bytes(s.as_bytes());
        }
    }

    /// Sets or resets a DEC private mode (`?h` / `?l`), handling alt-screen swaps & DECSET 2026.
    pub fn do_dec_set_or_reset(&mut self, setting: bool, external_bit: i32) {
        if let Some(bit) = map_dec_bit(external_bit) {
            if setting {
                if matches!(external_bit, 1000 | 1002 | 1003) {
                    // Mouse tracking modes are mutually exclusive per XTerm specification.
                    self.dec_flags &= !(DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE
                        | DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT
                        | DECSET_BIT_MOUSE_TRACKING_ANY_EVENT);
                }
                self.dec_flags |= bit;
            } else {
                self.dec_flags &= !bit;
            }
        }
        match external_bit {
            6 => self.set_cursor_position(1, 1),
            47 | 1047 | 1049 => {
                if external_bit == 1049 && setting {
                    self.save_cursor();
                }
                let switching_to_alt = setting != self.using_alt_buffer;
                if switching_to_alt {
                    self.using_alt_buffer = setting;
                    if setting {
                        let cols = self.columns;
                        let rows = self.rows;
                        let st = self.style();
                        self.alt_buffer.clear_all_sixel_images();
                        self.alt_buffer.block_set(0, 0, cols, rows, ' ' as u32, st);
                    } else if !self.auto_scroll_disabled && self.follow_output {
                        self.pin_viewport_to_bottom();
                    }
                    self.scroll_counter = 0;
                }
                if external_bit == 1049 && !setting {
                    self.restore_cursor();
                }
            }
            1048 => {
                if setting { self.save_cursor(); } else { self.restore_cursor(); }
            }
            2026 => {
                let now = Self::monotonic_ns();
                if setting {
                    if self.sync_started_ns == 0 {
                        self.sync_started_ns = now;
                    }
                    self.sync_last_write_ns = now;
                } else {
                    self.sync_started_ns = 0;
                    self.sync_last_write_ns = 0;
                }
            }
            _ => {}
        }
    }
}

fn map_dec_bit(external: i32) -> Option<u32> {
    Some(match external {
        1 => DECSET_BIT_APPLICATION_CURSOR_KEYS,
        5 => DECSET_BIT_REVERSE_VIDEO,
        6 => DECSET_BIT_ORIGIN_MODE,
        7 => DECSET_BIT_AUTOWRAP,
        12 => DECSET_BIT_SHOW_CURSOR,
        25 => DECSET_BIT_CURSOR_ENABLED,
        66 => DECSET_BIT_APPLICATION_KEYPAD,
        80 => DECSET_BIT_SIXEL_SCROLLING,
        1000 => DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE,
        1002 => DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT,
        1003 => DECSET_BIT_MOUSE_TRACKING_ANY_EVENT,
        1004 => DECSET_BIT_SEND_FOCUS_EVENTS,
        1006 => DECSET_BIT_MOUSE_PROTOCOL_SGR,
        1015 => DECSET_BIT_MOUSE_PROTOCOL_URXVT,
        2004 => DECSET_BIT_BRACKETED_PASTE_MODE,
        2026 => DECSET_BIT_SYNCHRONIZED_OUTPUT,
        _ => return None,
    })
}
