# DebianTerm Phase 2 Migration Blueprint — Terminal Emulator & POSIX PTY Engine

**Target Workspace:** `/root/debian-termux-rs`  
**Legacy Reference Snapshot:** `/root/debian-termux-rs/legacy_snapshot_phase2` (`10` Java classes + `JNI.java`/`libtermux.so`, `4,183` code LOC, `1,552` comment LOC, max file `3,070` LOC, max nesting `11`, `212` static hazard patterns)  
**Target Toolchain:** Rust `1.100.0` (`aarch64-unknown-linux-gnu`), `#![forbid(unsafe_code)]` inside `debianterm-core`, isolated `libc = "0.2"` PTY syscalls inside `debianterm-pty`.

---

## 1. Legacy Forensic Audit & Latent Bug Ledger

During line-by-line inspection of the Phase 2 Java classes, we uncovered **5 `latent_bug`**, **2 `performance`**, and **1 `safety`** flaws:

| ID | Category | Legacy Location | Finding & Impact | Rust Remediation |
|---|---|---|---|---|
| `BUG-P2-01` | `latent_bug` | `TerminalRow.java` (`findStartOfColumn`) | Unbounded `while (true)` loop scanning UTF-16 `mText` without checking array length when column indices become misaligned. Can hang or spin infinitely on corrupt/reflowed rows. | Bounded slice indexing over `Vec<char>` + explicit `space_used.min(text.len())` invariant and checked loop termination. |
| `BUG-P2-02` | `latent_bug` | `TerminalRow.java` (`mSpaceUsed`) | Uses signed `short` (`i16`) for UTF-16 buffer length. Rows saturated with `MAX_COMBINING_CHARACTERS_PER_COLUMN` (`15`) combining sequences on very wide terminals (>2,000 cols) overflow into negative lengths. | Stored in `usize` (`text: Vec<char>`), eliminating signed 16-bit integer wraparound. |
| `BUG-P2-03` | `latent_bug` | `ByteQueue.java` (`write`) | Computes `lengthToWrite + offset` in signed 32-bit `int` without overflow protection or slice bounds clamping before copying into ring storage. | Checked `checked_add` / slice clamping on `VecDeque<u8>` or ring `[u8]` indices. |
| `BUG-P2-04` | `latent_bug` | `TerminalColorScheme.java` (`updateWith`) | Parses `color<N>` keys (`Integer.parseInt`) and writes directly into `mDefaultColors` without verifying `0 <= index <= 255` before indexing `259`-element color array. | Explicit `.filter(|&idx| idx <= 255)` bounds check before palette mutation. |
| `BUG-P2-05` | `latent_bug` | `TerminalEmulator.java` (`resize`) | `TerminalEmulator` spans 3,051 LOC with nesting depth 11 across 25 escape states; alt-screen `resizeScreen` mixes `mVisualRows` viewport clamping with main-buffer transcript invariants and relies on implicit Java GC/synchronization. | Split into 5 focused submodules (`<= 390` lines each), typed `EscState` enum, explicit state machine transitions, and unit-tested `resize` invariants. |
| `PERF-P2-01` | `performance` | `TerminalEmulator.java` (`append`) | Dispatches every single ASCII printable byte (`0x20..=0x7E`) one-by-one through UTF-8 decoder -> `processCodePoint` -> `WcWidth` -> virtual `mScreen.setChar` -> `TerminalRow.allocateFullLineIfNecessary`. | Contiguous ASCII printable bulk scan fast path writes directly into `TerminalRow` style & char buffers for sequential columns inside scroll margins. |
| `PERF-P2-02` | `performance` | `TerminalSearch.java` (`search`) | Materializes full `String` / `StringBuilder` via `getTranscriptText` + `toLowerCase(Locale.ROOT)` for every row in transcript (`2,000+` rows) even when zero rows contain the query byte. | Zero-allocation ASCII / UTF-8 row pre-filter scans each row directly before building a `Match` or computing Unicode column offsets. |
| `SAFE-P2-01` | `safety` | `JNI.java` / `libtermux.so` | Raw C JNI bindings (`createSubprocess`, `setPtyWindowSize`, `waitFor`, `close`) perform unguarded `execvp`/`fork`/`close` pointer arithmetic with manual `SetIntArrayRegion` writes. | Encapsulated in dedicated workspace crate `crates/debianterm-pty` with RAII `PtyProcess` (`OwnedFd`), documented `# Safety` contracts around every `libc` syscall, keeping `debianterm-core` 100% `#![forbid(unsafe_code)]`. |

---

## 2. Target Workspace & Modular Architecture

All modules inside `crates/debianterm-core/src/terminal/` are strictly `#![forbid(unsafe_code)]`, kept **`<= 390` lines per file** (`files_under_400_pct = 100.0%`), and documented with `//!`, `///`, and runnable doctests:

