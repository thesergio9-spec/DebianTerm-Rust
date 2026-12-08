package com.debianchroot.term;

import android.os.StatFs;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Coordinates safe in-app Debian package updates and major release upgrades
 * (e.g. Debian 12 bookworm -> Debian 13 trixie) for both Root Chroot and PRoot installations.
 *
 * All generated shell scripts are POSIX sh compatible, inject a temporary /usr/sbin/policy-rc.d
 * guard (blocking daemon restarts inside chroot/PRoot), keep existing user configs
 * (--force-confdef --force-confold), verify usrmerge before upgrading, and roll back /etc/apt
 * automatically if apt-get update fails after switching suites.
 */
public final class DebianUpgradeManager {

    public static final String MODE_PACKAGES_ONLY = "packages";
    public static final String MODE_RELEASE_UPGRADE = "release";

    public static final long MIN_FREE_BYTES_PACKAGES = 512L * 1024L * 1024L;
    public static final long MIN_FREE_BYTES_RELEASE = 2048L * 1024L * 1024L;

    public static final String DISABLED_REPOS_SUBDIR = "disabled-by-debianterm-upgrade";

    public static final class UpgradeState {
        public boolean rootfsExists;
        public String prettyName = "";
        public String currentCodename = "";
        public String targetCodename = "";
        public boolean hasPolicyRcD;
        public long freeStorageBytes;
        public final List<String> thirdPartyRepoFiles = new ArrayList<>();

        public boolean canUpgradeRelease() {
            return rootfsExists && targetCodename != null && !targetCodename.isEmpty();
        }

        public boolean hasEnoughSpaceForRelease() {
            return freeStorageBytes <= 0L || freeStorageBytes >= MIN_FREE_BYTES_RELEASE;
        }

        public boolean hasEnoughSpaceForPackages() {
            return freeStorageBytes <= 0L || freeStorageBytes >= MIN_FREE_BYTES_PACKAGES;
        }
    }

    private DebianUpgradeManager() {}

    public static String parseOsReleaseCodename(String osReleaseText, String debianVersionText) {
        if (osReleaseText != null && !osReleaseText.isEmpty()) {
            String[] lines = osReleaseText.split("\\r?\\n");
            for (String raw : lines) {
                String line = raw.trim();
                if (line.startsWith("VERSION_CODENAME=")) {
                    String val = stripQuotes(line.substring("VERSION_CODENAME=".length())).toLowerCase(Locale.US);
                    if (!val.isEmpty()) return val;
                }
            }
            String lower = osReleaseText.toLowerCase(Locale.US);
            if (lower.contains("trixie")) return "trixie";
            if (lower.contains("bookworm")) return "bookworm";
            if (lower.contains("bullseye")) return "bullseye";
            for (String raw : lines) {
                String line = raw.trim();
                if (line.startsWith("VERSION_ID=")) {
                    String ver = stripQuotes(line.substring("VERSION_ID=".length()));
                    if ("13".equals(ver)) return "trixie";
                    if ("12".equals(ver)) return "bookworm";
                    if ("11".equals(ver)) return "bullseye";
                }
            }
        }
        if (debianVersionText != null && !debianVersionText.isEmpty()) {
            String dv = debianVersionText.trim().toLowerCase(Locale.US);
            if (dv.startsWith("13") || dv.contains("trixie")) return "trixie";
            if (dv.startsWith("12") || dv.contains("bookworm")) return "bookworm";
            if (dv.startsWith("11") || dv.contains("bullseye")) return "bullseye";
        }
        return "";
    }

    public static String parseOsReleasePrettyName(String osReleaseText, String debianVersionText) {
        if (osReleaseText != null && !osReleaseText.isEmpty()) {
            for (String raw : osReleaseText.split("\\r?\\n")) {
                String line = raw.trim();
                if (line.startsWith("PRETTY_NAME=")) {
                    String val = stripQuotes(line.substring("PRETTY_NAME=".length()));
                    if (!val.isEmpty()) return val;
                }
            }
        }
        if (debianVersionText != null && !debianVersionText.trim().isEmpty()) {
            return "Debian " + debianVersionText.trim();
        }
        String code = parseOsReleaseCodename(osReleaseText, debianVersionText);
        return code.isEmpty() ? "Debian" : codenameDisplayLabel(code);
    }

