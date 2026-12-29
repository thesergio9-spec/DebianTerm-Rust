# DebianTerm (Rust Hybrid Edition)

> **Primary active repository for DebianTerm** (succeeds the legacy pure-Java archive at [thesergio9-spec/DebianTerm](https://github.com/thesergio9-spec/DebianTerm)). Same application ID (`com.debianchroot.term`) and signing key — upgrades directly in-place without losing Debian installations, containers, or settings.

Safe Rust (`#![forbid(unsafe_code)]`) implementation of **DebianTerm**'s terminal emulation, graphics decoding, archive extraction, and isolated POSIX PTY engines (Hybrid Option 1 architecture) with **automatic Java fallback** and full Android UI, Native X11 (`libXlorie`), VNC, Root Multi-Container Manager, and Safe Debian Upgrade Wizard.

> **Download Signed Hybrid APK (`v2.5.13-rust` • `arm64-v8a` + `armeabi-v7a` Rust native + automatic Java fallback):** [Latest Release](https://github.com/thesergio9-spec/DebianTerm-Rust/releases/latest)

## Architecture (Option 1 — Hybrid Core)

Android UI, Foreground Services, `DocumentsProvider` (SAF), IME/Gboard handling, and `libXlorie` IPC remain in Java while the core engines live in Rust workspaces and expose `libdebianterm_core.so` via [`android/RustBridge.java`](android/RustBridge.java):

- **`crates/debianterm-core`** (`#![forbid(unsafe_code)]`, `#![warn(missing_docs)]`):
  - **Phase 1 (`sixel`, `tar`, `rfb`)**:
    - `sixel`: Streaming DEC VT340 / XTerm Sixel decoder (`ARGB_8888`, RGB & VT340 HLS palettes, RLE `.fill()`, `2048x2048` caps).
    - `tar`: Streaming USTAR / GNU-LongName / POSIX PAX & `.tar.xz` (`lzma-rust2`) extractor with `Path::components` traversal guards and `delete_recursively_no_follow`.
    - `rfb`: Synchronous RFB 3.3 / 3.7 / 3.8 VNC protocol client (`VNCAuth`, Zlib stream, BGRX→ARGB, `CopyRect`, `ExtendedDesktopSize`).
  - **Phase 2 (`terminal`, 18 modules, max `381` LOC, `100% <= 400` LOC)**:
    - `terminal::emulator` (`mod`, `stream`, `emit`, `ops`, `csi`, `dec_csi`, `sgr_osc_dcs`, `viewport`): VT100/XTerm state machine, UTF-8 decoder, SGR 16/256/truecolor, OSC 0/2/4/10/11/12/52, DCS (`DECRQSS`, `XTGETTCAP`, inline Sixel anchoring), and DebianTerm v2.4.2 Anti-Rewind (`DECSET 2026`, erase-settle, `CSI 3 J` scrollback preservation, soft-keyboard viewport pan).
    - `terminal::buffer`, `buffer_resize`, `row`, `search`: Circular transcript buffer, column-wrapped reflow, flat packed Unicode rows (`usize` bounds, eliminating legacy `i16` & unbounded `while(true)` bugs), and `MAX_SEARCH_MATCHES=2000` scrollback search.
    - `terminal::wcwidth`, `colors`, `style`, `key_handler`, `byte_queue`: Unicode 15 widths, 259-color scheme, 64-bit `TextStyle`, Android `KeyEvent`/termcap sequences, and `Condvar` ring buffer.
- **`crates/debianterm-pty`**: Isolated POSIX `/dev/ptmx` subprocess manager (`create_subprocess`, `set_pty_window_size_fd`, `wait_for_pid`, `close_raw_fd`) with documented `// SAFETY:` blocks replacing `JNI.java` / `libtermux.so`.
- **`crates/debianterm-cli`** (`#![forbid(unsafe_code)]`): Phase 1 (`parity`, `bench`) & Phase 2 (`parity-term`, `bench-term`) differential parity & PGO benchmark CLI.
- **`crates/debianterm-jni`**: JNI `cdylib` (`target/release/libdebianterm_core.so`) exporting Phase 1 + Phase 2 handle & PTY methods.

## Measured Results vs. Java Baseline (AArch64)

### Phase 1 (Sixel + `.tar.xz` + RFB VNC, `bench --iters 5`)

| Stage | Wall Time (ms) | Speedup vs Java | Peak RSS (MB) |
| :--- | ---: | ---: | ---: |
| 1. Legacy Java (Host JVM + `xz-1.9.jar`) | `2110.22 ms` | `1.00x` | `174.99 MB` |
| 2. Initial Safe Rust (`safe_rust`) | `810.21 ms` | `2.60x` | `34.88 MB` |
| 3. SoA / SIMD & Zero-Alloc (`soa_simd`) | `778.07 ms` | `2.71x` | `35.00 MB` |
| 4. LLVM PGO + Fat LTO (`pgo_lto`) | `775.32 ms` | `2.72x` | `35.03 MB` |

### Phase 2 (TerminalEmulator + Buffer + Search + PTY, `bench-term --iters 10`, `6.42 MB` stream + `200` queries)

| Stage | Wall Time (ms) | Speedup vs Java | Peak RSS (MB) |
| :--- | ---: | ---: | ---: |
| 1. Legacy Java (`LegacyTerminalHarness`) | `1307.38 ms` | `1.00x` | `129.45 MB` |
| 2. Initial Safe Rust (`safe_rust`) | `680.38 ms` | `1.92x` | `10.05 MB` |
| 3. ASCII Bulk Fill + Zero-Alloc Pre-Filter (`soa_simd`) | `395.97 ms` | `3.30x` | `10.06 MB` |
| 4. LLVM PGO + Fat LTO (`pgo_lto`, 3-run median) | `390.44 ms` | `3.35x` | `11.66 MB` |

- **Peak Memory Reduction (Phase 2):** **11.1× lower peak RSS** (`11.66 MB` vs `129.45 MB`).
- **A/B Differential Parity:** **50/50** seeds matched (`MAX_ABS_ERROR=0`) across `WCWIDTH`, `KEYHANDLER`, `TERM_STATE`, `TERM_TEXT`, `TERM_STYLES`, `TERM_OUT`, `TERM_SIXEL`, and `TERM_SEARCH`.
- **Verification:** `49/49` tests (`26` unit/integration/proptest/live-PTY + `23` runnable doctests), `0` Clippy warnings (`-D warnings`), `71.37%` workspace LLVM line coverage (`81.5%`–`99.1%` in core search/emulator paths).

## Quick Commands

```bash
# Run all workspace tests (including live /dev/ptmx PTY spawn), doctests, and Clippy
cargo test --workspace --all-targets
cargo test --workspace --doc
cargo clippy --workspace --all-targets -- -D warnings

# Build JNI shared library (host aarch64)
cargo build --release -p debianterm-jni

# Run live host JVM <-> Rust JNI end-to-end verification (Sixel + Tar.xz + RFB + TerminalEmulator + PTY)
javac -source 1.8 -target 1.8 -d parity/java_classes_jni android/RustBridge.java parity/JniBridgeTest.java
java -cp parity/java_classes_jni JniBridgeTest target/release/libdebianterm_core.so

# Run 50-seed Java vs. Rust A/B differential parity (Phase 1 & Phase 2)
python3 parity/run_parity_and_bench.py parity --seeds 50
python3 parity/run_phase2_parity_and_bench.py parity --seeds 50

# Assemble & sign Android Hybrid APK (bundling jniLibs/arm64-v8a/libdebianterm_core.so + automatic Java fallback)
bash android-app/build-apk.sh

# Run full Android/Java verification suite (40 JVM tests covering UI, i18n, Root & PRoot Spaces, Chroot Lifecycle & Orphan Reaping, Upgrade Wizard, Clean Copy & Multi-ABI Rust contract)
(cd android-app && mkdir -p build/test-classes && \
  javac -encoding UTF-8 -cp build/classes:/opt/android-sdk/android.jar:libs/xz-1.9.jar -d build/test-classes tests/VerifyAll.java && \
  java -cp build/test-classes:build/classes:/opt/android-sdk/android.jar:libs/xz-1.9.jar VerifyAll)
```

## Android Hybrid Integration (`android-app/`)

[`android-app/`](android-app/) contains the complete APK source shell wired end-to-end via [`RustBridge.java`](android-app/src/com/debianchroot/term/RustBridge.java) and [`RustTerminalEmulator.java`](android-app/src/com/debianchroot/term/RustTerminalEmulator.java):
- **Full Rust-first hot paths + automatic Java fallback:** [`TerminalEmulator.java`](android-app/src/com/termux/terminal/TerminalEmulator.java), [`TerminalRenderer.java`](android-app/src/com/termux/view/TerminalRenderer.java), [`TerminalSearch.java`](android-app/src/com/debianchroot/term/TerminalSearch.java), [`KeyHandler.java`](android-app/src/com/termux/terminal/KeyHandler.java), [`TerminalSession.java`](android-app/src/com/termux/terminal/TerminalSession.java), [`SixelDecoder.java`](android-app/src/com/termux/terminal/SixelDecoder.java), and [`TarExtractor.java`](android-app/src/com/debianchroot/term/TarExtractor.java) route automatically through `libdebianterm_core.so` when loaded and fall back seamlessly to Java otherwise. [`RfbClient.java`](android-app/src/com/debianchroot/term/RfbClient.java) intentionally keeps `decodeBgrxToPixels` on zero-copy Java ART JIT (`92.77 ms` vs `372.31 ms` for 60×720p frames on Note 10+ due to JNI framebuffer copy overhead).
- **On-device Android 15 ART Benchmarks (Galaxy Note 10+ `SM-N975F`, `app_process64`):** **`6.08×`** faster VT/ANSI/CJK stream ingestion (`645.37 ms` vs `3926.38 ms`, `50,000` lines / `5.72 MB`, `0.00 MB` vs `20.23 MB` emulator Java heap, `26.65 MB` lower peak RSS), **`3.13×`** faster Sixel decode (`10.96 ms` vs `34.26 ms`), **`2.93×`** faster `.tar.xz` extraction (`45.20 ms` vs `132.37 ms`), and **`1.87×`** faster 10k-row scrollback search (`682.57 ms` vs `1277.66 ms`).
- **Full Feature Set (`v2.5.13-rust`):** includes **Streamlined GitHub/Debian Dark UI & Menus** (minimalist Home space cards with live status dots & tonal badges, decluttered terminal top bar with `⋮` quick-action menu, simplified single-level Drawer with inline shortcuts, 3-tab Settings (`Appearance` / `Terminal` / `System`), and unified Root space management with collapsible advanced paths — preserving 100% of the terminal, extra keys, and IME stack), **Fast Single-Pass Root/Chroot Probing** (single `ls -ld /proc/[0-9]*/root` scan instead of ~1,800+ `readlink` forks, same-filesystem `du -shx`, bounded `timeout 2` on `settings`/`device_config`/`su -v`, 20 s watchdog with partial `__DT_ROOT_OK__` acceptance, 3 s negative-cache TTL & root-probe diagnostics for KernelSU Next / Magisk / APatch), **Hardened Root Chroot & Container Lifecycle** (unified global mount namespace `su -mm` across all interactive/background/container operations, KernelSU/APatch UID 0 session tree termination on close, PID-reuse-safe session markers with `DEBIANTERM_SESSION_ID`, 3-tier orphan/zombie reaping preserving `DEBIANTERM_KEEP_ALIVE=1` & persistent daemons, safe auto-unmount guard preventing detached 0-mount namespaces, and in-app process/orphan diagnostics & cleanup), **Full Bilingual Spanish / English UI (`AppI18n` + `res/values` / `res/values-es`)** with automatic system locale detection and instant in-app language switching in Quick Settings (preserving active sessions and live notification locale), **Streaming Anti-Rewind Hardening** (`CSI 0 J` multi-row erase-settle, `150 ms` settle window, PTY burst coalescing, cursor-blink defer guards & Rust `CSI 3 J` restore parity), the **Minimalist Home Screen & Unified Debian Spaces** (create & manage multiple isolated **Debian 13 Trixie** or **Debian 12 Bookworm** spaces across **Root `.img` ext4**, **Root `DIR + Namespaces`**, and **Rootless multi-space PRoot** via `ProotSpaceManager`, plus a simplified navigation drawer, on-demand `🩺` system diagnostics, collapsible `⌨ Terminal` / `🖥 Escritorio` toggle, dedicated monochrome terminal status bar icon, and **pixel-art startup splash screen**), the **Root Multi-Container Manager** (`RootContainerManager` — SELinux-enforcing Android 15 compatibility, cross-format sparse cloning, offline `.img` expansion, and protected `/data/local/debian`), the **In-App Safe Debian Upgrade Wizard** (`DebianUpgradeManager` — package updates & 2-phase `Debian 11→12→13` upgrades with `/etc/apt` rollback, isolated 3rd-party repo reactivation, differential `rc` purge & large `/root` detection), **clean multi-line text copy**, and full **multi-ABI Rust (`arm64-v8a` + `armeabi-v7a`)** support.
- **Verified Android Multi-ABI Binaries (`arm64-v8a` + `armeabi-v7a`, `minSdkVersion 24`):**
  - Bundled at [`android-app/jniLibs/arm64-v8a/libdebianterm_core.so`](android-app/jniLibs/arm64-v8a/libdebianterm_core.so) (`543K`, `ELF64 AArch64`, `DT_NEEDED=[libdl.so, libc.so]`, `LOAD Align 0x4000` 16 KB page-aligned, `44` JNI exports) and [`android-app/jniLibs/armeabi-v7a/libdebianterm_core.so`](android-app/jniLibs/armeabi-v7a/libdebianterm_core.so) (`404K`, `ELF32 ARM`, `DT_NEEDED=[libdl.so, libc.so]`, `44` JNI exports).
  - Linked with `rust-lld` against official AOSP NDK r27d API-24 stubs + static `libunwind.a` (zero `@LIBC_P+` or `UND _Unwind_*` dependencies).
  - Verified live on **Galaxy Note 10+** Android 15 ART + Bionic (`app_process64` + full in-app Root Multi-Container & PRoot Debian 13 upgrade flows): `ALL_JNI_BRIDGE_TESTS_PASSED ver=debianterm-core/0.2.0 (safe-rust+pty+jni) tar_entries=137`, and packaged into `android-app/build/DebianTerm-rust-hybrid.apk` (v2+v3 verified).
- **CI Multi-ABI Builds (`arm64-v8a` & `armeabi-v7a`):** Also automated in [`.github/workflows/android-ndk.yml`](.github/workflows/android-ndk.yml):

```bash
cargo ndk -t arm64-v8a -t armeabi-v7a -o ./android-app/jniLibs build --release -p debianterm-jni
bash android-app/build-apk.sh
```

## Reports & Artifacts

- Phase 1 Blueprint & Infographic: [`docs/BLUEPRINT.md`](docs/BLUEPRINT.md) · [`telemetry/migration_infographic.html`](telemetry/migration_infographic.html) · [`telemetry/migration_telemetry.json`](telemetry/migration_telemetry.json)
- Phase 2 Blueprint & Infographic: [`docs/BLUEPRINT_PHASE2.md`](docs/BLUEPRINT_PHASE2.md) · [`telemetry/phase2_infographic.html`](telemetry/phase2_infographic.html) · [`telemetry/phase2_telemetry.json`](telemetry/phase2_telemetry.json)