```text
crates/
├── debianterm-core/src/
│   ├── lib.rs                      (+ pub mod terminal)
│   └── terminal/
│       ├── mod.rs                  (re-exports + architecture overview)
│       ├── style.rs                (64-bit packed TextStyle bit layout)
│       ├── colors.rs               (259-color scheme, X11 hex/rgb parser, luminance)
│       ├── wcwidth.rs              (Unicode 15 interval binary search + 0/1/2 width)
│       ├── byte_queue.rs           (bounded ring queue + Condvar blocking stream)
│       ├── key_handler.rs          (Android KEYCODE_* & termcap VT sequence encoder)
│       ├── row.rs                  (TerminalRow: flat chars/styles, combining marks)
│       ├── buffer.rs               (TerminalBuffer: ring transcript, reflow, Sixel list)
│       ├── search.rs               (TerminalSearch: bounded MAX_MATCHES=2000 query)
│       └── emulator/
│           ├── mod.rs              (EscState, UTF-8 FSM, append(), public state API)
│           ├── csi.rs              (CSI cursor/erase/scroll/margins/tabs dispatch)
│           ├── dec_csi.rs          (CSI ? private modes, DECSET/DECRST, DA1/XTSMGRAPHICS)
│           ├── sgr_osc_dcs.rs      (SGR colors, OSC 0/2/4/10/11/52, DCS DECRQSS/XTGETTCAP/Sixel)
│           └── viewport.rs         (Anti-Rewind DECSET 2026 + erase-settle + CSI 3J + viewport pan)
├── debianterm-pty/                 (isolated POSIX /dev/ptmx + fork/setsid/TIOCSWINSZ crate)
├── debianterm-jni/                 (HandleMap<TerminalEmulator> + PtyProcess JNI exports)
└── debianterm-cli/                 (+ parity-term & bench-term subcommands)
```

---

## 3. Data Layout, Memory Representation & SoA/Zero-Copy Design

- **Bit-Exact `TextStyle` (`u64` / `i64`):** Preserves the exact bit layout (`[fg:24][bg:24][unused:5][tc_bg:1][tc_fg:1][effect:9]`) for 1:1 style checksum parity and zero-copy JNI array transfer to Android's Canvas renderer.
- **Flat Packed `TerminalRow`:** Each row stores `text: Vec<char>`, `styles: Vec<u64>`, `space_used: usize`, `line_wrap: bool`, and `has_non_ascii: bool` bit metadata so `TerminalBuffer` indexes contiguous arrays without Java boxed `char[][]` + `long[]` per-object headers.
- **Indexed Color Palette:** Fixed `[u32; 259]` stack array (`TERMUX_COLOR_COUNT`) avoids heap churn on reset/palette queries.

---

## 4. Algorithmic Parity, Anti-Rewind Engine & PTY Replacement Design

- **VT100 / XTerm State Machine:** Ports all 25 escape states (`None`, `Esc`, `EscPound`, `EscSelectLeftParen`, `EscSelectRightParen`, `Csi`, `CsiQuestionMark`, `CsiExclamation`, `CsiQuestionMarkDollar`, `CsiGreater`, `CsiSpace`, `CsiQuote`, `CsiPercent`, `Osc`, `OscEsc`, `Dcs`, `Apc`, etc.) and exact UTF-8 overlong/invalid surrogate handling (`0xFFFD` emission).
- **DebianTerm v2.4.2 Anti-Rewind Engine:**
  - `DECSET 2026` synchronized output frame batching (`SYNC_OUTPUT_MAX_HOLD_NS = 1s`, `SYNC_OUTPUT_IDLE_HOLD_NS = 250ms`) + `DECRQM ?2026$p` response.
  - Clear+redraw erase-settle hold (`ERASE_SETTLE_IDLE_NS = 16ms`, `ERASE_SETTLE_MAX_NS = 64ms`) + `CSI 3 J` transcript Sixel clearing + scroll offset restoration (`resolvePendingClearScrollRestore`).
  - Visual soft-keyboard viewport clamping (`visual_rows`, `freezeViewportAtOffset`, `setViewportOffset`, `getMaxTopRow`).
- **Inline Sixel Anchoring:** `DCS P1;P2;P3 q ... ST` feeds `crate::sixel::SixelDecoder`, anchors `SixelImage` at `base_absolute_row + cursor_row`, clears intersecting images on erase/scroll/column reflow, and bounds list length at `MAX_SIXEL_IMAGES = 24`.
- **POSIX PTY Crate (`debianterm-pty`):** Opens `/dev/ptmx` (`O_RDWR | O_CLOEXEC`), calls `grantpt`/`unlockpt`/`ptsname_r`, forks cleanly, sets `setsid()` + `TIOCSCTTY`, applies `B38400` + `IUTF8` termios + `TIOCSWINSZ`, closes inherited FDs, and executes argv with explicit env.

---

## 5. Verification & Differential A/B Testing Strategy

- **Unit + Doc + Property Tests:** Comprehensive `tests/terminal_tests.rs`, `tests/pty_tests.rs` (spawning `/bin/sh` via `/dev/ptmx`), `proptest_suite.rs` (UTF-8 / CSI fuzzing without panics), and runnable doctests on every public API.
- **50-Seed A/B Parity Oracle (`LegacyTerminalHarness` vs `debianterm-cli parity-term`):** Compares `WCWIDTH`, `KEYHANDLER`, `TERM_STATE`, `TERM_TEXT`, `TERM_STYLES`, `TERM_OUT`, `TERM_SIXEL`, and `TERM_SEARCH` digests across seeds `1..=50`, demanding **`50/50`** pass and **`MAX_ABS_ERROR = 0`**.

---

## 6. LLVM PGO & Performance Optimization Roadmap

4-stage measured staircase on `6.42 MB` mixed VT100/UTF-8/24-bit color stream + `200` scrollback searches (`bench-term --iters 10`):
1. **`legacy_baseline`**: HotSpot JVM baseline (`1307.38 ms`, `129.45 MB` peak RSS).
2. **`safe_rust`**: Direct Safe Rust translation measured first before hot-loop tuning.
3. **`soa_simd`**: Contiguous ASCII printable bulk fill in `TerminalEmulator::append` + zero-alloc `has_non_ascii`/byte pre-filter in `TerminalSearch::search`.
4. **`pgo_lto`**: Instrumented `-Cprofile-generate` workload -> `llvm-profdata merge` -> `-Cprofile-use` + `-Ctarget-cpu=native` + Fat LTO release build.
