//! Mutable single row of terminal characters, combining marks, and 64-bit styles.
//!
//! Replaces `TerminalRow.java` while fixing `BUG-P2-01` (unbounded `while(true)` loop
//! in `findStartOfColumn`) and `BUG-P2-02` (signed `i16 mSpaceUsed` integer wraparound).

use crate::terminal::wcwidth::wcwidth;

/// Maximum combining code points stored on a single cell (matches Termux `TerminalRow`).
pub const MAX_COMBINING_CHARACTERS_PER_COLUMN: usize = 15;

/// One horizontal row of terminal cells (`columns` wide).
#[derive(Clone, Debug)]
pub struct TerminalRow {
    /// Width of the row in logical terminal columns.
    pub columns: usize,
    /// Flat sequence of Unicode scalar values (`char`), including combining marks.
    pub text: Vec<char>,
    /// Number of valid `char`s currently occupied in `text` (stored as `usize`, fixing `BUG-P2-02`).
    pub space_used: usize,
    /// Whether this row wrapped onto the following row automatically.
    pub line_wrap: bool,
    /// Per-column 64-bit packed [`crate::terminal::style`] values (`len == columns`).
    pub styles: Vec<u64>,
    /// Whether this row contains any non-ASCII (`> 0x7F`) or combining characters.
    pub has_non_ascii: bool,
}

impl TerminalRow {
    /// Allocates and clears a new row of `columns` spaces with `style`.
    ///
    /// ```
    /// use debianterm_core::terminal::row::TerminalRow;
    /// use debianterm_core::terminal::style::NORMAL;
    ///
    /// let mut row = TerminalRow::new(10, NORMAL);
    /// row.set_char(0, 'A' as u32, NORMAL);
    /// assert_eq!(row.find_start_of_column(1), 1);
    /// ```
    pub fn new(columns: usize, style: u64) -> Self {
        let cols = columns.max(1);
        Self {
            columns: cols,
            text: vec![' '; cols],
            space_used: cols,
            line_wrap: false,
            styles: vec![style; cols],
            has_non_ascii: false,
        }
    }

    /// Clears every column in the row to `' '` with `style`.
    pub fn clear(&mut self, style: u64) {
        self.text.clear();
        self.text.resize(self.columns, ' ');
        self.space_used = self.columns;
        self.line_wrap = false;
        self.has_non_ascii = false;
        self.styles.fill(style);
    }

    /// Returns the `u64` style word at logical column `column`.
    #[inline]
    pub fn get_style(&self, column: usize) -> u64 {
        self.styles.get(column).copied().unwrap_or(0)
    }

    /// Returns `true` when every cell in this row is a blank ASCII space (`' '`) with no combining marks.
    pub fn is_blank(&self) -> bool {
        if self.space_used != self.columns || self.has_non_ascii {
            if self.text[..self.space_used].iter().any(|&c| c != ' ') {
                return false;
            }
            return true;
        }
        self.text[..self.space_used].iter().all(|&c| c == ' ')
    }

    /// Finds the index in `self.text` where logical `column` starts, bounded cleanly (`BUG-P2-01`).
    ///
    /// If `column` lands on the trailing half of a wide (width-2) character, returns the index
    /// of that wide character's base scalar.
    #[inline]
    pub fn find_start_of_column(&self, column: usize) -> usize {
        if column >= self.columns {
            return self.space_used;
        }
        if !self.has_non_ascii {
            return column.min(self.space_used);
        }
        let mut current_col = 0usize;
        let limit = self.space_used.min(self.text.len());
        for (idx, &ch) in self.text[..limit].iter().enumerate() {
            let wc = wcwidth(ch as u32);
            if wc > 0 {
                if current_col == column || current_col + wc > column {
                    return idx;
                }
                current_col += wc;
            }
        }
        limit
    }

    /// Returns `(start_idx, is_second_half_of_wide, end_idx)` for `column`.
    fn column_span(&self, column: usize) -> (usize, bool, usize) {
        let limit = self.space_used.min(self.text.len());
        if !self.has_non_ascii {
            let idx = column.min(limit);
            let end = (idx + 1).min(limit);
            return (idx, false, end);
        }
        let mut current_col = 0usize;
        let mut i = 0usize;
        while i < limit {
            let ch = self.text[i];
            let wc = wcwidth(ch as u32);
            if wc > 0 {
                if current_col == column || current_col + wc > column {
                    let is_second_half = current_col < column;
                    let mut end = i + 1;
                    while end < limit && wcwidth(self.text[end] as u32) == 0 {
                        end += 1;
                    }
                    return (i, is_second_half, end);
                }
                current_col += wc;
            }
            i += 1;
        }
        (limit, false, limit)
    }

    /// Returns whether `column` is the left (leading) column of a wide (width-2) character.
    pub fn wide_display_character_starting_at(&self, column: usize) -> bool {
        if !self.has_non_ascii || column >= self.columns {
            return false;
        }
        let (idx, second_half, _) = self.column_span(column);
        !second_half && idx < self.space_used && wcwidth(self.text[idx] as u32) == 2
    }

