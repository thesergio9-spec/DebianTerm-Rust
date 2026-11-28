//! Safe Rust terminal emulator engine and VT100/XTerm buffer (`#![forbid(unsafe_code)]`).
//!
//! Migrated from DebianTerm / Termux's legacy Java classes (`TextStyle`, `TerminalColors`,
//! `TerminalColorScheme`, `WcWidth`, `ByteQueue`, `KeyHandler`, `TerminalRow`, `TerminalBuffer`,
//! `TerminalSearch`, and `TerminalEmulator`), including the DebianTerm v2.4.2 Anti-Rewind
//! engine (`DECSET 2026`, erase-settle, `CSI 3 J` scrollback preservation, and soft-keyboard
//! visual viewport pan) and inline Sixel DCS anchoring.

pub mod buffer;
mod buffer_resize;
pub mod byte_queue;
pub mod colors;
pub mod emulator;
pub mod key_handler;
pub mod row;
pub mod search;
pub mod style;
pub mod wcwidth;

pub use buffer::{MAX_SIXEL_IMAGES, TerminalBuffer};
pub use byte_queue::ByteQueue;
pub use colors::{DEFAULT_COLORSCHEME_COLORS, TerminalColors, perceived_brightness};
pub use emulator::{RecordingOutput, TerminalEmulator, TerminalOutput, TerminalOutputSink};
pub use row::{MAX_COMBINING_CHARACTERS_PER_COLUMN, TerminalRow};
pub use search::{MAX_SEARCH_MATCHES, SearchMatch, TerminalSearch};
pub use wcwidth::wcwidth;
