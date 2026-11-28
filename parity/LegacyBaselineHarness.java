import com.debianchroot.term.RfbClient;
import com.debianchroot.term.TarExtractor;
import com.termux.terminal.SixelDecoder;
import com.termux.terminal.SixelImage;

import org.tukaani.xz.LZMA2Options;
import org.tukaani.xz.XZOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Deterministic A/B parity & baseline benchmark harness for Phase 1 DebianTerm Java engines
 * (SixelDecoder, TarExtractor, RfbClient).
 */
public final class LegacyBaselineHarness {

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

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            throw new IllegalArgumentException("Usage: parity --seed <N> --workdir <dir> | bench --iters <K> --workdir <dir>");
        }
        String mode = args[0];
        if ("parity".equals(mode)) {
            long seed = 1L;
            String workdir = "/tmp/dt_parity_java";
            for (int i = 1; i < args.length; i++) {
                if ("--seed".equals(args[i]) && i + 1 < args.length) {
                    seed = Long.parseLong(args[++i]);
                } else if ("--workdir".equals(args[i]) && i + 1 < args.length) {
                    workdir = args[++i];
                }
            }
            runParitySeed(seed, Paths.get(workdir));
        } else if ("bench".equals(mode)) {
            int iters = 10;
            String workdir = "/tmp/dt_bench_java";
            for (int i = 1; i < args.length; i++) {
                if ("--iters".equals(args[i]) && i + 1 < args.length) {
                    iters = Integer.parseInt(args[++i]);
                } else if ("--workdir".equals(args[i]) && i + 1 < args.length) {
                    workdir = args[++i];
                }
            }
            runBenchmark(iters, Paths.get(workdir));
        } else if ("gen-fixture".equals(mode)) {
            String outPath = args[1];
            generateTarXzFixture(Paths.get(outPath));
        } else {
            throw new IllegalArgumentException("Unknown mode: " + mode);
        }
    }

    private static void runParitySeed(long seed, Path workdir) throws Exception {
        Files.createDirectories(workdir);
        String sixelRes = runSixelParity(seed, workdir);
        String tarRes = runTarParity(seed, workdir);
        String rfbRes = runRfbParity(seed, workdir);
        System.out.println("SEED=" + seed);
        System.out.println(sixelRes);
        System.out.println(tarRes);
        System.out.println(rfbRes);
    }

    private static String generateDeterministicSixelSeq(long seed, boolean[] outTransparent, int[] outDefaultBg) {
        SplitMix64 rng = new SplitMix64(seed ^ 0x5178E101L);
        boolean transparent = (seed & 1L) == 0L;
        int defaultBg = 0xFF000000 | (rng.nextInt(256) << 16) | (rng.nextInt(256) << 8) | rng.nextInt(256);
        outTransparent[0] = transparent;
        outDefaultBg[0] = defaultBg;

        StringBuilder sb = new StringBuilder();
        if (seed % 5 != 0) {
            int rw = 64 + rng.nextInt(192);
            int rh = 36 + rng.nextInt(144);
            sb.append("\"1;1;").append(rw).append(';').append(rh);
        }
        // Define 8 palette entries mixing RGB (pu=2) and VT340 HLS (pu=1)
        for (int idx = 0; idx < 8; idx++) {
            if ((idx + (int) seed) % 2 == 0) {
                int r = rng.nextInt(101);
                int g = rng.nextInt(101);
                int b = rng.nextInt(101);
                sb.append('#').append(idx).append(";2;").append(r).append(';').append(g).append(';').append(b);
            } else {
                int h = rng.nextInt(361);
                int l = rng.nextInt(101);
                int s = rng.nextInt(101);
                sb.append('#').append(idx).append(";1;").append(h).append(';').append(l).append(';').append(s);
            }
        }
        int bands = 4 + rng.nextInt(20);
        for (int b = 0; b < bands; b++) {
            int segs = 2 + rng.nextInt(5);
            for (int seg = 0; seg < segs; seg++) {
                int color = rng.nextInt(8);
                sb.append('#').append(color);
                int rep = 1 + rng.nextInt(32);
                if (rep > 1) {
                    sb.append('!').append(rep);
                }
                char sixelChar = (char) (0x3F + rng.nextInt(64));
                sb.append(sixelChar);
                if (rng.nextInt(6) == 0) {
                    sb.append('$');
                }
            }
            if (b + 1 < bands) {
                sb.append('-');
            }
        }
        return sb.toString();
    }

    private static String runSixelParity(long seed, Path workdir) throws Exception {
        boolean[] trans = new boolean[1];
        int[] bg = new int[1];
        String seq = generateDeterministicSixelSeq(seed, trans, bg);
        SixelDecoder dec = new SixelDecoder(trans[0], bg[0]);
        for (int i = 0; i < seq.length(); i++) {
            dec.feed(seq.charAt(i));
        }
        SixelImage img = dec.finish();
        if (img == null) {
            return "SIXEL=NULL";
        }
        byte[] raw = intsToBeBytes(img.pixels);
        Files.write(workdir.resolve("sixel_java.bin"), raw);
        return "SIXEL=" + img.widthPx + "x" + img.heightPx + ":" + sha256Hex(raw);
    }

    private static byte[] buildDeterministicTar(long seed) throws Exception {
        SplitMix64 rng = new SplitMix64(seed ^ 0x7A9E4721L);
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        writeTarEntry(tar, "sub/", '5', 0555, "", new byte[0]);
        int len1 = 128 + rng.nextInt(2048);
        byte[] data1 = deterministicBytes(rng, len1);
        writeTarEntry(tar, "sub/alpha.bin", '0', 0400, "", data1);
        writeTarEntry(tar, "sub/alpha_link", '2', 0777, "alpha.bin", new byte[0]);
        writeTarEntry(tar, "sub/alpha_hard", '1', 0644, "sub/alpha.bin", new byte[0]);

        String paxPath = "deep/pax_structure/with_many_characters_over_120_bytes_limit/"
            + "segment_seed_" + seed + "/payload_file.dat";
        String paxRec = formatPaxRecord("path", paxPath);
        writeTarEntry(tar, "PaxHeaders.0/payload", 'x', 0644, "", paxRec.getBytes(StandardCharsets.UTF_8));
        byte[] data2 = deterministicBytes(rng, 64 + rng.nextInt(512));
        writeTarEntry(tar, "placeholder", '0', 0644, "", data2);

        String gnuPath = "gnu_long_dir/very_long_subdirectory_name_exceeding_one_hundred_bytes_"
            + "to_exercise_type_L_header/entry_" + seed + ".txt";
        byte[] gnuNameBytes = (gnuPath + "\0").getBytes(StandardCharsets.UTF_8);
        writeTarEntry(tar, "././@LongLink", 'L', 0644, "", gnuNameBytes);
        byte[] data3 = deterministicBytes(rng, 32 + rng.nextInt(256));
        writeTarEntry(tar, "truncated_gnu", '0', 0640, "", data3);

        // Skipped dev entries + traversal attempt
        writeTarEntry(tar, "dev/", '5', 0755, "", new byte[0]);
        writeTarEntry(tar, "dev/null", '3', 0666, "", new byte[0]);
        writeTarEntry(tar, "dev/fake_reg", '0', 0644, "", "skip".getBytes(StandardCharsets.UTF_8));
        writeTarEntry(tar, "../evil_escape_" + seed + ".txt", '0', 0644, "", "evil".getBytes(StandardCharsets.UTF_8));

        tar.write(new byte[1024]);
        return tar.toByteArray();
    }

    private static String runTarParity(long seed, Path workdir) throws Exception {
        byte[] tarBytes = buildDeterministicTar(seed);
        Path destRoot = workdir.resolve("tar_java");
        TarExtractor.deleteRecursivelyNoFollow(destRoot.toFile());
        TarExtractor.extractTar(new ByteArrayInputStream(tarBytes), destRoot.toFile(), true, new AtomicBoolean(false), null);

        Path escaped = workdir.resolve("evil_escape_" + seed + ".txt");
        if (Files.exists(escaped, LinkOption.NOFOLLOW_LINKS)) {
            throw new AssertionError("Traversal file created: " + escaped);
        }

        List<String> entries = new ArrayList<>();
        Files.walkFileTree(destRoot, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(destRoot)) {
                    String rel = destRoot.relativize(dir).toString().replace('\\', '/');
                    entries.add("DIR:" + rel + ":w=" + Files.isWritable(dir));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String rel = destRoot.relativize(file).toString().replace('\\', '/');
                if (Files.isSymbolicLink(file)) {
                    String target = Files.readSymbolicLink(file).toString().replace('\\', '/');
                    entries.add("SYM:" + rel + "->" + target);
                } else {
                    byte[] bytes = Files.readAllBytes(file);
                    try {
                        entries.add("FILE:" + rel + ":len=" + bytes.length + ":rw="
                            + (Files.isReadable(file) && Files.isWritable(file)) + ":" + sha256Hex(bytes));
                    } catch (Exception e) {
                        throw new IOException(e);
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(entries);
        String joined = String.join("|", entries);
        return "TAR=" + entries.size() + ":" + sha256Hex(joined.getBytes(StandardCharsets.UTF_8));
    }

    private static String runRfbParity(long seed, Path workdir) throws Exception {
        SplitMix64 rng = new SplitMix64(seed ^ 0x9FB38001L);
        final boolean useVncAuth = (seed % 2L) != 0L;
        final String password = useVncAuth ? ("pw" + seed) : "";
        final byte[] challenge = deterministicBytes(rng, 16);
        final int initW = 64 + rng.nextInt(65);
        final int initH = 48 + rng.nextInt(49);
        final boolean doResize = (seed % 3L) == 0L;
        final int resizeW = initW + 16;
        final int resizeH = initH + 8;
        final String desktopName = "TermSeed-" + seed;

        final int raw1X = 0, raw1Y = 0, raw1W = 24, raw1H = 16;
        final byte[] raw1Bytes = deterministicBytes(rng, raw1W * raw1H * 4);
        final int zlib1X = 24, zlib1Y = 0, zlib1W = 32, zlib1H = 24;
        final byte[] zlib1Bytes = deterministicBytes(rng, zlib1W * zlib1H * 4);
        final int copySrcX = 0, copySrcY = 0, copyDstX = 12, copyDstY = 8, copyW = 24, copyH = 16;
        final byte[] zlib2Bytes = doResize ? deterministicBytes(rng, resizeW * resizeH * 4) : new byte[0];
        final String expectedCut = "cut-" + seed + ":done";

        final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = ss.getLocalPort();
        final AtomicReference<String> serverErr = new AtomicReference<>();

        Thread server = new Thread(() -> {
            try (Socket s = ss.accept()) {
                DataInputStream dis = new DataInputStream(s.getInputStream());
                DataOutputStream dos = new DataOutputStream(s.getOutputStream());

                dos.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
                dos.flush();
                byte[] cver = new byte[12];
                dis.readFully(cver);

                if (useVncAuth) {
                    dos.writeByte(1);
                    dos.writeByte(2); // VNCAuth
                    dos.flush();
                    int chosen = dis.readUnsignedByte();
                    if (chosen != 2) throw new IllegalStateException("Expected VNCAuth");
                    dos.write(challenge);
                    dos.flush();
                    byte[] resp = new byte[16];
                    dis.readFully(resp);
                    byte[] expectedResp = encryptVncAuth(password, challenge);
                    if (!Arrays.equals(resp, expectedResp)) {
                        dos.writeInt(1);
                        dos.flush();
                        throw new IllegalStateException("VNCAuth mismatch");
                    }
                } else {
                    dos.writeByte(1);
                    dos.writeByte(1); // None
                    dos.flush();
                    dis.readUnsignedByte();
                }
                dos.writeInt(0); // SecurityResult OK
                dos.flush();

                dis.readUnsignedByte(); // ClientInit shared
                dos.writeShort(initW);
                dos.writeShort(initH);
                dos.write(new byte[16]);
                byte[] dname = desktopName.getBytes(StandardCharsets.UTF_8);
                dos.writeInt(dname.length);
                dos.write(dname);
                dos.flush();

                // Read SetPixelFormat (20), SetEncodings (4 + 4*n), FramebufferUpdateRequest (10)
                dis.readFully(new byte[20]);
                dis.readUnsignedByte();
                dis.readUnsignedByte();
                int nEnc = dis.readUnsignedShort();
                dis.readFully(new byte[nEnc * 4]);
                dis.readFully(new byte[10]);

                Deflater def = new Deflater();
                try {
                    byte[] compBuf = new byte[zlib1Bytes.length * 2 + 128];
                    def.setInput(zlib1Bytes);
                    int compLen1 = def.deflate(compBuf, 0, compBuf.length, Deflater.SYNC_FLUSH);

                    dos.writeByte(0); // FramebufferUpdate
                    dos.writeByte(0);
                    dos.writeShort(doResize ? 4 : 3);

                    // Rect 1: Raw
                    dos.writeShort(raw1X); dos.writeShort(raw1Y); dos.writeShort(raw1W); dos.writeShort(raw1H);
                    dos.writeInt(RfbClient.ENCODING_RAW);
                    dos.write(raw1Bytes);

                    // Rect 2: Zlib
                    dos.writeShort(zlib1X); dos.writeShort(zlib1Y); dos.writeShort(zlib1W); dos.writeShort(zlib1H);
                    dos.writeInt(RfbClient.ENCODING_ZLIB);
                    dos.writeInt(compLen1);
                    dos.write(compBuf, 0, compLen1);

                    // Rect 3: CopyRect
                    dos.writeShort(copyDstX); dos.writeShort(copyDstY); dos.writeShort(copyW); dos.writeShort(copyH);
                    dos.writeInt(RfbClient.ENCODING_COPYRECT);
                    dos.writeShort(copySrcX); dos.writeShort(copySrcY);

                    if (doResize) {
                        dos.writeShort(0); dos.writeShort(0); dos.writeShort(resizeW); dos.writeShort(resizeH);
                        dos.writeInt(RfbClient.ENCODING_DESKTOP_SIZE);
                        dos.flush();

                        // Wait for client's post-resize FramebufferUpdateRequest
                        byte[] fbur = new byte[10];
                        dis.readFully(fbur);

                        byte[] compBuf2 = new byte[zlib2Bytes.length * 2 + 128];
                        def.setInput(zlib2Bytes);
                        int compLen2 = def.deflate(compBuf2, 0, compBuf2.length, Deflater.SYNC_FLUSH);
                        dos.writeByte(0);
                        dos.writeByte(0);
                        dos.writeShort(1);
                        dos.writeShort(0); dos.writeShort(0); dos.writeShort(resizeW); dos.writeShort(resizeH);
                        dos.writeInt(RfbClient.ENCODING_ZLIB);
                        dos.writeInt(compLen2);
                        dos.write(compBuf2, 0, compLen2);
                    }
                    // Send ServerCutText sentinel
                    byte[] cutBytes = expectedCut.getBytes(StandardCharsets.ISO_8859_1);
                    dos.writeByte(3);
                    dos.write(new byte[3]);
                    dos.writeInt(cutBytes.length);
                    dos.write(cutBytes);
                    dos.flush();

                    // Keep socket open briefly to absorb client incremental FBUR
                    Thread.sleep(50);
                } finally {
                    def.end();
                }
            } catch (Throwable t) {
                serverErr.set(t.toString());
            } finally {
                try { ss.close(); } catch (IOException ignored) {}
            }
        });
        server.setDaemon(true);
        server.start();

        final CountDownLatch doneLatch = new CountDownLatch(1);
        final AtomicReference<int[]> finalPixels = new AtomicReference<>();
        final AtomicInteger finalW = new AtomicInteger();
        final AtomicInteger finalH = new AtomicInteger();
        final AtomicReference<String> gotName = new AtomicReference<>("");
        final AtomicReference<String> gotCut = new AtomicReference<>("");

        RfbClient client = new RfbClient();
        try {
            client.connectWithRetry("127.0.0.1", port, password, 5, 20L, new RfbClient.FrameListener() {
                @Override
                public void onConnected(int width, int height, String dName) {
                    gotName.set(dName);
                    finalW.set(width);
                    finalH.set(height);
                }

                @Override
                public void onFramebufferResize(int width, int height) {
                    finalW.set(width);
                    finalH.set(height);
                }

                @Override
                public void onFrameUpdated(int[] pixels, int width, int height, int x, int y, int w, int h) {
                    finalW.set(width);
                    finalH.set(height);
                    finalPixels.set(pixels.clone());
                }

                @Override
                public void onServerCutText(String text) {
                    gotCut.set(text);
                    if (expectedCut.equals(text)) {
                        doneLatch.countDown();
                    }
                }

                @Override
                public void onDisconnected(String reason) {}
            });
            if (!doneLatch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("RFB parity timeout; serverErr=" + serverErr.get());
            }
            if (serverErr.get() != null) {
                throw new IllegalStateException("RFB server error: " + serverErr.get());
            }
            byte[] pxBytes = intsToBeBytes(finalPixels.get());
            Files.write(workdir.resolve("rfb_java.bin"), pxBytes);
            return "RFB=" + finalW.get() + "x" + finalH.get() + ":" + gotName.get() + ":" + gotCut.get() + ":" + sha256Hex(pxBytes);
        } finally {
            client.disconnect();
            ss.close();
        }
    }

    private static byte[] encryptVncAuth(String password, byte[] challenge) throws Exception {
        byte[] key = new byte[8];
        byte[] pwBytes = password.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = 0; i < 8; i++) {
            int raw = i < pwBytes.length ? (pwBytes[i] & 0xff) : 0;
            key[i] = (byte) (Integer.reverse(raw) >>> 24);
        }
        Cipher cipher = Cipher.getInstance("DES/ECB/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "DES"));
        return cipher.doFinal(challenge);
    }

    private static void generateTarXzFixture(Path outPath) throws Exception {
        Files.createDirectories(outPath.getParent());
        SplitMix64 rng = new SplitMix64(42L);
        ByteArrayOutputStream tar = new ByteArrayOutputStream();
        writeTarEntry(tar, "usr/", '5', 0755, "", new byte[0]);
        writeTarEntry(tar, "usr/bin/", '5', 0755, "", new byte[0]);
        writeTarEntry(tar, "usr/share/", '5', 0755, "", new byte[0]);
        for (int i = 0; i < 120; i++) {
            int size = 2048 + rng.nextInt(8192);
            byte[] payload = deterministicBytes(rng, size);
            String name = "usr/share/pkg_" + (i / 10) + "/item_" + i + ".dat";
            writeTarEntry(tar, name, '0', 0644, "", payload);
            if (i % 15 == 0) {
                writeTarEntry(tar, "usr/bin/link_" + i, '2', 0777, "../share/pkg_" + (i / 10) + "/item_" + i + ".dat", new byte[0]);
            }
            if (i % 20 == 1) {
                String paxLong = "usr/share/long_pax_namespace_over_120_chars_directory_tree/"
                    + "sub_component_for_real_workload_benchmark/entry_" + i + ".bin";
                writeTarEntry(tar, "PaxHeaders.0/e" + i, 'x', 0644, "", formatPaxRecord("path", paxLong).getBytes(StandardCharsets.UTF_8));
                writeTarEntry(tar, "pax_tmp_" + i, '0', 0644, "", deterministicBytes(rng, 1024));
            }
        }
        tar.write(new byte[1024]);
        byte[] rawTar = tar.toByteArray();
        try (OutputStream fos = new FileOutputStream(outPath.toFile());
             XZOutputStream xzOut = new XZOutputStream(fos, new LZMA2Options(3))) {
            xzOut.write(rawTar);
        }
        System.out.println("FIXTURE_TAR_BYTES=" + rawTar.length + " XZ_BYTES=" + Files.size(outPath));
    }

    private static void runBenchmark(int iters, Path workdir) throws Exception {
        Files.createDirectories(workdir);
        Path fixtureXz = workdir.resolve("bench_fixture.tar.xz");
        if (!Files.exists(fixtureXz)) {
            generateTarXzFixture(fixtureXz);
        }

        // Build benchmark Sixel input (640x360 rich sequence)
        StringBuilder sixelSb = new StringBuilder("\"1;1;640;360");
        for (int c = 0; c < 16; c++) {
            sixelSb.append('#').append(c).append(";2;")
                .append((c * 7) % 101).append(';').append((c * 13) % 101).append(';').append((c * 19) % 101);
        }
        for (int band = 0; band < 60; band++) {
            for (int seg = 0; seg < 10; seg++) {
                sixelSb.append('#').append((band + seg) % 16).append("!64").append((char) (0x3F + ((band * 7 + seg) % 64)));
            }
            if (band + 1 < 60) sixelSb.append('-');
        }
        String sixelBenchSeq = sixelSb.toString();

        // Build deterministic 1280x720 RFB BGRX source payload (~3.68 MB) across 4 persistent Zlib frames
        SplitMix64 rng = new SplitMix64(999L);
        final int rfbFrames = 4;
        byte[][] rfbZlibFrames = new byte[rfbFrames][];
        Deflater def = new Deflater(Deflater.BEST_SPEED);
        try {
            byte[] rfbFrameRaw = deterministicBytes(rng, 1280 * 720 * 4);
            byte[] rfbZlibBuf = new byte[rfbFrameRaw.length + 4096];
            for (int f = 0; f < rfbFrames; f++) {
                // Slightly perturb a byte each frame so each frame carries fresh deflate data
                rfbFrameRaw[f * 1024] ^= (byte) (f + 1);
                def.setInput(rfbFrameRaw);
                int len = def.deflate(rfbZlibBuf, 0, rfbZlibBuf.length, Deflater.SYNC_FLUSH);
                rfbZlibFrames[f] = Arrays.copyOf(rfbZlibBuf, len);
            }
        } finally {
            def.end();
        }

        // Warmup 1 iteration
        runBenchOneIter(sixelBenchSeq, fixtureXz, workdir.resolve("tar_bench"), rfbZlibFrames, 1280, 720);

        long t0 = System.nanoTime();
        long sink = 0L;
        for (int i = 0; i < iters; i++) {
            sink ^= runBenchOneIter(sixelBenchSeq, fixtureXz, workdir.resolve("tar_bench"), rfbZlibFrames, 1280, 720);
        }
        long elapsedNs = System.nanoTime() - t0;
        double ms = elapsedNs / 1_000_000.0;
        System.out.printf(java.util.Locale.ROOT, "JAVA_BENCH_MS=%.2f SINK=%d%n", ms, sink);
    }

    private static long runBenchOneIter(
        String sixelSeq,
        Path fixtureXz,
        Path tarOut,
        byte[][] rfbZlibFrames,
        int rfbW,
        int rfbH
    ) throws Exception {
        long sink = 0L;
        // 1) 15 Sixel decodes (640x360)
        for (int k = 0; k < 15; k++) {
            SixelDecoder dec = new SixelDecoder(k % 2 == 0, 0xFF101010);
            for (int i = 0; i < sixelSeq.length(); i++) {
                dec.feed(sixelSeq.charAt(i));
            }
            SixelImage img = dec.finish();
            if (img != null && img.pixels.length > 0) {
                sink ^= img.pixels[0];
            }
        }

        // 2) 2 full .tar.xz extractions + cleanup
        for (int k = 0; k < 2; k++) {
            TarExtractor.deleteRecursivelyNoFollow(tarOut.toFile());
            TarExtractor.extractTarXz(fixtureXz.toFile(), tarOut.toFile(), true, new AtomicBoolean(false), null);
            sink ^= Files.exists(tarOut.resolve("usr/share/pkg_0/item_0.dat")) ? 1L : 0L;
        }
        TarExtractor.deleteRecursivelyNoFollow(tarOut.toFile());

        // 3) 4 RFB Zlib+BGRX+CopyRect frame decodes over loopback using RfbClient
        sink ^= runRfbBenchLoopback(rfbZlibFrames, rfbW, rfbH);
        return sink;
    }

    private static long runRfbBenchLoopback(byte[][] zlibFrames, int w, int h) throws Exception {
        final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = ss.getLocalPort();
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicInteger lastPixel = new AtomicInteger();
        final AtomicReference<String> srvErr = new AtomicReference<>();

        Thread srv = new Thread(() -> {
            try (Socket s = ss.accept()) {
                DataInputStream dis = new DataInputStream(s.getInputStream());
                DataOutputStream dos = new DataOutputStream(s.getOutputStream());
                dos.write("RFB 003.008\n".getBytes(StandardCharsets.US_ASCII));
                dos.flush();
                dis.readFully(new byte[12]);
                dos.writeByte(1); dos.writeByte(1); dos.flush();
                dis.readUnsignedByte();
                dos.writeInt(0); dos.flush();
                dis.readUnsignedByte();
                dos.writeShort(w); dos.writeShort(h);
                dos.write(new byte[16]);
                dos.writeInt(4); dos.write("Demo".getBytes(StandardCharsets.UTF_8));
                dos.flush();

                dis.readFully(new byte[20]);
                dis.readUnsignedByte(); dis.readUnsignedByte();
                int ne = dis.readUnsignedShort();
                dis.readFully(new byte[ne * 4]);
                dis.readFully(new byte[10]);

                for (int f = 0; f < zlibFrames.length; f++) {
                    byte[] z = zlibFrames[f];
                    dos.writeByte(0); dos.writeByte(0); dos.writeShort(2);
                    dos.writeShort(0); dos.writeShort(0); dos.writeShort(w); dos.writeShort(h);
                    dos.writeInt(RfbClient.ENCODING_ZLIB);
                    dos.writeInt(z.length);
                    dos.write(z);
                    // CopyRect half screen
                    dos.writeShort(w / 2); dos.writeShort(0); dos.writeShort(w / 2); dos.writeShort(h);
                    dos.writeInt(RfbClient.ENCODING_COPYRECT);
                    dos.writeShort(0); dos.writeShort(0);
                    dos.flush();
                    if (f + 1 < zlibFrames.length) {
                        dis.readFully(new byte[10]); // wait for next FBUR
                    }
                }
                byte[] doneMsg = "bench-done".getBytes(StandardCharsets.ISO_8859_1);
                dos.writeByte(3); dos.write(new byte[3]); dos.writeInt(doneMsg.length); dos.write(doneMsg);
                dos.flush();
                Thread.sleep(20);
            } catch (Throwable t) {
                srvErr.set(t.toString());
            } finally {
                try { ss.close(); } catch (IOException ignored) {}
            }
        });
        srv.setDaemon(true);
        srv.start();

        RfbClient client = new RfbClient();
        try {
            client.connectWithRetry("127.0.0.1", port, "", 3, 10L, new RfbClient.FrameListener() {
                @Override public void onConnected(int width, int height, String dName) {}
                @Override public void onFramebufferResize(int width, int height) {}
                @Override public void onFrameUpdated(int[] pixels, int width, int height, int x, int y, int rw, int rh) {
                    lastPixel.set(pixels[0]);
                }
                @Override public void onServerCutText(String text) {
                    if ("bench-done".equals(text)) done.countDown();
                }
                @Override public void onDisconnected(String reason) {}
            });
            if (!done.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("RFB bench timeout; srvErr=" + srvErr.get());
            }
            if (srvErr.get() != null) {
                throw new IllegalStateException("RFB bench server error: " + srvErr.get());
            }
            return lastPixel.get();
        } finally {
            client.disconnect();
            ss.close();
        }
    }

    private static byte[] deterministicBytes(SplitMix64 rng, int len) {
        byte[] out = new byte[len];
        int i = 0;
        while (i < len) {
            long v = rng.nextLong();
            for (int k = 0; k < 8 && i < len; k++) {
                out[i++] = (byte) ((v >>> (56 - k * 8)) & 0xff);
            }
        }
        return out;
    }

    private static byte[] intsToBeBytes(int[] vals) {
        byte[] out = new byte[vals.length * 4];
        for (int i = 0; i < vals.length; i++) {
            int v = vals[i];
            out[i * 4] = (byte) ((v >>> 24) & 0xff);
            out[i * 4 + 1] = (byte) ((v >>> 16) & 0xff);
            out[i * 4 + 2] = (byte) ((v >>> 8) & 0xff);
            out[i * 4 + 3] = (byte) (v & 0xff);
        }
        return out;
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(data);
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) {
            sb.append(Character.forDigit((b >>> 4) & 0xf, 16));
            sb.append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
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
    ) throws IOException {
        byte[] hdr = new byte[512];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nameBytes, 0, hdr, 0, Math.min(nameBytes.length, 100));
        writeOctal(hdr, 100, 8, mode);
        writeOctal(hdr, 108, 8, 0);
        writeOctal(hdr, 116, 8, 0);
        writeOctal(hdr, 124, 12, data.length);
        writeOctal(hdr, 136, 12, 1700000000L);
        Arrays.fill(hdr, 148, 156, (byte) ' ');
        hdr[156] = (byte) typeFlag;
        byte[] linkBytes = linkName.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(linkBytes, 0, hdr, 157, Math.min(linkBytes.length, 100));
        byte[] ustar = "ustar\0".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(ustar, 0, hdr, 257, 6);
        hdr[263] = '0';
        hdr[264] = '0';

        int sum = 0;
        for (byte b : hdr) sum += (b & 0xff);
        String chk = String.format("%06o\0 ", sum);
        System.arraycopy(chk.getBytes(StandardCharsets.US_ASCII), 0, hdr, 148, 8);
        out.write(hdr);
        if (data.length > 0) {
            out.write(data);
            int rem = data.length % 512;
            if (rem != 0) {
                out.write(new byte[512 - rem]);
            }
        }
    }

    private static void writeOctal(byte[] hdr, int off, int len, long value) {
        String s = String.format("%0" + (len - 1) + "o", value);
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, hdr, off, Math.min(b.length, len - 1));
        hdr[off + len - 1] = 0;
    }
}
