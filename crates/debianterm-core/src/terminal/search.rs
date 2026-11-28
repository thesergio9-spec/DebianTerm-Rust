//! Scrollback & screen substring search (`TerminalSearch`).
//!
//! Direct port of `com.debianchroot.term.TerminalSearch`, bounded at `MAX_SEARCH_MATCHES = 2000`.
//! Stage 3 optimization avoids intermediate per-row `String` allocations when pre-filtering.

use crate::terminal::buffer::TerminalBuffer;
use crate::terminal::wcwidth::wcwidth;

/// Hard cap on returned search matches per query to protect mobile RAM and frame budgets.
pub const MAX_SEARCH_MATCHES: usize = 2000;

/// Single search hit in absolute document and external screen/transcript coordinates.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SearchMatch {
    /// Monotonic document row coordinate (`base_absolute_row + external_row`).
    pub absolute_row: i64,
    /// Relative external row (`-active_transcript_rows..screen_rows`).
    pub external_row: i32,
    /// Inclusive 0-based start terminal column.
    pub start_col: usize,
    /// Exclusive end terminal column.
    pub end_col: usize,
    /// Matched line text trimmed of trailing blank cells.
    pub line_text: String,
}

/// Stateless terminal text searcher across transcript and active screen rows.
pub struct TerminalSearch;

impl TerminalSearch {
    /// Searches `buffer` for all occurrences of `query` from top of transcript to bottom of screen.
    ///
    /// ```
    /// use debianterm_core::terminal::buffer::TerminalBuffer;
    /// use debianterm_core::terminal::search::TerminalSearch;
    /// use debianterm_core::terminal::style::NORMAL;
    ///
    /// let mut buf = TerminalBuffer::new(40, 100, 10);
    /// for (i, ch) in "ERROR: disk full".chars().enumerate() {
    ///     buf.set_char(i + 2, 0, ch as u32, NORMAL);
    /// }
    /// let hits = TerminalSearch::search(&buf, "error", false);
    /// assert_eq!(hits.len(), 1);
    /// assert_eq!(hits[0].start_col, 2);
    /// assert_eq!(hits[0].end_col, 7);
    /// ```
    pub fn search(buffer: &TerminalBuffer, query: &str, case_sensitive: bool) -> Vec<SearchMatch> {
        if query.is_empty() {
            return Vec::new();
        }
        let needle = if case_sensitive {
            query.to_string()
        } else {
            query.to_lowercase()
        };
        if needle.is_empty() {
            return Vec::new();
        }

        let needle_chars: Vec<char> = needle.chars().collect();
        let query_is_ascii = query.is_ascii();
        let active_transcript = buffer.active_transcript_rows as i32;
        let screen_rows = buffer.screen_rows as i32;
        let cols = buffer.columns as i32;
        let base_abs = buffer.base_absolute_row;

        let mut matches = Vec::new();
        for ext_row in -active_transcript..screen_rows {
            if matches.len() >= MAX_SEARCH_MATCHES {
                break;
            }
            let Some(line) = buffer.line_at_external(ext_row) else {
                continue;
            };
            let slice = line.slice_str();
            if slice.len() < needle_chars.len() {
                continue;
            }
            if !query_is_ascii && !line.has_non_ascii {
                continue;
            }
            // Zero-allocation ASCII pre-filter avoids building String haystacks for non-matching rows.
            if query_is_ascii {
                let candidate = if case_sensitive {
                    find_char_subslice(slice, &needle_chars).is_some()
                } else {
                    contains_ascii_ci(slice, &needle_chars)
                };
                if !candidate {
                    continue;
                }
            } else if slice.iter().all(|&c| c == ' ') {
                continue;
            }

            let raw_text = buffer.get_selected_text(0, ext_row, cols - 1, ext_row, false, false);
            if raw_text.is_empty() {
                continue;
            }

            let raw_chars: Vec<char> = raw_text.chars().collect();
            let hay_chars: Vec<char> = if case_sensitive {
                raw_chars.clone()
            } else {
                raw_text.to_lowercase().chars().collect()
            };
            if hay_chars.len() < needle_chars.len() {
                continue;
            }

            let mut from_idx = 0usize;
            while from_idx + needle_chars.len() <= hay_chars.len() {
                if let Some(pos) = find_char_subslice(&hay_chars[from_idx..], &needle_chars) {
                    let hit = from_idx + pos;
                    let start_col = char_index_to_column(&raw_chars, hit);
                    let mut end_col = char_index_to_column(&raw_chars, hit + needle_chars.len());
                    if end_col <= start_col {
                        end_col = start_col + 1;
                    }
                    matches.push(SearchMatch {
                        absolute_row: base_abs + ext_row as i64,
                        external_row: ext_row,
                        start_col,
                        end_col,
                        line_text: raw_text.clone(),
                    });
                    if matches.len() >= MAX_SEARCH_MATCHES {
                        return matches;
                    }
                    from_idx = hit + needle_chars.len().max(1);
                } else {
                    break;
                }
            }
        }
        matches
    }
}

#[inline]
fn contains_ascii_ci(haystack: &[char], lower_needle: &[char]) -> bool {
    haystack
        .windows(lower_needle.len())
        .any(|w| w.iter().zip(lower_needle).all(|(&a, &b)| a.to_ascii_lowercase() == b))
}

#[inline]
fn find_char_subslice(haystack: &[char], needle: &[char]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}

#[inline]
fn char_index_to_column(chars: &[char], char_index: usize) -> usize {
    let limit = char_index.min(chars.len());
    let mut col = 0usize;
    for &ch in &chars[..limit] {
        col += wcwidth(ch as u32);
    }
    col
}
