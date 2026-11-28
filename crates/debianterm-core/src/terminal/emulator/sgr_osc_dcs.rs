//! SGR colors (`CSI ... m`), OSC text/palette/clipboard parameters, and DCS (`DECRQSS`, `XTGETTCAP`, Sixel).

use crate::sixel::{SixelConfig, SixelDecoder};
use crate::terminal::colors::TerminalColors;
use crate::terminal::key_handler::get_code_from_termcap;
use crate::terminal::style::{
    CHARACTER_ATTRIBUTE_BLINK, CHARACTER_ATTRIBUTE_BOLD, CHARACTER_ATTRIBUTE_DIM,
    CHARACTER_ATTRIBUTE_INVERSE, CHARACTER_ATTRIBUTE_INVISIBLE, CHARACTER_ATTRIBUTE_ITALIC,
    CHARACTER_ATTRIBUTE_STRIKETHROUGH, CHARACTER_ATTRIBUTE_UNDERLINE, COLOR_INDEX_BACKGROUND,
    COLOR_INDEX_CURSOR, COLOR_INDEX_FOREGROUND, NUM_INDEXED_COLORS,
};

use super::{
    DECSET_BIT_APPLICATION_CURSOR_KEYS, DECSET_BIT_APPLICATION_KEYPAD, DECSET_BIT_SIXEL_SCROLLING,
    EscState, MAX_OSC_STRING_LENGTH, TerminalEmulator, TerminalOutputSink,
};

impl<O: TerminalOutputSink> TerminalEmulator<O> {
    pub(crate) fn select_graphic_rendition(&mut self) {
        let count = (self.arg_index + 1).min(self.args.len());
        if self.args[0] < 0 && count == 1 {
            self.effect = 0;
            self.fore_color = COLOR_INDEX_FOREGROUND;
            self.back_color = COLOR_INDEX_BACKGROUND;
            return;
        }
        let mut i = 0usize;
        while i < count {
            let code = self.args[i].max(0);
            match code {
                0 => {
                    self.effect = 0;
                    self.fore_color = COLOR_INDEX_FOREGROUND;
                    self.back_color = COLOR_INDEX_BACKGROUND;
                }
                1 => self.effect |= CHARACTER_ATTRIBUTE_BOLD,
                2 => self.effect |= CHARACTER_ATTRIBUTE_DIM,
                3 => self.effect |= CHARACTER_ATTRIBUTE_ITALIC,
                4 => self.effect |= CHARACTER_ATTRIBUTE_UNDERLINE,
                5 => self.effect |= CHARACTER_ATTRIBUTE_BLINK,
                7 => self.effect |= CHARACTER_ATTRIBUTE_INVERSE,
                8 => self.effect |= CHARACTER_ATTRIBUTE_INVISIBLE,
                9 => self.effect |= CHARACTER_ATTRIBUTE_STRIKETHROUGH,
                22 => self.effect &= !(CHARACTER_ATTRIBUTE_BOLD | CHARACTER_ATTRIBUTE_DIM),
                23 => self.effect &= !CHARACTER_ATTRIBUTE_ITALIC,
                24 => self.effect &= !CHARACTER_ATTRIBUTE_UNDERLINE,
                25 => self.effect &= !CHARACTER_ATTRIBUTE_BLINK,
                27 => self.effect &= !CHARACTER_ATTRIBUTE_INVERSE,
                28 => self.effect &= !CHARACTER_ATTRIBUTE_INVISIBLE,
                29 => self.effect &= !CHARACTER_ATTRIBUTE_STRIKETHROUGH,
                30..=37 => self.fore_color = (code - 30) as u32,
                38 | 48 => {
                    let is_fg = code == 38;
                    if i + 2 < count && self.args[i + 1] == 5 {
                        let c = self.args[i + 2];
                        if (0..256).contains(&c) {
                            if is_fg { self.fore_color = c as u32; } else { self.back_color = c as u32; }
                        }
                        i += 2;
                    } else if i + 4 < count && self.args[i + 1] == 2 {
                        let r = self.args[i + 2].clamp(0, 255) as u32;
                        let g = self.args[i + 3].clamp(0, 255) as u32;
                        let b = self.args[i + 4].clamp(0, 255) as u32;
                        let rgb = 0xFF00_0000 | (r << 16) | (g << 8) | b;
                        if is_fg { self.fore_color = rgb; } else { self.back_color = rgb; }
                        i += 4;
                    }
                }
                39 => self.fore_color = COLOR_INDEX_FOREGROUND,
                40..=47 => self.back_color = (code - 40) as u32,
                49 => self.back_color = COLOR_INDEX_BACKGROUND,
                90..=97 => self.fore_color = (code - 90 + 8) as u32,
                100..=107 => self.back_color = (code - 100 + 8) as u32,
                _ => {}
            }
            i += 1;
        }
    }

