# DebianTerm Core (Phase 1) — Safe Rust Architectural Blueprint

**Target Scope:** Phase 1 of the Option 1 Hybrid Architecture — migrating DebianTerm's three self-contained compute, archive-I/O, and network-protocol engines from `/root/debian-termux` into a 100% Safe Rust (`#![forbid(unsafe_code)]`) core workspace at `/root/debian-termux-rs`, bridged to Android Java via `libdebianterm_core.so` (`debianterm-jni`).

---

## 1. Codebase Audit, Legacy Census & Latent Bugs Discovered

### 1.1 Automated Legacy Baseline Census (`legacy_snapshot/`)
Scanned via `scripts/telemetry.py scan-codebase --phase before` across the 4 Phase 1 legacy Java files (`SixelImage.java`, `SixelDecoder.java`, `TarExtractor.java`, `RfbClient.java`):

| Metric | Legacy Java Baseline | Target Safe Rust (`debianterm-core`) |
| :--- | :--- | :--- |
| Source Files | 4 | >= 12 cohesive modules |
| Code LOC | 1,696 | Modularized (`<= 400` LOC/file) |
| Comment / Doc LOC & Density | 103 (`6.1%`) | `>= 25%` (`//!`, `///`, doctests) |
| Max File LOC | 812 (`RfbClient.java`) | `<= 400` (100% compliance) |
| Average File LOC | 450 | `<= 250` |
| Files `<= 400` LOC | 50.0% (2/4) | 100.0% |
| Runnable Doc-Tests | 0 | `>= 10` |
| Max Nesting Depth | 9 | `<= 5` |
| Memory / State Hazards | 145 (`new`/mutable shared refs) | `0` (`#![forbid(unsafe_code)]`) |

### 1.2 Latent Legacy Bugs & Undefined/Hazard Behaviors Uncovered
1. **Signed Integer Overflow in RFB Rectangle Allocation (`RfbClient.java:623, 645`)**:
   - `rw` and `rh` are decoded via `readU16()` (`0..=65535`), then multiplied as signed 32-bit `int`: `int byteCount = rw * rh * 4;`. When `rw * rh > 536_870_911`, `byteCount` wraps negative (`NegativeArraySizeException` or silent under-allocation).
   - **Rust Fix:** Use `u32::checked_mul` / `usize::checked_mul` returning `CoreError::IntegerOverflow` before allocating or reading.
2. **Signed 32-bit Length Desynchronization in RFB Protocol (`RfbClient.java:426, 674`)**:
   - `nameLen` (`ServerInit`) and `len` (`ServerCutText`) are parsed with `readInt32()` into signed `int`. A peer sending a length `>= 2^31` produces a negative value that skips both `if (len > 0 && ...)` and `else if (len > ...)` branches without draining payload bytes, leaving the TCP stream misaligned.
   - **Rust Fix:** Parse RFB wire lengths explicitly as `u32` (`u32::from_be_bytes`) and reject oversized payloads cleanly via `CoreError`.
3. **PAX Header Parsing & Global Metadata Leakage (`TarExtractor.java:187-195, 589-609`)**:
   - `parsePaxRecords` ignores the POSIX byte-length prefix `<len> <key>=<value>\n` and scans directly for `\n`, breaking values containing embedded newlines. Additionally, PAX `size` overrides apply even when the subsequent entry is a directory (`typeFlag == '5'`).
   - **Rust Fix:** Parse `<len>` prefixes cleanly over raw byte slices (`&[u8]`) with bounded fallback, and only apply PAX `size` to data-bearing entries.
4. **Fragile Path Prefix Slicing & Octal NUL Scanning (`TarExtractor.java:490, 547-552`)**:
   - `ensureParentDirsSafe` computes relative parents using `parent.getPath().substring(destRoot.getPath().length())`, risking `StringIndexOutOfBoundsException` when `destRoot` and `parent` differ in normalization. Meanwhile `parseNumericField` trims trailing NULs from the right instead of terminating at the first NUL byte.
   - **Rust Fix:** Use canonical `Path::components` / `strip_prefix` for path traversal defense and slice octal fields at the first `0x00` byte.
5. **Cross-Thread Unsynchronized Framebuffer Sharing (`RfbClient.java:630, 652`)**:
   - `onFrameUpdated(mPixels, ...)` passes the worker thread's mutable `int[] mPixels` directly to listeners while future frames or `DESKTOP_SIZE` reallocations mutate/discard it.
   - **Rust Fix:** Rust's borrow checker enforces exclusive mutable ownership inside `Framebuffer` (`&[u32]` read-only borrow or explicit slice copy across JNI).
