import com.debianchroot.term.AppI18n;
import com.debianchroot.term.BackupManager;
import com.debianchroot.term.BootReceiver;
import com.debianchroot.term.ChrootInstaller;
import com.debianchroot.term.ChrootManager;
import com.debianchroot.term.DebianDocumentsProvider;
import com.debianchroot.term.DebianTermService;
import com.debianchroot.term.DebianUpgradeManager;
import com.debianchroot.term.DesktopManager;
import com.debianchroot.term.ExtraKeysBarView;
import com.debianchroot.term.PhantomProcessManager;
import com.debianchroot.term.ProotManager;
import com.debianchroot.term.ProotSpaceManager;
import com.debianchroot.term.RfbClient;
import com.debianchroot.term.RootContainerManager;
import com.debianchroot.term.SnippetManager;
import com.debianchroot.term.SpaceBindMount;
import com.debianchroot.term.SpaceImportManager;
import com.debianchroot.term.SpaceServiceManager;
import com.debianchroot.term.SystemRequirements;
import com.debianchroot.term.TarExtractor;
import com.debianchroot.term.TerminalSearch;
import com.debianchroot.term.TerminalSettings;
import com.termux.terminal.SixelDecoder;
import com.termux.terminal.SixelImage;
import com.termux.terminal.TerminalColorScheme;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.x11.CmdEntryPoint;
import com.termux.x11.ICmdEntryInterface;
import com.termux.x11.LorieView;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;

/**
 * JVM verification suite for DebianTerm:
 * 1) DECSET 2026 synchronized output + DECRQM query
 * 2) Soft-keyboard main-screen pan without PTY resize / scrollback loss
 * 3) Live LXC Debian bookworm/trixie index & SHA256SUMS parsing
 * 4) Generated /data/local/bin/debian entry script syntax, session counter & auto-unmount trap
 * 5) Color schemes validation against TerminalColorScheme
 * 6) SystemRequirements evaluation (root, non-root PRoot, low storage, old Android)
 * 7) TarExtractor (permissions, symlinks, hardlinks, PAX long path, dev skip, traversal block, safe delete)
 * 8) Generated PRoot launcher script syntax and flags
 * 9) Graceful session shutdown API (SIGHUP/SIGTERM -> SIGKILL fallback)
 * 10) Graphical DesktopManager scripts (XFCE4/LXDE VNC, Termux:X11)
 * 11) Pure-Java RFB 3.8 client protocol (Raw + Zlib + CopyRect + CutText + input)
 * 12) Session numbering reuse & lifecycle API (lowest available #N, SessionKind, pruning)
 * 13) WakeLock + WifiLock + AutoWakeLock + Doze/Notifications API & Manifest permissions
 * 14) setup-storage permissions, ProotManager ~/storage symlinks, CLI script & /sdcard bindings
 * 15) PhantomProcessManager status parsing & ADB mitigation command generation
 * 16) TerminalSearch anchored-row search across scrollback, case sensitivity, wide chars & TerminalView API
 * 17) SnippetManager defaults, escaped serialization round-trip & Gboard TextInput listener contract
 * 18) DebianDocumentsProvider (SAF) path traversal guard, external symlink blocking, MIME types & Manifest
 * 19) BackupManager pure-Java .tar.gz round-trip (perms, PAX >110 chars, symlinks, exclusions, metadata)
 * 20) ExtraKeysBarView custom spec/presets parser, bundled Nerd Font TTF & Phase 2 settings API
 * 21) BootReceiver autostart mode resolution, POSIX boot script (sh -n) & Manifest BOOT_COMPLETED
 * 22) SixelDecoder pure-Java parser (RGB, HLS, raster attributes, RLE repeat, safety bounds)
 * 23) TerminalEmulator Sixel DCS integration (DA1 ;4, XTSMGRAPHICS, cursor/scrollback anchoring, alt-screen, clear)
 */
public final class VerifyAll {

    private static final class RecordingOutput extends TerminalOutput {
        final ByteArrayOutputStream written = new ByteArrayOutputStream();

        @Override
        public void write(byte[] data, int offset, int count) {
            written.write(data, offset, count);
        }

        @Override public void titleChanged(String oldTitle, String newTitle) {}
        @Override public void onCopyTextToClipboard(String text) {}
        @Override public void onPasteTextFromClipboard() {}
        @Override public void onBell() {}
        @Override public void onColorsChanged() {}

        String drainAscii() {
            String s = new String(written.toByteArray(), StandardCharsets.UTF_8);
            written.reset();
            return s;
        }
    }

    private static final class StubSessionClient implements TerminalSessionClient {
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
    }

    private static void check(boolean condition, String msg) {
        if (!condition) {
            throw new AssertionError("FAILED: " + msg);
        }
    }

