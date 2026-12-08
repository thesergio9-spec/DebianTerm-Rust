//! High-level [`TerminalEmulator`] lifecycle operations (`resize`, `reset`, `paste`, mouse, accessors).

use crate::terminal::style::{
    CHARACTER_ATTRIBUTE_BOLD, CHARACTER_ATTRIBUTE_DIM, CHARACTER_ATTRIBUTE_ITALIC,
    CHARACTER_ATTRIBUTE_STRIKETHROUGH, CHARACTER_ATTRIBUTE_UNDERLINE, COLOR_INDEX_BACKGROUND,
    COLOR_INDEX_FOREGROUND,
};

use super::{
    DECSET_BIT_APPLICATION_CURSOR_KEYS, DECSET_BIT_APPLICATION_KEYPAD, DECSET_BIT_AUTOWRAP,
    DECSET_BIT_BRACKETED_PASTE_MODE, DECSET_BIT_CURSOR_ENABLED, DECSET_BIT_MOUSE_PROTOCOL_SGR,
    DECSET_BIT_MOUSE_TRACKING_ANY_EVENT, DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT,
    DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE, DECSET_BIT_REVERSE_VIDEO, DECSET_BIT_SHOW_CURSOR,
    TerminalEmulator, TerminalOutputSink,
};

impl<O: TerminalOutputSink> TerminalEmulator<O> {
    /// Resizes terminal dimensions, preserving scrollback or reflowing wrapped lines.
    pub fn resize(&mut self, columns: usize, rows: usize, cell_w: usize, cell_h: usize) {
        let cols = columns.max(2);
        let r = rows.max(2);
        self.cell_width_pixels = cell_w.max(1);
        self.cell_height_pixels = cell_h.max(1);
        if self.rows == r && self.columns == cols {
            return;
        }
        if self.rows != r {
            if self.visual_rows == self.rows || self.visual_rows > r {
                self.visual_rows = r;
            }
            self.rows = r;
            self.top_margin = 0;
            self.bottom_margin = r;
        }
        if self.columns != cols {
            self.columns = cols;
            self.left_margin = 0;
            self.right_margin = cols;
            self.tab_stop = (0..cols).map(|c| c > 0 && c % 8 == 0).collect();
        }
        let mut cursor = [self.cursor_col, self.cursor_row];
        let st = self.style();
        let alt = self.using_alt_buffer;
        if alt {
            self.alt_buffer.resize(cols, r, r, &mut cursor, st, true, None);
            let mut main_cursor = [self.cursor_col, self.cursor_row];
            let main_trows = self.main_buffer.total_rows.max(r);
            self.main_buffer.resize(cols, r, main_trows, &mut main_cursor, st, false, None);
        } else if !self.follow_output || self.auto_scroll_disabled {
            let current_offset = self.anchored_doc_row - self.main_buffer.base_absolute_row as f64;
            let old_anchor_row = current_offset.floor() as i32;
            let sub_row_fraction = current_offset - old_anchor_row as f64;
            let mut anchor = [old_anchor_row
                .max(-(self.main_buffer.active_transcript_rows as i32))
                .min(r as i32 - 1)];
            let main_trows = self.main_buffer.total_rows.max(r);
            self.main_buffer.resize(cols, r, main_trows, &mut cursor, st, false, Some(&mut anchor[0]));
            let new_max = self.get_max_top_row();
            let new_offset = (anchor[0] as f64 + sub_row_fraction).min(new_max as f64);
            self.anchored_doc_row = self.main_buffer.base_absolute_row as f64 + new_offset;
            if new_offset >= new_max as f64 - 0.15 && !self.auto_scroll_disabled {
                self.follow_output = true;
            }
        } else {
            let main_trows = self.main_buffer.total_rows.max(r);
            self.main_buffer.resize(cols, r, main_trows, &mut cursor, st, false, None);
        }
        self.cursor_col = cursor[0];
        self.cursor_row = cursor[1];
    }

    /// Resets terminal attributes, margins, tabs, and modes (`RIS`).
    pub fn reset(&mut self) {
        self.cursor_style = 0;
        self.fore_color = COLOR_INDEX_FOREGROUND;
        self.back_color = COLOR_INDEX_BACKGROUND;
        self.effect = 0;
        self.top_margin = 0;
        self.bottom_margin = self.rows;
        self.left_margin = 0;
        self.right_margin = self.columns;
        self.dec_flags = DECSET_BIT_AUTOWRAP | DECSET_BIT_CURSOR_ENABLED | DECSET_BIT_SHOW_CURSOR;
        self.saved_dec_flags = self.dec_flags;
        self.about_to_auto_wrap = false;
        self.use_g1 = false;
        self.g0_line_drawing = false;
        self.g1_line_drawing = false;
        self.tab_stop = (0..self.columns).map(|c| c > 0 && c % 8 == 0).collect();
        self.colors.reset();
        self.output.on_colors_changed();
    }

