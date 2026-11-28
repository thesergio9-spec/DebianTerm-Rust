import com.debianchroot.term.TerminalSearch;
import com.termux.terminal.KeyHandler;
import com.termux.terminal.SixelImage;
import com.termux.terminal.TerminalBuffer;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.terminal.WcWidth;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic A/B differential parity & baseline benchmark harness for Phase 2
 * DebianTerm Java terminal engine (TerminalEmulator, TerminalBuffer, TerminalRow,
 * TerminalSearch, WcWidth, KeyHandler, TextStyle).
 */
public final class LegacyTerminalHarness {

    static final class SplitMix64 {
        private long state;

        SplitMix64(long seed) {
            this.state = seed;
        }

        long nextLong() {
            state += 0x9E3779B97F4A7C15L;
            long z = state;
            z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
            z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
            return z ^ (z >>> 31);
        }

        int nextInt(int bound) {
            return (int) Long.remainderUnsigned(nextLong(), bound);
        }
    }

    static final class RecordingOutput extends TerminalOutput {
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        int bellCount = 0;
        String lastTitle = "";

        @Override
        public void write(byte[] data, int offset, int count) {
            written.write(data, offset, count);
        }

        @Override
        public void titleChanged(String oldTitle, String newTitle) {
            lastTitle = newTitle == null ? "" : newTitle;
        }

        @Override
        public void onCopyTextToClipboard(String text) {}

        @Override
        public void onPasteTextFromClipboard() {}

        @Override
        public void onBell() {
            bellCount++;
        }

        @Override
        public void onColorsChanged() {}
    }

    static final TerminalSessionClient NOOP_CLIENT = new TerminalSessionClient() {
        @Override public void onTextChanged(TerminalSession changedSession) {}
        @Override public void onTitleChanged(TerminalSession changedSession) {}
        @Override public void onSessionFinished(TerminalSession finishedSession) {}
        @Override public void onCopyTextToClipboard(TerminalSession session, String text) {}
        @Override public void onPasteTextFromClipboard(TerminalSession session) {}
        @Override public void onBell(TerminalSession session) {}
        @Override public void onColorsChanged(TerminalSession session) {}
        @Override public void onTerminalCursorStateChange(boolean state) {}
        @Override public Integer getTerminalCursorStyle() { return 0; }
        @Override public void logError(String tag, String message) {}
        @Override public void logWarn(String tag, String message) {}
        @Override public void logInfo(String tag, String message) {}
        @Override public void logDebug(String tag, String message) {}
        @Override public void logVerbose(String tag, String message) {}
        @Override public void logStackTraceWithMessage(String tag, String message, Exception e) {}
        @Override public void logStackTrace(String tag, Exception e) {}
    };

    private static final int[] SAMPLE_KEYCODES = {
        3, 4, 19, 20, 21, 22, 23, 61, 62, 66, 67, 92, 93, 111, 112,
        120, 121, 122, 123, 124,
        131, 132, 133, 134, 135, 136, 137, 138, 139, 140, 141, 142,
        143, 144, 145, 146, 147, 148, 149, 150, 151, 152, 153,
        154, 155, 156, 157, 158, 159, 160, 161
    };

