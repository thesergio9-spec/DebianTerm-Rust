//! Phase 2 A/B parity (`parity-term`) & 4-stage benchmark (`bench-term`) subcommands.

use debianterm_core::terminal::key_handler::{
    KEYMOD_ALT, KEYMOD_CTRL, KEYMOD_NUM_LOCK, KEYMOD_SHIFT, get_code,
};
use debianterm_core::terminal::{RecordingOutput, TerminalEmulator, TerminalSearch, wcwidth};
use std::time::Instant;

use crate::{SplitMix64, sha256_hex};

const SAMPLE_KEYCODES: &[i32] = &[
    3, 4, 19, 20, 21, 22, 23, 61, 62, 66, 67, 92, 93, 111, 112, 120, 121, 122, 123, 124, 131, 132,
    133, 134, 135, 136, 137, 138, 139, 140, 141, 142, 143, 144, 145, 146, 147, 148, 149, 150, 151,
    152, 153, 154, 155, 156, 157, 158, 159, 160, 161,
];

const KEYMOD_SAMPLES: &[i32] = &[
    0,
    KEYMOD_ALT,
    KEYMOD_CTRL,
    KEYMOD_SHIFT,
    KEYMOD_NUM_LOCK,
    KEYMOD_ALT | KEYMOD_CTRL,
    KEYMOD_SHIFT | KEYMOD_NUM_LOCK,
];

