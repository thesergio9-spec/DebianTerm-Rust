//! Circular scrollback + screen terminal cell buffer and inline Sixel image store.
//!
//! Direct Safe Rust port of `TerminalBuffer.java` (`#![forbid(unsafe_code)]`), keeping
//! `base_absolute_row` and column-reflow Sixel clearing invariants intact.

use crate::sixel::SixelImage;
use crate::terminal::row::TerminalRow;
use crate::terminal::style::NORMAL;

/// Maximum retained inline Sixel graphics per buffer (oldest pruned FIFO).
pub const MAX_SIXEL_IMAGES: usize = 24;

/// Circular ring buffer holding screen lines (`0..screen_rows`) and transcript lines
/// (`-active_transcript_rows..-1`).
#[derive(Clone, Debug)]
pub struct TerminalBuffer {
    /// Logical column width.
    pub columns: usize,
    /// Total ring capacity (screen + max transcript).
    pub total_rows: usize,
    /// Visible screen rows.
    pub screen_rows: usize,
    /// Circular array of optional lines (lazy-allocated via `allocate_full_line`).
    pub lines: Vec<Option<TerminalRow>>,
    /// Number of active scrollback transcript rows above screen row 0.
    pub active_transcript_rows: usize,
    /// Ring index corresponding to external screen row 0.
    pub screen_first_row: usize,
    /// Monotonically increasing absolute document index of external screen row 0.
    pub base_absolute_row: i64,
    /// Decoded inline Sixel graphics anchored to absolute document coordinates.
    pub sixel_images: Vec<SixelImage>,
}

impl TerminalBuffer {
    /// Creates a cleared terminal buffer with `screen_rows` visible and `total_rows` capacity.
    ///
    /// ```
    /// use debianterm_core::terminal::buffer::TerminalBuffer;
    /// use debianterm_core::terminal::style::NORMAL;
    ///
    /// let mut buf = TerminalBuffer::new(80, 200, 24);
    /// buf.set_char(0, 0, 'X' as u32, NORMAL);
    /// assert_eq!(buf.get_selected_text(0, 0, 0, 0, true, false), "X");
    /// ```
    pub fn new(columns: usize, total_rows: usize, screen_rows: usize) -> Self {
        let cols = columns.max(1);
        let srows = screen_rows.max(1);
        let trows = total_rows.max(srows);
        let mut buf = Self {
            columns: cols,
            total_rows: trows,
            screen_rows: srows,
            lines: vec![None; trows],
            active_transcript_rows: 0,
            screen_first_row: 0,
            base_absolute_row: 0,
            sixel_images: Vec::new(),
        };
        buf.block_set(0, 0, cols, srows, ' ' as u32, NORMAL);
        buf
    }

    /// Maps an external row in `-active_transcript_rows .. screen_rows` to a ring index.
    #[inline]
    pub fn external_to_internal_row(&self, external_row: i32) -> usize {
        let mut internal = self.screen_first_row as i64 + external_row as i64;
        let t = self.total_rows as i64;
        if internal >= t {
            internal -= t;
        } else if internal < 0 {
            internal += t;
        }
        internal.rem_euclid(t) as usize
    }

    /// Returns a reference to an external row if allocated.
    #[inline]
    pub fn line_at_external(&self, external_row: i32) -> Option<&TerminalRow> {
        let idx = self.external_to_internal_row(external_row);
        self.lines.get(idx).and_then(|o| o.as_ref())
    }

    /// Returns a mutable reference to an external row, allocating if empty.
    #[inline]
    pub fn allocate_full_line(&mut self, external_row: i32) -> &mut TerminalRow {
        let idx = self.external_to_internal_row(external_row);
        let cols = self.columns;
        self.lines[idx].get_or_insert_with(|| TerminalRow::new(cols, NORMAL))
    }

    /// Returns the number of active rows (transcript + screen).
    #[inline]
    pub fn active_rows(&self) -> usize {
        self.active_transcript_rows + self.screen_rows
    }

    /// Returns wrap flag for an external row.
    #[inline]
    pub fn get_line_wrap(&self, row: i32) -> bool {
        self.line_at_external(row).map(|r| r.line_wrap).unwrap_or(false)
    }

