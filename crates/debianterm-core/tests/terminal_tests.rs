use debianterm_core::terminal::byte_queue::ByteQueue;
use debianterm_core::terminal::colors::{TerminalColors, perceived_brightness};
use debianterm_core::terminal::key_handler::{
    KEYMOD_ALT, KEYMOD_CTRL, KEYMOD_SHIFT, get_code, get_code_from_termcap, keycode,
};
use debianterm_core::terminal::row::TerminalRow;
use debianterm_core::terminal::style::{
    CHARACTER_ATTRIBUTE_BOLD, CHARACTER_ATTRIBUTE_ITALIC, CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND,
    COLOR_INDEX_BACKGROUND, COLOR_INDEX_FOREGROUND, NORMAL, decode_back_color, decode_effect,
    decode_fore_color, encode,
};
use debianterm_core::terminal::wcwidth::wcwidth;
use debianterm_core::terminal::{RecordingOutput, TerminalBuffer, TerminalEmulator, TerminalSearch};
use std::sync::Arc;
use std::thread;

#[test]
fn test_text_style_encoding_and_truecolor() {
    let style = encode(
        0xFF12_3456,
        0xFFAA_BBCC,
        CHARACTER_ATTRIBUTE_BOLD | CHARACTER_ATTRIBUTE_ITALIC,
    );
    assert_eq!(decode_fore_color(style) as u32, 0xFF12_3456);
    assert_eq!(decode_back_color(style) as u32, 0xFFAA_BBCC);
    let fx = decode_effect(style);
    assert_ne!(fx & CHARACTER_ATTRIBUTE_BOLD, 0);
    assert_ne!(fx & CHARACTER_ATTRIBUTE_ITALIC, 0);
    assert_ne!(fx & CHARACTER_ATTRIBUTE_TRUECOLOR_FOREGROUND, 0);
    assert_eq!(decode_fore_color(NORMAL) as u32, COLOR_INDEX_FOREGROUND);
    assert_eq!(decode_back_color(NORMAL) as u32, COLOR_INDEX_BACKGROUND);
}

#[test]
fn test_colors_scheme_and_bug_p2_04_bounds() {
    let mut colors = TerminalColors::new();
    assert_eq!(TerminalColors::parse("#f84"), Some(0xFFF0_8040));
    assert_eq!(TerminalColors::parse("rgb:ff/00/7f"), Some(0xFFFF_007F));
    assert_eq!(TerminalColors::parse("rgb:0000/ffff/1234"), Some(0xFF00_FF12));
    // BUG-P2-04: out-of-range color index must never panic or corrupt foreground/background slots.
    colors.update_with_pairs([
        ("background", "#ffffff"),
        ("foreground", "#111111"),
        ("color999", "#ff0000"),
        ("color1", "#00aa00"),
    ]);
    assert_eq!(colors.current_colors[1], 0xFF00_AA00);
    assert_eq!(colors.current_colors[COLOR_INDEX_FOREGROUND as usize], 0xFF11_1111);
    assert!(perceived_brightness(0xFFFF_FFFF) > 200);
}

#[test]
fn test_wcwidth_combining_and_cjk() {
    assert_eq!(wcwidth('A' as u32), 1);
    assert_eq!(wcwidth(0x0301), 0);
    assert_eq!(wcwidth(0x200B), 0);
    assert_eq!(wcwidth('中' as u32), 2);
    assert_eq!(wcwidth(0x1F680), 2);
    assert_eq!(wcwidth(0x1B), 0);
}

#[test]
fn test_byte_queue_concurrent_and_bounds() {
    let q = Arc::new(ByteQueue::new(32));
    let q2 = Arc::clone(&q);
    let producer = thread::spawn(move || {
        for chunk in 0..20 {
            assert!(q2.write(&[b'A' + (chunk % 26) as u8; 17]));
        }
        q2.close();
    });
    let mut collected = Vec::new();
    let mut buf = [0u8; 13];
    loop {
        let n = q.read(&mut buf, true);
        if n == 0 {
            break;
        }
        collected.extend_from_slice(&buf[..n]);
    }
    producer.join().unwrap();
    assert_eq!(collected.len(), 20 * 17);
}