    private static final int[] KEYMOD_SAMPLES = {
        0,
        KeyHandler.KEYMOD_ALT,
        KeyHandler.KEYMOD_CTRL,
        KeyHandler.KEYMOD_SHIFT,
        KeyHandler.KEYMOD_NUM_LOCK,
        KeyHandler.KEYMOD_ALT | KeyHandler.KEYMOD_CTRL,
        KeyHandler.KEYMOD_SHIFT | KeyHandler.KEYMOD_NUM_LOCK
    };

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("Usage: parity --seed <N> | bench --iters <K>");
        }
        String mode = args[0];
        if ("parity".equals(mode)) {
            long seed = 1L;
            for (int i = 1; i < args.length; i++) {
                if ("--seed".equals(args[i]) && i + 1 < args.length) {
                    seed = Long.parseLong(args[++i]);
                }
            }
            runParity(seed);
        } else if ("bench".equals(mode)) {
            int iters = 5;
            for (int i = 1; i < args.length; i++) {
                if ("--iters".equals(args[i]) && i + 1 < args.length) {
                    iters = Integer.parseInt(args[++i]);
                }
            }
            runBench(iters);
        } else {
            throw new IllegalArgumentException("Unknown mode: " + mode);
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(data);
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String sha256Utf8(String s) throws Exception {
        return sha256Hex(s.getBytes(StandardCharsets.UTF_8));
    }

    private static void runParity(long seed) throws Exception {
        SplitMix64 rng = new SplitMix64(seed);

        // 1. WcWidth parity
        StringBuilder wcSb = new StringBuilder();
        int[] fixedCps = {
            0, 7, 10, 0x20, 0x7E, 0x7F, 0x9F, 0xA0, 0x0300, 0x034F, 0x036F,
            0x061C, 0x1100, 0x115F, 0x200B, 0x200F, 0x2028, 0x202E, 0x2060,
            0x2329, 0x2E80, 0x4E00, 0x9FFF, 0xAC00, 0xD7A3, 0xFE0F, 0xFF01,
            0x1F300, 0x1F600, 0x1F9FF, 0x20000, 0xE0100
        };
        for (int cp : fixedCps) {
            wcSb.append(cp).append(':').append(WcWidth.width(cp)).append(';');
        }
        for (int i = 0; i < 96; i++) {
            int bucket = rng.nextInt(5);
            int cp = switch (bucket) {
                case 0 -> rng.nextInt(0x120);
                case 1 -> 0x0300 + rng.nextInt(0x70);
                case 2 -> 0x4E00 + rng.nextInt(0x5200);
                case 3 -> 0x1F300 + rng.nextInt(0x700);
                default -> 0x2000 + rng.nextInt(0x200);
            };
            wcSb.append(cp).append(':').append(WcWidth.width(cp)).append(';');
        }
        System.out.println("WCWIDTH=" + sha256Utf8(wcSb.toString()));

        // 2. KeyHandler parity
        StringBuilder khSb = new StringBuilder();
        for (int kc : SAMPLE_KEYCODES) {
            int km = KEYMOD_SAMPLES[rng.nextInt(KEYMOD_SAMPLES.length)];
            boolean cApp = (rng.nextInt(2) == 1);
            boolean kApp = (rng.nextInt(2) == 1);
            String seq = KeyHandler.getCode(kc, km, cApp, kApp);
            khSb.append(kc).append(',').append(km).append(',').append(cApp).append(',').append(kApp)
                .append('=').append(seq == null ? "<null>" : seq).append('|');
        }
        System.out.println("KEYHANDLER=" + sha256Utf8(khSb.toString()));

        // 3. TerminalEmulator + Buffer + Sixel + Anti-Rewind + Search parity
        int cols = 40 + (int) (seed % 17);
        int rows = 12 + (int) (seed % 6);
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator emu = new TerminalEmulator(out, cols, rows, 10, 20, 400, NOOP_CLIENT);

        StringBuilder stream = new StringBuilder();
        // Phase A: Title, colors, wrapping lines, UTF-8 CJK + combining + line drawing, planted markers
        stream.append("\u001b]2;TermSeed-").append(seed).append("\u0007");
        int linesCount = 18 + rng.nextInt(12);
        for (int i = 0; i < linesCount; i++) {
            int fg = 31 + (i % 7);
            int bg = 40 + ((i + (int) seed) % 7);
            stream.append("\u001b[").append(fg).append(';').append(bg);
            if (i % 3 == 0) stream.append(";1;4");
            if (i % 5 == 0) stream.append(";38;2;").append((i * 37) % 256).append(';').append((i * 73) % 256).append(";200");
            stream.append('m');
            if (i % 4 == 0) {
                stream.append("FIND_").append(seed).append("_line_").append(i).append(" cafe\u0301 \u4E2D\u6587 ");
            } else {
                stream.append("row_").append(i).append("_").append("ABCD".repeat(1 + rng.nextInt(cols / 4 + 3)));
            }
            if (i % 6 == 0) {
                stream.append("\u001b(0lqqk\u001b(B");
            }
            stream.append("\u001b[0m\r\n");
        }
        // Phase B: Cursor moves, scroll region, erases, insert/delete, tab stops, DECSET
        stream.append("\u001b[2;").append(rows - 2).append("r");
        stream.append("\u001b[4;6HINS");
        stream.append("\u001b[2@\u001b[1P");
        stream.append("\u001b[r");
        stream.append("\u001b[?1h\u001b[?7h\u001b[?25h\u001b[?1000h\u001b[?1006h\u001b[?2004h");
        stream.append("\u0007"); // Bell

        // Phase C: Device queries
        stream.append("\u001b[c");
        stream.append("\u001b[>c");
        stream.append("\u001b[6n");
        stream.append("\u001b[?6n");
        stream.append("\u001b[?2026$p");
        stream.append("\u001b[?1;1S");
        stream.append("\u001bP$qm\u001b\\");
        stream.append("\u001bP+q544e\u001b\\");

        // Phase D: Inline Sixel DCS (cleared by CSI 2J+3J), then CSI 3J scrollback clear, then retained Sixel + transcript rows
        stream.append("\u001b[3;2H");
        stream.append("\u001bPq\"1;1;8;6#0;2;100;0;0#0~~~\u001b\\");
        stream.append("\u001b[?2026h\u001b[1;1H\u001b[2J\u001b[3JFrameUpdated-").append(seed).append(" FIND\u001b[?2026l\r\n");
        stream.append("\u001b[2;3H\u001bPq\"1;1;12;12#1;2;20;80;90#1~~~~~~\u001b\\\r\n");
        for (int k = 0; k < rows + 12; k++) {
            stream.append("FIND_AFTER_").append(seed).append('_').append(k).append(" \u4E2D\u6587\r\n");
        }

        byte[] rawBytes = stream.toString().getBytes(StandardCharsets.UTF_8);
        // Feed in irregular chunks to exercise UTF-8 & escape cross-chunk boundaries
        int pos = 0;
        while (pos < rawBytes.length) {
            int step = Math.min(rawBytes.length - pos, 1 + rng.nextInt(17));
            byte[] slice = Arrays.copyOfRange(rawBytes, pos, pos + step);
            emu.append(slice, slice.length);
            pos += step;
        }
        emu.resolvePendingClearScrollRestore();

        // Phase E: Alt-screen roundtrip + mouse event + viewport pan + resize
        byte[] altBytes = "\u001b[?1049hALT_BUF\r\n\u001b[?1049l".getBytes(StandardCharsets.UTF_8);
        emu.append(altBytes, altBytes.length);
        emu.sendMouseEvent(0, 4, 3, true);
        emu.sendMouseEvent(0, 4, 3, false);

        int visualRows = Math.max(4, rows - 3);
        emu.setVisualRows(visualRows);
        emu.freezeViewportAtOffset(1.0);

        if ((seed & 1L) == 0L) {
            emu.resize(cols, rows + 2, 10, 20);
        } else {
            emu.resize(Math.max(20, cols - 4), rows + 1, 10, 20);
        }

        TerminalBuffer buf = emu.getScreen();
        System.out.printf(
            Locale.ROOT,
            "TERM_STATE=row=%d,col=%d,alt=%d,top=%d,maxTop=%d,sync=%d,vp=%.2f,cursorStyle=%d,title=%s,bell=%d,txRows=%d,baseAbs=%d%n",
            emu.getCursorRow(),
            emu.getCursorCol(),
            emu.isAlternateBufferActive() ? 1 : 0,
            emu.getTopRow(),
            emu.getMaxTopRow(),
            emu.isSynchronizedOutputActive() ? 1 : 0,
            emu.getViewportOffset(),
            emu.getCursorStyle(),
            emu.getTitle() == null ? "" : emu.getTitle(),
            out.bellCount,
            buf.getActiveTranscriptRows(),
            buf.getBaseAbsoluteRow()
        );

        String transcript = buf.getTranscriptTextWithFullLinesJoined();
        System.out.println("TERM_TEXT=" + sha256Utf8(transcript));

        int startExt = -buf.getActiveTranscriptRows();
        // Read active screen + transcript styles carefully up to screen cols
        int screenCols = (seed & 1L) == 0L ? cols : Math.max(20, cols - 4);
        int screenRowsNow = (seed & 1L) == 0L ? rows + 2 : rows + 1;
        ByteBuffer styleBuf = ByteBuffer.allocate(Math.max(1, (buf.getActiveTranscriptRows() + screenRowsNow) * screenCols * 8))
            .order(ByteOrder.BIG_ENDIAN);
        for (int r = startExt; r < screenRowsNow; r++) {
            for (int c = 0; c < screenCols; c++) {
                styleBuf.putLong(buf.getStyleAt(r, c));
            }
        }
        System.out.println("TERM_STYLES=" + sha256Hex(Arrays.copyOf(styleBuf.array(), styleBuf.position())));
        System.out.println("TERM_OUT=" + sha256Hex(out.written.toByteArray()));

        List<SixelImage> sixels = buf.getSixelImages();
        ByteArrayOutputStream sixelMeta = new ByteArrayOutputStream();
        DataOutputStream sdos = new DataOutputStream(sixelMeta);
        for (SixelImage img : sixels) {
            sdos.writeInt(img.widthPx);
            sdos.writeInt(img.heightPx);
            sdos.writeLong(img.anchorAbsoluteRow);
            sdos.writeInt(img.anchorCol);
            sdos.writeInt(img.rowSpan);
            sdos.writeInt(img.colSpan);
            for (int px : img.pixels) sdos.writeInt(px);
        }
        sdos.flush();
        System.out.println("TERM_SIXEL=count=" + sixels.size() + ",sha=" + sha256Hex(sixelMeta.toByteArray()));

        List<TerminalSearch.Match> matches = TerminalSearch.search(emu, "FIND", true);
        StringBuilder msb = new StringBuilder();
        for (TerminalSearch.Match m : matches) {
            msb.append(m.absoluteRow).append(':').append(m.externalRow).append(':')
               .append(m.startCol).append('-').append(m.endCol).append('|');
        }
        System.out.println("TERM_SEARCH=" + sha256Utf8(msb.toString()));
    }

    private static void runBench(int iters) throws Exception {
        // Build deterministic ~500 KB VT100+UTF8+color stream once outside timed loop
        StringBuilder payloadSb = new StringBuilder(550_000);
        for (int i = 0; i < 6500; i++) {
            if (i % 100 == 0) {
                payloadSb.append("\u001b[38;2;255;85;85;1m[ERROR ").append(i).append("]\u001b[0m ");
            } else {
                payloadSb.append("\u001b[32;40mINFO[").append(i).append("]\u001b[0m ");
            }
            payloadSb.append("debian-arm64 worker packet seq=").append(i)
                .append(" status=OK latency=1.24ms cafe\u0301 \u4E2D\u6587\r\n");
            if (i % 500 == 499) {
                payloadSb.append("\u001b[1;1H\u001b[K");
            }
        }
        byte[] payload = payloadSb.toString().getBytes(StandardCharsets.UTF_8);

        // Warmup 1 iteration
        long sink = benchOnce(payload);

        long t0 = System.nanoTime();
        long digestAcc = 0;
        for (int it = 0; it < iters; it++) {
            digestAcc = Long.rotateLeft(digestAcc, 7) ^ (benchOnce(payload) + (it + 1L));
        }
        double totalMs = (System.nanoTime() - t0) / 1_000_000.0;
        long totalBytes = (long) payload.length * iters;
        System.out.printf(
            Locale.ROOT,
            "JAVA_BENCH_ITERS=%d TOTAL_MS=%.2f OPS_BYTES=%d DIGEST=%016x%n",
            iters, totalMs, totalBytes, digestAcc ^ (sink & 1L)
        );
    }

    private static long benchOnce(byte[] payload) {
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator emu = new TerminalEmulator(out, 80, 24, 10, 20, 2000, NOOP_CLIENT);
        emu.append(payload, payload.length);
        long acc = emu.getCursorRow() * 31L + emu.getCursorCol();
        for (int q = 0; q < 20; q++) {
            acc += TerminalSearch.search(emu, "ERROR", true).size();
        }
        return acc + emu.getScreen().getActiveTranscriptRows();
    }
}
