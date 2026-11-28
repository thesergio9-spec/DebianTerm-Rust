//! Terminal screen resize and wrapped-line reflow implementation for [`TerminalBuffer`].

use crate::terminal::buffer::TerminalBuffer;
use crate::terminal::row::TerminalRow;
use crate::terminal::wcwidth::wcwidth;

impl TerminalBuffer {
    /// Resizes screen and optionally reflows lines when `new_columns != self.columns`.
    #[allow(clippy::too_many_arguments)]
    pub fn resize(
        &mut self,
        new_columns: usize,
        new_rows: usize,
        new_total_rows: usize,
        cursor: &mut [usize; 2],
        current_style: u64,
        alt_screen: bool,
        anchor_external_row: Option<&mut i32>,
    ) {
        let new_cols = new_columns.max(1);
        let new_srows = new_rows.max(1);
        let new_trows = new_total_rows.max(new_srows);

        if new_cols == self.columns && new_srows <= self.total_rows {
            self.resize_rows_only(
                new_srows,
                new_trows,
                cursor,
                current_style,
                alt_screen,
                anchor_external_row,
            );
            return;
        }

        self.clear_all_sixel_images();
        self.base_absolute_row = 0;

        if alt_screen {
            let mut next = TerminalBuffer::new(new_cols, new_trows, new_srows);
            let copy_rows = self.screen_rows.min(new_srows);
            let copy_cols = self.columns.min(new_cols);
            for r in 0..copy_rows {
                if let Some(src) = self.line_at_external(r as i32) {
                    next.allocate_full_line(r as i32)
                        .copy_interval(src, 0, copy_cols, 0);
                }
            }
            *self = next;
            cursor[0] = cursor[0].min(new_cols - 1);
            cursor[1] = cursor[1].min(new_srows - 1);
            if let Some(anc) = anchor_external_row {
                *anc = 0;
            }
            return;
        }

        self.reflow_columns(
            new_cols,
            new_srows,
            new_trows,
            cursor,
            current_style,
            anchor_external_row,
        );
    }

    fn resize_rows_only(
        &mut self,
        new_srows: usize,
        new_trows: usize,
        cursor: &mut [usize; 2],
        current_style: u64,
        alt_screen: bool,
        anchor_external_row: Option<&mut i32>,
    ) {
        let mut shift_down = self.screen_rows as i32 - new_srows as i32;
        if shift_down > 0 && (shift_down as usize) < self.screen_rows {
            for r in (1..self.screen_rows).rev() {
                if cursor[1] >= r {
                    break;
                }
                let blank = self
                    .line_at_external(r as i32)
                    .map(|l| l.is_blank())
                    .unwrap_or(true);
                if blank {
                    shift_down -= 1;
                    if shift_down == 0 {
                        break;
                    }
                }
            }
        } else if shift_down < 0 {
            let actual_shift = shift_down.max(-(self.active_transcript_rows as i32));
            if shift_down != actual_shift {
                let extra = (actual_shift - shift_down) as usize;
                for i in 0..extra {
                    let ring = (self.screen_first_row + self.screen_rows + i) % self.total_rows;
                    let cols = self.columns;
                    let slot = self.lines[ring]
                        .get_or_insert_with(|| TerminalRow::new(cols, current_style));
                    slot.clear(current_style);
                }
                shift_down = actual_shift;
            }
        }

        let total = self.total_rows as i32;
        self.screen_first_row =
            (self.screen_first_row as i32 + shift_down).rem_euclid(total) as usize;
        self.total_rows = new_trows;
        self.active_transcript_rows = if alt_screen {
            0
        } else {
            (self.active_transcript_rows as i32 + shift_down).max(0) as usize
        };
        if !alt_screen {
            self.base_absolute_row += shift_down as i64;
        }
        if let Some(anc) = anchor_external_row {
            *anc = if alt_screen {
                0
            } else {
                (*anc - shift_down)
                    .clamp(-(self.active_transcript_rows as i32), new_srows as i32 - 1)
            };
        }
        cursor[1] = (cursor[1] as i32 - shift_down).clamp(0, new_srows as i32 - 1) as usize;
        self.screen_rows = new_srows;
    }