    public static String resolveNextCodename(String currentCodename) {
        if (currentCodename == null) return "";
        String norm = currentCodename.trim().toLowerCase(Locale.US);
        if ("bullseye".equals(norm)) return "bookworm";
        if ("bookworm".equals(norm)) return "trixie";
        return "";
    }

    public static String codenameDisplayLabel(String codename) {
        if (codename == null) return "Debian";
        String norm = codename.trim().toLowerCase(Locale.US);
        if ("bullseye".equals(norm)) return "Debian 11 (Bullseye)";
        if ("bookworm".equals(norm)) return "Debian 12 (Bookworm)";
        if ("trixie".equals(norm)) return "Debian 13 (Trixie)";
        return norm.isEmpty() ? "Debian" : ("Debian (" + norm + ")");
    }

    public static String shortDisplayName(String prettyName) {
        if (prettyName != null) {
            String lower = prettyName.toLowerCase(Locale.US);
            if (lower.contains("13") || lower.contains("trixie")) {
                return "Debian 13";
            }
            if (lower.contains("11") || lower.contains("bullseye")) {
                return "Debian 11";
            }
        }
        return "Debian 12";
    }

    public static boolean isThirdPartyRepoFilename(String filename) {
        if (filename == null) return false;
        String name = filename.trim();
        if (name.isEmpty() || name.startsWith(".")) return false;
        String lower = name.toLowerCase(Locale.US);
        if ("debian.sources".equals(lower)) return false;
        if (lower.endsWith(".bak") || lower.contains(".bak.") || lower.endsWith(".save") || lower.endsWith(".disabled")) {
            return false;
        }
        return lower.endsWith(".list") || lower.endsWith(".sources");
    }

    public static long queryFreeStorageBytes(File dir) {
        if (dir == null) return 0L;
        File probe = dir;
        while (probe != null && !probe.exists()) {
            probe = probe.getParentFile();
        }
        if (probe == null) return 0L;
        try {
            StatFs sf = new StatFs(probe.getAbsolutePath());
            return sf.getAvailableBytes();
        } catch (Throwable ignored) {
            return Math.max(0L, probe.getUsableSpace());
        }
    }

    public static UpgradeState inspectProotState(File rootfsDir, long freeBytes) {
        UpgradeState st = new UpgradeState();
        st.freeStorageBytes = Math.max(0L, freeBytes);
        if (rootfsDir == null || !rootfsDir.isDirectory() || !new File(rootfsDir, "bin/bash").exists()) {
            st.rootfsExists = false;
            return st;
        }
        st.rootfsExists = true;
        String osRel = readSmallFile(new File(rootfsDir, "etc/os-release"));
        String debVer = readSmallFile(new File(rootfsDir, "etc/debian_version"));
        st.prettyName = parseOsReleasePrettyName(osRel, debVer);
        st.currentCodename = parseOsReleaseCodename(osRel, debVer);
        st.targetCodename = resolveNextCodename(st.currentCodename);
        st.hasPolicyRcD = new File(rootfsDir, "usr/sbin/policy-rc.d").exists();

        File listDir = new File(rootfsDir, "etc/apt/sources.list.d");
        if (listDir.isDirectory()) {
            File[] entries = listDir.listFiles();
            if (entries != null) {
                for (File f : entries) {
                    if (f.isFile() && isThirdPartyRepoFilename(f.getName())) {
                        st.thirdPartyRepoFiles.add(f.getName());
                    }
                }
                Collections.sort(st.thirdPartyRepoFiles);
            }
        }
        return st;
    }

