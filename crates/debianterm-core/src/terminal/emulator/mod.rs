//! VT100 / XTerm terminal emulator core state machine and UTF-8 stream processor.
//!
//! Decomposes monolithic `TerminalEmulator.java` (`3,051` LOC, depth `11`, `BUG-P2-05`) into five
//! focused submodules (`mod`, `csi`, `dec_csi`, `sgr_osc_dcs`, `viewport`), all `#![forbid(unsafe_code)]`.

mod csi;
mod dec_csi;
mod emit;
mod ops;
mod sgr_osc_dcs;
mod stream;
mod viewport;

use crate::sixel::SixelDecoder;
use crate::terminal::buffer::TerminalBuffer;
use crate::terminal::colors::TerminalColors;
use crate::terminal::style::{COLOR_INDEX_BACKGROUND, COLOR_INDEX_FOREGROUND, encode};

pub(crate) const MAX_ESCAPE_PARAMETERS: usize = 32;
pub(crate) const MAX_OSC_STRING_LENGTH: usize = 8192;
pub(crate) const DEFAULT_TERMCAP_ROWS: usize = 2000;

pub(crate) const DECSET_BIT_APPLICATION_CURSOR_KEYS: u32 = 1 << 0;
pub(crate) const DECSET_BIT_REVERSE_VIDEO: u32 = 1 << 1;
pub(crate) const DECSET_BIT_ORIGIN_MODE: u32 = 1 << 2;
pub(crate) const DECSET_BIT_AUTOWRAP: u32 = 1 << 3;
pub(crate) const DECSET_BIT_CURSOR_ENABLED: u32 = 1 << 4;
pub(crate) const DECSET_BIT_APPLICATION_KEYPAD: u32 = 1 << 5;
pub(crate) const DECSET_BIT_MOUSE_TRACKING_PRESS_RELEASE: u32 = 1 << 6;
pub(crate) const DECSET_BIT_MOUSE_TRACKING_BUTTON_EVENT: u32 = 1 << 7;
pub(crate) const DECSET_BIT_MOUSE_PROTOCOL_SGR: u32 = 1 << 8;
pub(crate) const DECSET_BIT_MOUSE_PROTOCOL_URXVT: u32 = 1 << 9;
pub(crate) const DECSET_BIT_BRACKETED_PASTE_MODE: u32 = 1 << 10;
pub(crate) const DECSET_BIT_SHOW_CURSOR: u32 = 1 << 11;
pub(crate) const DECSET_BIT_SEND_FOCUS_EVENTS: u32 = 1 << 12;
pub(crate) const DECSET_BIT_SYNCHRONIZED_OUTPUT: u32 = 1 << 13;
pub(crate) const DECSET_BIT_SIXEL_SCROLLING: u32 = 1 << 14;
pub(crate) const DECSET_BIT_INSERT_MODE: u32 = 1 << 15;
pub(crate) const DECSET_BIT_MOUSE_TRACKING_ANY_EVENT: u32 = 1 << 16;

/// Output sink receiving replies, title updates, bells, and clipboard requests from [`TerminalEmulator`].
pub trait TerminalOutputSink {
    /// Emits terminal response bytes back to the PTY.
    fn write_bytes(&mut self, data: &[u8]);
    /// Notifies client of window/tab title change (`OSC 0`/`OSC 2`).
    fn title_changed(&mut self, old_title: &str, new_title: &str);
    /// Requests copying `text` to the host clipboard (`OSC 52`).
    fn copy_to_clipboard(&mut self, text: &str);
    /// Requests pasting from host clipboard.
    fn paste_from_clipboard(&mut self);
    /// Triggers terminal bell (`0x07`).
    fn on_bell(&mut self);
    /// Signals dynamic palette changes (`OSC 4`/`10`/`11`/`12`).
    fn on_colors_changed(&mut self);
}

/// Default in-memory recording sink for tests, JNI bridges, and parity harnesses.
#[derive(Clone, Debug, Default)]
pub struct RecordingOutput {
    /// Raw response bytes emitted to the PTY (DA1/DA2/DSR/DECRQM/mouse/etc.).
    pub written: Vec<u8>,
    /// Most recently set terminal title.
    pub title: String,
    /// Number of BEL (`0x07`) events received.
    pub bell_count: u32,
    /// Clipboard strings emitted via `OSC 52`.
    pub clipboard_copies: Vec<String>,
    /// Count of dynamic palette mutation notifications.
    pub colors_changed: u32,
}

impl TerminalOutputSink for RecordingOutput {
    fn write_bytes(&mut self, data: &[u8]) {
        self.written.extend_from_slice(data);
    }