#[test]
fn test_key_handler_sequences() {
    assert_eq!(get_code(keycode::DPAD_UP, 0, false, false).as_deref(), Some("\x1b[A"));
    assert_eq!(get_code(keycode::DPAD_UP, 0, true, false).as_deref(), Some("\x1bOA"));
    assert_eq!(
        get_code(keycode::DPAD_RIGHT, KEYMOD_CTRL | KEYMOD_SHIFT, false, false).as_deref(),
        Some("\x1b[1;6C")
    );
    assert_eq!(get_code(keycode::TAB, KEYMOD_SHIFT, false, false).as_deref(), Some("\x1b[Z"));
    assert_eq!(get_code(keycode::DEL, KEYMOD_ALT, false, false).as_deref(), Some("\x1b\x7f"));
    assert_eq!(get_code_from_termcap("kB", false, false).as_deref(), Some("\x1b[Z"));
    assert_eq!(get_code_from_termcap("ku", true, false).as_deref(), Some("\x1bOA"));
}

#[test]
fn test_terminal_row_wide_combining_and_bug_p2_01_bounds() {
    let mut row = TerminalRow::new(10, NORMAL);
    row.set_char(2, '中' as u32, NORMAL);
    row.set_char(2, 0x0301, NORMAL);
    // Overwriting second half of wide char replaces left half with space cleanly.
    row.set_char(3, 'Z' as u32, NORMAL);
    assert_eq!(row.slice_str()[2], ' ');
    assert_eq!(row.slice_str()[3], 'Z');
    // BUG-P2-01: out-of-bounds find_start_of_column terminates immediately.
    assert_eq!(row.find_start_of_column(9999), row.space_used);
}

#[test]
fn test_emulator_decset2026_sixel_csi3j_search_and_viewport() {
    let mut emu = TerminalEmulator::new(RecordingOutput::default(), 40, 12, 10, 20, Some(200));
    emu.append(b"\x1b]2;Phase2Title\x07\x1b]52;c;aGVsbG8=\x07");
    assert_eq!(emu.get_title(), "Phase2Title");
    assert_eq!(emu.output.clipboard_copies, vec!["hello".to_string()]);

    // Synchronized output 2026 + DECRQM query.
    emu.append(b"\x1b[?2026hSYNC_FRAME\x1b[?2026$p\x1b[?2026l");
    let out_str = String::from_utf8_lossy(&emu.output.written);
    assert!(out_str.contains("\x1b[?2026;1$y"));
    assert!(!emu.is_synchronized_output_active());

    // Push scrollback, test soft keyboard viewport freeze & CSI 3 J protection.
    for i in 0..25 {
        emu.append(format!("LINE_{i}_FINDME\r\n").as_bytes());
    }
    emu.set_visual_rows(8);
    assert!(emu.get_max_top_row() > 0);
    emu.freeze_viewport_at_offset(-4.0);
    emu.append(b"\x1b[3J");
    emu.resolve_pending_clear_scroll_restore();
    assert_eq!(emu.screen().active_transcript_rows, 0);

    // Inline Sixel graphic anchored cleanly and searchable text present.
    emu.append(b"\x1b[2;2H\x1bPq\"1;1;8;6#0;2;100;0;0#0~~~\x1b\\\r\nAFTER_FIND\r\n");
    assert_eq!(emu.screen().sixel_images.len(), 1);
    let hits = TerminalSearch::search(emu.screen(), "after_find", false);
    assert_eq!(hits.len(), 1);

    // Column reflow clears Sixels cleanly without panicking.
    emu.resize(24, 14, 10, 20);
    assert!(emu.screen().sixel_images.is_empty());

    // Buffer unit checks.
    let mut buf = TerminalBuffer::new(20, 40, 8);
    buf.set_char(1, 0, 'Q' as u32, NORMAL);
    assert_eq!(buf.get_selected_text(1, 0, 1, 0, true, false), "Q");
}

