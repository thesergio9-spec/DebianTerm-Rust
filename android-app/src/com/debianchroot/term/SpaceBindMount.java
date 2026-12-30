package com.debianchroot.term;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Custom bind mount definition for DebianTerm Root and PRoot spaces.
 * Enforces strict host/guest path validation so sensitive Android or Linux system trees
 * cannot be shadowed or broken, and supports both read-write (RW) and read-only (RO) modes.
 */
public final class SpaceBindMount {

    private static final Set<String> FORBIDDEN_HOST_PATHS = new HashSet<>(Arrays.asList(
        "/", "/system", "/vendor", "/product", "/system_ext", "/odm", "/apex",
        "/proc", "/sys", "/dev", "/data"
    ));

    private static final Set<String> FORBIDDEN_GUEST_PATHS = new HashSet<>(Arrays.asList(
        "/", "/proc", "/sys", "/dev", "/dev/pts", "/dev/shm",
        "/etc", "/bin", "/sbin", "/usr", "/lib", "/lib64", "/var", "/run", "/tmp"
    ));

    public final String hostPath;
    public final String guestPath;
    public final boolean readOnly;
    public final boolean enabled;

    public SpaceBindMount(String hostPath, String guestPath, boolean readOnly, boolean enabled) {
        this.hostPath = normalizePath(hostPath);
        this.guestPath = normalizePath(guestPath);
        this.readOnly = readOnly;
        this.enabled = enabled;
    }

    public SpaceBindMount withEnabled(boolean newEnabled) {
        return new SpaceBindMount(hostPath, guestPath, readOnly, newEnabled);
    }

    public SpaceBindMount withReadOnly(boolean newReadOnly) {
        return new SpaceBindMount(hostPath, guestPath, newReadOnly, enabled);
    }

    public static String spaceKey(boolean isRoot, String spaceId) {
        String cleanId = (spaceId == null || spaceId.trim().isEmpty()) ? "default" : spaceId.trim();
        return (isRoot ? "root:" : "proot:") + cleanId;
    }

    public static String normalizePath(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (s.contains("//")) {
            s = s.replace("//", "/");
        }
        while (s.length() > 1 && s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    public static String validate(String rawHost, String rawGuest) {
        String h = normalizePath(rawHost);
        String g = normalizePath(rawGuest);
        String hErr = validatePathSyntax(h, true);
        if (hErr != null) return hErr;
        String gErr = validatePathSyntax(g, false);
        if (gErr != null) return gErr;
        if (FORBIDDEN_HOST_PATHS.contains(h)) {
            return AppI18n.tr(
                "Ruta host protegida no permitida: " + h,
                "Protected host path not allowed: " + h
            );
        }
        if (FORBIDDEN_GUEST_PATHS.contains(g)) {
            return AppI18n.tr(
                "Ruta destino del sistema Linux protegida: " + g,
                "Protected Linux system destination path: " + g
            );
        }
        return null;
    }

    private static String validatePathSyntax(String p, boolean isHost) {
        String kind = isHost ? AppI18n.tr("host", "host") : AppI18n.tr("destino Linux", "Linux destination");
        if (p == null || p.isEmpty()) {
            return AppI18n.trf("La ruta %s no puede estar vacía.", "The %s path cannot be empty.", kind);
        }
        if (!p.startsWith("/")) {
            return AppI18n.trf("La ruta %s debe ser absoluta (empezar con /).", "The %s path must be absolute (start with /).", kind);
        }
        if (p.length() > 240) {
            return AppI18n.trf("La ruta %s es demasiado larga.", "The %s path is too long.", kind);
        }
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c < 0x20 || c == 0x7f || c == '|' || c == '\'' || c == '"' || c == '`' || c == '$' || c == ';' || c == ':' || c == '\\') {
                return AppI18n.trf("Carácter no permitido en la ruta %s.", "Unsupported character in %s path.", kind);
            }
        }
        for (String seg : p.split("/")) {
            if ("..".equals(seg) || ".".equals(seg)) {
                return AppI18n.trf("No se permiten segmentos '.' o '..' en la ruta %s.", "'.' or '..' segments are not allowed in %s path.", kind);
            }
        }
        return null;
    }