    fn title_changed(&mut self, _old_title: &str, new_title: &str) {
        self.title = new_title.to_string();
    }

    fn copy_to_clipboard(&mut self, text: &str) {
        self.clipboard_copies.push(text.to_string());
    }

    fn paste_from_clipboard(&mut self) {}

    fn on_bell(&mut self) {
        self.bell_count += 1;
    }

    fn on_colors_changed(&mut self) {
        self.colors_changed += 1;
    }
}

/// Convenience alias re-exporting [`RecordingOutput`].
pub type TerminalOutput = RecordingOutput;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum EscState {
    None,
    Esc,
    EscPound,
    EscSelectLeftParen,
    EscSelectRightParen,
    Csi,
    CsiQuestionMark,
    CsiExclamation,
    CsiQuestionMarkDollar,
    CsiQuestionMarkHash,
    CsiDollar,
    CsiGreater,
    CsiSpace,
    CsiQuote,
    CsiPercent,
    Osc,
    OscEsc,
    Dcs,
    DcsEsc,
    DcsSixel,
    Apc,
    ApcEsc,
    Pm,
}

#[derive(Clone, Debug)]
pub(crate) struct SavedScreenState {
    pub cursor_row: usize,
    pub cursor_col: usize,
    pub fore_color: u32,
    pub back_color: u32,
    pub effect: u32,
    pub dec_flags: u32,
    pub use_g1: bool,
    pub g0_line_drawing: bool,
    pub g1_line_drawing: bool,
}

/// Complete VT100/XTerm emulator managing main & alternate screens, Sixel graphics,
/// Anti-Rewind sync batching, and soft-keyboard visual viewport offsets.
///
/// ```
/// use debianterm_core::terminal::{RecordingOutput, TerminalEmulator};
///
/// let mut emu = TerminalEmulator::new(RecordingOutput::default(), 80, 24, 10, 20, Some(400));
/// emu.append(b"\x1b[31mHello\x1b[0m Rust");
/// assert_eq!(emu.get_cursor_col(), 10);
/// assert!(emu.screen().get_transcript_text_with_full_lines_joined().contains("Hello Rust"));
/// ```
pub struct TerminalEmulator<O: TerminalOutputSink = RecordingOutput> {
    /// Emits PTY responses and UI notifications.
    pub output: O,
    /// Dynamic 259-entry color palette.
    pub colors: TerminalColors,
    pub(crate) main_buffer: TerminalBuffer,
    pub(crate) alt_buffer: TerminalBuffer,
    pub(crate) using_alt_buffer: bool,
    pub(crate) rows: usize,
    pub(crate) visual_rows: usize,
    pub(crate) columns: usize,
    pub(crate) cell_width_pixels: usize,
    pub(crate) cell_height_pixels: usize,
    pub(crate) cursor_row: usize,
    pub(crate) cursor_col: usize,
    pub(crate) cursor_style: u32,
    pub(crate) cursor_blinking_enabled: bool,
    pub(crate) cursor_blink_state: bool,
    pub(crate) fore_color: u32,
    pub(crate) back_color: u32,
    pub(crate) effect: u32,
    pub(crate) top_margin: usize,
    pub(crate) bottom_margin: usize,
    pub(crate) left_margin: usize,
    pub(crate) right_margin: usize,
    pub(crate) tab_stop: Vec<bool>,
    pub(crate) dec_flags: u32,
    pub(crate) saved_dec_flags: u32,
    pub(crate) saved_main: SavedScreenState,
    pub(crate) saved_alt: SavedScreenState,
    pub(crate) esc_state: EscState,
    pub(crate) args: [i32; MAX_ESCAPE_PARAMETERS],
    pub(crate) args_sub: [i32; MAX_ESCAPE_PARAMETERS],
    pub(crate) arg_index: usize,
    pub(crate) continue_sequence: bool,
    pub(crate) osc_args: String,
    pub(crate) utf8_index: usize,
    pub(crate) utf8_to_follow: usize,
    pub(crate) utf8_buf: [u8; 4],
    pub(crate) about_to_auto_wrap: bool,
    pub(crate) use_g1: bool,
    pub(crate) g0_line_drawing: bool,
    pub(crate) g1_line_drawing: bool,
    pub(crate) title: String,
    pub(crate) title_stack: Vec<String>,
    pub(crate) sixel_enabled: bool,
    pub(crate) sixel_decoder: Option<SixelDecoder>,
    pub(crate) follow_output: bool,
    pub(crate) anchored_doc_row: f64,
    pub(crate) auto_scroll_disabled: bool,
    pub(crate) scroll_counter: i32,
    pub(crate) last_output_scroll_ns: i64,
    pub(crate) sync_started_ns: i64,
    pub(crate) sync_last_write_ns: i64,
    pub(crate) erase_settle_started_ns: i64,
    pub(crate) erase_settle_last_ns: i64,
    pub(crate) has_pending_clear_scroll_restore: bool,
    pub(crate) saved_dist_from_bottom: f64,
}