    public static UpgradeState inspectRootState(String chrootPath, long freeBytes) {
        UpgradeState st = new UpgradeState();
        st.freeStorageBytes = Math.max(0L, freeBytes);
        if (chrootPath == null || chrootPath.trim().isEmpty()) {
            return st;
        }
        String qChroot = ChrootManager.shellQuote(chrootPath.trim());
        String probe =
            "C=" + qChroot + "; " +
            "if [ -d \"$C\" ] && [ -x \"$C/bin/bash\" ]; then " +
            "  echo 'ROOTFS=1'; " +
            "  [ -e \"$C/usr/sbin/policy-rc.d\" ] && echo 'POLICY=1'; " +
            "  if [ -f \"$C/etc/os-release\" ]; then " +
            "    while IFS= read -r l; do " +
            "      case \"$l\" in PRETTY_NAME=*|VERSION_CODENAME=*|VERSION_ID=*) printf 'OSREL=%s\\n' \"$l\" ;; esac; " +
            "    done < \"$C/etc/os-release\"; " +
            "  fi; " +
            "  if [ -f \"$C/etc/debian_version\" ]; then " +
            "    printf 'DEBVER=%s\\n' \"$(head -n 1 \"$C/etc/debian_version\" 2>/dev/null)\"; " +
            "  fi; " +
            "  if [ -d \"$C/etc/apt/sources.list.d\" ]; then " +
            "    for f in \"$C/etc/apt/sources.list.d\"/*; do " +
            "      [ -f \"$f\" ] && printf 'REPO=%s\\n' \"$(basename \"$f\")\"; " +
            "    done; " +
            "  fi; " +
            "fi";

        ChrootManager.ExecResult res = ChrootManager.execSu(probe, 5, false);
        StringBuilder osRel = new StringBuilder();
        String debVer = "";
        for (String raw : res.stdout.split("\\r?\\n")) {
            String line = raw.trim();
            if ("ROOTFS=1".equals(line)) {
                st.rootfsExists = true;
            } else if ("POLICY=1".equals(line)) {
                st.hasPolicyRcD = true;
            } else if (line.startsWith("OSREL=")) {
                osRel.append(line.substring("OSREL=".length())).append('\n');
            } else if (line.startsWith("DEBVER=")) {
                debVer = line.substring("DEBVER=".length()).trim();
            } else if (line.startsWith("REPO=")) {
                String name = line.substring("REPO=".length()).trim();
                if (isThirdPartyRepoFilename(name)) {
                    st.thirdPartyRepoFiles.add(name);
                }
            }
        }
        Collections.sort(st.thirdPartyRepoFiles);
        if (st.rootfsExists) {
            st.prettyName = parseOsReleasePrettyName(osRel.toString(), debVer);
            st.currentCodename = parseOsReleaseCodename(osRel.toString(), debVer);
            st.targetCodename = resolveNextCodename(st.currentCodename);
        }
        return st;
    }

    /**
     * Generates a safe POSIX sh script that updates all packages within the currently installed
     * Debian release without changing the APT suite.
     */
    public static String generatePackageUpgradeCommand() {
        return "set -e\n" +
            "CREATED_POLICY_RC=0\n" +
            "cleanup() {\n" +
            "    if [ \"$CREATED_POLICY_RC\" = \"1\" ]; then\n" +
            "        rm -f /usr/sbin/policy-rc.d 2>/dev/null || true\n" +
            "    fi\n" +
            "}\n" +
            "trap cleanup EXIT INT TERM\n" +
            "run_apt_safe() {\n" +
            "    ATTEMPT=1\n" +
            "    while [ \"$ATTEMPT\" -le 3 ]; do\n" +
            "        if [ -s /var/lib/dpkg/status ]; then\n" +
            "            rm -f /var/lib/dpkg/status-old /var/lib/dpkg/available-old 2>/dev/null || true\n" +
            "        fi\n" +
            "        if \"$@\"; then\n" +
            "            return 0\n" +
            "        fi\n" +
            "        if [ \"$ATTEMPT\" -ge 3 ]; then\n" +
            "            return 1\n" +
            "        fi\n" +
            "        echo \"⚠ Reintentando paso APT ($ATTEMPT/3) tras recuperar estado de dpkg...\"\n" +
            "        if [ -s /var/lib/dpkg/status ]; then\n" +
            "            rm -f /var/lib/dpkg/status-old /var/lib/dpkg/available-old 2>/dev/null || true\n" +
            "        fi\n" +
            "        dpkg --configure -a || true\n" +
            "        apt-get -f install -y -o Dpkg::Options::=\"--force-confdef\" -o Dpkg::Options::=\"--force-confold\" || true\n" +
            "        ATTEMPT=$((ATTEMPT + 1))\n" +
            "    done\n" +
            "}\n" +
            "echo '=== Actualización segura de paquetes Debian ==='\n" +
            "if [ ! -s /etc/resolv.conf ]; then\n" +
            "    printf 'nameserver 1.1.1.1\\nnameserver 8.8.8.8\\n' > /etc/resolv.conf 2>/dev/null || true\n" +
            "fi\n" +
            "if [ ! -e /usr/sbin/policy-rc.d ]; then\n" +
            "    mkdir -p /usr/sbin\n" +
            "    printf '#!/bin/sh\\nexit 101\\n' > /usr/sbin/policy-rc.d\n" +
            "    chmod 755 /usr/sbin/policy-rc.d\n" +
            "    CREATED_POLICY_RC=1\n" +
            "fi\n" +
            "export DEBIAN_FRONTEND=noninteractive\n" +
            "export APT_LISTCHANGES_FRONTEND=none\n" +
            "export NEEDRESTART_MODE=l\n" +
            "echo '[1/3] Reparando configuraciones pendientes de dpkg...'\n" +
            "if [ -s /var/lib/dpkg/status ]; then\n" +
            "    rm -f /var/lib/dpkg/status-old /var/lib/dpkg/available-old 2>/dev/null || true\n" +
            "fi\n" +
            "dpkg --configure -a || true\n" +
            "echo '[2/3] Actualizando índices APT...'\n" +
            "apt-get update\n" +
            "echo '[3/3] Aplicando actualizaciones de paquetes (conservando tus configuraciones)...'\n" +
            "run_apt_safe apt-get full-upgrade -y"
            + " -o Dpkg::Options::=\"--force-confdef\""
            + " -o Dpkg::Options::=\"--force-confold\"\n" +
            "apt-get autoremove -y || true\n" +
            "apt-get clean || true\n" +
            "echo ''\n" +
            "echo '=== ✓ Paquetes actualizados correctamente ==='\n" +
            "grep '^PRETTY_NAME=' /etc/os-release 2>/dev/null || true\n" +
            "echo 'Ya puedes seguir trabajando o volver al Panel de Inicio (⌂ Inicio).'\n";
    }