    /// Sets `code_point` and `style` at logical `column_to_set`, preserving wide-cell & combining invariants.
    pub fn set_char(&mut self, column_to_set: usize, code_point: u32, style: u64) {
        if column_to_set >= self.columns {
            return;
        }
        self.styles[column_to_set] = style;

        let ch = char::from_u32(code_point).unwrap_or('\u{FFFD}');
        let new_width = wcwidth(ch as u32);
        if code_point > 0x7F || new_width == 0 {
            self.has_non_ascii = true;
        }

        // Fast path: overwrite ASCII width-1 scalar on an ASCII-only row.
        if !self.has_non_ascii && new_width == 1 && column_to_set < self.space_used {
            self.text[column_to_set] = ch;
            return;
        }

        let (start_idx, is_second_half, end_idx) = self.column_span(column_to_set);

        if new_width == 0 {
            // Combining character attaches to this cell up to MAX_COMBINING_CHARACTERS_PER_COLUMN.
            let combining_existing = end_idx.saturating_sub(start_idx + 1);
            if combining_existing < MAX_COMBINING_CHARACTERS_PER_COLUMN {
                self.text.insert(end_idx, ch);
                self.space_used += 1;
                self.has_non_ascii = true;
            }
            return;
        }

        if is_second_half {
            // Overwriting the right half of a wide char turns its left half into ' '.
            if new_width == 1 || column_to_set + 1 >= self.columns {
                self.replace_span(start_idx, end_idx, &[' ', ch]);
            } else {
                // new_width == 2 starting on second half of left wide char and eating col+1:
                let (_, _, next_end) = self.column_span(column_to_set + 1);
                let next_base = self.text.get(end_idx).copied().unwrap_or(' ');
                if wcwidth(next_base as u32) == 2 {
                    self.replace_span(start_idx, next_end, &[' ', ch, ' ']);
                } else {
                    self.replace_span(start_idx, next_end, &[' ', ch]);
                }
            }
            return;
        }

        let old_width = self
            .text
            .get(start_idx)
            .map(|&c| wcwidth(c as u32).max(1))
            .unwrap_or(1);

        match (old_width, new_width) {
            (1, 1) | (2, 2) => {
                self.replace_span(start_idx, end_idx, &[ch]);
            }
            (2, 1) => {
                self.replace_span(start_idx, end_idx, &[ch, ' ']);
            }
            (1, 2) => {
                if column_to_set + 1 >= self.columns {
                    self.replace_span(start_idx, end_idx, &[ch]);
                } else {
                    let (next_start, _, next_end) = self.column_span(column_to_set + 1);
                    let next_is_wide = self
                        .text
                        .get(next_start)
                        .map(|&c| wcwidth(c as u32) == 2)
                        .unwrap_or(false);
                    if next_is_wide {
                        self.replace_span(start_idx, next_end, &[ch, ' ']);
                    } else {
                        self.replace_span(start_idx, next_end, &[ch]);
                    }
                }
            }
            _ => {
                self.replace_span(start_idx, end_idx, &[ch]);
            }
        }
    }

    fn replace_span(&mut self, start: usize, end: usize, replacement: &[char]) {
        let s = start.min(self.space_used);
        let e = end.min(self.space_used).max(s);
        let old_len = e - s;
        self.text.splice(s..e, replacement.iter().copied());
        self.space_used = self.space_used - old_len + replacement.len();
    }

    /// Copies columns `[source_x1..source_x2)` from `src` into `self` starting at `dest_x`.
    pub fn copy_interval(
        &mut self,
        src: &TerminalRow,
        source_x1: usize,
        source_x2: usize,
        dest_x: usize,
    ) {
        if source_x1 >= source_x2 || source_x2 > src.columns {
            return;
        }
        let mut sx = source_x1;
        let mut dx = dest_x;
        while sx < source_x2 && dx < self.columns {
            let (s_idx, second_half, s_end) = src.column_span(sx);
            let style = src.get_style(sx);
            if second_half {
                self.set_char(dx, ' ' as u32, style);
                sx += 1;
                dx += 1;
                continue;
            }
            let base = src.text.get(s_idx).copied().unwrap_or(' ');
            let w = wcwidth(base as u32).max(1);
            if w == 2 && (sx + 2 > source_x2 || dx + 2 > self.columns) {
                self.set_char(dx, ' ' as u32, style);
                sx += 1;
                dx += 1;
                continue;
            }
            self.set_char(dx, base as u32, style);
            for &comb in &src.text[(s_idx + 1).min(s_end)..s_end] {
                self.set_char(dx, comb as u32, style);
            }
            if w == 2 && dx + 1 < self.columns {
                self.styles[dx + 1] = style;
            }
            sx += w;
            dx += w;
        }
    }

    /// Returns the plain text slice of this row (`self.text[..self.space_used]`).
    pub fn slice_str(&self) -> &[char] {
        let end = self.space_used.min(self.text.len());
        &self.text[..end]
    }

    /// Bulk-writes a printable ASCII run `[col..col+ascii.len()]` without per-cell `wcwidth` dispatch.
    /// Returns `false` if the row currently contains wide/combining non-ASCII chars.
    #[inline]
    pub fn try_set_ascii_run(&mut self, col: usize, ascii: &[u8], style: u64) -> bool {
        let n = ascii.len();
        if self.has_non_ascii || col + n > self.columns || col + n > self.space_used {
            return false;
        }
        for (dst, &b) in self.text[col..col + n].iter_mut().zip(ascii) {
            *dst = b as char;
        }
        self.styles[col..col + n].fill(style);
        true
    }
}
