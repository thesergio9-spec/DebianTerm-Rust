//! DebianTerm v2.4.2 Anti-Rewind Engine: DECSET 2026 synchronized output, erase-settle,
//! `CSI 3 J` scrollback clear protection, and soft-keyboard visual viewport panning.

use std::time::{SystemTime, UNIX_EPOCH};

use super::{DECSET_BIT_SYNCHRONIZED_OUTPUT, TerminalEmulator, TerminalOutputSink};

/// Maximum sync frame hold duration (`1.0 s`).
pub const SYNC_OUTPUT_MAX_HOLD_NS: i64 = 1_000_000_000;
/// Sync frame idle flush delay (`250 ms`).
pub const SYNC_OUTPUT_IDLE_HOLD_NS: i64 = 250_000_000;
/// Destructive erase settle idle delay (`18 ms`).
pub const ERASE_SETTLE_IDLE_NS: i64 = 18_000_000;
/// Destructive erase settle hard cap (`150 ms`).
pub const ERASE_SETTLE_MAX_NS: i64 = 150_000_000;

impl<O: TerminalOutputSink> TerminalEmulator<O> {
    #[inline]
    pub(crate) fn monotonic_ns() -> i64 {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos() as i64)
            .unwrap_or(0)
    }

    pub(crate) fn mark_destructive_erase(&mut self) {
        let now = Self::monotonic_ns();
        if self.erase_settle_started_ns == 0 {
            self.erase_settle_started_ns = now;
        }
        self.erase_settle_last_ns = now;
    }

    pub(crate) fn handle_csi_clear_scrollback(&mut self) {
        self.mark_destructive_erase();
        if !self.using_alt_buffer && !self.follow_output && self.main_buffer.active_transcript_rows > 0 {
            let dist = self.get_max_top_row() as f64 - self.get_viewport_offset();
            if dist > 1.0 {
                self.has_pending_clear_scroll_restore = true;
                self.saved_dist_from_bottom = dist;
            }
        }
        self.main_buffer.clear_transcript();
        self.scroll_counter = 0;
        if !self.using_alt_buffer {
            if self.has_pending_clear_scroll_restore {
                self.follow_output = false;
                self.anchored_doc_row = self.main_buffer.base_absolute_row as f64;
            } else if !self.auto_scroll_disabled {
                self.pin_viewport_to_bottom();
            } else {
                self.anchored_doc_row = (self.main_buffer.base_absolute_row + self.get_max_top_row() as i64) as f64;
            }
        }
    }

    /// Resolves any pending scrollback clear viewport restore before the next UI frame.
    pub fn resolve_pending_clear_scroll_restore(&mut self) {
        if !self.has_pending_clear_scroll_restore
            || self.is_synchronized_output_active()
            || self.erase_settle_started_ns != 0
        {
            return;
        }
        self.has_pending_clear_scroll_restore = false;
        if self.using_alt_buffer {
            return;
        }
        let max_top = self.get_max_top_row() as f64;
        if self.main_buffer.active_transcript_rows > 0 {
            self.freeze_viewport_at_offset(max_top - self.saved_dist_from_bottom);
        } else if !self.auto_scroll_disabled {
            self.pin_viewport_to_bottom();
        }
    }

    /// Returns whether `DECSET 2026` synchronized output frame batching is currently active.
    pub fn is_synchronized_output_active(&self) -> bool {
        self.is_decset_internal_bit_set(DECSET_BIT_SYNCHRONIZED_OUTPUT)
    }

    /// Returns whether a destructive erase settle window is currently active.
    pub fn is_erase_settle_active(&self) -> bool {
        self.erase_settle_started_ns != 0
    }

    /// Returns recommended UI redraw defer delay in milliseconds for Anti-Rewind smoothing.
    pub fn get_deferred_screen_update_delay_ms(&mut self) -> i64 {
        let now = Self::monotonic_ns();
        if self.is_synchronized_output_active() && self.sync_started_ns != 0 {
            let elapsed_start = now - self.sync_started_ns;
            let elapsed_idle = now - self.sync_last_write_ns;
            if elapsed_start >= SYNC_OUTPUT_MAX_HOLD_NS || elapsed_idle >= SYNC_OUTPUT_IDLE_HOLD_NS {
                self.dec_flags &= !DECSET_BIT_SYNCHRONIZED_OUTPUT;
                self.sync_started_ns = 0;
                self.sync_last_write_ns = 0;
                self.erase_settle_started_ns = 0;
                self.erase_settle_last_ns = 0;
                self.resolve_pending_clear_scroll_restore();
                return 0;
            }
            let wait_idle = (SYNC_OUTPUT_IDLE_HOLD_NS - elapsed_idle + 999_999) / 1_000_000;
            let wait_max = (SYNC_OUTPUT_MAX_HOLD_NS - elapsed_start + 999_999) / 1_000_000;
            return wait_idle.min(wait_max).max(1);
        }
        if self.erase_settle_started_ns != 0 {
            let elapsed_start = now - self.erase_settle_started_ns;
            let elapsed_idle = now - self.erase_settle_last_ns;
            if elapsed_start >= ERASE_SETTLE_MAX_NS || elapsed_idle >= ERASE_SETTLE_IDLE_NS {
                self.erase_settle_started_ns = 0;
                self.erase_settle_last_ns = 0;
                self.resolve_pending_clear_scroll_restore();
                return 0;
            }
            let wait_idle = (ERASE_SETTLE_IDLE_NS - elapsed_idle + 999_999) / 1_000_000;
            let wait_max = (ERASE_SETTLE_MAX_NS - elapsed_start + 999_999) / 1_000_000;
            return wait_idle.min(wait_max).max(1);
        }
        self.resolve_pending_clear_scroll_restore();
        0
    }

    /// Sets visible rows above a soft keyboard, clamping viewport offset cleanly.
    pub fn set_visual_rows(&mut self, visual_rows: usize) {
        self.visual_rows = visual_rows.clamp(2.min(self.rows), self.rows);
    }

    /// Returns current visual rows (`<= rows`).
    pub fn get_visual_rows(&self) -> usize {
        if self.using_alt_buffer {
            self.rows
        } else {
            self.visual_rows.clamp(2.min(self.rows), self.rows)
        }
    }

    /// Returns maximum positive downward pan when soft keyboard covers bottom rows.
    pub fn get_max_top_row(&self) -> i32 {
        if self.using_alt_buffer {
            return 0;
        }
        let vis_rows = self.get_visual_rows();
        if vis_rows >= self.rows {
            return 0;
        }
        let lowest_active = self
            .cursor_row
            .max(self.main_buffer.get_lowest_non_empty_screen_row());
        let needed_top = lowest_active as i32 - vis_rows as i32 + 1;
        needed_top.clamp(0, (self.rows - vis_rows) as i32)
    }

    /// Returns whether viewport tracks live terminal bottom automatically.
    pub fn is_following_output(&self) -> bool {
        self.follow_output && !self.auto_scroll_disabled
    }

    /// Returns whether the main buffer scrolled due to new output within `window_ns`.
    pub fn has_recent_output_scroll(&self, window_ns: i64) -> bool {
        self.last_output_scroll_ns != 0
            && (Self::monotonic_ns().saturating_sub(self.last_output_scroll_ns)) <= window_ns
    }

    /// Returns whether manual auto-scroll suppression is active.
    pub fn is_auto_scroll_disabled(&self) -> bool {
        self.auto_scroll_disabled
    }

    /// Toggles user-initiated scroll lock.
    pub fn toggle_auto_scroll_disabled(&mut self) {
        self.auto_scroll_disabled = !self.auto_scroll_disabled;
        if self.auto_scroll_disabled {
            if self.follow_output {
                self.anchored_doc_row = (self.main_buffer.base_absolute_row + self.get_max_top_row() as i64) as f64;
                self.follow_output = false;
            }
        } else {
            self.pin_viewport_to_bottom();
        }
    }

    /// Pins viewport immediately to bottom (`max_top_row`).
    pub fn pin_viewport_to_bottom(&mut self) {
        self.has_pending_clear_scroll_restore = false;
        self.follow_output = true;
        self.anchored_doc_row = (self.main_buffer.base_absolute_row + self.get_max_top_row() as i64) as f64;
    }

    /// Freezes viewport at an exact fractional row offset.
    pub fn freeze_viewport_at_offset(&mut self, external_row_offset: f64) {
        self.follow_output = false;
        let min_top = -(self.main_buffer.active_transcript_rows as f64);
        let max_top = self.get_max_top_row() as f64;
        let clamped = external_row_offset.clamp(min_top, max_top);
        self.anchored_doc_row = self.main_buffer.base_absolute_row as f64 + clamped;
    }

    /// Sets fractional viewport row offset, pinning if near bottom.
    pub fn set_viewport_offset(&mut self, external_row_offset: f64) {
        self.has_pending_clear_scroll_restore = false;
        let max_top = self.get_max_top_row() as f64;
        if external_row_offset >= max_top - 0.15 && !self.auto_scroll_disabled {
            self.pin_viewport_to_bottom();
        } else {
            self.freeze_viewport_at_offset(external_row_offset);
        }
    }

    /// Returns current fractional viewport row offset.
    pub fn get_viewport_offset(&self) -> f64 {
        if self.using_alt_buffer {
            return 0.0;
        }
        let max_top = self.get_max_top_row() as f64;
        if self.follow_output && !self.auto_scroll_disabled {
            return max_top;
        }
        let min_top = -(self.main_buffer.active_transcript_rows as f64);
        (self.anchored_doc_row - self.main_buffer.base_absolute_row as f64).clamp(min_top, max_top)
    }

    /// Returns integer top displayed row (`floor(viewport_offset)`).
    pub fn get_top_row(&self) -> i32 {
        self.get_viewport_offset().floor() as i32
    }

    /// Sets integer top displayed row cleanly.
    pub fn set_top_row(&mut self, top_row: i32) {
        self.set_viewport_offset(top_row as f64);
    }

    /// Returns pending unconsumed scroll line delta.
    pub fn get_scroll_counter(&self) -> i32 {
        self.scroll_counter
    }

    /// Resets unconsumed scroll counter.
    pub fn clear_scroll_counter(&mut self) {
        self.scroll_counter = 0;
    }
}

