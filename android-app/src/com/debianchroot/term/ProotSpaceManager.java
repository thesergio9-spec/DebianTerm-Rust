package com.debianchroot.term;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Multi-space manager for DebianTerm Rootless (PRoot) Debian images.
 *
 * Preserves the legacy default PRoot installation ({@code files/debian12-proot} and
 * {@code files/bin/start-debian12-proot.sh}) as {@value #DEFAULT_LEGACY_ID}, while allowing
 * users to create additional isolated Debian 12 (Bookworm) or Debian 13 (Trixie) PRoot spaces
 * under {@code files/proot-spaces/<id>/rootfs} with dedicated launchers
 * {@code files/bin/start-proot-<id>.sh}.
 */
public final class ProotSpaceManager {

    public static final String SPACES_ROOT_DIR_NAME = "proot-spaces";
    public static final String DEFAULT_LEGACY_ID = "default";

    public static final class ProotSpaceSpec {
        public final String id;
        public final String name;
        public final String release;
        public final boolean isDefaultLegacy;

        public ProotSpaceSpec(String id, String name, String release, boolean isDefaultLegacy) {
            this.isDefaultLegacy = isDefaultLegacy;
            this.id = isDefaultLegacy ? DEFAULT_LEGACY_ID : sanitizeSpaceId(id);
            this.name = (name != null && !name.trim().isEmpty())
                ? name.trim()
                : (isDefaultLegacy ? "Debian PRoot" : this.id);
            this.release = "trixie".equals(release) ? "trixie" : TerminalSettings.DEFAULT_DEBIAN_RELEASE;
        }

        public File getRootfsDir(Context context) {
            return resolveRootfsDir(context.getFilesDir());
        }

        public File getBaseDir(Context context) {
            return resolveBaseDir(context.getFilesDir());
        }

        public File getLauncherScript(Context context) {
            return resolveLauncherScript(context.getFilesDir());
        }

        public File resolveRootfsDir(File filesDir) {
            if (isDefaultLegacy) {
                return new File(filesDir, ProotManager.ROOTFS_DIR_NAME);
            }
            return new File(new File(new File(filesDir, SPACES_ROOT_DIR_NAME), id), "rootfs");
        }

        public File resolveBaseDir(File filesDir) {
            if (isDefaultLegacy) {
                return new File(filesDir, ProotManager.ROOTFS_DIR_NAME);
            }
            return new File(new File(filesDir, SPACES_ROOT_DIR_NAME), id);
        }

        public File resolveLauncherScript(File filesDir) {
            if (isDefaultLegacy) {
                return new File(filesDir, ProotManager.LAUNCHER_REL_PATH);
            }
            return new File(filesDir, "bin/start-proot-" + id + ".sh");
        }

        public String getPromptHost() {
            if (isDefaultLegacy) {
                return "debian-proot";
            }
            return id + "-proot";
        }

        public String getReleaseDisplay() {
            return "trixie".equalsIgnoreCase(release) ? "Debian 13" : "Debian 12";
        }

        public ProotSpaceSpec withRelease(String newRelease) {
            return new ProotSpaceSpec(id, name, newRelease, isDefaultLegacy);
        }

        public static ProotSpaceSpec createDefaultLegacy() {
            return new ProotSpaceSpec(
                DEFAULT_LEGACY_ID,
                "Debian PRoot",
                TerminalSettings.DEFAULT_DEBIAN_RELEASE,
                true
            );
        }

        public static ProotSpaceSpec createManaged(String rawIdOrName, String displayName, String release) {
            String cleanId = sanitizeSpaceId(rawIdOrName);
            String cleanName = (displayName != null && !displayName.trim().isEmpty())
                ? displayName.trim()
                : cleanId;
            return new ProotSpaceSpec(cleanId, cleanName, release, false);
        }
    }

    private ProotSpaceManager() {}

    public static String sanitizeSpaceId(String raw) {
        if (raw == null) return "proot-space";
        String lower = raw.trim().toLowerCase(Locale.US);
        StringBuilder sb = new StringBuilder();
        boolean prevDash = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
                prevDash = false;
            } else if ((c == '-' || c == '_' || c == ' ' || c == '.') && sb.length() > 0 && !prevDash) {
                sb.append('-');
                prevDash = true;
            }
            if (sb.length() >= 32) break;
        }
        String out = sb.toString();
        while (out.endsWith("-")) {
            out = out.substring(0, out.length() - 1);
        }
        if (out.isEmpty() || DEFAULT_LEGACY_ID.equals(out)) {
            return "proot-space";
        }
        return out;
    }

    public static String ensureUniqueSpaceId(String desiredNameOrId, List<ProotSpaceSpec> existing) {
        String base = sanitizeSpaceId(desiredNameOrId);
        if (existing == null || existing.isEmpty()) return base;
        if (!containsSpaceId(existing, base)) return base;
        for (int i = 2; i < 1000; i++) {
            String cand = base + "-" + i;
            if (!containsSpaceId(existing, cand)) return cand;
        }
        return base + "-" + (System.currentTimeMillis() % 10000L);
    }

    private static boolean containsSpaceId(List<ProotSpaceSpec> list, String id) {
        for (ProotSpaceSpec s : list) {
            if (s != null && s.id.equals(id)) return true;
        }
        return false;
    }

    public static boolean isSafeProotSpaceDeletePath(File filesDir, File target) {
        if (filesDir == null || target == null) return false;
        try {
            String baseCanon = filesDir.getCanonicalPath();
            String targetCanon = target.getCanonicalPath();
            String legacyPrefix = baseCanon + "/" + ProotManager.ROOTFS_DIR_NAME;
            if (targetCanon.equals(legacyPrefix)) {
                return true;
            }
            String spacesRoot = baseCanon + "/" + SPACES_ROOT_DIR_NAME + "/";
            if (!targetCanon.startsWith(spacesRoot)) {
                return false;
            }
            String rest = targetCanon.substring(spacesRoot.length());
            if (rest.isEmpty() || rest.contains("..")) return false;
            int slash = rest.indexOf('/');
            String slug = slash >= 0 ? rest.substring(0, slash) : rest;
            return !slug.isEmpty() && slug.equals(sanitizeSpaceId(slug));
        } catch (IOException e) {
            return false;
        }
    }

    public static String serializeList(List<ProotSpaceSpec> list) {
        if (list == null || list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (ProotSpaceSpec s : list) {
            if (s == null || s.isDefaultLegacy) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(escapeField(s.id)).append('|')
                .append(escapeField(s.name)).append('|')
                .append(escapeField(s.release));
        }
        return sb.toString();
    }

    public static List<ProotSpaceSpec> parseList(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<ProotSpaceSpec> out = new ArrayList<>();
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] parts = t.split("\\|", -1);
            if (parts.length < 2) continue;
            String id = unescapeField(parts[0]);
            if (DEFAULT_LEGACY_ID.equals(id) || id.isEmpty()) continue;
            String name = unescapeField(parts[1]);
            String release = parts.length >= 3 ? unescapeField(parts[2]) : TerminalSettings.DEFAULT_DEBIAN_RELEASE;
            out.add(new ProotSpaceSpec(id, name, release, false));
        }
        return out;
    }

    private static String escapeField(String raw) {
        if (raw == null) return "";
        return raw.replace("\\", "\\\\")
            .replace("|", "\\p")
            .replace("\n", " ")
            .replace("\r", " ");
    }

    private static String unescapeField(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                if (next == 'p') sb.append('|');
                else sb.append(next);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