    private static void feed(TerminalEmulator em, String text) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        em.append(b, b.length);
    }

    public static void main(String[] args) throws Exception {
        testDecset2026();
        testViewportPanWithoutPtyResize();
        testLxcIndexAndSha256();
        testGeneratedEntryScript();
        testColorSchemes();
        testSystemRequirements();
        testTarExtractor();
        testProotLauncherScript();
        testGracefulCloseApi();
        testDesktopManagerScripts();
        testRfbClientProtocol();
        testSessionNumberingAndLifecycleApi();
        testWakeLockAndPowerApi();
        testSetupStorageAndProotBindings();
        testPhantomProcessParser();
        testTerminalSearch();
        testSnippetManagerSerialization();
        testDocumentsProviderSafety();
        testBackupManagerTarGzRoundTrip();
        testExtraKeysCustomSpecAndFonts();
        testBootAutostartLogicAndManifest();
        testSixelDecoderCore();
        testTerminalEmulatorSixelIntegration();
        testLargeSyncRedrawAndEraseSettleAntiRewind();
        testScrolledUpPreservedAcrossCsi3jRedrawAndTranscriptCapacity();
        testSafeAppExitOnLastShellExit();
        testRootExecCommandFallback();
        testBuiltInNativeX11JniContract();
        testDesktopOrientationAndResolution();
        testDesktopCleanupAndLiveVncResize();
        testPowerAndResourceOptimizations();
        testSingleShotRootProbeAndCache();
        testMouseTrackingMutualExclusionAndScrollSelectionContract();
        testDebianUpgradeManager();
        testRootContainerManager();
        testCleanMultiLineSelectionCopy();
        testRustHybridNativeCoreContract();
        testProotSpaceManagerAndUnifiedSpacesContract();
        testBilingualLocalizationContract();
        testChrootLifecycleHardeningAndOrphanReaping();
        testNativeRuntimeHelperAndMultiDistroCatalog();
        testCustomBindMountsAndSpaceServicesContract();
        testNativeSpaceImporterContract();
        testMultiSpaceConcurrencyAndIsolationContract();
        testTerminalSelectionCopyPasteAndImeHardening();
        System.out.println("ALL 45 VERIFICATION TESTS PASSED.");
    }

    private static void testDecset2026() {
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 80, 24, 10, 20, 2000, new StubSessionClient());

        check(!em.isSynchronizedOutputActive(), "DECSET 2026 should start inactive");

        feed(em, "\033[?2026$p");
        String replyOff = out.drainAscii();
        check("\033[?2026;2$y".equals(replyOff), "Expected DECRQM off reply, got: " + replyOff.replace("\033", "<ESC>"));

        feed(em, "\033[?2026h");
        check(em.isSynchronizedOutputActive(), "DECSET 2026 should become active after CSI ? 2026 h");

        feed(em, "\033[?2026$p");
        String replyOn = out.drainAscii();
        check("\033[?2026;1$y".equals(replyOn), "Expected DECRQM on reply, got: " + replyOn.replace("\033", "<ESC>"));

        feed(em, "\033[?2026l");
        check(!em.isSynchronizedOutputActive(), "DECSET 2026 should deactivate after CSI ? 2026 l");
        System.out.println("[PASS] Test 1: DECSET 2026 synchronized output + DECRQM");
    }

    private static void testViewportPanWithoutPtyResize() {
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 80, 40, 10, 20, 2000, new StubSessionClient());

        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 100; i++) {
            sb.append("line-").append(i).append("\r\n");
        }
        feed(em, sb.toString());

        int beforeActiveTranscript = em.getScreen().getActiveTranscriptRows();
        check(beforeActiveTranscript >= 60, "Expected abundant scrollback rows, got: " + beforeActiveTranscript);
        check(em.mRows == 40, "Expected PTY mRows=40 before keyboard open");

        // Simulate soft keyboard opening: only visual rows shrink from 40 -> 20, PTY mRows stays 40
        em.setVisualRows(20);
        check(em.mRows == 40, "PTY mRows must remain 40 (no SIGWINCH/TerminalBuffer.resize)");
        check(em.getVisualRows() == 20, "Visual rows should be 20");
        check(em.getMaxTopRow() > 0, "Expected positive maxTopRow when keyboard shrinks viewport, got: " + em.getMaxTopRow());
        check(em.getScreen().getActiveTranscriptRows() == beforeActiveTranscript,
            "Scrollback rows must stay intact across keyboard open");

        String tailText = em.getScreen().getSelectedText(0, em.getMaxTopRow(), 79, em.getMaxTopRow() + 19);
        check(tailText.contains("line-100"), "Bottom pan viewport should keep showing latest prompt/output");

        // Simulate soft keyboard closing: visual rows expand back to 40
        em.setVisualRows(40);
        check(em.getMaxTopRow() == 0, "Expected maxTopRow==0 after keyboard closes");
        System.out.println("[PASS] Test 2: Viewport pan without PTY resize / rewind (scrollback=" + beforeActiveTranscript + " rows)");
    }

    private static void testLxcIndexAndSha256() throws Exception {
        String index = fetchText("https://images.linuxcontainers.org/meta/1.0/index-system");
        String bookwormPath = ChrootInstaller.parseLxcIndex(index, "bookworm", "arm64");
        String trixiePath = ChrootInstaller.parseLxcIndex(index, "trixie", "arm64");

        check(bookwormPath != null && bookwormPath.endsWith("/"), "Invalid bookworm arm64 path: " + bookwormPath);
        check(trixiePath != null && trixiePath.endsWith("/"), "Invalid trixie arm64 path: " + trixiePath);

        String sums = fetchText("https://images.linuxcontainers.org" + bookwormPath + "SHA256SUMS");
        String sha = ChrootInstaller.parseSha256Sums(sums, "rootfs.tar.xz");
        check(sha != null && sha.matches("^[0-9a-f]{64}$"), "Invalid SHA-256 parsed: " + sha);

        System.out.println("[PASS] Test 3: LXC parser (bookworm=" + bookwormPath + ", trixie=" + trixiePath + ", sha256=" + sha.substring(0, 12) + "...)");
    }

    private static void testGeneratedEntryScript() throws Exception {
        String script = ChrootManager.generateEntryScript("/data/local/debian");
        check(script.contains("env -i"), "Entry script must use env -i");
        check(!script.contains("TERMUX_"), "Entry script must not pass TERMUX_ variables");
        check(script.contains("CHROOT='/data/local/debian'"), "Entry script must set CHROOT='/data/local/debian'");
        check(script.contains("SESSION_DIR='/dev/chroot_sessions'"), "Default chroot must use /dev/chroot_sessions");
        check(script.contains("cleanup_session"), "Entry script must define cleanup_session");
        check(script.contains("CLEANED_UP"), "Entry script must include CLEANED_UP guard");
        check(script.contains("trap cleanup_session EXIT HUP INT TERM"), "Entry script must trap EXIT HUP INT TERM");
        check(script.contains("umount_chroot"), "Entry script must call umount_chroot");
        check(script.contains("cleanup_orphans"), "Entry script must define cleanup_orphans");
        check(script.contains("/comm") && script.contains("opencode-pty"),
            "Entry script must match the opencode-pty executable via /proc/PID/comm");
        int umountIdx = script.indexOf("umount_chroot()");
        check(umountIdx >= 0 && script.indexOf("cleanup_orphans", umountIdx) > umountIdx,
            "umount_chroot must call cleanup_orphans before unmounting");
        // Interactive block must NOT exec env -i so trap/cleanup runs on bash exit
        String tail = script.substring(script.indexOf("trap cleanup_session"));
        check(!tail.contains("exec env -i"), "Interactive launch must not use exec env -i");

        String customScript = ChrootManager.generateEntryScript("/data/local/deb2");
        check(customScript.contains("SESSION_DIR='/dev/chroot_sessions/_data_local_deb2'"),
            "Custom chroot must isolate SESSION_DIR per path");

        Path tmp = Paths.get("/tmp/test-debian-script.sh");
        Files.write(tmp, script.getBytes(StandardCharsets.UTF_8));
        try {
            Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
            int rc = p.waitFor();
            check(rc == 0, "sh -n failed with exit code " + rc);
        } finally {
            Files.deleteIfExists(tmp);
        }
        System.out.println("[PASS] Test 4: Generated root entry script syntax (sh -n), session counter & auto-unmount trap");
    }

    private static void testColorSchemes() {
        for (String id : TerminalSettings.ALL_SCHEME_IDS) {
            Properties props = TerminalSettings.getColorProperties(id);
            TerminalColorScheme scheme = new TerminalColorScheme();
            scheme.updateWith(props);
        }
        System.out.println("[PASS] Test 5: All " + TerminalSettings.ALL_SCHEME_IDS.length + " color schemes parsed by TerminalColorScheme");
    }

    private static void testSystemRequirements() {
        SystemRequirements.Report rootOk = SystemRequirements.evaluateBaseChecks(
            35, "15", "arm64-v8a", 8192, 4096, 20000, 64000,
            true, true, true, "/debug_ramdisk/su", "27.0:MAGISKSU", true, false);
        check(rootOk.meetsMinimumRequirements(), "Root device should meet minimum requirements");
        check(rootOk.hasEnoughStorageForInstall(), "20GB should be enough for install");
        check(rootOk.canUseRootPath(), "Should allow root path");
        check(rootOk.canUseProotPath(), "Should allow PRoot path");
        check(TerminalSettings.MODE_ROOT.equals(rootOk.recommendedMode()), "Root should be recommended when available");

        SystemRequirements.Report noRoot = SystemRequirements.evaluateBaseChecks(
            34, "14", "arm64-v8a", 4096, 2048, 5000, 32000,
            true, true, false, "", "", true, false);
        check(!noRoot.canUseRootPath(), "Non-root should not enable root path");
        check(noRoot.canUseProotPath(), "Non-root should enable PRoot path");
        check(TerminalSettings.MODE_PROOT.equals(noRoot.recommendedMode()), "PRoot must be recommended when no root");
        check(findItem(noRoot, "root").status == SystemRequirements.Status.INFO, "Root item should be INFO when absent");

        SystemRequirements.Report lowStorage = SystemRequirements.evaluateBaseChecks(
            34, "14", "arm64-v8a", 4096, 1500, 400, 32000,
            true, true, false, "", "", true, false);
        check(!lowStorage.hasEnoughStorageForInstall(), "400 MB must fail install storage threshold");
        check(findItem(lowStorage, "storage").status == SystemRequirements.Status.FAIL, "Storage item should be FAIL");

        SystemRequirements.Report oldOs = SystemRequirements.evaluateBaseChecks(
            21, "5.0", "arm64-v8a", 4096, 1500, 5000, 32000,
            true, true, false, "", "", true, false);
        check(!oldOs.meetsMinimumRequirements(), "API 21 must fail minimum OS check");
        check(findItem(oldOs, "os").status == SystemRequirements.Status.FAIL, "OS item should be FAIL");

        System.out.println("[PASS] Test 6: SystemRequirements evaluation (root, non-root PRoot, low storage, old Android)");
    }

    private static SystemRequirements.CheckItem findItem(SystemRequirements.Report r, String id) {
        for (SystemRequirements.CheckItem item : r.items) {
            if (id.equals(item.id)) return item;
        }
        throw new AssertionError("Missing check item: " + id);
    }

    private static void testTarExtractor() throws Exception {
        ByteArrayOutputStream tarBytes = new ByteArrayOutputStream();
        // 1. Read-only directory 0555 -> must become writable by owner (0700 bits)
        writeTarEntry(tarBytes, "sub/", '5', 0555, "", new byte[0]);
        // 2. Read-only regular file 0400 -> must become u+rw
        byte[] content = "hola-debian12\n".getBytes(StandardCharsets.UTF_8);
        writeTarEntry(tarBytes, "sub/hello.txt", '0', 0400, "", content);
        // 3. Symlink sub/link.txt -> hello.txt
        writeTarEntry(tarBytes, "sub/link.txt", '2', 0777, "hello.txt", new byte[0]);
        // 4. Hardlink sub/hard.txt -> sub/hello.txt
        writeTarEntry(tarBytes, "sub/hard.txt", '1', 0644, "sub/hello.txt", new byte[0]);
        // 5. PAX extended header (> 120 chars path)
        String longPath = "very/long/directory/structure/for/testing/pax/extended/header/"
            + "more_segments_to_exceed_one_hundred_twenty_characters_safely/deep_file.txt";
        check(longPath.length() > 120, "Long path test length must exceed 120 chars");
        String paxPayload = formatPaxRecord("path", longPath);
        writeTarEntry(tarBytes, "PaxHeaders.0/deep_file", 'x', 0644, "", paxPayload.getBytes(StandardCharsets.UTF_8));
        byte[] longContent = "pax-ok".getBytes(StandardCharsets.UTF_8);
        writeTarEntry(tarBytes, "truncated_placeholder", '0', 0644, "", longContent);
        // 6. Device node and file under dev/ (must be skipped when skipDevEntries=true)
        writeTarEntry(tarBytes, "dev/", '5', 0755, "", new byte[0]);
        writeTarEntry(tarBytes, "dev/null", '3', 0666, "", new byte[0]);
        writeTarEntry(tarBytes, "dev/tty_regular", '0', 0644, "", "nope".getBytes(StandardCharsets.UTF_8));
        // 7. Path traversal attempt (must be rejected)
        writeTarEntry(tarBytes, "../escape.txt", '0', 0644, "", "evil".getBytes(StandardCharsets.UTF_8));
        // EOF zero blocks
        tarBytes.write(new byte[1024]);

        Path sandbox = Files.createTempDirectory("debianterm-tar-test");
        File destRoot = new File(sandbox.toFile(), "rootfs");
        File outsideDir = new File(sandbox.toFile(), "outside");
        File preciousFile = new File(outsideDir, "precious.txt");
        try {
            //noinspection ResultOfMethodCallIgnored
            outsideDir.mkdirs();
            Files.write(preciousFile.toPath(), "keep-me".getBytes(StandardCharsets.UTF_8));

            TarExtractor.extractTar(new ByteArrayInputStream(tarBytes.toByteArray()),
                destRoot, true, new AtomicBoolean(false), null);

            File subDir = new File(destRoot, "sub");
            check(subDir.isDirectory() && subDir.canWrite(), "Extracted dir 0555 must keep owner write bit");

            File hello = new File(destRoot, "sub/hello.txt");
            check(hello.isFile() && hello.canRead() && hello.canWrite(), "Extracted file 0400 must be owner rw");
            check("hola-debian12\n".equals(new String(Files.readAllBytes(hello.toPath()), StandardCharsets.UTF_8)),
                "Extracted file contents mismatch");

            File sym = new File(destRoot, "sub/link.txt");
            check(Files.isSymbolicLink(sym.toPath()), "Expected symbolic link at sub/link.txt");

            File hard = new File(destRoot, "sub/hard.txt");
            check(hard.isFile(), "Expected copied hardlink at sub/hard.txt");
            check("hola-debian12\n".equals(new String(Files.readAllBytes(hard.toPath()), StandardCharsets.UTF_8)),
                "Hardlink copy content mismatch");

            File paxFile = new File(destRoot, longPath);
            check(paxFile.isFile() && "pax-ok".equals(new String(Files.readAllBytes(paxFile.toPath()), StandardCharsets.UTF_8)),
                "PAX long path file missing or corrupted");

            check(!new File(destRoot, "dev/null").exists(), "dev/null should be skipped");
            check(!new File(destRoot, "dev/tty_regular").exists(), "dev/tty_regular should be skipped");
            check(!new File(sandbox.toFile(), "escape.txt").exists(), "Path traversal ../escape.txt must be blocked");

            // Symlink inside rootfs pointing outside must NOT delete outside contents
            Files.createSymbolicLink(new File(destRoot, "sym_outside").toPath(), outsideDir.toPath());
            check(TarExtractor.deleteRecursivelyNoFollow(destRoot), "deleteRecursivelyNoFollow should succeed");
            check(!destRoot.exists(), "destRoot should be deleted");
            check(preciousFile.exists(), "External symlink target must NEVER be deleted!");
        } finally {
            Files.deleteIfExists(preciousFile.toPath());
            Files.deleteIfExists(outsideDir.toPath());
            TarExtractor.deleteRecursivelyNoFollow(sandbox.toFile());
        }
        System.out.println("[PASS] Test 7: TarExtractor (perms, symlinks, hardlinks, PAX >120, dev skip, traversal block, safe delete)");
    }

    private static String formatPaxRecord(String key, String value) {
        String body = " " + key + "=" + value + "\n";
        int totalLen = body.getBytes(StandardCharsets.UTF_8).length + 1;
        while (true) {
            String rec = totalLen + body;
            int actual = rec.getBytes(StandardCharsets.UTF_8).length;
            if (actual == totalLen) return rec;
            totalLen = actual;
        }
    }

    private static void writeTarEntry(
        ByteArrayOutputStream out,
        String name,
        char typeFlag,
        int mode,
        String linkName,
        byte[] data
    ) throws Exception {
        byte[] hdr = new byte[512];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nameBytes, 0, hdr, 0, Math.min(nameBytes.length, 100));
        writeOctal(hdr, 100, 8, mode);
        writeOctal(hdr, 108, 8, 0);
        writeOctal(hdr, 116, 8, 0);
        writeOctal(hdr, 124, 12, data.length);
        writeOctal(hdr, 136, 12, 1700000000L);
        for (int i = 148; i < 156; i++) hdr[i] = ' ';
        hdr[156] = (byte) typeFlag;
        byte[] linkBytes = linkName.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(linkBytes, 0, hdr, 157, Math.min(linkBytes.length, 100));
        byte[] magic = "ustar\0".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, hdr, 257, 6);
        hdr[263] = '0';
        hdr[264] = '0';
        int sum = 0;
        for (byte b : hdr) sum += (b & 0xff);
        writeOctal(hdr, 148, 7, sum);
        hdr[155] = ' ';
        out.write(hdr);
        if (data.length > 0) {
            out.write(data);
            int rem = 512 - (data.length % 512);
            if (rem < 512) out.write(new byte[rem]);
        }
    }

    private static void writeOctal(byte[] buf, int off, int len, long value) {
        String s = Long.toOctalString(value);
        int idx = off + len - 1;
        buf[idx--] = 0;
        for (int i = s.length() - 1; i >= 0 && idx >= off; i--) {
            buf[idx--] = (byte) s.charAt(i);
        }
        while (idx >= off) {
            buf[idx--] = '0';
        }
    }

    private static void testProotLauncherScript() throws Exception {
        Path mockDir = Files.createTempDirectory("test-proot-mock");
        Path mockProot = mockDir.resolve("libproot.so");
        Files.write(mockProot, "#!/bin/sh\nprintf 'MOCK_PROOT:%s\\n' \"$*\"\n".getBytes(StandardCharsets.UTF_8));
        mockProot.toFile().setExecutable(true);

        Path mockFiles = mockDir.resolve("files");
        Path mockRootfs = mockFiles.resolve("debian12-proot");
        Files.createDirectories(mockRootfs);

        String script = ProotManager.generateProotLauncherScript(
            mockDir.toString(),
            mockFiles.toString(),
            mockRootfs.toString(),
            true
        );
        check(script.contains("--link2symlink"), "PRoot script must contain --link2symlink");
        check(script.contains("--root-id"), "PRoot script must contain --root-id");
        check(script.contains("PROOT_LOADER"), "PRoot script must export PROOT_LOADER");
        check(script.contains("PROOT_TMP_DIR"), "PRoot script must export PROOT_TMP_DIR");
        check(script.contains("PROOT_NO_SECCOMP=1"), "PRoot script must export PROOT_NO_SECCOMP=1 when enabled");
        check(script.contains("env -i"), "PRoot script must isolate env with env -i");
        check(!script.contains("TERMUX_"), "PRoot script must not leak TERMUX_ vars");
        check(script.contains("RUN_MODE=\"$1\""), "PRoot script must capture $1 before set --");
        check(script.contains("RUN_CMD=\"$2\""), "PRoot script must capture $2 before set --");

        Path tmp = Paths.get("/tmp/test-proot-script.sh");
        Files.write(tmp, script.getBytes(StandardCharsets.UTF_8));
        try {
            Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
            int rc = p.waitFor();
            check(rc == 0, "PRoot sh -n failed with exit code " + rc);

            // Real shell execution test #1: no arguments -> interactive /bin/bash --login
            Process interactive = new ProcessBuilder("sh", tmp.toString()).start();
            String interactiveOut = readAllUtf8(interactive.getInputStream());
            check(interactive.waitFor() == 0, "PRoot mock interactive launch failed");
            check(interactiveOut.contains("/bin/bash --login"),
                "Interactive launch must invoke /bin/bash --login, got: " + interactiveOut);
            check(!interactiveOut.contains("-lc"),
                "Interactive launch must not invoke -lc, got: " + interactiveOut);

            // Real shell execution test #2: -c "<cmd>" -> must NOT be clobbered by set --
            Process cmdProc = new ProcessBuilder("sh", tmp.toString(), "-c", "echo DESKTOP_INSTALL_OK").start();
            String cmdOut = readAllUtf8(cmdProc.getInputStream());
            check(cmdProc.waitFor() == 0, "PRoot mock -c launch failed");
            check(cmdOut.contains("/bin/bash -lc echo DESKTOP_INSTALL_OK"),
                "-c launch must invoke /bin/bash -lc echo DESKTOP_INSTALL_OK, got: " + cmdOut);
            check(!cmdOut.contains("--login"),
                "-c launch must not drop into --login, got: " + cmdOut);
        } finally {
            Files.deleteIfExists(tmp);
            deleteTreeQuietly(mockDir.toFile());
        }
        System.out.println("[PASS] Test 8: PRoot launcher script syntax, flags, and real -c arg preservation");
    }

    private static void testGracefulCloseApi() throws Exception {
        Method finishGracefully = TerminalSession.class.getMethod("finishGracefully", long.class);
        check(Modifier.isPublic(finishGracefully.getModifiers())
            && finishGracefully.getReturnType() == void.class,
            "finishGracefully(long) must be public void");

        Method finishIfRunning = TerminalSession.class.getMethod("finishIfRunning");
        check(Modifier.isPublic(finishIfRunning.getModifiers())
            && finishIfRunning.getReturnType() == void.class,
            "finishIfRunning() must be public void");

        Method removeSession = DebianTermService.class.getMethod("removeSession", TerminalSession.class);
        check(Modifier.isPublic(removeSession.getModifiers()), "DebianTermService.removeSession must be public");

        Method stopAll = DebianTermService.class.getMethod("stopAllSessionsAndSelf");
        check(Modifier.isPublic(stopAll.getModifiers()), "DebianTermService.stopAllSessionsAndSelf must be public");

        System.out.println("[PASS] Test 9: Graceful session shutdown API (SIGHUP/SIGTERM -> SIGKILL fallback)");
    }

    private static void testDesktopManagerScripts() throws Exception {
        String xfceInstall = DesktopManager.generateDesktopInstallCommand(DesktopManager.DESKTOP_XFCE);
        check(xfceInstall.contains("tigervnc-standalone-server"), "Install cmd must include tigervnc-standalone-server");
        check(xfceInstall.contains("dbus-x11"), "Install cmd must include dbus-x11");
        check(xfceInstall.contains("xfce4"), "XFCE install cmd must include xfce4");
        check(xfceInstall.contains("xfonts-base"), "Install cmd must include xfonts-base");
        check(xfceInstall.contains("--force-confdef"), "Install cmd must set dpkg --force-confdef");
        check(xfceInstall.contains("dbus-uuidgen"), "Install cmd must ensure dbus machine-id");
        check(xfceInstall.contains("xkb-data"), "Install cmd must include xkb-data for built-in X11");

        String lxdeInstall = DesktopManager.generateDesktopInstallCommand(DesktopManager.DESKTOP_LXDE);
        check(lxdeInstall.contains("lxde-core"), "LXDE install cmd must include lxde-core");
        check(lxdeInstall.contains("tigervnc-standalone-server"), "LXDE install must include tigervnc-standalone-server");

        String vncStart = DesktopManager.generateVncStartCommand(DesktopManager.DESKTOP_XFCE, 1280, 720);
        check(vncStart.contains("Xtigervnc"), "VNC start must reference Xtigervnc");
        check(vncStart.contains("-localhost"), "VNC start must bind localhost");
        check(vncStart.contains("5901"), "VNC start must use port 5901");
        check(vncStart.contains("trap cleanup_vnc EXIT HUP INT TERM"), "VNC start must trap cleanup");
        check(vncStart.contains("dbus-launch --exit-with-session startxfce4"), "VNC start must launch XFCE4");
        check(vncStart.contains("XDG_RUNTIME_DIR=/tmp/runtime-root"), "VNC start must set XDG_RUNTIME_DIR=/tmp/runtime-root");
        check(vncStart.contains("debianterm-vnc.log"), "VNC start must reference /tmp/debianterm-vnc.log");
        check(vncStart.contains("xsetroot -solid"), "VNC start must set solid desktop background");

        String lxdeVncStart = DesktopManager.generateVncStartCommand(DesktopManager.DESKTOP_LXDE, 1280, 720);
        check(lxdeVncStart.contains("lxpolkit.desktop"), "LXDE VNC start must mask lxpolkit in container autostart");
        check(lxdeVncStart.contains("xsetroot -solid"), "LXDE VNC start must set solid desktop background");

        String x11Start = DesktopManager.generateTermuxX11StartCommand(DesktopManager.DESKTOP_LXDE);
        check(x11Start.contains("DISPLAY=:0"), "Termux:X11 start must export DISPLAY=:0");
        check(x11Start.contains("startlxde"), "Termux:X11 start must launch startlxde");
        check(x11Start.contains("XDG_RUNTIME_DIR=/tmp/runtime-root"), "Termux:X11 start must set XDG_RUNTIME_DIR=/tmp/runtime-root");
        check(x11Start.contains("lxpolkit.desktop"), "LXDE X11 start must mask lxpolkit in container autostart");

        String x11Server = DesktopManager.generateBuiltInX11ServerCommand(
            "/data/app/deb/base.apk", "/data/app/deb/lib/arm64", "/tmp/deb-tmp", "/data/user/0/pkg/debian12-proot");
        check(x11Server.contains("debianterm-x11.log"), "Built-in X11 server must log to debianterm-x11.log");
        check(x11Server.contains("XKB_CONFIG_ROOT="), "Built-in X11 server must export XKB_CONFIG_ROOT");
        check(x11Server.contains("XSTARTUP_LD_PRELOAD="), "Built-in X11 server must export XSTARTUP_LD_PRELOAD");
        check(x11Server.contains("com.termux.x11.CmdEntryPoint"), "Built-in X11 server must launch CmdEntryPoint");

        DesktopManager.DesktopStatus ds = new DesktopManager.DesktopStatus();
        ds.prootDesktopInstalled = true;
        ds.prootXfceInstalled = true;
        ds.prootLxdeInstalled = false;
        ds.rootDesktopInstalled = true;
        ds.rootLxdeInstalled = true;
        ds.rootXfceInstalled = false;
        check(ds.isDesktopInstalled(false, DesktopManager.DESKTOP_XFCE), "PRoot XFCE must be detected");
        check(!ds.isDesktopInstalled(false, DesktopManager.DESKTOP_LXDE), "PRoot LXDE must be false when only XFCE is installed");
        check(ds.isDesktopInstalled(true, DesktopManager.DESKTOP_LXDE), "Root LXDE must be detected");
        check(!ds.isDesktopInstalled(true, DesktopManager.DESKTOP_XFCE), "Root XFCE must be false when only LXDE is installed");

        check(DesktopManager.TERMUX_X11_APK_URL.startsWith("https://github.com/termux/termux-x11/releases/"),
            "Termux:X11 APK URL must point to official releases");

        String[] scripts = { xfceInstall, lxdeInstall, vncStart, lxdeVncStart, x11Start, x11Server };
        for (int idx = 0; idx < scripts.length; idx++) {
            Path tmp = Paths.get("/tmp/test-desktop-" + idx + ".sh");
            Files.write(tmp, scripts[idx].getBytes(StandardCharsets.UTF_8));
            try {
                Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
                check(p.waitFor() == 0, "Desktop script sh -n failed (" + idx + ")");
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
        System.out.println("[PASS] Test 10: DesktopManager XFCE4/LXDE install, VNC & Termux:X11 scripts (sh -n) & detection");
    }

    private static void testRootExecCommandFallback() throws Exception {
        Path tmpDir = Files.createTempDirectory("test-root-exec");
        try {
            Path chrootDir = tmpDir.resolve("chroot");
            Path binDir = chrootDir.resolve("bin");
            Files.createDirectories(binDir);
            Path fakeBash = binDir.resolve("bash");
            Files.write(fakeBash, "#!/bin/sh\nexit 0\n".getBytes(StandardCharsets.UTF_8));
            fakeBash.toFile().setExecutable(true);

            // Case 1: Entry script supports exec) subcommand -> must be invoked with exact inner cmd
            Path withExecScript = tmpDir.resolve("debian-with-exec");
            Files.write(withExecScript,
                ("#!/bin/sh\n" +
                 "case \"$1\" in\n" +
                 "    exec)\n" +
                 "        shift\n" +
                 "        printf 'SCRIPT_EXEC:%s\\n' \"$*\"\n" +
                 "        exit 0\n" +
                 "        ;;\n" +
                 "esac\n" +
                 "echo 'WRONG_INTERACTIVE'\n").getBytes(StandardCharsets.UTF_8));
            withExecScript.toFile().setExecutable(true);

            String cmdWithExec = ChrootManager.buildRootExecCommand(
                chrootDir.toString(), withExecScript.toString(), "apt-get update && apt-get install -y lxde-core");
            Path p1 = tmpDir.resolve("run1.sh");
            Files.write(p1, cmdWithExec.getBytes(StandardCharsets.UTF_8));
            Process syn1 = new ProcessBuilder("sh", "-n", p1.toString()).start();
            check(syn1.waitFor() == 0, "Root exec script sh -n (case 1) failed");
            Process run1 = new ProcessBuilder("sh", p1.toString()).start();
            String out1 = readAllUtf8(run1.getInputStream());
            check(run1.waitFor() == 0, "Root exec case 1 exit failed");
            check(out1.contains("SCRIPT_EXEC:apt-get update && apt-get install -y lxde-core"),
                "Entry script with exec) must receive exact command, got: " + out1);
            check(!out1.contains("WRONG_INTERACTIVE"), "Entry script must not enter interactive branch");

            // Case 2: Pre-existing custom script WITHOUT exec) -> must NOT invoke interactive script
            Path legacyScript = tmpDir.resolve("debian-no-exec");
            Files.write(legacyScript,
                ("#!/bin/sh\n" +
                 "echo 'CALLED_CUSTOM_INTERACTIVE_SCRIPT'\n").getBytes(StandardCharsets.UTF_8));
            legacyScript.toFile().setExecutable(true);

            String cmdNoExec = ChrootManager.buildRootExecCommand(
                chrootDir.toString(), legacyScript.toString(), "echo INNER_CMD");
            Path p2 = tmpDir.resolve("run2.sh");
            Files.write(p2, cmdNoExec.getBytes(StandardCharsets.UTF_8));
            Process syn2 = new ProcessBuilder("sh", "-n", p2.toString()).start();
            check(syn2.waitFor() == 0, "Root exec script sh -n (case 2) failed");
            check(cmdNoExec.contains("grep -Eq '^[[:space:]]*exec\\)'"),
                "Root exec must guard on exec) subcommand support");
            check(cmdNoExec.contains("_dt_is_mnt"),
                "Root exec fallback must prepare missing mounts safely");

            // Verify branch decision explicitly in /bin/sh (mock mount + chroot so zero host mounts happen)
            Path mountLog = tmpDir.resolve("mounts.log");
            String simulatedFallback = "mount() { printf '%s\\n' \"$*\" >> "
                + ChrootManager.shellQuote(mountLog.toString()) + "; return 0; }\n"
                + cmdNoExec.replace("chroot ", "echo FALLBACK_CHROOT ");
            Path p2Sim = tmpDir.resolve("run2-sim.sh");
            Files.write(p2Sim, simulatedFallback.getBytes(StandardCharsets.UTF_8));
            Process run2 = new ProcessBuilder("sh", p2Sim.toString()).redirectErrorStream(true).start();
            String out2 = readAllUtf8(run2.getInputStream());
            check(run2.waitFor() == 0, "Root exec case 2 sim exit failed");
            check(!out2.contains("CALLED_CUSTOM_INTERACTIVE_SCRIPT"),
                "Custom script without exec) must be skipped, got: " + out2);
            String mountCalls = Files.exists(mountLog)
                ? new String(Files.readAllBytes(mountLog), StandardCharsets.UTF_8)
                : "";
            check(mountCalls.contains("/dev") && mountCalls.contains("/proc") && mountCalls.contains("/tmp"),
                "Fallback branch must mount missing /dev, /proc, /tmp pseudo-filesystems, got: " + mountCalls);
            check(out2.contains("FALLBACK_CHROOT " + chrootDir + " /bin/bash -lc echo INNER_CMD"),
                "Fallback branch must execute chroot directly, got: " + out2);

            String mountsSnippet = ChrootManager.buildEnsureRootMountsSnippet("/data/local/debian/");
            Path pMounts = tmpDir.resolve("mounts.sh");
            Files.write(pMounts, mountsSnippet.getBytes(StandardCharsets.UTF_8));
            Process synMounts = new ProcessBuilder("sh", "-n", pMounts.toString()).start();
            check(synMounts.waitFor() == 0, "EnsureRootMounts snippet sh -n failed");
        } finally {
            deleteTreeQuietly(tmpDir.toFile());
        }
        System.out.println("[PASS] Test 27: Root exec fallback handles custom scripts without exec) & prepares mounts");
    }

    private static String readAllUtf8(InputStream is) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void deleteTreeQuietly(File f) {
        if (f == null) return;
        if (!TarExtractor.isSymlink(f) && f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteTreeQuietly(c);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static void testRfbClientProtocol() throws Exception {
        final CountDownLatch frameDone = new CountDownLatch(1);
        final CountDownLatch connectedLatch = new CountDownLatch(1);
        final CountDownLatch cutLatch = new CountDownLatch(1);
        final AtomicReference<int[]> lastPixels = new AtomicReference<>();
        final AtomicReference<String> serverErr = new AtomicReference<>();
        final AtomicReference<String> cutText = new AtomicReference<>();
        final AtomicBoolean pointerOk = new AtomicBoolean(false);
        final AtomicBoolean keyOk = new AtomicBoolean(false);

        final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = ss.getLocalPort();

        Thread serverThread = new Thread(() -> {
            try (Socket s = ss.accept()) {
                DataInputStream dis = new DataInputStream(s.getInputStream());
                DataOutputStream dos = new DataOutputStream(s.getOutputStream());

                // 1. Handshake RFB 003.008
                dos.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
                dos.flush();
                byte[] clientVer = new byte[12];
                dis.readFully(clientVer);
                check("RFB 003.008\n".equals(new String(clientVer, StandardCharsets.US_ASCII)), "Bad client RFB version");

                // 2. Security None (1)
                dos.writeByte(1); // 1 type
                dos.writeByte(1); // None
                dos.flush();
                int chosen = dis.readUnsignedByte();
                check(chosen == 1, "Expected Security None");
                dos.writeInt(0); // SecurityResult OK
                dos.flush();

                // 3. ClientInit + ServerInit (4x4 desktop)
                int shared = dis.readUnsignedByte();
                check(shared == 1, "Expected shared ClientInit");
                dos.writeShort(4);
                dos.writeShort(4);
                dos.write(new byte[16]); // default pixel format
                byte[] dname = "MockDebian".getBytes(StandardCharsets.UTF_8);
                dos.writeInt(dname.length);
                dos.write(dname);
                dos.flush();

                // Expect SetPixelFormat (20), SetEncodings (4 + 4*4 = 20), FramebufferUpdateRequest (10)
                byte[] setPf = new byte[20];
                dis.readFully(setPf);
                check(setPf[0] == 0 && setPf[4] == 32, "Expected SetPixelFormat 32bpp");

                int encMsgType = dis.readUnsignedByte();
                check(encMsgType == 2, "Expected SetEncodings");
                dis.readUnsignedByte(); // pad
                int numEnc = dis.readUnsignedShort();
                dis.readFully(new byte[numEnc * 4]);

                byte[] fbReq = new byte[10];
                dis.readFully(fbReq);
                check(fbReq[0] == 3 && fbReq[1] == 0, "Expected non-incremental FramebufferUpdateRequest");

                // Send FramebufferUpdate with 3 rects: Raw (0,0 2x2), Zlib (2,0 2x2), CopyRect (0,0 -> 2,2 2x2)
                dos.writeByte(0); // FramebufferUpdate
                dos.writeByte(0); // pad
                dos.writeShort(3);

                // Rect 1: Raw red (0xFFFF0000 -> BGRX: 00,00,FF,00) at 0,0 2x2
                dos.writeShort(0); dos.writeShort(0); dos.writeShort(2); dos.writeShort(2);
                dos.writeInt(RfbClient.ENCODING_RAW);
                byte[] rawBlock = new byte[16];
                for (int p = 0; p < 4; p++) {
                    rawBlock[p * 4] = 0x00;         // B
                    rawBlock[p * 4 + 1] = 0x00;     // G
                    rawBlock[p * 4 + 2] = (byte) 0xFF; // R
                    rawBlock[p * 4 + 3] = 0x00;
                }
                dos.write(rawBlock);

                // Rect 2: Zlib green (0xFF00FF00 -> BGRX: 00,FF,00,00) at 2,0 2x2
                byte[] greenBlock = new byte[16];
                for (int p = 0; p < 4; p++) {
                    greenBlock[p * 4] = 0x00;
                    greenBlock[p * 4 + 1] = (byte) 0xFF;
                    greenBlock[p * 4 + 2] = 0x00;
                    greenBlock[p * 4 + 3] = 0x00;
                }
                Deflater def = new Deflater();
                def.setInput(greenBlock);
                byte[] compOut = new byte[256];
                int compLen = def.deflate(compOut, 0, compOut.length, Deflater.SYNC_FLUSH);
                def.end();

                dos.writeShort(2); dos.writeShort(0); dos.writeShort(2); dos.writeShort(2);
                dos.writeInt(RfbClient.ENCODING_ZLIB);
                dos.writeInt(compLen);
                dos.write(compOut, 0, compLen);

                // Rect 3: CopyRect from (0,0) -> (2,2) 2x2
                dos.writeShort(2); dos.writeShort(2); dos.writeShort(2); dos.writeShort(2);
                dos.writeInt(RfbClient.ENCODING_COPYRECT);
                dos.writeShort(0); dos.writeShort(0);

                // ServerCutText
                byte[] cut = "clipboard-ok".getBytes(StandardCharsets.ISO_8859_1);
                dos.writeByte(3); dos.write(new byte[3]); dos.writeInt(cut.length); dos.write(cut);
                dos.flush();

                // Read client events (incremental FBUR, pointer, key)
                long deadline = System.currentTimeMillis() + 3000L;
                while (System.currentTimeMillis() < deadline && (!pointerOk.get() || !keyOk.get())) {
                    int mt = dis.read();
                    if (mt == -1) break;
                    if (mt == 3) {
                        dis.readFully(new byte[9]);
                    } else if (mt == 5) {
                        byte[] pe = new byte[5];
                        dis.readFully(pe);
                        if (pe[0] == 1) pointerOk.set(true);
                    } else if (mt == 4) {
                        byte[] ke = new byte[7];
                        dis.readFully(ke);
                        if (ke[0] == 1 && (ke[6] & 0xff) == 0x0D) keyOk.set(true);
                    }
                }
            } catch (Throwable t) {
                serverErr.set(t.toString());
            } finally {
                try { ss.close(); } catch (Exception ignored) {}
            }
        }, "MockRfbServer");
        serverThread.setDaemon(true);
        serverThread.start();

        RfbClient client = new RfbClient();
        try {
            client.connectWithRetry("127.0.0.1", port, "", 5, 50L, new RfbClient.FrameListener() {
                @Override
                public void onConnected(int width, int height, String desktopName) {
                    if (width == 4 && height == 4 && "MockDebian".equals(desktopName)) {
                        connectedLatch.countDown();
                    }
                }
                @Override public void onFramebufferResize(int width, int height) {}
                @Override
                public void onFrameUpdated(int[] pixels, int width, int height, int x, int y, int w, int h) {
                    lastPixels.set(pixels.clone());
                    if (x == 2 && y == 2) {
                        frameDone.countDown();
                    }
                }
                @Override
                public void onServerCutText(String text) {
                    cutText.set(text);
                    cutLatch.countDown();
                }
                @Override public void onDisconnected(String reason) {}
            });

            check(connectedLatch.await(5, TimeUnit.SECONDS), "RFB client did not connect");
            check(frameDone.await(5, TimeUnit.SECONDS), "RFB frame updates did not complete");
            check(cutLatch.await(5, TimeUnit.SECONDS), "ServerCutText not received");
            check("clipboard-ok".equals(cutText.get()), "CutText mismatch: " + cutText.get());

            int[] px = lastPixels.get();
            check(px[0] == 0xFFFF0000, "Raw red pixel mismatch: " + Integer.toHexString(px[0]));
            check(px[2] == 0xFF00FF00, "Zlib green pixel mismatch: " + Integer.toHexString(px[2]));
            check(px[2 * 4 + 2] == 0xFFFF0000, "CopyRect pixel mismatch: " + Integer.toHexString(px[2 * 4 + 2]));

            client.sendPointerEvent(1, 2, 2);
            client.sendKeyEvent(true, 0xFF0D);
            long waitEv = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < waitEv && (!pointerOk.get() || !keyOk.get())) {
                Thread.sleep(20);
            }
            check(pointerOk.get(), "PointerEvent not received by server");
            check(keyOk.get(), "KeyEvent not received by server");
            check(serverErr.get() == null, "Mock RFB server error: " + serverErr.get());
        } finally {
            client.disconnect();
            ss.close();
        }
        System.out.println("[PASS] Test 11: RFB 3.8 client (Raw + Zlib + CopyRect + ServerCutText + Pointer/Key)");
    }

    private static void testSessionNumberingAndLifecycleApi() throws Exception {
        String rootPrefix = "Debian 12 (Root) #";
        String prootPrefix = "Debian 12 (Sin Root) #";

        check(DebianTermService.nextAvailableSessionNumber(Collections.emptyList(), rootPrefix) == 1,
            "Empty session list must start at #1");
        check(DebianTermService.nextAvailableSessionNumber(null, rootPrefix) == 1,
            "Null session list must start at #1");
        check(DebianTermService.nextAvailableSessionNumber(Collections.singletonList("Debian 12 (Root) #1"), rootPrefix) == 2,
            "When #1 is active, next must be #2");
        check(DebianTermService.nextAvailableSessionNumber(Collections.singletonList("Debian 12 (Root) #2"), rootPrefix) == 1,
            "When #1 was closed and only #2 remains, next must reuse #1");
        check(DebianTermService.nextAvailableSessionNumber(
            Arrays.asList("Debian 12 (Root) #1", "Debian 12 (Root) #3"), rootPrefix) == 2,
            "When #1 and #3 are active, next must fill gap #2");
        check(DebianTermService.nextAvailableSessionNumber(
            Arrays.asList("Debian 12 (Root) #1", "Debian 12 (Root) #2"), prootPrefix) == 1,
            "Separate prefixes must start at #1 independently");
        check(DebianTermService.nextAvailableSessionNumber(
            Arrays.asList(
                "Mi servidor",
                "Debian 12 (Root) #abc",
                "Debian 12 (Root) #0",
                "Debian 12 (Root) #-3",
                "Debian 12 (Root) #1"
            ), rootPrefix) == 2,
            "Renamed/non-numeric/non-positive suffixes must be ignored safely");

        Class<?> kindCls = Class.forName("com.debianchroot.term.DebianTermService$SessionKind");
        Object[] kinds = kindCls.getEnumConstants();
        check(kinds != null && kinds.length == 7,
            "SessionKind must have 7 constants, got " + (kinds == null ? 0 : kinds.length));

        check(Modifier.isPublic(DebianTermService.class.getMethod("getRunningSessionCount").getModifiers()),
            "getRunningSessionCount must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("findRunningSession", kindCls).getModifiers()),
            "findRunningSession(SessionKind) must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("pruneCleanlyFinishedSessions").getModifiers()),
            "pruneCleanlyFinishedSessions must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("pruneFinishedSessions", kindCls).getModifiers()),
            "pruneFinishedSessions(SessionKind) must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("hasSession", TerminalSession.class).getModifiers()),
            "hasSession(TerminalSession) must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("onSessionStateChanged").getModifiers()),
            "onSessionStateChanged must be public");

        System.out.println("[PASS] Test 12: Session numbering reuse (#1), SessionKind & lifecycle pruning API");
    }

    private static void testWakeLockAndPowerApi() throws Exception {
        Class<?> ctxCls = Class.forName("android.content.Context");

        String actionToggle = (String) DebianTermService.class.getField("ACTION_TOGGLE_WAKELOCK").get(null);
        check("com.debianchroot.term.ACTION_TOGGLE_WAKELOCK".equals(actionToggle),
            "Unexpected ACTION_TOGGLE_WAKELOCK: " + actionToggle);
        String actionAcquire = (String) DebianTermService.class.getField("ACTION_ACQUIRE_WAKELOCK").get(null);
        check("com.debianchroot.term.ACTION_ACQUIRE_WAKELOCK".equals(actionAcquire),
            "Unexpected ACTION_ACQUIRE_WAKELOCK: " + actionAcquire);
        String actionRelease = (String) DebianTermService.class.getField("ACTION_RELEASE_WAKELOCK").get(null);
        check("com.debianchroot.term.ACTION_RELEASE_WAKELOCK".equals(actionRelease),
            "Unexpected ACTION_RELEASE_WAKELOCK: " + actionRelease);

        check("Wake: OFF".equals(DebianTermService.formatWakeNotificationLabel(false, false)),
            "Unexpected notification label when Wake Lock OFF");
        check("⚡ Wake: CPU".equals(DebianTermService.formatWakeNotificationLabel(true, false)),
            "Unexpected notification label when CPU Wake Lock ON");
        check("⚡ Wake: CPU+WiFi".equals(DebianTermService.formatWakeNotificationLabel(true, true)),
            "Unexpected notification label when CPU+WiFi Wake Lock ON");
        check("Activar Wake".equals(DebianTermService.formatWakeActionLabel(false)),
            "Unexpected notification action label when OFF");
        check("Soltar Wake".equals(DebianTermService.formatWakeActionLabel(true)),
            "Unexpected notification action label when ON");

        check(Modifier.isPublic(DebianTermService.class.getMethod("isWakeLockHeld").getModifiers()),
            "isWakeLockHeld must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("isWifiLockHeld").getModifiers()),
            "isWifiLockHeld must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("setWakeLockEnabled", boolean.class).getModifiers()),
            "setWakeLockEnabled(boolean) must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("toggleWakeLock").getModifiers()),
            "toggleWakeLock must be public");

        Method ignoreBat = DebianTermService.class.getMethod("isIgnoringBatteryOptimizations", ctxCls);
        check(Modifier.isPublic(ignoreBat.getModifiers()) && Modifier.isStatic(ignoreBat.getModifiers())
            && ignoreBat.getReturnType() == boolean.class,
            "isIgnoringBatteryOptimizations(Context) must be public static boolean");

        Method notifEnabled = DebianTermService.class.getMethod("areNotificationsEnabled", ctxCls);
        check(Modifier.isPublic(notifEnabled.getModifiers()) && Modifier.isStatic(notifEnabled.getModifiers())
            && notifEnabled.getReturnType() == boolean.class,
            "areNotificationsEnabled(Context) must be public static boolean");

        Class<?> listenerCls = Class.forName("com.debianchroot.term.DebianTermService$ServiceEventListener");
        check(listenerCls.getMethod("onServiceStopAllRequested") != null,
            "ServiceEventListener.onServiceStopAllRequested must exist");
        check(listenerCls.getMethod("onWakeLockStateChanged", boolean.class) != null,
            "ServiceEventListener.onWakeLockStateChanged(boolean) must exist");

        Method isAutoWake = TerminalSettings.class.getMethod("isAutoWakeLockEnabled");
        Method setAutoWake = TerminalSettings.class.getMethod("setAutoWakeLockEnabled", boolean.class);
        check(Modifier.isPublic(isAutoWake.getModifiers()) && isAutoWake.getReturnType() == boolean.class,
            "isAutoWakeLockEnabled must be public boolean");
        check(Modifier.isPublic(setAutoWake.getModifiers()),
            "setAutoWakeLockEnabled(boolean) must be public");

        check(SystemRequirements.Report.class.getField("ignoringBatteryOptimizations").getType() == boolean.class,
            "Report.ignoringBatteryOptimizations must be boolean");
        check(SystemRequirements.Report.class.getField("notificationsEnabled").getType() == boolean.class,
            "Report.notificationsEnabled must be boolean");

        String manifest = new String(Files.readAllBytes(Paths.get("AndroidManifest.xml")), StandardCharsets.UTF_8);
        check(manifest.contains("android.permission.WAKE_LOCK"),
            "AndroidManifest must declare WAKE_LOCK");
        check(manifest.contains("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
            "AndroidManifest must declare REQUEST_IGNORE_BATTERY_OPTIMIZATIONS");
        check(manifest.contains("android.permission.POST_NOTIFICATIONS"),
            "AndroidManifest must declare POST_NOTIFICATIONS");

        System.out.println("[PASS] Test 13: WakeLock + WifiLock + AutoWakeLock + Doze/Notifications API & Manifest");
    }

    private static void testSetupStorageAndProotBindings() throws Exception {
        String setupScript = ProotManager.generateSetupStorageScript();
        check(setupScript.contains("/sdcard") && setupScript.contains("/root/storage")
            && setupScript.contains("downloads") && setupScript.contains("shared"),
            "setup-storage script missing expected paths");

        Path tmpScript = Paths.get("/tmp/test-setup-storage.sh");
        Files.write(tmpScript, setupScript.getBytes(StandardCharsets.UTF_8));
        try {
            Process p = new ProcessBuilder("sh", "-n", tmpScript.toString()).start();
            int rc = p.waitFor();
            check(rc == 0, "setup-storage sh -n failed with exit code " + rc);
        } finally {
            Files.deleteIfExists(tmpScript);
        }

        String prootLaunch = ProotManager.generateProotLauncherScript(
            "/data/app/x/lib/arm64",
            "/data/user/0/com.debianchroot.term/files",
            "/data/user/0/com.debianchroot.term/files/debian12-proot",
            true
        );
        check(prootLaunch.contains("--bind=/storage/emulated/0:/sdcard"),
            "PRoot launcher must bind /storage/emulated/0:/sdcard");
        check(prootLaunch.contains("--bind=/storage/emulated/0:/storage/emulated/0"),
            "PRoot launcher must bind /storage/emulated/0:/storage/emulated/0");
        check(prootLaunch.contains("/external_sd"),
            "PRoot launcher must support optional /external_sd bind");

        Path sandbox = Files.createTempDirectory("debianterm-storage-test");
        File fakeRootfs = sandbox.toFile();
        try {
            ProotManager.setupStorageLinks(fakeRootfs);

            Path sharedLink = Paths.get(fakeRootfs.getAbsolutePath(), "root/storage/shared");
            Path downloadsLink = Paths.get(fakeRootfs.getAbsolutePath(), "root/storage/downloads");
            Path setupAlias = Paths.get(fakeRootfs.getAbsolutePath(), "usr/local/bin/setup-storage");
            File setupBin = new File(fakeRootfs, "usr/local/bin/debianterm-setup-storage");

            check(Files.isSymbolicLink(sharedLink)
                && "/sdcard".equals(Files.readSymbolicLink(sharedLink).toString()),
                "~/storage/shared symlink target mismatch");
            check(Files.isSymbolicLink(downloadsLink)
                && "/sdcard/Download".equals(Files.readSymbolicLink(downloadsLink).toString()),
                "~/storage/downloads symlink target mismatch");
            check(setupBin.isFile() && setupBin.canExecute(),
                "debianterm-setup-storage script must exist and be executable");
            check(Files.isSymbolicLink(setupAlias)
                && "debianterm-setup-storage".equals(Files.readSymbolicLink(setupAlias).toString()),
                "setup-storage alias symlink target mismatch");
        } finally {
            TarExtractor.deleteRecursivelyNoFollow(fakeRootfs);
        }

        Class<?> ctxCls = Class.forName("android.content.Context");
        Method hasStorage = ProotManager.class.getMethod("hasSharedStorageAccess", ctxCls);
        check(Modifier.isPublic(hasStorage.getModifiers()) && Modifier.isStatic(hasStorage.getModifiers())
            && hasStorage.getReturnType() == boolean.class,
            "hasSharedStorageAccess(Context) must be public static boolean");
        check(SystemRequirements.Report.class.getField("sharedStorageGranted").getType() == boolean.class,
            "Report.sharedStorageGranted must be boolean");

        String manifest = new String(Files.readAllBytes(Paths.get("AndroidManifest.xml")), StandardCharsets.UTF_8);
        check(manifest.contains("android.permission.READ_EXTERNAL_STORAGE"),
            "AndroidManifest must declare READ_EXTERNAL_STORAGE");
        check(manifest.contains("android.permission.WRITE_EXTERNAL_STORAGE"),
            "AndroidManifest must declare WRITE_EXTERNAL_STORAGE");
        check(manifest.contains("android.permission.MANAGE_EXTERNAL_STORAGE"),
            "AndroidManifest must declare MANAGE_EXTERNAL_STORAGE");

        System.out.println("[PASS] Test 14: setup-storage permissions, ~/storage symlinks, CLI script & /sdcard bindings");
    }

    private static void testPhantomProcessParser() throws Exception {
        PhantomProcessManager.Status legacy = PhantomProcessManager.parsePhantomStatus(30, null, null, null);
        check(!legacy.affectedApi && legacy.knownMitigated, "API 30 must not be affected by Phantom Killer");

        PhantomProcessManager.Status android15Def = PhantomProcessManager.parsePhantomStatus(35, "true", null, null);
        check(android15Def.affectedApi && !android15Def.knownMitigated && android15Def.summary.contains("32"),
            "Android 15 default must warn with limit 32: " + android15Def.summary);

        PhantomProcessManager.Status disabled = PhantomProcessManager.parsePhantomStatus(35, "false", null, null);
        check(disabled.monitoringDisabled && disabled.knownMitigated,
            "monitorFlag=false must mark mitigated");

        PhantomProcessManager.Status raisedDc = PhantomProcessManager.parsePhantomStatus(35, "true", null, "2147483647");
        check(raisedDc.maxPhantomProcesses == 2147483647 && raisedDc.knownMitigated,
            "deviceConfigMax=2147483647 must mark mitigated");

        PhantomProcessManager.Status raisedConsts = PhantomProcessManager.parsePhantomStatus(
            35, null, "foo=1,max_phantom_processes=65536,bar=2", null);
        check(raisedConsts.maxPhantomProcesses == 65536 && raisedConsts.knownMitigated,
            "activity_manager_constants max_phantom_processes=65536 must mark mitigated");

        PhantomProcessManager.Status lowLimit = PhantomProcessManager.parsePhantomStatus(35, "true", null, "32");
        check(lowLimit.maxPhantomProcesses == 32 && !lowLimit.knownMitigated,
            "Limit 32 must NOT mark mitigated");

        String adbCmds = PhantomProcessManager.getAdbFixCommands();
        check(adbCmds.contains("settings_enable_monitor_phantom_procs false")
            && adbCmds.contains("max_phantom_processes 2147483647"),
            "ADB commands must contain phantom fix instructions");

        check(SystemRequirements.Report.class.getField("phantomStatus").getType() == PhantomProcessManager.Status.class,
            "Report.phantomStatus field type mismatch");
        check(Modifier.isPublic(PhantomProcessManager.class.getMethod("applyRootFix").getModifiers()),
            "applyRootFix must be public");

        System.out.println("[PASS] Test 15: PhantomProcessManager status parser & ADB mitigation commands");
    }

    private static void testTerminalSearch() throws Exception {
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 80, 24, 10, 20, 2000, new StubSessionClient());

        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 70; i++) {
            sb.append("log line ").append(i).append('\r').append('\n');
        }
        sb.append("🚀 ERROR alpha and error beta on wide row\r\n");
        for (int i = 72; i <= 80; i++) {
            sb.append("tail line ").append(i).append('\r').append('\n');
        }
        feed(em, sb.toString());

        List<TerminalSearch.Match> ciMatches = TerminalSearch.search(em, "error", false);
        check(ciMatches.size() == 2, "Case-insensitive search expected 2 matches, got " + ciMatches.size());
        check(ciMatches.get(0).startCol > 2, "Wide emoji char must shift startCol >= 3, got " + ciMatches.get(0).startCol);
        check(ciMatches.get(1).startCol > ciMatches.get(0).startCol, "Second occurrence must appear to the right");

        List<TerminalSearch.Match> csMatches = TerminalSearch.search(em, "ERROR", true);
        check(csMatches.size() == 1, "Case-sensitive search expected 1 match, got " + csMatches.size());
        long absBeforeMoreOutput = csMatches.get(0).absoluteRow;

        for (int i = 1; i <= 10; i++) {
            feed(em, "extra scroll " + i + "\r\n");
        }
        List<TerminalSearch.Match> csAfter = TerminalSearch.search(em, "ERROR", true);
        check(csAfter.size() == 1 && csAfter.get(0).absoluteRow == absBeforeMoreOutput,
            "Anchored absoluteRow must remain constant as output scrolls: before="
                + absBeforeMoreOutput + " after=" + (csAfter.isEmpty() ? -1 : csAfter.get(0).absoluteRow));

        check(TerminalSearch.search(em, "", false).isEmpty(), "Empty query must return empty matches");
        check(Modifier.isPublic(TerminalView.class.getMethod("setSearchHighlight", long.class, int.class, int.class).getModifiers()),
            "TerminalView.setSearchHighlight must be public");
        check(Modifier.isPublic(TerminalView.class.getMethod("clearSearchHighlight").getModifiers()),
            "TerminalView.clearSearchHighlight must be public");
        check(Modifier.isPublic(TerminalView.class.getMethod("scrollToAbsoluteRow", long.class).getModifiers()),
            "TerminalView.scrollToAbsoluteRow must be public");

        System.out.println("[PASS] Test 16: TerminalSearch anchored scrollback search, wide chars & highlight API");
    }

    private static void testSnippetManagerSerialization() throws Exception {
        List<SnippetManager.Snippet> defaults = SnippetManager.getDefaultSnippets();
        check(defaults.size() >= 5, "Default snippets list should contain at least 5 presets");

        List<SnippetManager.Snippet> custom = Arrays.asList(
            new SnippetManager.Snippet("s1", "Con \\barra\t y tab", "echo \"hola\" && ls -la", true),
            new SnippetManager.Snippet("s2", "Multi\nlinea", "cat <<'EOF'\nline2\r\nEOF", false)
        );
        String serialized = SnippetManager.serialize(custom);
        List<SnippetManager.Snippet> restored = SnippetManager.deserialize(serialized);

        check(restored.size() == 2, "Expected 2 deserialized snippets, got " + restored.size());
        check("s1".equals(restored.get(0).id)
            && "Con \\barra\t y tab".equals(restored.get(0).title)
            && "echo \"hola\" && ls -la".equals(restored.get(0).command)
            && restored.get(0).autoExecute,
            "First snippet round-trip mismatch");
        check("s2".equals(restored.get(1).id)
            && "Multi\nlinea".equals(restored.get(1).title)
            && "cat <<'EOF'\nline2\r\nEOF".equals(restored.get(1).command)
            && !restored.get(1).autoExecute,
            "Second snippet round-trip mismatch");
        check(SnippetManager.deserialize("corrupt-line-without-tabs\n").isEmpty(),
            "Malformed lines must be skipped safely");

        check(Modifier.isPublic(TerminalSettings.class.getMethod("getSnippets").getModifiers()),
            "TerminalSettings.getSnippets must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("saveSnippets", List.class).getModifiers()),
            "TerminalSettings.saveSnippets must be public");
        check(ExtraKeysBarView.Listener.class.getMethod("onSwipeToTextInput") != null,
            "ExtraKeysBarView.Listener.onSwipeToTextInput must exist");

        System.out.println("[PASS] Test 17: SnippetManager serialization, defaults & Gboard swipe listener");
    }

    private static void testDocumentsProviderSafety() throws Exception {
        check("com.debianchroot.term.documents".equals(DebianDocumentsProvider.AUTHORITY),
            "Unexpected DocumentsProvider AUTHORITY");
        check("debianterm_home".equals(DebianDocumentsProvider.ROOT_ID_HOME),
            "Unexpected ROOT_ID_HOME");
        check("home:".equals(DebianDocumentsProvider.DOC_ID_PREFIX),
            "Unexpected DOC_ID_PREFIX");

        Path sandbox = Files.createTempDirectory("debianterm-saf-test");
        File baseDir = new File(sandbox.toFile(), "root");
        File notesDir = new File(baseDir, "notes");
        check(notesDir.mkdirs(), "Could not create temp SAF notes dir");
        File helloPy = new File(notesDir, "hello.py");
        Files.write(helloPy.toPath(), "print('hi')\n".getBytes(StandardCharsets.UTF_8));
        File scriptSh = new File(baseDir, "script.sh");
        Files.write(scriptSh.toPath(), "#!/bin/sh\necho ok\n".getBytes(StandardCharsets.UTF_8));

        Files.createSymbolicLink(new File(baseDir, "escape").toPath(), Paths.get("/sdcard"));
        Files.createSymbolicLink(new File(baseDir, "dangling_escape").toPath(), Paths.get("/etc/nonexistent_saf_test"));
        Files.createSymbolicLink(new File(notesDir, "rel_escape").toPath(), Paths.get("../../outside"));

        try {
            File resolvedRoot = DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:");
            check(resolvedRoot != null && resolvedRoot.getCanonicalPath().equals(baseDir.getCanonicalPath()),
                "Root documentId must resolve to baseDir");

            File resolvedPy = DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:notes/hello.py");
            check(resolvedPy != null && resolvedPy.getCanonicalPath().equals(helloPy.getCanonicalPath()),
                "Nested path must resolve cleanly");

            check(DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:../etc/passwd") == null,
                "Parent traversal must return null");
            check(DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:notes/../../etc") == null,
                "Nested traversal must return null");
            check(DebianDocumentsProvider.resolveDocumentFile(baseDir, "other:notes/hello.py") == null,
                "Wrong prefix must return null");
            check(DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:/etc/passwd") == null,
                "Absolute subpath must return null");
            check(DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:notes/") == null,
                "Trailing slash subpath must return null");
            check(DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:escape") == null,
                "External symlink to /sdcard must be blocked");
            check(DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:dangling_escape") == null,
                "Dangling external symlink must be blocked");
            check(DebianDocumentsProvider.resolveDocumentFile(baseDir, "home:notes/rel_escape") == null,
                "Relative escaping symlink must be blocked");

            check("home:notes/hello.py".equals(DebianDocumentsProvider.buildDocumentId(baseDir, helloPy)),
                "buildDocumentId mismatch for nested file");
            check(DebianDocumentsProvider.buildDocumentId(baseDir, new File(baseDir, "escape")) == null,
                "buildDocumentId must reject external symlink");

            check("vnd.android.document/directory".equals(DebianDocumentsProvider.guessMimeType(notesDir)),
                "Directory MIME type mismatch");
            check("text/x-python".equals(DebianDocumentsProvider.guessMimeType(helloPy)),
                "Python MIME type mismatch");
            check("text/x-shellscript".equals(DebianDocumentsProvider.guessMimeType(scriptSh)),
                "Shell script MIME type mismatch");
            check("application/octet-stream".equals(
                DebianDocumentsProvider.guessMimeType(new File(baseDir, "blob.unknownext987"))),
                "Unknown extension fallback MIME type mismatch");
        } finally {
            TarExtractor.deleteRecursivelyNoFollow(sandbox.toFile());
        }

        String manifest = new String(Files.readAllBytes(Paths.get("AndroidManifest.xml")), StandardCharsets.UTF_8);
        check(manifest.contains(".DebianDocumentsProvider")
            && manifest.contains("com.debianchroot.term.documents")
            && manifest.contains("android.permission.MANAGE_DOCUMENTS")
            && manifest.contains("android.content.action.DOCUMENTS_PROVIDER"),
            "AndroidManifest must register DebianDocumentsProvider with MANAGE_DOCUMENTS");

        System.out.println("[PASS] Test 18: DocumentsProvider traversal/symlink safety, MIME types & Manifest");
    }

    private static void testBackupManagerTarGzRoundTrip() throws Exception {
        Path sandbox = Files.createTempDirectory("debianterm-backup-test");
        File srcDir = new File(sandbox.toFile(), "src");
        File dstDir = new File(sandbox.toFile(), "dst");
        File archive = new File(sandbox.toFile(), "backup-test.tar.gz");

        try {
            check(srcDir.mkdirs() && dstDir.mkdirs(), "Failed creating backup test dirs");
            Files.write(new File(srcDir, "hello.txt").toPath(), "hola debian\n".getBytes(StandardCharsets.UTF_8));

            File binDir = new File(srcDir, "bin");
            check(binDir.mkdirs(), "Failed creating bin dir");
            File runSh = new File(binDir, "run.sh");
            Files.write(runSh.toPath(), "#!/bin/sh\necho ok\n".getBytes(StandardCharsets.UTF_8));
            TarExtractor.setMode(runSh, 0755);

            File emptyDir = new File(srcDir, "empty_dir");
            check(emptyDir.mkdirs(), "Failed creating empty dir");

            String longRel = "very_long_directory_segment_alpha_1234567890/"
                + "very_long_directory_segment_beta_1234567890/nested/deep_pax_file_name_check.txt";
            File longFile = new File(srcDir, longRel);
            check(longFile.getParentFile().mkdirs(), "Failed creating PAX deep dir");
            String paxPayload = "pax-ok-ñ-🚀";
            Files.write(longFile.toPath(), paxPayload.getBytes(StandardCharsets.UTF_8));

            Files.createSymbolicLink(new File(srcDir, "link_hello").toPath(), Paths.get("hello.txt"));
            Files.createSymbolicLink(new File(srcDir, "ext_storage_link").toPath(), Paths.get("/sdcard/Download"));

            File storageDir = new File(srcDir, "storage");
            File devDir = new File(srcDir, "dev");
            check(storageDir.mkdirs() && devDir.mkdirs(), "Failed creating excluded dirs");
            Files.createSymbolicLink(new File(storageDir, "shared").toPath(), Paths.get("/sdcard"));
            Files.write(new File(devDir, "dummy").toPath(), "skip".getBytes(StandardCharsets.UTF_8));

            Properties props = new Properties();
            props.setProperty("color_scheme", "catppuccin");
            props.setProperty("font_id", "nerd_meslo");
            props.setProperty("custom_extra_keys_v1", ExtraKeysBarView.PRESET_PROGRAMMING);
            byte[] metaBytes = TerminalSettings.serializePropertiesMap(props);

            BackupManager.BackupResult bres = BackupManager.createTarGz(
                srcDir,
                archive,
                BackupManager.META_ENTRY_NAME,
                metaBytes,
                new HashSet<>(Arrays.asList("storage", "dev")),
                null,
                null
            );
            check(bres.success && archive.isFile() && bres.archiveBytes > 0 && bres.entriesCount >= 5,
                "BackupManager.createTarGz failed: " + bres.message);

            BackupManager.RestoreResult rres = BackupManager.restoreTarGz(archive, dstDir, null, null);
            check(rres.success && rres.entriesCount >= 5,
                "BackupManager.restoreTarGz failed: " + rres.message);

            String restoredHello = new String(Files.readAllBytes(new File(dstDir, "hello.txt").toPath()), StandardCharsets.UTF_8);
            check("hola debian\n".equals(restoredHello), "Restored hello.txt mismatch");

            File restoredRun = new File(dstDir, "bin/run.sh");
            check(restoredRun.isFile() && restoredRun.canExecute(), "Restored bin/run.sh must remain executable");

            File restoredLong = new File(dstDir, longRel);
            check(restoredLong.isFile(), "PAX deep file (>115 chars) missing after restore");
            String restoredPaxPayload = new String(Files.readAllBytes(restoredLong.toPath()), StandardCharsets.UTF_8);
            check(paxPayload.equals(restoredPaxPayload), "PAX deep UTF-8 payload mismatch");

            check(new File(dstDir, "empty_dir").isDirectory(), "Empty directory missing after restore");

            Path restoredSym = new File(dstDir, "link_hello").toPath();
            check(Files.isSymbolicLink(restoredSym) && "hello.txt".equals(Files.readSymbolicLink(restoredSym).toString()),
                "Internal symlink mismatch after restore");

            check(!new File(dstDir, "ext_storage_link").exists() && !Files.isSymbolicLink(new File(dstDir, "ext_storage_link").toPath()),
                "External /sdcard symlink must be excluded from backup");
            check(!new File(dstDir, "storage").exists() && !new File(dstDir, "dev").exists(),
                "Top-level excluded dirs (storage, dev) must not appear in restored tree");

            check(rres.metadataBytes != null && rres.metadataBytes.length > 0, "Metadata bytes must be extracted");
            Properties restoredProps = TerminalSettings.deserializePropertiesMap(rres.metadataBytes);
            check("catppuccin".equals(restoredProps.getProperty("color_scheme"))
                && "nerd_meslo".equals(restoredProps.getProperty("font_id"))
                && ExtraKeysBarView.PRESET_PROGRAMMING.equals(restoredProps.getProperty("custom_extra_keys_v1")),
                "Restored settings metadata mismatch");
            check(!new File(dstDir, BackupManager.META_ENTRY_NAME).exists(),
                "Temporary metadata properties file must be cleaned from targetDir");
        } finally {
            TarExtractor.deleteRecursivelyNoFollow(sandbox.toFile());
        }

        System.out.println("[PASS] Test 19: BackupManager .tar.gz round-trip (perms, PAX >115c, symlinks, exclusions, metadata)");
    }

    private static void testExtraKeysCustomSpecAndFonts() throws Exception {
        List<List<ExtraKeysBarView.KeySpec>> std = ExtraKeysBarView.parseCustomSpec(ExtraKeysBarView.PRESET_STANDARD);
        check(std.size() == 2 && std.get(0).size() == 7 && std.get(1).size() == 7,
            "Standard preset must parse into 2 rows x 7 keys");
        check("ESC".equals(std.get(0).get(0).code) && "~".equals(std.get(0).get(0).altCode),
            "First standard key must be ESC:~");
        check(std.get(0).get(4).repeatable && "▲".equals(std.get(0).get(4).label),
            "UP key must be repeatable with ▲ label");
        check(std.get(1).get(1).isModifier && "CTRL".equals(std.get(1).get(1).code),
            "CTRL must be marked isModifier");

        List<List<ExtraKeysBarView.KeySpec>> prog = ExtraKeysBarView.parseCustomSpec(ExtraKeysBarView.PRESET_PROGRAMMING);
        check(prog.size() == 2 && "{".equals(prog.get(0).get(3).code) && "[".equals(prog.get(0).get(3).altCode)
            && "ENTER".equals(prog.get(1).get(6).code),
            "Programming preset mismatch");

        List<List<ExtraKeysBarView.KeySpec>> vim = ExtraKeysBarView.parseCustomSpec(ExtraKeysBarView.PRESET_TMUX_VIM);
        check(vim.size() == 2 && ":".equals(vim.get(0).get(1).code) && "BKSP".equals(vim.get(1).get(6).code)
            && vim.get(1).get(6).repeatable && "⌫".equals(vim.get(1).get(6).label),
            "Tmux/Vim preset mismatch");

        List<List<ExtraKeysBarView.KeySpec>> custom = ExtraKeysBarView.parseCustomSpec("ESC:~, /:|, (:)\nCTRL, ALT");
        check(custom.size() == 2 && custom.get(0).size() == 3 && custom.get(1).size() == 2
            && "(".equals(custom.get(0).get(2).code) && ")".equals(custom.get(0).get(2).altCode),
            "Custom spec parse mismatch");

        List<List<ExtraKeysBarView.KeySpec>> fallback = ExtraKeysBarView.parseCustomSpec("   \n  ");
        check(fallback.size() == 2 && fallback.get(0).size() == 7,
            "Empty spec must fallback to standard preset");

        Path fontPath = Paths.get("assets/fonts/MesloLGS_NF_Regular.ttf");
        check(Files.isRegularFile(fontPath) && Files.size(fontPath) > 1000000L,
            "Bundled Nerd Font must exist and exceed 1 MB");
        byte[] allFontBytes = Files.readAllBytes(fontPath);
        check(allFontBytes.length >= 4
            && allFontBytes[0] == 0x00 && allFontBytes[1] == 0x01
            && allFontBytes[2] == 0x00 && allFontBytes[3] == 0x00,
            "Bundled Nerd Font must start with valid TTF header 00 01 00 00");

        check(Modifier.isPublic(TerminalSettings.class.getMethod("getFontId").getModifiers()),
            "TerminalSettings.getFontId must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("setFontId", String.class).getModifiers()),
            "TerminalSettings.setFontId must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("getCustomExtraKeysSpec").getModifiers()),
            "TerminalSettings.getCustomExtraKeysSpec must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("setCustomExtraKeysSpec", String.class).getModifiers()),
            "TerminalSettings.setCustomExtraKeysSpec must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("isMaterialYouEnabled").getModifiers()),
            "TerminalSettings.isMaterialYouEnabled must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("setMaterialYouEnabled", boolean.class).getModifiers()),
            "TerminalSettings.setMaterialYouEnabled must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("exportMetadataBytes").getModifiers()),
            "TerminalSettings.exportMetadataBytes must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("importMetadataBytes", byte[].class).getModifiers()),
            "TerminalSettings.importMetadataBytes must be public");
        check(Modifier.isPublic(ExtraKeysBarView.class.getMethod("setCustomSpec", String.class).getModifiers()),
            "ExtraKeysBarView.setCustomSpec must be public");
        check(Modifier.isPublic(ExtraKeysBarView.class.getMethod("setAccentColor", int.class).getModifiers()),
            "ExtraKeysBarView.setAccentColor must be public");
        check(Modifier.isPublic(ExtraKeysBarView.class.getMethod("setBarSurfaceColor", int.class).getModifiers()),
            "ExtraKeysBarView.setBarSurfaceColor must be public");
        check(Modifier.isPublic(BackupManager.class.getMethod("backupRootHome", String.class, File.class).getModifiers()),
            "BackupManager.backupRootHome must be public");

        System.out.println("[PASS] Test 20: ExtraKeys custom spec/presets, bundled Nerd Font TTF & Phase 2 API");
    }

    private static void testBootAutostartLogicAndManifest() throws Exception {
        check(Boolean.TRUE.equals(BootReceiver.resolveBootMode(TerminalSettings.BOOT_TARGET_ROOT, TerminalSettings.MODE_PROOT, true, true, true)),
            "Explicit root boot target must select Root when available");
        check(BootReceiver.resolveBootMode(TerminalSettings.BOOT_TARGET_ROOT, TerminalSettings.MODE_PROOT, false, true, true) == null,
            "Explicit root boot target without su must return null");
        check(Boolean.FALSE.equals(BootReceiver.resolveBootMode(TerminalSettings.BOOT_TARGET_PROOT, TerminalSettings.MODE_ROOT, true, true, true)),
            "Explicit proot boot target must select PRoot");
        check(Boolean.FALSE.equals(BootReceiver.resolveBootMode(TerminalSettings.BOOT_TARGET_AUTO, TerminalSettings.MODE_PROOT, true, true, true)),
            "Auto boot target with PRoot preferred must choose PRoot");
        check(Boolean.FALSE.equals(BootReceiver.resolveBootMode(TerminalSettings.BOOT_TARGET_AUTO, TerminalSettings.MODE_ROOT, false, false, true)),
            "Auto boot target must fall back to PRoot when Root is unavailable");
        check(BootReceiver.resolveBootMode(TerminalSettings.BOOT_TARGET_AUTO, TerminalSettings.MODE_ROOT, false, false, false) == null,
            "Auto boot target with no Debian installed must return null");

        String trickyScript = "# comentario\necho 'hola $HOME' && echo \"__DEBIANTERM_BOOT_EOF__\"\nservice ssh status || true\n";
        String bootKeep = BootReceiver.buildBootCommand(trickyScript, true);
        String bootExit = BootReceiver.buildBootCommand("# solo comentarios\n", false);
        check(bootKeep.contains("/root/.debianterm/boot/*")
            && bootKeep.contains("exec /bin/bash -l")
            && !bootKeep.contains("tee "),
            "Keep-alive boot command must scan boot dir, avoid blocking pipe tee, and exec bash");
        check(bootExit.contains("exit \"$BOOT_RC\"") && !bootExit.contains("/bin/sh <<'"),
            "Comment-only boot command should skip heredoc and exit with BOOT_RC");

        for (int i = 0; i < 2; i++) {
            String cmd = (i == 0) ? bootKeep : bootExit;
            Path tmp = Paths.get("/tmp/test-boot-cmd-" + i + ".sh");
            Files.write(tmp, cmd.getBytes(StandardCharsets.UTF_8));
            try {
                Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
                check(p.waitFor() == 0, "Boot command sh -n failed (" + i + ")");
            } finally {
                Files.deleteIfExists(tmp);
            }
        }

        String manifest = new String(Files.readAllBytes(Paths.get("AndroidManifest.xml")), StandardCharsets.UTF_8);
        check(manifest.contains("android:versionCode=\"33\"") && manifest.contains("android:versionName=\"2.8.3\""),
            "AndroidManifest must bump versionCode=33 / versionName=2.8.3");
        check(manifest.contains("|density|") && manifest.contains("fontScale")
                && manifest.contains("layoutDirection") && manifest.contains("screenSize"),
            "MainActivity configChanges must cover density/fontScale/layoutDirection/screenSize");
        Path licensePath = Files.exists(Paths.get("LICENSE")) ? Paths.get("LICENSE") : Paths.get("../LICENSE");
        check(Files.exists(licensePath)
            && new String(Files.readAllBytes(licensePath), StandardCharsets.UTF_8)
                .contains("GNU GENERAL PUBLIC LICENSE"),
            "LICENSE must exist with GNU GENERAL PUBLIC LICENSE text");
        Path fundingPath = Files.exists(Paths.get(".github/FUNDING.yml"))
            ? Paths.get(".github/FUNDING.yml") : Paths.get("../.github/FUNDING.yml");
        check(Files.exists(fundingPath)
            && new String(Files.readAllBytes(fundingPath), StandardCharsets.UTF_8)
                .contains("ko_fi: teykercol"),
            ".github/FUNDING.yml must declare ko_fi: teykercol");
        check(manifest.contains("android.permission.RECEIVE_BOOT_COMPLETED")
            && manifest.contains(".BootReceiver")
            && manifest.contains("android.intent.action.BOOT_COMPLETED"),
            "AndroidManifest must register BootReceiver and RECEIVE_BOOT_COMPLETED");

        String bootAction = (String) DebianTermService.class.getField("ACTION_RUN_BOOT_TASKS").get(null);
        check("com.debianchroot.term.ACTION_RUN_BOOT_TASKS".equals(bootAction),
            "Unexpected ACTION_RUN_BOOT_TASKS: " + bootAction);
        check(Modifier.isPublic(TerminalSettings.class.getMethod("isBootAutostartEnabled").getModifiers()),
            "TerminalSettings.isBootAutostartEnabled must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("setBootAutostartEnabled", boolean.class).getModifiers()),
            "TerminalSettings.setBootAutostartEnabled must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("isSixelEnabled").getModifiers()),
            "TerminalSettings.isSixelEnabled must be public");
        check(Modifier.isPublic(TerminalSettings.class.getMethod("setSixelEnabled", boolean.class).getModifiers()),
            "TerminalSettings.setSixelEnabled must be public");

        System.out.println("[PASS] Test 21: BootReceiver resolution, POSIX boot script (sh -n) & Manifest");
    }

    private static void testSixelDecoderCore() {
        SixelDecoder dec = new SixelDecoder(true, 0xFF000000);
        String seq = "\"1;1;12;12#1;2;100;0;0#2;1;240;50;100#1!6~-#2!6~";
        for (int i = 0; i < seq.length(); i++) {
            dec.feed(seq.charAt(i));
        }
        SixelImage img = dec.finish();
        check(img != null && img.widthPx == 12 && img.heightPx == 12,
            "Sixel image expected 12x12, got " + (img == null ? "null" : (img.widthPx + "x" + img.heightPx)));
        check(img.pixels[0] == 0xFFFF0000, "Pixel (0,0) RGB red expected 0xFFFF0000, got " + Integer.toHexString(img.pixels[0]));
        check(img.pixels[6] == 0x00000000, "Transparent right gap expected 0x00000000");
        check(img.pixels[6 * 12] == 0xFF00FF00, "Pixel (0,6) VT340 HLS H=240 green expected 0xFF00FF00, got " + Integer.toHexString(img.pixels[6 * 12]));

        SixelDecoder opaque = new SixelDecoder(false, 0xFF112233);
        String opSeq = "#3;2;0;0;100!4~$" + "!2C";
        for (int i = 0; i < opSeq.length(); i++) {
            opaque.feed(opSeq.charAt(i));
        }
        SixelImage opImg = opaque.finish();
        check(opImg != null && opImg.widthPx == 4 && opImg.heightPx == 6,
            "Opaque Sixel without raster expected 4x6");
        check(opImg.pixels[0] == 0xFF0000FF && opImg.pixels[2 * 4 + 1] == 0xFF0000FF,
            "Opaque blue pixels mismatch");

        SixelDecoder huge = new SixelDecoder(true, 0xFF000000);
        String hugeSeq = "#1;2;100;100;100!50000~";
        for (int i = 0; i < hugeSeq.length(); i++) {
            huge.feed(hugeSeq.charAt(i));
        }
        SixelImage capped = huge.finish();
        check(capped != null && capped.widthPx == SixelDecoder.MAX_WIDTH,
            "Excessive repeat must cap at MAX_WIDTH=" + SixelDecoder.MAX_WIDTH);

        SixelDecoder demo = new SixelDecoder(true, 0xFF000000);
        String demoSeq = SixelDecoder.generateDemoSixelSequence();
        int qIdx = demoSeq.indexOf('q');
        int stIdx = demoSeq.lastIndexOf("\033\\");
        check(qIdx > 0 && stIdx > qIdx, "Demo Sixel sequence malformed");
        for (int i = qIdx + 1; i < stIdx; i++) {
            demo.feed(demoSeq.charAt(i));
        }
        SixelImage demoImg = demo.finish();
        check(demoImg != null && demoImg.widthPx == 240 && demoImg.heightPx == 72,
            "Demo Sixel must decode to 240x72");

        System.out.println("[PASS] Test 22: SixelDecoder RGB, HLS, raster attrs, RLE & safety cap");
    }

    private static void testTerminalEmulatorSixelIntegration() {
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 80, 24, 10, 20, 200, new StubSessionClient());
        check(em.isSixelEnabled(), "Sixel should default enabled");

        feed(em, "\033[c");
        String daOn = out.drainAscii();
        check(daOn.contains(";4;"), "DA1 must advertise Sixel (;4;) when enabled: " + daOn);

        em.setSixelEnabled(false);
        feed(em, "\033[c");
        String daOff = out.drainAscii();
        check(!daOff.contains(";4;"), "DA1 must omit ;4; when Sixel disabled: " + daOff);
        em.setSixelEnabled(true);

        feed(em, "\033[?1;1;0S");
        String regReply = out.drainAscii();
        check("\033[?1;0;256S".equals(regReply), "XTSMGRAPHICS color registers mismatch: " + regReply);

        feed(em, "\033[?2;1;0S");
        String geomReply = out.drainAscii();
        check("\033[?2;0;800;480S".equals(geomReply), "XTSMGRAPHICS geometry mismatch: " + geomReply);

        feed(em, "\r\nline1\r\n");
        int rowBefore = em.getCursorRow();
        long absBefore = em.getScreen().getBaseAbsoluteRow() + rowBefore;
        feed(em, "\033P0;1q\"1;1;40;40#1;2;100;50;0!40~-\033\\");
        List<SixelImage> imgs = em.getScreen().getSixelImages();
        check(imgs.size() == 1, "Expected 1 SixelImage in screen buffer, got " + imgs.size());
        SixelImage img = imgs.get(0);
        check(img.anchorAbsoluteRow == absBefore && img.rowSpan == 2,
            "Sixel image anchor/span mismatch: abs=" + img.anchorAbsoluteRow + " span=" + img.rowSpan);
        check(em.getCursorRow() == rowBefore + 2 && em.getCursorCol() == 0,
            "Cursor must advance 2 rows below 40px Sixel (cellH=20), got row=" + em.getCursorRow());

        StringBuilder more = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            more.append("scroll-line-").append(i).append("\r\n");
        }
        feed(em, more.toString());
        check(em.getScreen().getSixelImages().size() == 1 && img.anchorAbsoluteRow == absBefore,
            "Sixel anchorAbsoluteRow must stay fixed while screen scrolls into history");

        feed(em, "\033[?1049h");
        check(em.isAlternateBufferActive() && em.getScreen().getSixelImages().isEmpty(),
            "Alt screen must isolate Sixel list");
        feed(em, SixelDecoder.generateDemoSixelSequence());
        check(em.getScreen().getSixelImages().size() == 1, "Alt screen should hold its own Sixel");
        feed(em, "\033[2J");
        check(em.getScreen().getSixelImages().isEmpty(), "CSI 2 J must clear visible Sixel images");

        feed(em, "\033[?1049l");
        check(!em.isAlternateBufferActive() && em.getScreen().getSixelImages().size() == 1,
            "Main screen Sixel must survive alt screen exit");

        feed(em, "\033c");
        check(em.getScreen().getSixelImages().isEmpty(), "ESC c (RIS) must clear all Sixel images");

        System.out.println("[PASS] Test 23: TerminalEmulator Sixel DCS, DA1/XTSMGRAPHICS & scrollback anchoring");
    }

    private static void testLargeSyncRedrawAndEraseSettleAntiRewind() throws Exception {
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 80, 42, 10, 20, 10000, new StubSessionClient());
        em.setVisualRows(22);

        StringBuilder payload = new StringBuilder(140_000);
        for (int i = 1; i <= 2050; i++) {
            payload.append("conversation-turn-").append(i)
                .append(" [assistant] detailed reasoning payload to exceed 100KB frame size\r\n");
        }
        byte[] allBytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        check(allBytes.length > 100_000, "Payload must exceed 100KB, got " + allBytes.length);

        feed(em, "\033[?2026h\033[2J\033[3J\033[H");
        int offset = 0;
        while (offset < allBytes.length) {
            int len = Math.min(16_384, allBytes.length - offset);
            em.append(Arrays.copyOfRange(allBytes, offset, offset + len), len);
            offset += len;
            check(em.getDeferredScreenUpdateDelayMs() > 0L,
                "DECSET 2026 must remain deferred across large >100KB chunks");
        }

        feed(em, "\033[?2026l");
        check(em.getDeferredScreenUpdateDelayMs() == 0L,
            "CSI ? 2026 l must release frame defer immediately");
        check(em.isFollowingOutput() && em.getMaxTopRow() > 0,
            "Large redraw must keep bottom pan follow (maxTopRow=" + em.getMaxTopRow() + ")");
        String visibleTail = em.getScreen().getSelectedText(0, em.getMaxTopRow(), 79, em.getMaxTopRow() + 21);
        check(visibleTail.contains("conversation-turn-2050"),
            "Viewport must stay at latest line 2050 without rewinding");

        // Now verify destructive erase without DECSET 2026 coalesces for <= 64 ms then settles
        feed(em, "\033[2J\033[H");
        long eraseDefer = em.getDeferredScreenUpdateDelayMs();
        check(eraseDefer > 0L && eraseDefer <= 64L,
            "Non-2026 CSI 2 J must activate erase-settle defer (1..64ms), got " + eraseDefer);
        feed(em, "redrawn-prompt> ");
        Thread.sleep(25L);
        check(em.getDeferredScreenUpdateDelayMs() == 0L,
            "Erase-settle must expire after >16ms idle");

        System.out.println("[PASS] Test 24: Large >100KB DECSET 2026 coalesce & erase-settle anti-rewind");
    }

    private static void testScrolledUpPreservedAcrossCsi3jRedrawAndTranscriptCapacity() throws Exception {
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 80, 40, 10, 20, 10000, new StubSessionClient());

        StringBuilder conv = new StringBuilder();
        for (int i = 1; i <= 1500; i++) {
            conv.append("msg-line-").append(i).append("\r\n");
        }
        feed(em, conv.toString());

        int initialMaxTop = em.getMaxTopRow();
        double scrolledOffset = initialMaxTop - 200.0;
        em.setViewportOffset(scrolledOffset);
        check(!em.isFollowingOutput(), "User scrolled up 200 rows must unpin followOutput");

        // TUI runs full synchronized redraw including CSI 3 J (clear scrollback) + re-prints 1500 lines
        feed(em, "\033[?2026h\033[2J\033[3J\033[H");
        feed(em, conv.toString());
        feed(em, "\033[?2026l");
        check(em.getDeferredScreenUpdateDelayMs() == 0L, "Sync frame should settle cleanly");
        check(!em.isFollowingOutput(), "Scrolled-up user must NOT be yanked to bottom after CSI 3 J conversation redraw");
        double distAfterRedraw = em.getMaxTopRow() - em.getViewportOffset();
        check(Math.abs(distAfterRedraw - 200.0) <= 2.0,
            "Scrolled-up distance from bottom must stay ~200 rows, got " + distAfterRedraw);

        // Real bash clear while scrolled up leaves 0 transcript rows -> settles to bottom cleanly
        em.setViewportOffset(em.getMaxTopRow() - 100.0);
        feed(em, "\033[H\033[2J\033[3Juser@debian:~$ ");
        Thread.sleep(25L);
        check(em.getDeferredScreenUpdateDelayMs() == 0L, "Real clear settle should complete");
        check(em.isFollowingOutput() && em.getTopRow() == 0,
            "Real bash clear with 0 transcript lines must reset to follow at row 0");

        java.lang.reflect.Field f = DebianTermService.class.getDeclaredField("DEFAULT_TRANSCRIPT_ROWS");
        f.setAccessible(true);
        int transcriptRows = f.getInt(null);
        check(transcriptRows >= 10000, "DebianTermService.DEFAULT_TRANSCRIPT_ROWS must be >= 10000, got " + transcriptRows);

        System.out.println("[PASS] Test 25: CSI 3 J scrollback preservation across redraw & 10,000-row transcript");
    }

    private static void testSafeAppExitOnLastShellExit() throws Exception {
        check(DebianTermService.isInteractiveShellKind(DebianTermService.SessionKind.DEBIAN_ROOT),
            "DEBIAN_ROOT must be interactive shell kind");
        check(DebianTermService.isInteractiveShellKind(DebianTermService.SessionKind.DEBIAN_PROOT),
            "DEBIAN_PROOT must be interactive shell kind");
        check(DebianTermService.isInteractiveShellKind(DebianTermService.SessionKind.ANDROID_ROOT),
            "ANDROID_ROOT must be interactive shell kind");
        check(DebianTermService.isInteractiveShellKind(DebianTermService.SessionKind.ANDROID_SHELL),
            "ANDROID_SHELL must be interactive shell kind");

        check(!DebianTermService.isInteractiveShellKind(DebianTermService.SessionKind.COMMAND),
            "COMMAND must not trigger full-app auto-exit");
        check(!DebianTermService.isInteractiveShellKind(DebianTermService.SessionKind.DESKTOP_VNC),
            "DESKTOP_VNC must not trigger full-app auto-exit");
        check(!DebianTermService.isInteractiveShellKind(DebianTermService.SessionKind.DESKTOP_X11),
            "DESKTOP_X11 must not trigger full-app auto-exit");
        check(!DebianTermService.isInteractiveShellKind(null),
            "null session kind must return false");

        check(DebianTermService.shouldExitAppAfterSessionClosed(DebianTermService.SessionKind.DEBIAN_ROOT, 0),
            "Last DEBIAN_ROOT shell exit must exit app");
        check(DebianTermService.shouldExitAppAfterSessionClosed(DebianTermService.SessionKind.DEBIAN_PROOT, 0),
            "Last DEBIAN_PROOT shell exit must exit app");
        check(!DebianTermService.shouldExitAppAfterSessionClosed(DebianTermService.SessionKind.DEBIAN_ROOT, 1),
            "Non-last shell exit must stay in app");
        check(!DebianTermService.shouldExitAppAfterSessionClosed(DebianTermService.SessionKind.COMMAND, 0),
            "COMMAND completion must return to dashboard, not exit app");

        Method getKind = DebianTermService.class.getMethod("getSessionKind", TerminalSession.class);
        check(Modifier.isPublic(getKind.getModifiers()), "DebianTermService.getSessionKind must be public");

        System.out.println("[PASS] Test 26: Safe full-app exit policy on last interactive shell exit");
    }

    private static void testBuiltInNativeX11JniContract() throws Exception {
        ClassLoader cl = VerifyAll.class.getClassLoader();
        Class<?> cmdCls = Class.forName("com.termux.x11.CmdEntryPoint", false, cl);
        Class<?> bridgeCls = Class.forName("com.termux.x11.MainActivity", false, cl);
        Class<?> viewCls = Class.forName("com.termux.x11.LorieView", false, cl);
        Class<?> probeCls = Class.forName("com.termux.x11.LorieView$CriticalNativeProbe", false, cl);
        Class<?> aidlCls = ICmdEntryInterface.class;

        check("com.debianchroot.term.ACTION_X11_START".equals(CmdEntryPoint.ACTION_START),
            "CmdEntryPoint.ACTION_START mismatch");
        check(aidlCls.isInterface() && ICmdEntryInterface.Stub.class.getSuperclass() == android.os.Binder.class,
            "ICmdEntryInterface.Stub must extend android.os.Binder");

        // Verify CmdEntryPoint JNI contract (cmdentrypoint.cpp:63-65, 683-693)
        String[] cmdNatives = {
            "start", "getXConnection", "windowChanged", "cursorWindowChanged",
            "getLogcatOutput", "reportFatalError", "connected"
        };
        for (String name : cmdNatives) {
            boolean found = false;
            for (Method m : cmdCls.getDeclaredMethods()) {
                if (m.getName().equals(name) && Modifier.isNative(m.getModifiers())) {
                    found = true;
                    break;
                }
            }
            check(found, "CmdEntryPoint missing native method: " + name);
        }
        cmdCls.getDeclaredMethod("setDocumentTag", String.class);
        cmdCls.getDeclaredMethod("sendBroadcast");
        cmdCls.getDeclaredMethod("sendBroadcastDelayed");

        // Verify com.termux.x11.MainActivity JNI contract (activity.cpp:154-156, 624-630)
        java.lang.reflect.Field hb = bridgeCls.getDeclaredField("lastServerHeartbeat");
        check(hb.getType() == long.class, "MainActivity.lastServerHeartbeat must be long");
        bridgeCls.getDeclaredMethod("clientConnectedStateChanged");
        Method freeform = bridgeCls.getDeclaredMethod("nativeSetLaunchWindowingModeFreeform", Object.class);
        check(Modifier.isStatic(freeform.getModifiers()) && Modifier.isNative(freeform.getModifiers()),
            "nativeSetLaunchWindowingModeFreeform must be static native");

        // Verify LorieView JNI contract (activity.cpp:167-182, 249-301, 418-587)
        java.lang.reflect.Field actField = viewCls.getDeclaredField("activity");
        check(actField.getType() == bridgeCls, "LorieView.activity must have type com.termux.x11.MainActivity");
        Method probe = probeCls.getDeclaredMethod("probe", long.class);
        check(Modifier.isStatic(probe.getModifiers()) && Modifier.isNative(probe.getModifiers()),
            "LorieView$CriticalNativeProbe.probe(long) must be static native");

        viewCls.getDeclaredMethod("setClipboardText", String.class);
        viewCls.getDeclaredMethod("requestClipboard");
        viewCls.getDeclaredMethod("setRendererViewport",
            int.class, int.class, int.class, int.class,
            float.class, float.class, float.class, float.class);
        viewCls.getDeclaredMethod("resetIme");
        viewCls.getDeclaredMethod("onSyncReply", int.class);

        String[] viewNatives = {
            "nativeInit", "nativeDestroy", "setViewport", "setRendererZoom",
            "setZoomAnchor", "clearZoomAnchor", "setFollowCursorPan", "getCursorPosition",
            "sendSync", "setFiltering", "connect", "connected", "startLogcat",
            "setClipboardSyncEnabled", "sendClipboardAnnounce", "sendClipboardEvent",
            "sendWindowChange", "sendMouseEvent", "sendTouchEvent", "sendStylusEvent",
            "requestStylusEnabled", "sendLockKeysState", "sendKeyEvent", "sendTextEvent",
            "requestConnection", "getLastInputTimestamp", "markUserActivity", "getCursorState"
        };
        for (String name : viewNatives) {
            boolean found = false;
            for (Method m : viewCls.getDeclaredMethods()) {
                if (m.getName().equals(name) && Modifier.isNative(m.getModifiers())) {
                    found = true;
                    break;
                }
            }
            check(found, "LorieView missing native method: " + name);
        }

        // Verify native ELF binaries in jniLibs
        for (String abi : new String[] { "arm64-v8a", "armeabi-v7a" }) {
            Path so = Paths.get("jniLibs", abi, "libXlorie.so");
            check(Files.exists(so), "Missing libXlorie.so for " + abi);
            byte[] hdr = Files.readAllBytes(so);
            check(hdr.length > 1_000_000 && hdr[0] == 0x7f && hdr[1] == 'E' && hdr[2] == 'L' && hdr[3] == 'F',
                "Invalid ELF header/size for " + so);
        }

        Method envBuilder = DebianTermService.class.getMethod("buildRawSessionEnv", String.class);
        check(Modifier.isStatic(envBuilder.getModifiers()), "DebianTermService.buildRawSessionEnv must be public static");
        String[] rawEnv = DebianTermService.buildRawSessionEnv("/data/user/0/com.debianchroot.term/files");
        check(Arrays.stream(rawEnv).anyMatch(s -> s.startsWith("HOME=/data/user/0/com.debianchroot.term/files")),
            "buildRawSessionEnv must set HOME");
        check(Arrays.stream(rawEnv).anyMatch(s -> s.contains("/apex/com.android.art/bin")),
            "buildRawSessionEnv must include Android ART bin PATH for app_process");

        System.out.println("[PASS] Test 28: Built-in native X11 (libXlorie) JNI contract & ELF binaries");
    }

    private static void testDesktopOrientationAndResolution() throws Exception {
        check("fit".equals(TerminalSettings.GUI_RESOLUTION_FIT), "GUI_RESOLUTION_FIT must equal 'fit'");
        check(TerminalSettings.ALL_GUI_RESOLUTIONS.length == 4
                && "fit".equals(TerminalSettings.ALL_GUI_RESOLUTIONS[0]),
            "ALL_GUI_RESOLUTIONS[0] must be 'fit'");
        check("Ajustar".equals(TerminalSettings.getGuiResolutionDisplayLabel("fit")),
            "Display label for 'fit' must be 'Ajustar'");
        check("1280x720".equals(TerminalSettings.getGuiResolutionDisplayLabel("1280x720")),
            "Display label for '1280x720' must be preserved");
        check("auto".equals(TerminalSettings.GUI_ORIENTATION_AUTO), "GUI_ORIENTATION_AUTO mismatch");
        check("portrait".equals(TerminalSettings.GUI_ORIENTATION_PORTRAIT), "GUI_ORIENTATION_PORTRAIT mismatch");
        check("landscape".equals(TerminalSettings.GUI_ORIENTATION_LANDSCAPE), "GUI_ORIENTATION_LANDSCAPE mismatch");

        int[] p1 = DesktopManager.parseResolution("720x1280");
        check(p1[0] == 720 && p1[1] == 1280, "parseResolution 720x1280 failed");
        int[] p2 = DesktopManager.parseResolution("540x960");
        check(p2[0] == 540 && p2[1] == 960, "parseResolution 540x960 failed");
        int[] p3 = DesktopManager.parseResolution("1080x2400");
        check(p3[0] == 1080 && p3[1] == 2400, "parseResolution 1080x2400 failed");
        int[] pBad = DesktopManager.parseResolution("invalid");
        check(pBad[0] == 1280 && pBad[1] == 720, "parseResolution invalid fallback must be 1280x720");

        int[] fitPortrait = DesktopManager.computeFitResolution(1080, 2160, true);
        check(fitPortrait[0] == 720 && fitPortrait[1] == 1440,
            "computeFitResolution(1080, 2160, true) must be 720x1440, got " + fitPortrait[0] + "x" + fitPortrait[1]);
        int[] fitLand = DesktopManager.computeFitResolution(1080, 2160, false);
        check(fitLand[0] == 1440 && fitLand[1] == 720,
            "computeFitResolution(1080, 2160, false) must be 1440x720, got " + fitLand[0] + "x" + fitLand[1]);
        int[] fit720 = DesktopManager.computeFitResolution(720, 1400, true);
        check(fit720[0] == 720 && fit720[1] == 1400,
            "computeFitResolution(720, 1400, true) must be 720x1400, got " + fit720[0] + "x" + fit720[1]);

        int[][] samples = {
            { 1080, 1990 },
            { 1080, 2400 },
            { 1440, 3040 },
            { 720, 1520 }
        };
        for (int[] s : samples) {
            for (boolean port : new boolean[] { true, false }) {
                int[] fit = DesktopManager.computeFitResolution(s[0], s[1], port);
                check(fit[0] >= 480 && fit[1] >= 480, "Fit bounds must be >= 480");
                check(fit[0] % 8 == 0, "Fit width must be multiple of 8 for CVT: " + fit[0]);
                check(fit[1] % 2 == 0, "Fit height must be multiple of 2: " + fit[1]);
                check(port ? (fit[0] <= fit[1]) : (fit[0] >= fit[1]), "Fit orientation mismatch");
            }
        }

        int[] rFitPort = DesktopManager.resolveDesktopResolution("fit", "portrait", 1080, 2160);
        check(rFitPort[0] == 720 && rFitPort[1] == 1440, "resolveDesktopResolution fit portrait mismatch");
        int[] rFitLand = DesktopManager.resolveDesktopResolution("fit", "landscape", 1080, 2160);
        check(rFitLand[0] == 1440 && rFitLand[1] == 720, "resolveDesktopResolution fit landscape mismatch");
        int[] rFitAutoPort = DesktopManager.resolveDesktopResolution("fit", "auto", 1080, 2160);
        check(rFitAutoPort[0] == 720 && rFitAutoPort[1] == 1440, "resolveDesktopResolution fit auto portrait mismatch");
        int[] rFixedPort = DesktopManager.resolveDesktopResolution("1280x720", "portrait", 1080, 2160);
        check(rFixedPort[0] == 720 && rFixedPort[1] == 1280, "resolveDesktopResolution 1280x720 portrait must swap to 720x1280");
        int[] rFixedLand = DesktopManager.resolveDesktopResolution("960x540", "landscape", 1080, 2160);
        check(rFixedLand[0] == 960 && rFixedLand[1] == 540, "resolveDesktopResolution 960x540 landscape must be 960x540");

        String vncXfcePort = DesktopManager.generateVncStartCommand(DesktopManager.DESKTOP_XFCE, 720, 1440);
        check(vncXfcePort.contains("-geometry 720x1440"), "XFCE VNC must support portrait geometry 720x1440");
        String vncLxdePort = DesktopManager.generateVncStartCommand(DesktopManager.DESKTOP_LXDE, 540, 960);
        check(vncLxdePort.contains("-geometry 540x960"), "LXDE VNC must support portrait geometry 540x960");
        String[] vncScripts = { vncXfcePort, vncLxdePort };
        for (int idx = 0; idx < vncScripts.length; idx++) {
            Path tmp = Paths.get("/tmp/test-vnc-port-" + idx + ".sh");
            Files.write(tmp, vncScripts[idx].getBytes(StandardCharsets.UTF_8));
            try {
                Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
                check(p.waitFor() == 0, "Portrait VNC script sh -n failed (" + idx + ")");
            } finally {
                Files.deleteIfExists(tmp);
            }
        }

        Method setFit = LorieView.class.getMethod("setFitToScreen", boolean.class);
        check(Modifier.isPublic(setFit.getModifiers()), "LorieView.setFitToScreen(boolean) must be public");

        System.out.println("[PASS] Test 29: Desktop orientation & full-screen fit resolution (X11 & VNC)");
    }

    private static void shSyntaxCheck(String name, String script) throws Exception {
        Path tmp = Paths.get("/tmp/test-" + name + ".sh");
        Files.write(tmp, script.getBytes(StandardCharsets.UTF_8));
        try {
            Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
            check(p.waitFor() == 0, "sh -n failed for " + name);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static Process spawnDummy(String shellCmd, String display) throws Exception {
        ProcessBuilder pb = new ProcessBuilder("bash", "-c", shellCmd);
        if (display != null) {
            pb.environment().put("DISPLAY", display);
        }
        pb.redirectErrorStream(true);
        Process p = pb.start();
        Thread.sleep(300L);
        return p;
    }

    private static boolean waitDead(Process p, long ms) throws Exception {
        long deadline = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < deadline) {
            if (!p.isAlive()) return true;
            Thread.sleep(50L);
        }
        return !p.isAlive();
    }

    private static void runSnippet(String snippet) throws Exception {
        Process p = new ProcessBuilder("sh", "-c", snippet).redirectErrorStream(true).start();
        p.getOutputStream().close();
        byte[] drain = new byte[4096];
        while (p.getInputStream().read(drain) != -1) {
            // drain
        }
        check(p.waitFor() == 0, "cleanup snippet must exit 0");
    }

    private static void writeExtendedDesktopSize(DataOutputStream dos, int reason, int status, int w, int h, int id)
        throws Exception {
        dos.writeByte(0);
        dos.writeByte(0);
        dos.writeShort(1);
        dos.writeShort(reason);
        dos.writeShort(status);
        dos.writeShort(w);
        dos.writeShort(h);
        dos.writeInt(RfbClient.ENCODING_EXTENDED_DESKTOP_SIZE);
        dos.writeByte(1);
        dos.write(new byte[3]);
        dos.writeInt(id);
        dos.writeShort(0);
        dos.writeShort(0);
        dos.writeShort(w);
        dos.writeShort(h);
        dos.writeInt(0);
        dos.flush();
    }

    private static void testDesktopCleanupAndLiveVncResize() throws Exception {
        // 1) Generated cleanup snippets and desktop scripts must be valid POSIX sh
        String snipSrv0 = DesktopManager.buildCleanupDisplayProcessesSnippet(":0", true);
        String snipCli0 = DesktopManager.buildCleanupDisplayProcessesSnippet(":0", false);
        String snipSrv1 = DesktopManager.buildCleanupDisplayProcessesSnippet(":1", true);
        shSyntaxCheck("cleanup-srv0", snipSrv0);
        shSyntaxCheck("cleanup-cli0", snipCli0);
        shSyntaxCheck("cleanup-srv1", snipSrv1);
        check(snipSrv0.contains("CmdEntryPoint") && snipSrv0.contains("_dt_kill_display ':0' 1"),
            "X11 server cleanup must target CmdEntryPoint on :0");
        check(snipSrv1.contains("Xtigervnc") && snipSrv1.contains("_dt_kill_display ':1' 1"),
            "VNC server cleanup must target Xtigervnc on :1");
        check(snipCli0.contains("_dt_kill_display ':0' 0"), "Client cleanup must disable server kill");

        String x11Server = DesktopManager.generateBuiltInX11ServerCommand(
            "/data/app/x/base.apk", "/data/app/x/lib/arm64", "/data/local/debian/tmp", "/data/local/debian");
        int killIdx = x11Server.indexOf("_dt_kill_display ':0' 1");
        int rmIdx = x11Server.indexOf("rm -f \"$TMP_HOST/.X0-lock\"");
        check(killIdx >= 0 && rmIdx > killIdx,
            "X11 server must sweep orphaned :0 processes BEFORE removing .X0-lock/socket");
        shSyntaxCheck("x11-server", x11Server);

        String x11Client = DesktopManager.generateTermuxX11StartCommand(DesktopManager.DESKTOP_LXDE);
        check(x11Client.contains("_dt_kill_display ':0' 0") && !x11Client.contains("_dt_kill_display ':0' 1"),
            "X11 client script must only sweep clients, never the just-started :0 server");
        check(x11Client.contains("polkit/command=") && x11Client.contains("xset s off"),
            "LXDE session prep must neutralize lxpolkit and disable screen blanking");
        shSyntaxCheck("x11-client-lxde", x11Client);
        shSyntaxCheck("x11-client-xfce", DesktopManager.generateTermuxX11StartCommand(DesktopManager.DESKTOP_XFCE));

        String vnc = DesktopManager.generateVncStartCommand(DesktopManager.DESKTOP_LXDE, 720, 1280);
        int vKill = vnc.indexOf("_dt_kill_display ':1' 1");
        int vRm = vnc.indexOf("rm -f /tmp/.X1-lock");
        check(vKill >= 0 && vRm > vKill, "VNC must sweep orphaned :1 processes BEFORE removing .X1-lock");
        check(vnc.contains("xset s off") && vnc.contains("polkit/command="),
            "VNC LXDE prep must disable blanking and lxpolkit");
        shSyntaxCheck("vnc-lxde", vnc);

        // 2) Execute the sweeper against harmless dummies on a private display (:7), never :0/:1
        String snipSrv7 = DesktopManager.buildCleanupDisplayProcessesSnippet(":7", true);
        String snipCli7 = DesktopManager.buildCleanupDisplayProcessesSnippet(":7", false);
        Process server7 = spawnDummy("exec -a 'Xtigervnc :7' sleep 300", null);
        Process client7 = spawnDummy("exec -a xfce4-session sleep 301", ":7");
        Process other8 = spawnDummy("exec -a xfce4-session sleep 302", ":8");
        Process bystander = spawnDummy("exec sleep 303", ":7");
        try {
            runSnippet(snipCli7);
            check(waitDead(client7, 3000L), "Client sweep must kill xfce4-session bound to DISPLAY=:7");
            check(server7.isAlive(), "Client-only sweep must NOT kill the :7 server");
            check(other8.isAlive() && bystander.isAlive(), "Sweep must not touch other displays or unrelated processes");
            runSnippet(snipSrv7);
            check(waitDead(server7, 3000L), "Server sweep must kill Xtigervnc :7");
            check(other8.isAlive() && bystander.isAlive(), "Server sweep must not touch other displays or bystanders");
        } finally {
            server7.destroyForcibly();
            client7.destroyForcibly();
            other8.destroyForcibly();
            bystander.destroyForcibly();
        }

        // 3) Public API contract for lifecycle & orientation
        Method stopAsync = DebianTermService.class.getMethod("stopDesktopProcessesAsync", boolean.class, boolean.class);
        check(Modifier.isPublic(stopAsync.getModifiers()) && Modifier.isStatic(stopAsync.getModifiers()),
            "DebianTermService.stopDesktopProcessesAsync must be public static");
        check(Modifier.isPublic(DebianTermService.class.getMethod("removeSessionKeepDesktopProcesses", TerminalSession.class)
            .getModifiers()), "removeSessionKeepDesktopProcesses must be public");
        check(Modifier.isPublic(DebianTermService.class.getMethod("isSessionRootMode", TerminalSession.class)
            .getModifiers()), "isSessionRootMode must be public");
        check(Modifier.isPublic(LorieView.class.getMethod("setPreferredOrientation", String.class).getModifiers()),
            "LorieView.setPreferredOrientation must be public");
        check(Modifier.isPublic(RfbClient.class.getMethod("requestDesktopResize", int.class, int.class).getModifiers()),
            "RfbClient.requestDesktopResize must be public");
        boolean hasSizeListener = false;
        for (Method m : Class.forName("com.debianchroot.term.VncCanvasView", false, VerifyAll.class.getClassLoader())
                .getMethods()) {
            if (m.getName().equals("setSizeChangeListener")) {
                hasSizeListener = true;
            }
        }
        check(hasSizeListener, "VncCanvasView.setSizeChangeListener must exist");

        // 4) Live RFB resize via ExtendedDesktopSize (-308) + SetDesktopSize (251)
        final AtomicReference<String> srvErr = new AtomicReference<>();
        final AtomicBoolean sawExtEncoding = new AtomicBoolean(false);
        final AtomicReference<int[]> setSize = new AtomicReference<>();
        final CountDownLatch resized = new CountDownLatch(1);
        final AtomicReference<int[]> resizeSeen = new AtomicReference<>();
        final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = ss.getLocalPort();

        Thread srv = new Thread(() -> {
            try (Socket s = ss.accept()) {
                DataInputStream dis = new DataInputStream(s.getInputStream());
                DataOutputStream dos = new DataOutputStream(s.getOutputStream());
                dos.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
                dos.flush();
                dis.readFully(new byte[12]);
                dos.writeByte(1);
                dos.writeByte(1);
                dos.flush();
                check(dis.readUnsignedByte() == 1, "Expected Security None");
                dos.writeInt(0);
                dos.flush();
                dis.readUnsignedByte(); // ClientInit
                dos.writeShort(1280);
                dos.writeShort(720);
                dos.write(new byte[16]);
                byte[] nm = "MockVnc".getBytes(StandardCharsets.UTF_8);
                dos.writeInt(nm.length);
                dos.write(nm);
                dos.flush();

                dis.readFully(new byte[20]); // SetPixelFormat
                check(dis.readUnsignedByte() == 2, "Expected SetEncodings");
                dis.readUnsignedByte();
                int n = dis.readUnsignedShort();
                for (int i = 0; i < n; i++) {
                    if (dis.readInt() == RfbClient.ENCODING_EXTENDED_DESKTOP_SIZE) {
                        sawExtEncoding.set(true);
                    }
                }
                dis.readFully(new byte[10]); // FramebufferUpdateRequest
                writeExtendedDesktopSize(dos, 0, 0, 1280, 720, 42);

                long deadline = System.currentTimeMillis() + 8000L;
                while (System.currentTimeMillis() < deadline) {
                    int t = dis.read();
                    if (t == -1) break;
                    if (t == 3) {
                        dis.readFully(new byte[9]);
                    } else if (t == 5) {
                        dis.readFully(new byte[5]);
                    } else if (t == 251) {
                        byte[] b = new byte[23];
                        dis.readFully(b);
                        int w = ((b[1] & 0xff) << 8) | (b[2] & 0xff);
                        int h = ((b[3] & 0xff) << 8) | (b[4] & 0xff);
                        int id = ((b[7] & 0xff) << 24) | ((b[8] & 0xff) << 16) | ((b[9] & 0xff) << 8) | (b[10] & 0xff);
                        check(b[5] == 1, "SetDesktopSize must carry exactly 1 screen");
                        setSize.set(new int[] { w, h, id });
                        writeExtendedDesktopSize(dos, 1, 0, w, h, id);
                    } else {
                        break;
                    }
                }
            } catch (Throwable t) {
                srvErr.set(t.toString());
            } finally {
                try { ss.close(); } catch (Exception ignored) { }
            }
        }, "MockRfbResizeServer");
        srv.setDaemon(true);
        srv.start();

        RfbClient client = new RfbClient();
        try {
            client.connectWithRetry("127.0.0.1", port, "", 5, 50L, new RfbClient.FrameListener() {
                @Override public void onConnected(int width, int height, String desktopName) { }
                @Override
                public void onFramebufferResize(int width, int height) {
                    if (width == 720 && height == 1440) {
                        resizeSeen.set(new int[] { width, height });
                        resized.countDown();
                    }
                }
                @Override public void onFrameUpdated(int[] pixels, int width, int height, int x, int y, int w, int h) { }
                @Override public void onServerCutText(String text) { }
                @Override public void onDisconnected(String reason) { }
            });

            long until = System.currentTimeMillis() + 4000L;
            while (System.currentTimeMillis() < until && !client.supportsDesktopResize()) {
                Thread.sleep(40L);
            }
            check(client.supportsDesktopResize(), "Client must detect ExtendedDesktopSize support (err=" + srvErr.get() + ")");
            check(sawExtEncoding.get(), "SetEncodings must advertise ExtendedDesktopSize (-308)");
            java.lang.reflect.Field wf = RfbClient.class.getDeclaredField("mWriteExecutor");
            wf.setAccessible(true);
            check(wf.get(client) != null, "RfbClient must maintain dedicated async mWriteExecutor to avoid NetworkOnMainThreadException");
            client.sendPointerEvent(0, 10, 10);
            check(client.requestDesktopResize(720, 1440), "requestDesktopResize must send SetDesktopSize when supported");
            check(resized.await(4, TimeUnit.SECONDS), "Client must report resize to 720x1440 (err=" + srvErr.get() + ")");
            int[] sent = setSize.get();
            check(sent != null && sent[0] == 720 && sent[1] == 1440 && sent[2] == 42,
                "Server must receive SetDesktopSize 720x1440 for screen id 42");
            check(client.getWidth() == 720 && client.getHeight() == 1440, "Client framebuffer must follow resize");
            check(!client.requestDesktopResize(720, 1440), "Requesting current size must be a no-op");
        } finally {
            client.disconnect();
        }

        System.out.println("[PASS] Test 30: Orphan X11/VNC sweeper, session scripts (sh -n), live RFB resize & lifecycle API");
    }

    private static void testPowerAndResourceOptimizations() throws Exception {
        // 1) DesktopManager /proc sweeper must never feed /proc/<pid>/{cmdline,environ} directly to tr (ESRCH spin bug)
        String snipSrv0 = DesktopManager.buildCleanupDisplayProcessesSnippet(":0", true);
        String snipSrv1 = DesktopManager.buildCleanupDisplayProcessesSnippet(":1", true);
        for (String snip : new String[] { snipSrv0, snipSrv1 }) {
            check(!snip.contains("< \"$_dt_p/cmdline\"") && !snip.contains("< \"$_dt_p/environ\""),
                "Cleanup snippet must pipe via dd instead of redirecting /proc files directly to tr");
            check(snip.contains("dd if=\"$_dt_p/cmdline\"") && snip.contains("dd if=\"$_dt_p/environ\""),
                "Cleanup snippet must read /proc cmdline & environ with bounded dd");
        }
        shSyntaxCheck("cleanup-dd-srv0", snipSrv0);
        shSyntaxCheck("cleanup-dd-srv1", snipSrv1);

        // Verify large >8 KB environment before DISPLAY=:7 is still matched and killed, and concurrent ESRCH churn cannot hang
        StringBuilder bigPad = new StringBuilder(12288);
        for (int i = 0; i < 12288; i++) {
            bigPad.append('X');
        }
        ProcessBuilder pbBig = new ProcessBuilder("bash", "-c", "exec -a xfce4-session sleep 305");
        pbBig.environment().put("AAAA_PAD", bigPad.toString());
        pbBig.environment().put("DISPLAY", ":7");
        pbBig.redirectErrorStream(true);
        Process largeEnvProc = pbBig.start();
        Thread.sleep(250L);

        final AtomicBoolean churnRun = new AtomicBoolean(true);
        Thread churnThread = new Thread(() -> {
            while (churnRun.get()) {
                try {
                    Process c = new ProcessBuilder("/bin/true").start();
                    c.waitFor();
                } catch (Throwable ignored) {
                }
            }
        }, "ProcEsrchChurn");
        churnThread.setDaemon(true);
        churnThread.start();
        try {
            long t0 = System.currentTimeMillis();
            runSnippet(DesktopManager.buildCleanupDisplayProcessesSnippet(":7", false));
            runSnippet(DesktopManager.buildCleanupDisplayProcessesSnippet(":7", true));
            long elapsedMs = System.currentTimeMillis() - t0;
            check(elapsedMs < 4000L, "ESRCH-safe /proc cleanup took too long: " + elapsedMs + "ms");
            check(waitDead(largeEnvProc, 3000L), "Sweeper must detect DISPLAY=:7 even with >12KB env");
        } finally {
            churnRun.set(false);
            largeEnvProc.destroyForcibly();
            churnThread.join(1000L);
        }

        // 2) RfbClient.setPaused(true/false) must halt FramebufferUpdateRequest loops in background and resume immediately
        final java.util.concurrent.atomic.AtomicInteger reqCount = new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger frameCount = new java.util.concurrent.atomic.AtomicInteger(0);
        final CountDownLatch firstFrame = new CountDownLatch(1);
        final AtomicReference<String> rfbErr = new AtomicReference<>();
        final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = ss.getLocalPort();

        Thread rfbSrv = new Thread(() -> {
            try (Socket s = ss.accept()) {
                DataInputStream dis = new DataInputStream(s.getInputStream());
                DataOutputStream dos = new DataOutputStream(s.getOutputStream());
                dos.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
                dos.flush();
                dis.readFully(new byte[12]);
                dos.writeByte(1);
                dos.writeByte(1);
                dos.flush();
                check(dis.readUnsignedByte() == 1, "Expected Security None");
                dos.writeInt(0);
                dos.flush();
                dis.readUnsignedByte(); // ClientInit
                dos.writeShort(1280);
                dos.writeShort(720);
                dos.write(new byte[16]);
                dos.writeInt(0); // desktop name length
                dos.flush();

                dis.readFully(new byte[20]); // SetPixelFormat
                check(dis.readUnsignedByte() == 2, "Expected SetEncodings");
                dis.readUnsignedByte();
                int encCount = dis.readUnsignedShort();
                dis.readFully(new byte[encCount * 4]);

                long deadline = System.currentTimeMillis() + 8000L;
                while (System.currentTimeMillis() < deadline) {
                    int t = dis.read();
                    if (t == -1) break;
                    if (t == 3) {
                        dis.readFully(new byte[9]);
                        reqCount.incrementAndGet();
                        Thread.sleep(25L);
                        dos.writeByte(0); // FramebufferUpdate
                        dos.writeByte(0); // padding
                        dos.writeShort(1); // numRects
                        dos.writeShort(0);
                        dos.writeShort(0);
                        dos.writeShort(1);
                        dos.writeShort(1);
                        dos.writeInt(RfbClient.ENCODING_RAW);
                        dos.writeInt(0x11223344);
                        dos.flush();
                    } else {
                        break;
                    }
                }
            } catch (Throwable t) {
                rfbErr.set(t.toString());
            } finally {
                try { ss.close(); } catch (Exception ignored) { }
            }
        }, "MockRfbPauseServer");
        rfbSrv.setDaemon(true);
        rfbSrv.start();

        RfbClient client = new RfbClient();
        try {
            client.connectWithRetry("127.0.0.1", port, "", 5, 50L, new RfbClient.FrameListener() {
                @Override public void onConnected(int width, int height, String desktopName) { }
                @Override public void onFramebufferResize(int width, int height) { }
                @Override
                public void onFrameUpdated(int[] pixels, int width, int height, int x, int y, int w, int h) {
                    frameCount.incrementAndGet();
                    firstFrame.countDown();
                }
                @Override public void onServerCutText(String text) { }
                @Override public void onDisconnected(String reason) { }
            });

            check(firstFrame.await(4, TimeUnit.SECONDS),
                "Expected initial RFB frame (err=" + rfbErr.get() + ")");
            check(!client.isPaused(), "RfbClient must start unpaused");

            client.setPaused(true);
            check(client.isPaused(), "RfbClient.isPaused() must return true after setPaused(true)");
            Thread.sleep(120L); // drain any single in-flight frame
            int reqAtPause = reqCount.get();
            Thread.sleep(250L);
            check(reqCount.get() == reqAtPause,
                "Paused RfbClient must not send FramebufferUpdateRequest (before=" + reqAtPause
                    + ", after=" + reqCount.get() + ")");

            int framesBeforeResume = frameCount.get();
            client.setPaused(false);
            check(!client.isPaused(), "RfbClient.isPaused() must return false after setPaused(false)");
            long resumeUntil = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < resumeUntil
                    && (reqCount.get() <= reqAtPause || frameCount.get() <= framesBeforeResume)) {
                Thread.sleep(25L);
            }
            check(reqCount.get() > reqAtPause && frameCount.get() > framesBeforeResume,
                "Resumed RfbClient must immediately request and deliver fresh frames (err=" + rfbErr.get() + ")");
        } finally {
            client.disconnect();
            rfbSrv.join(2000L);
        }

        // 3) LorieView host pause API, CmdEntryPoint JNI signatures & DebianTermService power-safe WifiLock
        Method setHostPaused = LorieView.class.getMethod("setHostPaused", boolean.class);
        Method isHostPaused = LorieView.class.getMethod("isHostPaused");
        check(Modifier.isPublic(setHostPaused.getModifiers()), "LorieView.setHostPaused(boolean) must be public");
        check(Modifier.isPublic(isHostPaused.getModifiers()) && isHostPaused.getReturnType() == boolean.class,
            "LorieView.isHostPaused() must be public boolean");

        CmdEntryPoint.class.getDeclaredMethod("sendBroadcast");
        CmdEntryPoint.class.getDeclaredMethod("sendBroadcastDelayed");

        String svcSrc = new String(
            Files.readAllBytes(Paths.get("src/com/debianchroot/term/DebianTermService.java")),
            StandardCharsets.UTF_8);
        check(svcSrc.contains("WIFI_MODE_FULL") && !svcSrc.contains("WIFI_MODE_FULL_HIGH_PERF"),
            "DebianTermService must use WIFI_MODE_FULL instead of deprecated WIFI_MODE_FULL_HIGH_PERF");

        System.out.println("[PASS] Test 31: Power & CPU optimizations (ESRCH-safe /proc sweeper, RFB pause/resume, adaptive X11 cursor & WifiLock)");
    }

    private static void testSingleShotRootProbeAndCache() throws Exception {
        String scriptWithPhantom = ChrootManager.buildUnifiedInspectScript(
            "/debug_ramdisk/su", "/data/local/debian", "/data/local/bin/debian", true);
        String scriptNoPhantom = ChrootManager.buildUnifiedInspectScript(
            "/debug_ramdisk/su", "/data/local/debian", "/data/local/bin/debian", false);
        shSyntaxCheck("unified-inspect-phantom", scriptWithPhantom);
        shSyntaxCheck("unified-inspect-nophantom", scriptNoPhantom);
        check(scriptWithPhantom.contains("__DT_ROOT_OK__") && scriptWithPhantom.contains("__DT_PHANTOM_BEGIN__"),
            "Unified inspect script must emit root & phantom markers");
        check(!scriptNoPhantom.contains("__DT_PHANTOM_BEGIN__"),
            "Unified inspect script with includePhantom=false must omit phantom markers");
        check(scriptWithPhantom.contains("ls -ld /proc/[0-9]*/root")
                && scriptWithPhantom.contains("du -shx")
                && scriptWithPhantom.contains("_dt_t2 settings get")
                && scriptWithPhantom.contains("$C/usr/bin/bash"),
            "Unified inspect script must use fast single-pass /proc root scan, du -shx, bounded settings timeout & /usr/bin/bash fallback");
        check(ChrootManager.ROOT_NEG_CACHE_TTL_MS > 0
                && ChrootManager.ROOT_NEG_CACHE_TTL_MS < ChrootManager.ROOT_STATUS_CACHE_TTL_MS,
            "Negative root cache TTL must be much shorter than positive root cache TTL");

        Path mockRoot = Files.createTempDirectory("dt-mock-chroot");
        Path mockScript = Files.createTempFile("dt-mock-entry", ".sh");
        try {
            Path binDir = Files.createDirectories(mockRoot.resolve("bin"));
            Path usrBinDir = Files.createDirectories(mockRoot.resolve("usr/bin"));
            Path etcDir = Files.createDirectories(mockRoot.resolve("etc"));

            Path bashFile = binDir.resolve("bash");
            Files.write(bashFile, "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
            bashFile.toFile().setExecutable(true);

            Path lxdeFile = usrBinDir.resolve("startlxde");
            Files.write(lxdeFile, "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
            lxdeFile.toFile().setExecutable(true);

            Path vncFile = usrBinDir.resolve("Xtigervnc");
            Files.write(vncFile, "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
            vncFile.toFile().setExecutable(true);

            Files.write(etcDir.resolve("debian_version"), "12.8\n".getBytes(StandardCharsets.UTF_8));
            Files.write(etcDir.resolve("os-release"),
                "PRETTY_NAME=\"Debian GNU/Linux 12 (bookworm)\"\n".getBytes(StandardCharsets.UTF_8));
            Files.write(mockScript, "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
            mockScript.toFile().setExecutable(true);

            String cmd = ChrootManager.buildUnifiedInspectScript(
                "mock_su", mockRoot.toString(), mockScript.toString(), true);
            String fullScript =
                "id() { echo 0; }\n" +
                "mock_su() { echo '27.0:MAGISKSU'; }\n" +
                "settings() {\n" +
                "  if [ \"$3\" = 'settings_enable_monitor_phantom_procs' ]; then echo 'false'; " +
                "else echo 'max_phantom_processes=65536'; fi\n" +
                "}\n" +
                "device_config() { echo '2147483647'; }\n" +
                cmd;

            long t0 = System.currentTimeMillis();
            Process p = new ProcessBuilder("sh", "-c", fullScript).redirectErrorStream(true).start();
            p.getOutputStream().close();
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = p.getInputStream().read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            int rc = p.waitFor();
            long elapsedMs = System.currentTimeMillis() - t0;
            String stdout = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            check(rc == 0, "Mock unified inspect script failed rc=" + rc + " out=" + stdout);
            check(elapsedMs < 5000L, "Unified inspect script must finish fast (<5s), took " + elapsedMs + "ms");

            ChrootManager.ChrootStatus st = new ChrootManager.ChrootStatus();
            check(ChrootManager.parseUnifiedInspectOutput(stdout, "mock_su", st),
                "parseUnifiedInspectOutput must return true on valid stdout");
            check(st.hasRoot && "mock_su".equals(st.suPath) && "27.0:MAGISKSU".equals(st.suVersion),
                "Parsed suPath/suVersion mismatch: " + st.suPath + " / " + st.suVersion);
            check(st.rootfsExists && st.entryScriptExists, "rootfsExists and entryScriptExists must be true");
            check("Debian GNU/Linux 12 (bookworm)".equals(st.debianPrettyName),
                "Expected pretty name bookworm, got: " + st.debianPrettyName);
            check(!st.rootfsSizeSummary.isEmpty(), "rootfsSizeSummary must be populated");
            check(st.rootDesktopProbed && st.rootLxdeInstalled && !st.rootXfceInstalled && st.rootVncServerInstalled,
                "Unified probe must populate LXDE + VNC desktop status");
            check(st.phantomProbed && "false".equals(st.phantomMonitorFlag)
                    && "2147483647".equals(st.phantomDeviceConfigMax),
                "Unified probe must populate Phantom Process status fields");

            // Verify DesktopManager and PhantomProcessManager reuse probed data with 0 extra su calls
            SystemRequirements.Report mockReport = SystemRequirements.evaluateBaseChecks(
                35, "15", "arm64-v8a", 8192, 4096, 20000, 64000,
                true, true, true, st.suPath, st.suVersion, true, true);
            mockReport.rootStatus = st;
            DesktopManager.DesktopStatus ds = DesktopManager.inspectDesktopStatus(
                null, mockReport, mockRoot.toString());
            check(ds.rootLxdeInstalled && !ds.rootXfceInstalled && ds.rootVncServerInstalled,
                "DesktopManager must reuse rootDesktopProbed without invoking su");

            PhantomProcessManager.Status ps = PhantomProcessManager.inspectForApi(35, null, st);
            check(ps.affectedApi && ps.monitoringDisabled && ps.knownMitigated,
                "PhantomProcessManager must reuse phantomProbed without invoking su");

            // Verify deep copy isolation of ChrootStatus.activeMounts and lastProbeError preservation
            st.activeMounts.add("/mock/proc");
            st.lastProbeError = "/system/bin/su exit=124";
            ChrootManager.ChrootStatus copy = st.copy();
            copy.activeMounts.add("/mock/sys");
            check(st.activeMounts.size() == 1 && copy.activeMounts.size() == 2,
                "ChrootStatus.copy() must clone activeMounts list independently");
            check("/system/bin/su exit=124".equals(copy.lastProbeError),
                "ChrootStatus.copy() must preserve lastProbeError");

            // Verify public cache/API methods remain intact
            Class<?> ctxCls = Class.forName("android.content.Context");
            check(Modifier.isPublic(ChrootManager.class.getMethod("clearSuCache").getModifiers()),
                "ChrootManager.clearSuCache must be public");
            check(Modifier.isPublic(ChrootManager.class.getMethod("invalidateStatusCache").getModifiers()),
                "ChrootManager.invalidateStatusCache must be public");
            check(Modifier.isPublic(ChrootManager.class.getMethod("inspectStatusCached",
                String.class, String.class, boolean.class).getModifiers()),
                "ChrootManager.inspectStatusCached must be public");
            check(Modifier.isPublic(SystemRequirements.class.getMethod("runCheck",
                ctxCls, TerminalSettings.class, boolean.class).getModifiers()),
                "SystemRequirements.runCheck(Context, TerminalSettings, boolean) must be public");

            // Verify canonical deduplication in buildSuCandidateList prevents duplicate Magisk su prompts
            Path suDir = Files.createTempDirectory("dt-su-canon");
            Path magiskTarget = suDir.resolve("magisk");
            Path suLink = suDir.resolve("su");
            try {
                Files.write(magiskTarget, "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
                Files.createSymbolicLink(suLink, magiskTarget.getFileName());
                List<String> cands = ChrootManager.buildSuCandidateList(suLink.toString(), suDir.toString());
                check(!cands.isEmpty() && suLink.toString().equals(cands.get(0)),
                    "Preferred su symlink must appear first in buildSuCandidateList");
                String realTarget = magiskTarget.toRealPath().toString();
                int canonHits = 0;
                for (String c : cands) {
                    if (c.startsWith("/")) {
                        Path cp = Paths.get(c);
                        if (Files.exists(cp)) {
                            try {
                                if (realTarget.equals(cp.toRealPath().toString())) {
                                    canonHits++;
                                }
                            } catch (java.io.IOException ignored) {
                            }
                        }
                    }
                }
                check(canonHits == 1,
                    "PATH scan must deduplicate canonical su targets (expected 1, got " + canonHits + ")");
            } finally {
                Files.deleteIfExists(suLink);
                Files.deleteIfExists(magiskTarget);
                Files.deleteIfExists(suDir);
            }
        } finally {
            Files.deleteIfExists(mockScript);
            Files.deleteIfExists(mockRoot.resolve("bin/bash"));
            Files.deleteIfExists(mockRoot.resolve("usr/bin/startlxde"));
            Files.deleteIfExists(mockRoot.resolve("usr/bin/Xtigervnc"));
            Files.deleteIfExists(mockRoot.resolve("etc/debian_version"));
            Files.deleteIfExists(mockRoot.resolve("etc/os-release"));
            Files.deleteIfExists(mockRoot.resolve("bin"));
            Files.deleteIfExists(mockRoot.resolve("usr/bin"));
            Files.deleteIfExists(mockRoot.resolve("usr"));
            Files.deleteIfExists(mockRoot.resolve("etc"));
            Files.deleteIfExists(mockRoot);
        }

        System.out.println("[PASS] Test 32: Single-shot unified su probe, root status TTL cache & zero-su Desktop/Phantom reuse");
    }

    private static void testMouseTrackingMutualExclusionAndScrollSelectionContract() throws Exception {
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 80, 24, 10, 20, 2000, new StubSessionClient());

        feed(em, "\033[?1000h");
        check(em.isMouseTrackingActive(), "DECSET 1000 should enable mouse tracking");

        feed(em, "\033[?1002h");
        check(em.isMouseTrackingActive(), "DECSET 1002 should enable mouse tracking");

        feed(em, "\033[?1002l");
        check(!em.isMouseTrackingActive(),
            "Resetting 1002 after 1000->1002 must leave mouse tracking inactive");

        feed(em, "\033[?1000h\033[?1003h");
        check(em.isMouseTrackingActive(), "DECSET 1003 should enable mouse tracking");

        feed(em, "\033[?1003l");
        check(!em.isMouseTrackingActive(),
            "Resetting 1003 after 1000->1003 must leave mouse tracking inactive");

        feed(em, "\033[3S");
        check(em.getScrollCounter() == 3,
            "Full-screen CSI 3S must increment scrollCounter by 3 (got " + em.getScrollCounter() + ")");
        em.clearScrollCounter();
        check(em.getScrollCounter() == 0, "clearScrollCounter must reset scrollCounter to 0");

        feed(em, "\033[2;10r\033[2S");
        check(em.getScrollCounter() == 0,
            "Partial-margin CSI 2S must not increment scrollCounter (got " + em.getScrollCounter() + ")");

        check(Modifier.isPublic(TerminalView.class.getMethod("getSubRowOffsetPixels").getModifiers()),
            "TerminalView.getSubRowOffsetPixels must be public");

        System.out.println("[PASS] Test 33: Mouse tracking mutual exclusion, full-screen scrollCounter & sub-row selection offset");
    }

    private static void testDebianUpgradeManager() throws Exception {
        check("bookworm".equals(DebianUpgradeManager.parseOsReleaseCodename(
            "PRETTY_NAME=\"Debian GNU/Linux 12 (bookworm)\"\nVERSION_CODENAME=bookworm\n", "")),
            "parseOsReleaseCodename should parse bookworm");
        check("trixie".equals(DebianUpgradeManager.parseOsReleaseCodename("", "13.0")),
            "parseOsReleaseCodename should fall back to debian_version 13.0 -> trixie");
        check("trixie".equals(DebianUpgradeManager.resolveNextCodename("bookworm")),
            "bookworm next codename must be trixie");
        check("bookworm".equals(DebianUpgradeManager.resolveNextCodename("bullseye")),
            "bullseye next codename must be bookworm");
        check("".equals(DebianUpgradeManager.resolveNextCodename("trixie")),
            "trixie must have no next codename");
        check("Debian 13".equals(DebianUpgradeManager.shortDisplayName("Debian GNU/Linux 13 (trixie)")),
            "shortDisplayName should return Debian 13 for trixie");
        check("Debian 12".equals(DebianUpgradeManager.shortDisplayName("Debian GNU/Linux 12 (bookworm)")),
            "shortDisplayName should return Debian 12 for bookworm");
        check(DebianUpgradeManager.isThirdPartyRepoFilename("tailscale.list"),
            "tailscale.list must be detected as third-party repo");
        check(!DebianUpgradeManager.isThirdPartyRepoFilename("debian.sources"),
            "debian.sources must not be treated as third-party repo");
        check(!DebianUpgradeManager.isThirdPartyRepoFilename("tailscale.list.bak"),
            ".bak files must not be treated as third-party repo");

        // Mock PRoot rootfs inspection
        Path mockRoot = Files.createTempDirectory("dt-upgrade-mock");
        try {
            Files.createDirectories(mockRoot.resolve("bin"));
            Files.createDirectories(mockRoot.resolve("etc/apt/sources.list.d"));
            Files.write(mockRoot.resolve("bin/bash"), "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
            Files.write(mockRoot.resolve("etc/os-release"),
                "PRETTY_NAME=\"Debian GNU/Linux 12 (bookworm)\"\nVERSION_CODENAME=bookworm\n".getBytes(StandardCharsets.UTF_8));
            Files.write(mockRoot.resolve("etc/apt/sources.list.d/tailscale.list"),
                "deb https://pkgs.tailscale.com/stable/debian bookworm main\n".getBytes(StandardCharsets.UTF_8));
            Files.write(mockRoot.resolve("etc/apt/sources.list.d/debian.sources"),
                "Suites: bookworm\n".getBytes(StandardCharsets.UTF_8));

            DebianUpgradeManager.UpgradeState st = DebianUpgradeManager.inspectProotState(
                mockRoot.toFile(), 3L * 1024L * 1024L * 1024L);
            check(st.rootfsExists, "Mock PRoot rootfs should be detected");
            check("bookworm".equals(st.currentCodename), "Mock codename must be bookworm");
            check("trixie".equals(st.targetCodename), "Mock target codename must be trixie");
            check(st.canUpgradeRelease(), "bookworm mock should allow release upgrade");
            check(!st.hasPolicyRcD, "Mock should report missing policy-rc.d");
            check(st.hasEnoughSpaceForRelease(), "3 GB free should satisfy release space check");
            check(!st.isRootHomeLarge(), "Default rootHomeBytes=-1 must not be treated as large");
            st.rootHomeBytes = 500L * 1024L * 1024L;
            check(!st.isRootHomeLarge(), "500 MB /root must not be treated as large");
            st.rootHomeBytes = DebianUpgradeManager.LARGE_ROOT_HOME_BYTES;
            check(st.isRootHomeLarge(), "2 GB /root must be treated as large");
            st.rootHomeBytes = -1L;
            st.rootHomeTooLarge = true;
            check(st.isRootHomeLarge(), "rootHomeTooLarge flag must report large /root");
            check(st.thirdPartyRepoFiles.size() == 1 && "tailscale.list".equals(st.thirdPartyRepoFiles.get(0)),
                "Mock must detect only tailscale.list, got " + st.thirdPartyRepoFiles);
        } finally {
            Files.deleteIfExists(mockRoot.resolve("etc/apt/sources.list.d/tailscale.list"));
            Files.deleteIfExists(mockRoot.resolve("etc/apt/sources.list.d/debian.sources"));
            Files.deleteIfExists(mockRoot.resolve("etc/apt/sources.list.d"));
            Files.deleteIfExists(mockRoot.resolve("etc/apt"));
            Files.deleteIfExists(mockRoot.resolve("etc/os-release"));
            Files.deleteIfExists(mockRoot.resolve("etc"));
            Files.deleteIfExists(mockRoot.resolve("bin/bash"));
            Files.deleteIfExists(mockRoot.resolve("bin"));
            Files.deleteIfExists(mockRoot);
        }

        // Validate generated POSIX sh upgrade scripts with sh -n
        String pkgScript = DebianUpgradeManager.generatePackageUpgradeCommand();
        check(pkgScript.contains("/usr/sbin/policy-rc.d")
            && pkgScript.contains("DEBIAN_FRONTEND=noninteractive")
            && pkgScript.contains("--force-confold")
            && pkgScript.contains("run_apt_safe")
            && pkgScript.contains("autoremove --purge")
            && pkgScript.contains("deinstall ok config-files")
            && pkgScript.contains("dpkg --purge")
            && pkgScript.contains("dpkg --audit")
            && pkgScript.contains("trap cleanup EXIT INT TERM"),
            "Package upgrade script missing required safety, rc-cleanup, or audit guards");

        String relScript = DebianUpgradeManager.generateReleaseUpgradeCommand("bookworm", "trixie", true);
        check(relScript.contains("usrmerge")
            && relScript.contains(DebianUpgradeManager.DISABLED_REPOS_SUBDIR)
            && relScript.contains("run_apt_safe")
            && relScript.contains("--without-new-pkgs")
            && relScript.contains("full-upgrade")
            && relScript.contains("autoremove --purge")
            && relScript.contains("deinstall ok config-files")
            && relScript.contains("dpkg --purge")
            && relScript.contains("moved-repos.txt")
            && relScript.contains("Dir::Etc::sourceparts=")
            && relScript.contains("REENABLED_REPOS")
            && relScript.contains("STILL_PAUSED_REPOS")
            && relScript.contains("RUNNING_DAEMONS")
            && relScript.contains("POST_AUDIT")
            && relScript.contains("ROLLBACK_DIR"),
            "Release upgrade script missing required 2-phase, retry, rc-purge, repo-reenable, or rollback guards");

        String hostWrap = DebianUpgradeManager.buildHostUpgradeWrapperCommand(
            "/bin/true", "/bin/sh", "/tmp/test-pre-upgrade.tar.gz", false, null);
        check(hostWrap.contains("UPG_RC=$?")
            && hostWrap.contains("if [ \"$UPG_RC\" -eq 0 ]; then")
            && hostWrap.contains("rm -f '/tmp/test-pre-upgrade.tar.gz'")
            && hostWrap.contains("exec /bin/sh"),
            "Host upgrade wrapper must auto-clean backup only on exit code 0");

        String[] scripts = { pkgScript, relScript, hostWrap };
        for (int i = 0; i < scripts.length; i++) {
            Path tmp = Paths.get("/tmp/test-debian-upgrade-" + i + ".sh");
            Files.write(tmp, scripts[i].getBytes(StandardCharsets.UTF_8));
            try {
                Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
                int rc = p.waitFor();
                check(rc == 0, "Debian upgrade script #" + i + " failed sh -n with rc=" + rc);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }

        // Functional shell test: auto-clean deletes temp backup on rc=0 and keeps it on rc!=0
        Path fakeBakOk = Files.createTempFile("dt-upg-ok-", ".tar.gz");
        Path fakeBakFail = Files.createTempFile("dt-upg-fail-", ".tar.gz");
        try {
            String okCmd = DebianUpgradeManager.buildHostUpgradeWrapperCommand(
                "true", "true", fakeBakOk.toString(), false, null);
            int rcOk = new ProcessBuilder("sh", "-c", okCmd).start().waitFor();
            check(rcOk == 0 && !Files.exists(fakeBakOk),
                "Auto-clean wrapper must delete temporary backup when upgrade exits 0");

            String failCmd = DebianUpgradeManager.buildHostUpgradeWrapperCommand(
                "false", "true", fakeBakFail.toString(), false, null);
            int rcFail = new ProcessBuilder("sh", "-c", failCmd).start().waitFor();
            check(rcFail == 0 && Files.exists(fakeBakFail),
                "Auto-clean wrapper must preserve backup when upgrade exits non-zero");
        } finally {
            Files.deleteIfExists(fakeBakOk);
            Files.deleteIfExists(fakeBakFail);
        }

        // Functional shell test: rc-diffing preserves pre-existing rc pkgs and selects only newly created ones
        Path preRcFile = Files.createTempFile("dt-pre-rc-", ".txt");
        try {
            Files.write(preRcFile, "old-kept-pkg\n".getBytes(StandardCharsets.UTF_8));
            String rcDiffCmd =
                "PRE_RC_FILE='" + preRcFile.toString() + "'; " +
                "NEW_RC_PKGS=\"$(printf 'install ok installed|bash\\n" +
                "deinstall ok config-files|old-kept-pkg\\n" +
                "deinstall ok config-files|python3.11-minimal\\n" +
                "deinstall ok config-files|libglib2.0-0:arm64\\n' | while IFS='|' read -r st pkg; do " +
                "  if [ \"$st\" = \"deinstall ok config-files\" ] && [ -n \"$pkg\" ]; then " +
                "    if ! grep -Fxq \"$pkg\" \"$PRE_RC_FILE\" 2>/dev/null; then " +
                "      printf '%s ' \"$pkg\"; " +
                "    fi; " +
                "  fi; " +
                "done || true)\"; " +
                "printf '%s' \"$NEW_RC_PKGS\"";
            Process pRc = new ProcessBuilder("sh", "-c", rcDiffCmd).start();
            String rcOut = new String(pRc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            check(pRc.waitFor() == 0, "rc-diffing shell command must exit 0");
            check("python3.11-minimal libglib2.0-0:arm64".equals(rcOut),
                "rc-diffing must exclude pre-existing rc pkg and include only new rc pkgs, got: '" + rcOut + "'");
        } finally {
            Files.deleteIfExists(preRcFile);
        }

        boolean rejected = false;
        try {
            DebianUpgradeManager.generateReleaseUpgradeCommand("bookworm;rm -rf /", "trixie", true);
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "generateReleaseUpgradeCommand must reject unsafe codenames");

        Method svcMethod = DebianTermService.class.getMethod("createDebianUpgradeSession",
            boolean.class, String.class, String.class, String.class, String.class, TerminalSessionClient.class);
        check(Modifier.isPublic(svcMethod.getModifiers()),
            "DebianTermService.createDebianUpgradeSession(6) must be public");
        Method svcMethod7 = DebianTermService.class.getMethod("createDebianUpgradeSession",
            boolean.class, String.class, String.class, String.class, String.class, String.class, TerminalSessionClient.class);
        check(Modifier.isPublic(svcMethod7.getModifiers()),
            "DebianTermService.createDebianUpgradeSession(7) must be public");
        check(Modifier.isPublic(ChrootManager.class.getMethod("getCachedDebianPrettyName").getModifiers()),
            "ChrootManager.getCachedDebianPrettyName must be public");

        System.out.println("[PASS] Test 34: In-app DebianUpgradeManager (os-release, 3rd-party repos, sh -n 2-phase, retry & auto-clean backup)");
    }

    private static void testRootContainerManager() throws Exception {
        // 1. ID sanitization, uniqueness, path safety, ext4 label
        check("lab-debian-13".equals(RootContainerManager.sanitizeContainerId("  Lab Debian 13!! ")),
            "sanitizeContainerId must normalize display names to lowercase slug");
        check("debian-box".equals(RootContainerManager.sanitizeContainerId("///...")),
            "sanitizeContainerId must fall back to debian-box on empty/invalid input");
        check(RootContainerManager.isValidContainerId("deb13-lab_1"),
            "Valid container ID should pass");
        check(!RootContainerManager.isValidContainerId("../etc")
            && !RootContainerManager.isValidContainerId("bad;rm")
            && !RootContainerManager.isValidContainerId("-leading"),
            "Invalid container IDs must be rejected");
        check(RootContainerManager.buildExt4Label("very-long-container-name-for-ext4").length() <= 16,
            "ext4 volume label must be at most 16 bytes");

        check(RootContainerManager.isSafeManagedPath("/data/local/debian-containers/lab/rootfs"),
            "Managed container path should be accepted");
        check(RootContainerManager.isSafeManagedPath("/data/local/debian-containers/lab.img"),
            "Managed image path should be accepted");
        check(!RootContainerManager.isSafeManagedPath("/")
            && !RootContainerManager.isSafeManagedPath("/data")
            && !RootContainerManager.isSafeManagedPath("/data/local")
            && !RootContainerManager.isSafeManagedPath("/data/local/debian")
            && !RootContainerManager.isSafeManagedPath("/data/local/debian-containers")
            && !RootContainerManager.isSafeManagedPath("/data/local/debian-containers/../debian")
            && !RootContainerManager.isSafeManagedPath("/sdcard/test.img"),
            "Unsafe / host / legacy / traversal paths must be rejected");

        // 2. Spec creation, unique IDs, legacy merge & serialization round-trip
        RootContainerManager.ContainerSpec legacy = RootContainerManager.ContainerSpec.createDefaultLegacy(
            "/data/local/debian", "/data/local/bin/debian");
        check(legacy.isDefaultLegacy && !legacy.isImageContainer(),
            "Legacy default container must be flagged isDefaultLegacy");

        RootContainerManager.ContainerSpec imgSpec = RootContainerManager.ContainerSpec.createManaged(
            "deb13-img", "Debian 13\tLab", RootContainerManager.TYPE_IMG, "trixie", 8192, true);
        check(imgSpec.isImageContainer()
            && "/data/local/debian-containers/deb13-img.img".equals(imgSpec.imagePath)
            && "/data/local/debian-containers/deb13-img/mnt".equals(imgSpec.rootfsPath)
            && "/data/local/debian-containers/deb13-img/enter.sh".equals(imgSpec.entryScriptPath)
            && imgSpec.useNamespaces,
            "Managed IMG spec paths/flags mismatch");

        RootContainerManager.ContainerSpec dirSpec = RootContainerManager.ContainerSpec.createManaged(
            "deb12-dir", "Debian 12 Dir", RootContainerManager.TYPE_DIR, "bookworm", 0, true);
        check(!dirSpec.isImageContainer()
            && "".equals(dirSpec.imagePath)
            && "/data/local/debian-containers/deb12-dir/rootfs".equals(dirSpec.rootfsPath),
            "Managed DIR spec paths mismatch");

        List<RootContainerManager.ContainerSpec> merged = RootContainerManager.mergeWithDefaultLegacy(
            java.util.Arrays.asList(imgSpec, dirSpec), "/data/local/debian", "/data/local/bin/debian");
        check(merged.size() == 3 && merged.get(0).isDefaultLegacy,
            "mergeWithDefaultLegacy must place default legacy container first");
        check("deb13-img-2".equals(RootContainerManager.ensureUniqueId("deb13-img", merged)),
            "ensureUniqueId must deduplicate colliding IDs");

        String serialized = RootContainerManager.serializeSpecs(merged);
        List<RootContainerManager.ContainerSpec> restored = RootContainerManager.deserializeSpecs(serialized);
        check(restored.size() == 2
            && "deb13-img".equals(restored.get(0).id)
            && "Debian 13\tLab".equals(restored.get(0).name)
            && restored.get(0).isImageContainer()
            && restored.get(0).imageSizeMb == 8192
            && restored.get(0).useNamespaces
            && "deb12-dir".equals(restored.get(1).id)
            && !restored.get(1).isImageContainer(),
            "ContainerSpec serialization round-trip failed");

        // 3. Parse batched inspect output
        String mockInspect =
            "===DT_CNT_BEGIN===default\n" +
            "EXISTS=1\nMOUNTED=1\nSCRIPT=1\nPRETTY=Debian GNU/Linux 12 (bookworm)\nSIZE=1.8G\nMOUNTS=6\nSESSIONS=1\n" +
            "===DT_CNT_END===\n" +
            "===DT_CNT_BEGIN===deb13-img\n" +
            "EXISTS=1\nMOUNTED=0\nSCRIPT=1\nIMG_USED=240M\nIMG_VIRT=8.0G\nMOUNTS=0\nSESSIONS=0\n" +
            "===DT_CNT_END===\n";
        java.util.Map<String, RootContainerManager.ContainerRuntimeStatus> parsed =
            RootContainerManager.parseInspectContainersOutput(mockInspect, merged);
        check(parsed.get("default").exists && parsed.get("default").rootfsMounted
            && parsed.get("default").activeMountsCount == 6 && parsed.get("default").activeSessionsCount == 1,
            "Parsed legacy status mismatch");
        check(parsed.get("deb13-img").exists && !parsed.get("deb13-img").rootfsMounted
            && "240M / 8.0G".equals(parsed.get("deb13-img").sizeSummary),
            "Parsed IMG sparse status mismatch: " + parsed.get("deb13-img").sizeSummary);

        // 4. Validate ALL generated POSIX shell scripts with sh -n
        RootContainerManager.ContainerSpec imgCloneDst = RootContainerManager.ContainerSpec.createManaged(
            "deb13-img-copy", "Copy IMG", RootContainerManager.TYPE_IMG, "trixie", 16384, true);
        RootContainerManager.ContainerSpec dirCloneDst = RootContainerManager.ContainerSpec.createManaged(
            "deb12-dir-copy", "Copy DIR", RootContainerManager.TYPE_DIR, "bookworm", 0, false);

        String[] scripts = {
            RootContainerManager.buildContainerEntryScript(imgSpec),
            RootContainerManager.buildContainerEntryScript(dirSpec),
            RootContainerManager.buildContainerEntryScript(dirCloneDst),
            RootContainerManager.buildCreateExt4ImageCommand(imgSpec),
            RootContainerManager.buildInspectContainersCommand(merged),
            RootContainerManager.buildUnmountContainerCommand(imgSpec),
            RootContainerManager.buildUnmountContainerCommand(dirSpec),
            RootContainerManager.buildCloneContainerCommand(imgSpec, imgCloneDst),
            RootContainerManager.buildCloneContainerCommand(dirSpec, dirCloneDst),
            RootContainerManager.buildCloneContainerCommand(legacy, imgCloneDst),
            RootContainerManager.buildCloneContainerCommand(imgSpec, dirCloneDst),
            RootContainerManager.buildResizeImageCommand(imgSpec, 16384),
            RootContainerManager.buildDeleteContainerCommand(imgSpec),
            RootContainerManager.buildDeleteContainerCommand(dirSpec),
            ChrootManager.buildUnifiedInspectScript("/system/bin/su", imgSpec.rootfsPath, imgSpec.entryScriptPath, imgSpec.imagePath, true)
        };
        check(scripts[0].contains("unshare -m -u -i -p -f")
            && scripts[0].contains("mount -o rprivate none /")
            && scripts[0].contains("media_rw_data_file")
            && scripts[0].contains("losetup -d")
            && scripts[0].contains("mount)"),
            "IMG entry script missing namespaces, rprivate, SELinux label, mount, or losetup cleanup");
        check(scripts[0].contains("cleanup_orphans") && scripts[0].contains("/comm")
            && scripts[0].contains("opencode-pty"),
            "Container entry script must match the opencode-pty executable via /proc/PID/comm");
        check(scripts[12].contains("grep -Fq \"$CH/\" /proc/mounts")
            && scripts[12].contains("rm -rf \"$BASE\""),
            "Delete command must guard against active mounts before rm -rf");

        for (int i = 0; i < scripts.length; i++) {
            Path tmp = Paths.get("/tmp/test-root-container-" + i + ".sh");
            Files.write(tmp, scripts[i].getBytes(StandardCharsets.UTF_8));
            try {
                Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
                int rc = p.waitFor();
                check(rc == 0, "Root container script #" + i + " failed sh -n with rc=" + rc);
            } finally {
                Files.deleteIfExists(tmp);
            }
        }

        // 5. Safety guards must throw on legacy delete or invalid resize
        boolean legacyDeleteRejected = false;
        try {
            RootContainerManager.buildDeleteContainerCommand(legacy);
        } catch (IllegalArgumentException expected) {
            legacyDeleteRejected = true;
        }
        check(legacyDeleteRejected, "buildDeleteContainerCommand must refuse deleting legacy default container");

        boolean shrinkRejected = false;
        try {
            RootContainerManager.buildResizeImageCommand(imgSpec, 4096);
        } catch (IllegalArgumentException expected) {
            shrinkRejected = true;
        }
        check(shrinkRejected, "buildResizeImageCommand must reject shrinking or equal size");

        // 6. Reflection API contracts
        Method instMethod = ChrootInstaller.class.getMethod("installRootContainer",
            android.content.Context.class, RootContainerManager.ContainerSpec.class,
            java.util.concurrent.atomic.AtomicBoolean.class, ChrootInstaller.ProgressListener.class);
        check(Modifier.isPublic(instMethod.getModifiers()),
            "ChrootInstaller.installRootContainer must be public");
        Method svcCntMethod = DebianTermService.class.getMethod("createRootContainerSession",
            RootContainerManager.ContainerSpec.class, TerminalSessionClient.class);
        check(Modifier.isPublic(svcCntMethod.getModifiers()),
            "DebianTermService.createRootContainerSession must be public");

        System.out.println("[PASS] Test 35: RootContainerManager (DIR+NS & sparse .img ext4, persistence, 15 sh -n scripts, safety guards)");
    }

    private static void testCleanMultiLineSelectionCopy() {
        // 1. Stale mLineWrap bug after CSI 2 J / CSI K / explicit LF
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 20, 6, 10, 20, 100, new StubSessionClient());
        // Wrap row 0 onto row 1 (sets mLineWrap=true on row 0)
        feed(em, "12345678901234567890EXTRA");
        check(em.getScreen().getLineWrap(0), "Row 0 should wrap after 25 chars on 20-col screen");

        // TUI full screen clear + redraw shorter lines on rows 0..1
        feed(em, "\033[2J\033[H" + "Hola\r\nMundo");
        check(!em.getScreen().getLineWrap(0), "CSI 2 J must clear stale mLineWrap on row 0");
        String afterClear = em.getSelectedText(0, 0, 19, 1);
        check("Hola\nMundo".equals(afterClear),
            "Copy after CSI 2 J must not leak trailing spaces or drop newline, got: '" + afterClear.replace("\n", "\\n") + "'");

        // Wrap row 2, then erase line (CSI 2 K) and write short line
        feed(em, "\033[3;1H" + "ABCDEFGHIJKLMNOPQRSTUVWX");
        check(em.getScreen().getLineWrap(2), "Row 2 should wrap");
        feed(em, "\033[3;1H\033[2K" + "LineaA\r\nLineaB");
        check(!em.getScreen().getLineWrap(2), "CSI 2 K must clear stale mLineWrap");
        String afterEol = em.getSelectedText(0, 2, 19, 3);
        check("LineaA\nLineaB".equals(afterEol),
            "Copy after CSI 2 K must be clean, got: '" + afterEol.replace("\n", "\\n") + "'");

        // Wrap row 0 again, then move with CUP and emit explicit LF without clearing
        feed(em, "\033[1;1H" + "12345678901234567890ZZ");
        check(em.getScreen().getLineWrap(0), "Row 0 should wrap again");
        feed(em, "\033[1;1H" + "Short\033[K\r\nNext\033[K");
        check(!em.getScreen().getLineWrap(0), "CSI K + explicit LF must clear stale mLineWrap");
        String afterLf = em.getSelectedText(0, 0, 19, 1);
        check("Short\nNext".equals(afterLf),
            "Copy after explicit LF must not leak spaces, got: '" + afterLf.replace("\n", "\\n") + "'");

        // 2. Genuine wraps vs TUI-padded wrapped rows & NBSP trimming
        TerminalEmulator em2 = new TerminalEmulator(new RecordingOutput(), 20, 6, 10, 20, 100, new StubSessionClient());
        // Mid-word URL wrap (0 trailing spaces)
        feed(em2, "https://example.com/path\r\n");
        String url = em2.getSelectedText(0, 0, 19, 1);
        check("https://example.com/path".equals(url),
            "Mid-word wrapped URL must join cleanly, got: '" + url + "'");

        // Word-boundary wrap (exactly 1 trailing space at col 19)
        feed(em2, "\033[2J\033[H" + "hello world this is fine\r\n");
        String prose = em2.getSelectedText(0, 0, 19, 1);
        check("hello world this is fine".equals(prose),
            "Single word-space wrap must keep exactly 1 space, got: '" + prose + "'");

        // TUI-padded wrapped row (2+ trailing spaces filling width before wrapping to next row)
        feed(em2, "\033[2J\033[H" + "Texto          " + "     Siguiente");
        String padded = em2.getSelectedText(0, 0, 19, 1);
        check("Texto\nSiguiente".equals(padded),
            "TUI-padded wrapped row must strip padding spaces and break line, got: '" + padded.replace("\n", "\\n") + "'");

        // Trailing NBSP (\u00A0) on non-wrapped line must be trimmed
        feed(em2, "\033[2J\033[H" + "cmd   \u00A0\r\nnext");
        String nbsp = em2.getSelectedText(0, 0, 19, 1);
        check("cmd\nnext".equals(nbsp),
            "Trailing NBSP + spaces must be trimmed, got: '" + nbsp.replace("\n", "\\n") + "'");

        // 3. TextSelectionCursorController.cleanSelectedText multi-line dedent & cleanup
        String tuiMargin = com.termux.view.textselection.TextSelectionCursorController.cleanSelectedText(
            "Linea 1   \n  Linea 2   \n  Linea 3  ", "  Linea 1", 2, 0, 2);
        check("Linea 1\nLinea 2\nLinea 3".equals(tuiMargin),
            "Common 2-space TUI margin must be stripped from lines 2..N, got: '" + tuiMargin.replace("\n", "\\n") + "'");

        String tuiMarginCol0 = com.termux.view.textselection.TextSelectionCursorController.cleanSelectedText(
            "  Linea 1\n  Linea 2\n", "  Linea 1", 0, 0, 2);
        check("Linea 1\nLinea 2".equals(tuiMarginCol0),
            "Common margin from col 0 + trailing blank line must be cleaned, got: '" + tuiMarginCol0.replace("\n", "\\n") + "'");

        String pyCode = com.termux.view.textselection.TextSelectionCursorController.cleanSelectedText(
            "def f():\n        if True:\n            return 1", "    def f():", 4, 0, 2);
        check("def f():\n    if True:\n        return 1".equals(pyCode),
            "Relative Python indentation must be preserved while stripping 4-space TUI margin, got: '" + pyCode.replace("\n", "\\n") + "'");

        String midStart = com.termux.view.textselection.TextSelectionCursorController.cleanSelectedText(
            "parte final\n  segunda linea", "  primera parte final", 10, 0, 1);
        check("parte final\nsegunda linea".equals(midStart),
            "Mid-line start on 2-space TUI must still strip 2-space margin from row 2, got: '" + midStart.replace("\n", "\\n") + "'");

        String singleTrim = com.termux.view.textselection.TextSelectionCursorController.cleanSelectedText(
            "  echo\u00A0hola   ", "  echo\u00A0hola   ", 0, 0, 0);
        check("echo hola".equals(singleTrim),
            "Single-line clean copy must normalize NBSP and trim outer spaces, got: '" + singleTrim + "'");

        String keepInnerBlank = com.termux.view.textselection.TextSelectionCursorController.cleanSelectedText(
            "\n  Parrafo 1\n   \n  Parrafo 2\n  ", "", 0, 0, 4);
        check("Parrafo 1\n\nParrafo 2".equals(keepInnerBlank),
            "Must strip outer empty lines while preserving inner blank line, got: '" + keepInnerBlank.replace("\n", "\\n") + "'");

        System.out.println("[PASS] Test 36: Clean multi-line text selection copy (stale mLineWrap fix, padded-wrap/NBSP trim & smart dedent)");
    }

    private static void testRustHybridNativeCoreContract() throws Exception {
        Path so64 = Paths.get("jniLibs/arm64-v8a/libdebianterm_core.so");
        check(Files.isRegularFile(so64), "Missing Android arm64-v8a libdebianterm_core.so at " + so64);
        byte[] elf64 = Files.readAllBytes(so64);
        check(elf64.length > 100_000, "arm64-v8a libdebianterm_core.so unexpectedly small: " + elf64.length);
        check(elf64[0] == 0x7f && elf64[1] == 'E' && elf64[2] == 'L' && elf64[3] == 'F'
            && elf64[4] == 2 && (elf64[18] & 0xff) == 0xb7 && elf64[19] == 0,
            "arm64-v8a libdebianterm_core.so must be valid ELF64 AArch64 shared library");

        Path so32 = Paths.get("jniLibs/armeabi-v7a/libdebianterm_core.so");
        check(Files.isRegularFile(so32), "Missing Android armeabi-v7a libdebianterm_core.so at " + so32);
        byte[] elf32 = Files.readAllBytes(so32);
        check(elf32.length > 100_000, "armeabi-v7a libdebianterm_core.so unexpectedly small: " + elf32.length);
        check(elf32[0] == 0x7f && elf32[1] == 'E' && elf32[2] == 'L' && elf32[3] == 'F'
            && elf32[4] == 1 && (elf32[18] & 0xff) == 0x28 && elf32[19] == 0,
            "armeabi-v7a libdebianterm_core.so must be valid ELF32 ARM shared library");

        Class<?> bridgeCls = Class.forName("com.debianchroot.term.RustBridge");
        check(Modifier.isPublic(bridgeCls.getMethod("ensureLoaded").getModifiers()),
            "RustBridge.ensureLoaded must be public");
        check(Modifier.isPublic(bridgeCls.getMethod("nativeTermGetSelectedText",
            long.class, int.class, int.class, int.class, int.class, boolean.class, boolean.class).getModifiers()),
            "RustBridge.nativeTermGetSelectedText must be public");
        Class<?> rustEmuCls = Class.forName("com.debianchroot.term.RustTerminalEmulator");
        check(Modifier.isPublic(rustEmuCls.getMethod("getSelectedText",
            int.class, int.class, int.class, int.class, boolean.class, boolean.class).getModifiers()),
            "RustTerminalEmulator.getSelectedText must be public");

        System.out.println("[PASS] Test 37: Rust Hybrid multi-ABI native core (arm64-v8a="
            + (elf64.length / 1024) + "KB ELF64, armeabi-v7a=" + (elf32.length / 1024)
            + "KB ELF32, RustBridge & RustTerminalEmulator JNI API)");
    }

    private static void testProotSpaceManagerAndUnifiedSpacesContract() throws Exception {
        // 1. ID sanitization and uniqueness
        check("debian-13-lab".equals(ProotSpaceManager.sanitizeSpaceId("  Debian 13 Lab!! ")),
            "sanitizeSpaceId failed");
        check("proot-space".equals(ProotSpaceManager.sanitizeSpaceId("default")),
            "Reserved 'default' ID must be remapped");
        check("proot-space".equals(ProotSpaceManager.sanitizeSpaceId("   ")),
            "Blank ID must fallback to proot-space");

        ProotSpaceManager.ProotSpaceSpec def = ProotSpaceManager.ProotSpaceSpec.createDefaultLegacy();
        ProotSpaceManager.ProotSpaceSpec s1 = ProotSpaceManager.ProotSpaceSpec.createManaged("Lab Python", "Lab | Python", "trixie");
        ProotSpaceManager.ProotSpaceSpec s2 = ProotSpaceManager.ProotSpaceSpec.createManaged("Work", "Debian 12 Work", "bookworm");
        check("Debian 13".equals(s1.getReleaseDisplay()) && "Debian 12".equals(s2.getReleaseDisplay()),
            "getReleaseDisplay mismatch");

        String dupId = ProotSpaceManager.ensureUniqueSpaceId("Lab Python", Arrays.asList(def, s1, s2));
        check("lab-python-2".equals(dupId), "ensureUniqueSpaceId expected lab-python-2, got " + dupId);

        // 2. Serialization round-trip (pipe escaping, skipping default legacy)
        String serialized = ProotSpaceManager.serializeList(Arrays.asList(def, s1, s2));
        check(!serialized.contains("default|"), "Default legacy must not be serialized as custom");
        List<ProotSpaceManager.ProotSpaceSpec> parsed = ProotSpaceManager.parseList(serialized);
        check(parsed.size() == 2, "Expected 2 parsed PRoot spaces, got " + parsed.size());
        check(parsed.get(0).id.equals("lab-python") && "Lab | Python".equals(parsed.get(0).name)
            && "trixie".equals(parsed.get(0).release), "First parsed PRoot space mismatch");
        check(parsed.get(1).id.equals("work") && "Debian 12 Work".equals(parsed.get(1).name)
            && "bookworm".equals(parsed.get(1).release), "Second parsed PRoot space mismatch");

        // 3. Path resolution and delete safety guards
        File fakeFilesDir = Files.createTempDirectory("debianterm-proot-spaces-test").toFile();
        try {
            File defRootfs = def.resolveRootfsDir(fakeFilesDir);
            File defScript = def.resolveLauncherScript(fakeFilesDir);
            check(defRootfs.getPath().endsWith("/debian12-proot"), "Legacy rootfs path mismatch: " + defRootfs);
            check(defScript.getPath().endsWith("/bin/start-debian12-proot.sh"), "Legacy launcher mismatch: " + defScript);

            File customRootfs = s1.resolveRootfsDir(fakeFilesDir);
            File customBase = s1.resolveBaseDir(fakeFilesDir);
            File customScript = s1.resolveLauncherScript(fakeFilesDir);
            check(customRootfs.getPath().endsWith("/proot-spaces/lab-python/rootfs"), "Managed rootfs mismatch: " + customRootfs);
            check(customScript.getPath().endsWith("/bin/start-proot-lab-python.sh"), "Managed launcher mismatch: " + customScript);

            check(ProotSpaceManager.isSafeProotSpaceDeletePath(fakeFilesDir, defRootfs),
                "Legacy rootfs must be allowed for PRoot uninstall");
            check(ProotSpaceManager.isSafeProotSpaceDeletePath(fakeFilesDir, customBase),
                "Managed PRoot space dir must be allowed");
            check(ProotSpaceManager.isSafeProotSpaceDeletePath(fakeFilesDir, customRootfs),
                "Managed PRoot rootfs dir must be allowed");
            check(!ProotSpaceManager.isSafeProotSpaceDeletePath(fakeFilesDir, fakeFilesDir),
                "filesDir itself must NEVER be deletable");
            check(!ProotSpaceManager.isSafeProotSpaceDeletePath(fakeFilesDir, new File(fakeFilesDir, "proot-spaces")),
                "proot-spaces root container must NEVER be deletable");
            check(!ProotSpaceManager.isSafeProotSpaceDeletePath(fakeFilesDir, new File("/data/local/debian")),
                "Root chroot path must NEVER be deletable by PRoot space guard");
            check(!ProotSpaceManager.isSafeProotSpaceDeletePath(fakeFilesDir, new File(fakeFilesDir, "proot-spaces/../bin")),
                "Traversal path must NEVER be deletable");

            // 4. POSIX sh -n syntax check on generated launcher for custom PRoot space
            String launcher = ProotManager.generateProotLauncherScript(
                "/data/app/lib/arm64",
                fakeFilesDir.getAbsolutePath(),
                customRootfs.getAbsolutePath(),
                false
            );
            Path tmpScript = Files.createTempFile("proot-space-launcher", ".sh");
            try {
                Files.write(tmpScript, launcher.getBytes(StandardCharsets.UTF_8));
                Process p = new ProcessBuilder("sh", "-n", tmpScript.toString()).start();
                int code = p.waitFor();
                check(code == 0, "Custom PRoot space launcher failed sh -n with code " + code);
            } finally {
                Files.deleteIfExists(tmpScript);
            }
        } finally {
            TarExtractor.deleteRecursivelyNoFollow(fakeFilesDir);
        }

        // 5. Reflection contracts for multi-space PRoot install & session APIs
        Method installMethod = ChrootInstaller.class.getMethod("installProotSpace",
            android.content.Context.class,
            ProotSpaceManager.ProotSpaceSpec.class,
            AtomicBoolean.class,
            ChrootInstaller.ProgressListener.class);
        check(Modifier.isPublic(installMethod.getModifiers()) && Modifier.isStatic(installMethod.getModifiers()),
            "ChrootInstaller.installProotSpace must be public static");

        Method sessionMethod = DebianTermService.class.getMethod("createProotSpaceSession",
            ProotSpaceManager.ProotSpaceSpec.class,
            TerminalSessionClient.class);
        check(Modifier.isPublic(sessionMethod.getModifiers()),
            "DebianTermService.createProotSpaceSession must be public");

        System.out.println("[PASS] Test 38: ProotSpaceManager multi-space serialization, delete guards, sh -n launcher & service contracts");
    }

    private static void testBilingualLocalizationContract() throws Exception {
        String prevLang = AppI18n.getConfiguredLanguage();
        try {
            // 1. Normalization
            check(AppI18n.LANG_SYSTEM.equals(AppI18n.normalizeLanguage(null)), "null should normalize to system");
            check(AppI18n.LANG_SYSTEM.equals(AppI18n.normalizeLanguage("fr")), "unknown should normalize to system");
            check(AppI18n.LANG_ES.equals(AppI18n.normalizeLanguage("es-CL")), "es-CL should normalize to es");
            check(AppI18n.LANG_EN.equals(AppI18n.normalizeLanguage("EN_US")), "EN_US should normalize to en");

            // 2. Spanish mode
            AppI18n.setLanguage(AppI18n.LANG_ES);
            check(AppI18n.isSpanish(), "LANG_ES must report isSpanish=true");
            check("Abrir".equals(AppI18n.tr("Abrir", "Open")), "tr() should return Spanish in es mode");
            check("Activar Wake".equals(DebianTermService.formatWakeActionLabel(false)), "Wake action label ES mismatch");
            check(TerminalSettings.getGuiResolutionDisplayLabel("fit").contains("Ajustar"), "GUI fit label ES mismatch");
            check("Sistema principal".equals(RootContainerManager.ContainerSpec.createDefaultLegacy("/data/local/debian", "/data/local/bin/debian").name), "Legacy container name ES mismatch");
            check(SnippetManager.getDefaultSnippets().get(0).title.contains("Actualizar"), "Default snippet ES mismatch");

            // 3. English mode
            AppI18n.setLanguage(AppI18n.LANG_EN);
            check(!AppI18n.isSpanish(), "LANG_EN must report isSpanish=false");
            check("Open".equals(AppI18n.tr("Abrir", "Open")), "tr() should return English in en mode");
            check("5 free".equals(AppI18n.trf("%d libres", "%d free", 5)), "trf() should format English in en mode");
            check("Enable Wake".equals(DebianTermService.formatWakeActionLabel(false)), "Wake action label EN mismatch");
            check(TerminalSettings.getGuiResolutionDisplayLabel("fit").contains("Fit"), "GUI fit label EN mismatch");
            check("Main system".equals(RootContainerManager.ContainerSpec.createDefaultLegacy("/data/local/debian", "/data/local/bin/debian").name), "Legacy container name EN mismatch");
            check(SnippetManager.getDefaultSnippets().get(0).title.contains("Update"), "Default snippet EN mismatch");

            // 4. Generated shell scripts remain valid POSIX sh -n under English locale too
            String upgScript = DebianUpgradeManager.generateReleaseUpgradeCommand("bookworm", "trixie", true);
            String bootScript = BootReceiver.buildBootCommand("echo hi", false);
            String setupScript = ProotManager.generateSetupStorageScript();
            String[] scripts = { upgScript, bootScript, setupScript };
            for (int i = 0; i < scripts.length; i++) {
                Path tmp = Files.createTempFile("i18n-en-sh-" + i, ".sh");
                try {
                    Files.write(tmp, scripts[i].getBytes(StandardCharsets.UTF_8));
                    Process p = new ProcessBuilder("sh", "-n", tmp.toString()).start();
                    int code = p.waitFor();
                    check(code == 0, "English localized shell script #" + i + " failed sh -n with code " + code);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            }

            // 5. Android res/values/strings.xml (EN) & res/values-es/strings.xml (ES) parity
            File enXml = new File("res/values/strings.xml");
            File esXml = new File("res/values-es/strings.xml");
            check(enXml.isFile() && esXml.isFile(), "Both res/values/strings.xml and res/values-es/strings.xml must exist");
            String enText = new String(Files.readAllBytes(enXml.toPath()), StandardCharsets.UTF_8);
            String esText = new String(Files.readAllBytes(esXml.toPath()), StandardCharsets.UTF_8);
            String[] requiredKeys = {
                "app_name", "copy_text", "paste_text", "text_selection_more",
                "notification_channel_name", "notification_title", "action_exit", "action_wake_lock"
            };
            for (String key : requiredKeys) {
                check(enText.contains("name=\"" + key + "\""), "Missing key in res/values/strings.xml: " + key);
                check(esText.contains("name=\"" + key + "\""), "Missing key in res/values-es/strings.xml: " + key);
            }
            check(enText.contains(">Copy<") && esText.contains(">Copiar<"), "copy_text EN/ES values mismatch");
            check(enText.contains(">Exit<") && esText.contains(">Salir<"), "action_exit EN/ES values mismatch");

            // 6. Reflection contract for runtime locale refresh on DebianTermService & MainActivity
            Method refreshNotif = DebianTermService.class.getMethod("refreshNotificationLocale");
            check(Modifier.isPublic(refreshNotif.getModifiers()), "DebianTermService.refreshNotificationLocale must be public");
        } finally {
            AppI18n.setLanguage(prevLang);
        }

        System.out.println("[PASS] Test 39: Bilingual Spanish/English i18n engine, Android XML resources parity & EN POSIX scripts");
    }

    private static long getProcessPidCompat(Process p) throws Exception {
        try {
            Method pidMethod = Process.class.getMethod("pid");
            return ((Number) pidMethod.invoke(p)).longValue();
        } catch (NoSuchMethodException ignored) {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            return ((Number) f.get(p)).longValue();
        }
    }

    private static void testChrootLifecycleHardeningAndOrphanReaping() throws Exception {
        // 1. Mount-master su command builder & API contracts
        check("exec '/system/bin/su' -mm -c 'id'".equals(
            ChrootManager.buildSuShellCommand("/system/bin/su", true, "id", true)),
            "buildSuShellCommand with -mm and exec failed");
        check("'/system/bin/su' -c 'id'".equals(
            ChrootManager.buildSuShellCommand("/system/bin/su", false, "id", false)),
            "buildSuShellCommand without -mm/exec failed");
        check("exec '/system/bin/su' -mm".equals(
            ChrootManager.buildSuShellCommand("/system/bin/su", true, null, true)),
            "buildSuShellCommand interactive root shell failed");

        Method permDenied = TerminalSession.class.getMethod("wasSignalPermissionDenied");
        check(Modifier.isPublic(permDenied.getModifiers()) && permDenied.getReturnType() == boolean.class,
            "TerminalSession.wasSignalPermissionDenied must be public boolean");

        // 2. ChrootStatus parsing of PROCS / ORPHANS / MNT_NS and parseReapedCount
        ChrootManager.ChrootStatus parsed = new ChrootManager.ChrootStatus();
        String mockInspectOut =
            "__DT_ROOT_OK__\nSU_VER=3.4.2:KSU\nROOTFS=1\nPRETTY=Debian 13\nSCRIPT=1\n" +
            "MOUNT=/data/local/debian/proc\nPROCS=7\nORPHANS=3\nMNT_NS=2\n";
        check(ChrootManager.parseUnifiedInspectOutput(mockInspectOut, "/system/bin/su", parsed),
            "parseUnifiedInspectOutput must succeed on extended status output");
        check(parsed.activeProcessCount == 7 && parsed.orphanProcessCount == 3 && parsed.mountNamespaceCount == 2,
            "Parsed process/orphan/namespace metrics mismatch: "
                + parsed.activeProcessCount + "/" + parsed.orphanProcessCount + "/" + parsed.mountNamespaceCount);
        ChrootManager.ChrootStatus copied = parsed.copy();
        check(copied.activeProcessCount == 7 && copied.orphanProcessCount == 3 && copied.mountNamespaceCount == 2,
            "ChrootStatus.copy() must preserve process/orphan/namespace counts");
        check(ChrootManager.parseReapedCount("foo\nREAPED=4\nbar\n") == 4, "parseReapedCount mismatch");
        check(ChrootManager.parseReapedCount("") == 0, "parseReapedCount empty mismatch");

        // 3. Hardened script structure & sh -n validation
        String entry = ChrootManager.generateEntryScript("/data/local/debian");
        check(!entry.contains("/proc/1/mountinfo"),
            "Entry script is_mounted() must check current namespace /proc/mounts only, never /proc/1/mountinfo");
        check(!entry.contains("rm -rf \"$SESSION_DIR\""),
            "Entry script stop|umount must use clear_session_files, never rm -rf $SESSION_DIR");
        check(entry.contains("clear_session_files") && entry.contains("cleanup_session_procs")
            && entry.contains("stop_all_chroot_procs") && entry.contains("DEBIANTERM_SESSION_ID")
            && entry.contains("DEBIANTERM_KEEP_ALIVE") && entry.contains("trap '' HUP INT TERM")
            && entry.contains("_dt_has_oc_client") && entry.contains("_dt_check_stale_ns")
            && entry.contains("cleanup)") && entry.contains("procs)"),
            "Entry script missing hardened lifecycle helpers or subcommands");
        String cleanupCmd = ChrootManager.buildCleanupOrphansCommand("/data/local/debian", "/data/local/bin/debian");
        shSyntaxCheck("cleanup-orphans-cmd", cleanupCmd);
        String termCmd = ChrootManager.buildTerminateRootPidsCommand(Arrays.asList(999991, 999992), 1200L);
        shSyntaxCheck("terminate-root-pids-cmd", termCmd);

        // 4. Real subprocess test for buildTerminateRootPidsCommand (parent trap + descendant tree)
        Path sandbox = Files.createTempDirectory("dt-lifecycle-test");
        try {
            Path trapMarker = sandbox.resolve("trap-ran");
            Path childPidFile = sandbox.resolve("child.pid");
            Process parentProc = new ProcessBuilder(
                "sh", "-c",
                "trap 'echo TRAPPED > " + ChrootManager.shellQuote(trapMarker.toString()) + "; exit 0' HUP TERM; " +
                "sleep 120 & echo $! > " + ChrootManager.shellQuote(childPidFile.toString()) + "; wait $!"
            ).start();
            long parentPid = getProcessPidCompat(parentProc);
            long deadline = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < deadline && !Files.exists(childPidFile)) {
                Thread.sleep(25L);
            }
            check(Files.exists(childPidFile), "Child PID file was not written");
            int childPid = Integer.parseInt(new String(Files.readAllBytes(childPidFile), StandardCharsets.UTF_8).trim());
            try {
                runSnippet(ChrootManager.buildTerminateRootPidsCommand(
                    Collections.singletonList((int) parentPid), 1500L));
                check(waitDead(parentProc, 2500L), "Terminate command must stop parent process");
                Process checkChild = new ProcessBuilder("sh", "-c", "kill -0 " + childPid + " 2>/dev/null").start();
                check(checkChild.waitFor() != 0, "Terminate command must also stop descendant child process");
                check(Files.exists(trapMarker), "Parent trap must execute cleanly before exit");
            } finally {
                parentProc.destroyForcibly();
                new ProcessBuilder("sh", "-c", "kill -9 " + childPid + " 2>/dev/null || true").start().waitFor();
            }

            // 5. Real subprocess test for PID-reuse-safe count_live_sessions, clear_session_files,
            //    cleanup_session_procs, cleanup_orphans (with child tree + keepalive preservation)
            Path fakeChroot = Files.createDirectories(sandbox.resolve("fake-chroot"));
            Path sessDir = Files.createDirectories(sandbox.resolve("sessions"));
            Path siblingDir = Files.createDirectories(sessDir.resolve("dt_other_container"));
            Path siblingMarker = siblingDir.resolve("424242");
            Files.write(siblingMarker, "12345\n".getBytes(StandardCharsets.UTF_8));

            ProcessBuilder pbLiveOwner = new ProcessBuilder("sleep", "120");
            Process liveOwner = pbLiveOwner.start();
            long liveOwnerPid = getProcessPidCompat(liveOwner);
            String liveOwnerStat = new String(
                Files.readAllBytes(Paths.get("/proc/" + liveOwnerPid + "/stat")), StandardCharsets.UTF_8);
            String[] liveStatFields = liveOwnerStat.substring(liveOwnerStat.lastIndexOf(')') + 2).trim().split("\\s+");
            String liveOwnerStart = liveStatFields[19];

            ProcessBuilder pbClosing = new ProcessBuilder("sleep", "120");
            pbClosing.environment().put("DEBIANTERM_SESSION_ID", "dt_closing_1");
            Process procClosing = pbClosing.start();
            long closingPid = getProcessPidCompat(procClosing);

            ProcessBuilder pbOtherLive = new ProcessBuilder("sleep", "120");
            pbOtherLive.environment().put("DEBIANTERM_SESSION_ID", "dt_" + liveOwnerPid + "_" + liveOwnerStart);
            Process procOtherLive = pbOtherLive.start();
            long otherLivePid = getProcessPidCompat(procOtherLive);

            ProcessBuilder pbDeadParent = new ProcessBuilder(
                "sh", "-c", "sleep 120 & echo $! > " + ChrootManager.shellQuote(sandbox.resolve("grand.pid").toString()) + "; wait $!"
            );
            pbDeadParent.environment().put("DEBIANTERM_SESSION_ID", "dt_999999_1");
            Process procDeadParent = pbDeadParent.start();
            long deadParentPid = getProcessPidCompat(procDeadParent);

            ProcessBuilder pbKeepAlive = new ProcessBuilder("sleep", "120");
            pbKeepAlive.environment().put("DEBIANTERM_SESSION_ID", "dt_999999_1");
            pbKeepAlive.environment().put("DEBIANTERM_KEEP_ALIVE", "1");
            Process procKeepAlive = pbKeepAlive.start();
            long keepAlivePid = getProcessPidCompat(procKeepAlive);

            long gDeadline = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < gDeadline && !Files.exists(sandbox.resolve("grand.pid"))) {
                Thread.sleep(25L);
            }
            int grandPid = Integer.parseInt(new String(Files.readAllBytes(sandbox.resolve("grand.pid")), StandardCharsets.UTF_8).trim());

            try {
                // Verify start-time extraction & PID-reuse guard, plus session/orphan reapers using real /proc
                String harness =
                    "CHROOT=" + ChrootManager.shellQuote(fakeChroot.toString()) + "\n" +
                    "CHROOT_REAL=\"$CHROOT\"\n" +
                    "SESSION_DIR=" + ChrootManager.shellQuote(sessDir.toString()) + "\n" +
                    "SESSION_ID='dt_closing_1'\n" +
                    "LAST_REAPED_COUNT=0\n" +
                    ChrootManager.buildChrootProcessHelpersSnippet() + "\n" +
                    // Override ONLY _dt_is_chroot_proc & mounts check in sandbox so our 5 test PIDs act as chroot procs
                    "_dt_is_chroot_proc() {\n" +
                    "  _tid=${1#/proc/}\n" +
                    "  case \"$_tid\" in " +
                    closingPid + "|" + otherLivePid + "|" + deadParentPid + "|" + grandPid + "|" + keepAlivePid +
                    ") return 0 ;; esac\n" +
                    "  return 1\n" +
                    "}\n" +
                    // Write one valid live session marker + one PID-reused stale marker (wrong starttime)
                    "_live_st=$(_dt_proc_start " + liveOwnerPid + ")\n" +
                    "printf '%s\\n' \"$_live_st\" > \"$SESSION_DIR/" + liveOwnerPid + "\"\n" +
                    "printf '999999999\\n' > \"$SESSION_DIR/" + keepAlivePid + "\"\n" +
                    // Patch procOtherLive's expected session marker? Actually keepAlivePid marker is stale -> pruned!
                    "echo \"LIVE_SESSIONS=$(count_live_sessions)\"\n" +
                    "cleanup_session_procs\n" +
                    "echo \"AFTER_SESSION_CLOSING=$(kill -0 " + closingPid + " 2>/dev/null && echo ALIVE || echo DEAD)\"\n" +
                    "echo \"AFTER_SESSION_OTHER=$(kill -0 " + otherLivePid + " 2>/dev/null && echo ALIVE || echo DEAD)\"\n" +
                    // Override mounts grep so test PIDs aren't treated as broken host namespaces during orphan tag test
                    "grep() {\n" +
                    "  for _a in \"$@\"; do case \"$_a\" in */mounts) return 0 ;; esac; done\n" +
                    "  command grep \"$@\"\n" +
                    "}\n" +
                    "cleanup_orphans\n" +
                    "echo \"ORPHAN_REAPED=$LAST_REAPED_COUNT\"\n" +
                    "echo \"OTHER_LIVE_AFTER_ORPHAN=$(kill -0 " + otherLivePid + " 2>/dev/null && echo ALIVE || echo DEAD)\"\n" +
                    "echo \"DEAD_PARENT=$(kill -0 " + deadParentPid + " 2>/dev/null && echo ALIVE || echo DEAD)\"\n" +
                    "echo \"DEAD_CHILD=$(kill -0 " + grandPid + " 2>/dev/null && echo ALIVE || echo DEAD)\"\n" +
                    "echo \"KEEPALIVE=$(kill -0 " + keepAlivePid + " 2>/dev/null && echo ALIVE || echo DEAD)\"\n" +
                    "clear_session_files\n" +
                    "echo \"SIBLING_PRESERVED=$([ -f " + ChrootManager.shellQuote(siblingMarker.toString()) + " ] && echo YES || echo NO)\"\n";

                Path hScript = sandbox.resolve("reaper-harness.sh");
                Files.write(hScript, harness.getBytes(StandardCharsets.UTF_8));
                Process syn = new ProcessBuilder("sh", "-n", hScript.toString()).start();
                check(syn.waitFor() == 0, "Reaper harness sh -n failed");

                Process run = new ProcessBuilder("sh", hScript.toString()).redirectErrorStream(true).start();
                String out = readAllUtf8(run.getInputStream());
                check(run.waitFor() == 0, "Reaper harness execution failed:\n" + out);

                check(out.contains("LIVE_SESSIONS=1"), "PID-reuse guard must count only valid live session, got:\n" + out);
                check(out.contains("AFTER_SESSION_CLOSING=DEAD"), "cleanup_session_procs must reap closing session proc, got:\n" + out);
                check(out.contains("AFTER_SESSION_OTHER=ALIVE"), "cleanup_session_procs must NOT touch other live session proc, got:\n" + out);
                check(out.contains("OTHER_LIVE_AFTER_ORPHAN=ALIVE"), "cleanup_orphans must NOT touch active live session proc, got:\n" + out);
                check(out.contains("DEAD_PARENT=DEAD"), "cleanup_orphans must reap dead-session tagged orphan, got:\n" + out);
                check(out.contains("DEAD_CHILD=DEAD"), "cleanup_orphans must reap descendant child of dead-session orphan, got:\n" + out);
                check(out.contains("KEEPALIVE=ALIVE"), "cleanup_orphans must preserve DEBIANTERM_KEEP_ALIVE=1 daemon, got:\n" + out);
                check(out.contains("SIBLING_PRESERVED=YES"), "clear_session_files must NOT delete sibling container session dirs, got:\n" + out);
            } finally {
                liveOwner.destroyForcibly();
                procClosing.destroyForcibly();
                procOtherLive.destroyForcibly();
                procDeadParent.destroyForcibly();
                procKeepAlive.destroyForcibly();
                new ProcessBuilder("sh", "-c", "kill -9 " + grandPid + " 2>/dev/null || true").start().waitFor();
            }
        } finally {
            deleteTreeQuietly(sandbox.toFile());
        }

        System.out.println("[PASS] Test 40: Chroot lifecycle hardening (-mm, PID-reuse markers, root tree termination, session/orphan reaping & keepalive)");
    }

    private static void testNativeRuntimeHelperAndMultiDistroCatalog() throws Exception {
        // 1. Verify bundled static Rust runtime helpers (arm64-v8a & armeabi-v7a)
        Path rtArm64 = Paths.get("jniLibs/arm64-v8a/libdebianterm_rt.so");
        Path rtArmv7 = Paths.get("jniLibs/armeabi-v7a/libdebianterm_rt.so");
        check(Files.isRegularFile(rtArm64) && Files.size(rtArm64) > 100_000L,
            "Missing or truncated jniLibs/arm64-v8a/libdebianterm_rt.so");
        check(Files.isRegularFile(rtArmv7) && Files.size(rtArmv7) > 100_000L,
            "Missing or truncated jniLibs/armeabi-v7a/libdebianterm_rt.so");
        byte[] hdr64 = Files.readAllBytes(rtArm64);
        byte[] hdr32 = Files.readAllBytes(rtArmv7);
        check(hdr64[0] == 0x7f && hdr64[1] == 'E' && hdr64[2] == 'L' && hdr64[3] == 'F' && hdr64[4] == 2,
            "arm64 libdebianterm_rt.so must be ELF64");
        check(hdr32[0] == 0x7f && hdr32[1] == 'E' && hdr32[2] == 'L' && hdr32[3] == 'F' && hdr32[4] == 1,
            "armv7 libdebianterm_rt.so must be ELF32");

        String hostArch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.US);
        if (hostArch.contains("aarch64") || hostArch.contains("arm64")) {
            Process verProc = new ProcessBuilder(rtArm64.toAbsolutePath().toString(), "version")
                .redirectErrorStream(true).start();
            String verOut = readAllUtf8(verProc.getInputStream()).trim();
            check(verProc.waitFor() == 0 && verOut.startsWith("debianterm-rt 2.8.1"),
                "libdebianterm_rt.so version output unexpected: " + verOut);
        }

        // 2. Live RAM telemetry & Process List parser + runtime helper fast-path invocation
        ChrootManager.ChrootStatus st = new ChrootManager.ChrootStatus();
        String mockInspect =
            "__DT_ROOT_OK__\n" +
            "SU_VER=12345:KernelSU\n" +
            "ROOTFS=1\n" +
            "PRETTY=Ubuntu 24.04.2 LTS\n" +
            "SCRIPT=1\n" +
            "MOUNT=/data/local/debian/proc\n" +
            "SIZE=1.8G\n" +
            "PROCS=6\n" +
            "ORPHANS=2\n" +
            "MNT_NS=1\n" +
            "MEM_KB=245760\n";
        check(ChrootManager.parseUnifiedInspectOutput(mockInspect, "/system/bin/su", st),
            "parseUnifiedInspectOutput should accept native runtime output");
        check(st.memoryRssKb == 245760L && st.activeProcessCount == 6 && st.orphanProcessCount == 2,
            "Expected MEM_KB=245760, PROCS=6, ORPHANS=2; got mem=" + st.memoryRssKb + " procs=" + st.activeProcessCount);
        check("512 KB".equals(ChrootManager.formatMemoryKb(512L))
            && "240 MB".equals(ChrootManager.formatMemoryKb(245760L))
            && "1.5 GB".equals(ChrootManager.formatMemoryKb(1572864L))
            && "".equals(ChrootManager.formatMemoryKb(0L)),
            "formatMemoryKb produced unexpected formatting");

        String mockProcs =
            "PROC=1024|1|102400|S|daemon|tailscaled|/usr/sbin/tailscaled\n" +
            "PROC=2048|1|65536|S|orphan|opencode|opencode --port 4096\n" +
            "PROC=3072|1000|12288|R|active|bash|/bin/bash -l\n" +
            "PROC=4096|1|4096|S|zombie-ns|node|node server.js\n" +
            "SUMMARY=4|2|184320|2\n";
        ChrootManager.ProcessListResult pl = ChrootManager.parseProcessListOutput(mockProcs, true);
        check(pl.usedNativeRuntime && pl.processes.size() == 4
            && pl.orphanCount == 2 && pl.totalRssKb == 184320L && pl.mountNamespaceCount == 2,
            "parseProcessListOutput mismatch");
        check("daemon".equals(pl.processes.get(0).role)
            && "orphan".equals(pl.processes.get(1).role)
            && "active".equals(pl.processes.get(2).role)
            && "zombie-ns".equals(pl.processes.get(3).role),
            "Process role classification mismatch");

        String prevRt = ChrootManager.getRuntimeHelperPath();
        try {
            ChrootManager.setRuntimeHelperPath("");
            String fallbackInv = ChrootManager.buildInspectInvocation("/system/bin/su", "/data/local/debian", "/data/local/bin/debian", "", false);
            check(!fallbackInv.contains("libdebianterm_rt.so"), "Invocation without helper must use POSIX fallback");

            ChrootManager.setRuntimeHelperPath(rtArm64.toAbsolutePath().toString());
            String nativeInv = ChrootManager.buildInspectInvocation("/system/bin/su", "/data/local/debian", "/data/local/bin/debian", "", true);
            check(nativeInv.contains("libdebianterm_rt.so") && nativeInv.contains(" inspect ") && nativeInv.contains(" --phantom")
                && nativeInv.contains("&& exit 0") && nativeInv.contains("__DT_ROOT_OK__"),
                "Invocation with helper must try libdebianterm_rt.so first and retain POSIX fallback");
        } finally {
            ChrootManager.setRuntimeHelperPath(prevRt);
        }

        // Container batch runtime telemetry parsing (PROCS/ORPHANS/MEM_KB)
        RootContainerManager.ContainerSpec ubSpec = RootContainerManager.ContainerSpec.createManaged(
            "ubox", "Ubuntu Box", RootContainerManager.TYPE_DIR, ChrootInstaller.DISTRO_UBUNTU_24, 0, true);
        String mockBatch =
            "===DT_CNT_BEGIN===ubox\n" +
            "EXISTS=1\nMOUNTED=1\nPRETTY=Ubuntu 24.04 LTS\nSIZE=920M\nPROCS=3\nORPHANS=1\nMEM_KB=98304\n" +
            "===DT_CNT_END===\n";
        java.util.Map<String, RootContainerManager.ContainerRuntimeStatus> batchMap =
            RootContainerManager.parseInspectContainersOutput(mockBatch, java.util.Collections.singletonList(ubSpec));
        RootContainerManager.ContainerRuntimeStatus ub = batchMap.get("ubox");
        check(ub != null && ub.exists && ub.rootfsMounted && ub.activeProcessCount == 3
            && ub.orphanProcessCount == 1 && ub.memoryRssKb == 98304L,
            "RootContainerManager batch status must parse PROCS/ORPHANS/MEM_KB");

        // 3. Multi-Distro LXC Index resolution & Display names
        String mockLxcIndex =
            "debian;bookworm;arm64;default;20261220_05:24;/images/debian/bookworm/arm64/default/20261220_05:24/\n" +
            "debian;trixie;arm64;default;20261221_05:24;/images/debian/trixie/arm64/default/20261221_05:24/\n" +
            "ubuntu;noble;arm64;default;20261222_07:42;/images/ubuntu/noble/arm64/default/20261222_07:42/\n" +
            "alpine;3.9;arm64;default;20261220_13:00;/images/alpine/3.9/arm64/default/20261220_13:00/\n" +
            "alpine;3.23;arm64;default;20261222_13:00;/images/alpine/3.23/arm64/default/20261222_13:00/\n" +
            "alpine;edge;arm64;default;20261228_13:00;/images/alpine/edge/arm64/default/20261228_13:00/\n" +
            "archlinux;current;arm64;default;20261222_04:18;/images/archlinux/current/arm64/default/20261222_04:18/\n";
        check("/images/debian/trixie/arm64/default/20261221_05:24/".equals(
            ChrootInstaller.parseLxcIndex(mockLxcIndex, ChrootInstaller.DISTRO_DEBIAN_13, "arm64")),
            "LXC index failed for Debian 13 trixie");
        check("/images/ubuntu/noble/arm64/default/20261222_07:42/".equals(
            ChrootInstaller.parseLxcIndex(mockLxcIndex, ChrootInstaller.DISTRO_UBUNTU_24, "arm64")),
            "LXC index failed for Ubuntu 24.04 noble");
        check("/images/alpine/3.23/arm64/default/20261222_13:00/".equals(
            ChrootInstaller.parseLxcIndex(mockLxcIndex, ChrootInstaller.DISTRO_ALPINE_LATEST, "arm64")),
            "LXC index must pick Alpine 3.23 over 3.9 and skip edge");
        check("/images/archlinux/current/arm64/default/20261222_04:18/".equals(
            ChrootInstaller.parseLxcIndex(mockLxcIndex, ChrootInstaller.DISTRO_ARCH_CURRENT, "arm64")),
            "LXC index failed for Arch Linux current");
        check("Ubuntu 24.04".equals(ChrootInstaller.distroDisplayName("ubuntu:noble"))
            && "Alpine Linux".equals(ChrootInstaller.distroDisplayName("alpine:latest"))
            && "Arch Linux".equals(ChrootInstaller.distroDisplayName("archlinux:current"))
            && "Debian 13".equals(ChrootInstaller.distroDisplayName("trixie"))
            && TerminalSettings.DEFAULT_DEBIAN_RELEASE.equals(ChrootInstaller.normalizeDistroRelease("bad;inject"))
            && "Ubuntu 24.04".equals(DebianUpgradeManager.shortDisplayName("Ubuntu 24.04.2 LTS"))
            && "Alpine 3.23".equals(DebianUpgradeManager.shortDisplayName("Alpine Linux v3.23"))
            && "Arch Linux".equals(DebianUpgradeManager.shortDisplayName("Arch Linux")),
            "Distro displayName/normalization mismatch");

        // 4. Multi-Distro Container & PRoot specs + shell auto-detection & fast session-exit syntax check
        String legacyEntry = ChrootManager.generateEntryScript("/data/local/debian");
        check(legacyEntry.contains(ChrootManager.ENTRY_SCRIPT_FAST_MARKER)
            && legacyEntry.contains("session-exit")
            && legacyEntry.contains("umount_chroot clean")
            && legacyEntry.contains("_dt_mnts=$(cat /proc/mounts"),
            "Legacy entry script must include fast mount_chroot and native session-exit path");

        RootContainerManager.ContainerSpec alpineRoot = RootContainerManager.ContainerSpec.createManaged(
            "alpine-lab", "Alpine Lab", RootContainerManager.TYPE_IMG, ChrootInstaller.DISTRO_ALPINE_LATEST, 4096, true);
        check(ChrootInstaller.DISTRO_ALPINE_LATEST.equals(alpineRoot.release),
            "Root ContainerSpec must preserve alpine:latest release");
        String alpineEntry = RootContainerManager.buildContainerEntryScript(alpineRoot);
        check(alpineEntry.contains("_gsh='/bin/bash'") && alpineEntry.contains("/bin/ash") && alpineEntry.contains("/bin/sh")
            && alpineEntry.contains(ChrootManager.ENTRY_SCRIPT_FAST_MARKER)
            && alpineEntry.contains("session-exit")
            && alpineEntry.contains("umount_chroot clean"),
            "Root container entry script must include multi-distro shell detection and native session-exit");

        ProotSpaceManager.ProotSpaceSpec archProot = ProotSpaceManager.ProotSpaceSpec.createManaged(
            "arch-dev", "Arch Dev", ChrootInstaller.DISTRO_ARCH_CURRENT);
        check(ChrootInstaller.DISTRO_ARCH_CURRENT.equals(archProot.release)
            && "Arch Linux".equals(archProot.getReleaseDisplay()),
            "ProotSpaceSpec must preserve archlinux:current release");
        String prootScript = ProotManager.generateProotLauncherScript(
            "/data/app/com.debianchroot.term/lib/arm64",
            "/data/user/0/com.debianchroot.term/files",
            "/data/user/0/com.debianchroot.term/files/proot-spaces/arch-dev/rootfs",
            false);
        check(prootScript.contains("_GUEST_SH=") && prootScript.contains("/bin/ash"),
            "PRoot launcher must auto-detect guest shell");

        Path tmpAlpineEntry = Paths.get("/tmp/test-alpine-entry.sh");
        Path tmpProotScript = Paths.get("/tmp/test-multidistro-proot.sh");
        try {
            Files.write(tmpAlpineEntry, alpineEntry.getBytes(StandardCharsets.UTF_8));
            Files.write(tmpProotScript, prootScript.getBytes(StandardCharsets.UTF_8));
            check(new ProcessBuilder("sh", "-n", tmpAlpineEntry.toString()).start().waitFor() == 0,
                "Multi-distro root container entry script failed sh -n");
            check(new ProcessBuilder("sh", "-n", tmpProotScript.toString()).start().waitFor() == 0,
                "Multi-distro PRoot launcher script failed sh -n");
        } finally {
            Files.deleteIfExists(tmpAlpineEntry);
            Files.deleteIfExists(tmpProotScript);
        }

        System.out.println("[PASS] Test 41: Native Rust runtime helper (libdebianterm_rt.so), live RAM/process telemetry & Multi-Distro catalog");
    }

    private static void testCustomBindMountsAndSpaceServicesContract() throws Exception {
        // 1. SpaceBindMount validation & safety guards
        check(SpaceBindMount.validate("/sdcard/Documents", "/mnt/docs") == null,
            "Valid custom bind mount should pass validation");
        check(SpaceBindMount.validate("/sdcard/../etc", "/mnt/x") != null,
            "Traversal in host path must be rejected");
        check(SpaceBindMount.validate("/system", "/mnt/sys") != null
            && SpaceBindMount.validate("/", "/mnt/root") != null
            && SpaceBindMount.validate("/sdcard/ok", "/etc") != null
            && SpaceBindMount.validate("/sdcard/ok", "/usr") != null
            && SpaceBindMount.validate("/sdcard/bad;id", "/mnt/x") != null,
            "Protected system roots and shell metacharacters must be rejected");

        java.util.List<SpaceBindMount> mounts = java.util.Arrays.asList(
            new SpaceBindMount("/sdcard/Documents", "/mnt/docs", false, true),
            new SpaceBindMount("/sdcard/DCIM", "/mnt/dcim", true, true),
            new SpaceBindMount("/sdcard/Music", "/mnt/music", true, false)
        );
        String ser = SpaceBindMount.serializeList(mounts);
        java.util.List<SpaceBindMount> roundTrip = SpaceBindMount.deserializeList(ser);
        check(roundTrip.size() == 3
            && "/sdcard/Documents".equals(roundTrip.get(0).hostPath) && !roundTrip.get(0).readOnly && roundTrip.get(0).enabled
            && "/mnt/dcim".equals(roundTrip.get(1).guestPath) && roundTrip.get(1).readOnly && roundTrip.get(1).enabled
            && !roundTrip.get(2).enabled,
            "SpaceBindMount serialization round-trip mismatch");

        // 2. Root chroot, Root container & PRoot script generation with custom bind mounts + sh -n
        String rootWithMounts = ChrootManager.generateEntryScript("/data/local/debian", roundTrip);
        check(rootWithMounts.contains("/sdcard/Documents") && rootWithMounts.contains("/mnt/docs")
            && rootWithMounts.contains("remount,ro,bind") && !rootWithMounts.contains("/mnt/music"),
            "Root entry script must include enabled RW/RO custom bind mounts and skip disabled ones");

        RootContainerManager.ContainerSpec cnt = RootContainerManager.ContainerSpec.createManaged(
            "devbox", "Dev Box", RootContainerManager.TYPE_IMG, ChrootInstaller.DISTRO_UBUNTU_24, 8192, true);
        String cntWithMounts = RootContainerManager.buildContainerEntryScript(cnt, roundTrip);
        check(cntWithMounts.contains("/mnt/docs") && cntWithMounts.contains("remount,ro,bind"),
            "Container entry script must include enabled custom bind mounts");

        String prootWithMounts = ProotManager.generateProotLauncherScript(
            "/data/app/com.debianchroot.term/lib/arm64",
            "/data/user/0/com.debianchroot.term/files",
            "/data/user/0/com.debianchroot.term/files/debian12-proot",
            false, roundTrip);
        check(prootWithMounts.contains("--bind='/sdcard/Documents:/mnt/docs'")
            && prootWithMounts.contains("--bind='/sdcard/DCIM:/mnt/dcim'")
            && !prootWithMounts.contains("/mnt/music"),
            "PRoot launcher script must include enabled custom bind mounts");

        String liveMnt = SpaceBindMount.buildLiveMountCommand("/data/local/debian", roundTrip.get(1));
        String liveUmnt = SpaceBindMount.buildLiveUmountCommand("/data/local/debian", roundTrip.get(1));
        shSyntaxCheck("root-custom-binds", rootWithMounts);
        shSyntaxCheck("cnt-custom-binds", cntWithMounts);
        shSyntaxCheck("proot-custom-binds", prootWithMounts);
        shSyntaxCheck("live-bind-mount", liveMnt);
        shSyntaxCheck("live-bind-umount", liveUmnt);

        // 3. SpaceServiceManager parser, autostart persistence & shell generation
        java.util.Set<String> auto = SpaceServiceManager.deserializeAutostartSet("sshd, tailscaled, unknown_svc");
        check(auto.size() == 2 && auto.contains("sshd") && auto.contains("tailscaled"),
            "Autostart deserialization must keep only known service IDs");
        check(SpaceServiceManager.serializeAutostartSet(auto).contains("sshd"),
            "Autostart serialization failed");

        String mockSvcOut =
            "SVC=sshd|1|1|7488|1|4112\n" +
            "SVC=tailscaled|1|1|7490|1|51736\n" +
            "SVC=nginx|1|0|0|0|0\n" +
            "SVC=php-fpm|1|1|7776|11|1250000\n" +
            "SVC=dockerd|0|0|0|0|0\n" +
            "CUSTOM_SVC=my-bot.sh|/root/.debianterm/services.d/my-bot.sh\n" +
            "TOTAL_SERVICES=4|3|1305848\n";
        SpaceServiceManager.ServiceScanResult sres = SpaceServiceManager.parseServicesOutput(mockSvcOut, auto, true);
        check(sres.usedNativeRuntime && sres.installedCount == 4 && sres.runningCount == 3
            && sres.totalRssKb == 1305848L && sres.customScripts.size() == 1
            && sres.services.get(0).running && sres.services.get(0).autostart,
            "SpaceServiceManager.parseServicesOutput mismatch");

        boolean rejectedUnknown = false;
        try {
            SpaceServiceManager.buildStartServiceCommand("/data/local/debian", "evil;rm");
        } catch (IllegalArgumentException expected) {
            rejectedUnknown = true;
        }
        check(rejectedUnknown, "SpaceServiceManager must reject unknown service IDs");

        shSyntaxCheck("svc-posix-inspect", SpaceServiceManager.buildPosixInspectServicesCommand("/data/local/debian"));
        for (SpaceServiceManager.ServiceMeta meta : SpaceServiceManager.CATALOG) {
            String startCmd = SpaceServiceManager.buildStartServiceCommand("/data/local/debian", meta.id);
            String stopCmd = SpaceServiceManager.buildStopServiceCommand("/data/local/debian", meta.id, 12345);
            check(startCmd.contains("DEBIANTERM_KEEP_ALIVE=1"),
                "Service start command must set DEBIANTERM_KEEP_ALIVE=1 for " + meta.id);
            shSyntaxCheck("svc-start-" + meta.id, startCmd);
            shSyntaxCheck("svc-stop-" + meta.id, stopCmd);
        }

        // 4. 64 GB sparse .img preset, mount) subcommand & fast unmount check
        boolean has64GbPreset = false;
        for (int p : RootContainerManager.IMAGE_SIZE_PRESETS_MB) {
            if (p == 65536) has64GbPreset = true;
        }
        check(has64GbPreset && RootContainerManager.clampImageSizeMb(65536) == 65536
            && "64 GB".equals(RootContainerManager.formatSizeMb(65536)),
            "64 GB sparse .img preset must be available and formatted cleanly");
        check(rootWithMounts.contains("mount)\n") && rootWithMounts.contains("Mounted $CHROOT")
            && rootWithMounts.contains("DEBIANTERM_KEEP_MOUNTED")
            && cntWithMounts.contains("DEBIANTERM_KEEP_MOUNTED"),
            "Entry scripts must support mount) subcommand and DEBIANTERM_KEEP_MOUNTED on terminal exit");
        shSyntaxCheck("cnt-fast-unmount", RootContainerManager.buildUnmountContainerCommand(cnt));

        System.out.println("[PASS] Test 42: Custom bind mounts (Root+PRoot RW/RO) & Per-space services/autostart manager (sh -n)");
    }

    private static void testNativeSpaceImporterContract() throws Exception {
        // 1. Source path & move safety guards
        check(SpaceImportManager.isValidSourcePath("/data/local/Droidspaces/Containers/debian/rootfs.img"),
            "Droidspaces rootfs.img must be accepted");
        check(SpaceImportManager.isValidSourcePath("/sdcard/Download/ubuntu-dev.img"),
            "Download .img must be accepted");
        check(!SpaceImportManager.isValidSourcePath("/"), "Root path must be rejected");
        check(!SpaceImportManager.isValidSourcePath("/data/local"), "/data/local must be rejected");
        check(!SpaceImportManager.isValidSourcePath("/system/bin/sh"), "/system/* must be rejected");
        check(!SpaceImportManager.isValidSourcePath("/data/local/../etc/passwd"), "Traversal must be rejected");
        check(!SpaceImportManager.isValidSourcePath("/sdcard/Download/evil\nrm.img"), "Newline injection must be rejected");

        check(!SpaceImportManager.isMoveAllowedForPath("/data/local/debian"),
            "Move must never be allowed on legacy /data/local/debian");
        check(!SpaceImportManager.isMoveAllowedForPath("/data/local/debian/sub"),
            "Move must never be allowed inside /data/local/debian");
        check(SpaceImportManager.isMoveAllowedForPath("/data/local/Droidspaces/Containers/debian/rootfs.img"),
            "Move must be allowed on stopped Droidspaces .img");

        // 2. Name derivation & distro detection
        check("debian".equals(SpaceImportManager.deriveSuggestedName("/data/local/Droidspaces/Containers/debian/rootfs.img")),
            "rootfs.img should derive parent directory name");
        check("ubuntu-dev".equals(SpaceImportManager.deriveSuggestedName("/sdcard/Download/ubuntu-dev.img")),
            "Standalone .img should derive file stem");
        check("lab".equals(SpaceImportManager.deriveSuggestedName("/data/local/debian-containers/lab/rootfs")),
            "rootfs dir should derive parent container name");
        check(ChrootInstaller.DISTRO_DEBIAN_13.equals(SpaceImportManager.detectDistroReleaseFromHint("Debian GNU/Linux 13 (trixie)")),
            "Trixie detection mismatch");
        check(ChrootInstaller.DISTRO_UBUNTU_24.equals(SpaceImportManager.detectDistroReleaseFromHint("Ubuntu 24.04.1 LTS")),
            "Ubuntu 24.04 detection mismatch");
        check(ChrootInstaller.DISTRO_ALPINE_LATEST.equals(SpaceImportManager.detectDistroReleaseFromHint("Alpine Linux v3.21")),
            "Alpine detection mismatch");
        check(ChrootInstaller.DISTRO_ARCH_CURRENT.equals(SpaceImportManager.detectDistroReleaseFromHint("Arch Linux")),
            "Arch detection mismatch");

        // 3. Discovery parser (sorting, deduplication, filtering registered spaces, adopt eligibility)
        RootContainerManager.ContainerSpec registered = RootContainerManager.ContainerSpec.createManaged(
            "existing-box", "Existing Box", RootContainerManager.TYPE_IMG, ChrootInstaller.DISTRO_DEBIAN_13, 8192, true);
        String mockDiscover =
            "===DT_IMP_BEGIN===\n" +
            "ORIGIN=img\nNAME=backup-trixie\nPATH=/sdcard/Download/backup-trixie.img\nTYPE=img\nUSED=1.2G\nVIRT=16G\nVIRT_MB=16384\nDISTRO=\nACTIVE=0\nCDIR=/sdcard/Download\n" +
            "===DT_IMP_END===\n" +
            "===DT_IMP_BEGIN===\n" +
            "ORIGIN=debianterm\nNAME=existing-box\nPATH=/data/local/debian-containers/existing-box.img\nTYPE=img\nUSED=900M\nVIRT=8G\nVIRT_MB=8192\nDISTRO=\nACTIVE=0\nCDIR=/data/local/debian-containers\n" +
            "===DT_IMP_END===\n" +
            "===DT_IMP_BEGIN===\n" +
            "ORIGIN=debianterm\nNAME=orphan-box\nPATH=/data/local/debian-containers/orphan-box.img\nTYPE=img\nUSED=1.1G\nVIRT=8G\nVIRT_MB=8192\nDISTRO=\nACTIVE=0\nCDIR=/data/local/debian-containers\n" +
            "===DT_IMP_END===\n" +
            "===DT_IMP_BEGIN===\n" +
            "ORIGIN=droidspaces\nNAME=debian\nPATH=/data/local/Droidspaces/Containers/debian/rootfs.img\nTYPE=img\nUSED=2.4G\nVIRT=32G\nUSED_MB=2458\nVIRT_MB=32768\nDISTRO=Debian 13\nACTIVE=1\nCDIR=/data/local/Droidspaces/Containers/debian\n" +
            "===DT_IMP_END===\n";
        List<SpaceImportManager.ImportCandidate> cands = SpaceImportManager.parseDiscoverOutput(
            mockDiscover, Collections.singletonList(registered));
        check(cands.size() == 3, "Expected 3 candidates (skipping already-registered existing-box), got " + cands.size());
        check(SpaceImportManager.ORIGIN_DROIDSPACES.equals(cands.get(0).sourceOrigin) && cands.get(0).activeOrMounted
            && cands.get(0).usedSizeMb == 2458 && cands.get(0).virtualSizeMb == 32768
            && cands.get(0).getSizeSummary().contains("2.4 GB") && cands.get(0).getSizeSummary().contains("32 GB"),
            "Droidspaces candidate must sort first with exact usedSizeMb/virtualSizeMb summary");
        check(SpaceImportManager.ORIGIN_DEBIANTERM_UNREGISTERED.equals(cands.get(1).sourceOrigin) && cands.get(1).canAdoptInPlace(),
            "Unregistered DebianTerm candidate must sort second and allow in-place adopt");
        check(SpaceImportManager.ORIGIN_STANDALONE_IMG.equals(cands.get(2).sourceOrigin) && !cands.get(2).canAdoptInPlace(),
            "Standalone .img must sort third and not allow in-place adopt");

        RootContainerManager.ContainerSpec adoptSpec = SpaceImportManager.buildAdoptSpec(cands.get(1), "Recovered Box", true);
        check("orphan-box".equals(adoptSpec.id) && "/data/local/debian-containers/orphan-box.img".equals(adoptSpec.imagePath),
            "buildAdoptSpec must preserve exact on-disk container ID and path");

        // 4. Generated POSIX scripts syntax (sh -n) & safety contracts
        shSyntaxCheck("imp-discover", SpaceImportManager.buildDiscoverImportablesCommand());
        shSyntaxCheck("imp-probe", SpaceImportManager.buildProbeSinglePathCommand("/data/local/Droidspaces/Containers/debian/rootfs.img"));

        RootContainerManager.ContainerSpec dstImg = RootContainerManager.ContainerSpec.createManaged(
            "ds-debian", "DS Debian", RootContainerManager.TYPE_IMG, ChrootInstaller.DISTRO_DEBIAN_13, 16384, true);
        RootContainerManager.ContainerSpec dstDir = RootContainerManager.ContainerSpec.createManaged(
            "ds-dir", "DS Dir", RootContainerManager.TYPE_DIR, ChrootInstaller.DISTRO_DEBIAN_13, 0, true);

        String copyImgImg = SpaceImportManager.buildImportCommand(
            "/data/local/Droidspaces/Containers/debian/rootfs.img", RootContainerManager.TYPE_IMG,
            SpaceImportManager.MODE_COPY, dstImg, true);
        String copyImgDir = SpaceImportManager.buildImportCommand(
            "/data/local/Droidspaces/Containers/debian/rootfs.img", RootContainerManager.TYPE_IMG,
            SpaceImportManager.MODE_COPY, dstDir);
        String copyDirImg = SpaceImportManager.buildImportCommand(
            "/data/local/Droidspaces/Containers/debian/rootfs", RootContainerManager.TYPE_DIR,
            SpaceImportManager.MODE_COPY, dstImg);
        String copyDirDir = SpaceImportManager.buildImportCommand(
            "/data/local/Droidspaces/Containers/debian/rootfs", RootContainerManager.TYPE_DIR,
            SpaceImportManager.MODE_COPY, dstDir);
        String moveImgImg = SpaceImportManager.buildImportCommand(
            "/data/local/Droidspaces/Containers/debian/rootfs.img", RootContainerManager.TYPE_IMG,
            SpaceImportManager.MODE_MOVE, dstImg);
        String moveDirDir = SpaceImportManager.buildImportCommand(
            "/data/local/Droidspaces/Containers/debian/rootfs", RootContainerManager.TYPE_DIR,
            SpaceImportManager.MODE_MOVE, dstDir);
        String adoptImg = SpaceImportManager.buildImportCommand(
            adoptSpec.imagePath, RootContainerManager.TYPE_IMG, SpaceImportManager.MODE_ADOPT, adoptSpec);

        check(copyImgImg.contains("trap cleanup_import EXIT") && copyImgImg.contains("check_not_active")
            && copyImgImg.contains("copy-sparse") && copyImgImg.contains("KEEP_SRC_SIZE=1")
            && copyImgImg.contains("COPY_STARTED=1") && copyImgImg.contains("check_free_space_mb")
            && copyImgImg.contains("*systemd*"),
            "Import script must enforce native copy-sparse, keep-source-size, free-space guard, partial cleanup, and DNS repair");
        check(moveImgImg.contains("MOVED_IMG=1") && moveImgImg.contains("mv \"$DST_IMG\" \"$SRC\""),
            "Move script must support automatic rollback if validation fails");

        shSyntaxCheck("imp-copy-img-img", copyImgImg);
        shSyntaxCheck("imp-copy-img-dir", copyImgDir);
        shSyntaxCheck("imp-copy-dir-img", copyDirImg);
        shSyntaxCheck("imp-copy-dir-dir", copyDirDir);
        shSyntaxCheck("imp-move-img-img", moveImgImg);
        shSyntaxCheck("imp-move-dir-dir", moveDirDir);
        shSyntaxCheck("imp-adopt-img", adoptImg);

        // 5. Security rejections
        boolean rejectedLegacyMove = false;
        try {
            SpaceImportManager.buildImportCommand("/data/local/debian", RootContainerManager.TYPE_DIR, SpaceImportManager.MODE_MOVE, dstDir);
        } catch (IllegalArgumentException expected) {
            rejectedLegacyMove = true;
        }
        check(rejectedLegacyMove, "Move from /data/local/debian must throw IllegalArgumentException");

        boolean rejectedCrossMove = false;
        try {
            SpaceImportManager.buildImportCommand("/sdcard/Download/a.img", RootContainerManager.TYPE_IMG, SpaceImportManager.MODE_MOVE, dstDir);
        } catch (IllegalArgumentException expected) {
            rejectedCrossMove = true;
        }
        check(rejectedCrossMove, "Cross-format Move (IMG -> DIR) must throw IllegalArgumentException");

        boolean rejectedExternalAdopt = false;
        try {
            SpaceImportManager.buildImportCommand("/sdcard/Download/a.img", RootContainerManager.TYPE_IMG, SpaceImportManager.MODE_ADOPT, dstImg);
        } catch (IllegalArgumentException expected) {
            rejectedExternalAdopt = true;
        }
        check(rejectedExternalAdopt, "Adopt outside /data/local/debian-containers must throw IllegalArgumentException");

        // 6. Regression guard: AppI18n.trf must never crash on malformed %, MainActivity must escape 100%%,
        // and Alpine absolute symlinks (/bin/sh -> /bin/busybox) must be detected & launched cleanly
        String safeBad = AppI18n.trf("100% — %s", "100% — %s", "Alpine");
        check(safeBad != null && !safeBad.isEmpty(), "AppI18n.trf must never throw on unescaped %");
        String safeGood = AppI18n.trf("100%% — %s", "100%% — %s", "Alpine");
        check("100% — Alpine".equals(safeGood), "AppI18n.trf must format escaped 100%% cleanly, got: " + safeGood);
        String mainSrc = new String(Files.readAllBytes(Paths.get("src/com/debianchroot/term/MainActivity.java")), StandardCharsets.UTF_8);
        check(!mainSrc.contains("trf(\"100% "), "MainActivity must not contain unescaped trf(\"100% \")");

        Path alpRoot = Files.createTempDirectory("dt-alpine-sym-test-");
        try {
            Files.createDirectories(alpRoot.resolve("bin"));
            Files.createDirectories(alpRoot.resolve("etc"));
            Files.write(alpRoot.resolve("bin/busybox"), "#!/bin/sh\n".getBytes(StandardCharsets.UTF_8));
            Files.createSymbolicLink(alpRoot.resolve("bin/sh"), Paths.get("/bin/busybox"));
            Files.createSymbolicLink(alpRoot.resolve("bin/ash"), Paths.get("/bin/busybox"));
            Files.write(alpRoot.resolve("etc/alpine-release"), "3.25.1\n".getBytes(StandardCharsets.UTF_8));
            check(ProotManager.isRootfsInstalled(alpRoot.toFile()),
                "ProotManager.isRootfsInstalled must detect Alpine with absolute /bin/busybox symlinks");
        } finally {
            TarExtractor.deleteRecursivelyNoFollow(alpRoot.toFile());
        }
        String prootAlpScript = ProotManager.generateProotLauncherScript("/lib", "/files", "/files/alpine", false);
        check(prootAlpScript.contains("[ -L \"$ROOTFS/bin/ash\" ]") && prootAlpScript.contains("[ -L \"$ROOTFS/bin/sh\" ]"),
            "PRoot launcher must detect symlinked Alpine /bin/ash and /bin/sh");
        String rootAlpScript = RootContainerManager.buildContainerEntryScript(dstImg);
        check(rootAlpScript.contains("[ ! -L \"$CHROOT/usr/bin/setsid\" ]") && rootAlpScript.contains("[ -L \"$CHROOT/bin/ash\" ]"),
            "Root container launcher must support Alpine ash symlink and skip BusyBox setsid symlink");

        System.out.println("[PASS] Test 43: Native root space importer, trf 100%% safety & Alpine symlink compatibility (sh -n)");
    }

    private static void testMultiSpaceConcurrencyAndIsolationContract() throws Exception {
        // 1. MS_PRIVATE /dev, /dev/pts (bind host PTYs) & /sdcard mount isolation + V5 auto-upgrade marker
        check("# DT-ENTRY-V5".equals(ChrootManager.ENTRY_SCRIPT_FAST_MARKER),
            "ENTRY_SCRIPT_FAST_MARKER must be # DT-ENTRY-V5 to auto-upgrade existing scripts with private /dev/pts bind & single login shell");

        String legacyScript = ChrootManager.generateEntryScript("/data/local/debian");
        check(legacyScript.contains("# DT-ENTRY-V5")
            && legacyScript.contains("mount -o private none")
            && legacyScript.contains("make_private_mount \"$CHROOT/dev\"")
            && legacyScript.contains("run_mount -o bind /dev/pts \"$CHROOT/dev/pts\"")
            && legacyScript.contains("make_private_mount \"$CHROOT/dev/pts\"")
            && legacyScript.contains("make_private_mount \"$CHROOT/sdcard\"")
            && legacyScript.contains("safe_umount_target"),
            "Legacy chroot entry script must bind host /dev/pts and isolate /dev, /dev/pts, and /sdcard mounts with private propagation");
        shSyntaxCheck("legacy-v5-isolation", legacyScript);

        String ensureSnippet = ChrootManager.buildEnsureRootMountsSnippet("/data/local/debian");
        check(ensureSnippet.contains("mount -o private none")
            && ensureSnippet.contains("_dt_priv_mnt \"$_DT_CHROOT/dev\"")
            && ensureSnippet.contains("mount -o bind /dev/pts \"$_DT_CHROOT/dev/pts\"")
            && ensureSnippet.contains("_dt_priv_mnt \"$_DT_CHROOT/dev/pts\""),
            "buildEnsureRootMountsSnippet must bind host /dev/pts and isolate /dev & /dev/pts with private propagation");
        shSyntaxCheck("ensure-mounts-v5", ensureSnippet);

        RootContainerManager.ContainerSpec imgSpec = RootContainerManager.ContainerSpec.createManaged(
            "alpine-lab", "Alpine Lab", RootContainerManager.TYPE_IMG, ChrootInstaller.DISTRO_ALPINE_LATEST, 4096, true);
        String imgEntry = RootContainerManager.buildContainerEntryScript(imgSpec);
        check(imgEntry.contains("# DT-ENTRY-V5")
            && imgEntry.contains("mount -o private none")
            && imgEntry.contains("make_private_mount \"$CHROOT\"")
            && imgEntry.contains("make_private_mount \"$CHROOT/dev\"")
            && imgEntry.contains("run_mount -o bind /dev/pts \"$CHROOT/dev/pts\"")
            && imgEntry.contains("make_private_mount \"$CHROOT/dev/pts\"")
            && imgEntry.contains("mount -o private none \"$_ch/proc\"")
            && imgEntry.contains("/data/local/debian-containers/*)")
            && imgEntry.contains("safe_umount_target")
            && imgEntry.contains("while [ \"$_d\" -lt 5 ]; do")
            && imgEntry.contains("\"$_sh\" -c \"cd /root 2>/dev/null || true; exec $_sh -l\"")
            && !imgEntry.contains("\"$_sh\" -lc \"cd /root"),
            "Managed IMG entry script must bind host /dev/pts privately, avoid double login shell (-lc + exec -l), detach sibling mounts, and retry loop detach");
        shSyntaxCheck("img-v5-isolation", imgEntry);

        // 2. Unmount command preserves session markers for native session-exit --kill-all and retries loop detach
        String prevRt = ChrootManager.getRuntimeHelperPath();
        Path fakeRt = Files.createTempFile("dt-rt-mock-", ".so");
        try {
            fakeRt.toFile().setExecutable(true);
            ChrootManager.setRuntimeHelperPath(fakeRt.toAbsolutePath().toString());
            String umountCmd = RootContainerManager.buildUnmountContainerCommand(imgSpec);
            int sessExitIdx = umountCmd.indexOf("session-exit --chroot");
            int rmSessBefore = umountCmd.indexOf("rm -f \"$_f\"");
            check(sessExitIdx > 0 && (rmSessBefore < 0 || rmSessBefore > sessExitIdx),
                "buildUnmountContainerCommand must NOT delete session markers before native session-exit --kill-all");
            check(umountCmd.contains("_dt_priv \"$CH/dev/pts\"") && umountCmd.contains("_dt_priv \"$CH/dev\"") && umountCmd.contains("_dt_um_img")
                && umountCmd.contains("while [ \"$_d\" -lt 5 ]; do"),
                "buildUnmountContainerCommand must isolate /dev/pts and /dev before unmount and retry losetup -d");
            shSyntaxCheck("img-unmount-v4", umountCmd);
        } finally {
            ChrootManager.setRuntimeHelperPath(prevRt);
            Files.deleteIfExists(fakeRt);
        }

        // 3. Per-space TerminalSession tracking API on DebianTermService (zero cross-space collision)
        Method getKey = DebianTermService.class.getMethod("getSessionSpaceKey", TerminalSession.class);
        Method findOne = DebianTermService.class.getMethod("findRunningSessionForSpace", String.class);
        Method findAll = DebianTermService.class.getMethod("findRunningSessionsForSpace", String.class);
        check(Modifier.isPublic(getKey.getModifiers()) && getKey.getReturnType() == String.class
            && Modifier.isPublic(findOne.getModifiers()) && findOne.getReturnType() == TerminalSession.class
            && Modifier.isPublic(findAll.getModifiers()) && List.class.isAssignableFrom(findAll.getReturnType()),
            "DebianTermService must expose public per-space session lookup APIs");
        String mainSrc = new String(Files.readAllBytes(Paths.get("src/com/debianchroot/term/MainActivity.java")), StandardCharsets.UTF_8);
        check(mainSrc.contains("findRunningSessionForSpace(rootSpaceKey)")
            && mainSrc.contains("findRunningSessionsForSpace(rootSpaceKey)")
            && mainSrc.contains("findRunningSessionForSpace(prootSpaceKey)")
            && mainSrc.contains("findRunningSessionsForSpace(prootSpaceKey)"),
            "MainActivity unified space cards must use exact per-space session lookup & stop APIs");

        // 4. Isolated per-space PROOT_TMP_DIR
        String files = "/data/user/0/com.debianchroot.term/files";
        String legacyTmp = ProotManager.resolveTmpDirPath(files, files + "/debian12-proot");
        String s1Tmp = ProotManager.resolveTmpDirPath(files, files + "/proot-spaces/alpine-1/rootfs");
        String s2Tmp = ProotManager.resolveTmpDirPath(files, files + "/proot-spaces/debian-2/rootfs");
        check((files + "/proot-tmp").equals(legacyTmp), "Legacy PRoot tmp dir mismatch: " + legacyTmp);
        check((files + "/proot-spaces/alpine-1/proot-tmp").equals(s1Tmp), "Space 1 PRoot tmp dir mismatch: " + s1Tmp);
        check((files + "/proot-spaces/debian-2/proot-tmp").equals(s2Tmp), "Space 2 PRoot tmp dir mismatch: " + s2Tmp);
        check(!s1Tmp.equals(s2Tmp) && !s1Tmp.equals(legacyTmp), "Concurrent PRoot spaces must get distinct PROOT_TMP_DIR paths");

        String p1Script = ProotManager.generateProotLauncherScript("/lib", files, files + "/proot-spaces/alpine-1/rootfs", false);
        String p2Script = ProotManager.generateProotLauncherScript("/lib", files, files + "/proot-spaces/debian-2/rootfs", false);
        check(p1Script.contains("export PROOT_TMP_DIR='" + s1Tmp + "'")
            && p2Script.contains("export PROOT_TMP_DIR='" + s2Tmp + "'"),
            "Generated PRoot launchers must export isolated per-space PROOT_TMP_DIR");
        shSyntaxCheck("proot-space-1-tmp", p1Script);
        shSyntaxCheck("proot-space-2-tmp", p2Script);

        System.out.println("[PASS] Test 44: Multi-space concurrency hardening (MS_PRIVATE /dev, loop detach, per-space sessions & PROOT_TMP_DIR)");
    }

    private static void testTerminalSelectionCopyPasteAndImeHardening() throws Exception {
        // 1. Combining marks & emoji variation selectors (U+FE0F) must NOT trap handle drag in computeValidCursorColumn
        String lineWithCombining = "ok \u26A0\uFE0F cafe\u0301 test \uD83D\uDC27 end";
        int pastEmoji = com.termux.view.textselection.TextSelectionCursorController.computeValidCursorColumn(
            lineWithCombining, 14, 80);
        check(pastEmoji == 14,
            "Handle drag past U+FE0F / combining accent must NOT snap backward, got col=" + pastEmoji);
        // Dragging onto trailing half of wide char 🐧 (after "ok ⚠ cafe test " -> col 15, wide cols 15..16) snaps cleanly
        int wideSnap = com.termux.view.textselection.TextSelectionCursorController.computeValidCursorColumn(
            "ab\uD83D\uDC27cd", 3, 80);
        check(wideSnap == 4, "Dragging onto second half of wide emoji at cols 2..3 must snap to col 4, got " + wideSnap);

        // 2. Initial long-press word expansion: blank space must NOT expand into adjacent words; words/URLs must expand cleanly
        int[] onSpace = com.termux.view.textselection.TextSelectionCursorController.computeInitialWordBounds(
            "echo https://debian.org  tail", 23, 80);
        check(onSpace[0] == 23 && onSpace[1] == 23,
            "Long-press on whitespace must NOT expand into adjacent words, got [" + onSpace[0] + "," + onSpace[1] + "]");
        int[] onUrl = com.termux.view.textselection.TextSelectionCursorController.computeInitialWordBounds(
            "echo https://debian.org  tail", 10, 80);
        check(onUrl[0] == 5 && onUrl[1] == 22,
            "Long-press on URL must expand to exact token [5,22], got [" + onUrl[0] + "," + onUrl[1] + "]");

        // 3. Multi-char selection ending on leading cell of a wide character (emoji/CJK) must include the wide character
        RecordingOutput out = new RecordingOutput();
        TerminalEmulator em = new TerminalEmulator(out, 20, 10, 10, 20, 100, new StubSessionClient());
        feed(em, "hi: \uD83D\uDC27");
        String selLeading = em.getSelectedText(0, 0, 4, 0);
        String selTrailing = em.getSelectedText(0, 0, 5, 0);
        check("hi: \uD83D\uDC27".equals(selLeading) && "hi: \uD83D\uDC27".equals(selTrailing),
            "Selection ending on leading half of wide char must include wide char, got: [" + selLeading + "] / [" + selTrailing + "]");

        // 4. Bracketed paste detection for multi-line / ESC IME commits (e.g. Gboard clipboard strip)
        check(!TerminalView.shouldUseBracketedPasteForImeText("a"), "Single char must not use bracketed paste");
        check(!TerminalView.shouldUseBracketedPasteForImeText("hello world"), "Single-line word must use normal IME commit");
        check(TerminalView.shouldUseBracketedPasteForImeText("echo 1\necho 2"),
            "Multi-line IME commit must route through bracketed paste");
        check(TerminalView.shouldUseBracketedPasteForImeText("safe\u001b[31m"),
            "ESC-bearing IME commit must route through paste sanitizer");

        // 5. Bracketed paste output check (DECSET 2004) + getTranscriptTextWithFullLinesJoined API
        feed(em, "\033[?2004h");
        out.drainAscii();
        em.paste("line1\nline2\u001b[31m");
        String pasted = out.drainAscii();
        check("\033[200~line1\rline2[31m\033[201~".equals(pasted),
            "Bracketed paste must sanitize ESC and wrap with 200~/201~, got: " + pasted.replace("\033", "<ESC>"));
        check(em.getTranscriptTextWithFullLinesJoined().contains("hi:"),
            "TerminalEmulator.getTranscriptTextWithFullLinesJoined must return screen/transcript text");

        // 6. Contract checks: forced stopTextSelectionMode(boolean), snapToBottomIfUnlocked, Ctrl+Shift+C/V, 64KB queue
        Method stopForce = TerminalView.class.getMethod("stopTextSelectionMode", boolean.class);
        Method snapBottom = TerminalView.class.getMethod("snapToBottomIfUnlocked");
        check(Modifier.isPublic(stopForce.getModifiers()) && Modifier.isPublic(snapBottom.getModifiers()),
            "TerminalView must expose stopTextSelectionMode(boolean) and snapToBottomIfUnlocked()");
        String tvSrc = new String(Files.readAllBytes(Paths.get("src/com/termux/view/TerminalView.java")), StandardCharsets.UTF_8);
        check(!tvSrc.contains("y - 40 + mSubRowOffsetPixels")
            && tvSrc.contains("KeyEvent.isModifierKey(keyCode)")
            && tvSrc.contains("leftLength == 0 && rightLength == 0"),
            "TerminalView must remove magic -40 Y offset, preserve selection on modifier keys, and handle empty deleteSurroundingText");
        String ctrlSrc = new String(Files.readAllBytes(Paths.get("src/com/termux/view/textselection/TextSelectionCursorController.java")), StandardCharsets.UTF_8);
        check(ctrlSrc.contains("topRow + visRows - 1") && ctrlSrc.contains("hide(boolean force)")
            && ctrlSrc.contains("mIsHiding"),
            "TextSelectionCursorController must auto-scroll at visRows-1 and support forced hide + onDestroyActionMode cleanup");
        String mainSrc = new String(Files.readAllBytes(Paths.get("src/com/debianchroot/term/MainActivity.java")), StandardCharsets.UTF_8);
        check(mainSrc.contains("KeyEvent.KEYCODE_C") && mainSrc.contains("KeyEvent.KEYCODE_V")
            && mainSrc.contains("CTX_COPY_VISIBLE") && mainSrc.contains("CTX_COPY_ALL"),
            "MainActivity must support Ctrl+Shift+C/V shortcuts and Copy visible/full history actions");

        System.out.println("[PASS] Test 45: Terminal selection handles, wide-char copy parity, Gboard bracketed paste, Ctrl+Shift+C/V & 64KB non-blocking paste");
    }

    private static String fetchText(String urlStr) throws Exception {
        Exception lastErr = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(25000);
            try (InputStream is = conn.getInputStream();
                 ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
                return new String(baos.toByteArray(), StandardCharsets.UTF_8);
            } catch (Exception e) {
                lastErr = e;
                if (attempt < 3) {
                    try { Thread.sleep(1000L * attempt); } catch (InterruptedException ignored) {}
                }
            } finally {
                conn.disconnect();
            }
        }
        throw lastErr != null ? lastErr : new java.io.IOException("Failed to fetch " + urlStr);
    }
}