    /**
     * Generates a safe, official 2-phase POSIX sh script to upgrade between consecutive Debian
     * releases (bullseye -> bookworm or bookworm -> trixie) with automatic /etc/apt rollback if
     * apt-get update fails after switching suites.
     */
    public static String generateReleaseUpgradeCommand(
        String fromCodename,
        String toCodename,
        boolean disableThirdPartyRepos
    ) {
        String from = fromCodename == null ? "" : fromCodename.trim().toLowerCase(Locale.US);
        String to = toCodename == null ? "" : toCodename.trim().toLowerCase(Locale.US);
        if (!isSupportedUpgradePath(from, to)) {
            throw new IllegalArgumentException(
                "Ruta de actualización no soportada: '" + from + "' -> '" + to + "'");
        }

        String fromLabel = codenameDisplayLabel(from);
        String toLabel = codenameDisplayLabel(to);

        StringBuilder sb = new StringBuilder();
        sb.append("set -e\n");
        sb.append("FROM_SUITE=").append(from).append('\n');
        sb.append("TO_SUITE=").append(to).append('\n');
        sb.append("CREATED_POLICY_RC=0\n");
        sb.append("SOURCES_SWITCHED=0\n");
        sb.append("APT_UPDATE_OK=0\n");
        sb.append("ROLLBACK_DIR=\"/tmp/debianterm-apt-rollback-$$\"\n");
        sb.append("cleanup() {\n");
        sb.append("    RC=$?\n");
        sb.append("    if [ \"$SOURCES_SWITCHED\" = \"1\" ] && [ \"$APT_UPDATE_OK\" = \"0\" ] && [ -d \"$ROLLBACK_DIR\" ]; then\n");
        sb.append("        echo ''\n");
        sb.append("        echo '⚠ apt-get update falló tras cambiar fuentes; restaurando /etc/apt original...'\n");
        sb.append("        if [ -f \"$ROLLBACK_DIR/sources.list\" ]; then\n");
        sb.append("            cp -a \"$ROLLBACK_DIR/sources.list\" /etc/apt/sources.list 2>/dev/null || true\n");
        sb.append("        fi\n");
        sb.append("        if [ -d \"$ROLLBACK_DIR/sources.list.d\" ]; then\n");
        sb.append("            rm -rf /etc/apt/sources.list.d 2>/dev/null || true\n");
        sb.append("            cp -a \"$ROLLBACK_DIR/sources.list.d\" /etc/apt/sources.list.d 2>/dev/null || true\n");
        sb.append("        fi\n");
        sb.append("        echo '✓ /etc/apt restaurado al estado previo sin cambios en los paquetes.'\n");
        sb.append("    fi\n");
        sb.append("    rm -rf \"$ROLLBACK_DIR\" 2>/dev/null || true\n");
        sb.append("    if [ \"$CREATED_POLICY_RC\" = \"1\" ]; then\n");
        sb.append("        rm -f /usr/sbin/policy-rc.d 2>/dev/null || true\n");
        sb.append("    fi\n");
        sb.append("    return $RC\n");
        sb.append("}\n");
        sb.append("trap cleanup EXIT INT TERM\n");
        sb.append("run_apt_safe() {\n");
        sb.append("    ATTEMPT=1\n");
        sb.append("    while [ \"$ATTEMPT\" -le 3 ]; do\n");
        sb.append("        if [ -s /var/lib/dpkg/status ]; then\n");
        sb.append("            rm -f /var/lib/dpkg/status-old /var/lib/dpkg/available-old 2>/dev/null || true\n");
        sb.append("        fi\n");
        sb.append("        if \"$@\"; then\n");
        sb.append("            return 0\n");
        sb.append("        fi\n");
        sb.append("        if [ \"$ATTEMPT\" -ge 3 ]; then\n");
        sb.append("            return 1\n");
        sb.append("        fi\n");
        sb.append("        echo \"⚠ Reintentando paso APT ($ATTEMPT/3) tras recuperar estado de dpkg...\"\n");
        sb.append("        if [ -s /var/lib/dpkg/status ]; then\n");
        sb.append("            rm -f /var/lib/dpkg/status-old /var/lib/dpkg/available-old 2>/dev/null || true\n");
        sb.append("        fi\n");
        sb.append("        dpkg --configure -a || true\n");
        sb.append("        apt-get -f install -y -o Dpkg::Options::=\"--force-confdef\" -o Dpkg::Options::=\"--force-confold\" || true\n");
        sb.append("        ATTEMPT=$((ATTEMPT + 1))\n");
        sb.append("    done\n");
        sb.append("}\n");
        sb.append("echo '======================================================='\n");
        sb.append("echo '  Actualización oficial: ").append(fromLabel).append(" -> ").append(toLabel).append("'\n");
        sb.append("echo '======================================================='\n");
        sb.append("if [ ! -s /etc/resolv.conf ]; then\n");
        sb.append("    printf 'nameserver 1.1.1.1\\nnameserver 8.8.8.8\\n' > /etc/resolv.conf 2>/dev/null || true\n");
        sb.append("fi\n");
        sb.append("if [ ! -e /usr/sbin/policy-rc.d ]; then\n");
        sb.append("    mkdir -p /usr/sbin\n");
        sb.append("    printf '#!/bin/sh\\nexit 101\\n' > /usr/sbin/policy-rc.d\n");
        sb.append("    chmod 755 /usr/sbin/policy-rc.d\n");
        sb.append("    CREATED_POLICY_RC=1\n");
        sb.append("fi\n");
        sb.append("export DEBIAN_FRONTEND=noninteractive\n");
        sb.append("export APT_LISTCHANGES_FRONTEND=none\n");
        sb.append("export NEEDRESTART_MODE=l\n");
        sb.append("echo '[1/6] Verificando integridad de dpkg y paquetes actuales...'\n");
        sb.append("if [ -s /var/lib/dpkg/status ]; then\n");
        sb.append("    rm -f /var/lib/dpkg/status-old /var/lib/dpkg/available-old 2>/dev/null || true\n");
        sb.append("fi\n");
        sb.append("dpkg --configure -a\n");
        sb.append("apt-get -f install -y\n");
        sb.append("AUDIT_OUT=\"$(dpkg --audit 2>/dev/null || true)\"\n");
        sb.append("if [ -n \"$AUDIT_OUT\" ]; then\n");
        sb.append("    echo 'ERROR: dpkg --audit reportó paquetes en estado inconsistente:'\n");
        sb.append("    printf '%s\\n' \"$AUDIT_OUT\"\n");
        sb.append("    echo 'Corrige esos paquetes antes de cambiar de versión.'\n");
        sb.append("    exit 1\n");
        sb.append("fi\n");
        sb.append("echo '[2/6] Dejando ").append(fromLabel).append(" al día antes del salto...'\n");
        sb.append("apt-get update\n");
        sb.append("run_apt_safe apt-get upgrade -y -o Dpkg::Options::=\"--force-confdef\" -o Dpkg::Options::=\"--force-confold\"\n");
        sb.append("if [ ! -L /bin ]; then\n");
        sb.append("    echo 'Instalando usrmerge requerido antes de subir a ").append(toLabel).append("...'\n");
        sb.append("    run_apt_safe apt-get install -y usrmerge\n");
        sb.append("fi\n");
        sb.append("echo '[3/6] Guardando respaldo de /etc/apt y cambiando fuentes a ").append(to).append("...'\n");
        sb.append("mkdir -p /var/backups \"$ROLLBACK_DIR\"\n");
        sb.append("APT_BAK=\"/var/backups/debianterm-apt-pre-${FROM_SUITE}-$(date +%Y%m%d-%H%M%S).tar.gz\"\n");
        sb.append("tar -czf \"$APT_BAK\" -C /etc apt 2>/dev/null || true\n");
        sb.append("[ -f /etc/apt/sources.list ] && cp -a /etc/apt/sources.list \"$ROLLBACK_DIR/sources.list\"\n");
        sb.append("[ -d /etc/apt/sources.list.d ] && cp -a /etc/apt/sources.list.d \"$ROLLBACK_DIR/sources.list.d\"\n");
        sb.append("MOVED_REPOS=0\n");
        if (disableThirdPartyRepos) {
            sb.append("if [ -d /etc/apt/sources.list.d ]; then\n");
            sb.append("    DIS_DIR=\"/etc/apt/sources.list.d/").append(DISABLED_REPOS_SUBDIR).append("\"\n");
            sb.append("    for f in /etc/apt/sources.list.d/*.list /etc/apt/sources.list.d/*.sources; do\n");
            sb.append("        [ -f \"$f\" ] || continue\n");
            sb.append("        BASE=\"$(basename \"$f\")\"\n");
            sb.append("        [ \"$BASE\" = \"debian.sources\" ] && continue\n");
            sb.append("        mkdir -p \"$DIS_DIR\"\n");
            sb.append("        mv \"$f\" \"$DIS_DIR/$BASE\"\n");
            sb.append("        MOVED_REPOS=$((MOVED_REPOS + 1))\n");
            sb.append("        echo \"  -> Repo de terceros pausado: $BASE\"\n");
            sb.append("    done\n");
            sb.append("fi\n");
        }
        sb.append("if [ -f /etc/apt/sources.list ]; then\n");
        sb.append("    sed -i \"s/${FROM_SUITE}/${TO_SUITE}/g\" /etc/apt/sources.list\n");
        sb.append("fi\n");
        sb.append("if [ -f /etc/apt/sources.list.d/debian.sources ]; then\n");
        sb.append("    sed -i \"s/${FROM_SUITE}/${TO_SUITE}/g\" /etc/apt/sources.list.d/debian.sources\n");
        sb.append("fi\n");
        sb.append("SOURCES_SWITCHED=1\n");
        sb.append("echo '[4/6] Descargando índices de ").append(toLabel).append("...'\n");
        sb.append("apt-get update\n");
        sb.append("APT_UPDATE_OK=1\n");
        sb.append("echo '[5/6] Fase 1/2: actualización mínima sin paquetes nuevos (--without-new-pkgs)...'\n");
        sb.append("run_apt_safe apt-get upgrade --without-new-pkgs -y"
            + " -o Dpkg::Options::=\"--force-confdef\""
            + " -o Dpkg::Options::=\"--force-confold\"\n");
        sb.append("echo '[6/6] Fase 2/2: actualización completa (full-upgrade) a ").append(toLabel).append("...'\n");
        sb.append("run_apt_safe apt-get full-upgrade -y"
            + " -o Dpkg::Options::=\"--force-confdef\""
            + " -o Dpkg::Options::=\"--force-confold\"\n");
        sb.append("dpkg --configure -a\n");
        sb.append("apt-get autoremove -y || true\n");
        sb.append("apt-get clean || true\n");
        sb.append("echo ''\n");
        sb.append("echo '======================================================='\n");
        sb.append("echo '  ✓ ¡Actualización a ").append(toLabel).append(" completada!'\n");
        sb.append("echo '======================================================='\n");
        sb.append("grep '^PRETTY_NAME=' /etc/os-release 2>/dev/null || true\n");
        sb.append("echo \"Respaldo /etc/apt guardado en: $APT_BAK\"\n");
        sb.append("if [ \"$MOVED_REPOS\" -gt 0 ]; then\n");
        sb.append("    echo \"Repos de terceros movidos a: /etc/apt/sources.list.d/")
            .append(DISABLED_REPOS_SUBDIR).append("\"\n");
        sb.append("    echo 'Revisa su codename antes de volver a activarlos.'\n");
        sb.append("fi\n");
        sb.append("echo 'Nota: si tenías entornos Python venv del sistema, recréalos para la nueva versión de Python.'\n");
        sb.append("echo 'Vuelve al Panel de Inicio (⌂ Inicio) para actualizar el estado en la tarjeta.'\n");
        return sb.toString();
    }