    public boolean isValid() {
        return validate(hostPath, guestPath) == null;
    }

    public static List<SpaceBindMount> getQuickPresets() {
        List<SpaceBindMount> list = new ArrayList<>();
        list.add(new SpaceBindMount("/sdcard/Download", "/mnt/downloads", false, true));
        list.add(new SpaceBindMount("/sdcard/Documents", "/mnt/docs", false, true));
        list.add(new SpaceBindMount("/sdcard/DCIM", "/mnt/dcim", true, true));
        list.add(new SpaceBindMount("/sdcard/Music", "/mnt/music", true, true));
        return list;
    }

    public static String serializeList(List<SpaceBindMount> mounts) {
        if (mounts == null || mounts.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (SpaceBindMount m : mounts) {
            if (m == null || !m.isValid()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(m.hostPath)
                .append('|').append(m.guestPath)
                .append('|').append(m.readOnly ? "1" : "0")
                .append('|').append(m.enabled ? "1" : "0");
        }
        return sb.toString();
    }

    public static List<SpaceBindMount> deserializeList(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<SpaceBindMount> out = new ArrayList<>();
        Set<String> seenGuests = new HashSet<>();
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] parts = t.split("\\|", -1);
            if (parts.length < 2) continue;
            String h = normalizePath(parts[0]);
            String g = normalizePath(parts[1]);
            boolean ro = parts.length >= 3 && "1".equals(parts[2].trim());
            boolean en = parts.length < 4 || !"0".equals(parts[3].trim());
            if (validate(h, g) == null && seenGuests.add(g)) {
                out.add(new SpaceBindMount(h, g, ro, en));
            }
        }
        return out;
    }

    public static List<SpaceBindMount> filterEnabledValid(List<SpaceBindMount> mounts) {
        if (mounts == null || mounts.isEmpty()) return Collections.emptyList();
        List<SpaceBindMount> active = new ArrayList<>();
        for (SpaceBindMount m : mounts) {
            if (m != null && m.enabled && m.isValid()) {
                active.add(m);
            }
        }
        return active;
    }

