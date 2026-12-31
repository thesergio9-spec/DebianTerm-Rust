package com.debianchroot.term;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Multi-container manager for DebianTerm Camino 1 (Root).
 *
 * Supports two container storage formats under {@value #BASE_CONTAINERS_DIR}:
 * 1) {@value #TYPE_DIR}: native isolated directory with Linux namespaces
 *    (unshare -m -u -i -p -f, with safe automatic fallback to classic chroot).
 * 2) {@value #TYPE_IMG}: portable sparse ext4 image (.img) mounted via loopback,
 *    combining 1-file portability, clean isolation, cloning, and online/offline expansion.
 *
 * Always preserves and auto-registers the user's existing legacy chroot
 * (/data/local/debian + /data/local/bin/debian) non-destructively.
 */
public final class RootContainerManager {

    public static final String BASE_CONTAINERS_DIR = "/data/local/debian-containers";
    public static final String DEFAULT_LEGACY_ID = "default";

    public static final String TYPE_DIR = "dir";
    public static final String TYPE_IMG = "img";

    public static final int MIN_IMAGE_SIZE_MB = 1024;
    public static final int DEFAULT_IMAGE_SIZE_MB = 8192;
    public static final int MAX_IMAGE_SIZE_MB = 131072;

    public static final int[] IMAGE_SIZE_PRESETS_MB = {
        4096,
        8192,
        16384,
        32768,
        65536
    };

    private static final String MARKER_BEGIN = "===DT_CNT_BEGIN===";
    private static final String MARKER_END = "===DT_CNT_END===";

    public static final class ContainerSpec {
        public final String id;
        public final String name;
        public final String storageType;
        public final String release;
        public final String rootfsPath;
        public final String imagePath;
        public final String entryScriptPath;
        public final int imageSizeMb;
        public final boolean useNamespaces;
        public final boolean isDefaultLegacy;

        public ContainerSpec(
            String id,
            String name,
            String storageType,
            String release,
            String rootfsPath,
            String imagePath,
            String entryScriptPath,
            int imageSizeMb,
            boolean useNamespaces,
            boolean isDefaultLegacy
        ) {
            this.id = isDefaultLegacy ? DEFAULT_LEGACY_ID : sanitizeContainerId(id);
            this.name = (name != null && !name.trim().isEmpty()) ? name.trim() : this.id;
            this.storageType = TYPE_IMG.equals(storageType) ? TYPE_IMG : TYPE_DIR;
            this.release = ChrootInstaller.normalizeDistroRelease(release);
            this.rootfsPath = normalizePath(rootfsPath);
            this.imagePath = TYPE_IMG.equals(this.storageType) ? normalizePath(imagePath) : "";
            this.entryScriptPath = normalizePath(entryScriptPath);
            this.imageSizeMb = TYPE_IMG.equals(this.storageType) ? clampImageSizeMb(imageSizeMb) : 0;
            this.useNamespaces = useNamespaces;
            this.isDefaultLegacy = isDefaultLegacy;
        }

        public boolean isImageContainer() {
            return TYPE_IMG.equals(storageType) && !imagePath.isEmpty();
        }

        public String getStorageBadge() {
            if (isImageContainer()) {
                return useNamespaces ? "IMG ext4 • NS" : "IMG ext4";
            }
            if (isDefaultLegacy) {
                return AppI18n.tr("Chroot principal", "Primary chroot");
            }
            return useNamespaces ? "DIR • NS" : "DIR";
        }

        public String getContainerBaseDir() {
            if (isDefaultLegacy) {
                return rootfsPath;
            }
            return BASE_CONTAINERS_DIR + "/" + id;
        }

        public ContainerSpec withImageSizeMb(int newSizeMb) {
            return new ContainerSpec(
                id, name, storageType, release, rootfsPath, imagePath, entryScriptPath,
                newSizeMb, useNamespaces, isDefaultLegacy
            );
        }

        public ContainerSpec withRelease(String newRelease) {
            return new ContainerSpec(
                id, name, storageType, newRelease, rootfsPath, imagePath, entryScriptPath,
                imageSizeMb, useNamespaces, isDefaultLegacy
            );
        }

        public static ContainerSpec createDefaultLegacy(String chrootPath, String entryScriptPath) {
            String cleanRoot = (chrootPath == null || chrootPath.trim().isEmpty())
                ? TerminalSettings.DEFAULT_CHROOT_PATH
                : normalizePath(chrootPath);
            String cleanScript = (entryScriptPath == null || entryScriptPath.trim().isEmpty())
                ? TerminalSettings.DEFAULT_ENTRY_SCRIPT_PATH
                : normalizePath(entryScriptPath);
            return new ContainerSpec(
                DEFAULT_LEGACY_ID,
                AppI18n.tr("Sistema principal", "Main system"),
                TYPE_DIR,
                TerminalSettings.DEFAULT_DEBIAN_RELEASE,
                cleanRoot,
                "",
                cleanScript,
                0,
                false,
                true
            );
        }

        public static ContainerSpec createManaged(
            String rawIdOrName,
            String displayName,
            String storageType,
            String release,
            int imageSizeMb,
            boolean useNamespaces
        ) {
            String id = sanitizeContainerId(rawIdOrName);
            if (DEFAULT_LEGACY_ID.equals(id)) {
                id = "debian-box";
            }
            String cleanName = (displayName != null && !displayName.trim().isEmpty())
                ? displayName.trim()
                : id;
            boolean isImg = TYPE_IMG.equals(storageType);
            String baseDir = BASE_CONTAINERS_DIR + "/" + id;
            String rootfs = isImg ? (baseDir + "/mnt") : (baseDir + "/rootfs");
            String imgPath = isImg ? (BASE_CONTAINERS_DIR + "/" + id + ".img") : "";
            String entry = baseDir + "/enter.sh";
            return new ContainerSpec(
                id,
                cleanName,
                isImg ? TYPE_IMG : TYPE_DIR,
                release,
                rootfs,
                imgPath,
                entry,
                isImg ? clampImageSizeMb(imageSizeMb) : 0,
                useNamespaces,
                false
            );
        }
    }

    public static final class ContainerRuntimeStatus {
        public final String containerId;
        public boolean exists;
        public boolean rootfsMounted;
        public boolean entryScriptExists;
        public String debianPrettyName = "";
        public String sizeSummary = "";
        public String imageUsedSize = "";
        public String imageVirtualSize = "";
        public String loopDevice = "";
        public int activeMountsCount;
        public int activeSessionsCount;
        public int activeProcessCount;
        public int orphanProcessCount;
        public long memoryRssKb;

        public ContainerRuntimeStatus(String containerId) {
            this.containerId = containerId != null ? containerId : "";
        }
    }

    private RootContainerManager() {}

    // -------------------------------------------------------------------------
    // Validation, ID & Path Safety Helpers
    // -------------------------------------------------------------------------

    public static String sanitizeContainerId(String raw) {
        if (raw == null) return "debian-box";
        String lower = raw.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        boolean lastDash = false;
        for (int i = 0; i < lower.length() && sb.length() < 32; i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
                lastDash = false;
            } else if ((c == '-' || c == '_' || c == ' ' || c == '.') && sb.length() > 0 && !lastDash) {
                sb.append('-');
                lastDash = true;
            }
        }
        while (sb.length() > 0 && (sb.charAt(sb.length() - 1) == '-' || sb.charAt(sb.length() - 1) == '_')) {
            sb.deleteCharAt(sb.length() - 1);
        }
        if (sb.length() == 0) {
            return "debian-box";
        }
        char first = sb.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= '0' && first <= '9'))) {
            sb.insert(0, 'c');
        }
        String id = sb.toString();
        if (id.length() > 32) {
            id = id.substring(0, 32);
        }
        return id;
    }

    public static boolean isValidContainerId(String id) {
        if (id == null || id.isEmpty() || id.length() > 32) return false;
        char first = id.charAt(0);
        if (!((first >= 'a' && first <= 'z') || (first >= '0' && first <= '9'))) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                || (c >= '0' && c <= '9')
                || c == '-'
                || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    public static String ensureUniqueId(String rawBase, List<ContainerSpec> existing) {
        String base = sanitizeContainerId(rawBase);
        if (DEFAULT_LEGACY_ID.equals(base)) {
            base = "debian-box";
        }
        if (!containsId(existing, base)) {
            return base;
        }
        for (int i = 2; i <= 99; i++) {
            String suffix = "-" + i;
            String head = base.length() + suffix.length() > 32
                ? base.substring(0, 32 - suffix.length())
                : base;
            String candidate = head + suffix;
            if (!containsId(existing, candidate)) {
                return candidate;
            }
        }
        return "box-" + (System.currentTimeMillis() % 100000L);
    }

    private static boolean containsId(List<ContainerSpec> list, String id) {
        if (list == null || id == null) return false;
        for (ContainerSpec spec : list) {
            if (spec != null && id.equals(spec.id)) return true;
        }
        return false;
    }

    public static boolean isSafeManagedPath(String path) {
        if (path == null) return false;
        String p = normalizePath(path);
        if (p.isEmpty() || p.indexOf('\0') >= 0 || p.indexOf('\n') >= 0 || p.indexOf('\r') >= 0) {
            return false;
        }
        String prefix = BASE_CONTAINERS_DIR + "/";
        if (!p.startsWith(prefix) || p.length() <= prefix.length()) {
            return false;
        }
        String[] segments = p.split("/");
        for (String seg : segments) {
            if ("..".equals(seg) || ".".equals(seg)) {
                return false;
            }
        }
        return true;
    }

    public static int clampImageSizeMb(int sizeMb) {
        return Math.max(MIN_IMAGE_SIZE_MB, Math.min(MAX_IMAGE_SIZE_MB, sizeMb));
    }

    public static String formatSizeMb(int sizeMb) {
        if (sizeMb <= 0) return AppI18n.tr("Dinámico", "Dynamic");
        if (sizeMb % 1024 == 0) {
            return (sizeMb / 1024) + " GB";
        }
        return String.format(Locale.US, "%.1f GB", sizeMb / 1024.0);
    }

    public static String buildExt4Label(String containerId) {
        String clean = sanitizeContainerId(containerId).replace('-', '_');
        String label = "dt_" + clean;
        return label.length() > 16 ? label.substring(0, 16) : label;
    }

    private static String normalizePath(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        while (t.length() > 1 && t.endsWith("/")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }

    // -------------------------------------------------------------------------
    // Dependency-Free Persistence Serialization
    // -------------------------------------------------------------------------

    public static String serializeSpecs(List<ContainerSpec> specs) {
        if (specs == null || specs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (ContainerSpec s : specs) {
            if (s == null || s.isDefaultLegacy) continue;
            if (!isValidContainerId(s.id) || DEFAULT_LEGACY_ID.equals(s.id)) continue;
            sb.append(escapeField(s.id)).append('\t')
                .append(escapeField(s.name)).append('\t')
                .append(escapeField(s.storageType)).append('\t')
                .append(escapeField(s.release)).append('\t')
                .append(escapeField(s.rootfsPath)).append('\t')
                .append(escapeField(s.imagePath)).append('\t')
                .append(escapeField(s.entryScriptPath)).append('\t')
                .append(s.imageSizeMb).append('\t')
                .append(s.useNamespaces ? "1" : "0").append('\n');
        }
        return sb.toString();
    }

    public static List<ContainerSpec> deserializeSpecs(String raw) {
        List<ContainerSpec> list = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return list;
        String[] lines = raw.split("\\r?\\n");
        for (String line : lines) {
            if (line.isEmpty()) continue;
            String[] parts = line.split("\t", 9);
            if (parts.length < 9) continue;
            String id = unescapeField(parts[0]);
            if (!isValidContainerId(id) || DEFAULT_LEGACY_ID.equals(id)) continue;
            String name = unescapeField(parts[1]);
            String type = unescapeField(parts[2]);
            String release = unescapeField(parts[3]);
            String rootfs = unescapeField(parts[4]);
            String img = unescapeField(parts[5]);
            String entry = unescapeField(parts[6]);
            int sizeMb = DEFAULT_IMAGE_SIZE_MB;
            try {
                sizeMb = Integer.parseInt(parts[7].trim());
            } catch (NumberFormatException ignored) {
            }
            boolean useNs = !"0".equals(parts[8].trim());
            if (!isSafeManagedPath(rootfs) || !isSafeManagedPath(entry)) continue;
            if (TYPE_IMG.equals(type) && !isSafeManagedPath(img)) continue;
            if (containsId(list, id)) continue;
            list.add(new ContainerSpec(id, name, type, release, rootfs, img, entry, sizeMb, useNs, false));
        }
        return list;
    }

    public static List<ContainerSpec> mergeWithDefaultLegacy(
        List<ContainerSpec> custom,
        String legacyChrootPath,
        String legacyScriptPath
    ) {
        List<ContainerSpec> all = new ArrayList<>();
        all.add(ContainerSpec.createDefaultLegacy(legacyChrootPath, legacyScriptPath));
        if (custom != null) {
            for (ContainerSpec spec : custom) {
                if (spec != null && !spec.isDefaultLegacy && !containsId(all, spec.id)) {
                    all.add(spec);
                }
            }
        }
        return all;
    }

    public static ContainerSpec findById(List<ContainerSpec> all, String id) {
        if (all == null || all.isEmpty()) return null;
        if (id != null && !id.isEmpty()) {
            for (ContainerSpec s : all) {
                if (s != null && id.equals(s.id)) return s;
            }
        }
        return all.get(0);
    }

    private static String escapeField(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\') sb.append("\\\\");
            else if (c == '\t') sb.append("\\t");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else sb.append(c);
        }
        return sb.toString();
    }

    private static String unescapeField(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                if (next == '\\') sb.append('\\');
                else if (next == 't') sb.append('\t');
                else if (next == 'n') sb.append('\n');
                else if (next == 'r') sb.append('\r');
                else sb.append('\\').append(next);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // POSIX Shell Script Builders (100% Android Toybox Compatible)
    // -------------------------------------------------------------------------

    /**
     * Generates the standalone entry script for a managed root container.
     * Supports both native directories and sparse ext4 .img loopback files,
     * optional Linux namespaces (unshare -m -u -i -p -f with safe fallback),
     * per-container session refcounting, and subcommands: mount, status, stop|umount, exec.
     */
    public static String buildContainerEntryScript(ContainerSpec spec) {
        return buildContainerEntryScript(spec, null);
    }

    public static String buildContainerEntryScript(ContainerSpec spec, List<SpaceBindMount> customMounts) {
        if (spec == null) {
            throw new IllegalArgumentException("ContainerSpec cannot be null");
        }
        if (spec.isDefaultLegacy) {
            return ChrootManager.generateEntryScript(spec.rootfsPath, customMounts);
        }
        String qId = ChrootManager.shellQuote(spec.id);
        String qChroot = ChrootManager.shellQuote(spec.rootfsPath);
        String qImage = ChrootManager.shellQuote(spec.imagePath);
        String qSessionDir = ChrootManager.shellQuote("/dev/chroot_sessions/dt_" + spec.id);
        String useNs = spec.useNamespaces ? "1" : "0";
        String isImg = spec.isImageContainer() ? "1" : "0";
        String customMountSnippet = SpaceBindMount.buildRootMountSnippet(customMounts);
        String customUmountSnippet = SpaceBindMount.buildRootUmountSnippet(customMounts);
        boolean hasCustomMounts = !customMountSnippet.isEmpty();

        return "#!/system/bin/sh\n" +
            "# Generated by DebianTerm - Isolated Root Container Launcher\n" +
            ChrootManager.ENTRY_SCRIPT_FAST_MARKER + "\n" +
            "CONTAINER_ID=" + qId + "\n" +
            "CONTAINER_HOST=" + qId + "\n" +
            "CHROOT=" + qChroot + "\n" +
            "CHROOT_REAL=$(cd \"$CHROOT\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$CHROOT\")\n" +
            "IMAGE_PATH=" + qImage + "\n" +
            "IS_IMAGE=" + isImg + "\n" +
            "USE_NAMESPACES=" + useNs + "\n" +
            "SESSION_DIR=" + qSessionDir + "\n" +
            "SESSION_ID=''\n" +
            "CLEANED_UP=0\n" +
            "LAST_REAPED_COUNT=0\n" +
            "\n" +
            "has_timeout=0\n" +
            "if command -v timeout >/dev/null 2>&1; then\n" +
            "    has_timeout=1\n" +
            "fi\n" +
            "\n" +
            "run_mount() {\n" +
            "    if [ \"$has_timeout\" -eq 1 ]; then\n" +
            "        timeout 8 mount \"$@\"\n" +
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
            "    mount -o private none \"$1\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$1\" >/dev/null 2>&1 || /data/adb/ksu/bin/busybox mount --make-rprivate \"$1\" >/dev/null 2>&1 || /data/adb/ap/bin/busybox mount --make-rprivate \"$1\" >/dev/null 2>&1 || mount --make-rprivate \"$1\" >/dev/null 2>&1 || true\n" +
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
            "find_loop_for_image() {\n" +
            "    [ -z \"$IMAGE_PATH\" ] && return 1\n" +
            "    _ld=$(losetup -j \"$IMAGE_PATH\" 2>/dev/null | awk -F: 'NR==1{print $1}')\n" +
            "    if [ -z \"$_ld\" ]; then\n" +
            "        _ld=$(losetup -a 2>/dev/null | grep -F \"$IMAGE_PATH\" | awk -F: 'NR==1{print $1}')\n" +
            "    fi\n" +
            "    [ -n \"$_ld\" ] && printf '%s' \"$_ld\" && return 0\n" +
            "    return 1\n" +
            "}\n" +
            "\n" +
            "mount_image_if_needed() {\n" +
            "    [ \"$IS_IMAGE\" -eq 1 ] || return 0\n" +
            "    if [ ! -f \"$IMAGE_PATH\" ]; then\n" +
            "        echo \"" + AppI18n.tr("Error: imagen .img no encontrada: $IMAGE_PATH", "Error: .img image not found: $IMAGE_PATH") + "\" >&2\n" +
            "        return 1\n" +
            "    fi\n" +
            "    mkdir -p \"$CHROOT\" 2>/dev/null || true\n" +
            "    if is_mounted \"$CHROOT\"; then\n" +
            "        return 0\n" +
            "    fi\n" +
            "    if command -v chcon >/dev/null 2>&1; then\n" +
            "        chcon u:object_r:media_rw_data_file:s0 \"$IMAGE_PATH\" 2>/dev/null || chcon u:object_r:vold_data_file:s0 \"$IMAGE_PATH\" 2>/dev/null || true\n" +
            "    fi\n" +
            "    _dev=$(find_loop_for_image 2>/dev/null || true)\n" +
            "    if [ -z \"$_dev\" ]; then\n" +
            "        _dev=$(losetup -f -s \"$IMAGE_PATH\" 2>/dev/null || losetup -f --show \"$IMAGE_PATH\" 2>/dev/null || true)\n" +
            "    fi\n" +
            "    if [ -z \"$_dev\" ]; then\n" +
            "        _cand=$(losetup -f 2>/dev/null || true)\n" +
            "        if [ -n \"$_cand\" ] && losetup \"$_cand\" \"$IMAGE_PATH\" 2>/dev/null; then\n" +
            "            _dev=\"$_cand\"\n" +
            "        fi\n" +
            "    fi\n" +
            "    if [ -n \"$_dev\" ]; then\n" +
            "        if run_mount -t ext4 -o rw,noatime \"$_dev\" \"$CHROOT\" 2>/dev/null || run_mount -o rw \"$_dev\" \"$CHROOT\" 2>/dev/null; then\n" +
            "            make_private_mount \"$CHROOT\"\n" +
            "            return 0\n" +
            "        fi\n" +
            "    fi\n" +
            "    if run_mount -t ext4 -o loop,rw,noatime \"$IMAGE_PATH\" \"$CHROOT\" 2>/dev/null; then\n" +
            "        make_private_mount \"$CHROOT\"\n" +
            "        return 0\n" +
            "    fi\n" +
            "    echo \"" + AppI18n.tr(
                "Error: no se pudo montar la imagen ext4 $IMAGE_PATH en $CHROOT",
                "Error: could not mount ext4 image $IMAGE_PATH at $CHROOT"
            ) + "\" >&2\n" +
            "    return 1\n" +
            "}\n" +
            "\n" +
            "umount_image_if_needed() {\n" +
            "    [ \"$IS_IMAGE\" -eq 1 ] || return 0\n" +
            "    if is_mounted \"$CHROOT\"; then\n" +
            "        sync 2>/dev/null || true\n" +
            "        _u=0\n" +
            "        while [ \"$_u\" -lt 4 ] && is_mounted \"$CHROOT\"; do\n" +
            "            umount \"$CHROOT\" 2>/dev/null && break\n" +
            "            _u=$((_u + 1))\n" +
            "            sleep 0.1 2>/dev/null || sleep 1\n" +
            "        done\n" +
            "        if is_mounted \"$CHROOT\"; then\n" +
            "            umount -l \"$CHROOT\" 2>/dev/null || true\n" +
            "        fi\n" +
            "    fi\n" +
            "    _d=0\n" +
            "    while [ \"$_d\" -lt 5 ]; do\n" +
            "        _lds=$(losetup -j \"$IMAGE_PATH\" 2>/dev/null | awk -F: '{print $1}')\n" +
            "        [ -z \"$_lds\" ] && _lds=$(losetup -a 2>/dev/null | grep -F \"$IMAGE_PATH\" | awk -F: '{print $1}')\n" +
            "        [ -z \"$_lds\" ] && break\n" +
            "        for _ld in $_lds; do\n" +
            "            [ -n \"$_ld\" ] && losetup -d \"$_ld\" 2>/dev/null || true\n" +
            "        done\n" +
            "        _d=$((_d + 1))\n" +
            "        sleep 0.15 2>/dev/null || sleep 1\n" +
            "    done\n" +
            "}\n" +
            "\n" +
            "mount_chroot() {\n" +
            "    mount_image_if_needed || return 1\n" +
            "    if [ ! -d \"$CHROOT\" ]; then\n" +
            "        echo \"" + AppI18n.tr("Error: directorio rootfs no encontrado: $CHROOT", "Error: rootfs directory not found: $CHROOT") + "\" >&2\n" +
            "        return 1\n" +
            "    fi\n" +
            "    CHROOT_REAL=$(cd \"$CHROOT\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$CHROOT\")\n" +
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
            "    mkdir -p \"$CHROOT/dev\" \"$CHROOT/dev/pts\" \"$CHROOT/proc\" \"$CHROOT/sys\" \"$CHROOT/tmp\" \"$CHROOT/dev/shm\" \"$CHROOT/sdcard\" \"$CHROOT/external_sd\" 2>/dev/null || true\n" +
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
            "    case \"$_dt_mnts\" in\n" +
            "        *\" $CHROOT/external_sd \"*) ;;\n" +
            "        *)\n" +
            "            _ext_sd=''\n" +
            "            for _d in /storage/????-????; do\n" +
            "                [ -d \"$_d\" ] && _ext_sd=\"$_d\" && break\n" +
            "            done\n" +
            "            if [ -n \"$_ext_sd\" ]; then\n" +
            "                run_mount -o bind \"$_ext_sd\" \"$CHROOT/external_sd\" >/dev/null 2>&1 || true\n" +
            "                make_private_mount \"$CHROOT/external_sd\"\n" +
            "            fi\n" +
            "            ;;\n" +
            "    esac\n" +
            customMountSnippet +
            "}\n" +
            "\n" +
            ChrootManager.buildChrootProcessHelpersSnippet() +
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
            "    for _sub in external_sd sdcard dev/shm dev/pts dev proc sys tmp; do\n" +
            "        _tgt=\"$CHROOT/$_sub\"\n" +
            "        case \"$_dt_um\" in\n" +
            "            *\" $_tgt \"*)\n" +
            "                safe_umount_target \"$_tgt\"\n" +
            "                ;;\n" +
            "        esac\n" +
            "    done\n" +
            "    umount_image_if_needed\n" +
            "}\n" +
            "\n" +
            "cleanup_session() {\n" +
            "    [ \"$CLEANED_UP\" -eq 1 ] && return 0\n" +
            "    CLEANED_UP=1\n" +
            "    trap '' HUP INT TERM\n" +
            "    if [ -n \"$DEBIANTERM_RT\" ] && [ -x \"$DEBIANTERM_RT\" ]; then\n" +
            "        _dt_flags=''\n" +
            "        [ \"${DEBIANTERM_KILL_ALL_ON_EXIT:-0}\" = '1' ] && _dt_flags='--kill-all'\n" +
            "        [ \"$USE_NAMESPACES\" -eq 1 ] && _dt_flags=\"$_dt_flags --no-stale-ns\"\n" +
            "        _dt_ex=$(\"$DEBIANTERM_RT\" session-exit --chroot \"$CHROOT\" --session-dir \"$SESSION_DIR\" --session-id \"$SESSION_ID\" --owner-pid \"$$\" $_dt_flags 2>/dev/null) && {\n" +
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
            "                        umount_image_if_needed\n" +
            "                        rmdir \"$SESSION_DIR\" 2>/dev/null || true\n" +
            "                        ;;\n" +
            "                esac\n" +
            "            fi\n" +
            "            return 0\n" +
            "        }\n" +
            "    fi\n" +
            "    rm -f \"$SESSION_DIR/$$\" 2>/dev/null || true\n" +
            "    cleanup_session_procs\n" +
            "    _rem=$(count_live_sessions)\n" +
            "    if [ \"$_rem\" -eq 0 ]; then\n" +
            "        cleanup_orphans\n" +
            "        if [ \"${DEBIANTERM_KEEP_MOUNTED:-0}\" = '1' ]; then\n" +
            "            return 0\n" +
            "        fi\n" +
            "        if [ \"${DEBIANTERM_KILL_ALL_ON_EXIT:-0}\" = '1' ]; then\n" +
            "            umount_chroot force\n" +
            "            rmdir \"$SESSION_DIR\" 2>/dev/null || true\n" +
            "        else\n" +
            "            _left=$(count_chroot_procs)\n" +
            "            if [ \"$_left\" -eq 0 ]; then\n" +
            "                umount_chroot clean\n" +
            "                rmdir \"$SESSION_DIR\" 2>/dev/null || true\n" +
            "            fi\n" +
            "        fi\n" +
            "    fi\n" +
            "}\n" +
            "\n" +
            "can_use_unshare() {\n" +
            "    [ \"$USE_NAMESPACES\" -eq 1 ] || return 1\n" +
            "    command -v unshare >/dev/null 2>&1 || return 1\n" +
            "    unshare -m -u -i -p -f /system/bin/true >/dev/null 2>&1 && return 0\n" +
            "    return 1\n" +
            "}\n" +
            "\n" +
            "enter_container_cmd() {\n" +
            "    _mode=\"$1\"\n" +
            "    _cmd=\"$2\"\n" +
            "    _gsh='/bin/bash'\n" +
            "    if [ ! -x \"$CHROOT/bin/bash\" ] && [ ! -x \"$CHROOT/usr/bin/bash\" ] && [ ! -L \"$CHROOT/bin/bash\" ]; then\n" +
            "        if [ -x \"$CHROOT/bin/ash\" ] || [ -L \"$CHROOT/bin/ash\" ]; then _gsh='/bin/ash'; else _gsh='/bin/sh'; fi\n" +
            "    fi\n" +
            "    if can_use_unshare; then\n" +
            "        unshare -m -u -i -p -f /system/bin/sh -c '\n" +
            "            _ch=\"$1\"; _host=\"$2\"; _m=\"$3\"; _c=\"$4\"; _term=\"$5\"; _sid=\"$6\"; _sh=\"$7\"\n" +
            "            /data/adb/magisk/busybox mount --make-rprivate / >/dev/null 2>&1 || /data/adb/ksu/bin/busybox mount --make-rprivate / >/dev/null 2>&1 || /data/adb/ap/bin/busybox mount --make-rprivate / >/dev/null 2>&1 || mount --make-rprivate / >/dev/null 2>&1 || mount -o rprivate none / >/dev/null 2>&1 || true\n" +
            "            mount -o private none /data >/dev/null 2>&1 || true\n" +
            "            # Detach sibling container mounts from this private mount namespace so stopping another .img space can immediately detach its loop device\n" +
            "            _oms=\"\"\n" +
            "            while read -r _d _mp _r; do\n" +
            "                case \"$_mp\" in\n" +
            "                    /data/local/debian-containers/*)\n" +
            "                        case \"$_mp\" in \"$_ch\"|\"$_ch\"/*) ;; *) _oms=\"$_mp $_oms\" ;; esac\n" +
            "                        ;;\n" +
            "                esac\n" +
            "            done < /proc/mounts\n" +
            "            for _om in $_oms; do\n" +
            "                mount -o private none \"$_om\" >/dev/null 2>&1 || true\n" +
            "                umount \"$_om\" >/dev/null 2>&1 || umount -l \"$_om\" >/dev/null 2>&1 || true\n" +
            "            done\n" +
            "            mount -o private none \"$_ch/proc\" >/dev/null 2>&1 || true\n" +
            "            hostname \"$_host\" >/dev/null 2>&1 || true\n" +
            "            umount -l \"$_ch/proc\" >/dev/null 2>&1 || true\n" +
            "            mount -t proc proc \"$_ch/proc\" >/dev/null 2>&1 || true\n" +
            "            if [ \"$_m\" = \"exec\" ]; then\n" +
            "                exec env -i HOME=/root USER=root LOGNAME=root TERM=\"$_term\" COLORTERM=truecolor LANG=C.UTF-8 TMPDIR=/tmp DEBIANTERM_CONTAINER=\"$_host\" DEBIANTERM_SESSION_ID=\"$_sid\" PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin chroot \"$_ch\" \"$_sh\" -lc \"$_c\"\n" +
            "            elif [ -t 0 ] && [ -x \"$_ch/usr/bin/setsid\" ] && [ ! -L \"$_ch/usr/bin/setsid\" ]; then\n" +
            "                exec env -i HOME=/root USER=root LOGNAME=root TERM=\"$_term\" COLORTERM=truecolor LANG=C.UTF-8 TMPDIR=/tmp DEBIANTERM_CONTAINER=\"$_host\" DEBIANTERM_SESSION_ID=\"$_sid\" PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin chroot \"$_ch\" /usr/bin/setsid -w -c \"$_sh\" -c \"cd /root 2>/dev/null || true; exec $_sh -l\"\n" +
            "            else\n" +
            "                exec env -i HOME=/root USER=root LOGNAME=root TERM=\"$_term\" COLORTERM=truecolor LANG=C.UTF-8 TMPDIR=/tmp DEBIANTERM_CONTAINER=\"$_host\" DEBIANTERM_SESSION_ID=\"$_sid\" PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin chroot \"$_ch\" \"$_sh\" -c \"cd /root 2>/dev/null || true; exec $_sh -l\"\n" +
            "            fi\n" +
            "        ' _ \"$CHROOT\" \"$CONTAINER_HOST\" \"$_mode\" \"$_cmd\" \"${TERM:-xterm-256color}\" \"$SESSION_ID\" \"$_gsh\"\n" +
            "        return $?\n" +
            "    fi\n" +
            "    if [ \"$_mode\" = \"exec\" ]; then\n" +
            "        env -i HOME=/root USER=root LOGNAME=root TERM=\"${TERM:-xterm-256color}\" COLORTERM=truecolor LANG=C.UTF-8 TMPDIR=/tmp DEBIANTERM_CONTAINER=\"$CONTAINER_HOST\" DEBIANTERM_SESSION_ID=\"$SESSION_ID\" \\\n" +
            "            PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \\\n" +
            "            chroot \"$CHROOT\" \"$_gsh\" -lc \"$_cmd\"\n" +
            "    elif [ -t 0 ] && [ -x \"$CHROOT/usr/bin/setsid\" ] && [ ! -L \"$CHROOT/usr/bin/setsid\" ]; then\n" +
            "        env -i HOME=/root USER=root LOGNAME=root TERM=\"${TERM:-xterm-256color}\" COLORTERM=truecolor LANG=C.UTF-8 TMPDIR=/tmp DEBIANTERM_CONTAINER=\"$CONTAINER_HOST\" DEBIANTERM_SESSION_ID=\"$SESSION_ID\" \\\n" +
            "            PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \\\n" +
            "            chroot \"$CHROOT\" /usr/bin/setsid -w -c \"$_gsh\" -l\n" +
            "    else\n" +
            "        env -i HOME=/root USER=root LOGNAME=root TERM=\"${TERM:-xterm-256color}\" COLORTERM=truecolor LANG=C.UTF-8 TMPDIR=/tmp DEBIANTERM_CONTAINER=\"$CONTAINER_HOST\" DEBIANTERM_SESSION_ID=\"$SESSION_ID\" \\\n" +
            "            PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \\\n" +
            "            chroot \"$CHROOT\" \"$_gsh\" -l\n" +
            "    fi\n" +
            "}\n" +
            "\n" +
            "case \"$1\" in\n" +
            "    mount)\n" +
            "        mount_chroot || exit 1\n" +
            "        echo \"Mounted $CONTAINER_ID at $CHROOT\"\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    status)\n" +
            "        _active=$(count_live_sessions)\n" +
            "        _pcount=$(count_chroot_procs)\n" +
            "        if is_mounted \"$CHROOT/proc\" || ( [ \"$IS_IMAGE\" -eq 1 ] && is_mounted \"$CHROOT\" ); then\n" +
            "            _ld=$(find_loop_for_image 2>/dev/null || true)\n" +
            "            echo \"Container $CONTAINER_ID mounted ($CHROOT) - $_active active session(s), $_pcount process(es) ${_ld:+loop=$_ld}\"\n" +
            "        else\n" +
            "            echo \"Container $CONTAINER_ID stopped ($CHROOT) - $_pcount process(es)\"\n" +
            "        fi\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    procs)\n" +
            "        list_chroot_procs\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    cleanup)\n" +
            "        cleanup_orphans\n" +
            "        echo \"REAPED=$LAST_REAPED_COUNT\"\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    stop|umount)\n" +
            "        clear_session_files\n" +
            "        umount_chroot force\n" +
            "        echo \"Unmounted container $CONTAINER_ID ($CHROOT)\"\n" +
            "        exit 0\n" +
            "        ;;\n" +
            "    exec)\n" +
            "        shift\n" +
            "        mount_chroot || exit 1\n" +
            "        register_session\n" +
            "        trap cleanup_session EXIT HUP INT TERM\n" +
            "        if [ \"$#\" -eq 1 ]; then\n" +
            "            _EXEC_CMD=\"$1\"\n" +
            "        else\n" +
            "            _EXEC_CMD=\"$*\"\n" +
            "        fi\n" +
            "        RC=0\n" +
            "        enter_container_cmd exec \"$_EXEC_CMD\" || RC=$?\n" +
            "        cleanup_session\n" +
            "        exit \"$RC\"\n" +
            "        ;;\n" +
            "esac\n" +
            "\n" +
            "mount_chroot || exit 1\n" +
            "register_session\n" +
            "trap cleanup_session EXIT HUP INT TERM\n" +
            "RC=0\n" +
            "enter_container_cmd shell '' || RC=$?\n" +
            "cleanup_session\n" +
            "exit \"$RC\"\n";
    }

    /**
     * Creates a sparse ext4 .img file, formats it with mkfs.ext4/mke2fs, and mounts it at rootfsPath.
     */
    public static String buildCreateExt4ImageCommand(ContainerSpec spec) {
        if (spec == null || !spec.isImageContainer() || spec.isDefaultLegacy) {
            throw new IllegalArgumentException("Expected managed image ContainerSpec");
        }
        if (!isSafeManagedPath(spec.imagePath) || !isSafeManagedPath(spec.rootfsPath)) {
            throw new IllegalArgumentException("Unsafe managed container path");
        }
        String qImg = ChrootManager.shellQuote(spec.imagePath);
        String qMnt = ChrootManager.shellQuote(spec.rootfsPath);
        String qParent = ChrootManager.shellQuote(BASE_CONTAINERS_DIR);
        String qLabel = ChrootManager.shellQuote(buildExt4Label(spec.id));
        int sizeMb = clampImageSizeMb(spec.imageSizeMb);

        return "set -e\n" +
            "IMG=" + qImg + "\n" +
            "MNT=" + qMnt + "\n" +
            "SIZE_MB=" + sizeMb + "\n" +
            "LABEL=" + qLabel + "\n" +
            "mkdir -p " + qParent + " \"$MNT\"\n" +
            "if grep -qs \" $MNT \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then\n" +
            "    umount \"$MNT\" 2>/dev/null || umount -l \"$MNT\" 2>/dev/null || true\n" +
            "fi\n" +
            "for _ld in $(losetup -j \"$IMG\" 2>/dev/null | awk -F: '{print $1}') $(losetup -a 2>/dev/null | grep -F \"$IMG\" | awk -F: '{print $1}'); do\n" +
            "    [ -n \"$_ld\" ] && losetup -d \"$_ld\" 2>/dev/null || true\n" +
            "done\n" +
            "rm -f \"$IMG\"\n" +
            "if command -v truncate >/dev/null 2>&1; then\n" +
            "    truncate -s \"${SIZE_MB}M\" \"$IMG\"\n" +
            "elif command -v fallocate >/dev/null 2>&1; then\n" +
            "    fallocate -l \"${SIZE_MB}M\" \"$IMG\"\n" +
            "else\n" +
            "    dd if=/dev/zero of=\"$IMG\" bs=1048576 count=0 seek=\"$SIZE_MB\"\n" +
            "fi\n" +
            "chmod 600 \"$IMG\"\n" +
            "if command -v chcon >/dev/null 2>&1; then\n" +
            "    chcon u:object_r:media_rw_data_file:s0 \"$IMG\" 2>/dev/null || chcon u:object_r:vold_data_file:s0 \"$IMG\" 2>/dev/null || true\n" +
            "fi\n" +
            "if command -v mkfs.ext4 >/dev/null 2>&1; then\n" +
            "    mkfs.ext4 -F -L \"$LABEL\" \"$IMG\" >/dev/null\n" +
            "elif command -v mke2fs >/dev/null 2>&1; then\n" +
            "    mke2fs -t ext4 -F -L \"$LABEL\" \"$IMG\" >/dev/null\n" +
            "else\n" +
            "    rm -f \"$IMG\"\n" +
            "    echo " + ChrootManager.shellQuote(AppI18n.tr(
                "Error: mkfs.ext4 / mke2fs no encontrado en Android",
                "Error: mkfs.ext4 / mke2fs not found on Android"
            )) + " >&2\n" +
            "    exit 12\n" +
            "fi\n" +
            "_dev=$(losetup -f -s \"$IMG\" 2>/dev/null || losetup -f --show \"$IMG\" 2>/dev/null || true)\n" +
            "if [ -z \"$_dev\" ]; then\n" +
            "    _cand=$(losetup -f 2>/dev/null || true)\n" +
            "    if [ -n \"$_cand\" ] && losetup \"$_cand\" \"$IMG\" 2>/dev/null; then\n" +
            "        _dev=\"$_cand\"\n" +
            "    fi\n" +
            "fi\n" +
            "if [ -n \"$_dev\" ]; then\n" +
            "    if ! (mount -t ext4 -o rw,noatime \"$_dev\" \"$MNT\" || mount -o rw \"$_dev\" \"$MNT\"); then\n" +
            "        losetup -d \"$_dev\" 2>/dev/null || true\n" +
            "        exit 1\n" +
            "    fi\n" +
            "else\n" +
            "    mount -t ext4 -o loop,rw,noatime \"$IMG\" \"$MNT\"\n" +
            "fi\n" +
            "chmod 755 \"$MNT\"\n" +
            "echo \"IMG_READY=${_dev:-loop}\"\n";
    }

    /**
     * Builds a single batched read-only root script that inspects all containers at once,
     * preserving single-shot su hygiene without spamming Magisk prompts.
     */
    public static String buildInspectContainersCommand(List<ContainerSpec> specs) {
        StringBuilder sb = new StringBuilder();
        sb.append("if [ \"$(id -u)\" != '0' ]; then exit 13; fi\n");
        if (specs == null) return sb.toString();
        for (ContainerSpec s : specs) {
            if (s == null) continue;
            String qId = ChrootManager.shellQuote(s.id);
            String qRoot = ChrootManager.shellQuote(s.rootfsPath);
            String qImg = ChrootManager.shellQuote(s.imagePath);
            String qScript = ChrootManager.shellQuote(s.entryScriptPath);
            String sessDir = s.isDefaultLegacy
                ? ("/data/local/debian".equals(s.rootfsPath)
                    ? "/dev/chroot_sessions"
                    : "/dev/chroot_sessions/" + s.rootfsPath.replaceAll("[^A-Za-z0-9._-]", "_"))
                : ("/dev/chroot_sessions/dt_" + s.id);
            String qSess = ChrootManager.shellQuote(sessDir);

            sb.append("echo ").append(ChrootManager.shellQuote(MARKER_BEGIN + s.id)).append('\n');
            sb.append("_C=").append(qRoot).append('\n');
            sb.append("_I=").append(qImg).append('\n');
            sb.append("_S=").append(qScript).append('\n');
            sb.append("_D=").append(qSess).append('\n');
            sb.append("_IS_IMG=").append(s.isImageContainer() ? "1" : "0").append('\n');
            sb.append("_EX=0; _MNT=0\n");
            sb.append("if ( [ -x \"$_C/bin/bash\" ] || [ -x \"$_C/usr/bin/bash\" ] || [ -x \"$_C/bin/ash\" ] || [ -x \"$_C/bin/sh\" ] || [ -x \"$_C/bin/busybox\" ] || [ -L \"$_C/bin/sh\" ] ) && ( [ -f \"$_C/etc/debian_version\" ] || [ -f \"$_C/etc/os-release\" ] || [ -f \"$_C/usr/lib/os-release\" ] || [ -f \"$_C/etc/alpine-release\" ] || [ -f \"$_C/etc/arch-release\" ] ); then _EX=1; fi\n");
            sb.append("if [ \"$_IS_IMG\" -eq 1 ] && [ -f \"$_I\" ]; then\n");
            sb.append("  _EX=1\n");
            sb.append("  if grep -qs \" $_C \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then _MNT=1; fi\n");
            sb.append("  _ld=$(losetup -j \"$_I\" 2>/dev/null | awk -F: 'NR==1{print $1}')\n");
            sb.append("  [ -z \"$_ld\" ] && _ld=$(losetup -a 2>/dev/null | grep -F \"$_I\" | awk -F: 'NR==1{print $1}')\n");
            sb.append("  [ -n \"$_ld\" ] && printf 'LOOP=%s\\n' \"$_ld\"\n");
            sb.append("  _used=$(du -sh \"$_I\" 2>/dev/null | awk '{print $1}')\n");
            sb.append("  _virt=$(ls -lh \"$_I\" 2>/dev/null | awk '{print $5}')\n");
            sb.append("  [ -n \"$_used\" ] && printf 'IMG_USED=%s\\n' \"$_used\"\n");
            sb.append("  [ -n \"$_virt\" ] && printf 'IMG_VIRT=%s\\n' \"$_virt\"\n");
            sb.append("else\n");
            sb.append("  if grep -qs \" $_C/proc \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then _MNT=1; fi\n");
            sb.append("  if [ -d \"$_C\" ] && [ \"$_C\" != '/' ] && [ \"$_C\" != '/data' ]; then\n");
            sb.append("    if command -v timeout >/dev/null 2>&1; then\n");
            sb.append("      timeout 2 du -shx \"$_C\" 2>/dev/null | awk '{print \"SIZE=\" $1}' || true\n");
            sb.append("    else\n");
            sb.append("      du -shx \"$_C\" 2>/dev/null | awk '{print \"SIZE=\" $1}' || true\n");
            sb.append("    fi\n");
            sb.append("  fi\n");
            sb.append("fi\n");
            sb.append("printf 'EXISTS=%s\\n' \"$_EX\"\n");
            sb.append("printf 'MOUNTED=%s\\n' \"$_MNT\"\n");
            sb.append("if [ -x \"$_S\" ]; then echo 'SCRIPT=1'; else echo 'SCRIPT=0'; fi\n");
            sb.append("if [ -f \"$_C/etc/os-release\" ]; then\n");
            sb.append("  sed -n 's/^PRETTY_NAME=\"\\(.*\\)\"/PRETTY=\\1/p' \"$_C/etc/os-release\" | head -n 1\n");
            sb.append("fi\n");
            sb.append("if [ -f \"$_C/etc/debian_version\" ]; then\n");
            sb.append("  printf 'VER=%s\\n' \"$(head -n 1 \"$_C/etc/debian_version\" 2>/dev/null)\"\n");
            sb.append("fi\n");
            sb.append("_mc=$({ grep -F \"$_C\" /proc/mounts 2>/dev/null | awk '{print $2}'; grep -F \"$_C\" /proc/1/mountinfo 2>/dev/null | awk '{print $5}'; } | sort -u | wc -l | tr -d ' ')\n");
            sb.append("printf 'MOUNTS=%s\\n' \"${_mc:-0}\"\n");
            sb.append("_sc=0\n");
            sb.append("if [ -d \"$_D\" ]; then\n");
            sb.append("  for _sf in \"$_D\"/*; do\n");
            sb.append("    [ -f \"$_sf\" ] || continue\n");
            sb.append("    _sp=$(basename \"$_sf\")\n");
            sb.append("    kill -0 \"$_sp\" 2>/dev/null && _sc=$((_sc + 1))\n");
            sb.append("  done\n");
            sb.append("fi\n");
            sb.append("printf 'SESSIONS=%s\\n' \"$_sc\"\n");
            sb.append("echo ").append(ChrootManager.shellQuote(MARKER_END)).append('\n');
        }
        return sb.toString();
    }

    public static Map<String, ContainerRuntimeStatus> parseInspectContainersOutput(
        String stdout,
        List<ContainerSpec> specs
    ) {
        Map<String, ContainerRuntimeStatus> map = new LinkedHashMap<>();
        if (specs != null) {
            for (ContainerSpec s : specs) {
                if (s != null) {
                    map.put(s.id, new ContainerRuntimeStatus(s.id));
                }
            }
        }
        if (stdout == null || stdout.isEmpty()) return map;

        ContainerRuntimeStatus current = null;
        String pretty = "";
        String ver = "";
        for (String rawLine : stdout.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.startsWith(MARKER_BEGIN)) {
                String id = line.substring(MARKER_BEGIN.length()).trim();
                current = map.get(id);
                if (current == null) {
                    current = new ContainerRuntimeStatus(id);
                    map.put(id, current);
                }
                pretty = "";
                ver = "";
                continue;
            }
            if (line.equals(MARKER_END)) {
                if (current != null) {
                    finalizeParsedStatus(current, pretty, ver);
                }
                current = null;
                continue;
            }
            if (current == null) continue;
            if (line.equals("EXISTS=1")) current.exists = true;
            else if (line.equals("MOUNTED=1")) current.rootfsMounted = true;
            else if (line.equals("SCRIPT=1")) current.entryScriptExists = true;
            else if (line.startsWith("PRETTY=")) pretty = line.substring("PRETTY=".length()).trim();
            else if (line.startsWith("VER=")) ver = line.substring("VER=".length()).trim();
            else if (line.startsWith("SIZE=")) current.sizeSummary = line.substring("SIZE=".length()).trim();
            else if (line.startsWith("IMG_USED=")) current.imageUsedSize = line.substring("IMG_USED=".length()).trim();
            else if (line.startsWith("IMG_VIRT=")) current.imageVirtualSize = line.substring("IMG_VIRT=".length()).trim();
            else if (line.startsWith("LOOP=")) current.loopDevice = line.substring("LOOP=".length()).trim();
            else if (line.startsWith("MOUNTS=")) {
                try {
                    current.activeMountsCount = Integer.parseInt(line.substring("MOUNTS=".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("SESSIONS=")) {
                try {
                    current.activeSessionsCount = Integer.parseInt(line.substring("SESSIONS=".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("PROCS=")) {
                try {
                    current.activeProcessCount = Integer.parseInt(line.substring("PROCS=".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("ORPHANS=")) {
                try {
                    current.orphanProcessCount = Integer.parseInt(line.substring("ORPHANS=".length()).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("MEM_KB=")) {
                try {
                    current.memoryRssKb = Math.max(0L, Long.parseLong(line.substring("MEM_KB=".length()).trim()));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (current != null) {
            finalizeParsedStatus(current, pretty, ver);
        }
        return map;
    }

    private static void finalizeParsedStatus(ContainerRuntimeStatus st, String pretty, String ver) {
        if (!pretty.isEmpty()) {
            st.debianPrettyName = pretty;
        } else if (!ver.isEmpty()) {
            st.debianPrettyName = "Debian " + ver;
        }
        if (st.sizeSummary.isEmpty() && !st.imageUsedSize.isEmpty()) {
            st.sizeSummary = st.imageVirtualSize.isEmpty()
                ? st.imageUsedSize
                : (st.imageUsedSize + " / " + st.imageVirtualSize);
        }
    }

    /**
     * Unmounts all virtual bind mounts, and for .img containers unmounts the ext4 image
     * and detaches all associated loopback devices.
     */
    public static String buildUnmountContainerCommand(ContainerSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("ContainerSpec cannot be null");
        }
        String qChroot = ChrootManager.shellQuote(spec.rootfsPath);
        String qScript = ChrootManager.shellQuote(spec.entryScriptPath);
        String sessionDir = spec.isDefaultLegacy
            ? ("/data/local/debian".equals(spec.rootfsPath)
                ? "/dev/chroot_sessions"
                : "/dev/chroot_sessions/" + spec.rootfsPath.replaceAll("[^A-Za-z0-9._-]", "_"))
            : ("/dev/chroot_sessions/dt_" + spec.id);
        String rt = ChrootManager.getRuntimeHelperPath();
        StringBuilder sb = new StringBuilder();
        sb.append("CH=").append(qChroot).append('\n');
        sb.append("CHROOT=\"$CH\"\n");
        sb.append("SESSION_DIR=").append(ChrootManager.shellQuote(sessionDir)).append('\n');
        sb.append("_dt_priv() {\n");
        sb.append("  [ -n \"$1\" ] || return 0\n");
        sb.append("  mount -o private none \"$1\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$1\" >/dev/null 2>&1 || mount --make-rprivate \"$1\" >/dev/null 2>&1 || true\n");
        sb.append("}\n");
        sb.append("_dt_um() {\n");
        sb.append("  _t=\"$1\"; [ -n \"$_t\" ] || return 0\n");
        sb.append("  _dt_priv \"$_t\"\n");
        sb.append("  _try=0\n");
        sb.append("  while [ \"$_try\" -lt 4 ] && grep -Fq \" $_t \" /proc/mounts 2>/dev/null; do\n");
        sb.append("    if ! umount \"$_t\" 2>/dev/null; then umount -l \"$_t\" 2>/dev/null || true; break; fi\n");
        sb.append("    _try=$((_try + 1))\n");
        sb.append("  done\n");
        sb.append("}\n");
        if (spec.isImageContainer()) {
            String qImg = ChrootManager.shellQuote(spec.imagePath);
            sb.append("IMG=").append(qImg).append('\n');
            sb.append("_dt_um_img() {\n");
            sb.append("  if grep -Fq \" $CH \" /proc/mounts 2>/dev/null; then\n");
            sb.append("    sync 2>/dev/null || true\n");
            sb.append("    _u=0\n");
            sb.append("    while [ \"$_u\" -lt 4 ] && grep -Fq \" $CH \" /proc/mounts 2>/dev/null; do\n");
            sb.append("      umount \"$CH\" 2>/dev/null && break\n");
            sb.append("      _u=$((_u + 1))\n");
            sb.append("      sleep 0.1 2>/dev/null || sleep 1\n");
            sb.append("    done\n");
            sb.append("    grep -Fq \" $CH \" /proc/mounts 2>/dev/null && { umount -l \"$CH\" 2>/dev/null || true; }\n");
            sb.append("  fi\n");
            sb.append("  _d=0\n");
            sb.append("  while [ \"$_d\" -lt 5 ]; do\n");
            sb.append("    _lds=$(losetup -j \"$IMG\" 2>/dev/null | awk -F: '{print $1}')\n");
            sb.append("    [ -z \"$_lds\" ] && _lds=$(losetup -a 2>/dev/null | grep -F \"$IMG\" | awk -F: '{print $1}')\n");
            sb.append("    [ -z \"$_lds\" ] && break\n");
            sb.append("    for _ld in $_lds; do [ -n \"$_ld\" ] && losetup -d \"$_ld\" 2>/dev/null || true; done\n");
            sb.append("    _d=$((_d + 1))\n");
            sb.append("    sleep 0.15 2>/dev/null || sleep 1\n");
            sb.append("  done\n");
            sb.append("}\n");
        }
        if (!rt.isEmpty()) {
            sb.append("if [ -x ").append(ChrootManager.shellQuote(rt)).append(" ]; then\n");
            sb.append("  _ex=$(").append(ChrootManager.shellQuote(rt))
                .append(" session-exit --chroot \"$CH\" --session-dir \"$SESSION_DIR\" --kill-all 2>/dev/null) && {\n");
            sb.append("    _dt_priv \"$CH/dev/pts\"; _dt_priv \"$CH/dev\"; _dt_priv \"$CH/sdcard\"; _dt_priv \"$CH/external_sd\"\n");
            sb.append("    printf '%s\\n' \"$_ex\" | while IFS= read -r _l; do\n");
            sb.append("      case \"$_l\" in UMOUNT=*) _dt_um \"${_l#UMOUNT=}\" ;; esac\n");
            sb.append("    done\n");
            if (spec.isImageContainer()) {
                sb.append("    _dt_um_img\n");
            }
            sb.append("    rmdir \"$SESSION_DIR\" 2>/dev/null || true\n");
            sb.append("    echo ").append(ChrootManager.shellQuote(AppI18n.tr("Contenedor desmontado.", "Container unmounted."))).append('\n');
            sb.append("    exit 0\n");
            sb.append("  }\n");
            sb.append("fi\n");
        }
        sb.append("CHROOT_REAL=$(cd \"$CHROOT\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$CHROOT\")\n");
        sb.append("SESSION_ID=''\n");
        sb.append("LAST_REAPED_COUNT=0\n");
        sb.append("SC=").append(qScript).append('\n');
        sb.append(ChrootManager.buildChrootProcessHelpersSnippet());
        sb.append("if [ -x \"$SC\" ]; then \"$SC\" umount 2>/dev/null || true; fi\n");
        sb.append("clear_session_files\n");
        sb.append("stop_all_chroot_procs\n");
        sb.append("_dt_priv \"$CH/dev/pts\"; _dt_priv \"$CH/dev\"; _dt_priv \"$CH/sdcard\"; _dt_priv \"$CH/external_sd\"\n");
        sb.append("for _sub in external_sd sdcard dev/shm dev/pts dev proc sys tmp; do\n");
        sb.append("  _dt_um \"$CH/$_sub\"\n");
        sb.append("done\n");
        if (spec.isImageContainer()) {
            sb.append("_dt_um_img\n");
        }
        sb.append("echo ").append(ChrootManager.shellQuote(AppI18n.tr("Contenedor desmontado.", "Container unmounted."))).append('\n');
        return sb.toString();
    }

    /**
     * Builds a safe clone command supporting all 4 combinations:
     * IMG->IMG, DIR->DIR, DIR->IMG (pack existing chroot into .img!), and IMG->DIR.
     * Never unmounts or modifies a DIR source (safe even on live /data/local/debian).
     */
    public static String buildCloneContainerCommand(ContainerSpec src, ContainerSpec dst) {
        if (src == null || dst == null) {
            throw new IllegalArgumentException("Source and destination specs are required");
        }
        if (dst.isDefaultLegacy || !isSafeManagedPath(dst.rootfsPath) || !isSafeManagedPath(dst.entryScriptPath)) {
            throw new IllegalArgumentException("Destination must be a safe managed container");
        }
        if (dst.isImageContainer() && !isSafeManagedPath(dst.imagePath)) {
            throw new IllegalArgumentException("Unsafe destination image path");
        }
        if (src.id.equals(dst.id)) {
            throw new IllegalArgumentException("Source and destination container IDs must differ");
        }

        String qDstBase = ChrootManager.shellQuote(dst.getContainerBaseDir());
        String qDstRoot = ChrootManager.shellQuote(dst.rootfsPath);
        String qDstHost = ChrootManager.shellQuote(dst.id);

        StringBuilder sb = new StringBuilder();
        sb.append("set -e\n");
        sb.append("mkdir -p ").append(ChrootManager.shellQuote(BASE_CONTAINERS_DIR))
            .append(' ').append(qDstBase).append('\n');

        // Helper snippet to copy rootfs entries excluding Android virtual/storage mounts
        String copyRootfsTree =
            "copy_rootfs_tree() {\n" +
            "  _from=\"$1\"; _to=\"$2\"\n" +
            "  mkdir -p \"$_to\"\n" +
            "  for _e in \"$_from\"/* \"$_from\"/.*; do\n" +
            "    [ -e \"$_e\" ] || [ -L \"$_e\" ] || continue\n" +
            "    _bn=$(basename \"$_e\")\n" +
            "    case \"$_bn\" in\n" +
            "      .|..|dev|proc|sys|tmp|sdcard|external_sd|storage|mnt|lost+found) continue ;;\n" +
            "    esac\n" +
            "    cp -a \"$_e\" \"$_to/\"\n" +
            "  done\n" +
            "  mkdir -p \"$_to/dev\" \"$_to/dev/pts\" \"$_to/proc\" \"$_to/sys\" \"$_to/tmp\" \"$_to/dev/shm\" \"$_to/sdcard\" \"$_to/external_sd\"\n" +
            "  chmod 1777 \"$_to/tmp\" \"$_to/dev/shm\" 2>/dev/null || true\n" +
            "  printf '%s\\n' " + qDstHost + " > \"$_to/etc/hostname\" 2>/dev/null || true\n" +
            "}\n";

        sb.append(copyRootfsTree);

        if (src.isImageContainer() && dst.isImageContainer()) {
            // IMG -> IMG via fresh sparse ext4 + filesystem copy: preserves 100% sparseness on Toybox
            // (avoids inflating 8GB-32GB sparse images), assigns new UUID/label/hostname, and works even if src is mounted.
            String qSrcImg = ChrootManager.shellQuote(src.imagePath);
            String qSrcRoot = ChrootManager.shellQuote(src.rootfsPath);
            sb.append("SRC_IMG=").append(qSrcImg).append('\n');
            sb.append("SRC_MNT=").append(qSrcRoot).append('\n');
            sb.append("if [ ! -f \"$SRC_IMG\" ]; then echo ")
                .append(ChrootManager.shellQuote(AppI18n.tr("Imagen origen no encontrada", "Source image not found")))
                .append(" >&2; exit 2; fi\n");
            sb.append("if command -v chcon >/dev/null 2>&1; then chcon u:object_r:media_rw_data_file:s0 \"$SRC_IMG\" 2>/dev/null || true; fi\n");
            sb.append("_WE_MOUNTED_SRC=0; _SRC_LD=''\n");
            sb.append("if ! grep -qs \" $SRC_MNT \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then\n");
            sb.append("  mkdir -p \"$SRC_MNT\"\n");
            sb.append("  _SRC_LD=$(losetup -f -s \"$SRC_IMG\" 2>/dev/null || losetup -f --show \"$SRC_IMG\" 2>/dev/null || true)\n");
            sb.append("  if [ -n \"$_SRC_LD\" ]; then mount -t ext4 -o ro \"$_SRC_LD\" \"$SRC_MNT\" || mount -o ro \"$_SRC_LD\" \"$SRC_MNT\"; else mount -t ext4 -o loop,ro \"$SRC_IMG\" \"$SRC_MNT\"; fi\n");
            sb.append("  _WE_MOUNTED_SRC=1\n");
            sb.append("fi\n");
            sb.append(buildCreateExt4ImageCommand(dst));
            sb.append("copy_rootfs_tree \"$SRC_MNT\" ").append(qDstRoot).append('\n');
            sb.append("sync 2>/dev/null || true\n");
            sb.append(buildUnmountContainerCommand(dst));
            sb.append("if [ \"$_WE_MOUNTED_SRC\" -eq 1 ]; then\n");
            sb.append("  umount \"$SRC_MNT\" 2>/dev/null || umount -l \"$SRC_MNT\" 2>/dev/null || true\n");
            sb.append("  [ -n \"$_SRC_LD\" ] && losetup -d \"$_SRC_LD\" 2>/dev/null || true\n");
            sb.append("fi\n");
            sb.append("echo 'CLONE_OK'\n");
            return sb.toString();
        }

        if (!src.isImageContainer() && !dst.isImageContainer()) {
            // DIR -> DIR (never unmounts src — safe even on live /data/local/debian!)
            String qSrcRoot = ChrootManager.shellQuote(src.rootfsPath);
            sb.append("SRC_ROOT=").append(qSrcRoot).append('\n');
            sb.append("DST_ROOT=").append(qDstRoot).append('\n');
            sb.append("if [ ! -x \"$SRC_ROOT/bin/bash\" ]; then echo ")
                .append(ChrootManager.shellQuote(AppI18n.tr("Rootfs origen no encontrado", "Source rootfs not found")))
                .append(" >&2; exit 2; fi\n");
            sb.append("copy_rootfs_tree \"$SRC_ROOT\" \"$DST_ROOT\"\n");
            sb.append("echo 'CLONE_OK'\n");
            return sb.toString();
        }

        if (!src.isImageContainer() && dst.isImageContainer()) {
            // DIR -> IMG (packs existing chroot directory into a portable sparse ext4 .img!)
            String qSrcRoot = ChrootManager.shellQuote(src.rootfsPath);
            sb.append("SRC_ROOT=").append(qSrcRoot).append('\n');
            sb.append("if [ ! -x \"$SRC_ROOT/bin/bash\" ]; then echo ")
                .append(ChrootManager.shellQuote(AppI18n.tr("Rootfs origen no encontrado", "Source rootfs not found")))
                .append(" >&2; exit 2; fi\n");
            sb.append(buildCreateExt4ImageCommand(dst));
            sb.append("copy_rootfs_tree \"$SRC_ROOT\" ").append(qDstRoot).append('\n');
            sb.append("sync 2>/dev/null || true\n");
            sb.append(buildUnmountContainerCommand(dst));
            sb.append("echo 'CLONE_OK'\n");
            return sb.toString();
        }

        // IMG -> DIR
        String qSrcImg = ChrootManager.shellQuote(src.imagePath);
        String qSrcRoot = ChrootManager.shellQuote(src.rootfsPath);
        sb.append("SRC_IMG=").append(qSrcImg).append('\n');
        sb.append("SRC_MNT=").append(qSrcRoot).append('\n');
        sb.append("DST_ROOT=").append(qDstRoot).append('\n');
        sb.append("if [ ! -f \"$SRC_IMG\" ]; then echo ")
                .append(ChrootManager.shellQuote(AppI18n.tr("Imagen origen no encontrada", "Source image not found")))
                .append(" >&2; exit 2; fi\n");
        sb.append("if command -v chcon >/dev/null 2>&1; then chcon u:object_r:media_rw_data_file:s0 \"$SRC_IMG\" 2>/dev/null || true; fi\n");
        sb.append("_WE_MOUNTED=0\n");
        sb.append("if ! grep -qs \" $SRC_MNT \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then\n");
        sb.append("  mkdir -p \"$SRC_MNT\"\n");
        sb.append("  _ld=$(losetup -f -s \"$SRC_IMG\" 2>/dev/null || losetup -f --show \"$SRC_IMG\" 2>/dev/null || true)\n");
        sb.append("  if [ -n \"$_ld\" ]; then mount -t ext4 -o ro \"$_ld\" \"$SRC_MNT\" || mount -o ro \"$_ld\" \"$SRC_MNT\"; else mount -t ext4 -o loop,ro \"$SRC_IMG\" \"$SRC_MNT\"; fi\n");
        sb.append("  _WE_MOUNTED=1\n");
        sb.append("fi\n");
        sb.append("copy_rootfs_tree \"$SRC_MNT\" \"$DST_ROOT\"\n");
        sb.append("if [ \"$_WE_MOUNTED\" -eq 1 ]; then\n");
        sb.append("  umount \"$SRC_MNT\" 2>/dev/null || umount -l \"$SRC_MNT\" 2>/dev/null || true\n");
        sb.append("  [ -n \"$_ld\" ] && losetup -d \"$_ld\" 2>/dev/null || true\n");
        sb.append("fi\n");
        sb.append("echo 'CLONE_OK'\n");
        return sb.toString();
    }

    /**
     * Expands a sparse ext4 .img container cleanly offline (unmount -> truncate -> e2fsck -> resize2fs).
     */
    public static String buildResizeImageCommand(ContainerSpec spec, int newSizeMb) {
        if (spec == null || !spec.isImageContainer() || spec.isDefaultLegacy) {
            throw new IllegalArgumentException("Expected managed image ContainerSpec");
        }
        if (!isSafeManagedPath(spec.imagePath) || !isSafeManagedPath(spec.rootfsPath)) {
            throw new IllegalArgumentException("Unsafe image container path");
        }
        int clamped = clampImageSizeMb(newSizeMb);
        if (clamped <= spec.imageSizeMb) {
            throw new IllegalArgumentException(AppI18n.trf(
                "El nuevo tamaño debe ser mayor que el actual (%d MB)",
                "New size must be greater than current size (%d MB)",
                spec.imageSizeMb
            ));
        }
        String qImg = ChrootManager.shellQuote(spec.imagePath);
        String qMnt = ChrootManager.shellQuote(spec.rootfsPath);

        return "set -e\n" +
            buildUnmountContainerCommand(spec) +
            "IMG=" + qImg + "\n" +
            "MNT=" + qMnt + "\n" +
            "NEW_MB=" + clamped + "\n" +
            "if [ ! -f \"$IMG\" ]; then echo " + ChrootManager.shellQuote(AppI18n.tr(
                "Error: archivo .img no encontrado",
                "Error: .img file not found"
            )) + " >&2; exit 2; fi\n" +
            "if grep -qs \" $MNT \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then\n" +
            "    echo " + ChrootManager.shellQuote(AppI18n.tr(
                "Error: el contenedor sigue montado. Cierra las sesiones antes de ampliar.",
                "Error: container is still mounted. Close all sessions before resizing."
            )) + " >&2\n" +
            "    exit 16\n" +
            "fi\n" +
            "if command -v truncate >/dev/null 2>&1; then\n" +
            "    truncate -s \"${NEW_MB}M\" \"$IMG\"\n" +
            "else\n" +
            "    dd if=/dev/zero of=\"$IMG\" bs=1048576 count=0 seek=\"$NEW_MB\"\n" +
            "fi\n" +
            "if command -v e2fsck >/dev/null 2>&1; then\n" +
            "    _fsck_rc=0\n" +
            "    e2fsck -f -p \"$IMG\" >/dev/null 2>&1 || _fsck_rc=$?\n" +
            "    if [ \"$_fsck_rc\" -ge 4 ]; then\n" +
            "        echo \"" + AppI18n.tr(
                "Error: e2fsck reportó errores graves (exit $_fsck_rc)",
                "Error: e2fsck reported serious errors (exit $_fsck_rc)"
            ) + "\" >&2\n" +
            "        exit \"$_fsck_rc\"\n" +
            "    fi\n" +
            "fi\n" +
            "if command -v resize2fs >/dev/null 2>&1; then\n" +
            "    resize2fs \"$IMG\" >/dev/null\n" +
            "else\n" +
            "    echo " + ChrootManager.shellQuote(AppI18n.tr(
                "Error: resize2fs no encontrado en Android",
                "Error: resize2fs not found on Android"
            )) + " >&2\n" +
            "    exit 12\n" +
            "fi\n" +
            "echo \"RESIZED_MB=$NEW_MB\"\n";
    }

    /**
     * Safely deletes a managed container after unmounting and verifying ZERO active mounts remain
     * (guaranteeing rm -rf can never touch /sdcard, /dev, or host filesystems).
     */
    public static String buildDeleteContainerCommand(ContainerSpec spec) {
        if (spec == null || spec.isDefaultLegacy) {
            throw new IllegalArgumentException(AppI18n.tr(
                "No se puede eliminar el sistema principal /data/local/debian desde aquí",
                "Cannot delete the main system /data/local/debian from here"
            ));
        }
        String baseDir = spec.getContainerBaseDir();
        if (!isSafeManagedPath(baseDir) || !isSafeManagedPath(spec.rootfsPath)) {
            throw new IllegalArgumentException(AppI18n.tr("Ruta de contenedor no segura: ", "Unsafe container path: ") + baseDir);
        }
        if (spec.isImageContainer() && !isSafeManagedPath(spec.imagePath)) {
            throw new IllegalArgumentException(AppI18n.tr("Ruta de imagen .img no segura: ", "Unsafe .img image path: ") + spec.imagePath);
        }
        String qBase = ChrootManager.shellQuote(baseDir);
        String qRoot = ChrootManager.shellQuote(spec.rootfsPath);
        StringBuilder sb = new StringBuilder();
        sb.append(buildUnmountContainerCommand(spec));
        sb.append("CH=").append(qRoot).append('\n');
        sb.append("BASE=").append(qBase).append('\n');
        sb.append("if grep -Fq \"$CH/\" /proc/mounts /proc/1/mountinfo 2>/dev/null || grep -qs \" $CH \" /proc/mounts /proc/1/mountinfo 2>/dev/null; then\n");
        sb.append("    echo ").append(ChrootManager.shellQuote(AppI18n.tr(
            "Error: aún hay montajes activos en el contenedor. Cierra todas las sesiones antes de borrar.",
            "Error: container still has active mounts. Close all sessions before deleting."
        ))).append(" >&2\n");
        sb.append("    exit 16\n");
        sb.append("fi\n");
        if (spec.isImageContainer()) {
            sb.append("rm -f ").append(ChrootManager.shellQuote(spec.imagePath)).append('\n');
        }
        sb.append("rm -rf \"$BASE\"\n");
        sb.append("echo 'DELETED_OK'\n");
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Root Execution Operations
    // -------------------------------------------------------------------------

    public static ChrootManager.ExecResult installContainerEntryScript(ContainerSpec spec) {
        return installContainerEntryScript(spec, null);
    }

    public static ChrootManager.ExecResult installContainerEntryScript(
        ContainerSpec spec,
        List<SpaceBindMount> customMounts
    ) {
        if (spec == null) {
            return new ChrootManager.ExecResult(-1, "", AppI18n.tr("ContainerSpec nulo", "Null ContainerSpec"));
        }
        if (spec.isDefaultLegacy) {
            return ChrootManager.installEntryScript(spec.rootfsPath, spec.entryScriptPath, false, customMounts);
        }
        String suBin = ChrootManager.resolveWorkingSuPath();
        String content = buildContainerEntryScript(spec, customMounts);
        File target = new File(spec.entryScriptPath);
        String parentDir = target.getParent() != null ? target.getParent() : BASE_CONTAINERS_DIR;
        String cmd = "mkdir -p " + ChrootManager.shellQuote(parentDir)
            + " && cat > " + ChrootManager.shellQuote(spec.entryScriptPath)
            + " && chmod 755 " + ChrootManager.shellQuote(spec.entryScriptPath);
        ChrootManager.ExecResult res = ChrootManager.execSuWithStdin(
            suBin, cmd, content.getBytes(StandardCharsets.UTF_8), 15);
        ChrootManager.invalidateStatusCache();
        return res;
    }

    private static final java.util.Set<String> sCheckedManagedScripts = new java.util.HashSet<>();

    public static void upgradeManagedContainerScriptIfOutdatedAsync(final ContainerSpec spec) {
        upgradeManagedContainerScriptIfOutdatedAsync(spec, null);
    }

    public static void upgradeManagedContainerScriptIfOutdatedAsync(
        final ContainerSpec spec,
        final List<SpaceBindMount> customMounts
    ) {
        if (spec == null || spec.isDefaultLegacy || spec.entryScriptPath.isEmpty()) return;
        synchronized (sCheckedManagedScripts) {
            if (!sCheckedManagedScripts.add(spec.id + "|" + spec.entryScriptPath)) {
                return;
            }
        }
        Thread t = new Thread(() -> {
            try {
                String suBin = ChrootManager.resolveWorkingSuPath();
                String qScript = ChrootManager.shellQuote(spec.entryScriptPath);
                String chkCmd = "if [ -f " + qScript + " ] && ! head -n 5 " + qScript
                    + " 2>/dev/null | grep -Fq '" + ChrootManager.ENTRY_SCRIPT_FAST_MARKER + "'; then echo NEED_UPGRADE; fi";
                ChrootManager.ExecResult chk = ChrootManager.execWithBinary(suBin, true, chkCmd, 6);
                if (!chk.isOk() || !chk.stdout.contains("NEED_UPGRADE")) {
                    return;
                }
                String content = buildContainerEntryScript(spec, customMounts);
                String qTmp = ChrootManager.shellQuote(spec.entryScriptPath + ".dt_tmp");
                String cmd = "cat > " + qTmp + " && chmod 755 " + qTmp + " && mv -f " + qTmp + " " + qScript;
                ChrootManager.execSuWithStdin(suBin, cmd, content.getBytes(StandardCharsets.UTF_8), 10);
            } catch (Throwable ignored) {
            }
        }, "DebianTerm-UpgradeContainerScript");
        t.setDaemon(true);
        t.start();
    }

    public static Map<String, ContainerRuntimeStatus> inspectAllContainers(List<ContainerSpec> specs) {
        if (specs == null || specs.isEmpty()) {
            return Collections.emptyMap();
        }
        String suBin = ChrootManager.resolveWorkingSuPath();
        String rt = ChrootManager.getRuntimeHelperPath();
        if (!rt.isEmpty()) {
            StringBuilder cmd = new StringBuilder();
            cmd.append(ChrootManager.shellQuote(rt)).append(" inspect-all");
            for (ContainerSpec s : specs) {
                if (s == null) continue;
                String arg = s.id + "|" + s.rootfsPath + "|" + s.imagePath + "|"
                    + s.entryScriptPath + "|" + (s.isImageContainer() ? "1" : "0");
                cmd.append(' ').append(ChrootManager.shellQuote(arg));
            }
            ChrootManager.ExecResult rtRes = ChrootManager.execWithBinary(suBin, true, cmd.toString(), 15);
            if ((rtRes.isOk() || rtRes.exitCode == 124) && rtRes.stdout.contains(MARKER_BEGIN)) {
                return parseInspectContainersOutput(rtRes.stdout, specs);
            }
        }
        String script = buildInspectContainersCommand(specs);
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(suBin, true, script, 20);
        if (!res.isOk() && !(res.exitCode == 124 && res.stdout.contains(MARKER_BEGIN))) {
            return parseInspectContainersOutput("", specs);
        }
        return parseInspectContainersOutput(res.stdout, specs);
    }

    public static ChrootManager.ExecResult cleanupContainerOrphans(ContainerSpec spec) {
        if (spec == null) {
            return new ChrootManager.ExecResult(-1, "", AppI18n.tr("ContainerSpec nulo", "Null ContainerSpec"));
        }
        return ChrootManager.cleanupChrootOrphans(spec.rootfsPath, spec.entryScriptPath);
    }

    public static ChrootManager.ExecResult ensureContainerMounted(ContainerSpec spec) {
        if (spec == null) {
            return new ChrootManager.ExecResult(-1, "", AppI18n.tr("ContainerSpec nulo", "Null ContainerSpec"));
        }
        String suBin = ChrootManager.resolveWorkingSuPath();
        String qScript = ChrootManager.shellQuote(spec.entryScriptPath);
        String cmd;
        if (spec.isDefaultLegacy) {
            cmd = "if [ -x " + qScript + " ] && grep -Eq '^[[:space:]]*mount\\)' " + qScript + " 2>/dev/null; then "
                + qScript + " mount; else "
                + ChrootManager.buildEnsureRootMountsSnippet(spec.rootfsPath) + " fi";
        } else {
            cmd = "if [ -x " + qScript + " ]; then " + qScript + " mount; else "
                + ChrootManager.buildEnsureRootMountsSnippet(spec.rootfsPath) + " fi";
        }
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(suBin, true, cmd, 20);
        ChrootManager.invalidateStatusCache();
        return res;
    }

    public static ChrootManager.ExecResult unmountContainer(ContainerSpec spec) {
        if (spec == null) {
            return new ChrootManager.ExecResult(-1, "", AppI18n.tr("ContainerSpec nulo", "Null ContainerSpec"));
        }
        String suBin = ChrootManager.resolveWorkingSuPath();
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(
            suBin, true, buildUnmountContainerCommand(spec), 25);
        ChrootManager.invalidateStatusCache();
        return res;
    }

    public static ChrootManager.ExecResult cloneContainer(ContainerSpec src, ContainerSpec dst) {
        String suBin = ChrootManager.resolveWorkingSuPath();
        ChrootManager.ExecResult cloneRes = ChrootManager.execWithBinary(
            suBin, true, buildCloneContainerCommand(src, dst), 300);
        if (!cloneRes.isOk()) {
            return cloneRes;
        }
        ChrootManager.ExecResult scriptRes = installContainerEntryScript(dst);
        ChrootManager.invalidateStatusCache();
        return scriptRes.isOk() ? cloneRes : scriptRes;
    }

    public static ChrootManager.ExecResult resizeImageContainer(ContainerSpec spec, int newSizeMb) {
        String suBin = ChrootManager.resolveWorkingSuPath();
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(
            suBin, true, buildResizeImageCommand(spec, newSizeMb), 180);
        ChrootManager.invalidateStatusCache();
        return res;
    }

    public static ChrootManager.ExecResult deleteContainer(ContainerSpec spec) {
        String suBin = ChrootManager.resolveWorkingSuPath();
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(
            suBin, true, buildDeleteContainerCommand(spec), 60);
        ChrootManager.invalidateStatusCache();
        return res;
    }
}