    public static boolean isSupportedUpgradePath(String fromCodename, String toCodename) {
        if (fromCodename == null || toCodename == null) return false;
        String from = fromCodename.trim().toLowerCase(Locale.US);
        String to = toCodename.trim().toLowerCase(Locale.US);
        return ("bullseye".equals(from) && "bookworm".equals(to))
            || ("bookworm".equals(from) && "trixie".equals(to));
    }

    /**
     * Wraps the host-side upgrade invocation so that the real exit status of the upgrade script
     * is captured on Android host sh: if the upgrade succeeded (exit code 0) and autoDeleteBackupPath
     * is provided, the temporary pre-upgrade .tar.gz archive is deleted automatically; if it failed,
     * the backup is kept untouched. Always drops into an interactive login shell afterward.
     */
    public static String buildHostUpgradeWrapperCommand(
        String runUpgradeHostCmd,
        String interactiveShellHostCmd,
        String autoDeleteBackupPath,
        boolean deleteViaSu,
        String suBinPath
    ) {
        StringBuilder sb = new StringBuilder();
        sb.append(runUpgradeHostCmd).append('\n');
        sb.append("UPG_RC=$?\n");
        boolean hasBackup = autoDeleteBackupPath != null && !autoDeleteBackupPath.trim().isEmpty();
        if (hasBackup) {
            String qBak = ChrootManager.shellQuote(autoDeleteBackupPath.trim());
            sb.append("if [ \"$UPG_RC\" -eq 0 ]; then\n");
            if (deleteViaSu && suBinPath != null && !suBinPath.trim().isEmpty()) {
                String qSu = ChrootManager.shellQuote(suBinPath.trim());
                sb.append("    rm -f ").append(qBak).append(" 2>/dev/null || ")
                    .append(qSu).append(" -c ").append(ChrootManager.shellQuote("rm -f " + qBak))
                    .append(" 2>/dev/null || true\n");
            } else {
                sb.append("    rm -f ").append(qBak).append(" 2>/dev/null || true\n");
            }
            sb.append("    if [ ! -e ").append(qBak).append(" ]; then\n");
            sb.append("        echo '✓ Respaldo temporal eliminado automáticamente (espacio liberado).'\n");
            sb.append("    fi\n");
            sb.append("else\n");
            sb.append("    echo ''\n");
            sb.append("    echo \"⚠ La actualización terminó con código $UPG_RC. Quedas en una terminal de recuperación.\"\n");
            sb.append("    echo \"ℹ Respaldo de seguridad conservado en: \"")
                .append(qBak).append('\n');
            sb.append("fi\n");
        } else {
            sb.append("if [ \"$UPG_RC\" -ne 0 ]; then\n");
            sb.append("    echo ''\n");
            sb.append("    echo \"⚠ La actualización terminó con código $UPG_RC. Quedas en una terminal de recuperación.\"\n");
            sb.append("fi\n");
        }
        sb.append("exec ").append(interactiveShellHostCmd).append('\n');
        return sb.toString();
    }

    private static String stripQuotes(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static String readSmallFile(File f) {
        if (f == null || !f.isFile()) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            int lines = 0;
            while ((line = br.readLine()) != null && lines < 64) {
                sb.append(line).append('\n');
                lines++;
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }
}