6. **Hot-Loop Bounds Checks & Per-Rect Heap Allocations (`RfbClient.java:644, 691-713`; `SixelDecoder.java:186-244`)**:
   - `decodeBgrxToPixels` evaluates `dx >= 0 && dx < fbW` on every pixel, while `ENCODING_ZLIB` allocates a fresh `byte[zlibLen]` per rectangle. `SixelDecoder` reallocates linearly in height (`+60`) and paints pixels individually.
   - **Rust Fix:** Pre-clip destination rectangles prior to entering pixel loops (enabling LLVM AArch64 NEON auto-vectorization), reuse persistent scratch arenas, and use slice `.fill()` for Sixel RLE runs.

---

## 2. Target Safe Rust Architecture & Module Graph

Workspace layout at `/root/debian-termux-rs`:
```text
debian-termux-rs/
├── Cargo.toml                         # Workspace + release LTO profile
├── crates/
│   ├── debianterm-core/               # #![forbid(unsafe_code)] Pure-Rust engines (<=400 LOC/file)
│   │   └── src/
│   │       ├── lib.rs                 # Public API & doctests
│   │       ├── error.rs               # Unified CoreError types
│   │       ├── sixel/
│   │       │   ├── mod.rs             # SixelConfig, SixelImage, demo generator
│   │       │   ├── palette.rs         # VT340 16 + xterm 256 + RGB/HLS math
│   │       │   └── decoder.rs         # Streaming state machine & SIMD row fill
│   │       ├── tar/
│   │       │   ├── mod.rs             # Streaming Tar & Tar.XZ extractor API
│   │       │   ├── header.rs          # USTAR / PAX / GNU-LongName / base-256 parser
│   │       │   └── security.rs        # Path traversal guard, symlinks, hardlinks, modes
│   │       └── rfb/
│   │           ├── mod.rs             # RFB constants & event/config types
│   │           ├── protocol.rs        # Handshake, VNCAuth DES, BE packet codecs
│   │           ├── framebuffer.rs     # Persistent Zlib Inflater, pre-clipped BGRX & CopyRect
│   │           └── session.rs         # Synchronous RfbSession<S: Read + Write>
│   ├── debianterm-cli/                # #![forbid(unsafe_code)] Parity & 4-stage bench binary
│   └── debianterm-jni/                # Thin JNI cdylib -> libdebianterm_core.so
├── android/RustBridge.java            # Drop-in Java bridge for DebianTerm Android
├── parity/                            # LegacyBaselineHarness.java & 50-seed verifier
└── telemetry/                         # migration_telemetry.json & HTML infographic
```

### Legacy-to-Rust Module Mapping

| Legacy File & Symbol (Java) | Target Rust Module & Type/Fn | Transformation & LOC Target |
| :--- | :--- | :--- |
| `SixelImage.java::SixelImage` | `src/sixel/mod.rs::SixelImage` | Owned `Vec<u32>` ARGB buffer; `#![forbid(unsafe_code)]`; `<= 150` LOC |
| `SixelDecoder.java::initDefaultPalette`, `vt340HlsToArgb` | `src/sixel/palette.rs` | `const` LUTs + exact `f32` Java-parity rounding; `<= 180` LOC |
| `SixelDecoder.java::feed`, `paintSixelByte`, `finish` | `src/sixel/decoder.rs::SixelDecoder` | Slice `.fill()` RLE + batch `feed_bytes`; `<= 280` LOC |
| `TarExtractor.java::parseNumericField`, `parsePaxRecords` | `src/tar/header.rs` | Zero-copy `&[u8]` header parser + POSIX PAX length; `<= 260` LOC |
| `TarExtractor.java::resolveSafeDest`, `ensureParentDirsSafe` | `src/tar/security.rs` | `Path::components` traversal block + `PermissionsExt`; `<= 260` LOC |
| `TarExtractor.java::extractTar`, `extractTarXz` | `src/tar/mod.rs` | Pure-Rust `lzma_rust2::XzReader` + `BufReader` arena; `<= 280` LOC |
| `RfbClient.java::handleVncAuthChallenge`, packet builders | `src/rfb/protocol.rs` | Safe `u8::reverse_bits()` + RustCrypto `des`; `<= 260` LOC |
| `RfbClient.java::decodeBgrxToPixels`, `applyCopyRect`, `inflateExact` | `src/rfb/framebuffer.rs::Framebuffer` | Pre-clipped NEON pixel loop + `copy_within` + scratch arena; `<= 240` LOC |
| `RfbClient.java::performHandshake`, `readServerMessages` | `src/rfb/session.rs::RfbSession` | Generic `Read + Write` state machine, zero unsynced aliasing; `<= 320` LOC |

---