    /// Marks `row` as wrapping onto the next line.
    #[inline]
    pub fn set_line_wrap(&mut self, row: i32) {
        self.allocate_full_line(row).line_wrap = true;
    }

    /// Clears wrap flag on `row`.
    #[inline]
    pub fn clear_line_wrap(&mut self, row: i32) {
        let idx = self.external_to_internal_row(row);
        if let Some(r) = self.lines[idx].as_mut() {
            r.line_wrap = false;
        }
    }

    /// Writes `code_point` and `style` at `(column, external_row)`.
    #[inline]
    pub fn set_char(&mut self, column: usize, row: i32, code_point: u32, style: u64) {
        if (row as usize) >= self.screen_rows || column >= self.columns {
            return;
        }
        self.allocate_full_line(row).set_char(column, code_point, style);
    }

    /// Reads 64-bit style word at `(external_row, column)` or `NORMAL`.
    #[inline]
    pub fn get_style_at(&self, external_row: i32, column: usize) -> u64 {
        self.line_at_external(external_row)
            .map(|r| r.get_style(column))
            .unwrap_or(NORMAL)
    }

    /// Scrolls lines within `[top_margin, bottom_margin)` up by 1 line (moving top into scrollback
    /// if `top_margin == 0` and `bottom_margin == screen_rows`).
    pub fn scroll_down_one_line(&mut self, top_margin: usize, bottom_margin: usize, style: u64) {
        if top_margin > 0 || bottom_margin < self.screen_rows {
            // Scroll within sub-margins: move lines `[top_margin+1..bottom_margin)` up to `top_margin`.
            self.block_copy(0, top_margin as i32 + 1, self.columns, bottom_margin - top_margin - 1, 0, top_margin as i32);
            self.block_set(0, bottom_margin as i32 - 1, self.columns, 1, ' ' as u32, style);
            return;
        }

        // Full screen scroll: advance ring pointer and track absolute base row.
        self.base_absolute_row += 1;
        let outgoing_screen_row = self.external_to_internal_row(self.screen_rows as i32);
        let cols = self.columns;
        let slot = self.lines[outgoing_screen_row].get_or_insert_with(|| TerminalRow::new(cols, style));
        slot.clear(style);
        slot.line_wrap = false;

        self.screen_first_row = (self.screen_first_row + 1) % self.total_rows;
        if self.active_transcript_rows < self.total_rows - self.screen_rows {
            self.active_transcript_rows += 1;
        }

        // Prune Sixels scrolled past the oldest active transcript row.
        let min_abs = self.base_absolute_row - self.active_transcript_rows as i64;
        self.sixel_images.retain(|img| img.anchor_absolute_row + img.row_span as i64 > min_abs);
    }

    /// Copies a rectangle of cells `(sx, sy, w, h)` to `(dx, dy)`.
    pub fn block_copy(&mut self, sx: usize, sy: i32, w: usize, h: usize, dx: usize, dy: i32) {
        if w == 0 || h == 0 || (sx == dx && sy == dy) {
            return;
        }
        let copying_up = sy > dy;
        for i in 0..h {
            let offset = if copying_up { i } else { h - 1 - i };
            let src_ext = sy + offset as i32;
            let dst_ext = dy + offset as i32;
            let src_idx = self.external_to_internal_row(src_ext);
            let dst_idx = self.external_to_internal_row(dst_ext);
            if src_idx == dst_idx {
                if let Some(src_clone) = self.lines[src_idx].clone() {
                    let dst = self.allocate_full_line(dst_ext);
                    dst.copy_interval(&src_clone, sx, sx + w, dx);
                }
            } else {
                let src_opt = self.lines[src_idx].clone();
                if let Some(src_row) = src_opt {
                    let dst = self.allocate_full_line(dst_ext);
                    dst.copy_interval(&src_row, sx, sx + w, dx);
                }
            }
        }
    }