    /// Sends a mouse click/release event in SGR or X10 encoding if tracking is active.
    pub fn send_mouse_event(&mut self, button: i32, column: i32, row: i32, pressed: bool) {
        let column = column.clamp(1, self.columns.max(1) as i32);
        let row = row.clamp(1, self.rows.max(1) as i32);
        if button == 32
            && !self.is_decset_internal_bit_set(
                DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT | DECSET_BIT_MOUSE_TRACKING_ANY_EVENT,
            )
        {
            return;
        }
        if self.is_decset_internal_bit_set(DECSET_BIT_MOUSE_PROTOCOL_SGR) {
            let suffix = if pressed { 'M' } else { 'm' };
            let s = format!("\x1b[<{button};{column};{row}{suffix}");
            self.output.write_bytes(s.as_bytes());
        } else {
            let btn = if pressed { button } else { 3 };
            if (0..=223).contains(&column) && (0..=223).contains(&row) {
                let data = [
                    0x1B,
                    b'[',
                    b'M',
                    (32 + btn) as u8,
                    (32 + column) as u8,
                    (32 + row) as u8,
                ];
                self.output.write_bytes(&data);
            }
        }
    }

    /// Pastes text into PTY output, sanitizing controls and wrapping with bracketed paste delimiters.
    pub fn paste(&mut self, text: &str) {
        let stripped: String = text
            .chars()
            .filter(|&c| c != '\x1b' && !('\u{0080}'..='\u{009F}').contains(&c))
            .collect();
        let normalized = stripped.replace("\r\n", "\r").replace('\n', "\r");
        let bracketed = self.is_decset_internal_bit_set(DECSET_BIT_BRACKETED_PASTE_MODE);
        if bracketed {
            self.output.write_bytes(b"\x1b[200~");
        }
        self.output.write_bytes(normalized.as_bytes());
        if bracketed {
            self.output.write_bytes(b"\x1b[201~");
        }
    }

    /// Returns 0-based cursor row.
    pub fn get_cursor_row(&self) -> usize {
        self.cursor_row
    }

    /// Returns 0-based cursor column.
    pub fn get_cursor_col(&self) -> usize {
        self.cursor_col
    }

    /// Returns cursor style (`0` block, `1` underline, `2` bar).
    pub fn get_cursor_style(&self) -> u32 {
        self.cursor_style
    }

    /// Sets cursor style (`0` block, `1` underline, `2` bar), defaulting invalid values to `0`.
    pub fn set_cursor_style(&mut self, style: u32) {
        self.cursor_style = if style <= 2 { style } else { 0 };
    }

    /// Returns active window title.
    pub fn get_title(&self) -> &str {
        &self.title
    }

    /// Sets cursor blinking enabled flag (`DECSCUSR` / UI timer integration).
    pub fn set_cursor_blinking_enabled(&mut self, enabled: bool) {
        self.cursor_blinking_enabled = enabled;
    }

    /// Sets current cursor blink visibility phase.
    pub fn set_cursor_blink_state(&mut self, state: bool) {
        self.cursor_blink_state = state;
    }

    /// Returns whether DECSET 25 cursor rendering is enabled.
    pub fn is_cursor_enabled(&self) -> bool {
        self.is_decset_internal_bit_set(DECSET_BIT_CURSOR_ENABLED)
    }

    /// Returns whether cursor should currently be drawn.
    pub fn should_cursor_be_visible(&self) -> bool {
        self.is_cursor_enabled() && (!self.cursor_blinking_enabled || self.cursor_blink_state)
    }

    /// Returns whether cursor keys application mode (`?1`) is active.
    pub fn is_cursor_keys_application_mode(&self) -> bool {
        self.is_decset_internal_bit_set(DECSET_BIT_APPLICATION_CURSOR_KEYS)
    }

    /// Returns whether keypad application mode (`?66` / `DECKPAM`) is active.
    pub fn is_keypad_application_mode(&self) -> bool {
        self.is_decset_internal_bit_set(DECSET_BIT_APPLICATION_KEYPAD)
    }

    /// Returns whether mouse tracking (`?1000`, `?1002`, or `?1003`) is active.
    pub fn is_mouse_tracking_active(&self) -> bool {
        self.is_decset_internal_bit_set(
            DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE
                | DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT
                | DECSET_BIT_MOUSE_TRACKING_ANY_EVENT,
        )
    }

    /// Enables or disables inline DCS Sixel parsing.
    pub fn set_sixel_enabled(&mut self, enabled: bool) {
        self.sixel_enabled = enabled;
    }

    /// Returns whether inline DCS Sixel parsing is enabled.
    pub fn is_sixel_enabled(&self) -> bool {
        self.sixel_enabled
    }

    /// Returns whether reverse video (`?5`) is active.
    pub fn is_reverse_video(&self) -> bool {
        self.is_decset_internal_bit_set(DECSET_BIT_REVERSE_VIDEO)
    }

    /// Returns active SGR effect bitmask (`BOLD | DIM | ITALIC | UNDERLINE | STRIKETHROUGH`).
    pub fn current_effect_flags(&self) -> u32 {
        self.effect
            & (CHARACTER_ATTRIBUTE_BOLD
                | CHARACTER_ATTRIBUTE_DIM
                | CHARACTER_ATTRIBUTE_ITALIC
                | CHARACTER_ATTRIBUTE_UNDERLINE
                | CHARACTER_ATTRIBUTE_STRIKETHROUGH)
    }
}