    /**
     * Generates POSIX sh snippet to mount enabled custom bind mounts inside mount_chroot().
     * Expects {@code CHROOT}, {@code _dt_mnts}, and {@code run_mount} to be defined.
     */
    public static String buildRootMountSnippet(List<SpaceBindMount> mounts) {
        List<SpaceBindMount> active = filterEnabledValid(mounts);
        if (active.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("    # Custom user bind mounts\n");
        for (SpaceBindMount m : active) {
            String qHost = ChrootManager.shellQuote(m.hostPath);
            String qGuestRel = ChrootManager.shellQuote(m.guestPath);
            sb.append("    _dt_ch=").append(qHost).append("; _dt_cg=\"$CHROOT\"").append(qGuestRel).append('\n');
            sb.append("    if [ -d \"$_dt_ch\" ]; then\n");
            sb.append("        case \"$_dt_mnts\" in\n");
            sb.append("            *\" $_dt_cg \"*) ;;\n");
            sb.append("            *)\n");
            sb.append("                mkdir -p \"$_dt_cg\" 2>/dev/null || true\n");
            sb.append("                if run_mount -o bind \"$_dt_ch\" \"$_dt_cg\" >/dev/null 2>&1; then\n");
            sb.append("                    make_private_mount \"$_dt_cg\"\n");
            if (m.readOnly) {
                sb.append("                    run_mount -o remount,ro,bind \"$_dt_cg\" >/dev/null 2>&1 || true\n");
            }
            sb.append("                    :\n");
            sb.append("                fi\n");
            sb.append("                ;;\n");
            sb.append("        esac\n");
            sb.append("    fi\n");
        }
        return sb.toString();
    }

    /**
     * Generates POSIX sh snippet to unmount custom bind mounts in deepest-first order.
     * Expects {@code CHROOT} and {@code _dt_um} to be defined.
     */
    public static String buildRootUmountSnippet(List<SpaceBindMount> mounts) {
        List<SpaceBindMount> active = new ArrayList<>(filterEnabledValid(mounts));
        if (active.isEmpty()) return "";
        Collections.sort(active, (a, b) -> Integer.compare(b.guestPath.length(), a.guestPath.length()));
        StringBuilder sb = new StringBuilder();
        for (SpaceBindMount m : active) {
            String qGuestRel = ChrootManager.shellQuote(m.guestPath);
            sb.append("    _dt_ctgt=\"$CHROOT\"").append(qGuestRel).append('\n');
            sb.append("    case \"$_dt_um\" in\n");
            sb.append("        *\" $_dt_ctgt \"*) safe_umount_target \"$_dt_ctgt\" ;;\n");
            sb.append("    esac\n");
        }
        return sb.toString();
    }

    /**
     * Generates PRoot launcher bindings for enabled custom bind mounts.
     * Expects {@code ROOTFS} and positional args {@code "$@"} to be set.
     */
    public static String buildProotBindSnippet(List<SpaceBindMount> mounts) {
        List<SpaceBindMount> active = filterEnabledValid(mounts);
        if (active.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        sb.append("# Custom user bind mounts\n");
        for (SpaceBindMount m : active) {
            String qHost = ChrootManager.shellQuote(m.hostPath);
            String qGuestRel = ChrootManager.shellQuote(m.guestPath);
            String qPair = ChrootManager.shellQuote(m.hostPath + ":" + m.guestPath);
            sb.append("if [ -d ").append(qHost).append(" ] && [ -r ").append(qHost).append(" ]; then\n");
            sb.append("    mkdir -p \"$ROOTFS\"").append(qGuestRel).append(" 2>/dev/null || true\n");
            sb.append("    set -- \"$@\" --bind=").append(qPair).append('\n');
            sb.append("fi\n");
        }
        sb.append('\n');
        return sb.toString();
    }

    /**
     * Builds a one-shot root command to bind-mount a single custom mount immediately on a live chroot.
     */
    public static String buildLiveMountCommand(String chrootPath, SpaceBindMount m) {
        if (m == null || !m.isValid()) return "exit 2\n";
        String cleanRoot = normalizePath(chrootPath);
        String qHost = ChrootManager.shellQuote(m.hostPath);
        String qDst = ChrootManager.shellQuote(cleanRoot + m.guestPath);
        StringBuilder sb = new StringBuilder();
        sb.append("H=").append(qHost).append("; D=").append(qDst).append('\n');
        sb.append("[ -d \"$H\" ] || { echo 'Host path missing' >&2; exit 3; }\n");
        sb.append("mkdir -p \"$D\" 2>/dev/null || true\n");
        sb.append("if ! grep -Fq \" $D \" /proc/mounts 2>/dev/null; then\n");
        sb.append("  mount -o bind \"$H\" \"$D\" || exit 4\n");
        sb.append("  mount -o private none \"$D\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$D\" >/dev/null 2>&1 || mount --make-rprivate \"$D\" >/dev/null 2>&1 || true\n");
        if (m.readOnly) {
            sb.append("  mount -o remount,ro,bind \"$D\" 2>/dev/null || true\n");
        }
        sb.append("fi\n");
        sb.append("echo 'MOUNTED_OK'\n");
        return sb.toString();
    }

    /**
     * Builds a one-shot root command to unmount a single custom mount cleanly from a live chroot.
     */
    public static String buildLiveUmountCommand(String chrootPath, SpaceBindMount m) {
        if (m == null || !m.isValid()) return "exit 2\n";
        String cleanRoot = normalizePath(chrootPath);
        String qDst = ChrootManager.shellQuote(cleanRoot + m.guestPath);
        return "D=" + qDst + "\n" +
            "if grep -Fq \" $D \" /proc/mounts 2>/dev/null; then\n" +
            "  mount -o private none \"$D\" >/dev/null 2>&1 || /data/adb/magisk/busybox mount --make-rprivate \"$D\" >/dev/null 2>&1 || mount --make-rprivate \"$D\" >/dev/null 2>&1 || true\n" +
            "  umount \"$D\" 2>/dev/null || umount -l \"$D\" 2>/dev/null || true\n" +
            "fi\n" +
            "echo 'UMOUNTED_OK'\n";
    }
}