#[cfg(test)]
mod tests {
    use crate::terminal::{RecordingOutput, TerminalEmulator};

    #[test]
    fn csi_0j_multiline_triggers_erase_settle_and_last_row_does_not() {
        let mut emu = TerminalEmulator::new(RecordingOutput::default(), 80, 24, 10, 20, Some(200));
        // Last row CSI 0 J should not trigger erase settle.
        emu.append(b"\x1b[24;1H\x1b[0J");
        assert!(!emu.is_erase_settle_active());
        assert_eq!(emu.get_deferred_screen_update_delay_ms(), 0);

        // Multi-line CSI 0 J (from row 10 to bottom) should trigger erase settle.
        emu.append(b"\x1b[10;1H\x1b[0J");
        assert!(emu.is_erase_settle_active());
        assert!(emu.get_deferred_screen_update_delay_ms() > 0);
    }

    #[test]
    fn clear_scrollback_restore_waits_for_sync_and_settle() {
        let mut emu = TerminalEmulator::new(RecordingOutput::default(), 40, 10, 10, 20, Some(200));
        for i in 0..30 {
            emu.append(format!("line {i}\r\n").as_bytes());
        }
        // User scrolls up 5 rows.
        emu.freeze_viewport_at_offset(-5.0);
        assert!(!emu.is_following_output());

        // TUI wraps CSI 3 J + redraw inside DECSET 2026.
        emu.append(b"\x1b[?2026h\x1b[3J\x1b[2J\x1b[H");
        // Resolving while DECSET 2026 is active must be a no-op.
        emu.resolve_pending_clear_scroll_restore();
        assert!(emu.has_pending_clear_scroll_restore);
        assert!(emu.is_synchronized_output_active());

        // Re-emit lines and end DECSET 2026, then clear settle timer and resolve.
        for i in 0..30 {
            emu.append(format!("line {i}\r\n").as_bytes());
        }
        emu.append(b"\x1b[?2026l");
        emu.erase_settle_started_ns = 0;
        emu.erase_settle_last_ns = 0;
        emu.resolve_pending_clear_scroll_restore();
        assert!(!emu.has_pending_clear_scroll_restore);
        assert!(!emu.is_following_output());
        assert!((emu.get_viewport_offset() - (-5.0)).abs() < 0.01);
    }
}