    /// Fills a rectangle `(sx, sy, w, h)` with code point `val` and `style`.
    pub fn block_set(&mut self, sx: usize, sy: i32, w: usize, h: usize, val: u32, style: u64) {
        if sx + w > self.columns || sy < 0 || (sy as usize) + h > self.screen_rows {
            return;
        }
        let clearing_full_row = sx == 0 && w == self.columns && val == ' ' as u32;
        let clear_wrap = val == ' ' as u32 && sx + w == self.columns;
        for row_off in 0..h {
            let ext_row = sy + row_off as i32;
            let row = self.allocate_full_line(ext_row);
            if clearing_full_row {
                row.clear(style);
            } else {
                for col in sx..sx + w {
                    row.set_char(col, val, style);
                }
                if clear_wrap {
                    row.line_wrap = false;
                }
            }
        }
    }

    /// Applies or toggles character attribute bits over a rectangular or linear span (`DECCARA`/`DECRARA`).
    #[allow(clippy::too_many_arguments)]
    pub fn set_or_clear_effect(
        &mut self,
        bits: u32,
        set_or_clear: bool,
        reverse: bool,
        rectangular: bool,
        left_margin: usize,
        right_margin: usize,
        top: i32,
        left: usize,
        bottom: i32,
        right: usize,
    ) {
        for y in top..bottom {
            let line_left = if y == top || rectangular { left } else { left_margin };
            let line_right = if y == bottom - 1 || rectangular { right } else { right_margin };
            let row = self.allocate_full_line(y);
            for x in line_left..line_right.min(row.columns) {
                let s = row.styles[x];
                let fg = crate::terminal::style::decode_fore_color(s) as u32;
                let bg = crate::terminal::style::decode_back_color(s) as u32;
                let mut effect = crate::terminal::style::decode_effect(s);
                if reverse {
                    effect ^= bits;
                } else if set_or_clear {
                    effect |= bits;
                } else {
                    effect &= !bits;
                }
                row.styles[x] = crate::terminal::style::encode(fg, bg, effect);
            }
        }
    }

    /// Returns lowest external screen row `0..screen_rows` that contains a non-blank cell.
    pub fn get_lowest_non_empty_screen_row(&self) -> usize {
        for r in (0..self.screen_rows).rev() {
            if let Some(line) = self.line_at_external(r as i32) {
                if !line.is_blank() {
                    return r;
                }
            }
        }
        0
    }

    /// Clears all transcript scrollback rows and transcript Sixel images.
    pub fn clear_transcript(&mut self) {
        if self.screen_first_row < self.active_transcript_rows {
            let first_clear_start = self.total_rows + self.screen_first_row - self.active_transcript_rows;
            for item in &mut self.lines[first_clear_start..self.total_rows] {
                *item = None;
            }
            for item in &mut self.lines[0..self.screen_first_row] {
                *item = None;
            }
        } else {
            let start = self.screen_first_row - self.active_transcript_rows;
            for item in &mut self.lines[start..self.screen_first_row] {
                *item = None;
            }
        }
        self.active_transcript_rows = 0;
        self.clear_transcript_sixel_images();
    }