    fn reflow_columns(
        &mut self,
        new_cols: usize,
        new_srows: usize,
        new_trows: usize,
        cursor: &mut [usize; 2],
        current_style: u64,
        anchor_external_row: Option<&mut i32>,
    ) {
        let mut next = TerminalBuffer::new(new_cols, new_trows, new_srows);
        let mut current_out_row: i32 = 0;
        let mut current_out_col: usize = 0;
        let mut skipped_blank_lines: usize = 0;

        let old_cursor_row = cursor[1] as i32;
        let old_cursor_col = cursor[0];
        let mut new_cursor_row: i32 = -1;
        let mut new_cursor_col: i32 = -1;
        let mut new_cursor_placed = false;

        let old_anchor_row = anchor_external_row.as_deref().copied().unwrap_or(0);
        let mut new_anchor_row: i32 = 0;
        let mut anchor_placed = anchor_external_row.is_none();

        let start_ext = -(self.active_transcript_rows as i32);
        let old_screen_rows = self.screen_rows as i32;
        for external_old_row in start_ext..old_screen_rows {
            let cursor_at_this_row = external_old_row == old_cursor_row;
            let anchor_at_this_row = !anchor_placed && external_old_row >= old_anchor_row;
            let old_opt = self.line_at_external(external_old_row);
            let is_blank = old_opt.map(|l| l.is_blank()).unwrap_or(true);

            if !anchor_at_this_row
                && (old_opt.is_none() || (!(!new_cursor_placed && cursor_at_this_row) && is_blank))
            {
                skipped_blank_lines += 1;
                continue;
            } else if skipped_blank_lines > 0 {
                for _ in 0..skipped_blank_lines {
                    advance_reflow_row(
                        &mut next,
                        new_srows,
                        current_style,
                        &mut current_out_row,
                        &mut current_out_col,
                        &mut new_cursor_row,
                        &mut new_anchor_row,
                        new_cursor_placed,
                        anchor_placed,
                    );
                }
                skipped_blank_lines = 0;
            }

            if anchor_at_this_row {
                new_anchor_row = current_out_row;
                anchor_placed = true;
            }

            let old_line = old_opt
                .cloned()
                .unwrap_or_else(|| TerminalRow::new(self.columns, current_style));
            let s_used = old_line.space_used.min(old_line.text.len());
            let mut last_non_space_idx = 0usize;
            let mut just_to_cursor = false;
            if cursor_at_this_row || old_line.line_wrap {
                last_non_space_idx = s_used;
                if cursor_at_this_row {
                    just_to_cursor = true;
                }
            } else {
                for (idx, &ch) in old_line.text[..s_used].iter().enumerate() {
                    if ch != ' ' {
                        last_non_space_idx = idx + 1;
                    }
                }
            }

            let mut current_old_col = 0usize;
            let mut style_at_col = 0u64;
            for &ch in &old_line.text[..last_non_space_idx] {
                let w = wcwidth(ch as u32);
                if w > 0 {
                    style_at_col = old_line.get_style(current_old_col);
                }
                if current_out_col + w > new_cols {
                    next.set_line_wrap(current_out_row);
                    advance_reflow_row(
                        &mut next,
                        new_srows,
                        current_style,
                        &mut current_out_row,
                        &mut current_out_col,
                        &mut new_cursor_row,
                        &mut new_anchor_row,
                        new_cursor_placed,
                        anchor_placed,
                    );
                }
                let offset = usize::from(w == 0 && current_out_col > 0);
                let out_col = current_out_col - offset;
                next.set_char(out_col, current_out_row, ch as u32, style_at_col);
                if w > 0 {
                    if external_old_row == old_cursor_row && current_old_col == old_cursor_col {
                        new_cursor_col = current_out_col as i32;
                        new_cursor_row = current_out_row;
                        new_cursor_placed = true;
                    }
                    current_old_col += w;
                    current_out_col += w;
                    if just_to_cursor && new_cursor_placed {
                        break;
                    }
                }
            }

            if external_old_row != (old_screen_rows - 1) && !old_line.line_wrap {
                advance_reflow_row(
                    &mut next,
                    new_srows,
                    current_style,
                    &mut current_out_row,
                    &mut current_out_col,
                    &mut new_cursor_row,
                    &mut new_anchor_row,
                    new_cursor_placed,
                    anchor_placed,
                );
            }
        }

        if new_cursor_col < 0 || new_cursor_row < 0 {
            cursor[0] = 0;
            cursor[1] = 0;
        } else {
            cursor[0] = (new_cursor_col as usize).min(new_cols - 1);
            cursor[1] = (new_cursor_row as usize).min(new_srows - 1);
        }
        if let Some(anc) = anchor_external_row {
            *anc = if anchor_placed {
                new_anchor_row.clamp(-(next.active_transcript_rows as i32), new_srows as i32 - 1)
            } else {
                0
            };
        }
        *self = next;
    }
}

#[allow(clippy::too_many_arguments)]
fn advance_reflow_row(
    buf: &mut TerminalBuffer,
    new_srows: usize,
    current_style: u64,
    out_row: &mut i32,
    out_col: &mut usize,
    cur_row: &mut i32,
    anc_row: &mut i32,
    cursor_placed: bool,
    anchor_placed: bool,
) {
    if *out_row == new_srows as i32 - 1 {
        if cursor_placed {
            *cur_row -= 1;
        }
        if anchor_placed {
            *anc_row -= 1;
        }
        buf.scroll_down_one_line(0, new_srows, current_style);
    } else {
        *out_row += 1;
    }
    *out_col = 0;
}
