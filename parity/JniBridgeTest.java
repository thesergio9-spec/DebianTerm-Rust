import com.debianchroot.term.RustBridge;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Live host JVM -> Rust JNI end-to-end integration test against libdebianterm_core.so.
 */
public final class JniBridgeTest {

    private static void require(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        String soPath = args.length > 0
            ? args[0]
            : "/root/debian-termux-rs/target/release/libdebianterm_core.so";
        String tarFixturePath = args.length > 1
            ? args[1]
            : "/root/debian-termux-rs/parity/fixtures/bench_fixture.tar.xz";
        String tmpBase = System.getProperty("java.io.tmpdir");
        if (tmpBase == null || tmpBase.isEmpty() || !new File(tmpBase).isDirectory()) {
            tmpBase = new File("/data/local/tmp").isDirectory() ? "/data/local/tmp" : "/tmp";
        }
        String shellBin = new File("/bin/sh").canExecute() ? "/bin/sh" : "/system/bin/sh";
        require(RustBridge.ensureLoadedFromPath(soPath), "Could not load " + soPath);

        // 1. Version & stateless helpers
        String ver = RustBridge.nativeCoreVersion();
        require(ver != null && ver.contains("debianterm-core/0.2.0"), "Bad version: " + ver);
        require(RustBridge.nativeWcWidth('A') == 1, "wcwidth('A')");
        require(RustBridge.nativeWcWidth(0x0301) == 0, "wcwidth(0x0301)");
        require(RustBridge.nativeWcWidth(0x4E2D) == 2, "wcwidth(CJK)");
        String upApp = RustBridge.nativeKeyGetCode(19, 0, true, false);
        require("\u001bOA".equals(upApp), "nativeKeyGetCode DPAD_UP app=" + upApp);

        // 2. Sixel decode
        byte[] sixelPayload = "\"1;1;8;6#0;2;100;0;0#0~~~".getBytes(StandardCharsets.US_ASCII);
        int[] decodedSixel = RustBridge.nativeDecodeSixel(sixelPayload, false, 0xFF000000);
        require(decodedSixel != null && decodedSixel.length == 2 + decodedSixel[0] * decodedSixel[1],
            "nativeDecodeSixel length mismatch");

        // 3. Tar.xz extract + deleteRecursivelyNoFollow
        File tmpExtract = Files.createTempDirectory(new File(tmpBase).toPath(), "dt-jni-tar-").toFile();
        long extracted = RustBridge.nativeExtractTarXz(
            tarFixturePath,
            tmpExtract.getAbsolutePath(),
            true
        );
        require(extracted > 0, "Expected extracted entries > 0, got " + extracted);
        require(RustBridge.nativeDeleteRecursivelyNoFollow(tmpExtract.getAbsolutePath()),
            "nativeDeleteRecursivelyNoFollow failed");
        require(!tmpExtract.exists(), "tmpExtract still exists after deleteRecursivelyNoFollow");

        // 4. RFB BGRX -> ARGB decode
        byte[] bgrx = new byte[] { 0x33, 0x22, 0x11, 0x00, 0x77, 0x66, 0x55, 0x00 };
        int[] fb = new int[4];
        require(RustBridge.nativeDecodeRfbBgrx(bgrx, fb, 2, 2, 0, 0, 2, 1), "nativeDecodeRfbBgrx returned false");
        require(fb[0] == 0xFF112233 && fb[1] == 0xFF556677, "BGRX pixel mismatch");

        // 5. Full TerminalEmulator JNI lifecycle
        long h = RustBridge.nativeTermCreate(60, 18, 10, 20, 200);
        require(h > 0, "Invalid term handle");

        StringBuilder vt = new StringBuilder();
        vt.append("\u001b]2;JniTitle\u0007");
        vt.append("\u001b]52;c;aGVsbG8=\u0007");
        vt.append("\u001b[?2026h\u001b[?2026$p\u001b[?2026l");
        vt.append("\u001b[c");
        vt.append("\u001b[38;2;255;80;20mFIND_JNI cafe\u0301 \u4E2D\u6587\u001b[0m\r\n");
        for (int i = 0; i < 24; i++) {
            vt.append("LOG_LINE_").append(i).append("\r\n");
        }
        vt.append("\u001b[3;2H\u001bPq\"1;1;8;6#0;2;100;0;0#0~~~\u001b\\\r\n");

        byte[] appendSlice = (vt.toString() + "EXTRA_IGNORED").getBytes(StandardCharsets.UTF_8);
        byte[] replies = RustBridge.nativeTermAppendLen(h, appendSlice, vt.toString().getBytes(StandardCharsets.UTF_8).length);
        require(replies != null, "nativeTermAppendLen replies null");
        String replyStr = new String(replies, StandardCharsets.UTF_8);
        require(replyStr.contains("\u001b[?2026;1$y"), "Missing DECRQM reply: " + replyStr);
        require(replyStr.contains("\u001b[?64;"), "Missing DA1 reply: " + replyStr);

        int[] st = RustBridge.nativeTermGetState(h);
        require(st != null && st.length == 15, "Expected 15 state ints");
        require((st[12] & (1 << 7)) != 0, "Cursor enabled bit 7 should be set");
        require((st[12] & (1 << 8)) != 0, "Sixel enabled bit 8 should be set");
        require(st[13] == 18, "Visual rows should be 18, got " + st[13]);

        RustBridge.nativeTermSetCursorStyle(h, 2);
        RustBridge.nativeTermSetSixelEnabled(h, false);
        int[] customPal = RustBridge.nativeTermGetPalette(h);
        customPal[258] = 0xFF123456;
        RustBridge.nativeTermSetPalette(h, customPal);
        int[] st2 = RustBridge.nativeTermGetState(h);
        require(st2[2] == 2, "Cursor style should be 2");
        require((st2[12] & (1 << 8)) == 0, "Sixel enabled bit 8 should now be cleared");
        RustBridge.nativeTermSetSixelEnabled(h, true);
        require(RustBridge.nativeTermGetPalette(h)[258] == 0xFF123456, "Custom palette should persist");
        RustBridge.nativeTermHasRecentOutputScroll(h, 1_000_000_000L);
        require("JniTitle".equals(RustBridge.nativeTermGetTitle(h)), "Title mismatch");
        require("hello".equals(RustBridge.nativeTermPopClipboard(h)), "Clipboard pop 1 mismatch");
        require(RustBridge.nativeTermPopClipboard(h) == null, "Clipboard pop 2 expected null");

        int[] palette = RustBridge.nativeTermGetPalette(h);
        require(palette != null && palette.length == 259, "Palette len mismatch");

        String[] rowsText = RustBridge.nativeTermGetRowsText(h, 0, 18);
        long[] rowsStyles = RustBridge.nativeTermGetRowsStyles(h, 0, 18);
        require(rowsText != null && rowsText.length == 18, "rowsText len");
        require(rowsStyles != null && rowsStyles.length == 18 * 60, "rowsStyles len");

        int[] sMeta = RustBridge.nativeTermGetSixelMeta(h);
        require(sMeta != null && sMeta.length >= 7, "Expected attached Sixel meta");
        int[] sPx = RustBridge.nativeTermGetSixelPixels(h, 0);
        require(sPx != null && sPx.length == sMeta[0] * sMeta[1], "Attached Sixel pixels len");

        int[] searchHits = RustBridge.nativeTermSearch(h, "FIND_JNI", true);
        require(searchHits != null && searchHits.length == 4, "Expected 1 search hit (4 ints)");
        String transcript = RustBridge.nativeTermGetTranscript(h);
        require(transcript != null && transcript.contains("FIND_JNI"), "Transcript missing FIND_JNI");
        String sel = RustBridge.nativeTermGetSelectedText(h, 0, -st[9], 59, 17, true, true);
        require(sel != null && sel.contains("LOG_LINE_0"), "Selected text missing LOG_LINE_0");

        // Viewport & input controls
        RustBridge.nativeTermSetVisualRows(h, 12);
        RustBridge.nativeTermFreezeViewportAtOffset(h, -2.0);
        require(RustBridge.nativeTermGetViewportOffset(h) <= 0.0, "Viewport freeze offset");
        RustBridge.nativeTermPinViewportToBottom(h);
        RustBridge.nativeTermToggleAutoScrollDisabled(h);
        RustBridge.nativeTermToggleAutoScrollDisabled(h);
        RustBridge.nativeTermResolvePendingClearScrollRestore(h);
        RustBridge.nativeTermGetDeferredScreenUpdateDelayMs(h);
        RustBridge.nativeTermClearScrollCounter(h);
        RustBridge.nativeTermSetCursorBlink(h, true, true);

        byte[] pasteOut = RustBridge.nativeTermPaste(h, "\u001bpwd\r\n");
        require(pasteOut != null && "pwd\r".equals(new String(pasteOut, StandardCharsets.UTF_8)), "Paste mismatch");
        byte[] mouseOut = RustBridge.nativeTermSendMouseEvent(h, 0, 2, 3, true);
        require(mouseOut != null && mouseOut.length >= 6, "Mouse out mismatch");

        RustBridge.nativeTermResize(h, 48, 20, 10, 20);
        RustBridge.nativeTermReset(h);
        RustBridge.nativeTermDestroy(h);

        // 6. POSIX PTY lifecycle via JNI
        int[] pidOut = new int[1];
        String[] shArgs = new String[] { shellBin, "-c", "echo JNI_PTY_OK; exit 0" };
        String[] shEnv = new String[] { "PATH=/system/bin:/usr/bin:/bin", "TERM=xterm-256color" };
        int ptyFd = RustBridge.nativeCreateSubprocess(shellBin, tmpBase, shArgs, shEnv, pidOut, 24, 80, 10, 20);
        if (ptyFd >= 0) {
            RustBridge.nativeSetPtyWindowSize(ptyFd, 28, 90, 10, 20);
            int exitCode = RustBridge.nativeWaitFor(pidOut[0]);
            RustBridge.nativeClose(ptyFd);
            require(exitCode == 0, "PTY child exited with " + exitCode);
        } else {
            System.out.println("NOTE: PTY skipped in this sandbox (/dev/ptmx returned -1)");
        }

        System.out.println("ALL_JNI_BRIDGE_TESTS_PASSED ver=" + ver + " tar_entries=" + extracted);
    }
}