## 3. API Ergonomics & Call-Site Modernization

### Before (Java — Mutable Global Array, Unchecked Sizes, Heap Thrash)
```java
// RfbClient.java:640-653
int zlibLen = readInt32();
byte[] comp = readExact(zlibLen); // fresh heap allocation per rect
int expectedRaw = rw * rh * 4;    // silent signed overflow risk
inflateExact(comp, mZlibDecompScratch, expectedRaw);
decodeBgrxToPixels(mZlibDecompScratch, rx, ry, rw, rh); // per-pixel bounds check
listener.onFrameUpdated(mPixels, mWidth, mHeight, rx, ry, rw, rh);
```

### After (Safe Rust — Checked Math, Reusable Arena, Pre-Clipped Slice Zip)
```rust
// crates/debianterm-core/src/rfb/framebuffer.rs
let expected_raw = usize::from(rw)
    .checked_mul(usize::from(rh))
    .and_then(|px| px.checked_mul(4))
    .ok_or(CoreError::IntegerOverflow)?;
self.read_zlib_comp(reader, zlib_len)?;          // reuses self.zlib_comp_scratch
self.inflate_exact(expected_raw)?;               // persistent flate2::Decompress
self.decode_bgrx_rect(rx, ry, rw, rh);           // pre-clipped row slices -> NEON SIMD
```

---

## 4. Test Harness, Property Fuzzing & Parity Strategy

1. **Unit & Integration Suites (`crates/debianterm-core/tests/`)**:
   - Mirror `VerifyAll.java` Test 7 (`TarExtractor`), Test 11 (`RfbClient`), and Test 22 (`SixelDecoder`) plus edge cases (RFB 3.3/3.7, VNCAuth DES, ExtendedDesktopSize, signed-overflow rejection, real `.tar.xz`, cancellation flags, embedded-newline PAX).
2. **Doc-Tests & Branch Coverage**:
   - Every public module includes runnable `cargo test --doc` examples; target `>= 95%` coverage verified via `llvm-profdata` + `llvm-cov`.
3. **Property-Based Fuzzing (`proptest`)**:
   - Arbitrary byte/parameter inputs for Sixel decoding, tar header numeric/PAX fields, normalized paths (never containing `..` or leading `/`), and overlapping `CopyRect` / clipped `BGRX` rectangles.
4. **50-Seed A/B Differential Parity Harness (`parity/run_parity_and_bench.py`)**:
   - Drives both `LegacyBaselineHarness` (Java) and `debianterm-cli` (Rust) with identical `SplitMix64` seeds `1..=50`, verifying bit-for-bit SHA-256 parity (`max_abs_error == 0`) on Sixel ARGB pixels, Tar extracted manifests/contents/symlinks, and RFB loopbacked framebuffers.

---

## 5. 4-Stage Benchmarking & PGO Pipeline Plan

Both `LegacyBaselineHarness bench --iters 5` and `debianterm-cli bench --iters 5` execute the identical composite workload (15× 640×360 Sixel decodes + 2× `.tar.xz` rootfs extractions + 4× 1280×720 loopback RFB Zlib+CopyRect frames per iteration, after 1 warmup iteration):
1. **`legacy_baseline`**: Host OpenJDK + `xz-1.9.jar` + `android.jar` stubs.
2. **`safe_rust`**: Initial idiomatic Safe Rust port (`cargo build --release`).
3. **`soa_simd`**: Zero-alloc persistent scratch buffers, pre-clipped slice loops, NEON-friendly row fills, and `u64` zero-block checks.
4. **`pgo_lto`**: Instrumented `-Cprofile-generate` run on `bench` + parity seeds -> `llvm-profdata merge` -> `-Cprofile-use` + `-Ctarget-cpu=native` + `lto = "fat"` + `codegen-units = 1`.

---

## 6. Phased Execution Roadmap

- **Phase 1 (This Workspace):** Core engines (`SixelDecoder`, `TarExtractor`, `RfbClient`), `debianterm-cli`, `debianterm-jni` (`libdebianterm_core.so`), 50-seed A/B parity, PGO + telemetry infographic.
- **Phase 2 (Next):** Port `TerminalEmulator`, `TerminalBuffer`, `TerminalRow`, `WcWidth`, `TerminalSearch`, `KeyHandler`, `ByteQueue`, and `libtermux.so` PTY wrapper into `debianterm-core`.
- **Phase 3 (Android Integration):** Cross-compile `libdebianterm_core.so` (`aarch64-linux-android` & `armv7-linux-androideabi`) via Android NDK / GitHub Actions, wire `RustBridge.java` into `/root/debian-termux`, and verify end-to-end on the Galaxy Note 10+ via ADB.