pub(crate) fn run_parity_term(seed: u64) {
    let mut rng = SplitMix64::new(seed);

    // 1. WcWidth parity
    let mut wc_sb = String::new();
    let fixed_cps: &[u32] = &[
        0, 7, 10, 0x20, 0x7E, 0x7F, 0x9F, 0xA0, 0x0300, 0x034F, 0x036F, 0x061C, 0x1100, 0x115F,
        0x200B, 0x200F, 0x2028, 0x202E, 0x2060, 0x2329, 0x2E80, 0x4E00, 0x9FFF, 0xAC00, 0xD7A3,
        0xFE0F, 0xFF01, 0x1F300, 0x1F600, 0x1F9FF, 0x20000, 0xE0100,
    ];
    for &cp in fixed_cps {
        wc_sb.push_str(&format!("{cp}:{};", wcwidth(cp)));
    }
    for _ in 0..96 {
        let bucket = rng.next_usize(5);
        let cp = match bucket {
            0 => rng.next_usize(0x120) as u32,
            1 => 0x0300 + rng.next_usize(0x70) as u32,
            2 => 0x4E00 + rng.next_usize(0x5200) as u32,
            3 => 0x1F300 + rng.next_usize(0x700) as u32,
            _ => 0x2000 + rng.next_usize(0x200) as u32,
        };
        wc_sb.push_str(&format!("{cp}:{};", wcwidth(cp)));
    }
    println!("WCWIDTH={}", sha256_hex(wc_sb.as_bytes()));

    // 2. KeyHandler parity
    let mut kh_sb = String::new();
    for &kc in SAMPLE_KEYCODES {
        let km = KEYMOD_SAMPLES[rng.next_usize(KEYMOD_SAMPLES.len())];
        let c_app = rng.next_usize(2) == 1;
        let k_app = rng.next_usize(2) == 1;
        let seq = get_code(kc, km, c_app, k_app);
        kh_sb.push_str(&format!(
            "{kc},{km},{c_app},{k_app}={}|",
            seq.as_deref().unwrap_or("<null>")
        ));
    }
    println!("KEYHANDLER={}", sha256_hex(kh_sb.as_bytes()));

    // 3. TerminalEmulator parity
    let cols = 40 + (seed as usize % 17);
    let rows = 12 + (seed as usize % 6);
    let mut emu = TerminalEmulator::new(RecordingOutput::default(), cols, rows, 10, 20, Some(400));

    let mut stream = String::new();
    stream.push_str(&format!("\x1b]2;TermSeed-{seed}\x07"));
    let lines_count = 18 + rng.next_usize(12);
    for i in 0..lines_count {
        let fg = 31 + (i % 7);
        let bg = 40 + ((i + seed as usize) % 7);
        stream.push_str(&format!("\x1b[{fg};{bg}"));
        if i % 3 == 0 {
            stream.push_str(";1;4");
        }
        if i % 5 == 0 {
            stream.push_str(&format!(";38;2;{};{};200", (i * 37) % 256, (i * 73) % 256));
        }
        stream.push('m');
        if i % 4 == 0 {
            stream.push_str(&format!("FIND_{seed}_line_{i} cafe\u{0301} 中文 "));
        } else {
            let rep = "ABCD".repeat(1 + rng.next_usize(cols / 4 + 3));
            stream.push_str(&format!("row_{i}_{rep}"));
        }
        if i % 6 == 0 {
            stream.push_str("\x1b(0lqqk\x1b(B");
        }
        stream.push_str("\x1b[0m\r\n");
    }
    stream.push_str(&format!("\x1b[2;{}r", rows - 2));
    stream.push_str("\x1b[4;6HINS");
    stream.push_str("\x1b[2@\x1b[1P");
    stream.push_str("\x1b[r");
    stream.push_str("\x1b[?1h\x1b[?7h\x1b[?25h\x1b[?1000h\x1b[?1006h\x1b[?2004h");
    stream.push('\x07');

    stream.push_str("\x1b[c\x1b[>c\x1b[6n\x1b[?6n\x1b[?2026$p\x1b[?1;1S\x1bP$qm\x1b\\\x1bP+q544e\x1b\\");
    stream.push_str("\x1b[3;2H\x1bPq\"1;1;8;6#0;2;100;0;0#0~~~\x1b\\");
    stream.push_str(&format!("\x1b[?2026h\x1b[1;1H\x1b[2J\x1b[3JFrameUpdated-{seed} FIND\x1b[?2026l\r\n"));
    stream.push_str("\x1b[2;3H\x1bPq\"1;1;12;12#1;2;20;80;90#1~~~~~~\x1b\\\r\n");
    for k in 0..(rows + 12) {
        stream.push_str(&format!("FIND_AFTER_{seed}_{k} 中文\r\n"));
    }

    let raw = stream.as_bytes();
    let mut pos = 0usize;
    while pos < raw.len() {
        let step = (raw.len() - pos).min(1 + rng.next_usize(17));
        emu.append(&raw[pos..pos + step]);
        pos += step;
    }
    emu.resolve_pending_clear_scroll_restore();

    emu.append(b"\x1b[?1049hALT_BUF\r\n\x1b[?1049l");
    emu.send_mouse_event(0, 4, 3, true);
    emu.send_mouse_event(0, 4, 3, false);

    let visual_rows = (rows.saturating_sub(3)).max(4);
    emu.set_visual_rows(visual_rows);
    emu.freeze_viewport_at_offset(1.0);

    if (seed & 1) == 0 {
        emu.resize(cols, rows + 2, 10, 20);
    } else {
        emu.resize((cols.saturating_sub(4)).max(20), rows + 1, 10, 20);
    }

    let screen = emu.screen();
    println!(
        "TERM_STATE=row={},col={},alt={},top={},maxTop={},sync={},vp={:.2},cursorStyle={},title={},bell={},txRows={},baseAbs={}",
        emu.get_cursor_row(),
        emu.get_cursor_col(),
        if emu.is_alternate_buffer_active() { 1 } else { 0 },
        emu.get_top_row(),
        emu.get_max_top_row(),
        if emu.is_synchronized_output_active() { 1 } else { 0 },
        emu.get_viewport_offset(),
        emu.get_cursor_style(),
        emu.get_title(),
        emu.output.bell_count,
        screen.active_transcript_rows,
        screen.base_absolute_row
    );

    let transcript = screen.get_transcript_text_with_full_lines_joined();
    println!("TERM_TEXT={}", sha256_hex(transcript.as_bytes()));

    let start_ext = -(screen.active_transcript_rows as i32);
    let screen_cols = if (seed & 1) == 0 { cols } else { (cols.saturating_sub(4)).max(20) };
    let screen_rows_now = if (seed & 1) == 0 { rows + 2 } else { rows + 1 };
    let mut style_bytes = Vec::with_capacity((screen.active_transcript_rows + screen_rows_now) * screen_cols * 8);
    for r in start_ext..(screen_rows_now as i32) {
        for c in 0..screen_cols {
            let s = screen.get_style_at(r, c);
            style_bytes.extend_from_slice(&s.to_be_bytes());
        }
    }
    println!("TERM_STYLES={}", sha256_hex(&style_bytes));
    println!("TERM_OUT={}", sha256_hex(&emu.output.written));

    let sixels = &screen.sixel_images;
    let mut sixel_meta = Vec::new();
    for img in sixels {
        sixel_meta.extend_from_slice(&(img.width_px as i32).to_be_bytes());
        sixel_meta.extend_from_slice(&(img.height_px as i32).to_be_bytes());
        sixel_meta.extend_from_slice(&img.anchor_absolute_row.to_be_bytes());
        sixel_meta.extend_from_slice(&(img.anchor_col as i32).to_be_bytes());
        sixel_meta.extend_from_slice(&(img.row_span as i32).to_be_bytes());
        sixel_meta.extend_from_slice(&(img.col_span as i32).to_be_bytes());
        for &px in &img.pixels {
            sixel_meta.extend_from_slice(&px.to_be_bytes());
        }
    }
    println!("TERM_SIXEL=count={},sha={}", sixels.len(), sha256_hex(&sixel_meta));

    let matches = TerminalSearch::search(screen, "FIND", true);
    let mut msb = String::new();
    for m in matches {
        msb.push_str(&format!("{}:{}:{}-{}|", m.absolute_row, m.external_row, m.start_col, m.end_col));
    }
    println!("TERM_SEARCH={}", sha256_hex(msb.as_bytes()));
}

