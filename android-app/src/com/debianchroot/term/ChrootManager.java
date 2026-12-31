package com.debianchroot.term;

import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Manages root execution, chroot inspection, entry script generation, and unmounting.
 */
public final class ChrootManager {

    private static final String[] SU_CANDIDATES = {
        "/debug_ramdisk/su",
        "/product/bin/su",
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/vendor/bin/su",
        "/system_ext/bin/su",
        "/odm/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su"
    };

    public static final long ROOT_STATUS_CACHE_TTL_MS = 60_000L;
    public static final long ROOT_NEG_CACHE_TTL_MS = 3_000L;

    private static final Object sSuCacheLock = new Object();
    private static volatile String sCachedWorkingSuPath = null;
    private static volatile String sCachedSuVersion = "";
    private static volatile Boolean sCachedMountMasterSupported = null;
    private static volatile ChrootStatus sCachedStatus = null;
    private static volatile String sCachedStatusKey = null;
    private static volatile long sCachedStatusAtMs = 0L;
    private static volatile String sRuntimeHelperPath = "";

    public static void setRuntimeHelperPath(String path) {
        sRuntimeHelperPath = (path != null) ? path.trim() : "";
    }

    public static String getRuntimeHelperPath() {
        String p = sRuntimeHelperPath;
        if (p != null && !p.isEmpty()) {
            File f = new File(p);
            if (f.isFile() && f.canExecute()) {
                return p;
            }
        }
        return "";
    }

    public static final class ChrootProcessInfo {
        public final int pid;
        public final int ppid;
        public final long rssKb;
        public final String state;
        public final String role;
        public final String comm;
        public final String cmdline;

        public ChrootProcessInfo(int pid, int ppid, long rssKb, String state, String role, String comm, String cmdline) {
            this.pid = pid;
            this.ppid = ppid;
            this.rssKb = Math.max(0L, rssKb);
            this.state = state != null ? state : "?";
            this.role = role != null ? role : "active";
            this.comm = comm != null ? comm : "?";
            this.cmdline = cmdline != null ? cmdline : this.comm;
        }
    }

    public static final class ProcessListResult {
        public final List<ChrootProcessInfo> processes = new ArrayList<>();
        public int orphanCount;
        public long totalRssKb;
        public int mountNamespaceCount;
        public boolean usedNativeRuntime;
    }

    public static String formatMemoryKb(long kb) {
        if (kb <= 0L) return "";
        if (kb >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f GB", kb / (1024.0 * 1024.0));
        }
        if (kb >= 1024L) {
            return (kb / 1024L) + " MB";
        }
        return kb + " KB";
    }