    /// Extracts selected text matching `TerminalBuffer.getSelectedText`.
    pub fn get_selected_text(
        &self,
        sel_x1: i32,
        sel_y1: i32,
        sel_x2: i32,
        sel_y2: i32,
        join_back_lines: bool,
        join_full_lines: bool,
    ) -> String {
        let mut builder = String::new();
        let y1 = sel_y1.max(-(self.active_transcript_rows as i32));
        let y2 = sel_y2.min(self.screen_rows as i32 - 1);
        let cols = self.columns;

        for row in y1..=y2 {
            let x1 = if row == y1 { (sel_x1.max(0) as usize).min(cols) } else { 0 };
            let mut x2 = if row == y2 { ((sel_x2.max(0) as usize) + 1).min(cols) } else { cols };
            let row_line_wrap = self.get_line_wrap(row);
            let mut effective_line_wrap = row_line_wrap;
            let mut last_printing_idx: Option<usize> = None;
            let mut start_idx = 0usize;
            let mut end_idx = 0usize;

            if let Some(line) = self.line_at_external(row) {
                if x2 > x1 && x2 < cols && line.wide_display_character_starting_at(x2 - 1) {
                    x2 = (x2 + 1).min(cols);
                }
                start_idx = if x1 < cols { line.find_start_of_column(x1) } else { line.space_used };
                end_idx = if x2 < cols { line.find_start_of_column(x2) } else { line.space_used };
                if end_idx == start_idx && x2 < cols {
                    end_idx = if x2 + 1 < cols { line.find_start_of_column(x2 + 1) } else { line.space_used };
                }
                let mut last_non_ws: Option<usize> = None;
                for (idx, &c) in line.text[start_idx..end_idx].iter().enumerate() {
                    if !is_horizontal_space(c) {
                        last_non_ws = Some(start_idx + idx);
                    }
                }
                if row_line_wrap && x2 == cols && row < y2 && join_back_lines {
                    if let Some(non_ws) = last_non_ws {
                        if end_idx.saturating_sub(1).saturating_sub(non_ws) <= 1 {
                            last_printing_idx = end_idx.checked_sub(1);
                        } else {
                            last_printing_idx = Some(non_ws);
                            effective_line_wrap = false;
                        }
                    } else {
                        effective_line_wrap = false;
                    }
                } else {
                    last_printing_idx = last_non_ws;
                }
                if let Some(last) = last_printing_idx {
                    if last >= start_idx {
                        builder.extend(&line.text[start_idx..=last]);
                    }
                }
            }

            let line_fills_width = end_idx > start_idx && last_printing_idx == Some(end_idx - 1);
            if (!join_back_lines || !effective_line_wrap)
                && (!join_full_lines || !line_fills_width)
                && row < y2
                && row < self.screen_rows as i32 - 1
            {
                builder.push('\n');
            }
        }
        builder
    }

    /// Returns full transcript + screen text joining wrapped lines.
    pub fn get_transcript_text_with_full_lines_joined(&self) -> String {
        self.get_selected_text(
            0,
            -(self.active_transcript_rows as i32),
            self.columns as i32,
            self.screen_rows as i32,
            true,
            true,
        )
        .trim()
        .to_string()
    }

    /// Adds a decoded inline Sixel graphic, keeping at most `MAX_SIXEL_IMAGES`.
    pub fn add_sixel_image(&mut self, img: SixelImage) {
        self.sixel_images.push(img);
        if self.sixel_images.len() > MAX_SIXEL_IMAGES {
            let excess = self.sixel_images.len() - MAX_SIXEL_IMAGES;
            self.sixel_images.drain(0..excess);
        }
    }

    /// Removes Sixel images overlapping `[start_ext, end_ext_excl)`.
    pub fn clear_sixel_images_in_external_range(&mut self, start_ext: i32, end_ext_excl: i32) {
        let base = self.base_absolute_row;
        let abs_start = base + start_ext as i64;
        let abs_end = base + end_ext_excl as i64;
        self.sixel_images.retain(|img| {
            let img_end = img.anchor_absolute_row + img.row_span as i64;
            img.anchor_absolute_row >= abs_end || img_end <= abs_start
        });
    }

    /// Removes Sixel images anchored strictly above current external row 0.
    pub fn clear_transcript_sixel_images(&mut self) {
        let base = self.base_absolute_row;
        self.sixel_images.retain(|img| img.anchor_absolute_row + img.row_span as i64 > base);
    }

    /// Removes all Sixel images (used on buffer reset and column-count reflow).
    pub fn clear_all_sixel_images(&mut self) {
        self.sixel_images.clear();
    }
}

#[inline]
fn is_horizontal_space(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\u{00A0}' | '\u{2000}'..='\u{200B}' | '\u{202F}' | '\u{205F}' | '\u{3000}')
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn selection_ending_on_wide_char_leading_cell_includes_wide_char() {
        let mut buf = TerminalBuffer::new(20, 40, 10);
        for (i, ch) in "hi: ".chars().enumerate() {
            buf.set_char(i, 0, ch as u32, NORMAL);
        }
        buf.set_char(4, 0, '🐧' as u32, NORMAL);
        assert_eq!(buf.get_selected_text(0, 0, 4, 0, true, false), "hi: 🐧");
        assert_eq!(buf.get_selected_text(0, 0, 5, 0, true, false), "hi: 🐧");
        assert_eq!(buf.get_selected_text(4, 0, 4, 0, true, false), "🐧");
    }
}
