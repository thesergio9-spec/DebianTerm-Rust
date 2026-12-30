package com.debianchroot.term;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Native DebianTerm Root Space Importer.
 *
 * Discovers and imports existing Linux rootfs images (.img ext4 sparse) or directories
 * (including stopped Droidspaces containers, unregistered /data/local/debian-containers
 * spaces, or standalone .img files in /sdcard/Download) into 100% native DebianTerm
 * managed containers under {@link RootContainerManager#BASE_CONTAINERS_DIR}.
 *
 * Performance & safety invariants:
 * - IMG -> IMG Copy uses native Safe-Rust {@code libdebianterm_rt.so copy-sparse} (block-level
 *   64 KiB zero-skipping sparse copy): 10x-30x faster than file-by-file cp, preserves all
 *   hardlinks/permissions/sockets/inodes bit-for-bit, and optionally expands with resize2fs.
 * - Pre-checks available /data free space before copying and cleans partial files on error.
 * - Never mounts or modifies an active/loop-attached .img (prevents ext4 corruption).
 * - Never moves or modifies the legacy /data/local/debian primary chroot.
 * - Automatically repairs dangling systemd-resolved /etc/resolv.conf symlinks from Droidspaces.
 * - Rolls back Move operations if rootfs validation fails.
 */
public final class SpaceImportManager {

    public static final String MODE_COPY = "copy";
    public static final String MODE_MOVE = "move";
    public static final String MODE_ADOPT = "adopt";

    public static final String ORIGIN_DROIDSPACES = "droidspaces";
    public static final String ORIGIN_DEBIANTERM_UNREGISTERED = "debianterm";
    public static final String ORIGIN_STANDALONE_IMG = "img";
    public static final String ORIGIN_MANUAL = "manual";

    private static final String MARKER_BEGIN = "===DT_IMP_BEGIN===";
    private static final String MARKER_END = "===DT_IMP_END===";

    private SpaceImportManager() {}

    public static final class ImportCandidate {
        public final String sourceOrigin;
        public final String suggestedName;
        public final String sourcePath;
        public final String sourceType;
        public final String sizeUsed;
        public final String sizeVirtual;
        public final int usedSizeMb;
        public final int virtualSizeMb;
        public final String distroHint;
        public final boolean activeOrMounted;
        public final String containerDir;

        public ImportCandidate(
            String sourceOrigin,
            String suggestedName,
            String sourcePath,
            String sourceType,
            String sizeUsed,
            String sizeVirtual,
            int virtualSizeMb,
            String distroHint,
            boolean activeOrMounted,
            String containerDir
        ) {
            this(sourceOrigin, suggestedName, sourcePath, sourceType,
                sizeUsed, sizeVirtual, 0, virtualSizeMb, distroHint, activeOrMounted, containerDir);
        }

        public ImportCandidate(
            String sourceOrigin,
            String suggestedName,
            String sourcePath,
            String sourceType,
            String sizeUsed,
            String sizeVirtual,
            int usedSizeMb,
            int virtualSizeMb,
            String distroHint,
            boolean activeOrMounted,
            String containerDir
        ) {
            this.sourceOrigin = sourceOrigin != null ? sourceOrigin : ORIGIN_MANUAL;
            this.suggestedName = (suggestedName != null && !suggestedName.trim().isEmpty())
                ? suggestedName.trim()
                : deriveSuggestedName(sourcePath);
            this.sourcePath = normalizePath(sourcePath);
            this.sourceType = RootContainerManager.TYPE_IMG.equals(sourceType)
                ? RootContainerManager.TYPE_IMG
                : RootContainerManager.TYPE_DIR;
            this.sizeUsed = sizeUsed != null ? sizeUsed.trim() : "";
            this.sizeVirtual = sizeVirtual != null ? sizeVirtual.trim() : "";
            this.usedSizeMb = Math.max(0, usedSizeMb);
            this.virtualSizeMb = Math.max(0, virtualSizeMb);
            this.distroHint = distroHint != null ? distroHint.trim() : "";
            this.activeOrMounted = activeOrMounted;
            this.containerDir = containerDir != null ? normalizePath(containerDir) : "";
        }

        public boolean isImage() {
            return RootContainerManager.TYPE_IMG.equals(sourceType);
        }

        public boolean canAdoptInPlace() {
            return ORIGIN_DEBIANTERM_UNREGISTERED.equals(sourceOrigin)
                && RootContainerManager.isSafeManagedPath(sourcePath);
        }

        public String getOriginBadge() {
            if (ORIGIN_DROIDSPACES.equals(sourceOrigin)) return "Droidspaces";
            if (ORIGIN_DEBIANTERM_UNREGISTERED.equals(sourceOrigin)) {
                return AppI18n.tr("Sin registrar", "Unregistered");
            }
            if (ORIGIN_STANDALONE_IMG.equals(sourceOrigin)) {
                return AppI18n.tr("Imagen .img", ".img Disk");
            }
            return AppI18n.tr("Manual", "Manual");
        }

        public String getSizeSummary() {
            if (isImage()) {
                String usedLbl = usedSizeMb > 0 ? formatPreciseMb(usedSizeMb) : sizeUsed;
                String virtLbl = virtualSizeMb > 0 ? formatPreciseMb(virtualSizeMb) : sizeVirtual;
                if (!usedLbl.isEmpty() && !virtLbl.isEmpty()) {
                    return AppI18n.trf("%s usados · %s cap.", "%s used · %s cap.", usedLbl, virtLbl);
                }
                if (!virtLbl.isEmpty()) {
                    return AppI18n.trf("%s cap.", "%s cap.", virtLbl);
                }
                if (!usedLbl.isEmpty()) return usedLbl;
                return "ext4 .img";
            }
            return !sizeUsed.isEmpty() ? sizeUsed : AppI18n.tr("Carpeta", "Directory");
        }
    }

    public static final class ImportResult {
        public final boolean success;
        public final RootContainerManager.ContainerSpec finalSpec;
        public final String detectedPrettyName;
        public final String message;
        public final String logs;

        public ImportResult(
            boolean success,
            RootContainerManager.ContainerSpec finalSpec,
            String detectedPrettyName,
            String message,
            String logs
        ) {
            this.success = success;
            this.finalSpec = finalSpec;
            this.detectedPrettyName = detectedPrettyName != null ? detectedPrettyName : "";
            this.message = message != null ? message : "";
            this.logs = logs != null ? logs : "";
        }
    }

    // -------------------------------------------------------------------------
    // Validation, Normalization & Formatting Helpers
    // -------------------------------------------------------------------------

    static String normalizePath(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        while (t.length() > 1 && t.endsWith("/")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }

    public static String formatPreciseMb(int mb) {
        if (mb <= 0) return "";
        if (mb < 1024) {
            return mb + " MB";
        }
        if (mb % 1024 == 0) {
            return (mb / 1024) + " GB";
        }
        return String.format(Locale.US, "%.1f GB", mb / 1024.0);
    }

    public static String deriveSuggestedName(String path) {
        String p = normalizePath(path);
        if (p.isEmpty()) return "imported-linux";
        File f = new File(p);
        String bn = f.getName();
        if (bn.endsWith(".img") && bn.length() > 4) {
            String stem = bn.substring(0, bn.length() - 4);
            if ("rootfs".equalsIgnoreCase(stem) || "system".equalsIgnoreCase(stem) || "disk".equalsIgnoreCase(stem)) {
                File parent = f.getParentFile();
                if (parent != null && parent.getName() != null && !parent.getName().isEmpty()) {
                    return parent.getName();
                }
            }
            return stem;
        }
        if ("rootfs".equalsIgnoreCase(bn) || "mnt".equalsIgnoreCase(bn)) {
            File parent = f.getParentFile();
            if (parent != null && parent.getName() != null && !parent.getName().isEmpty()) {
                return parent.getName();
            }
        }
        return bn;
    }

    /**
     * Validates that a source path for import is absolute, free of traversal/control chars,
     * and never points to critical top-level Android system roots.
     */
    public static boolean isValidSourcePath(String raw) {
        String p = normalizePath(raw);
        if (p.isEmpty() || !p.startsWith("/")) return false;
        if (p.indexOf('\0') >= 0 || p.indexOf('\n') >= 0 || p.indexOf('\r') >= 0) return false;
        String[] segs = p.split("/");
        int depth = 0;
        for (String seg : segs) {
            if (seg.isEmpty()) continue;
            if ("..".equals(seg) || ".".equals(seg)) return false;
            depth++;
        }
        if (depth < 2) return false;
        if ("/data/local".equals(p)
            || "/data/media".equals(p)
            || "/data/media/0".equals(p)
            || "/storage/emulated".equals(p)
            || "/storage/emulated/0".equals(p)
            || "/sdcard".equals(p)
            || p.startsWith("/system/")
            || p.startsWith("/vendor/")
            || p.startsWith("/apex/")
            || p.startsWith("/proc/")
            || p.startsWith("/sys/")
            || p.startsWith("/dev/")) {
            return false;
        }
        return true;
    }

    /**
     * Move is stricter than Copy: additionally forbids moving the user's legacy primary chroot
     * (/data/local/debian) or anything inside it.
     */
    public static boolean isMoveAllowedForPath(String raw) {
        if (!isValidSourcePath(raw)) return false;
        String p = normalizePath(raw);
        if ("/data/local/debian".equals(p) || p.startsWith("/data/local/debian/")) {
            return false;
        }
        if (RootContainerManager.BASE_CONTAINERS_DIR.equals(p)) {
            return false;
        }
        return true;
    }

    /**
     * Maps an /etc/os-release PRETTY_NAME or raw hint into a normalized DebianTerm release key.
     */
    public static String detectDistroReleaseFromHint(String rawHint) {
        if (rawHint == null || rawHint.trim().isEmpty()) {
            return TerminalSettings.DEFAULT_DEBIAN_RELEASE;
        }
        String low = rawHint.trim().toLowerCase(Locale.US);
        if (low.contains("trixie") || low.contains("debian gnu/linux 13") || low.contains("debian 13")) {
            return ChrootInstaller.DISTRO_DEBIAN_13;
        }
        if (low.contains("bookworm") || low.contains("debian gnu/linux 12") || low.contains("debian 12")) {
            return ChrootInstaller.DISTRO_DEBIAN_12;
        }
        if (low.contains("ubuntu")) {
            if (low.contains("noble") || low.contains("24.04")) return ChrootInstaller.DISTRO_UBUNTU_24;
            if (low.contains("jammy") || low.contains("22.04")) return "ubuntu:jammy";
            if (low.contains("plucky") || low.contains("25.04")) return "ubuntu:plucky";
            return ChrootInstaller.DISTRO_UBUNTU_24;
        }
        if (low.contains("alpine")) {
            return ChrootInstaller.DISTRO_ALPINE_LATEST;
        }
        if (low.contains("arch")) {
            return ChrootInstaller.DISTRO_ARCH_CURRENT;
        }
        if (low.contains("kali")) {
            return "kali:rolling";
        }
        if (low.contains("fedora")) {
            return "fedora:latest";
        }
        if (low.contains("debian") && (low.contains("sid") || low.contains("forky"))) {
            return ChrootInstaller.DISTRO_DEBIAN_13;
        }
        return TerminalSettings.DEFAULT_DEBIAN_RELEASE;
    }

    // -------------------------------------------------------------------------
    // Auto-Discovery & Single-Path Probe Builders + Parser (Read-Only Root)
    // -------------------------------------------------------------------------

    private static String buildDiscoveryHelpersSnippet() {
        return "if [ \"$(id -u)\" != '0' ]; then exit 13; fi\n" +
            "LO_CACHE=$(losetup -a 2>/dev/null || true)\n" +
            "DS_PROCS=$( (ps -A -w -o ARGS= 2>/dev/null || ps -ef 2>/dev/null || true) | grep -E '[d]s-monitor|[d]roidspaces.*(start|--config)' 2>/dev/null || true )\n" +
            "is_linux_rootfs_dir() {\n" +
            "  _d=\"$1\"\n" +
            "  [ -d \"$_d\" ] || return 1\n" +
            "  ( [ -x \"$_d/bin/bash\" ] || [ -x \"$_d/usr/bin/bash\" ] || [ -x \"$_d/bin/ash\" ] || [ -x \"$_d/bin/sh\" ] || [ -x \"$_d/bin/busybox\" ] || [ -L \"$_d/bin/sh\" ] ) || return 1\n" +
            "  ( [ -f \"$_d/etc/os-release\" ] || [ -f \"$_d/usr/lib/os-release\" ] || [ -f \"$_d/etc/debian_version\" ] || [ -f \"$_d/etc/alpine-release\" ] || [ -f \"$_d/etc/arch-release\" ] ) || return 1\n" +
            "  return 0\n" +
            "}\n" +
            "is_ext_img() {\n" +
            "  _f=\"$1\"\n" +
            "  [ -f \"$_f\" ] || return 1\n" +
            "  if command -v blkid >/dev/null 2>&1; then\n" +
            "    blkid \"$_f\" 2>/dev/null | grep -qiE 'TYPE=\"?ext[234]' && return 0\n" +
            "  fi\n" +
            "  if command -v dd >/dev/null 2>&1 && command -v od >/dev/null 2>&1; then\n" +
            "    _mg=$(dd if=\"$_f\" bs=1 skip=1080 count=2 2>/dev/null | od -An -tx1 2>/dev/null | tr -d ' \\t\\r\\n')\n" +
            "    [ \"$_mg\" = '53ef' ] && return 0\n" +
            "  fi\n" +
            "  return 1\n" +
            "}\n" +
            "read_distro_dir() {\n" +
            "  _d=\"$1\"\n" +
            "  if [ -f \"$_d/etc/os-release\" ]; then\n" +
            "    sed -n 's/^PRETTY_NAME=\"\\(.*\\)\"/\\1/p' \"$_d/etc/os-release\" 2>/dev/null | head -n 1\n" +
            "  elif [ -f \"$_d/etc/debian_version\" ]; then\n" +
            "    printf 'Debian %s' \"$(head -n 1 \"$_d/etc/debian_version\" 2>/dev/null)\"\n" +
            "  elif [ -f \"$_d/etc/alpine-release\" ]; then\n" +
            "    printf 'Alpine Linux %s' \"$(head -n 1 \"$_d/etc/alpine-release\" 2>/dev/null)\"\n" +
            "  elif [ -f \"$_d/etc/arch-release\" ]; then\n" +
            "    printf 'Arch Linux'\n" +
            "  fi\n" +
            "}\n" +
            "emit_candidate() {\n" +
            "  _orig=\"$1\"; _name=\"$2\"; _path=\"$3\"; _type=\"$4\"; _cdir=\"$5\"; _dhint=\"$6\"\n" +
            "  _act=0; _used=''; _virt=''; _umb=0; _vmb=0\n" +
            "  if [ \"$_type\" = 'img' ]; then\n" +
            "    if printf '%s\\n' \"$LO_CACHE\" | grep -Fq \"$_path\"; then _act=1; fi\n" +
            "    if [ \"$_act\" -eq 0 ] && command -v losetup >/dev/null 2>&1; then\n" +
            "      [ -n \"$(losetup -j \"$_path\" 2>/dev/null)\" ] && _act=1\n" +
            "    fi\n" +
            "    if [ \"$_act\" -eq 0 ] && [ -n \"$_cdir\" ] && printf '%s\\n' \"$DS_PROCS\" | grep -Fq \"$_cdir\"; then _act=1; fi\n" +
            "    _used=$(du -sh \"$_path\" 2>/dev/null | awk '{print $1}')\n" +
            "    _virt=$(ls -lh \"$_path\" 2>/dev/null | awk '{print $5}')\n" +
            "    _st=$(stat -c '%s %b' \"$_path\" 2>/dev/null || echo '0 0')\n" +
            "    _bytes=${_st%% *}; _blks=${_st##* }\n" +
            "    case \"$_bytes\" in ''|*[!0-9]*) _bytes=0 ;; esac\n" +
            "    case \"$_blks\" in ''|*[!0-9]*) _blks=0 ;; esac\n" +
            "    _vmb=$(awk -v b=\"$_bytes\" 'BEGIN{if(b>0) printf \"%d\", int((b+1048575)/1048576); else print 0}' 2>/dev/null || echo 0)\n" +
            "    _umb=$(awk -v k=\"$_blks\" 'BEGIN{if(k>0) printf \"%d\", int((k+2047)/2048); else print 0}' 2>/dev/null || echo 0)\n" +
            "  else\n" +
            "    if grep -Fq \" $_path/proc \" /proc/mounts /proc/1/mountinfo 2>/dev/null || grep -Fq \" $_path \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then _act=1; fi\n" +
            "    if [ \"$_act\" -eq 0 ] && [ -n \"$_cdir\" ] && printf '%s\\n' \"$DS_PROCS\" | grep -Fq \"$_cdir\"; then _act=1; fi\n" +
            "    if [ -z \"$_dhint\" ]; then _dhint=$(read_distro_dir \"$_path\"); fi\n" +
            "    if command -v timeout >/dev/null 2>&1; then\n" +
            "      _used=$(timeout 6 du -shx \"$_path\" 2>/dev/null | awk '{print $1}' || true)\n" +
            "    else\n" +
            "      _used=$(du -shx \"$_path\" 2>/dev/null | awk '{print $1}' || true)\n" +
            "    fi\n" +
            "  fi\n" +
            "  echo " + ChrootManager.shellQuote(MARKER_BEGIN) + "\n" +
            "  printf 'ORIGIN=%s\\n' \"$_orig\"\n" +
            "  printf 'NAME=%s\\n' \"$_name\"\n" +
            "  printf 'PATH=%s\\n' \"$_path\"\n" +
            "  printf 'TYPE=%s\\n' \"$_type\"\n" +
            "  printf 'USED=%s\\n' \"$_used\"\n" +
            "  printf 'VIRT=%s\\n' \"$_virt\"\n" +
            "  printf 'USED_MB=%s\\n' \"$_umb\"\n" +
            "  printf 'VIRT_MB=%s\\n' \"$_vmb\"\n" +
            "  printf 'DISTRO=%s\\n' \"$_dhint\"\n" +
            "  printf 'ACTIVE=%s\\n' \"$_act\"\n" +
            "  printf 'CDIR=%s\\n' \"$_cdir\"\n" +
            "  echo " + ChrootManager.shellQuote(MARKER_END) + "\n" +
            "}\n";
    }

    /**
     * Builds a read-only single-shot root script that discovers importable Linux spaces:
     * 1) Droidspaces containers (/data/local/Droidspaces/Containers/* and /data/local/droidspaces/*)
     * 2) Unregistered spaces already inside /data/local/debian-containers/
     * 3) Standalone ext2/ext3/ext4 .img files in /sdcard/Download and /data/local/tmp
     */
    public static String buildDiscoverImportablesCommand() {
        return buildDiscoveryHelpersSnippet() +
            "read_cfg_key() {\n" +
            "  _cfg=\"$1\"; _keys=\"$2\"\n" +
            "  awk -F= -v keys=\"$_keys\" 'BEGIN{n=split(keys,ka,\",\")} {\n" +
            "    k=tolower($1); gsub(/^[ \\t]+|[ \\t]+$/,\"\",k);\n" +
            "    for(i=1;i<=n;i++) if(k==ka[i]) {\n" +
            "      sub(/^[^=]*=/,\"\"); gsub(/^[ \\t\"\\x27\\r]+|[ \\t\"\\x27\\r]+$/,\"\"); print; exit\n" +
            "    }\n" +
            "  }' \"$_cfg\" 2>/dev/null || true\n" +
            "}\n" +
            "for _dsbase in /data/local/Droidspaces/Containers /data/local/droidspaces; do\n" +
            "  [ -d \"$_dsbase\" ] || continue\n" +
            "  for _d in \"$_dsbase\"/*; do\n" +
            "    [ -d \"$_d\" ] || continue\n" +
            "    _bn=$(basename \"$_d\")\n" +
            "    _cname=\"$_bn\"; _cfg_root=''; _cfg_distro=''\n" +
            "    if [ -f \"$_d/container.config\" ]; then\n" +
            "      _v=$(read_cfg_key \"$_d/container.config\" 'name,hostname')\n" +
            "      [ -n \"$_v\" ] && _cname=\"$_v\"\n" +
            "      _cfg_root=$(read_cfg_key \"$_d/container.config\" 'rootfs_path,rootfs_img,rootfs,image')\n" +
            "      case \"$_cfg_root\" in ''|/*) ;; *) _cfg_root=\"$_d/$_cfg_root\" ;; esac\n" +
            "      _cfg_distro=$(read_cfg_key \"$_d/container.config\" 'distro,os')\n" +
            "    fi\n" +
            "    _found=0\n" +
            "    if [ -n \"$_cfg_root\" ] && [ -f \"$_cfg_root\" ]; then\n" +
            "      emit_candidate droidspaces \"$_cname\" \"$_cfg_root\" img \"$_d\" \"$_cfg_distro\"\n" +
            "      _found=1\n" +
            "    elif [ -n \"$_cfg_root\" ] && is_linux_rootfs_dir \"$_cfg_root\"; then\n" +
            "      emit_candidate droidspaces \"$_cname\" \"$_cfg_root\" dir \"$_d\" \"$_cfg_distro\"\n" +
            "      _found=1\n" +
            "    elif [ -f \"$_d/rootfs.img\" ]; then\n" +
            "      emit_candidate droidspaces \"$_cname\" \"$_d/rootfs.img\" img \"$_d\" \"$_cfg_distro\"\n" +
            "      _found=1\n" +
            "    else\n" +
            "      for _imgf in \"$_d\"/*.img; do\n" +
            "        if [ -f \"$_imgf\" ] && is_ext_img \"$_imgf\"; then\n" +
            "          emit_candidate droidspaces \"$_cname\" \"$_imgf\" img \"$_d\" \"$_cfg_distro\"\n" +
            "          _found=1\n" +
            "          break\n" +
            "        fi\n" +
            "      done\n" +
            "    fi\n" +
            "    if [ \"$_found\" -eq 0 ]; then\n" +
            "      if is_linux_rootfs_dir \"$_d/rootfs\"; then\n" +
            "        emit_candidate droidspaces \"$_cname\" \"$_d/rootfs\" dir \"$_d\" \"$_cfg_distro\"\n" +
            "      elif is_linux_rootfs_dir \"$_d\"; then\n" +
            "        emit_candidate droidspaces \"$_cname\" \"$_d\" dir \"$_d\" \"$_cfg_distro\"\n" +
            "      fi\n" +
            "    fi\n" +
            "  done\n" +
            "done\n" +
            "if [ -d " + ChrootManager.shellQuote(RootContainerManager.BASE_CONTAINERS_DIR) + " ]; then\n" +
            "  for _imgf in " + ChrootManager.shellQuote(RootContainerManager.BASE_CONTAINERS_DIR) + "/*.img; do\n" +
            "    [ -f \"$_imgf\" ] || continue\n" +
            "    _stem=$(basename \"$_imgf\" .img)\n" +
            "    emit_candidate debianterm \"$_stem\" \"$_imgf\" img " + ChrootManager.shellQuote(RootContainerManager.BASE_CONTAINERS_DIR) + " ''\n" +
            "  done\n" +
            "  for _sub in " + ChrootManager.shellQuote(RootContainerManager.BASE_CONTAINERS_DIR) + "/*; do\n" +
            "    [ -d \"$_sub\" ] || continue\n" +
            "    if is_linux_rootfs_dir \"$_sub/rootfs\"; then\n" +
            "      _stem=$(basename \"$_sub\")\n" +
            "      emit_candidate debianterm \"$_stem\" \"$_sub/rootfs\" dir \"$_sub\" ''\n" +
            "    fi\n" +
            "  done\n" +
            "fi\n" +
            "for _sdir in /sdcard/Download /data/local/tmp; do\n" +
            "  [ -d \"$_sdir\" ] || continue\n" +
            "  for _imgf in \"$_sdir\"/*.img; do\n" +
            "    [ -f \"$_imgf\" ] || continue\n" +
            "    if is_ext_img \"$_imgf\"; then\n" +
            "      _stem=$(basename \"$_imgf\" .img)\n" +
            "      emit_candidate img \"$_stem\" \"$_imgf\" img \"$_sdir\" ''\n" +
            "    fi\n" +
            "  done\n" +
            "done\n";
    }

    /**
     * Builds a fast read-only single-path probe script so manual paths typed by the user
     * report their exact size, type (.img vs DIR), distro hint, and active/mounted status.
     */
    public static String buildProbeSinglePathCommand(String sourcePath) {
        String clean = normalizePath(sourcePath);
        if (!isValidSourcePath(clean)) {
            throw new IllegalArgumentException("Invalid source path: " + sourcePath);
        }
        String qPath = ChrootManager.shellQuote(clean);
        String qName = ChrootManager.shellQuote(deriveSuggestedName(clean));
        String origin = RootContainerManager.isSafeManagedPath(clean)
            ? ORIGIN_DEBIANTERM_UNREGISTERED
            : (clean.toLowerCase(Locale.US).contains("droidspaces") ? ORIGIN_DROIDSPACES : ORIGIN_MANUAL);
        return buildDiscoveryHelpersSnippet() +
            "_P=" + qPath + "\n" +
            "_PAR=$(dirname \"$_P\")\n" +
            "if [ -f \"$_P\" ]; then\n" +
            "  emit_candidate " + ChrootManager.shellQuote(origin) + " " + qName + " \"$_P\" img \"$_PAR\" ''\n" +
            "elif [ -d \"$_P\" ]; then\n" +
            "  if is_linux_rootfs_dir \"$_P\"; then\n" +
            "    emit_candidate " + ChrootManager.shellQuote(origin) + " " + qName + " \"$_P\" dir \"$_PAR\" ''\n" +
            "  elif [ -f \"$_P/rootfs.img\" ]; then\n" +
            "    emit_candidate " + ChrootManager.shellQuote(origin) + " " + qName + " \"$_P/rootfs.img\" img \"$_P\" ''\n" +
            "  elif is_linux_rootfs_dir \"$_P/rootfs\"; then\n" +
            "    emit_candidate " + ChrootManager.shellQuote(origin) + " " + qName + " \"$_P/rootfs\" dir \"$_P\" ''\n" +
            "  else\n" +
            "    echo 'PROBE_INVALID_DIR' >&2; exit 22\n" +
            "  fi\n" +
            "else\n" +
            "  echo 'PROBE_NOT_FOUND' >&2; exit 2\n" +
            "fi\n";
    }

    public static List<ImportCandidate> parseDiscoverOutput(
        String stdout,
        List<RootContainerManager.ContainerSpec> alreadyRegistered
    ) {
        if (stdout == null || stdout.isEmpty()) return Collections.emptyList();

        Set<String> registeredPaths = new HashSet<>();
        if (alreadyRegistered != null) {
            for (RootContainerManager.ContainerSpec s : alreadyRegistered) {
                if (s == null) continue;
                if (s.imagePath != null && !s.imagePath.isEmpty()) {
                    registeredPaths.add(normalizePath(s.imagePath));
                }
                if (s.rootfsPath != null && !s.rootfsPath.isEmpty()) {
                    registeredPaths.add(normalizePath(s.rootfsPath));
                }
            }
        }

        Map<String, ImportCandidate> byPath = new LinkedHashMap<>();
        boolean inBlock = false;
        String origin = "";
        String name = "";
        String path = "";
        String type = "";
        String used = "";
        String virt = "";
        int usedMb = 0;
        int virtMb = 0;
        String distro = "";
        boolean active = false;
        String cdir = "";

        for (String rawLine : stdout.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (MARKER_BEGIN.equals(line)) {
                inBlock = true;
                origin = "";
                name = "";
                path = "";
                type = "";
                used = "";
                virt = "";
                usedMb = 0;
                virtMb = 0;
                distro = "";
                active = false;
                cdir = "";
                continue;
            }
            if (MARKER_END.equals(line)) {
                if (inBlock && isValidSourcePath(path)) {
                    String norm = normalizePath(path);
                    boolean skip = ORIGIN_DEBIANTERM_UNREGISTERED.equals(origin) && registeredPaths.contains(norm);
                    if (!skip && !byPath.containsKey(norm)) {
                        byPath.put(norm, new ImportCandidate(
                            origin, name, norm, type, used, virt, usedMb, virtMb, distro, active, cdir
                        ));
                    }
                }
                inBlock = false;
                continue;
            }
            if (!inBlock) continue;
            if (line.startsWith("ORIGIN=")) origin = line.substring("ORIGIN=".length()).trim();
            else if (line.startsWith("NAME=")) name = line.substring("NAME=".length()).trim();
            else if (line.startsWith("PATH=")) path = line.substring("PATH=".length()).trim();
            else if (line.startsWith("TYPE=")) type = line.substring("TYPE=".length()).trim();
            else if (line.startsWith("USED=")) used = line.substring("USED=".length()).trim();
            else if (line.startsWith("VIRT=")) virt = line.substring("VIRT=".length()).trim();
            else if (line.startsWith("USED_MB=")) {
                try {
                    usedMb = Math.max(0, Integer.parseInt(line.substring("USED_MB=".length()).trim()));
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("VIRT_MB=")) {
                try {
                    virtMb = Math.max(0, Integer.parseInt(line.substring("VIRT_MB=".length()).trim()));
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("DISTRO=")) distro = line.substring("DISTRO=".length()).trim();
            else if (line.startsWith("ACTIVE=")) active = "1".equals(line.substring("ACTIVE=".length()).trim());
            else if (line.startsWith("CDIR=")) cdir = line.substring("CDIR=".length()).trim();
        }

        List<ImportCandidate> result = new ArrayList<>(byPath.values());
        Collections.sort(result, new Comparator<ImportCandidate>() {
            @Override
            public int compare(ImportCandidate a, ImportCandidate b) {
                int pa = originPriority(a.sourceOrigin);
                int pb = originPriority(b.sourceOrigin);
                if (pa != pb) return Integer.compare(pa, pb);
                return a.suggestedName.compareToIgnoreCase(b.suggestedName);
            }
        });
        return result;
    }

    private static int originPriority(String origin) {
        if (ORIGIN_DROIDSPACES.equals(origin)) return 0;
        if (ORIGIN_DEBIANTERM_UNREGISTERED.equals(origin)) return 1;
        if (ORIGIN_STANDALONE_IMG.equals(origin)) return 2;
        return 3;
    }

    // -------------------------------------------------------------------------
    // Import Shell Script Builder (100% Native DebianTerm Engine + Rust copy-sparse)
    // -------------------------------------------------------------------------

    public static String buildImportCommand(
        String sourcePath,
        String sourceType,
        String importMode,
        RootContainerManager.ContainerSpec dst
    ) {
        return buildImportCommand(sourcePath, sourceType, importMode, dst, false);
    }

    /**
     * Builds the root POSIX shell command to import an existing .img or directory rootfs
     * into a managed DebianTerm container using only DebianTerm's native engine.
     *
     * @param keepSourceImgSize when true in MODE_COPY (IMG->IMG), keeps the exact source
     *                          virtual capacity without forcing a resize to a fixed preset.
     */
    public static String buildImportCommand(
        String sourcePath,
        String sourceType,
        String importMode,
        RootContainerManager.ContainerSpec dst,
        boolean keepSourceImgSize
    ) {
        return buildImportCommand(sourcePath, sourceType, importMode, dst, keepSourceImgSize, null);
    }

    public static String buildImportCommand(
        String sourcePath,
        String sourceType,
        String importMode,
        RootContainerManager.ContainerSpec dst,
        boolean keepSourceImgSize,
        String runtimeHelperOverride
    ) {
        String cleanSrc = normalizePath(sourcePath);
        if (!isValidSourcePath(cleanSrc)) {
            throw new IllegalArgumentException(AppI18n.tr(
                "Ruta de origen no válida o restringida: ",
                "Invalid or restricted source path: ") + sourcePath);
        }
        if (dst == null || dst.isDefaultLegacy) {
            throw new IllegalArgumentException("Destination must be a managed ContainerSpec");
        }
        if (!RootContainerManager.isSafeManagedPath(dst.rootfsPath)
            || !RootContainerManager.isSafeManagedPath(dst.entryScriptPath)) {
            throw new IllegalArgumentException("Unsafe destination managed path");
        }
        if (dst.isImageContainer() && !RootContainerManager.isSafeManagedPath(dst.imagePath)) {
            throw new IllegalArgumentException("Unsafe destination image path");
        }

        boolean srcIsImg = RootContainerManager.TYPE_IMG.equals(sourceType);
        boolean dstIsImg = dst.isImageContainer();

        if (!MODE_COPY.equals(importMode) && !MODE_MOVE.equals(importMode) && !MODE_ADOPT.equals(importMode)) {
            throw new IllegalArgumentException("Unsupported import mode: " + importMode);
        }
        if (MODE_MOVE.equals(importMode)) {
            if (!isMoveAllowedForPath(cleanSrc)) {
                throw new IllegalArgumentException(AppI18n.tr(
                    "No se permite mover esta ruta protegida. Usa el modo Copiar.",
                    "Moving this protected path is not allowed. Use Copy mode instead."));
            }
            if (srcIsImg != dstIsImg) {
                throw new IllegalArgumentException(AppI18n.tr(
                    "El modo Mover requiere el mismo formato (.img → .img o carpeta → carpeta).",
                    "Move mode requires matching storage format (.img -> .img or dir -> dir)."));
            }
        }
        if (MODE_ADOPT.equals(importMode)) {
            if (!RootContainerManager.isSafeManagedPath(cleanSrc)) {
                throw new IllegalArgumentException(AppI18n.tr(
                    "Solo se pueden adoptar espacios ya ubicados dentro de /data/local/debian-containers.",
                    "Only spaces already inside /data/local/debian-containers can be adopted in place."));
            }
            if (srcIsImg != dstIsImg) {
                throw new IllegalArgumentException("Adopt mode requires matching storage format");
            }
            String expectedDst = srcIsImg ? dst.imagePath : dst.rootfsPath;
            if (!cleanSrc.equals(expectedDst)) {
                throw new IllegalArgumentException("Adopt destination path must match existing source path");
            }
        }

        String qSrc = ChrootManager.shellQuote(cleanSrc);
        String qBase = ChrootManager.shellQuote(RootContainerManager.BASE_CONTAINERS_DIR);
        String qDstBase = ChrootManager.shellQuote(dst.getContainerBaseDir());
        String qDstRoot = ChrootManager.shellQuote(dst.rootfsPath);
        String qDstImg = ChrootManager.shellQuote(dst.imagePath);
        String qDstHost = ChrootManager.shellQuote(dst.id);
        String qDstLabel = ChrootManager.shellQuote(RootContainerManager.buildExt4Label(dst.id));
        String rtHelper = (runtimeHelperOverride != null)
            ? runtimeHelperOverride
            : ChrootManager.getRuntimeHelperPath();
        String qRt = ChrootManager.shellQuote(rtHelper != null ? rtHelper : "");

        String qErrActive = ChrootManager.shellQuote(AppI18n.tr(
            "Error: el espacio origen está activo o montado (por ej. en Droidspaces). Deténlo primero antes de importar.",
            "Error: source space is currently active or mounted (e.g. in Droidspaces). Stop it first before importing."));
        String qErrNotFound = ChrootManager.shellQuote(AppI18n.tr(
            "Error: no se encontró el archivo o carpeta de origen.",
            "Error: source file or directory not found."));
        String qErrInvalidRootfs = ChrootManager.shellQuote(AppI18n.tr(
            "Error: el origen no contiene un rootfs Linux válido (falta /bin/sh o /etc).",
            "Error: source does not contain a valid Linux rootfs (missing /bin/sh or /etc)."));
        String qErrNoMkfs = ChrootManager.shellQuote(AppI18n.tr(
            "Error: mkfs.ext4 / mke2fs no encontrado en Android.",
            "Error: mkfs.ext4 / mke2fs not found on Android."));

        StringBuilder sb = new StringBuilder();
        sb.append("set -e\n");
        sb.append("if [ \"$(id -u)\" != '0' ]; then exit 13; fi\n");
        sb.append("SRC=").append(qSrc).append('\n');
        sb.append("DST_BASE=").append(qDstBase).append('\n');
        sb.append("DST_ROOT=").append(qDstRoot).append('\n');
        sb.append("DST_IMG=").append(qDstImg).append('\n');
        sb.append("DST_HOST=").append(qDstHost).append('\n');
        sb.append("DST_LABEL=").append(qDstLabel).append('\n');
        sb.append("RT_BIN=").append(qRt).append('\n');
        sb.append("KEEP_SRC_SIZE=").append(keepSourceImgSize ? "1" : "0").append('\n');
        sb.append("REQ_MB=").append(RootContainerManager.clampImageSizeMb(dst.imageSizeMb)).append('\n');
        sb.append("MAX_MB=").append(RootContainerManager.MAX_IMAGE_SIZE_MB).append('\n');
        sb.append("TMP_SRC_MNT=\"$DST_BASE/.import_src_mnt\"\n");
        sb.append("SRC_LOOP=''; DST_LOOP=''; MOUNTED_SRC=0; MOUNTED_DST=0; MOVED_IMG=0; COPY_STARTED=0\n");

        // Cleanup trap guarantees zero leaked mounts, loop devices, or partial failed copies
        sb.append("cleanup_import() {\n");
        sb.append("  _rc=$?\n");
        sb.append("  if [ \"$MOUNTED_DST\" -eq 1 ]; then\n");
        sb.append("    sync 2>/dev/null || true\n");
        sb.append("    umount \"$DST_ROOT\" 2>/dev/null || umount -l \"$DST_ROOT\" 2>/dev/null || true\n");
        sb.append("  fi\n");
        sb.append("  if [ -n \"$DST_LOOP\" ]; then losetup -d \"$DST_LOOP\" 2>/dev/null || true; fi\n");
        sb.append("  if [ \"$MOUNTED_SRC\" -eq 1 ]; then\n");
        sb.append("    umount \"$TMP_SRC_MNT\" 2>/dev/null || umount -l \"$TMP_SRC_MNT\" 2>/dev/null || true\n");
        sb.append("  fi\n");
        sb.append("  if [ -n \"$SRC_LOOP\" ]; then losetup -d \"$SRC_LOOP\" 2>/dev/null || true; fi\n");
        sb.append("  rmdir \"$TMP_SRC_MNT\" 2>/dev/null || true\n");
        sb.append("  if [ \"$_rc\" -ne 0 ] && [ \"$MOVED_IMG\" -eq 1 ] && [ -f \"$DST_IMG\" ] && [ ! -e \"$SRC\" ]; then\n");
        sb.append("    mv \"$DST_IMG\" \"$SRC\" 2>/dev/null || true\n");
        sb.append("  fi\n");
        sb.append("  if [ \"$_rc\" -ne 0 ] && [ \"$COPY_STARTED\" -eq 1 ]; then\n");
        sb.append("    [ -n \"$DST_IMG\" ] && rm -f \"$DST_IMG\" 2>/dev/null || true\n");
        sb.append("    rm -rf \"$DST_BASE\" 2>/dev/null || true\n");
        sb.append("  fi\n");
        sb.append("  exit \"$_rc\"\n");
        sb.append("}\n");
        sb.append("trap cleanup_import EXIT\n");

        // Shared helpers
        sb.append("check_not_active() {\n");
        sb.append("  _p=\"$1\"; _is_img=\"$2\"\n");
        sb.append("  if [ \"$_is_img\" -eq 1 ]; then\n");
        sb.append("    if [ -n \"$(losetup -j \"$_p\" 2>/dev/null)\" ] || losetup -a 2>/dev/null | grep -Fq \"$_p\"; then\n");
        sb.append("      echo ").append(qErrActive).append(" >&2; exit 16\n");
        sb.append("    fi\n");
        sb.append("  else\n");
        sb.append("    if grep -Fq \" $_p/proc \" /proc/mounts /proc/1/mountinfo 2>/dev/null || grep -Fq \" $_p \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then\n");
        sb.append("      echo ").append(qErrActive).append(" >&2; exit 16\n");
        sb.append("    fi\n");
        sb.append("  fi\n");
        sb.append("  _pdir=$(dirname \"$_p\")\n");
        sb.append("  _ds_ps=$( (ps -A -w -o ARGS= 2>/dev/null || ps -ef 2>/dev/null || true) | grep -E '[d]s-monitor|[d]roidspaces.*(start|--config)' 2>/dev/null || true )\n");
        sb.append("  if [ -n \"$_ds_ps\" ]; then\n");
        sb.append("    if printf '%s\\n' \"$_ds_ps\" | grep -Fq \"$_p\" || ( [ \"$_pdir\" != '/' ] && [ \"$_pdir\" != '/data/local' ] && printf '%s\\n' \"$_ds_ps\" | grep -Fq \"$_pdir/container.config\" ); then\n");
        sb.append("      echo ").append(qErrActive).append(" >&2; exit 16\n");
        sb.append("    fi\n");
        sb.append("  fi\n");
        sb.append("}\n");

        sb.append("bytes_to_mb() {\n");
        sb.append("  awk -v b=\"${1:-0}\" 'BEGIN{if(b+0>0) printf \"%d\", int((b+1048575)/1048576); else print 0}' 2>/dev/null || echo 0\n");
        sb.append("}\n");
        sb.append("blks_to_mb() {\n");
        sb.append("  awk -v k=\"${1:-0}\" 'BEGIN{if(k+0>0) printf \"%d\", int((k+2047)/2048); else print 0}' 2>/dev/null || echo 0\n");
        sb.append("}\n");
        sb.append("check_free_space_mb() {\n");
        sb.append("  _need=\"$1\"\n");
        sb.append("  [ \"$_need\" -le 0 ] && return 0\n");
        sb.append("  _avail=$(df -m ").append(qBase).append(" 2>/dev/null | awk 'NR==2{print $4}')\n");
        sb.append("  case \"$_avail\" in ''|*[!0-9]*) return 0 ;; esac\n");
        sb.append("  if [ \"$_avail\" -lt \"$_need\" ]; then\n");
        sb.append("    printf '").append(AppI18n.tr(
            "Error: espacio insuficiente en Android (se necesitan ~%s MB libres, disponibles: %s MB). Usa el modo Mover (0 MB extra) o libera espacio.",
            "Error: insufficient storage on Android (need ~%s MB free, available: %s MB). Use Move mode (0 extra MB) or free up space."))
            .append("\\n' \"$_need\" \"$_avail\" >&2\n");
        sb.append("    exit 28\n");
        sb.append("  fi\n");
        sb.append("}\n");

        sb.append("validate_rootfs() {\n");
        sb.append("  _r=\"$1\"\n");
        sb.append("  if [ ! -d \"$_r/etc\" ] || ( [ ! -x \"$_r/bin/bash\" ] && [ ! -x \"$_r/usr/bin/bash\" ] && [ ! -x \"$_r/bin/ash\" ] && [ ! -x \"$_r/bin/sh\" ] && [ ! -x \"$_r/bin/busybox\" ] && [ ! -L \"$_r/bin/sh\" ] ); then\n");
        sb.append("    echo ").append(qErrInvalidRootfs).append(" >&2; exit 22\n");
        sb.append("  fi\n");
        sb.append("}\n");

        sb.append("report_and_prepare_rootfs() {\n");
        sb.append("  _r=\"$1\"; _set_host=\"$2\"\n");
        sb.append("  _pretty=''\n");
        sb.append("  if [ -f \"$_r/etc/os-release\" ]; then\n");
        sb.append("    _pretty=$(sed -n 's/^PRETTY_NAME=\"\\(.*\\)\"/\\1/p' \"$_r/etc/os-release\" 2>/dev/null | head -n 1)\n");
        sb.append("  elif [ -f \"$_r/etc/debian_version\" ]; then\n");
        sb.append("    _pretty=\"Debian $(head -n 1 \"$_r/etc/debian_version\" 2>/dev/null)\"\n");
        sb.append("  elif [ -f \"$_r/etc/alpine-release\" ]; then\n");
        sb.append("    _pretty=\"Alpine Linux $(head -n 1 \"$_r/etc/alpine-release\" 2>/dev/null)\"\n");
        sb.append("  elif [ -f \"$_r/etc/arch-release\" ]; then\n");
        sb.append("    _pretty='Arch Linux'\n");
        sb.append("  fi\n");
        sb.append("  [ -n \"$_pretty\" ] && printf 'DETECTED_PRETTY=%s\\n' \"$_pretty\"\n");
        sb.append("  mkdir -p \"$_r/dev\" \"$_r/dev/pts\" \"$_r/dev/shm\" \"$_r/proc\" \"$_r/sys\" \"$_r/tmp\" \"$_r/run\" \"$_r/sdcard\" \"$_r/external_sd\" 2>/dev/null || true\n");
        sb.append("  chmod 1777 \"$_r/tmp\" \"$_r/dev/shm\" 2>/dev/null || true\n");
        // Fix dangling systemd-resolved /etc/resolv.conf symlinks common in Droidspaces images
        sb.append("  if [ -L \"$_r/etc/resolv.conf\" ] || [ ! -s \"$_r/etc/resolv.conf\" ]; then\n");
        sb.append("    _rl=$(readlink \"$_r/etc/resolv.conf\" 2>/dev/null || true)\n");
        sb.append("    case \"$_rl\" in\n");
        sb.append("      *systemd*|*run/*|'')\n");
        sb.append("        rm -f \"$_r/etc/resolv.conf\" 2>/dev/null || true\n");
        sb.append("        printf 'nameserver 1.1.1.1\\nnameserver 8.8.8.8\\n' > \"$_r/etc/resolv.conf\" 2>/dev/null || true\n");
        sb.append("        chmod 644 \"$_r/etc/resolv.conf\" 2>/dev/null || true ;;\n");
        sb.append("    esac\n");
        sb.append("  fi\n");
        sb.append("  if [ \"$_set_host\" -eq 1 ] || [ ! -s \"$_r/etc/hostname\" ]; then\n");
        sb.append("    printf '%s\\n' \"$DST_HOST\" > \"$_r/etc/hostname\" 2>/dev/null || true\n");
        sb.append("  fi\n");
        sb.append("}\n");

        // Hardened rootfs tree copier (for DIR sources/targets): prefers tar pipeline to preserve
        // hardlinks and ignore transient Unix sockets gracefully, with safe cp -a fallback.
        sb.append("copy_rootfs_tree() {\n");
        sb.append("  _from=\"$1\"; _to=\"$2\"\n");
        sb.append("  mkdir -p \"$_to\"\n");
        sb.append("  if command -v tar >/dev/null 2>&1; then\n");
        sb.append("    _tar_ok=1\n");
        sb.append("    for _e in \"$_from\"/* \"$_from\"/.*; do\n");
        sb.append("      [ -e \"$_e\" ] || [ -L \"$_e\" ] || continue\n");
        sb.append("      _bn=$(basename \"$_e\")\n");
        sb.append("      case \"$_bn\" in\n");
        sb.append("        .|..|dev|proc|sys|tmp|run|sdcard|external_sd|storage|mnt|lost+found) continue ;;\n");
        sb.append("      esac\n");
        sb.append("      (cd \"$_from\" && tar -cpf - \"$_bn\" 2>/dev/null) | (cd \"$_to\" && tar -xpf -) || _tar_ok=0\n");
        sb.append("    done\n");
        sb.append("    if [ \"$_tar_ok\" -eq 1 ]; then return 0; fi\n");
        sb.append("  fi\n");
        sb.append("  for _e in \"$_from\"/* \"$_from\"/.*; do\n");
        sb.append("    [ -e \"$_e\" ] || [ -L \"$_e\" ] || continue\n");
        sb.append("    _bn=$(basename \"$_e\")\n");
        sb.append("    case \"$_bn\" in\n");
        sb.append("      .|..|dev|proc|sys|tmp|run|sdcard|external_sd|storage|mnt|lost+found) continue ;;\n");
        sb.append("    esac\n");
        sb.append("    cp -a \"$_e\" \"$_to/\" 2>/dev/null || cp -dpr \"$_e\" \"$_to/\" || true\n");
        sb.append("  done\n");
        sb.append("  validate_rootfs \"$_to\"\n");
        sb.append("}\n");

        sb.append("mount_img_at() {\n");
        sb.append("  _img=\"$1\"; _mnt=\"$2\"; _opts=\"$3\"\n");
        sb.append("  mkdir -p \"$_mnt\"\n");
        sb.append("  if command -v chcon >/dev/null 2>&1; then chcon u:object_r:media_rw_data_file:s0 \"$_img\" 2>/dev/null || true; fi\n");
        sb.append("  _ld=$(losetup -f -s \"$_img\" 2>/dev/null || losetup -f --show \"$_img\" 2>/dev/null || true)\n");
        sb.append("  if [ -z \"$_ld\" ]; then\n");
        sb.append("    _cand=$(losetup -f 2>/dev/null || true)\n");
        sb.append("    if [ -n \"$_cand\" ] && losetup \"$_cand\" \"$_img\" 2>/dev/null; then _ld=\"$_cand\"; fi\n");
        sb.append("  fi\n");
        sb.append("  if [ -n \"$_ld\" ]; then\n");
        sb.append("    if ! (mount -t ext4 -o \"$_opts\" \"$_ld\" \"$_mnt\" || mount -o \"$_opts\" \"$_ld\" \"$_mnt\"); then\n");
        sb.append("      losetup -d \"$_ld\" 2>/dev/null || true\n");
        sb.append("      return 1\n");
        sb.append("    fi\n");
        sb.append("    LAST_LOOP=\"$_ld\"\n");
        sb.append("  else\n");
        sb.append("    mount -t ext4 -o \"loop,$_opts\" \"$_img\" \"$_mnt\"\n");
        sb.append("    LAST_LOOP=''\n");
        sb.append("  fi\n");
        sb.append("}\n");

        sb.append("create_and_mount_dst_img() {\n");
        sb.append("  _sz=\"$1\"\n");
        sb.append("  [ \"$_sz\" -lt ").append(RootContainerManager.MIN_IMAGE_SIZE_MB).append(" ] && _sz=")
            .append(RootContainerManager.MIN_IMAGE_SIZE_MB).append('\n');
        sb.append("  [ \"$_sz\" -gt \"$MAX_MB\" ] && _sz=\"$MAX_MB\"\n");
        sb.append("  mkdir -p ").append(qBase).append(" \"$DST_ROOT\"\n");
        sb.append("  rm -f \"$DST_IMG\"\n");
        sb.append("  if command -v truncate >/dev/null 2>&1; then\n");
        sb.append("    truncate -s \"${_sz}M\" \"$DST_IMG\"\n");
        sb.append("  elif command -v fallocate >/dev/null 2>&1; then\n");
        sb.append("    fallocate -l \"${_sz}M\" \"$DST_IMG\"\n");
        sb.append("  else\n");
        sb.append("    dd if=/dev/zero of=\"$DST_IMG\" bs=1048576 count=0 seek=\"$_sz\"\n");
        sb.append("  fi\n");
        sb.append("  chmod 600 \"$DST_IMG\"\n");
        sb.append("  if command -v chcon >/dev/null 2>&1; then\n");
        sb.append("    chcon u:object_r:media_rw_data_file:s0 \"$DST_IMG\" 2>/dev/null || chcon u:object_r:vold_data_file:s0 \"$DST_IMG\" 2>/dev/null || true\n");
        sb.append("  fi\n");
        sb.append("  if command -v mkfs.ext4 >/dev/null 2>&1; then\n");
        sb.append("    mkfs.ext4 -F -m 1 -L \"$DST_LABEL\" \"$DST_IMG\" >/dev/null\n");
        sb.append("  elif command -v mke2fs >/dev/null 2>&1; then\n");
        sb.append("    mke2fs -t ext4 -F -m 1 -L \"$DST_LABEL\" \"$DST_IMG\" >/dev/null\n");
        sb.append("  else\n");
        sb.append("    rm -f \"$DST_IMG\"\n");
        sb.append("    echo ").append(qErrNoMkfs).append(" >&2; exit 12\n");
        sb.append("  fi\n");
        sb.append("  LAST_LOOP=''\n");
        sb.append("  mount_img_at \"$DST_IMG\" \"$DST_ROOT\" rw,noatime\n");
        sb.append("  DST_LOOP=\"$LAST_LOOP\"\n");
        sb.append("  MOUNTED_DST=1\n");
        sb.append("  chmod 755 \"$DST_ROOT\"\n");
        sb.append("  printf 'FINAL_SIZE_MB=%s\\n' \"$_sz\"\n");
        sb.append("}\n");

        sb.append("mkdir -p ").append(qBase).append(" \"$DST_BASE\"\n");

        if (MODE_ADOPT.equals(importMode)) {
            if (srcIsImg) {
                sb.append("if [ ! -f \"$DST_IMG\" ]; then echo ").append(qErrNotFound).append(" >&2; exit 2; fi\n");
                sb.append("mkdir -p \"$DST_ROOT\"\n");
                sb.append("_bytes=$(stat -c '%s' \"$DST_IMG\" 2>/dev/null || echo 0)\n");
                sb.append("case \"$_bytes\" in ''|*[!0-9]*) _bytes=0 ;; esac\n");
                sb.append("_mb=$(bytes_to_mb \"$_bytes\")\n");
                sb.append("[ \"$_mb\" -gt 0 ] && printf 'FINAL_SIZE_MB=%s\\n' \"$_mb\"\n");
                sb.append("if grep -qs \" $DST_ROOT \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then\n");
                sb.append("  validate_rootfs \"$DST_ROOT\"\n");
                sb.append("  report_and_prepare_rootfs \"$DST_ROOT\" 0\n");
                sb.append("else\n");
                sb.append("  check_not_active \"$DST_IMG\" 1\n");
                sb.append("  LAST_LOOP=''\n");
                sb.append("  mount_img_at \"$DST_IMG\" \"$DST_ROOT\" rw,noatime\n");
                sb.append("  DST_LOOP=\"$LAST_LOOP\"\n");
                sb.append("  MOUNTED_DST=1\n");
                sb.append("  validate_rootfs \"$DST_ROOT\"\n");
                sb.append("  report_and_prepare_rootfs \"$DST_ROOT\" 0\n");
                sb.append("fi\n");
            } else {
                sb.append("if [ ! -d \"$DST_ROOT\" ]; then echo ").append(qErrNotFound).append(" >&2; exit 2; fi\n");
                sb.append("validate_rootfs \"$DST_ROOT\"\n");
                sb.append("report_and_prepare_rootfs \"$DST_ROOT\" 0\n");
            }
            sb.append("echo 'IMPORT_OK'\n");
            return sb.toString();
        }

        if (MODE_MOVE.equals(importMode)) {
            if (srcIsImg) {
                sb.append("if [ ! -f \"$SRC\" ]; then echo ").append(qErrNotFound).append(" >&2; exit 2; fi\n");
                sb.append("check_not_active \"$SRC\" 1\n");
                sb.append("mkdir -p \"$DST_ROOT\"\n");
                sb.append("if [ \"$SRC\" != \"$DST_IMG\" ]; then\n");
                sb.append("  mv \"$SRC\" \"$DST_IMG\"\n");
                sb.append("  MOVED_IMG=1\n");
                sb.append("fi\n");
                sb.append("chmod 600 \"$DST_IMG\" 2>/dev/null || true\n");
                sb.append("if command -v chcon >/dev/null 2>&1; then chcon u:object_r:media_rw_data_file:s0 \"$DST_IMG\" 2>/dev/null || true; fi\n");
                sb.append("_bytes=$(stat -c '%s' \"$DST_IMG\" 2>/dev/null || echo 0)\n");
                sb.append("case \"$_bytes\" in ''|*[!0-9]*) _bytes=0 ;; esac\n");
                sb.append("_mb=$(bytes_to_mb \"$_bytes\")\n");
                sb.append("[ \"$_mb\" -gt 0 ] && printf 'FINAL_SIZE_MB=%s\\n' \"$_mb\"\n");
                sb.append("LAST_LOOP=''\n");
                sb.append("mount_img_at \"$DST_IMG\" \"$DST_ROOT\" rw,noatime\n");
                sb.append("DST_LOOP=\"$LAST_LOOP\"\n");
                sb.append("MOUNTED_DST=1\n");
                sb.append("validate_rootfs \"$DST_ROOT\"\n");
                sb.append("report_and_prepare_rootfs \"$DST_ROOT\" 0\n");
                sb.append("MOVED_IMG=0\n");
            } else {
                sb.append("if [ ! -d \"$SRC\" ]; then echo ").append(qErrNotFound).append(" >&2; exit 2; fi\n");
                sb.append("check_not_active \"$SRC\" 0\n");
                sb.append("validate_rootfs \"$SRC\"\n");
                sb.append("if [ \"$SRC\" != \"$DST_ROOT\" ]; then\n");
                sb.append("  rm -rf \"$DST_ROOT\" 2>/dev/null || true\n");
                sb.append("  mv \"$SRC\" \"$DST_ROOT\"\n");
                sb.append("fi\n");
                sb.append("report_and_prepare_rootfs \"$DST_ROOT\" 0\n");
            }
            sb.append("echo 'IMPORT_OK'\n");
            return sb.toString();
        }

        // MODE_COPY (all 4 combinations: IMG->IMG, IMG->DIR, DIR->IMG, DIR->DIR)
        sb.append("COPY_STARTED=1\n");
        if (srcIsImg && dstIsImg) {
            // Fast native Safe-Rust block-level sparse copy when libdebianterm_rt.so is available!
            sb.append("if [ ! -f \"$SRC\" ]; then echo ").append(qErrNotFound).append(" >&2; exit 2; fi\n");
            sb.append("check_not_active \"$SRC\" 1\n");
            sb.append("_st=$(stat -c '%s %b' \"$SRC\" 2>/dev/null || echo '0 0')\n");
            sb.append("_src_bytes=${_st%% *}; _src_blks=${_st##* }\n");
            sb.append("case \"$_src_bytes\" in ''|*[!0-9]*) _src_bytes=0 ;; esac\n");
            sb.append("case \"$_src_blks\" in ''|*[!0-9]*) _src_blks=0 ;; esac\n");
            sb.append("_src_used_mb=$(blks_to_mb \"$_src_blks\")\n");
            sb.append("_src_virt_mb=$(bytes_to_mb \"$_src_bytes\")\n");
            sb.append("check_free_space_mb \"$((_src_used_mb + 256))\"\n");
            sb.append("if [ -n \"$RT_BIN\" ] && [ -x \"$RT_BIN\" ]; then\n");
            sb.append("  \"$RT_BIN\" copy-sparse --src \"$SRC\" --dst \"$DST_IMG\"\n");
            sb.append("  chmod 600 \"$DST_IMG\"\n");
            sb.append("  if command -v chcon >/dev/null 2>&1; then chcon u:object_r:media_rw_data_file:s0 \"$DST_IMG\" 2>/dev/null || true; fi\n");
            sb.append("  _final_mb=\"$_src_virt_mb\"\n");
            sb.append("  if [ \"$KEEP_SRC_SIZE\" -eq 0 ] && [ \"$REQ_MB\" -gt \"$_src_virt_mb\" ]; then\n");
            sb.append("    _exp_mb=\"$REQ_MB\"\n");
            sb.append("    [ \"$_exp_mb\" -gt \"$MAX_MB\" ] && _exp_mb=\"$MAX_MB\"\n");
            sb.append("    if command -v truncate >/dev/null 2>&1 && command -v resize2fs >/dev/null 2>&1; then\n");
            sb.append("      truncate -s \"${_exp_mb}M\" \"$DST_IMG\"\n");
            sb.append("      if command -v e2fsck >/dev/null 2>&1; then _frc=0; e2fsck -f -p \"$DST_IMG\" >/dev/null 2>&1 || _frc=$?; [ \"$_frc\" -lt 4 ] || exit \"$_frc\"; fi\n");
            sb.append("      resize2fs \"$DST_IMG\" >/dev/null 2>&1 || true\n");
            sb.append("      _final_mb=\"$_exp_mb\"\n");
            sb.append("    fi\n");
            sb.append("  fi\n");
            sb.append("  if command -v tune2fs >/dev/null 2>&1; then tune2fs -U random -L \"$DST_LABEL\" \"$DST_IMG\" >/dev/null 2>&1 || true; fi\n");
            sb.append("  LAST_LOOP=''\n");
            sb.append("  mount_img_at \"$DST_IMG\" \"$DST_ROOT\" rw,noatime\n");
            sb.append("  DST_LOOP=\"$LAST_LOOP\"\n");
            sb.append("  MOUNTED_DST=1\n");
            sb.append("  validate_rootfs \"$DST_ROOT\"\n");
            sb.append("  report_and_prepare_rootfs \"$DST_ROOT\" 1\n");
            sb.append("  [ \"$_final_mb\" -gt 0 ] && printf 'FINAL_SIZE_MB=%s\\n' \"$_final_mb\"\n");
            sb.append("else\n");
            // Fallback path when libdebianterm_rt.so is absent: fresh sparse ext4 + tar/cp tree copy
            sb.append("  LAST_LOOP=''\n");
            sb.append("  mount_img_at \"$SRC\" \"$TMP_SRC_MNT\" ro\n");
            sb.append("  SRC_LOOP=\"$LAST_LOOP\"\n");
            sb.append("  MOUNTED_SRC=1\n");
            sb.append("  validate_rootfs \"$TMP_SRC_MNT\"\n");
            sb.append("  _used_mb=$(du -smx \"$TMP_SRC_MNT\" 2>/dev/null | awk '{print $1}' || echo 0)\n");
            sb.append("  case \"$_used_mb\" in ''|*[!0-9]*) _used_mb=0 ;; esac\n");
            sb.append("  _need_mb=$((_used_mb + (_used_mb / 4) + 1024))\n");
            sb.append("  _eff_mb=\"$REQ_MB\"\n");
            sb.append("  if [ \"$KEEP_SRC_SIZE\" -eq 1 ] && [ \"$_src_virt_mb\" -gt 0 ]; then _eff_mb=\"$_src_virt_mb\"; fi\n");
            sb.append("  [ \"$_need_mb\" -gt \"$_eff_mb\" ] && _eff_mb=\"$_need_mb\"\n");
            sb.append("  create_and_mount_dst_img \"$_eff_mb\"\n");
            sb.append("  copy_rootfs_tree \"$TMP_SRC_MNT\" \"$DST_ROOT\"\n");
            sb.append("  report_and_prepare_rootfs \"$DST_ROOT\" 1\n");
            sb.append("fi\n");
        } else if (srcIsImg) {
            // IMG -> DIR
            sb.append("if [ ! -f \"$SRC\" ]; then echo ").append(qErrNotFound).append(" >&2; exit 2; fi\n");
            sb.append("check_not_active \"$SRC\" 1\n");
            sb.append("_st=$(stat -c '%s %b' \"$SRC\" 2>/dev/null || echo '0 0')\n");
            sb.append("_src_blks=${_st##* }; case \"$_src_blks\" in ''|*[!0-9]*) _src_blks=0 ;; esac\n");
            sb.append("_src_used_mb=$(blks_to_mb \"$_src_blks\")\n");
            sb.append("check_free_space_mb \"$((_src_used_mb + 256))\"\n");
            sb.append("LAST_LOOP=''\n");
            sb.append("mount_img_at \"$SRC\" \"$TMP_SRC_MNT\" ro\n");
            sb.append("SRC_LOOP=\"$LAST_LOOP\"\n");
            sb.append("MOUNTED_SRC=1\n");
            sb.append("validate_rootfs \"$TMP_SRC_MNT\"\n");
            sb.append("copy_rootfs_tree \"$TMP_SRC_MNT\" \"$DST_ROOT\"\n");
            sb.append("report_and_prepare_rootfs \"$DST_ROOT\" 1\n");
        } else {
            // DIR -> IMG or DIR -> DIR
            sb.append("if [ ! -d \"$SRC\" ]; then echo ").append(qErrNotFound).append(" >&2; exit 2; fi\n");
            sb.append("validate_rootfs \"$SRC\"\n");
            sb.append("_used_mb=$(du -smx \"$SRC\" 2>/dev/null | awk '{print $1}' || echo 0)\n");
            sb.append("case \"$_used_mb\" in ''|*[!0-9]*) _used_mb=0 ;; esac\n");
            sb.append("check_free_space_mb \"$((_used_mb + 256))\"\n");
            if (dstIsImg) {
                sb.append("_need_mb=$((_used_mb + (_used_mb / 4) + 1024))\n");
                sb.append("_eff_mb=\"$REQ_MB\"\n");
                sb.append("[ \"$_need_mb\" -gt \"$_eff_mb\" ] && _eff_mb=\"$_need_mb\"\n");
                sb.append("create_and_mount_dst_img \"$_eff_mb\"\n");
                sb.append("copy_rootfs_tree \"$SRC\" \"$DST_ROOT\"\n");
                sb.append("report_and_prepare_rootfs \"$DST_ROOT\" 1\n");
            } else {
                sb.append("copy_rootfs_tree \"$SRC\" \"$DST_ROOT\"\n");
                sb.append("report_and_prepare_rootfs \"$DST_ROOT\" 1\n");
            }
        }
        sb.append("COPY_STARTED=0\n");
        sb.append("echo 'IMPORT_OK'\n");
        return sb.toString();
    }

    /**
     * Builds the exact {@link RootContainerManager.ContainerSpec} required to adopt an
     * unregistered space already residing under {@link RootContainerManager#BASE_CONTAINERS_DIR}.
     */
    public static RootContainerManager.ContainerSpec buildAdoptSpec(
        ImportCandidate candidate,
        String displayName,
        boolean useNamespaces
    ) {
        if (candidate == null || !candidate.canAdoptInPlace()) {
            throw new IllegalArgumentException("Candidate cannot be adopted in place");
        }
        String rawId;
        File f = new File(candidate.sourcePath);
        if (candidate.isImage()) {
            String bn = f.getName();
            rawId = bn.endsWith(".img") ? bn.substring(0, bn.length() - 4) : bn;
        } else {
            File parent = f.getParentFile();
            rawId = (parent != null && "rootfs".equals(f.getName())) ? parent.getName() : f.getName();
        }
        String id = RootContainerManager.sanitizeContainerId(rawId);
        String name = (displayName != null && !displayName.trim().isEmpty())
            ? displayName.trim()
            : candidate.suggestedName;
        int sizeMb = candidate.isImage()
            ? RootContainerManager.clampImageSizeMb(
                candidate.virtualSizeMb > 0 ? candidate.virtualSizeMb : RootContainerManager.DEFAULT_IMAGE_SIZE_MB)
            : 0;
        String release = detectDistroReleaseFromHint(candidate.distroHint);
        return RootContainerManager.ContainerSpec.createManaged(
            id, name, candidate.sourceType, release, sizeMb, useNamespaces);
    }

    // -------------------------------------------------------------------------
    // Root Execution API
    // -------------------------------------------------------------------------

    public static List<ImportCandidate> discoverImportables(
        List<RootContainerManager.ContainerSpec> alreadyRegistered
    ) {
        String suBin = ChrootManager.resolveWorkingSuPath();
        String script = buildDiscoverImportablesCommand();
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(suBin, true, script, 20);
        if (!res.isOk() && !res.stdout.contains(MARKER_BEGIN)) {
            return Collections.emptyList();
        }
        return parseDiscoverOutput(res.stdout, alreadyRegistered);
    }

    public static ImportCandidate probeSinglePath(String sourcePath) {
        if (!isValidSourcePath(sourcePath)) return null;
        String suBin = ChrootManager.resolveWorkingSuPath();
        String script = buildProbeSinglePathCommand(sourcePath);
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(suBin, true, script, 12);
        if (!res.isOk() || !res.stdout.contains(MARKER_BEGIN)) {
            return null;
        }
        List<ImportCandidate> list = parseDiscoverOutput(res.stdout, null);
        return list.isEmpty() ? null : list.get(0);
    }

    public static ImportResult executeImport(
        String sourcePath,
        String sourceType,
        String importMode,
        RootContainerManager.ContainerSpec initialDst,
        List<SpaceBindMount> customMounts
    ) {
        return executeImport(sourcePath, sourceType, importMode, initialDst, false, customMounts);
    }

    public static ImportResult executeImport(
        String sourcePath,
        String sourceType,
        String importMode,
        RootContainerManager.ContainerSpec initialDst,
        boolean keepSourceImgSize,
        List<SpaceBindMount> customMounts
    ) {
        final String cmd;
        try {
            cmd = buildImportCommand(sourcePath, sourceType, importMode, initialDst, keepSourceImgSize);
        } catch (IllegalArgumentException e) {
            return new ImportResult(false, initialDst, "", e.getMessage(), "");
        }

        String suBin = ChrootManager.resolveWorkingSuPath();
        int timeoutSec = MODE_COPY.equals(importMode) ? 1800 : 60;
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(suBin, true, cmd, timeoutSec);
        String combinedLogs = (res.stdout != null ? res.stdout : "")
            + (res.stderr != null && !res.stderr.isEmpty() ? "\n" + res.stderr : "");

        if (!res.isOk() || !res.stdout.contains("IMPORT_OK")) {
            String err;
            if (res.stderr != null && !res.stderr.trim().isEmpty()) {
                err = res.stderr.trim();
            } else if (res.exitCode == 124) {
                err = AppI18n.tr(
                    "Tiempo agotado al copiar una imagen muy grande. Prueba el modo Mover (instantáneo, 0 MB extra).",
                    "Timed out while copying a very large image. Try Move mode (instant, 0 extra MB).");
            } else {
                err = AppI18n.trf("Error al importar (exit %d)", "Import failed (exit %d)", res.exitCode);
            }
            return new ImportResult(false, initialDst, "", err, combinedLogs.trim());
        }

        String detectedPretty = "";
        int finalSizeMb = initialDst.imageSizeMb;
        for (String line : res.stdout.split("\\r?\\n")) {
            String t = line.trim();
            if (t.startsWith("DETECTED_PRETTY=")) {
                detectedPretty = t.substring("DETECTED_PRETTY=".length()).trim();
            } else if (t.startsWith("FINAL_SIZE_MB=")) {
                try {
                    int parsed = Integer.parseInt(t.substring("FINAL_SIZE_MB=".length()).trim());
                    if (parsed > 0) {
                        finalSizeMb = RootContainerManager.clampImageSizeMb(parsed);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }

        RootContainerManager.ContainerSpec updated = initialDst;
        if (updated.isImageContainer() && finalSizeMb != updated.imageSizeMb) {
            updated = updated.withImageSizeMb(finalSizeMb);
        }
        if (!detectedPretty.isEmpty()) {
            updated = updated.withRelease(detectDistroReleaseFromHint(detectedPretty));
        }

        ChrootManager.ExecResult scriptRes = RootContainerManager.installContainerEntryScript(updated, customMounts);
        ChrootManager.invalidateStatusCache();
        if (!scriptRes.isOk()) {
            return new ImportResult(
                false,
                updated,
                detectedPretty,
                AppI18n.tr("Espacio copiado, pero falló la generación de enter.sh: ",
                    "Space imported, but enter.sh generation failed: ") + scriptRes.stderr,
                combinedLogs.trim()
            );
        }

        String okMsg = detectedPretty.isEmpty()
            ? AppI18n.trf("Espacio '%s' importado y listo.", "Space '%s' imported and ready.", updated.name)
            : AppI18n.trf("Espacio '%s' (%s) importado y listo.", "Space '%s' (%s) imported and ready.", updated.name, detectedPretty);
        return new ImportResult(true, updated, detectedPretty, okMsg, combinedLogs.trim());
    }
}