    pub(crate) fn do_osc(&mut self, b: u8) {
        if b == 0x07 || (self.esc_state == EscState::OscEsc && b == b'\\') {
            self.do_osc_set_text_parameters();
            self.osc_args.clear();
            self.finish_sequence();
        } else if self.esc_state == EscState::OscEsc {
            self.osc_args.push('\x1b');
            self.osc_args.push(b as char);
            self.esc_state = EscState::Osc;
            self.continue_sequence = true;
        } else if self.osc_args.len() < MAX_OSC_STRING_LENGTH {
            self.osc_args.push(b as char);
            self.continue_sequence = true;
        } else {
            self.continue_sequence = true;
        }
    }

    fn do_osc_set_text_parameters(&mut self) {
        let args = self.osc_args.clone();
        let Some((cmd_str, param)) = args.split_once(';') else {
            return;
        };
        let Ok(cmd) = cmd_str.parse::<i32>() else {
            return;
        };
        match cmd {
            0..=2 => {
                let old = std::mem::replace(&mut self.title, param.to_string());
                if old != self.title {
                    self.output.title_changed(&old, param);
                }
            }
            4 => {
                let mut parts = param.split(';');
                while let (Some(idx_s), Some(val_s)) = (parts.next(), parts.next()) {
                    if let Ok(idx) = idx_s.parse::<usize>() {
                        if idx < 256 {
                            if val_s == "?" {
                                let c = self.colors.current_colors[idx];
                                let reply = format!(
                                    "\x1b]4;{idx};rgb:{:04x}/{:04x}/{:04x}\x07",
                                    ((c >> 16) & 0xFF) * 0x101,
                                    ((c >> 8) & 0xFF) * 0x101,
                                    (c & 0xFF) * 0x101
                                );
                                self.output.write_bytes(reply.as_bytes());
                            } else {
                                self.colors.try_parse_color(idx, val_s);
                                self.output.on_colors_changed();
                            }
                        }
                    }
                }
            }
            10..=12 => {
                let idx = match cmd {
                    10 => COLOR_INDEX_FOREGROUND as usize,
                    11 => COLOR_INDEX_BACKGROUND as usize,
                    _ => COLOR_INDEX_CURSOR as usize,
                };
                if param == "?" {
                    let c = self.colors.current_colors[idx];
                    let reply = format!(
                        "\x1b]{cmd};rgb:{:04x}/{:04x}/{:04x}\x07",
                        ((c >> 16) & 0xFF) * 0x101,
                        ((c >> 8) & 0xFF) * 0x101,
                        (c & 0xFF) * 0x101
                    );
                    self.output.write_bytes(reply.as_bytes());
                } else if TerminalColors::parse(param).is_some() {
                    self.colors.try_parse_color(idx, param);
                    self.output.on_colors_changed();
                }
            }
            52 => {
                if let Some((_, payload)) = param.split_once(';') {
                    if let Some(decoded) = decode_base64_utf8(payload) {
                        self.output.copy_to_clipboard(&decoded);
                    }
                }
            }
            104 => {
                if param.is_empty() {
                    self.colors.reset();
                } else {
                    for s in param.split(';') {
                        if let Ok(idx) = s.parse::<usize>() {
                            if idx < NUM_INDEXED_COLORS {
                                self.colors.reset_index(idx);
                            }
                        }
                    }
                }
                self.output.on_colors_changed();
            }
            110 => { self.colors.reset_index(COLOR_INDEX_FOREGROUND as usize); self.output.on_colors_changed(); }
            111 => { self.colors.reset_index(COLOR_INDEX_BACKGROUND as usize); self.output.on_colors_changed(); }
            112 => { self.colors.reset_index(COLOR_INDEX_CURSOR as usize); self.output.on_colors_changed(); }
            _ => {}
        }
    }