pub(crate) fn run_bench_term(iters: usize) {
    let mut payload_sb = String::with_capacity(550_000);
    for i in 0..6500 {
        if i % 100 == 0 {
            payload_sb.push_str(&format!("\x1b[38;2;255;85;85;1m[ERROR {i}]\x1b[0m "));
        } else {
            payload_sb.push_str(&format!("\x1b[32;40mINFO[{i}]\x1b[0m "));
        }
        payload_sb.push_str(&format!(
            "debian-arm64 worker packet seq={i} status=OK latency=1.24ms cafe\u{0301} 中文\r\n"
        ));
        if i % 500 == 499 {
            payload_sb.push_str("\x1b[1;1H\x1b[K");
        }
    }
    let payload = payload_sb.into_bytes();

    let sink = bench_once(&payload);
    let t0 = Instant::now();
    let mut digest_acc = 0u64;
    for it in 0..iters {
        digest_acc = digest_acc.rotate_left(7) ^ (bench_once(&payload).wrapping_add((it + 1) as u64));
    }
    let total_ms = t0.elapsed().as_secs_f64() * 1000.0;
    let total_bytes = (payload.len() as u64) * (iters as u64);
    println!(
        "RUST_BENCH_ITERS={iters} TOTAL_MS={total_ms:.2} OPS_BYTES={total_bytes} DIGEST={:016x}",
        digest_acc ^ (sink & 1)
    );
}

fn bench_once(payload: &[u8]) -> u64 {
    let mut emu = TerminalEmulator::new(RecordingOutput::default(), 80, 24, 10, 20, Some(2000));
    emu.append(payload);
    let mut acc = (emu.get_cursor_row() as u64) * 31 + (emu.get_cursor_col() as u64);
    for _ in 0..20 {
        acc += TerminalSearch::search(emu.screen(), "ERROR", true).len() as u64;
    }
    acc + emu.screen().active_transcript_rows as u64
}