#[test]
fn decset_mouse_tracking_modes_are_mutually_exclusive() {
    let mut emu = TerminalEmulator::new(RecordingOutput::default(), 80, 24, 10, 20, Some(200));
    emu.append(b"\x1b[?1000h");
    assert!(emu.is_mouse_tracking_active());

    emu.append(b"\x1b[?1002h");
    assert!(emu.is_mouse_tracking_active());

    emu.append(b"\x1b[?1002l");
    assert!(!emu.is_mouse_tracking_active());

    emu.append(b"\x1b[?1000h\x1b[?1003h");
    assert!(emu.is_mouse_tracking_active());

    emu.append(b"\x1b[?1003l");
    assert!(!emu.is_mouse_tracking_active());
}

#[test]
fn csi_su_updates_scroll_counter_only_on_full_screen() {
    let mut emu = TerminalEmulator::new(RecordingOutput::default(), 80, 24, 10, 20, Some(200));
    emu.append(b"\x1b[3S");
    assert_eq!(emu.get_scroll_counter(), 3);

    emu.clear_scroll_counter();
    assert_eq!(emu.get_scroll_counter(), 0);

    emu.append(b"\x1b[2;10r\x1b[2S");
    assert_eq!(emu.get_scroll_counter(), 0);
}

#[test]
fn clean_multiline_copy_clears_stale_wrap_and_padding_spaces() {
    let mut emu = TerminalEmulator::new(RecordingOutput::default(), 20, 6, 10, 20, Some(100));
    emu.append(b"12345678901234567890EXTRA");
    assert!(emu.screen().get_line_wrap(0));

    // CSI 2 J must clear stale line_wrap so redrawing shorter lines never leaks trailing spaces.
    emu.append(b"\x1b[2J\x1b[HHola\r\nMundo");
    assert!(!emu.screen().get_line_wrap(0));
    assert_eq!(emu.screen().get_selected_text(0, 0, 19, 1, true, false), "Hola\nMundo");

    // CSI 2 K must also clear stale line_wrap.
    emu.append(b"\x1b[3;1HABCDEFGHIJKLMNOPQRSTUVWX");
    assert!(emu.screen().get_line_wrap(2));
    emu.append(b"\x1b[3;1H\x1b[2KLineaA\r\nLineaB");
    assert!(!emu.screen().get_line_wrap(2));
    assert_eq!(emu.screen().get_selected_text(0, 2, 19, 3, true, false), "LineaA\nLineaB");

    // Mid-word URL wrap joins without spaces; single trailing space joins with 1 space;
    // TUI-padded wrapped row (2+ trailing spaces) trims padding and emits newline.
    emu.append(b"\x1b[2J\x1b[Hhttps://example.com/path\r\n");
    assert_eq!(emu.screen().get_selected_text(0, 0, 19, 1, true, false), "https://example.com/path");

    emu.append(b"\x1b[2J\x1b[Hhello world this is fine\r\n");
    assert_eq!(emu.screen().get_selected_text(0, 0, 19, 1, true, false), "hello world this is fine");

    emu.append(b"\x1b[2J\x1b[HTexto               Siguiente");
    assert_eq!(emu.screen().get_selected_text(0, 0, 19, 1, true, false), "Texto\nSiguiente");

    // Trailing NBSP (\u{00A0}) must be trimmed cleanly.
    emu.append("\x1b[2J\x1b[Hcmd   \u{00A0}\r\nnext".as_bytes());
    assert_eq!(emu.screen().get_selected_text(0, 0, 19, 1, true, false), "cmd\nnext");
}