    pub(crate) fn do_device_control(&mut self, b: u32) {
        if self.esc_state == EscState::Dcs && b == 'q' as u32 && self.sixel_enabled {
            let hdr = self.osc_args.as_str();
            let valid_sixel_header = hdr.is_empty()
                || (!hdr.starts_with("$q") && !hdr.starts_with("+q") && hdr.bytes().all(|c| c.is_ascii_digit() || c == b';'));
            if valid_sixel_header {
                let p2 = hdr.split(';').nth(1).and_then(|s| s.parse::<i32>().ok()).unwrap_or(0);
                let bg = self.colors.current_colors[COLOR_INDEX_BACKGROUND as usize];
                let cfg = if p2 == 1 { SixelConfig::transparent(bg) } else { SixelConfig::opaque(bg) };
                self.sixel_decoder = Some(SixelDecoder::new(cfg));
                self.osc_args.clear();
                self.esc_state = EscState::DcsSixel;
                self.continue_sequence = true;
                return;
            }
        }

        if (self.esc_state == EscState::DcsEsc && b == '\\' as u32) || b == 0x9C {
            let dcs = std::mem::take(&mut self.osc_args);
            if dcs == "$q\"p" {
                self.output.write_bytes(b"\x1bP1$r64;1\"p\x1b\\");
            } else if let Some(rest) = dcs.strip_prefix("+q") {
                for part in rest.split(';') {
                    if part.len() % 2 != 0 || part.is_empty() {
                        continue;
                    }
                    let mut name = String::new();
                    let mut valid_hex = true;
                    for chunk in part.as_bytes().chunks(2) {
                        if let Ok(byte) = u8::from_str_radix(std::str::from_utf8(chunk).unwrap_or(""), 16) {
                            name.push(byte as char);
                        } else {
                            valid_hex = false;
                            break;
                        }
                    }
                    if !valid_hex {
                        continue;
                    }
                    let resp = match name.as_str() {
                        "TN" | "name" => Some("xterm".to_string()),
                        "Co" | "colors" => Some("256".to_string()),
                        "RGB" => Some("8/8/8".to_string()),
                        _ => get_code_from_termcap(
                            &name,
                            self.is_decset_internal_bit_set(DECSET_BIT_APPLICATION_CURSOR_KEYS),
                            self.is_decset_internal_bit_set(DECSET_BIT_APPLICATION_KEYPAD),
                        ),
                    };
                    if let Some(val) = resp {
                        let hex: String = val.bytes().map(|by| format!("{by:02X}")).collect();
                        let reply = format!("\x1bP1+r{part}={hex}\x1b\\");
                        self.output.write_bytes(reply.as_bytes());
                    } else {
                        let reply = format!("\x1bP0+r{part}\x1b\\");
                        self.output.write_bytes(reply.as_bytes());
                    }
                }
            }
            self.finish_sequence();
        } else if self.esc_state == EscState::DcsEsc {
            self.osc_args.push('\x1b');
            if b <= 0xFF {
                self.osc_args.push(b as u8 as char);
            }
            self.esc_state = EscState::Dcs;
            self.continue_sequence = true;
        } else if b == 0x1B {
            self.esc_state = EscState::DcsEsc;
            self.continue_sequence = true;
        } else {
            if self.osc_args.len() < MAX_OSC_STRING_LENGTH && b <= 0xFF {
                self.osc_args.push(b as u8 as char);
            }
            self.continue_sequence = true;
        }
    }

    pub(crate) fn finish_sixel(&mut self) {
        let Some(dec) = self.sixel_decoder.take() else {
            return;
        };
        if !self.sixel_enabled {
            return;
        }
        let Some(mut img) = dec.finish() else {
            return;
        };
        let cell_w = self.cell_width_pixels.max(1);
        let cell_h = self.cell_height_pixels.max(1);
        let fixed_mode = self.is_decset_internal_bit_set(DECSET_BIT_SIXEL_SCROLLING);
        let start_row = if fixed_mode { 0 } else { self.cursor_row };
        let start_col = if fixed_mode { 0 } else { self.cursor_col };

        let max_display_w = ((self.columns.saturating_sub(start_col)) * cell_w).max(cell_w) as f32;
        let scale = if (img.width_px as f32) > max_display_w {
            max_display_w / (img.width_px as f32)
        } else {
            1.0
        };
        let display_w = ((img.width_px as f32) * scale).round().max(1.0) as usize;
        let display_h = ((img.height_px as f32) * scale).round().max(1.0) as usize;

        img.row_span = display_h.div_ceil(cell_h).max(1);
        img.col_span = display_w.div_ceil(cell_w).max(1);
        img.anchor_col = start_col;
        img.anchor_absolute_row = self.active_screen().base_absolute_row + start_row as i64;
        let row_span = img.row_span;
        if self.is_alternate_buffer_active() {
            self.active_screen_mut()
                .clear_sixel_images_in_external_range(start_row as i32, (start_row + row_span) as i32);
        }
        self.active_screen_mut().add_sixel_image(img);
        if !fixed_mode {
            for _ in 0..row_span {
                self.do_linefeed();
            }
            self.set_cursor_col(self.left_margin);
        }
    }
}

fn decode_base64_utf8(input: &str) -> Option<String> {
    let mut out = Vec::new();
    let mut buf = 0u32;
    let mut bits = 0u32;
    for b in input.bytes() {
        let val = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            b'=' | b'\r' | b'\n' | b' ' => continue,
            _ => return None,
        };
        buf = (buf << 6) | (val as u32);
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push(((buf >> bits) & 0xFF) as u8);
        }
    }
    String::from_utf8(out).ok()
}