impl<O: TerminalOutputSink> TerminalEmulator<O> {
    /// Creates a new `TerminalEmulator` with `columns` x `rows` geometry and optional transcript depth.
    pub fn new(
        output: O,
        columns: usize,
        rows: usize,
        cell_width_pixels: usize,
        cell_height_pixels: usize,
        transcript_rows: Option<usize>,
    ) -> Self {
        let cols = columns.max(1);
        let r = rows.max(1);
        let trows = transcript_rows.unwrap_or(DEFAULT_TERMCAP_ROWS).clamp(100, 50_000).max(r);
        let saved = SavedScreenState {
            cursor_row: 0,
            cursor_col: 0,
            fore_color: COLOR_INDEX_FOREGROUND,
            back_color: COLOR_INDEX_BACKGROUND,
            effect: 0,
            dec_flags: DECSET_BIT_AUTOWRAP | DECSET_BIT_CURSOR_ENABLED | DECSET_BIT_SHOW_CURSOR,
            use_g1: false,
            g0_line_drawing: false,
            g1_line_drawing: false,
        };
        let mut emu = Self {
            output,
            colors: TerminalColors::new(),
            main_buffer: TerminalBuffer::new(cols, trows, r),
            alt_buffer: TerminalBuffer::new(cols, r, r),
            using_alt_buffer: false,
            rows: r,
            visual_rows: r,
            columns: cols,
            cell_width_pixels: cell_width_pixels.max(1),
            cell_height_pixels: cell_height_pixels.max(1),
            cursor_row: 0,
            cursor_col: 0,
            cursor_style: 0,
            cursor_blinking_enabled: false,
            cursor_blink_state: true,
            fore_color: COLOR_INDEX_FOREGROUND,
            back_color: COLOR_INDEX_BACKGROUND,
            effect: 0,
            top_margin: 0,
            bottom_margin: r,
            left_margin: 0,
            right_margin: cols,
            tab_stop: Vec::new(),
            dec_flags: saved.dec_flags,
            saved_dec_flags: saved.dec_flags,
            saved_main: saved.clone(),
            saved_alt: saved,
            esc_state: EscState::None,
            args: [-1; MAX_ESCAPE_PARAMETERS],
            args_sub: [-1; MAX_ESCAPE_PARAMETERS],
            arg_index: 0,
            continue_sequence: false,
            osc_args: String::new(),
            utf8_index: 0,
            utf8_to_follow: 0,
            utf8_buf: [0; 4],
            about_to_auto_wrap: false,
            use_g1: false,
            g0_line_drawing: false,
            g1_line_drawing: false,
            title: String::new(),
            title_stack: Vec::new(),
            sixel_enabled: true,
            sixel_decoder: None,
            follow_output: true,
            anchored_doc_row: 0.0,
            auto_scroll_disabled: false,
            scroll_counter: 0,
            last_output_scroll_ns: 0,
            sync_started_ns: 0,
            sync_last_write_ns: 0,
            erase_settle_started_ns: 0,
            erase_settle_last_ns: 0,
            has_pending_clear_scroll_restore: false,
            saved_dist_from_bottom: 0.0,
        };
        emu.reset();
        emu
    }

    #[inline]
    pub(crate) fn active_screen(&self) -> &TerminalBuffer {
        if self.using_alt_buffer { &self.alt_buffer } else { &self.main_buffer }
    }

    #[inline]
    pub(crate) fn active_screen_mut(&mut self) -> &mut TerminalBuffer {
        if self.using_alt_buffer { &mut self.alt_buffer } else { &mut self.main_buffer }
    }

    /// Returns an immutable reference to the currently visible buffer (main or alternate).
    pub fn screen(&self) -> &TerminalBuffer {
        self.active_screen()
    }

    /// Returns whether alternate screen (`?47`/`?1047`/`?1049`) is active.
    pub fn is_alternate_buffer_active(&self) -> bool {
        self.using_alt_buffer
    }

    /// Returns packed 64-bit active SGR style word.
    #[inline]
    pub fn style(&self) -> u64 {
        encode(self.fore_color, self.back_color, self.effect)
    }

    #[inline]
    pub(crate) fn is_decset_internal_bit_set(&self, bit: u32) -> bool {
        (self.dec_flags & bit) != 0
    }
}