    public static final class ExecResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public ExecResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout != null ? stdout : "";
            this.stderr = stderr != null ? stderr : "";
        }

        public boolean isOk() {
            return exitCode == 0;
        }
    }

    public static final class ChrootStatus {
        public boolean hasRoot;
        public String suPath = "su";
        public String suVersion = "";
        public boolean rootfsExists;
        public String debianPrettyName = "";
        public boolean entryScriptExists;
        public final List<String> activeMounts = new ArrayList<>();
        public String rootfsSizeSummary = "";
        public boolean rootXfceInstalled;
        public boolean rootLxdeInstalled;
        public boolean rootVncServerInstalled;
        public boolean rootDesktopProbed;
        public String phantomMonitorFlag = "";
        public String phantomDeviceConfigMax = "";
        public String phantomActivityConstants = "";
        public boolean phantomProbed;
        public int activeProcessCount;
        public int orphanProcessCount;
        public int mountNamespaceCount;
        public long memoryRssKb;
        public String lastProbeError = "";

        public ChrootStatus copy() {
            ChrootStatus c = new ChrootStatus();
            c.hasRoot = this.hasRoot;
            c.suPath = this.suPath;
            c.suVersion = this.suVersion;
            c.rootfsExists = this.rootfsExists;
            c.debianPrettyName = this.debianPrettyName;
            c.entryScriptExists = this.entryScriptExists;
            c.activeMounts.addAll(this.activeMounts);
            c.rootfsSizeSummary = this.rootfsSizeSummary;
            c.rootXfceInstalled = this.rootXfceInstalled;
            c.rootLxdeInstalled = this.rootLxdeInstalled;
            c.rootVncServerInstalled = this.rootVncServerInstalled;
            c.rootDesktopProbed = this.rootDesktopProbed;
            c.phantomMonitorFlag = this.phantomMonitorFlag;
            c.phantomDeviceConfigMax = this.phantomDeviceConfigMax;
            c.phantomActivityConstants = this.phantomActivityConstants;
            c.phantomProbed = this.phantomProbed;
            c.activeProcessCount = this.activeProcessCount;
            c.orphanProcessCount = this.orphanProcessCount;
            c.mountNamespaceCount = this.mountNamespaceCount;
            c.memoryRssKb = this.memoryRssKb;
            c.lastProbeError = this.lastProbeError;
            return c;
        }
    }

    private ChrootManager() {}

    public static void invalidateStatusCache() {
        synchronized (sSuCacheLock) {
            sCachedStatus = null;
            sCachedStatusKey = null;
            sCachedStatusAtMs = 0L;
        }
    }

    public static void clearSuCache() {
        synchronized (sSuCacheLock) {
            sCachedWorkingSuPath = null;
            sCachedSuVersion = "";
            sCachedMountMasterSupported = null;
            sCachedStatus = null;
            sCachedStatusKey = null;
            sCachedStatusAtMs = 0L;
        }
    }

    public static boolean isMountMasterSupported() {
        return Boolean.TRUE.equals(sCachedMountMasterSupported);
    }

    public static String getCachedDebianPrettyName() {
        ChrootStatus st = sCachedStatus;
        return (st != null && st.debianPrettyName != null) ? st.debianPrettyName : "";
    }

    private static List<String> buildSuCandidateList(String preferredFirst) {
        return buildSuCandidateList(preferredFirst, System.getenv("PATH"));
    }

    public static List<String> buildSuCandidateList(String preferredFirst, String pathEnv) {
        List<String> list = new ArrayList<>();
        Set<String> seenRaw = new HashSet<>();
        Set<String> seenCanonical = new HashSet<>();

        if (preferredFirst != null && !preferredFirst.isEmpty()) {
            addCandidateIfNew(preferredFirst, list, seenRaw, seenCanonical);
        }
        for (String c : SU_CANDIDATES) {
            addCandidateIfNew(c, list, seenRaw, seenCanonical);
        }

        String fullPath = "/debug_ramdisk:/product/bin:/sbin:/system/bin:/system/xbin:/vendor/bin:/data/adb/ksu/bin:/data/adb/ap/bin"
            + (pathEnv != null && !pathEnv.isEmpty() ? ":" + pathEnv : "");
        boolean foundAnyOnPath = false;
        for (String dir : fullPath.split(":")) {
            if (dir == null || dir.trim().isEmpty()) continue;
            File f = new File(dir.trim(), "su");
            if (f.exists()) {
                foundAnyOnPath = true;
                addCandidateIfNew(f.getAbsolutePath(), list, seenRaw, seenCanonical);
            }
        }
        if (!foundAnyOnPath && seenCanonical.isEmpty()) {
            addCandidateIfNew("su", list, seenRaw, seenCanonical);
        }
        return list;
    }

    private static void addCandidateIfNew(
        String candidate,
        List<String> list,
        Set<String> seenRaw,
        Set<String> seenCanonical
    ) {
        if (candidate == null || candidate.isEmpty() || !seenRaw.add(candidate)) {
            return;
        }
        if (candidate.startsWith("/")) {
            File f = new File(candidate);
            if (f.exists()) {
                try {
                    String canon = f.getCanonicalPath();
                    if (!seenCanonical.add(canon)) {
                        return;
                    }
                } catch (IOException ignored) {
                }
            }
        }
        list.add(candidate);
    }

    public static String detectSuPath() {
        for (String candidate : SU_CANDIDATES) {
            File f = new File(candidate);
            if (f.exists() && f.canExecute()) {
                return candidate;
            }
        }
        return "su";
    }

    public static String resolveWorkingSuPath() {
        String cached = sCachedWorkingSuPath;
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        for (String candidate : buildSuCandidateList(null)) {
            if (testSuBinary(candidate)) {
                sCachedWorkingSuPath = candidate;
                return candidate;
            }
        }
        return detectSuPath();
    }

    private static boolean testSuBinary(String suBin) {
        ExecResult mmRes = execWithBinaryRaw(suBin, true, "id -u", 6);
        if (mmRes.exitCode == 0 && mmRes.stdout.trim().equals("0")) {
            sCachedMountMasterSupported = Boolean.TRUE;
            return true;
        }
        ExecResult res = execWithBinaryRaw(suBin, false, "id -u", 6);
        if (res.exitCode == 0 && res.stdout.trim().equals("0")) {
            sCachedMountMasterSupported = Boolean.FALSE;
            return true;
        }
        return false;
    }

    /**
     * Builds a shell invocation for {@code su} that consistently enters the global mount namespace
     * ({@code -mm}) whenever supported by the active root manager (Magisk, KernelSU, APatch),
     * preventing per-app mount namespace fragmentation across sessions and app restarts.
     */
    public static String buildSuShellCommand(String suBin, boolean preferMountMaster, String rootCmd) {
        boolean useMm = preferMountMaster && Boolean.TRUE.equals(sCachedMountMasterSupported);
        return buildSuShellCommand(suBin, useMm, rootCmd, true);
    }

    public static String buildSuShellCommand(
        String suBin,
        boolean useMountMaster,
        String rootCmd,
        boolean execPrefix
    ) {
        String safeSu = (suBin == null || suBin.trim().isEmpty()) ? "su" : suBin.trim();
        StringBuilder sb = new StringBuilder();
        if (execPrefix) {
            sb.append("exec ");
        }
        sb.append(shellQuote(safeSu));
        if (useMountMaster) {
            sb.append(" -mm");
        }
        if (rootCmd != null) {
            sb.append(" -c ").append(shellQuote(rootCmd));
        }
        return sb.toString();
    }

    public static ExecResult execSu(String cmd, int timeoutSec) {
        return execSu(cmd, timeoutSec, false);
    }

    public static ExecResult execSu(String cmd, int timeoutSec, boolean mountMaster) {
        String suBin = resolveWorkingSuPath();
        ExecResult res = execWithBinary(suBin, mountMaster, cmd, timeoutSec);
        if (res.exitCode == -1 && sCachedWorkingSuPath != null) {
            sCachedWorkingSuPath = null;
            sCachedMountMasterSupported = null;
            String retryBin = resolveWorkingSuPath();
            if (!retryBin.equals(suBin)) {
                return execWithBinary(retryBin, mountMaster, cmd, timeoutSec);
            }
        }
        return res;
    }

    private static ProcessBuilder createProcessBuilder(List<String> args) {
        ProcessBuilder pb = new ProcessBuilder(args);
        java.util.Map<String, String> env = pb.environment();
        String currentPath = env.get("PATH");
        String extendedPath = "/debug_ramdisk:/product/bin:/sbin:/system/bin:/system/xbin:/vendor/bin:/data/adb/ksu/bin:/data/adb/ap/bin"
            + (currentPath != null ? ":" + currentPath : "");
        env.put("PATH", extendedPath);
        return pb;
    }

    private static ExecResult execWithBinaryRaw(String suBin, boolean mountMaster, String cmd, int timeoutSec) {
        List<String> args = new ArrayList<>();
        args.add(suBin);
        if (mountMaster) {
            args.add("-mm");
        }
        args.add("-c");
        args.add(cmd);

        try {
            Process process = createProcessBuilder(args).start();
            return waitAndCollect(process, null, timeoutSec);
        } catch (IOException e) {
            return new ExecResult(-1, "", e.getMessage());
        }
    }

    public static ExecResult execWithBinary(String suBin, boolean mountMaster, String cmd, int timeoutSec) {
        if (!mountMaster || Boolean.FALSE.equals(sCachedMountMasterSupported)) {
            return execWithBinaryRaw(suBin, false, cmd, timeoutSec);
        }
        ExecResult res = execWithBinaryRaw(suBin, true, cmd, timeoutSec);
        if (res.isOk()) {
            sCachedMountMasterSupported = Boolean.TRUE;
            return res;
        }
        // Only fall back without -mm if -mm itself is not supported; never blindly re-run a failing
        // command when -mm is already proven working.
        if (sCachedMountMasterSupported == null) {
            ExecResult probe = execWithBinaryRaw(suBin, true, "id -u", 5);
            if (probe.exitCode == 0 && probe.stdout.trim().equals("0")) {
                sCachedMountMasterSupported = Boolean.TRUE;
                return res;
            }
            sCachedMountMasterSupported = Boolean.FALSE;
            return execWithBinaryRaw(suBin, false, cmd, timeoutSec);
        }
        return res;
    }

    public static ExecResult execSuWithStdin(String suBin, String cmd, byte[] stdinBytes, int timeoutSec) {
        List<String> args = new ArrayList<>();
        args.add(suBin);
        args.add("-c");
        args.add(cmd);

        try {
            Process process = createProcessBuilder(args).start();
            return waitAndCollect(process, stdinBytes, timeoutSec);
        } catch (IOException e) {
            return new ExecResult(-1, "", e.getMessage());
        }
    }

    private static ExecResult waitAndCollect(final Process process, final byte[] stdinBytes, int timeoutSec) {
        final ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();

        Thread outThread = startDrainThread(process.getInputStream(), outBuf);
        Thread errThread = startDrainThread(process.getErrorStream(), errBuf);

        if (stdinBytes != null) {
            try (OutputStream os = process.getOutputStream()) {
                os.write(stdinBytes);
                os.flush();
            } catch (IOException ignored) {
            }
        } else {
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
            }
        }

        final AtomicBoolean timedOut = new AtomicBoolean(false);
        Thread watchdog = null;
        if (timeoutSec > 0) {
            final long deadlineMs = timeoutSec * 1000L;
            watchdog = new Thread(() -> {
                try {
                    Thread.sleep(deadlineMs);
                    timedOut.set(true);
                    process.destroy();
                    Thread.sleep(250);
                    process.destroyForcibly();
                } catch (InterruptedException ignored) {
                }
            }, "su-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
        }

        int exitCode = -1;
        try {
            exitCode = process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        } finally {
            if (watchdog != null) {
                watchdog.interrupt();
            }
        }

        try {
            outThread.join(1500);
            errThread.join(1500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        String stdout = new String(outBuf.toByteArray(), StandardCharsets.UTF_8);
        String stderr = new String(errBuf.toByteArray(), StandardCharsets.UTF_8);
        if (timedOut.get()) {
            exitCode = 124;
            if (!stderr.isEmpty()) stderr += "\n";
            stderr += AppI18n.trf("Tiempo agotado tras %ds", "Timeout after %ds", timeoutSec);
        }
        return new ExecResult(exitCode, stdout, stderr);
    }

    private static Thread startDrainThread(final InputStream is, final ByteArrayOutputStream dst) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[4096];
            int n;
            try {
                while ((n = is.read(buf)) != -1) {
                    dst.write(buf, 0, n);
                }
            } catch (IOException ignored) {
            }
        }, "su-drain");
        t.setDaemon(true);
        t.start();
        return t;
    }

    public static String buildUnifiedInspectScript(
        String suCandidate,
        String chrootPath,
        String scriptPath,
        boolean includePhantom
    ) {
        return buildUnifiedInspectScript(suCandidate, chrootPath, scriptPath, "", includePhantom);
    }

    public static String buildUnifiedInspectScript(
        String suCandidate,
        String chrootPath,
        String scriptPath,
        String imagePath,
        boolean includePhantom
    ) {
        String cleanChroot = normalizeChrootPath(chrootPath);
        String cleanScript = (scriptPath == null || scriptPath.trim().isEmpty())
            ? TerminalSettings.DEFAULT_ENTRY_SCRIPT_PATH
            : scriptPath.trim();
        String cleanImage = (imagePath == null) ? "" : imagePath.trim();
        String qCand = shellQuote(suCandidate != null && !suCandidate.isEmpty() ? suCandidate : "su");
        String qChroot = shellQuote(cleanChroot);
        String qScript = shellQuote(cleanScript);
        String qImage = shellQuote(cleanImage);

        StringBuilder sb = new StringBuilder();
        sb.append("if [ \"$(id -u)\" != '0' ]; then exit 13; fi\n");
        sb.append("echo '__DT_ROOT_OK__'\n");
        sb.append("_dt_t2() {\n");
        sb.append("  if command -v timeout >/dev/null 2>&1; then\n");
        sb.append("    case \"$(type \"$1\" 2>/dev/null)\" in\n");
        sb.append("      *function*) \"$@\" ;;\n");
        sb.append("      *) timeout 2 \"$@\" ;;\n");
        sb.append("    esac\n");
        sb.append("  else\n");
        sb.append("    \"$@\"\n");
        sb.append("  fi\n");
        sb.append("}\n");
        sb.append("_dt_sv=$(_dt_t2 ").append(qCand).append(" -v 2>/dev/null || _dt_t2 ")
            .append(qCand).append(" --version 2>/dev/null || true)\n");
        sb.append("printf 'SU_VER=%s\\n' \"$(printf '%s\\n' \"$_dt_sv\" | head -n 1)\"\n");
        sb.append("C=").append(qChroot).append('\n');
        sb.append("S=").append(qScript).append('\n');
        sb.append("IMG=").append(qImage).append('\n');
        sb.append("if ( [ -x \"$C/bin/bash\" ] || [ -x \"$C/usr/bin/bash\" ] || [ -x \"$C/bin/ash\" ] || [ -x \"$C/bin/sh\" ] ) && ( [ -f \"$C/etc/debian_version\" ] || [ -f \"$C/etc/os-release\" ] || [ -f \"$C/etc/alpine-release\" ] || [ -f \"$C/etc/arch-release\" ] ); then\n");
        sb.append("  echo 'ROOTFS=1'\n");
        sb.append("  if [ -f \"$C/etc/os-release\" ]; then\n");
        sb.append("    sed -n 's/^PRETTY_NAME=\"\\(.*\\)\"/PRETTY=\\1/p' \"$C/etc/os-release\" | head -n 1\n");
        sb.append("  fi\n");
        sb.append("  if [ -f \"$C/etc/debian_version\" ]; then\n");
        sb.append("    printf 'VER=%s\\n' \"$(head -n 1 \"$C/etc/debian_version\" 2>/dev/null)\"\n");
        sb.append("  fi\n");
        sb.append("  [ -x \"$C/usr/bin/startxfce4\" ] && echo 'DESK_XFCE=1'\n");
        sb.append("  [ -x \"$C/usr/bin/startlxde\" ] && echo 'DESK_LXDE=1'\n");
        sb.append("  if [ -x \"$C/usr/bin/Xtigervnc\" ] || [ -x \"$C/usr/bin/Xvnc\" ]; then echo 'DESK_VNC=1'; fi\n");
        sb.append("elif [ -n \"$IMG\" ] && [ -f \"$IMG\" ]; then\n");
        sb.append("  echo 'ROOTFS=1'\n");
        sb.append("  echo ").append(shellQuote("PRETTY=" + AppI18n.tr("Debian (.img ext4 — detenido)", "Debian (.img ext4 — stopped)"))).append('\n');
        sb.append("else\n");
        sb.append("  echo 'ROOTFS=0'\n");
        sb.append("fi\n");
        sb.append("if [ -x \"$S\" ]; then echo 'SCRIPT=1'; else echo 'SCRIPT=0'; fi\n");
        sb.append("{ grep -F \"$C\" /proc/mounts 2>/dev/null | awk '{print $2}'; ")
            .append("grep -F \"$C\" /proc/1/mountinfo 2>/dev/null | awk '{print $5}'; } | sort -u | ")
            .append("while IFS= read -r _m; do [ -n \"$_m\" ] && printf 'MOUNT=%s\\n' \"$_m\"; done\n");
        sb.append("if [ -n \"$IMG\" ] && [ -f \"$IMG\" ]; then\n");
        sb.append("  _iu=$(du -sh \"$IMG\" 2>/dev/null | awk '{print $1}')\n");
        sb.append("  _iv=$(ls -lh \"$IMG\" 2>/dev/null | awk '{print $5}')\n");
        sb.append("  if [ -n \"$_iu\" ]; then printf 'SIZE=%s / %s\\n' \"$_iu\" \"${_iv:-?}\"; fi\n");
        sb.append("elif [ -d \"$C\" ] && [ \"$C\" != '/' ] && [ \"$C\" != '/data' ]; then\n");
        sb.append("  _dt_sz=$(_dt_t2 du -shx \"$C\" 2>/dev/null | awk '{print $1}' || true)\n");
        sb.append("  [ -n \"$_dt_sz\" ] && printf 'SIZE=%s\\n' \"$_dt_sz\"\n");
        sb.append("fi\n");
        sb.append("_dt_c_real=$(cd \"$C\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$C\")\n");
        sb.append("_dt_sdir='/dev/chroot_sessions'\n");
        sb.append("if [ \"$C\" != '/data/local/debian' ]; then _dt_sdir=\"/dev/chroot_sessions/$(printf '%s' \"$C\" | tr -c 'A-Za-z0-9._-' '_')\"; fi\n");
        sb.append("_dt_procs=0; _dt_orphans=0; _dt_ns_list=''\n");
        sb.append("_dt_init_ns=$(readlink /proc/1/ns/mnt 2>/dev/null || true)\n");
        sb.append("_dt_self_ns=$(readlink /proc/self/ns/mnt 2>/dev/null || true)\n");
        sb.append("_dt_has_oc_cli=0\n");
        sb.append("_dt_ls_raw=$(ls -ld /proc/[0-9]*/root 2>/dev/null | sed -n 's|.* /proc/\\([0-9][0-9]*\\)/root -> \\(.*\\)|\\1 \\2|p' || true)\n");
        sb.append("_dt_cpids=''\n");
        sb.append("if [ -n \"$_dt_ls_raw\" ]; then\n");
        sb.append("  _dt_cpids=$(printf '%s\\n' \"$_dt_ls_raw\" | while IFS=' ' read -r _pid _r; do\n");
        sb.append("    [ \"$_pid\" = \"$$\" ] || [ \"$_pid\" = '1' ] && continue\n");
        sb.append("    case \"$_r\" in \"$C\"|\"$C\"/*|\"$_dt_c_real\"|\"$_dt_c_real\"/*) printf '%s ' \"$_pid\" ;; esac\n");
        sb.append("  done)\n");
        sb.append("else\n");
        sb.append("  for _p in /proc/[0-9]*; do\n");
        sb.append("    _pid=${_p#/proc/}; [ \"$_pid\" = \"$$\" ] || [ \"$_pid\" = '1' ] && continue\n");
        sb.append("    _r=$(readlink \"$_p/root\" 2>/dev/null) || continue\n");
        sb.append("    case \"$_r\" in \"$C\"|\"$C\"/*|\"$_dt_c_real\"|\"$_dt_c_real\"/*) _dt_cpids=\"$_dt_cpids $_pid\" ;; esac\n");
        sb.append("  done\n");
        sb.append("fi\n");
        sb.append("for _pid in $_dt_cpids; do\n");
        sb.append("  _p=\"/proc/$_pid\"\n");
        sb.append("  _cm=$(cat \"$_p/comm\" 2>/dev/null || true)\n");
        sb.append("  if [ \"$_cm\" = 'opencode' ]; then\n");
        sb.append("    _st=$(cat \"$_p/stat\" 2>/dev/null || true)\n");
        sb.append("    if [ -n \"$_st\" ]; then _sr=${_st##*) }; set -- $_sr; [ \"$2\" != '1' ] && _dt_has_oc_cli=1 && break; fi\n");
        sb.append("  fi\n");
        sb.append("done\n");
        sb.append("for _pid in $_dt_cpids; do\n");
        sb.append("  _p=\"/proc/$_pid\"\n");
        sb.append("  [ -d \"$_p\" ] || continue\n");
        sb.append("  _dt_procs=$((_dt_procs + 1))\n");
        sb.append("  _ns=$(readlink \"$_p/ns/mnt\" 2>/dev/null || true)\n");
        sb.append("  if [ -n \"$_ns\" ]; then\n");
        sb.append("    case \" $_dt_ns_list \" in *\" $_ns \"*) ;; *) _dt_ns_list=\"$_dt_ns_list $_ns\" ;; esac\n");
        sb.append("  fi\n");
        sb.append("  _o=0\n");
        sb.append("  if [ -r \"$_p/mounts\" ] && ! grep -Fq ' /proc ' \"$_p/mounts\" 2>/dev/null && ! grep -Fq \" $C/proc \" \"$_p/mounts\" 2>/dev/null && ! grep -Fq \" $_dt_c_real/proc \" \"$_p/mounts\" 2>/dev/null; then\n");
        sb.append("    _o=1\n");
        sb.append("  else\n");
        sb.append("    _cm=$(cat \"$_p/comm\" 2>/dev/null || true)\n");
        sb.append("    _st=$(cat \"$_p/stat\" 2>/dev/null || true)\n");
        sb.append("    _pp=''; if [ -n \"$_st\" ]; then _sr=${_st##*) }; set -- $_sr; _pp=$2; fi\n");
        sb.append("    if [ \"$_cm\" = 'opencode-pty' ] && [ \"$_pp\" = '1' ]; then\n");
        sb.append("      _o=1\n");
        sb.append("    elif [ \"$_cm\" = 'opencode' ] && [ \"$_pp\" = '1' ] && [ \"$_dt_has_oc_cli\" -eq 0 ]; then\n");
        sb.append("      _o=1\n");
        sb.append("    else\n");
        sb.append("      _ka=0\n");
        sb.append("      case \"$_cm\" in tailscaled|tailscale-fwmar|sshd|nginx|mariadbd|mysqld|postgres|redis-server|php-fpm*|cron|crond|tmux*|screen|dockerd|containerd|dbus-daemon|systemd) _ka=1 ;; esac\n");
        sb.append("      if [ \"$_ka\" -eq 0 ] && [ -r \"$_p/environ\" ]; then\n");
        sb.append("        _env_txt=$(dd if=\"$_p/environ\" bs=4096 count=16 2>/dev/null | tr '\\0' '\\n')\n");
        sb.append("        printf '%s\\n' \"$_env_txt\" | grep -qx 'DEBIANTERM_KEEP_ALIVE=1' && _ka=1\n");
        sb.append("        if [ \"$_ka\" -eq 0 ]; then\n");
        sb.append("          _sid=$(printf '%s\\n' \"$_env_txt\" | sed -n 's/^DEBIANTERM_SESSION_ID=//p' | head -n 1)\n");
        sb.append("          case \"$_sid\" in\n");
        sb.append("            dt_*_*)\n");
        sb.append("              _srest=${_sid#dt_}; _spid=${_srest%%_*}\n");
        sb.append("              if [ ! -f \"$_dt_sdir/$_spid\" ] || ! kill -0 \"$_spid\" 2>/dev/null; then _o=1; fi\n");
        sb.append("              ;;\n");
        sb.append("          esac\n");
        sb.append("        fi\n");
        sb.append("      fi\n");
        sb.append("      if [ \"$_o\" -eq 0 ] && [ \"$_ka\" -eq 0 ] && [ \"$_pp\" = '1' ] && [ -n \"$_dt_init_ns\" ] && [ \"$_dt_self_ns\" = \"$_dt_init_ns\" ] && [ -n \"$_ns\" ] && [ \"$_ns\" != \"$_dt_init_ns\" ]; then\n");
        sb.append("        _o=1\n");
        sb.append("      fi\n");
        sb.append("    fi\n");
        sb.append("  fi\n");
        sb.append("  [ \"$_o\" -eq 1 ] && _dt_orphans=$((_dt_orphans + 1))\n");
        sb.append("done\n");
        sb.append("_dt_ns_cnt=0; for _x in $_dt_ns_list; do _dt_ns_cnt=$((_dt_ns_cnt + 1)); done\n");
        sb.append("printf 'PROCS=%s\\nORPHANS=%s\\nMNT_NS=%s\\n' \"$_dt_procs\" \"$_dt_orphans\" \"$_dt_ns_cnt\"\n");
        if (includePhantom) {
            sb.append("echo '__DT_PHANTOM_BEGIN__'\n");
            sb.append("_dt_t2 settings get global settings_enable_monitor_phantom_procs 2>/dev/null || true\n");
            sb.append("echo '__DT_PHANTOM_SEP__'\n");
            sb.append("_dt_t2 /system/bin/device_config get activity_manager max_phantom_processes 2>/dev/null || ")
                .append("_dt_t2 device_config get activity_manager max_phantom_processes 2>/dev/null || true\n");
            sb.append("echo '__DT_PHANTOM_SEP__'\n");
            sb.append("_dt_t2 settings get global activity_manager_constants 2>/dev/null || true\n");
            sb.append("echo '__DT_PHANTOM_END__'\n");
        }
        return sb.toString();
    }

    public static boolean parseUnifiedInspectOutput(String stdout, String suCandidate, ChrootStatus status) {
        if (stdout == null || status == null || !stdout.contains("__DT_ROOT_OK__")) {
            return false;
        }
        String mainBody = stdout;
        int pBegin = stdout.indexOf("__DT_PHANTOM_BEGIN__");
        if (pBegin >= 0) {
            mainBody = stdout.substring(0, pBegin);
            int pEnd = stdout.indexOf("__DT_PHANTOM_END__", pBegin);
            int blockStart = pBegin + "__DT_PHANTOM_BEGIN__".length();
            String pBlock = (pEnd >= blockStart)
                ? stdout.substring(blockStart, pEnd)
                : stdout.substring(blockStart);
            String[] parts = pBlock.split("__DT_PHANTOM_SEP__", -1);
            status.phantomMonitorFlag = parts.length > 0 ? parts[0].trim() : "";
            status.phantomDeviceConfigMax = parts.length > 1 ? parts[1].trim() : "";
            status.phantomActivityConstants = parts.length > 2 ? parts[2].trim() : "";
            status.phantomProbed = true;
        }

        status.hasRoot = true;
        status.suPath = (suCandidate != null && !suCandidate.isEmpty()) ? suCandidate : "su";
        status.rootDesktopProbed = true;

        String pretty = "";
        String ver = "";
        for (String line : mainBody.split("\\r?\\n")) {
            if (line.startsWith("SU_VER=")) {
                status.suVersion = line.substring("SU_VER=".length()).trim();
            } else if (line.equals("ROOTFS=1")) {
                status.rootfsExists = true;
            } else if (line.equals("SCRIPT=1")) {
                status.entryScriptExists = true;
            } else if (line.startsWith("PRETTY=")) {
                pretty = line.substring("PRETTY=".length()).trim();
            } else if (line.startsWith("VER=")) {
                ver = line.substring("VER=".length()).trim();
            } else if (line.startsWith("SIZE=")) {
                status.rootfsSizeSummary = line.substring("SIZE=".length()).trim();
            } else if (line.equals("DESK_XFCE=1")) {
                status.rootXfceInstalled = true;
            } else if (line.equals("DESK_LXDE=1")) {
                status.rootLxdeInstalled = true;
            } else if (line.equals("DESK_VNC=1")) {
                status.rootVncServerInstalled = true;
            } else if (line.startsWith("MOUNT=")) {
                String m = line.substring("MOUNT=".length()).trim();
                if (!m.isEmpty() && !status.activeMounts.contains(m)) {
                    status.activeMounts.add(m);
                }
            } else if (line.startsWith("PROCS=")) {
                try {
                    status.activeProcessCount = Integer.parseInt(line.substring("PROCS=".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("ORPHANS=")) {
                try {
                    status.orphanProcessCount = Integer.parseInt(line.substring("ORPHANS=".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("MNT_NS=")) {
                try {
                    status.mountNamespaceCount = Integer.parseInt(line.substring("MNT_NS=".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("MEM_KB=")) {
                try {
                    status.memoryRssKb = Math.max(0L, Long.parseLong(line.substring("MEM_KB=".length()).trim()));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (!pretty.isEmpty()) {
            status.debianPrettyName = pretty;
        } else if (!ver.isEmpty()) {
            status.debianPrettyName = "Debian " + ver;
        } else if (status.rootfsExists) {
            status.debianPrettyName = "Debian Chroot";
        }
        return true;
    }

    public static ChrootStatus inspectStatus(String chrootPath, String scriptPath) {
        return inspectStatusCached(chrootPath, scriptPath, true);
    }

    /**
     * Runs at most ONE su invocation (root check, chroot probe, mount scan, desktop apps, and
     * Phantom Process settings) and caches the result briefly to avoid repeated Magisk toasts.
     */
    public static ChrootStatus inspectStatusCached(String chrootPath, String scriptPath, boolean forceRefresh) {
        return inspectStatusCached(chrootPath, scriptPath, "", forceRefresh);
    }

    public static ChrootStatus inspectStatusCached(
        String chrootPath,
        String scriptPath,
        String imagePath,
        boolean forceRefresh
    ) {
        String cleanChroot = normalizeChrootPath(chrootPath);
        String cleanScript = (scriptPath == null || scriptPath.trim().isEmpty())
            ? TerminalSettings.DEFAULT_ENTRY_SCRIPT_PATH
            : scriptPath.trim();
        String cleanImage = (imagePath == null) ? "" : imagePath.trim();
        String key = cleanChroot + "|" + cleanScript + "|" + cleanImage;

        synchronized (sSuCacheLock) {
            long now = System.currentTimeMillis();
            if (!forceRefresh && sCachedStatus != null && key.equals(sCachedStatusKey)) {
                long ttl = sCachedStatus.hasRoot ? ROOT_STATUS_CACHE_TTL_MS : ROOT_NEG_CACHE_TTL_MS;
                if ((now - sCachedStatusAtMs) < ttl) {
                    return sCachedStatus.copy();
                }
            }

            boolean includePhantom = Build.VERSION.SDK_INT >= PhantomProcessManager.MIN_AFFECTED_API;
            String lastErr = "";
            for (String candidate : buildSuCandidateList(sCachedWorkingSuPath)) {
                String script = buildInspectInvocation(candidate, cleanChroot, cleanScript, cleanImage, includePhantom);
                boolean tryMm = !Boolean.FALSE.equals(sCachedMountMasterSupported);
                ExecResult res = execWithBinaryRaw(candidate, tryMm, script, 20);
                ChrootStatus probed = new ChrootStatus();
                if ((res.exitCode == 0 || res.exitCode == 124)
                        && parseUnifiedInspectOutput(res.stdout, candidate, probed)) {
                    sCachedWorkingSuPath = candidate;
                    sCachedSuVersion = probed.suVersion;
                    sCachedMountMasterSupported = tryMm ? Boolean.TRUE : Boolean.FALSE;
                    sCachedStatus = probed;
                    sCachedStatusKey = key;
                    sCachedStatusAtMs = System.currentTimeMillis();
                    return probed.copy();
                }
                if (res.exitCode != -1) {
                    lastErr = formatProbeFailure(candidate, tryMm, res);
                }
                if (tryMm && res.exitCode != -1) {
                    res = execWithBinaryRaw(candidate, false, script, 20);
                    probed = new ChrootStatus();
                    if ((res.exitCode == 0 || res.exitCode == 124)
                            && parseUnifiedInspectOutput(res.stdout, candidate, probed)) {
                        sCachedWorkingSuPath = candidate;
                        sCachedSuVersion = probed.suVersion;
                        sCachedMountMasterSupported = Boolean.FALSE;
                        sCachedStatus = probed;
                        sCachedStatusKey = key;
                        sCachedStatusAtMs = System.currentTimeMillis();
                        return probed.copy();
                    }
                    if (res.exitCode != -1) {
                        lastErr = formatProbeFailure(candidate, false, res);
                    }
                }
            }

            sCachedWorkingSuPath = null;
            sCachedSuVersion = "";
            sCachedMountMasterSupported = null;
            ChrootStatus noRoot = new ChrootStatus();
            noRoot.suPath = detectSuPath();
            noRoot.hasRoot = false;
            noRoot.lastProbeError = lastErr;
            sCachedStatus = noRoot;
            sCachedStatusKey = key;
            sCachedStatusAtMs = System.currentTimeMillis();
            return noRoot.copy();
        }
    }

    private static String formatProbeFailure(String candidate, boolean mountMaster, ExecResult res) {
        String err = res.stderr != null ? res.stderr.replace('\n', ' ').trim() : "";
        if (err.length() > 90) {
            err = err.substring(0, 90) + "...";
        }
        String flag = mountMaster ? " -mm" : "";
        return candidate + flag + " exit=" + res.exitCode + (err.isEmpty() ? "" : " (" + err + ")");
    }

    public static String buildInspectInvocation(
        String suCandidate,
        String chrootPath,
        String scriptPath,
        String imagePath,
        boolean includePhantom
    ) {
        String fallback = buildUnifiedInspectScript(suCandidate, chrootPath, scriptPath, imagePath, includePhantom);
        String rt = getRuntimeHelperPath();
        if (rt.isEmpty()) {
            return fallback;
        }
        String cleanChroot = normalizeChrootPath(chrootPath);
        String cleanScript = (scriptPath == null || scriptPath.trim().isEmpty())
            ? TerminalSettings.DEFAULT_ENTRY_SCRIPT_PATH
            : scriptPath.trim();
        String cleanImage = (imagePath == null) ? "" : imagePath.trim();
        String cleanSu = (suCandidate != null && !suCandidate.isEmpty()) ? suCandidate : "su";

        StringBuilder sb = new StringBuilder();
        sb.append("if [ -x ").append(shellQuote(rt)).append(" ]; then\n");
        sb.append("  ").append(shellQuote(rt)).append(" inspect")
            .append(" --chroot ").append(shellQuote(cleanChroot))
            .append(" --script ").append(shellQuote(cleanScript))
            .append(" --su ").append(shellQuote(cleanSu));
        if (!cleanImage.isEmpty()) {
            sb.append(" --image ").append(shellQuote(cleanImage));
        }
        if (includePhantom) {
            sb.append(" --phantom");
        }
        sb.append(" && exit 0\n");
        sb.append("fi\n");
        sb.append(fallback);
        return sb.toString();
    }

    public static ProcessListResult parseProcessListOutput(String stdout, boolean usedNative) {
        ProcessListResult res = new ProcessListResult();
        res.usedNativeRuntime = usedNative;
        if (stdout == null || stdout.isEmpty()) {
            return res;
        }
        for (String raw : stdout.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("SUMMARY=")) {
                String[] parts = line.substring("SUMMARY=".length()).split("\\|", -1);
                if (parts.length >= 4) {
                    try {
                        res.orphanCount = Integer.parseInt(parts[1].trim());
                        res.totalRssKb = Math.max(0L, Long.parseLong(parts[2].trim()));
                        res.mountNamespaceCount = Integer.parseInt(parts[3].trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            } else if (line.startsWith("PROC=")) {
                String[] parts = line.substring("PROC=".length()).split("\\|", 7);
                if (parts.length >= 6) {
                    try {
                        int pid = Integer.parseInt(parts[0].trim());
                        int ppid = Integer.parseInt(parts[1].trim());
                        long rssKb = Math.max(0L, Long.parseLong(parts[2].trim()));
                        String state = parts[3].trim();
                        String role = parts[4].trim();
                        String comm = parts[5].trim();
                        String cmd = parts.length >= 7 ? parts[6].trim() : comm;
                        res.processes.add(new ChrootProcessInfo(pid, ppid, rssKb, state, role, comm, cmd));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return res;
    }

    public static ProcessListResult inspectChrootProcesses(String chrootPath, String sessionDir) {
        String cleanPath = normalizeChrootPath(chrootPath);
        String suBin = resolveWorkingSuPath();
        String rt = getRuntimeHelperPath();
        if (!rt.isEmpty()) {
            StringBuilder cmd = new StringBuilder();
            cmd.append(shellQuote(rt)).append(" procs --chroot ").append(shellQuote(cleanPath));
            if (sessionDir != null && !sessionDir.trim().isEmpty()) {
                cmd.append(" --session-dir ").append(shellQuote(sessionDir.trim()));
            }
            ExecResult res = execWithBinary(suBin, true, cmd.toString(), 12);
            if (res.isOk() && res.stdout.contains("SUMMARY=")) {
                return parseProcessListOutput(res.stdout, true);
            }
        }
        // Pure POSIX sh fallback
        String qChroot = shellQuote(cleanPath);
        String fallbackCmd =
            "C=" + qChroot + "\n" +
            "_cr=$(cd \"$C\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$C\")\n" +
            "_tot=0; _rss_all=0\n" +
            "_ls=$(ls -ld /proc/[0-9]*/root 2>/dev/null | sed -n 's|.* /proc/\\([0-9][0-9]*\\)/root -> \\(.*\\)|\\1 \\2|p' || true)\n" +
            "_pids=$(printf '%s\\n' \"$_ls\" | while IFS=' ' read -r _p _r; do case \"$_r\" in \"$C\"|\"$C\"/*|\"$_cr\"|\"$_cr\"/*) printf '%s ' \"$_p\" ;; esac; done)\n" +
            "for _pid in $_pids; do\n" +
            "  [ -d \"/proc/$_pid\" ] || continue\n" +
            "  _cm=$(cat \"/proc/$_pid/comm\" 2>/dev/null || printf '?')\n" +
            "  _st=$(cat \"/proc/$_pid/stat\" 2>/dev/null || true)\n" +
            "  _s='?'; _pp='0'; if [ -n \"$_st\" ]; then _sr=${_st##*) }; set -- $_sr; _s=$1; _pp=$2; fi\n" +
            "  _rss=$(awk '/^VmRSS:/{print $2; exit}' \"/proc/$_pid/status\" 2>/dev/null || printf '0')\n" +
            "  _rss=${_rss:-0}\n" +
            "  _tot=$((_tot + 1)); _rss_all=$((_rss_all + _rss))\n" +
            "  printf 'PROC=%s|%s|%s|%s|active|%s|%s\\n' \"$_pid\" \"$_pp\" \"$_rss\" \"$_s\" \"$_cm\" \"$_cm\"\n" +
            "done\n" +
            "printf 'SUMMARY=%s|0|%s|1\\n' \"$_tot\" \"$_rss_all\"\n";
        ExecResult res = execWithBinary(suBin, true, fallbackCmd, 15);
        return parseProcessListOutput(res.stdout, false);
    }

    public static ExecResult killChrootProcess(String chrootPath, int pid) {
        if (pid <= 1) {
            return new ExecResult(2, "", "Refusing to kill protected PID");
        }
        String cleanPath = normalizeChrootPath(chrootPath);
        String suBin = resolveWorkingSuPath();
        String rt = getRuntimeHelperPath();
        if (!rt.isEmpty()) {
            String cmd = shellQuote(rt) + " kill --chroot " + shellQuote(cleanPath) + " --pid " + pid;
            ExecResult res = execWithBinary(suBin, true, cmd, 10);
            if (res.isOk()) {
                invalidateStatusCache();
                return res;
            }
        }
        String qChroot = shellQuote(cleanPath);
        String fallback =
            "C=" + qChroot + "; _cr=$(cd \"$C\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$C\")\n" +
            "_r=$(readlink \"/proc/" + pid + "/root\" 2>/dev/null) || exit 3\n" +
            "case \"$_r\" in \"$C\"|\"$C\"/*|\"$_cr\"|\"$_cr\"/*) ;; *) exit 4 ;; esac\n" +
            "kill -TERM " + pid + " 2>/dev/null || true\n" +
            "sleep 0.4 2>/dev/null || sleep 1\n" +
            "kill -0 " + pid + " 2>/dev/null && kill -KILL " + pid + " 2>/dev/null || true\n" +
            "echo 'KILLED=" + pid + "'\n";
        ExecResult res = execWithBinary(suBin, true, fallback, 10);
        invalidateStatusCache();
        return res;
    }

    private static String normalizeChrootPath(String chrootPath) {
        String cleanPath = (chrootPath == null || chrootPath.trim().isEmpty())
            ? TerminalSettings.DEFAULT_CHROOT_PATH
            : chrootPath.trim();
        while (cleanPath.length() > 1 && cleanPath.endsWith("/")) {
            cleanPath = cleanPath.substring(0, cleanPath.length() - 1);
        }
        return cleanPath;
    }

    /**
     * Generates a safe POSIX sh snippet that mounts missing chroot pseudo-filesystems
     * without touching already-mounted targets or modifying any existing launcher scripts.
     */
    public static String buildEnsureRootMountsSnippet(String chrootPath) {
        String cleanPath = normalizeChrootPath(chrootPath);
        String qChroot = shellQuote(cleanPath);
        return "_DT_CHROOT=" + qChroot + "\n" +
            "_dt_is_mnt() {\n" +
            "    grep -Fq \" $1 \" /proc/mounts 2>/dev/null\n" +
            "}\n" +
            "_dt_priv_mnt() {\n" +
            "    [ -n \"$1\" ] || return 0\n" +
            "    mount -o private none \"$1\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$1\" >/dev/null 2>&1 || mount --make-rprivate \"$1\" >/dev/null 2>&1 || true\n" +
            "}\n" +
            "mkdir -p \"$_DT_CHROOT/dev\" \"$_DT_CHROOT/dev/pts\" \"$_DT_CHROOT/proc\" \"$_DT_CHROOT/sys\" \"$_DT_CHROOT/tmp\" \"$_DT_CHROOT/dev/shm\" \"$_DT_CHROOT/sdcard\" 2>/dev/null || true\n" +
            "if ! _dt_is_mnt \"$_DT_CHROOT/dev\"; then mount -o bind /dev \"$_DT_CHROOT/dev\" >/dev/null 2>&1 || true; fi\n" +
            "_dt_priv_mnt \"$_DT_CHROOT/dev\"\n" +
            "if ! _dt_is_mnt \"$_DT_CHROOT/dev/pts\"; then\n" +
            "    if [ -d /dev/pts ]; then\n" +
            "        mount -o bind /dev/pts \"$_DT_CHROOT/dev/pts\" >/dev/null 2>&1 || mount -t devpts -o gid=5,mode=620 devpts \"$_DT_CHROOT/dev/pts\" >/dev/null 2>&1 || true\n" +
            "    else\n" +
            "        mount -t devpts -o gid=5,mode=620 devpts \"$_DT_CHROOT/dev/pts\" >/dev/null 2>&1 || true\n" +
            "    fi\n" +
            "fi\n" +
            "_dt_priv_mnt \"$_DT_CHROOT/dev/pts\"\n" +
            "_dt_is_mnt \"$_DT_CHROOT/proc\" || mount -t proc proc \"$_DT_CHROOT/proc\" >/dev/null 2>&1 || true\n" +
            "_dt_is_mnt \"$_DT_CHROOT/sys\" || mount -t sysfs sysfs \"$_DT_CHROOT/sys\" >/dev/null 2>&1 || true\n" +
            "_dt_is_mnt \"$_DT_CHROOT/tmp\" || mount -t tmpfs -o mode=1777 tmpfs \"$_DT_CHROOT/tmp\" >/dev/null 2>&1 || true\n" +
            "_dt_is_mnt \"$_DT_CHROOT/dev/shm\" || mount -t tmpfs -o mode=1777 tmpfs \"$_DT_CHROOT/dev/shm\" >/dev/null 2>&1 || true\n" +
            "_dt_sd=''\n" +
            "if [ -d /storage/emulated/0 ] && [ -n \"$(ls -A /storage/emulated/0 2>/dev/null)\" ]; then\n" +
            "    _dt_sd=/storage/emulated/0\n" +
            "elif [ -d /data/media/0 ]; then\n" +
            "    _dt_sd=/data/media/0\n" +
            "elif [ -d /storage/emulated/0 ]; then\n" +
            "    _dt_sd=/storage/emulated/0\n" +
            "fi\n" +
            "if [ -n \"$_dt_sd\" ] && ! _dt_is_mnt \"$_DT_CHROOT/sdcard\"; then\n" +
            "    mount -o bind \"$_dt_sd\" \"$_DT_CHROOT/sdcard\" >/dev/null 2>&1 || true\n" +
            "    _dt_priv_mnt \"$_DT_CHROOT/sdcard\"\n" +
            "fi\n";
    }

    /**
     * Generates a root shell snippet that runs an inner command inside a Debian chroot.
     * Uses the entry script only if it explicitly implements the {@code exec)} subcommand;
     * otherwise falls back to direct chroot with missing mounts prepared first.
     */
    public static String buildRootExecCommand(String chrootPath, String scriptPath, String innerDebianCmd) {
        String cleanPath = normalizeChrootPath(chrootPath);
        String qChroot = shellQuote(cleanPath);
        String qScript = shellQuote(scriptPath != null ? scriptPath : "");
        String qInner = shellQuote(innerDebianCmd != null ? innerDebianCmd : "");
        String rt = getRuntimeHelperPath();
        String rtPrefix = !rt.isEmpty() ? ("export DEBIANTERM_RT=" + shellQuote(rt) + "\n") : "";
        return rtPrefix + "if [ -x " + qScript + " ] && grep -Eq '^[[:space:]]*exec\\)' " + qScript + " 2>/dev/null; then\n" +
            "    " + qScript + " exec " + qInner + "\n" +
            "elif [ -x " + qChroot + "/bin/bash ]; then\n" +
            buildEnsureRootMountsSnippet(cleanPath) +
            "    env -i HOME=/root USER=root LOGNAME=root TERM=\"${TERM:-xterm-256color}\" COLORTERM=truecolor LANG=C.UTF-8 TMPDIR=/tmp \\\n" +
            "        PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \\\n" +
            "        chroot " + qChroot + " /bin/bash -lc " + qInner + "\n" +
            "else\n" +
            "    echo " + shellQuote(AppI18n.tr("Chroot Debian no encontrado en ", "Debian chroot not found at ") + cleanPath) + "\n" +
            "    exit 1\n" +
            "fi\n";
    }

    /**
     * Shared POSIX shell process-lifecycle helpers embedded in root chroot and container entry
     * scripts (and reused by explicit cleanup/unmount commands). Expects {@code CHROOT},
     * {@code CHROOT_REAL}, {@code SESSION_DIR}, and optionally {@code SESSION_ID} to be defined.
     */
    public static String buildChrootProcessHelpersSnippet() {
        return "_dt_proc_start() {\n" +
            "    [ -r \"/proc/$1/stat\" ] || return 1\n" +
            "    _dt_st=$(cat \"/proc/$1/stat\" 2>/dev/null) || return 1\n" +
            "    _dt_rest=${_dt_st##*) }\n" +
            "    set -- $_dt_rest\n" +
            "    [ -n \"${20}\" ] || return 1\n" +
            "    printf '%s' \"${20}\"\n" +
            "}\n" +
            "\n" +
            "_dt_proc_ppid() {\n" +
            "    [ -r \"/proc/$1/stat\" ] || return 1\n" +
            "    _dt_st=$(cat \"/proc/$1/stat\" 2>/dev/null) || return 1\n" +
            "    _dt_rest=${_dt_st##*) }\n" +
            "    set -- $_dt_rest\n" +
            "    [ -n \"$2\" ] || return 1\n" +
            "    printf '%s' \"$2\"\n" +
            "}\n" +
            "\n" +
            "_dt_is_chroot_proc() {\n" +
            "    _dt_p=\"$1\"\n" +
            "    _dt_pid=${_dt_p#/proc/}\n" +
            "    [ \"$_dt_pid\" = \"$$\" ] && return 1\n" +
            "    [ \"$_dt_pid\" = '1' ] && return 1\n" +
            "    _dt_r=$(readlink \"$_dt_p/root\" 2>/dev/null) || return 1\n" +
            "    case \"$_dt_r\" in\n" +
            "        \"$CHROOT\"|\"$CHROOT\"/*|\"$CHROOT_REAL\"|\"$CHROOT_REAL\"/*) return 0 ;;\n" +
            "    esac\n" +
            "    return 1\n" +
            "}\n" +
            "\n" +
            "_dt_proc_env_val() {\n" +
            "    [ -r \"$1/environ\" ] || return 1\n" +
            "    dd if=\"$1/environ\" bs=4096 count=16 2>/dev/null | tr '\\0' '\\n' | sed -n \"s/^$2=//p\" | head -n 1\n" +
            "}\n" +
            "\n" +
            "_dt_is_keepalive_proc() {\n" +
            "    _dt_ka=$(_dt_proc_env_val \"$1\" 'DEBIANTERM_KEEP_ALIVE' 2>/dev/null || true)\n" +
            "    [ \"$_dt_ka\" = '1' ] && return 0\n" +
            "    case \"$2\" in\n" +
            "        tailscaled|tailscale-fwmar|sshd|nginx|mariadbd|mysqld|postgres|redis-server|php-fpm*|cron|crond|tmux*|screen|dockerd|containerd|dbus-daemon|systemd)\n" +
            "            return 0\n" +
            "            ;;\n" +
            "    esac\n" +
            "    return 1\n" +
            "}\n" +
            "\n" +
            "_dt_session_pid_alive() {\n" +
            "    [ -n \"$1\" ] || return 1\n" +
            "    kill -0 \"$1\" 2>/dev/null || return 1\n" +
            "    if [ -n \"$2\" ]; then\n" +
            "        _dt_cur=$(_dt_proc_start \"$1\" 2>/dev/null || true)\n" +
            "        [ -n \"$_dt_cur\" ] && [ \"$_dt_cur\" != \"$2\" ] && return 1\n" +
            "    fi\n" +
            "    return 0\n" +
            "}\n" +
            "\n" +
            "_dt_reap_pids() {\n" +
            "    _dt_targets=\"$1\"\n" +
            "    _dt_ticks=\"${2:-15}\"\n" +
            "    [ -n \"$_dt_targets\" ] || return 0\n" +
            "    kill -TERM $_dt_targets 2>/dev/null || true\n" +
            "    _dt_i=0\n" +
            "    _dt_still=1\n" +
            "    while [ \"$_dt_i\" -lt \"$_dt_ticks\" ]; do\n" +
            "        _dt_still=0\n" +
            "        for _dt_k in $_dt_targets; do\n" +
            "            if kill -0 \"$_dt_k\" 2>/dev/null; then\n" +
            "                _dt_still=1\n" +
            "                break\n" +
            "            fi\n" +
            "        done\n" +
            "        [ \"$_dt_still\" -eq 0 ] && break\n" +
            "        _dt_i=$((_dt_i + 1))\n" +
            "        sleep 0.1 2>/dev/null || sleep 1\n" +
            "    done\n" +
            "    if [ \"$_dt_still\" -eq 1 ]; then\n" +
            "        kill -KILL $_dt_targets 2>/dev/null || true\n" +
            "        sleep 0.1 2>/dev/null || true\n" +
            "    fi\n" +
            "}\n" +
            "\n" +
            "register_session() {\n" +
            "    mkdir -p \"$SESSION_DIR\" 2>/dev/null || true\n" +
            "    _dt_my_start=$(_dt_proc_start \"$$\" 2>/dev/null || printf '0')\n" +
            "    SESSION_ID=\"dt_${$}_${_dt_my_start}\"\n" +
            "    printf '%s\\n' \"$_dt_my_start\" > \"$SESSION_DIR/$$\" 2>/dev/null || : > \"$SESSION_DIR/$$\" 2>/dev/null || true\n" +
            "}\n" +
            "\n" +
            "clear_session_files() {\n" +
            "    for _dt_f in \"$SESSION_DIR\"/*; do\n" +
            "        [ -f \"$_dt_f\" ] && rm -f \"$_dt_f\" 2>/dev/null || true\n" +
            "    done\n" +
            "    rmdir \"$SESSION_DIR\" 2>/dev/null || true\n" +
            "}\n" +
            "\n" +
            "count_live_sessions() {\n" +
            "    _dt_cnt=0\n" +
            "    for _dt_f in \"$SESSION_DIR\"/*; do\n" +
            "        [ -f \"$_dt_f\" ] || continue\n" +
            "        _dt_spid=$(basename \"$_dt_f\")\n" +
            "        case \"$_dt_spid\" in\n" +
            "            ''|*[!0-9]*) rm -f \"$_dt_f\" 2>/dev/null || true; continue ;;\n" +
            "        esac\n" +
            "        _dt_rec=$(head -n 1 \"$_dt_f\" 2>/dev/null || true)\n" +
            "        if _dt_session_pid_alive \"$_dt_spid\" \"$_dt_rec\"; then\n" +
            "            _dt_cnt=$((_dt_cnt + 1))\n" +
            "        else\n" +
            "            rm -f \"$_dt_f\" 2>/dev/null || true\n" +
            "        fi\n" +
            "    done\n" +
            "    printf '%s' \"$_dt_cnt\"\n" +
            "}\n" +
            "\n" +
            "count_chroot_procs() {\n" +
            "    _dt_pc=0\n" +
            "    for _dt_p in /proc/[0-9]*; do\n" +
            "        _dt_is_chroot_proc \"$_dt_p\" || continue\n" +
            "        _dt_pc=$((_dt_pc + 1))\n" +
            "    done\n" +
            "    printf '%s' \"$_dt_pc\"\n" +
            "}\n" +
            "\n" +
            "list_chroot_procs() {\n" +
            "    _dt_lc=0\n" +
            "    for _dt_p in /proc/[0-9]*; do\n" +
            "        _dt_is_chroot_proc \"$_dt_p\" || continue\n" +
            "        _dt_pid=${_dt_p#/proc/}\n" +
            "        _dt_ppid=$(_dt_proc_ppid \"$_dt_pid\" 2>/dev/null || printf '?')\n" +
            "        _dt_comm=$(cat \"$_dt_p/comm\" 2>/dev/null || printf '?')\n" +
            "        _dt_ns_ok='ok'\n" +
            "        if [ -r \"$_dt_p/mounts\" ] && ! grep -Fq ' /proc ' \"$_dt_p/mounts\" 2>/dev/null \\\n" +
            "            && ! grep -Fq \" $CHROOT/proc \" \"$_dt_p/mounts\" 2>/dev/null \\\n" +
            "            && ! grep -Fq \" $CHROOT_REAL/proc \" \"$_dt_p/mounts\" 2>/dev/null; then\n" +
            "            _dt_ns_ok='detached-zombie'\n" +
            "        fi\n" +
            "        printf 'PID=%s PPID=%s COMM=%s NS=%s\\n' \"$_dt_pid\" \"$_dt_ppid\" \"$_dt_comm\" \"$_dt_ns_ok\"\n" +
            "        _dt_lc=$((_dt_lc + 1))\n" +
            "    done\n" +
            "    printf 'TOTAL=%s\\n' \"$_dt_lc\"\n" +
            "}\n" +
            "\n" +
            "cleanup_session_procs() {\n" +
            "    [ -n \"$SESSION_ID\" ] || return 0\n" +
            "    _dt_pids=''\n" +
            "    for _dt_p in /proc/[0-9]*; do\n" +
            "        _dt_is_chroot_proc \"$_dt_p\" || continue\n" +
            "        _dt_pid=${_dt_p#/proc/}\n" +
            "        _dt_comm=$(cat \"$_dt_p/comm\" 2>/dev/null || true)\n" +
            "        _dt_is_keepalive_proc \"$_dt_p\" \"$_dt_comm\" && continue\n" +
            "        _dt_sid=$(_dt_proc_env_val \"$_dt_p\" 'DEBIANTERM_SESSION_ID' 2>/dev/null || true)\n" +
            "        if [ \"$_dt_sid\" = \"$SESSION_ID\" ]; then\n" +
            "            _dt_pids=\"$_dt_pids $_dt_pid\"\n" +
            "        fi\n" +
            "    done\n" +
            "    _dt_reap_pids \"$_dt_pids\" 15\n" +
            "}\n" +
            "\n" +
            "cleanup_orphans() {\n" +
            "    _dt_live=$(count_live_sessions)\n" +
            "    _dt_init_ns=$(readlink /proc/1/ns/mnt 2>/dev/null || true)\n" +
            "    _dt_self_ns=$(readlink /proc/self/ns/mnt 2>/dev/null || true)\n" +
            "    _dt_check_stale_ns=0\n" +
            "    if [ \"${USE_NAMESPACES:-0}\" != '1' ] && [ -n \"$_dt_init_ns\" ] && [ \"$_dt_self_ns\" = \"$_dt_init_ns\" ]; then\n" +
            "        _dt_check_stale_ns=1\n" +
            "    fi\n" +
            "    _dt_has_oc_client=0\n" +
            "    for _dt_p in /proc/[0-9]*; do\n" +
            "        _dt_is_chroot_proc \"$_dt_p\" || continue\n" +
            "        _dt_cm=$(cat \"$_dt_p/comm\" 2>/dev/null || true)\n" +
            "        if [ \"$_dt_cm\" = 'opencode' ]; then\n" +
            "            _dt_pp=$(_dt_proc_ppid \"${_dt_p#/proc/}\" 2>/dev/null || true)\n" +
            "            if [ -n \"$_dt_pp\" ] && [ \"$_dt_pp\" != '1' ]; then\n" +
            "                _dt_has_oc_client=1\n" +
            "                break\n" +
            "            fi\n" +
            "        fi\n" +
            "    done\n" +
            "    _dt_pids=''\n" +
            "    for _dt_p in /proc/[0-9]*; do\n" +
            "        _dt_is_chroot_proc \"$_dt_p\" || continue\n" +
            "        _dt_pid=${_dt_p#/proc/}\n" +
            "        _dt_comm=$(cat \"$_dt_p/comm\" 2>/dev/null || true)\n" +
            "        _dt_ppid=$(_dt_proc_ppid \"$_dt_pid\" 2>/dev/null || true)\n" +
            "        _dt_hit=0\n" +
            "        if [ -r \"$_dt_p/mounts\" ] && ! grep -Fq ' /proc ' \"$_dt_p/mounts\" 2>/dev/null \\\n" +
            "            && ! grep -Fq \" $CHROOT/proc \" \"$_dt_p/mounts\" 2>/dev/null \\\n" +
            "            && ! grep -Fq \" $CHROOT_REAL/proc \" \"$_dt_p/mounts\" 2>/dev/null; then\n" +
            "            _dt_hit=1\n" +
            "        fi\n" +
            "        if [ \"$_dt_hit\" -eq 0 ]; then\n" +
            "            case \"$_dt_comm\" in\n" +
            "                opencode-pty)\n" +
            "                    if [ \"$_dt_live\" -eq 0 ] || [ \"$_dt_ppid\" = '1' ]; then\n" +
            "                        _dt_hit=1\n" +
            "                    fi\n" +
            "                    ;;\n" +
            "                opencode)\n" +
            "                    if [ \"$_dt_ppid\" = '1' ] && ( [ \"$_dt_live\" -eq 0 ] || [ \"$_dt_has_oc_client\" -eq 0 ] ); then\n" +
            "                        _dt_hit=1\n" +
            "                    fi\n" +
            "                    ;;\n" +
            "            esac\n" +
            "        fi\n" +
            "        if [ \"$_dt_hit\" -eq 0 ] && ! _dt_is_keepalive_proc \"$_dt_p\" \"$_dt_comm\"; then\n" +
            "            _dt_sid=$(_dt_proc_env_val \"$_dt_p\" 'DEBIANTERM_SESSION_ID' 2>/dev/null || true)\n" +
            "            case \"$_dt_sid\" in\n" +
            "                dt_*_*)\n" +
            "                    _dt_srest=${_dt_sid#dt_}\n" +
            "                    _dt_spid=${_dt_srest%%_*}\n" +
            "                    _dt_sst=${_dt_srest#*_}\n" +
            "                    if [ ! -f \"$SESSION_DIR/$_dt_spid\" ] || ! _dt_session_pid_alive \"$_dt_spid\" \"$_dt_sst\"; then\n" +
            "                        _dt_hit=1\n" +
            "                    fi\n" +
            "                    ;;\n" +
            "            esac\n" +
            "            if [ \"$_dt_hit\" -eq 0 ] && [ \"$_dt_check_stale_ns\" -eq 1 ] && [ \"$_dt_ppid\" = '1' ]; then\n" +
            "                _dt_pns=$(readlink \"$_dt_p/ns/mnt\" 2>/dev/null || true)\n" +
            "                if [ -n \"$_dt_pns\" ] && [ \"$_dt_pns\" != \"$_dt_init_ns\" ]; then\n" +
            "                    _dt_hit=1\n" +
            "                fi\n" +
            "            fi\n" +
            "        fi\n" +
            "        if [ \"$_dt_hit\" -eq 1 ]; then\n" +
            "            _dt_pids=\"$_dt_pids $_dt_pid\"\n" +
            "        fi\n" +
            "    done\n" +
            "    if [ -n \"$_dt_pids\" ]; then\n" +
            "        _dt_added=1\n" +
            "        while [ \"$_dt_added\" -eq 1 ]; do\n" +
            "            _dt_added=0\n" +
            "            for _dt_p in /proc/[0-9]*; do\n" +
            "                _dt_is_chroot_proc \"$_dt_p\" || continue\n" +
            "                _dt_pid=${_dt_p#/proc/}\n" +
            "                case \" $_dt_pids \" in *\" $_dt_pid \"*) continue ;; esac\n" +
            "                _dt_ppid=$(_dt_proc_ppid \"$_dt_pid\" 2>/dev/null || true)\n" +
            "                case \" $_dt_pids \" in\n" +
            "                    *\" $_dt_ppid \"*)\n" +
            "                        _dt_pids=\"$_dt_pids $_dt_pid\"\n" +
            "                        _dt_added=1\n" +
            "                        ;;\n" +
            "                esac\n" +
            "            done\n" +
            "        done\n" +
            "    fi\n" +
            "    _dt_reaped=0\n" +
            "    for _dt_k in $_dt_pids; do\n" +
            "        _dt_reaped=$((_dt_reaped + 1))\n" +
            "    done\n" +
            "    _dt_reap_pids \"$_dt_pids\" 15\n" +
            "    LAST_REAPED_COUNT=$_dt_reaped\n" +
            "}\n" +
            "\n" +
            "stop_all_chroot_procs() {\n" +
            "    _dt_pids=''\n" +
            "    for _dt_p in /proc/[0-9]*; do\n" +
            "        _dt_is_chroot_proc \"$_dt_p\" || continue\n" +
            "        _dt_pid=${_dt_p#/proc/}\n" +
            "        _dt_pids=\"$_dt_pids $_dt_pid\"\n" +
            "    done\n" +
            "    _dt_reap_pids \"$_dt_pids\" 20\n" +
            "}\n";
    }

    public static final String ENTRY_SCRIPT_FAST_MARKER = "# DT-ENTRY-V5";
    private static final Set<String> sCheckedUpgradeScripts = new HashSet<>();

    public static String generateEntryScript(String chrootPath) {
        return generateEntryScript(chrootPath, null);
    }

    public static String generateEntryScript(String chrootPath, List<SpaceBindMount> customMounts) {
        String cleanPath = normalizeChrootPath(chrootPath);
        String quotedChroot = shellQuote(cleanPath);
        String sessionDir = "/data/local/debian".equals(cleanPath)
            ? "/dev/chroot_sessions"
            : "/dev/chroot_sessions/" + cleanPath.replaceAll("[^A-Za-z0-9._-]", "_");
        String quotedSessionDir = shellQuote(sessionDir);
        String customMountSnippet = SpaceBindMount.buildRootMountSnippet(customMounts);
        String customUmountSnippet = SpaceBindMount.buildRootUmountSnippet(customMounts);
        boolean hasCustomMounts = !customMountSnippet.isEmpty();

        return "#!/system/bin/sh\n" +
            "# Generated by DebianTerm - Safe Debian Chroot launcher\n" +
            ENTRY_SCRIPT_FAST_MARKER + "\n" +
            "CHROOT=" + quotedChroot + "\n" +
            "CHROOT_REAL=$(cd \"$CHROOT\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$CHROOT\")\n" +
            "SESSION_DIR=" + quotedSessionDir + "\n" +
            "SESSION_ID=''\n" +
            "CLEANED_UP=0\n" +
            "LAST_REAPED_COUNT=0\n" +
            "\n" +
            "if [ ! -d \"$CHROOT\" ]; then\n" +
            "    echo \"Error: chroot directory not found: $CHROOT\" >&2\n" +
            "    exit 1\n" +
            "fi\n" +
            "\n" +
            "has_timeout=0\n" +
            "if command -v timeout >/dev/null 2>&1; then\n" +
            "    has_timeout=1\n" +
            "fi\n" +
            "\n" +
            "run_mount() {\n" +
            "    if [ \"$has_timeout\" -eq 1 ]; then\n" +
            "        timeout 5 mount \"$@\"\n" +
            "    else\n" +
            "        mount \"$@\"\n" +
            "    fi\n" +
            "}\n" +
            "\n" +
            "is_mounted() {\n" +
            "    grep -Fq \" $1 \" /proc/mounts 2>/dev/null\n" +
            "}\n" +
            "\n" +
            "make_private_mount() {\n" +
            "    [ -n \"$1\" ] || return 0\n" +
            "    mount -o private none \"$1\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$1\" >/dev/null 2>&1 || mount --make-rprivate \"$1\" >/dev/null 2>&1 || true\n" +
            "}\n" +
            "\n" +
            "safe_umount_target() {\n" +
            "    _ut=\"$1\"\n" +
            "    [ -n \"$_ut\" ] || return 0\n" +
            "    make_private_mount \"$_ut\"\n" +
            "    _try=0\n" +
            "    while [ \"$_try\" -lt 4 ] && grep -Fq \" $_ut \" /proc/mounts 2>/dev/null; do\n" +
            "        if ! umount \"$_ut\" 2>/dev/null; then\n" +
            "            umount -l \"$_ut\" 2>/dev/null || true\n" +
            "            break\n" +
            "        fi\n" +
            "        _try=$((_try + 1))\n" +
            "    done\n" +
            "}\n" +
            "\n" +
            "mount_chroot() {\n" +
            "    _dt_mnts=$(cat /proc/mounts 2>/dev/null || true)\n" +
            (hasCustomMounts ? "" :
            "    case \"$_dt_mnts\" in\n" +
            "        *\" $CHROOT/dev \"*)\n" +
            "            case \"$_dt_mnts\" in\n" +
            "                *\" $CHROOT/dev/pts \"*)\n" +
            "                    case \"$_dt_mnts\" in\n" +
            "                        *\" $CHROOT/proc \"*)\n" +
            "                            case \"$_dt_mnts\" in\n" +
            "                                *\" $CHROOT/sys \"*)\n" +
            "                                    case \"$_dt_mnts\" in\n" +
            "                                        *\" $CHROOT/tmp \"*)\n" +
            "                                            case \"$_dt_mnts\" in\n" +
            "                                                *\" $CHROOT/dev/shm \"*)\n" +
            "                                                    case \"$_dt_mnts\" in\n" +
            "                                                        *\" $CHROOT/sdcard \"*) return 0 ;;\n" +
            "                                                    esac ;;\n" +
            "                                            esac ;;\n" +
            "                                    esac ;;\n" +
            "                            esac ;;\n" +
            "                    esac ;;\n" +
            "            esac ;;\n" +
            "    esac\n") +
            "    mkdir -p \"$CHROOT/dev\" \"$CHROOT/dev/pts\" \"$CHROOT/proc\" \"$CHROOT/sys\" \"$CHROOT/tmp\" \"$CHROOT/dev/shm\" \"$CHROOT/sdcard\" \"$CHROOT/external_sd\" 2>/dev/null\n" +
            "\n" +
            "    case \"$_dt_mnts\" in *\" $CHROOT/dev \"*) ;; *) run_mount -o bind /dev \"$CHROOT/dev\" >/dev/null 2>&1 || true ;; esac\n" +
            "    make_private_mount \"$CHROOT/dev\"\n" +
            "    case \"$_dt_mnts\" in\n" +
            "        *\" $CHROOT/dev/pts \"*) ;;\n" +
            "        *)\n" +
            "            if [ -d /dev/pts ]; then\n" +
            "                run_mount -o bind /dev/pts \"$CHROOT/dev/pts\" >/dev/null 2>&1 || run_mount -t devpts -o gid=5,mode=620 devpts \"$CHROOT/dev/pts\" >/dev/null 2>&1 || true\n" +
            "            else\n" +
            "                run_mount -t devpts -o gid=5,mode=620 devpts \"$CHROOT/dev/pts\" >/dev/null 2>&1 || true\n" +
            "            fi\n" +
            "            ;;\n" +
            "    esac\n" +
            "    make_private_mount \"$CHROOT/dev/pts\"\n" +
            "    case \"$_dt_mnts\" in *\" $CHROOT/proc \"*) ;; *) run_mount -t proc proc \"$CHROOT/proc\" >/dev/null 2>&1 || true ;; esac\n" +
            "    case \"$_dt_mnts\" in *\" $CHROOT/sys \"*) ;; *) run_mount -t sysfs sysfs \"$CHROOT/sys\" >/dev/null 2>&1 || true ;; esac\n" +
            "    case \"$_dt_mnts\" in *\" $CHROOT/tmp \"*) ;; *) run_mount -t tmpfs -o mode=1777 tmpfs \"$CHROOT/tmp\" >/dev/null 2>&1 || true ;; esac\n" +
            "    case \"$_dt_mnts\" in *\" $CHROOT/dev/shm \"*) ;; *) run_mount -t tmpfs -o mode=1777 tmpfs \"$CHROOT/dev/shm\" >/dev/null 2>&1 || true ;; esac\n" +
            "\n" +
            "    case \"$_dt_mnts\" in\n" +
            "        *\" $CHROOT/sdcard \"*) ;;\n" +
            "        *)\n" +
            "            _dt_sd=''\n" +
            "            if [ -d /storage/emulated/0 ] && [ -n \"$(ls -A /storage/emulated/0 2>/dev/null)\" ]; then\n" +
            "                _dt_sd=/storage/emulated/0\n" +
            "            elif [ -d /data/media/0 ]; then\n" +
            "                _dt_sd=/data/media/0\n" +
            "            elif [ -d /storage/emulated/0 ]; then\n" +
            "                _dt_sd=/storage/emulated/0\n" +
            "            fi\n" +
            "            if [ -n \"$_dt_sd\" ]; then\n" +
            "                run_mount -o bind \"$_dt_sd\" \"$CHROOT/sdcard\" >/dev/null 2>&1 || true\n" +
            "                make_private_mount \"$CHROOT/sdcard\"\n" +
            "            fi\n" +
            "            ;;\n" +
            "    esac\n" +
            "\n" +
            "    case \"$_dt_mnts\" in\n" +
            "        *\" $CHROOT/external_sd \"*) ;;\n" +
            "        *)\n" +
            "            _dt_ext_sd=''\n" +
            "            for _d in /storage/????-????; do\n" +
            "                [ -d \"$_d\" ] && _dt_ext_sd=\"$_d\" && break\n" +
            "            done\n" +
            "            if [ -n \"$_dt_ext_sd\" ]; then\n" +
            "                run_mount -o bind \"$_dt_ext_sd\" \"$CHROOT/external_sd\" >/dev/null 2>&1 || true\n" +
            "                make_private_mount \"$CHROOT/external_sd\"\n" +
            "            fi\n" +
            "            ;;\n" +
            "    esac\n" +
            customMountSnippet +
            "}\n" +
            "\n" +
            buildChrootProcessHelpersSnippet() +
            "\n" +
            "umount_chroot() {\n" +
            "    if [ \"$1\" = 'force' ]; then\n" +
            "        stop_all_chroot_procs\n" +
            "    elif [ \"$1\" != 'clean' ]; then\n" +
            "        cleanup_orphans\n" +
            "    fi\n" +
            "    _dt_um=$(cat /proc/mounts 2>/dev/null || true)\n" +
            "    make_private_mount \"$CHROOT/dev/pts\"\n" +
            "    make_private_mount \"$CHROOT/dev\"\n" +
            "    make_private_mount \"$CHROOT/sdcard\"\n" +
            "    make_private_mount \"$CHROOT/external_sd\"\n" +
            customUmountSnippet +
            "    for sub in external_sd sdcard dev/shm dev/pts dev proc sys tmp; do\n" +
            "        _dt_tgt=\"$CHROOT/$sub\"\n" +
            "        case \"$_dt_um\" in\n" +
            "            *\" $_dt_tgt \"*)\n" +
            "                safe_umount_target \"$_dt_tgt\"\n" +
            "                ;;\n" +
            "        esac\n" +
            "    done\n" +
            "}\n" +
            "\n" +
            "cleanup_session() {\n" +
            "    [ \"$CLEANED_UP\" -eq 1 ] && return 0\n" +
            "    CLEANED_UP=1\n" +
            "    trap '' HUP INT TERM\n" +
            "    if [ -n \"$DEBIANTERM_RT\" ] && [ -x \"$DEBIANTERM_RT\" ]; then\n" +
            "        _dt_kf=''\n" +
            "        [ \"${DEBIANTERM_KILL_ALL_ON_EXIT:-0}\" = '1' ] && _dt_kf='--kill-all'\n" +
            "        _dt_ex=$(\"$DEBIANTERM_RT\" session-exit --chroot \"$CHROOT\" --session-dir \"$SESSION_DIR\" --session-id \"$SESSION_ID\" --owner-pid \"$$\" $_dt_kf 2>/dev/null) && {\n" +
            "            if [ \"${DEBIANTERM_KEEP_MOUNTED:-0}\" != '1' ]; then\n" +
            "                case \"$_dt_ex\" in\n" +
            "                    *'SHOULD_UMOUNT=1'*)\n" +
            "                        make_private_mount \"$CHROOT/dev/pts\"\n" +
            "                        make_private_mount \"$CHROOT/dev\"\n" +
            "                        make_private_mount \"$CHROOT/sdcard\"\n" +
            "                        make_private_mount \"$CHROOT/external_sd\"\n" +
            "                        printf '%s\\n' \"$_dt_ex\" | while IFS= read -r _dt_l; do\n" +
            "                            case \"$_dt_l\" in\n" +
            "                                UMOUNT=*)\n" +
            "                                    _dt_t=${_dt_l#UMOUNT=}\n" +
            "                                    safe_umount_target \"$_dt_t\"\n" +
            "                                    ;;\n" +
            "                            esac\n" +
            "                        done\n" +
            "                        rmdir \"$SESSION_DIR\" 2>/dev/null || true\n" +
            "                        ;;\n" +
            "                esac\n" +
            "            fi\n" +
            "            return 0\n" +
            "        }\n" +
            "    fi\n" +
            "    rm -f \"$SESSION_DIR/$$\" 2>/dev/null || true\n" +
            "    cleanup_session_procs\n" +
            "    _dt_rem=$(count_live_sessions)\n" +
            "    if [ \"$_dt_rem\" -eq 0 ]; then\n" +
            "        cleanup_orphans\n" +
            "        if [ \"${DEBIANTERM_KEEP_MOUNTED:-0}\" = '1' ]; then\n" +
            "            return 0\n" +
            "        fi\n" +
            "        if [ \"${DEBIANTERM_KILL_ALL_ON_EXIT:-0}\" = '1' ]; then\n" +
            "            umount_chroot force\n" +
            "            rmdir \"$SESSION_DIR\" 2>/dev/null || true\n" +
            "        else\n" +
            "            _dt_left=$(count_chroot_procs)\n" +
            "            if [ \"$_dt_left\" -eq 0 ]; then\n" +
            "                umount_chroot clean\n" +
            "                rmdir \"$SESSION_DIR\" 2>/dev/null || true\n" +
            "            fi\n" +
            "        fi\n" +
            "    fi\n" +
            "}\n" +
            "\n" +
            "_dt_guest_shell() {\n" +
            "    if [ -x \"$CHROOT/bin/bash\" ] || [ -x \"$CHROOT/usr/bin/bash\" ] || [ -L \"$CHROOT/bin/bash\" ]; then\n" +
            "        printf '/bin/bash'\n" +
            "    elif [ -x \"$CHROOT/bin/ash\" ] || [ -L \"$CHROOT/bin/ash\" ]; then\n" +
            "        printf '/bin/ash'\n" +
            "    else\n" +
            "        printf '/bin/sh'\n" +
            "    fi\n" +
            "}\n" +
            "\n" +
            "case \"$1\" in\n" +
            "    mount)\n" +
            "        mount_chroot\n" +
            "        echo \"Mounted $CHROOT\"\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    status)\n" +
            "        _dt_active=$(count_live_sessions)\n" +
            "        _dt_pcount=$(count_chroot_procs)\n" +
            "        if is_mounted \"$CHROOT/proc\"; then\n" +
            "            echo \"Debian chroot mounted ($CHROOT) - $_dt_active active session(s), $_dt_pcount process(es)\"\n" +
            "        else\n" +
            "            echo \"Debian chroot not mounted ($CHROOT) - $_dt_pcount process(es)\"\n" +
            "        fi\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    procs)\n" +
            "        if [ -n \"$DEBIANTERM_RT\" ] && [ -x \"$DEBIANTERM_RT\" ]; then\n" +
            "            exec \"$DEBIANTERM_RT\" procs --chroot \"$CHROOT\" --session-dir \"$SESSION_DIR\"\n" +
            "        fi\n" +
            "        list_chroot_procs\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    cleanup)\n" +
            "        if [ -n \"$DEBIANTERM_RT\" ] && [ -x \"$DEBIANTERM_RT\" ]; then\n" +
            "            exec \"$DEBIANTERM_RT\" cleanup --chroot \"$CHROOT\" --session-dir \"$SESSION_DIR\"\n" +
            "        fi\n" +
            "        cleanup_orphans\n" +
            "        echo \"REAPED=$LAST_REAPED_COUNT\"\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    stop|umount)\n" +
            "        clear_session_files\n" +
            "        umount_chroot force\n" +
            "        echo \"Unmounted $CHROOT\"\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    exec)\n" +
            "        shift\n" +
            "        mount_chroot\n" +
            "        register_session\n" +
            "        trap cleanup_session EXIT HUP INT TERM\n" +
            "        if [ \"$#\" -eq 1 ]; then\n" +
            "            _EXEC_CMD=\"$1\"\n" +
            "        else\n" +
            "            _EXEC_CMD=\"$*\"\n" +
            "        fi\n" +
            "        _GSH=$(_dt_guest_shell)\n" +
            "        RC=0\n" +
            "        env -i \\\n" +
            "            HOME=/root \\\n" +
            "            USER=root \\\n" +
            "            LOGNAME=root \\\n" +
            "            TERM=\"${TERM:-xterm-256color}\" \\\n" +
            "            COLORTERM=truecolor \\\n" +
            "            LANG=C.UTF-8 \\\n" +
            "            TMPDIR=/tmp \\\n" +
            "            DEBIANTERM_SESSION_ID=\"$SESSION_ID\" \\\n" +
            "            PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \\\n" +
            "            chroot \"$CHROOT\" \"$_GSH\" -lc \"$_EXEC_CMD\" || RC=$?\n" +
            "        cleanup_session\n" +
            "        exit \"$RC\"\n" +
            "        ;;\n" +
            "esac\n" +
            "\n" +
            "mount_chroot\n" +
            "register_session\n" +
            "trap cleanup_session EXIT HUP INT TERM\n" +
            "_GSH=$(_dt_guest_shell)\n" +
            "\n" +
            "RC=0\n" +
            "if [ -t 0 ] && [ -x \"$CHROOT/usr/bin/setsid\" ] && [ ! -L \"$CHROOT/usr/bin/setsid\" ]; then\n" +
            "    env -i \\\n" +
            "        HOME=/root \\\n" +
            "        USER=root \\\n" +
            "        LOGNAME=root \\\n" +
            "        TERM=\"${TERM:-xterm-256color}\" \\\n" +
            "        COLORTERM=truecolor \\\n" +
            "        LANG=C.UTF-8 \\\n" +
            "        TMPDIR=/tmp \\\n" +
            "        DEBIANTERM_SESSION_ID=\"$SESSION_ID\" \\\n" +
            "        PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \\\n" +
            "        chroot \"$CHROOT\" /usr/bin/setsid -w -c \"$_GSH\" -l || RC=$?\n" +
            "else\n" +
            "    env -i \\\n" +
            "        HOME=/root \\\n" +
            "        USER=root \\\n" +
            "        LOGNAME=root \\\n" +
            "        TERM=\"${TERM:-xterm-256color}\" \\\n" +
            "        COLORTERM=truecolor \\\n" +
            "        LANG=C.UTF-8 \\\n" +
            "        TMPDIR=/tmp \\\n" +
            "        DEBIANTERM_SESSION_ID=\"$SESSION_ID\" \\\n" +
            "        PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \\\n" +
            "        chroot \"$CHROOT\" \"$_GSH\" -l || RC=$?\n" +
            "fi\n" +
            "cleanup_session\n" +
            "exit \"$RC\"\n";
    }

    /**
     * Atomically upgrades an older DebianTerm-generated entry script in the background
     * (ONLY if it starts with "# Generated by DebianTerm" and lacks "# DT-ENTRY-V2").
     * Never touches custom user-authored scripts.
     */
    public static void upgradeGeneratedEntryScriptIfOutdatedAsync(final String chrootPath, final String scriptPath) {
        upgradeGeneratedEntryScriptIfOutdatedAsync(chrootPath, scriptPath, null);
    }

    public static void upgradeGeneratedEntryScriptIfOutdatedAsync(
        final String chrootPath,
        final String scriptPath,
        final List<SpaceBindMount> customMounts
    ) {
        if (scriptPath == null || scriptPath.trim().isEmpty()) return;
        final String key = normalizeChrootPath(chrootPath) + "|" + scriptPath.trim();
        synchronized (sCheckedUpgradeScripts) {
            if (!sCheckedUpgradeScripts.add(key)) {
                return;
            }
        }
        Thread t = new Thread(() -> {
            try {
                String suBin = resolveWorkingSuPath();
                String qScript = shellQuote(scriptPath.trim());
                String checkCmd =
                    "if [ -f " + qScript + " ] && head -n 4 " + qScript + " 2>/dev/null | grep -Fq '# Generated by DebianTerm' && " +
                    "! head -n 5 " + qScript + " 2>/dev/null | grep -Fq '" + ENTRY_SCRIPT_FAST_MARKER + "'; then echo NEED_UPGRADE; fi";
                ExecResult chk = execWithBinary(suBin, true, checkCmd, 6);
                if (!chk.isOk() || !chk.stdout.contains("NEED_UPGRADE")) {
                    return;
                }
                String content = generateEntryScript(chrootPath, customMounts);
                String qTmp = shellQuote(scriptPath.trim() + ".dt_tmp");
                String installCmd = "cat > " + qTmp + " && chmod 755 " + qTmp + " && mv -f " + qTmp + " " + qScript;
                execSuWithStdin(suBin, installCmd, content.getBytes(StandardCharsets.UTF_8), 10);
            } catch (Throwable ignored) {
            }
        }, "DebianTerm-UpgradeEntryScript");
        t.setDaemon(true);
        t.start();
    }

    public static ExecResult installEntryScript(String chrootPath, String scriptPath, boolean createBackup) {
        return installEntryScript(chrootPath, scriptPath, createBackup, null);
    }

    public static ExecResult installEntryScript(
        String chrootPath,
        String scriptPath,
        boolean createBackup,
        List<SpaceBindMount> customMounts
    ) {
        String suBin = resolveWorkingSuPath();
        String scriptContent = generateEntryScript(chrootPath, customMounts);
        File target = new File(scriptPath);
        String parentDir = target.getParent() != null ? target.getParent() : "/data/local/bin";
        String qScript = shellQuote(scriptPath);
        String qParent = shellQuote(parentDir);

        StringBuilder setupCmd = new StringBuilder();
        setupCmd.append("mkdir -p ").append(qParent);
        if (createBackup) {
            String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            String qBak = shellQuote(scriptPath + ".bak-" + ts);
            setupCmd.append(" && if [ -f ").append(qScript).append(" ]; then cp -a ").append(qScript).append(" ").append(qBak).append("; fi");
        }
        setupCmd.append(" && cat > ").append(qScript).append(" && chmod 755 ").append(qScript);

        ExecResult res = execSuWithStdin(suBin, setupCmd.toString(), scriptContent.getBytes(StandardCharsets.UTF_8), 15);
        invalidateStatusCache();
        return res;
    }

    public static String buildCleanupOrphansCommand(String chrootPath, String scriptPath) {
        String cleanPath = normalizeChrootPath(chrootPath);
        String qChroot = shellQuote(cleanPath);
        String qScript = shellQuote(scriptPath != null ? scriptPath : "");
        String sessionDir = "/data/local/debian".equals(cleanPath)
            ? "/dev/chroot_sessions"
            : "/dev/chroot_sessions/" + cleanPath.replaceAll("[^A-Za-z0-9._-]", "_");
        return "if [ -x " + qScript + " ] && grep -Eq '^[[:space:]]*cleanup\\)' " + qScript + " 2>/dev/null; then\n" +
            "    " + qScript + " cleanup\n" +
            "    exit $?\n" +
            "fi\n" +
            "CHROOT=" + qChroot + "\n" +
            "CHROOT_REAL=$(cd \"$CHROOT\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$CHROOT\")\n" +
            "SESSION_DIR=" + shellQuote(sessionDir) + "\n" +
            "SESSION_ID=''\n" +
            "LAST_REAPED_COUNT=0\n" +
            buildChrootProcessHelpersSnippet() +
            "cleanup_orphans\n" +
            "echo \"REAPED=$LAST_REAPED_COUNT\"\n";
    }

    public static ExecResult cleanupChrootOrphans(String chrootPath, String scriptPath) {
        String suBin = resolveWorkingSuPath();
        String rt = getRuntimeHelperPath();
        if (!rt.isEmpty()) {
            String cleanPath = normalizeChrootPath(chrootPath);
            String cmd = shellQuote(rt) + " cleanup --chroot " + shellQuote(cleanPath);
            ExecResult rtRes = execWithBinary(suBin, true, cmd, 15);
            if (rtRes.isOk() && rtRes.stdout.contains("REAPED=")) {
                invalidateStatusCache();
                return rtRes;
            }
        }
        ExecResult res = execWithBinary(suBin, true, buildCleanupOrphansCommand(chrootPath, scriptPath), 20);
        invalidateStatusCache();
        return res;
    }

    public static int parseReapedCount(String stdout) {
        if (stdout == null) return 0;
        for (String line : stdout.split("\\r?\\n")) {
            if (line.startsWith("REAPED=")) {
                try {
                    return Math.max(0, Integer.parseInt(line.substring("REAPED=".length()).trim()));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return 0;
    }

    /**
     * Generates a POSIX root script that gracefully stops one or more root-owned terminal session
     * PID trees (sending SIGHUP/SIGTERM to descendants first so the entry script's {@code trap
     * cleanup_session} runs cleanly, falling back to SIGKILL after {@code graceMs}).
     */
    public static String buildTerminateRootPidsCommand(List<Integer> pids, long graceMs) {
        StringBuilder validPids = new StringBuilder();
        if (pids != null) {
            for (Integer p : pids) {
                if (p != null && p > 1) {
                    if (validPids.length() > 0) validPids.append(' ');
                    validPids.append(p.intValue());
                }
            }
        }
        if (validPids.length() == 0) {
            return "exit 0\n";
        }
        long clampedMs = Math.max(200L, Math.min(5000L, graceMs));
        int ticks = (int) Math.max(2L, (clampedMs + 99L) / 100L);
        String rt = getRuntimeHelperPath();
        String rtFastPrefix = "";
        if (!rt.isEmpty()) {
            String csvPids = validPids.toString().replace(' ', ',');
            rtFastPrefix = "if [ -x " + shellQuote(rt) + " ]; then\n" +
                "  " + shellQuote(rt) + " kill-tree --pids " + shellQuote(csvPids) + " --grace-ms " + clampedMs + " && exit 0\n" +
                "fi\n";
        }
        return rtFastPrefix + "_dt_collect_desc() {\n" +
            "    _q=\"$1\"\n" +
            "    _out=''\n" +
            "    while [ -n \"$_q\" ]; do\n" +
            "        _next=''\n" +
            "        for _cur in $_q; do\n" +
            "            for _p in /proc/[0-9]*; do\n" +
            "                [ -r \"$_p/stat\" ] || continue\n" +
            "                _cpid=${_p#/proc/}\n" +
            "                [ \"$_cpid\" = \"$$\" ] && continue\n" +
            "                _st=$(cat \"$_p/stat\" 2>/dev/null) || continue\n" +
            "                _rest=${_st##*) }\n" +
            "                set -- $_rest\n" +
            "                if [ \"$2\" = \"$_cur\" ]; then\n" +
            "                    case \" $_out $1 \" in\n" +
            "                        *\" $_cpid \"*) ;;\n" +
            "                        *)\n" +
            "                            _out=\"$_cpid $_out\"\n" +
            "                            _next=\"$_next $_cpid\"\n" +
            "                            ;;\n" +
            "                    esac\n" +
            "                fi\n" +
            "            done\n" +
            "        done\n" +
            "        _q=\"$_next\"\n" +
            "    done\n" +
            "    printf '%s' \"$_out\"\n" +
            "}\n" +
            "_ROOT_PIDS='" + validPids + "'\n" +
            "_ALL_DESC=''\n" +
            "for _rp in $_ROOT_PIDS; do\n" +
            "    kill -0 \"$_rp\" 2>/dev/null || continue\n" +
            "    _d=$(_dt_collect_desc \"$_rp\")\n" +
            "    if [ -n \"$_d\" ]; then\n" +
            "        _ALL_DESC=\"$_ALL_DESC $_d\"\n" +
            "        kill -HUP $_d 2>/dev/null || true\n" +
            "        kill -TERM $_d 2>/dev/null || true\n" +
            "    fi\n" +
            "    kill -HUP \"-$_rp\" \"$_rp\" 2>/dev/null || true\n" +
            "    kill -TERM \"$_rp\" 2>/dev/null || true\n" +
            "done\n" +
            "_i=0\n" +
            "while [ \"$_i\" -lt " + ticks + " ]; do\n" +
            "    _alive=0\n" +
            "    for _rp in $_ROOT_PIDS; do\n" +
            "        if kill -0 \"$_rp\" 2>/dev/null; then _alive=1; break; fi\n" +
            "    done\n" +
            "    [ \"$_alive\" -eq 0 ] && break\n" +
            "    _i=$((_i + 1))\n" +
            "    sleep 0.1 2>/dev/null || sleep 1\n" +
            "done\n" +
            "for _rp in $_ROOT_PIDS; do\n" +
            "    if kill -0 \"$_rp\" 2>/dev/null; then\n" +
            "        _d2=$(_dt_collect_desc \"$_rp\")\n" +
            "        [ -n \"$_d2\" ] && kill -KILL $_d2 2>/dev/null || true\n" +
            "        kill -KILL \"-$_rp\" \"$_rp\" 2>/dev/null || true\n" +
            "    fi\n" +
            "done\n" +
            "for _dp in $_ALL_DESC; do\n" +
            "    kill -0 \"$_dp\" 2>/dev/null && kill -KILL \"$_dp\" 2>/dev/null || true\n" +
            "done\n";
    }

    public static void terminateRootSessionPidsAsync(final List<Integer> pids, final long graceMs) {
        if (pids == null || pids.isEmpty()) return;
        final List<Integer> snapshot = new ArrayList<>(pids);
        Thread t = new Thread(() -> {
            try {
                String cmd = buildTerminateRootPidsCommand(snapshot, graceMs);
                int timeoutSec = (int) Math.max(6L, (graceMs / 1000L) + 5L);
                execSu(cmd, timeoutSec, true);
            } catch (Throwable ignored) {
            }
        }, "DebianTerm-RootSessionReap");
        t.setDaemon(true);
        t.start();
    }

    public static ExecResult unmountChroot(String chrootPath, String scriptPath) {
        String suBin = resolveWorkingSuPath();
        String cleanPath = normalizeChrootPath(chrootPath);
        String qChroot = shellQuote(cleanPath);
        String qScript = shellQuote(scriptPath != null ? scriptPath : "");
        String sessionDir = "/data/local/debian".equals(cleanPath)
            ? "/dev/chroot_sessions"
            : "/dev/chroot_sessions/" + cleanPath.replaceAll("[^A-Za-z0-9._-]", "_");

        String rt = getRuntimeHelperPath();
        String rtFast = "";
        if (!rt.isEmpty()) {
            rtFast =
                "if [ -x " + shellQuote(rt) + " ]; then\n" +
                "  _ex=$(" + shellQuote(rt) + " session-exit --chroot " + qChroot + " --session-dir " + shellQuote(sessionDir) + " --kill-all 2>/dev/null) && {\n" +
                "    for _p in " + qChroot + "/dev/pts " + qChroot + "/dev " + qChroot + "/sdcard " + qChroot + "/external_sd; do\n" +
                "      mount -o private none \"$_p\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$_p\" >/dev/null 2>&1 || mount --make-rprivate \"$_p\" >/dev/null 2>&1 || true\n" +
                "    done\n" +
                "    printf '%s\\n' \"$_ex\" | while IFS= read -r _l; do\n" +
                "      case \"$_l\" in\n" +
                "        UMOUNT=*)\n" +
                "          _t=${_l#UMOUNT=}\n" +
                "          mount -o private none \"$_t\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$_t\" >/dev/null 2>&1 || mount --make-rprivate \"$_t\" >/dev/null 2>&1 || true\n" +
                "          _try=0\n" +
                "          while [ \"$_try\" -lt 4 ] && grep -Fq \" $_t \" /proc/mounts 2>/dev/null; do\n" +
                "            if ! umount \"$_t\" 2>/dev/null; then umount -l \"$_t\" 2>/dev/null || true; break; fi\n" +
                "            _try=$((_try + 1))\n" +
                "          done\n" +
                "          ;;\n" +
                "      esac\n" +
                "    done\n" +
                "    rmdir " + shellQuote(sessionDir) + " 2>/dev/null || true\n" +
                "    echo " + shellQuote(AppI18n.tr("Desmontaje completado.", "Unmount completed.")) + "\n" +
                "    exit 0\n" +
                "  }\n" +
                "fi\n";
        }

        String cmd =
            rtFast +
            "CHROOT=" + qChroot + "\n" +
            "CHROOT_REAL=$(cd \"$CHROOT\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$CHROOT\")\n" +
            "SESSION_DIR=" + shellQuote(sessionDir) + "\n" +
            "SESSION_ID=''\n" +
            "LAST_REAPED_COUNT=0\n" +
            buildChrootProcessHelpersSnippet() +
            "if [ -x " + qScript + " ]; then " + qScript + " umount >/dev/null 2>&1 || true; fi\n" +
            "clear_session_files\n" +
            "stop_all_chroot_procs\n" +
            "for _p in \"$CHROOT/dev/pts\" \"$CHROOT/dev\" \"$CHROOT/sdcard\" \"$CHROOT/external_sd\"; do\n" +
            "  mount -o private none \"$_p\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$_p\" >/dev/null 2>&1 || mount --make-rprivate \"$_p\" >/dev/null 2>&1 || true\n" +
            "done\n" +
            "for sub in external_sd sdcard dev/shm dev/pts dev proc sys tmp; do\n" +
            "  tgt=\"$CHROOT/$sub\"\n" +
            "  _try=0\n" +
            "  while [ \"$_try\" -lt 4 ] && grep -Fq \" $tgt \" /proc/mounts 2>/dev/null; do\n" +
            "    mount -o private none \"$tgt\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$tgt\" >/dev/null 2>&1 || mount --make-rprivate \"$tgt\" >/dev/null 2>&1 || true\n" +
            "    if ! umount \"$tgt\" 2>/dev/null; then umount -l \"$tgt\" 2>/dev/null || true; break; fi\n" +
            "    _try=$((_try + 1))\n" +
            "  done\n" +
            "done\n" +
            "echo " + shellQuote(AppI18n.tr("Desmontaje completado.", "Unmount completed."));
        ExecResult res = execWithBinary(suBin, true, cmd, 25);
        invalidateStatusCache();
        return res;
    }

    public static String shellQuote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
