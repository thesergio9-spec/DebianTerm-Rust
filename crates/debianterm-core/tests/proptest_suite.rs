use debianterm_core::rfb::{FrameRect, Framebuffer};
use debianterm_core::sixel::{MAX_HEIGHT, MAX_WIDTH, SixelConfig, SixelDecoder};
use debianterm_core::tar::header::parse_numeric_field;
use debianterm_core::tar::security::normalize_relative_path;
use debianterm_core::terminal::{RecordingOutput, TerminalEmulator, TerminalRow, TerminalSearch};
use debianterm_core::terminal::style::NORMAL;
use proptest::prelude::*;

proptest! {
    #[test]
    fn sixel_arbitrary_bytes_never_panic_and_respect_caps(
        transparent in any::<bool>(),
        bg in any::<u32>(),
        data in prop::collection::vec(any::<u8>(), 0..512),
    ) {
        let cfg = if transparent {
            SixelConfig::transparent(bg)
        } else {
            SixelConfig::opaque(bg)
        };
        let mut dec = SixelDecoder::new(cfg);
        dec.feed_bytes(&data);
        if let Some(img) = dec.finish() {
            prop_assert!(img.width_px >= 1 && img.width_px <= MAX_WIDTH);
            prop_assert!(img.height_px >= 1 && img.height_px <= MAX_HEIGHT);
            prop_assert_eq!(img.pixels.len(), img.width_px * img.height_px);
        }
    }

    #[test]
    fn tar_path_normalization_never_allows_traversal(raw in ".*") {
        if let Some(norm) = normalize_relative_path(&raw) {
            prop_assert!(!norm.starts_with('/'));
            prop_assert!(norm.split('/').all(|seg| seg != ".."));
        }
    }

    #[test]
    fn tar_numeric_field_never_panics(field in prop::collection::vec(any::<u8>(), 0..16)) {
        let _ = parse_numeric_field(&field);
    }

    #[test]
    fn rfb_framebuffer_rect_and_copyrect_safe(
        fb_w in 1usize..64,
        fb_h in 1usize..64,
        rx in 0usize..80,
        ry in 0usize..80,
        rw in 0usize..40,
        rh in 0usize..40,
        src_x in 0usize..64,
        src_y in 0usize..64,
    ) {
        let mut fb = Framebuffer::new(fb_w, fb_h).unwrap();
        let bgrx = vec![0xAAu8; rw * rh * 4];
        fb.decode_bgrx_rect(&bgrx, FrameRect { x: rx, y: ry, width: rw, height: rh });
        fb.apply_copy_rect(src_x, src_y, rx, ry, rw, rh);
        prop_assert_eq!(fb.pixels().len(), fb_w * fb_h);
    }

    #[test]
    fn terminal_arbitrary_vt_stream_never_panics(
        cols in 2usize..80,
        rows in 2usize..40,
        bytes in prop::collection::vec(any::<u8>(), 0..512),
        resize_cols in 2usize..80,
        resize_rows in 2usize..40,
    ) {
        let mut emu = TerminalEmulator::new(RecordingOutput::default(), cols, rows, 10, 20, Some(120));
        emu.append(&bytes);
        prop_assert!(emu.get_cursor_row() < rows);
        prop_assert!(emu.get_cursor_col() < cols);
        let _ = TerminalSearch::search(emu.screen(), "a", false);
        emu.resize(resize_cols, resize_rows, 10, 20);
        prop_assert!(emu.get_cursor_row() < resize_rows);
        prop_assert!(emu.get_cursor_col() < resize_cols);
    }

    #[test]
    fn terminal_row_set_char_never_panics_or_loops(
        cols in 1usize..64,
        ops in prop::collection::vec((0usize..80, any::<u32>()), 0..64),
    ) {
        let mut row = TerminalRow::new(cols, NORMAL);
        for (c, cp) in ops {
            row.set_char(c, cp, NORMAL);
        }
        prop_assert!(row.find_start_of_column(cols + 10) <= row.space_used);
    }
}
