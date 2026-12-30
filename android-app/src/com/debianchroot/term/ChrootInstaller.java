package com.debianchroot.term;

import android.content.Context;
import android.os.Build;

import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Downloads, verifies, extracts, and configures official Debian arm64/armhf rootfs images
 * from images.linuxcontainers.org into an Android root chroot directory.
 */
public final class ChrootInstaller {

    private static final String LXC_BASE_URL = "https://images.linuxcontainers.org";
    private static final String LXC_INDEX_URL = LXC_BASE_URL + "/meta/1.0/index-system";
    private static final int MAX_REDIRECTS = 5;

    public interface ProgressListener {
        void onProgress(int percent, String stage);
        void onLog(String line);
    }

    public static final class InstallResult {
        public final boolean success;
        public final String message;

        public InstallResult(boolean success, String message) {
            this.success = success;
            this.message = message;
        }
    }

    private ChrootInstaller() {}

    public static String detectDebianArch() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis != null) {
            for (String abi : abis) {
                if ("arm64-v8a".equals(abi)) return "arm64";
                if ("armeabi-v7a".equals(abi)) return "armhf";
                if ("x86_64".equals(abi)) return "amd64";
                if ("x86".equals(abi)) return "i386";
            }
        }
        return "arm64";
    }

    public static final String DISTRO_DEBIAN_13 = "trixie";
    public static final String DISTRO_DEBIAN_12 = "bookworm";
    public static final String DISTRO_UBUNTU_24 = "ubuntu:noble";
    public static final String DISTRO_ALPINE_LATEST = "alpine:latest";
    public static final String DISTRO_ARCH_CURRENT = "archlinux:current";

    public static String normalizeDistroRelease(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return TerminalSettings.DEFAULT_DEBIAN_RELEASE;
        }
        String r = raw.trim().toLowerCase(Locale.US);
        if ("trixie".equals(r) || "bookworm".equals(r)
            || DISTRO_UBUNTU_24.equals(r)
            || DISTRO_ALPINE_LATEST.equals(r)
            || DISTRO_ARCH_CURRENT.equals(r)) {
            return r;
        }
        int colon = r.indexOf(':');
        if (colon > 0 && colon < r.length() - 1) {
            String distro = r.substring(0, colon);
            String ver = r.substring(colon + 1);
            if (isSafeDistroToken(distro) && isSafeDistroToken(ver)) {
                return distro + ":" + ver;
            }
        }
        return TerminalSettings.DEFAULT_DEBIAN_RELEASE;
    }

    private static boolean isSafeDistroToken(String tok) {
        if (tok == null || tok.isEmpty() || tok.length() > 24) return false;
        for (int i = 0; i < tok.length(); i++) {
            char c = tok.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    public static String distroDisplayName(String release) {
        String r = normalizeDistroRelease(release);
        if (DISTRO_DEBIAN_13.equals(r)) return "Debian 13";
        if (DISTRO_DEBIAN_12.equals(r)) return "Debian 12";
        if (DISTRO_UBUNTU_24.equals(r)) return "Ubuntu 24.04";
        if (r.startsWith("ubuntu:")) return "Ubuntu " + r.substring("ubuntu:".length());
        if (DISTRO_ALPINE_LATEST.equals(r)) return "Alpine Linux";
        if (r.startsWith("alpine:")) return "Alpine " + r.substring("alpine:".length());
        if (r.startsWith("archlinux:")) return "Arch Linux";
        int colon = r.indexOf(':');
        if (colon > 0) {
            String d = r.substring(0, colon);
            return Character.toUpperCase(d.charAt(0)) + d.substring(1) + " " + r.substring(colon + 1);
        }
        return "Debian " + r;
    }

    public static String parseLxcIndex(String indexText, String release, String arch) {
        if (indexText == null || release == null || arch == null) return null;
        String cleanRel = release.trim().toLowerCase(Locale.US);
        String distro = "debian";
        String relFilter = cleanRel;
        int colon = cleanRel.indexOf(':');
        if (colon > 0 && colon < cleanRel.length() - 1) {
            distro = cleanRel.substring(0, colon);
            relFilter = cleanRel.substring(colon + 1);
        }
        boolean matchLatestVersion = "latest".equals(relFilter);
        String exactPrefix = distro + ";" + relFilter + ";" + arch + ";default;";
        String distroPrefix = distro + ";";
        String bestKey = null;
        String bestPath = null;
        String[] lines = indexText.split("\\r?\\n");
        for (String line : lines) {
            if (matchLatestVersion) {
                if (!line.startsWith(distroPrefix)) continue;
            } else {
                if (!line.startsWith(exactPrefix)) continue;
            }
            String[] parts = line.split(";");
            if (parts.length < 6) continue;
            if (matchLatestVersion) {
                if (!arch.equals(parts[2].trim()) || !"default".equals(parts[3].trim())) continue;
                String ver = parts[1].trim();
                if ("edge".equals(ver)) continue;
                String build = parts[4].trim();
                String path = parts[5].trim();
                if (path.isEmpty()) continue;
                if (!path.endsWith("/")) path = path + "/";
                String cmpKey = padVersionKey(ver) + "|" + build;
                if (bestKey == null || cmpKey.compareTo(bestKey) > 0) {
                    bestKey = cmpKey;
                    bestPath = path;
                }
            } else {
                String build = parts[4].trim();
                String path = parts[5].trim();
                if (path.isEmpty()) continue;
                if (!path.endsWith("/")) path = path + "/";
                if (bestKey == null || build.compareTo(bestKey) > 0) {
                    bestKey = build;
                    bestPath = path;
                }
            }
        }
        return bestPath;
    }

    private static String padVersionKey(String ver) {
        StringBuilder sb = new StringBuilder();
        for (String seg : ver.split("\\.")) {
            if (sb.length() > 0) sb.append('.');
            boolean allDigits = !seg.isEmpty();
            for (int i = 0; i < seg.length(); i++) {
                if (!Character.isDigit(seg.charAt(i))) {
                    allDigits = false;
                    break;
                }
            }
            if (allDigits) {
                for (int p = seg.length(); p < 5; p++) sb.append('0');
            }
            sb.append(seg);
        }
        return sb.toString();
    }

    public static String parseSha256Sums(String shaSumsText, String filename) {
        if (shaSumsText == null || filename == null) return null;
        String[] lines = shaSumsText.split("\\r?\\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            // Format: "<64-hex>  rootfs.tar.xz" or "<64-hex> *./rootfs.tar.xz"
            int spaceIdx = -1;
            for (int i = 0; i < trimmed.length(); i++) {
                if (Character.isWhitespace(trimmed.charAt(i))) {
                    spaceIdx = i;
                    break;
                }
            }
            if (spaceIdx != 64) continue;
            String hash = trimmed.substring(0, 64).toLowerCase(Locale.US);
            if (!isHex64(hash)) continue;
            String namePart = trimmed.substring(spaceIdx).trim();
            if (namePart.startsWith("*")) namePart = namePart.substring(1);
            if (namePart.startsWith("./")) namePart = namePart.substring(2);
            if (namePart.equals(filename)) {
                return hash;
            }
        }
        return null;
    }

    private static boolean isHex64(String s) {
        if (s == null || s.length() != 64) return false;
        for (int i = 0; i < 64; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return false;
        }
        return true;
    }

    public static InstallResult install(
        Context context,
        String release,
        String chrootPath,
        String scriptPath,
        AtomicBoolean cancelled,
        ProgressListener listener
    ) {
        return installRoot(context, release, chrootPath, scriptPath, cancelled, listener);
    }

    public static InstallResult installRoot(
        Context context,
        String release,
        String chrootPath,
        String scriptPath,
        AtomicBoolean cancelled,
        ProgressListener listener
    ) {
        File cacheTarXz = new File(context.getCacheDir(), "debian-rootfs.tar.xz");
        try {
            if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));

            listener.onProgress(2, AppI18n.tr("Verificando acceso root...", "Checking root access..."));
            String suBin = ChrootManager.resolveWorkingSuPath();
            ChrootManager.ExecResult idCheck = ChrootManager.execWithBinary(suBin, false, "id -u", 6);
            if (!idCheck.isOk() || !idCheck.stdout.trim().equals("0")) {
                return new InstallResult(false, AppI18n.tr(
                    "No se detectó acceso root (su). Concede permisos en Magisk/KernelSU.",
                    "Root access (su) not detected. Grant permissions in Magisk/KernelSU."
                ));
            }
            listener.onLog(AppI18n.trf("Root verificado (%s)", "Root verified (%s)", suBin));

            InstallResult dlRes = downloadVerifiedRootfs(release, cacheTarXz, cancelled, listener);
            if (!dlRes.success) {
                return dlRes;
            }

            listener.onProgress(65, AppI18n.trf("Preparando directorio %s...", "Preparing directory %s...", chrootPath));
            String qChroot = ChrootManager.shellQuote(chrootPath);
            // If old mounts exist at target, unmount safely before unpacking.
            ChrootManager.unmountChroot(chrootPath, scriptPath);
            ChrootManager.ExecResult mkdirRes = ChrootManager.execWithBinary(
                suBin, true, "mkdir -p " + qChroot + " && chmod 755 " + qChroot, 10);
            if (!mkdirRes.isOk()) {
                return new InstallResult(false, AppI18n.tr("Error creando directorio chroot: ", "Error creating chroot directory: ") + mkdirRes.stderr);
            }

            listener.onProgress(68, AppI18n.trf("Descomprimiendo %s (tar.xz)...", "Extracting %s (tar.xz)...", distroDisplayName(release)));
            listener.onLog(AppI18n.trf(
                "Extrayendo stream XZ -> tar en %s (puede tardar 1-2 min)...",
                "Extracting XZ -> tar stream into %s (may take 1-2 min)...",
                chrootPath
            ));
            extractTarXzToRoot(suBin, cacheTarXz, chrootPath, cancelled, listener);
            if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));
            listener.onLog(AppI18n.tr("Extracción de rootfs finalizada.", "Rootfs extraction finished."));

            listener.onProgress(90, AppI18n.tr("Aplicando configuración Android/Linux...", "Applying Android/Linux configuration..."));
            String postCmd = buildPostInstallCommand(chrootPath, null);
            ChrootManager.ExecResult postRes = ChrootManager.execWithBinary(suBin, true, postCmd, 20);
            if (!postRes.isOk()) {
                return new InstallResult(false, AppI18n.tr("Error en configuración post-instalación: ", "Post-install configuration error: ") + postRes.stderr);
            }
            listener.onLog(AppI18n.tr(
                "Configuración DNS, grupos Android (aid_inet) y gestor de paquetes aplicada.",
                "DNS, Android groups (aid_inet), and package manager configuration applied."
            ));

            listener.onProgress(95, AppI18n.trf("Instalando script de arranque %s...", "Installing entry script %s...", scriptPath));
            ChrootManager.ExecResult scriptRes = ChrootManager.installEntryScript(chrootPath, scriptPath, true);
            if (!scriptRes.isOk()) {
                return new InstallResult(false, AppI18n.trf("Error instalando script %s: %s", "Error installing script %s: %s", scriptPath, scriptRes.stderr));
            }
            listener.onLog(AppI18n.trf("Script %s listo.", "Script %s ready.", scriptPath));

            String distroName = distroDisplayName(release);
            listener.onProgress(100, AppI18n.trf(
                "%s instalado correctamente (Con Root).",
                "%s installed successfully (Root).",
                distroName
            ));
            return new InstallResult(true, AppI18n.trf("%s instalado en %s", "%s installed at %s", distroName, chrootPath));
        } catch (Exception e) {
            if (cancelled.get()) {
                return new InstallResult(false, AppI18n.tr("Instalación cancelada por el usuario.", "Installation cancelled by user."));
            }
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            listener.onLog("ERROR: " + msg);
            return new InstallResult(false, msg);
        } finally {
            ChrootManager.invalidateStatusCache();
            if (cacheTarXz.exists()) {
                //noinspection ResultOfMethodCallIgnored
                cacheTarXz.delete();
            }
        }
    }

    /**
     * Installs Debian (bookworm/trixie) into a managed Root container (either native isolated DIR
     * or portable sparse ext4 .img loopback file).
     */
    public static InstallResult installRootContainer(
        Context context,
        RootContainerManager.ContainerSpec spec,
        AtomicBoolean cancelled,
        ProgressListener listener
    ) {
        if (spec == null) {
            return new InstallResult(false, AppI18n.tr("Especificación de contenedor inválida.", "Invalid container specification."));
        }
        if (spec.isDefaultLegacy) {
            return installRoot(context, spec.release, spec.rootfsPath, spec.entryScriptPath, cancelled, listener);
        }
        File cacheTarXz = new File(context.getCacheDir(), "debian-container-" + spec.id + ".tar.xz");
        String suBin = null;
        boolean imageMountedForInstall = false;
        boolean installSucceeded = false;
        try {
            if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));

            listener.onProgress(2, AppI18n.tr("Verificando acceso root...", "Checking root access..."));
            suBin = ChrootManager.resolveWorkingSuPath();
            ChrootManager.ExecResult idCheck = ChrootManager.execWithBinary(suBin, false, "id -u", 6);
            if (!idCheck.isOk() || !idCheck.stdout.trim().equals("0")) {
                return new InstallResult(false, AppI18n.tr(
                    "No se detectó acceso root (su). Concede permisos en Magisk/KernelSU.",
                    "Root access (su) not detected. Grant permissions in Magisk/KernelSU."
                ));
            }
            listener.onLog(AppI18n.trf(
                "Root verificado (%s) • Contenedor: %s [%s]",
                "Root verified (%s) • Container: %s [%s]",
                suBin, spec.name, spec.getStorageBadge()
            ));

            InstallResult dlRes = downloadVerifiedRootfs(spec.release, cacheTarXz, cancelled, listener);
            if (!dlRes.success) {
                return dlRes;
            }

            if (spec.isImageContainer()) {
                listener.onProgress(63, AppI18n.trf(
                    "Creando imagen ext4 sparse (%s)...",
                    "Creating sparse ext4 image (%s)...",
                    RootContainerManager.formatSizeMb(spec.imageSizeMb)
                ));
                listener.onLog(AppI18n.trf(
                    "Formateando imagen %s (ext4 sparse, %d MB)...",
                    "Formatting image %s (sparse ext4, %d MB)...",
                    spec.imagePath, spec.imageSizeMb
                ));
                ChrootManager.ExecResult imgRes = ChrootManager.execWithBinary(
                    suBin, true, RootContainerManager.buildCreateExt4ImageCommand(spec), 60);
                if (!imgRes.isOk()) {
                    return new InstallResult(false, AppI18n.tr("Error creando/montando imagen .img: ", "Error creating/mounting .img image: ")
                        + (imgRes.stderr.isEmpty() ? imgRes.stdout : imgRes.stderr));
                }
                imageMountedForInstall = true;
                listener.onLog(AppI18n.trf(
                    "Imagen ext4 montada en %s (%s)",
                    "ext4 image mounted at %s (%s)",
                    spec.rootfsPath, imgRes.stdout.trim()
                ));
            } else {
                listener.onProgress(64, AppI18n.trf("Preparando directorio %s...", "Preparing directory %s...", spec.rootfsPath));
                ChrootManager.execWithBinary(suBin, true, RootContainerManager.buildUnmountContainerCommand(spec), 20);
                String qChroot = ChrootManager.shellQuote(spec.rootfsPath);
                ChrootManager.ExecResult mkdirRes = ChrootManager.execWithBinary(
                    suBin, true, "mkdir -p " + qChroot + " && chmod 755 " + qChroot, 10);
                if (!mkdirRes.isOk()) {
                    return new InstallResult(false, AppI18n.tr("Error creando directorio del contenedor: ", "Error creating container directory: ") + mkdirRes.stderr);
                }
            }

            listener.onProgress(68, AppI18n.trf("Descomprimiendo %s (tar.xz)...", "Extracting %s (tar.xz)...", distroDisplayName(spec.release)));
            listener.onLog(AppI18n.trf("Extrayendo rootfs en %s...", "Extracting rootfs into %s...", spec.rootfsPath));
            extractTarXzToRoot(suBin, cacheTarXz, spec.rootfsPath, cancelled, listener);
            if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));
            listener.onLog(AppI18n.tr("Extracción de rootfs finalizada.", "Rootfs extraction finished."));

            listener.onProgress(90, AppI18n.tr("Aplicando configuración del contenedor...", "Applying container configuration..."));
            String postCmd = buildPostInstallCommand(spec.rootfsPath, spec.id);
            ChrootManager.ExecResult postRes = ChrootManager.execWithBinary(suBin, true, postCmd, 20);
            if (!postRes.isOk()) {
                return new InstallResult(false, AppI18n.tr("Error en configuración post-instalación: ", "Post-install configuration error: ") + postRes.stderr);
            }
            listener.onLog(AppI18n.trf(
                "Hostname '%s', DNS, grupos Android y APT configurados.",
                "Hostname '%s', DNS, Android groups, and APT configured.",
                spec.id
            ));

            listener.onProgress(95, AppI18n.trf("Generando lanzador %s...", "Generating launcher %s...", spec.entryScriptPath));
            ChrootManager.ExecResult scriptRes = RootContainerManager.installContainerEntryScript(spec);
            if (!scriptRes.isOk()) {
                return new InstallResult(false, AppI18n.tr("Error instalando script del contenedor: ", "Error installing container script: ") + scriptRes.stderr);
            }
            listener.onLog(AppI18n.trf("Lanzador %s listo.", "Launcher %s ready.", spec.entryScriptPath));

            if (imageMountedForInstall) {
                listener.onProgress(98, AppI18n.tr("Sincronizando y desmontando imagen .img...", "Syncing and unmounting .img image..."));
                ChrootManager.execWithBinary(suBin, true, RootContainerManager.buildUnmountContainerCommand(spec), 25);
                imageMountedForInstall = false;
                listener.onLog(AppI18n.tr("Imagen .img sincronizada y desmontada limpiamente.", ".img image synced and unmounted cleanly."));
            }

            installSucceeded = true;
            listener.onProgress(100, AppI18n.trf("Contenedor '%s' (%s) listo.", "Container '%s' (%s) ready.", spec.name, distroDisplayName(spec.release)));
            return new InstallResult(true, AppI18n.trf("Contenedor '%s' instalado correctamente.", "Container '%s' installed successfully.", spec.name));
        } catch (Exception e) {
            if (cancelled.get()) {
                return new InstallResult(false, AppI18n.tr("Instalación cancelada por el usuario.", "Installation cancelled by user."));
            }
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            listener.onLog("ERROR: " + msg);
            return new InstallResult(false, msg);
        } finally {
            if (imageMountedForInstall && suBin != null) {
                ChrootManager.execWithBinary(suBin, true, RootContainerManager.buildUnmountContainerCommand(spec), 20);
                if (!installSucceeded && spec.isImageContainer() && RootContainerManager.isSafeManagedPath(spec.imagePath)) {
                    ChrootManager.execWithBinary(suBin, true, "rm -f " + ChrootManager.shellQuote(spec.imagePath), 10);
                }
            }
            ChrootManager.invalidateStatusCache();
            if (cacheTarXz.exists()) {
                //noinspection ResultOfMethodCallIgnored
                cacheTarXz.delete();
            }
        }
    }

    public static InstallResult installProot(
        Context context,
        String release,
        AtomicBoolean cancelled,
        ProgressListener listener
    ) {
        ProotSpaceManager.ProotSpaceSpec legacy = ProotSpaceManager.ProotSpaceSpec.createDefaultLegacy()
            .withRelease(release);
        return installProotSpace(context, legacy, cancelled, listener);
    }

    public static InstallResult installProotSpace(
        Context context,
        ProotSpaceManager.ProotSpaceSpec spec,
        AtomicBoolean cancelled,
        ProgressListener listener
    ) {
        if (spec == null) {
            return new InstallResult(false, AppI18n.tr("Especificación de espacio PRoot inválida.", "Invalid PRoot space specification."));
        }
        String release = spec.release;
        File cacheTarXz = new File(context.getCacheDir(), "debian-proot-" + spec.id + "-rootfs.tar.xz");
        File rootfsDir = spec.getRootfsDir(context);
        File launcherScript = spec.getLauncherScript(context);
        try {
            if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));

            listener.onProgress(2, AppI18n.tr("Verificando motor PRoot integrado...", "Checking built-in PRoot engine..."));
            File prootBin = ProotManager.getProotBinary(context);
            File loaderBin = ProotManager.getLoaderBinary(context);
            if (!prootBin.exists() || !prootBin.canExecute() || !loaderBin.exists() || !loaderBin.canExecute()) {
                return new InstallResult(false, AppI18n.tr(
                    "Motor PRoot no disponible o sin permisos de ejecución en ",
                    "PRoot engine unavailable or not executable in "
                ) + context.getApplicationInfo().nativeLibraryDir);
            }
            listener.onLog(AppI18n.tr("PRoot verificado: ", "PRoot verified: ") + prootBin.getAbsolutePath());

            InstallResult dlRes = downloadVerifiedRootfs(release, cacheTarXz, cancelled, listener);
            if (!dlRes.success) {
                return dlRes;
            }

            listener.onProgress(63, AppI18n.trf("Preparando directorio del espacio %s...", "Preparing directory for space %s...", spec.name));
            TarExtractor.deleteRecursivelyNoFollow(rootfsDir);
            if (!rootfsDir.mkdirs()) {
                return new InstallResult(false, AppI18n.tr("No se pudo crear el directorio interno ", "Could not create internal directory ") + rootfsDir);
            }
            TarExtractor.setMode(rootfsDir, 0755);

            listener.onProgress(65, AppI18n.trf("Descomprimiendo %s en %s...", "Extracting %s into %s...", distroDisplayName(release), spec.name));
            listener.onLog(AppI18n.trf(
                "Extrayendo rootfs en %s (puede tardar 1-2 min)...",
                "Extracting rootfs into %s (may take 1-2 min)...",
                rootfsDir.getAbsolutePath()
            ));
            final long totalBytes = Math.max(1L, cacheTarXz.length());
            TarExtractor.extractTarXz(cacheTarXz, rootfsDir, true, cancelled, (entries, bytesRead) -> {
                int pct = 65 + (int) ((bytesRead * 25L) / totalBytes);
                listener.onProgress(Math.min(90, pct),
                    AppI18n.trf("Extrayendo archivos sin root (%d entradas)...", "Extracting rootless files (%d entries)...", entries));
            });
            if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));
            listener.onLog(AppI18n.tr("Extracción PRoot finalizada.", "PRoot extraction finished."));

            listener.onProgress(92, AppI18n.tr("Configurando DNS, APT y /proc virtual...", "Configuring DNS, APT, and virtual /proc..."));
            ProotManager.configureRootfs(rootfsDir, spec.getPromptHost());
            listener.onLog(AppI18n.tr("Configuración post-instalación PRoot aplicada.", "PRoot post-install configuration applied."));

            listener.onProgress(95, AppI18n.tr("Verificando compatibilidad seccomp de PRoot...", "Checking PRoot seccomp compatibility..."));
            boolean disableSeccomp = false;
            if (!ProotManager.testProotRuntime(context, rootfsDir, false)) {
                listener.onLog(AppI18n.tr("Aviso: probando PRoot con PROOT_NO_SECCOMP=1...", "Warning: testing PRoot with PROOT_NO_SECCOMP=1..."));
                if (ProotManager.testProotRuntime(context, rootfsDir, true)) {
                    disableSeccomp = true;
                    listener.onLog(AppI18n.tr("Compatibilidad PROOT_NO_SECCOMP=1 activada automáticamente.", "PROOT_NO_SECCOMP=1 compatibility enabled automatically."));
                } else {
                    listener.onLog(AppI18n.tr("Aviso: PRoot /bin/true no devolvió 0 en la prueba rápida.", "Warning: PRoot /bin/true did not return 0 during quick check."));
                }
            } else {
                listener.onLog(AppI18n.tr("Prueba PRoot (/bin/true) exitosa con seccomp habilitado.", "PRoot check (/bin/true) succeeded with seccomp enabled."));
            }
            new TerminalSettings(context).setProotDisableSeccomp(disableSeccomp);

            listener.onProgress(97, AppI18n.tr("Generando script lanzador PRoot...", "Generating PRoot launcher script..."));
            File script = ProotManager.installLauncherScript(context, rootfsDir, launcherScript, disableSeccomp);
            listener.onLog(AppI18n.tr("Lanzador generado: ", "Launcher generated: ") + script.getAbsolutePath());

            listener.onProgress(100, AppI18n.trf("Espacio «%s» (%s) listo.", "Space \"%s\" (%s) ready.", spec.name, distroDisplayName(release)));
            return new InstallResult(true, AppI18n.trf("Espacio «%s» instalado en %s", "Space \"%s\" installed at %s", spec.name, rootfsDir.getAbsolutePath()));
        } catch (Exception e) {
            if (cancelled.get()) {
                return new InstallResult(false, AppI18n.tr("Instalación cancelada por el usuario.", "Installation cancelled by user."));
            }
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            listener.onLog("ERROR: " + msg);
            return new InstallResult(false, msg);
        } finally {
            ChrootManager.invalidateStatusCache();
            if (cacheTarXz.exists()) {
                //noinspection ResultOfMethodCallIgnored
                cacheTarXz.delete();
            }
        }
    }

    private static InstallResult downloadVerifiedRootfs(
        String release,
        File cacheTarXz,
        AtomicBoolean cancelled,
        ProgressListener listener
    ) throws Exception {
        String arch = detectDebianArch();
        String distroLabel = distroDisplayName(release);
        listener.onLog(AppI18n.trf("Arquitectura detectada: %s | Distro: %s (%s)", "Detected architecture: %s | Distro: %s (%s)", arch, distroLabel, release));

        if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));

        listener.onProgress(6, AppI18n.tr("Consultando índice oficial LinuxContainers...", "Querying official LinuxContainers index..."));
        String indexText = fetchString(LXC_INDEX_URL, cancelled);
        String imagePath = parseLxcIndex(indexText, release, arch);
        if (imagePath == null) {
            return new InstallResult(false, AppI18n.trf(
                "No se encontró imagen %s (%s) en el índice.",
                "%s (%s) image not found in index.",
                distroLabel, arch
            ));
        }
        String imageDirUrl = LXC_BASE_URL + imagePath;
        listener.onLog(AppI18n.tr("Imagen seleccionada: ", "Selected image: ") + imageDirUrl);

        if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));

        listener.onProgress(10, AppI18n.tr("Descargando SHA256SUMS...", "Downloading SHA256SUMS..."));
        String shaText = fetchString(imageDirUrl + "SHA256SUMS", cancelled);
        String expectedSha = parseSha256Sums(shaText, "rootfs.tar.xz");
        if (expectedSha == null) {
            return new InstallResult(false, AppI18n.tr("No se encontró hash SHA-256 para rootfs.tar.xz.", "SHA-256 hash not found for rootfs.tar.xz."));
        }
        listener.onLog(AppI18n.tr("SHA-256 esperado: ", "Expected SHA-256: ") + expectedSha.substring(0, 16) + "...");

        listener.onProgress(12, AppI18n.tr("Descargando rootfs.tar.xz...", "Downloading rootfs.tar.xz..."));
        String rootfsUrl = imageDirUrl + "rootfs.tar.xz";
        downloadFile(rootfsUrl, cacheTarXz, cancelled, (downloaded, total) -> {
            if (total > 0) {
                int pct = 12 + (int) ((downloaded * 46L) / total);
                String msg = AppI18n.trf("Descargando rootfs: %.1f / %.1f MB", "Downloading rootfs: %.1f / %.1f MB",
                    downloaded / (1024.0 * 1024.0), total / (1024.0 * 1024.0));
                listener.onProgress(Math.min(58, pct), msg);
            } else {
                String msg = AppI18n.trf("Descargando rootfs: %.1f MB", "Downloading rootfs: %.1f MB",
                    downloaded / (1024.0 * 1024.0));
                listener.onProgress(35, msg);
            }
        });
        if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));
        listener.onLog(AppI18n.trf("Descarga completada (%d MB)", "Download completed (%d MB)", (cacheTarXz.length() / (1024 * 1024))));

        listener.onProgress(60, AppI18n.tr("Verificando integridad SHA-256...", "Verifying SHA-256 integrity..."));
        String actualSha = computeFileSha256(cacheTarXz, cancelled);
        if (cancelled.get()) return new InstallResult(false, AppI18n.tr("Instalación cancelada.", "Installation cancelled."));
        if (!expectedSha.equalsIgnoreCase(actualSha)) {
            return new InstallResult(false, AppI18n.trf(
                "Error SHA-256: esperado %s, obtenido %s",
                "SHA-256 mismatch: expected %s, got %s",
                expectedSha, actualSha
            ));
        }
        listener.onLog(AppI18n.tr("Verificación SHA-256 correcta.", "SHA-256 verification passed."));
        return new InstallResult(true, "OK");
    }

    private static String buildPostInstallCommand(String chrootPath, String containerHostname) {
        String qChroot = ChrootManager.shellQuote(chrootPath);
        String hostSnippet = "";
        if (containerHostname != null && !containerHostname.trim().isEmpty()) {
            String safeHost = RootContainerManager.sanitizeContainerId(containerHostname);
            String qHost = ChrootManager.shellQuote(safeHost);
            hostSnippet =
                " && printf '%s\\n' " + qHost + " > \"$CH/etc/hostname\"" +
                " && if ! grep -qs " + qHost + " \"$CH/etc/hosts\" 2>/dev/null; then printf '127.0.1.1 %s\\n' " + qHost + " >> \"$CH/etc/hosts\"; fi";
        }
        return
            "CH=" + qChroot + "; " +
            "mkdir -p \"$CH/dev\" \"$CH/dev/pts\" \"$CH/proc\" \"$CH/sys\" \"$CH/tmp\" \"$CH/dev/shm\" \"$CH/sdcard\" \"$CH/external_sd\" \"$CH/etc/apt/apt.conf.d\" \"$CH/usr/sbin\" && " +
            "chmod 1777 \"$CH/tmp\" \"$CH/dev/shm\" && " +
            "rm -f \"$CH/etc/resolv.conf\" && " +
            "printf 'nameserver 1.1.1.1\\nnameserver 8.8.8.8\\n' > \"$CH/etc/resolv.conf\" && " +
            "if ! grep -qs 'localhost' \"$CH/etc/hosts\" 2>/dev/null; then printf '127.0.0.1 localhost\\n::1 localhost\\n' > \"$CH/etc/hosts\"; fi" +
            hostSnippet + " && " +
            "for grp in 'aid_inet:x:3003:root' 'aid_net_raw:x:3004:root' 'aid_admin:x:3005:root' 'aid_sdcard_rw:x:1015:root' 'aid_everybody:x:9997:root'; do " +
            "  gname=$(printf '%s' \"$grp\" | cut -d: -f1); " +
            "  grep -qs \"^${gname}:\" \"$CH/etc/group\" || printf '%s\\n' \"$grp\" >> \"$CH/etc/group\"; " +
            "done && " +
            "printf 'APT::Sandbox::User \"root\";\\n' > \"$CH/etc/apt/apt.conf.d/99android-chroot\" && " +
            "if [ -f \"$CH/etc/pacman.conf\" ]; then " +
            "  sed -i 's/^CheckSpace/#CheckSpace/' \"$CH/etc/pacman.conf\" 2>/dev/null || true; " +
            "  grep -qs '^DisableSandbox' \"$CH/etc/pacman.conf\" || sed -i '/^\\[options\\]/a DisableSandbox' \"$CH/etc/pacman.conf\" 2>/dev/null || true; " +
            "fi && " +
            "if [ ! -e \"$CH/usr/sbin/policy-rc.d\" ]; then printf '#!/bin/sh\\nexit 101\\n' > \"$CH/usr/sbin/policy-rc.d\" && chmod 755 \"$CH/usr/sbin/policy-rc.d\"; fi";
    }

    private static void extractTarXzToRoot(
        String suBin,
        File tarXzFile,
        String chrootPath,
        AtomicBoolean cancelled,
        ProgressListener listener
    ) throws IOException {
        String qChroot = ChrootManager.shellQuote(chrootPath);
        List<String> cmd = new ArrayList<>();
        cmd.add(suBin);
        if (ChrootManager.isMountMasterSupported()) {
            cmd.add("-mm");
        }
        cmd.add("-c");
        cmd.add("tar -xf - -C " + qChroot);

        Process proc = new ProcessBuilder(cmd).start();
        final ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        Thread tOut = drainAsync(proc.getInputStream(), outBuf);
        Thread tErr = drainAsync(proc.getErrorStream(), errBuf);

        long totalBytes = Math.max(1L, tarXzFile.length());
        try (CountingInputStream cis = new CountingInputStream(new BufferedInputStream(new FileInputStream(tarXzFile), 65536));
             XZInputStream xzIn = new XZInputStream(cis);
             OutputStream tarOut = proc.getOutputStream()) {
            byte[] buffer = new byte[65536];
            int n;
            long lastReportMs = 0L;
            while ((n = xzIn.read(buffer)) != -1) {
                if (cancelled.get()) {
                    proc.destroyForcibly();
                    throw new IOException(AppI18n.tr("Cancelado durante la extracción.", "Cancelled during extraction."));
                }
                tarOut.write(buffer, 0, n);
                long now = System.currentTimeMillis();
                if (now - lastReportMs >= 400) {
                    lastReportMs = now;
                    int pct = 68 + (int) ((cis.bytesRead * 21L) / totalBytes);
                    listener.onProgress(Math.min(89, pct), AppI18n.tr("Extrayendo Debian rootfs...", "Extracting Debian rootfs..."));
                }
            }
            tarOut.flush();
        } catch (IOException e) {
            proc.destroyForcibly();
            throw e;
        }

        int rc;
        try {
            rc = proc.waitFor();
            tOut.join(2000);
            tErr.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proc.destroyForcibly();
            throw new IOException(AppI18n.tr("Extracción interrumpida.", "Extraction interrupted."));
        }

        if (rc != 0) {
            String err = new String(errBuf.toByteArray(), StandardCharsets.UTF_8).trim();
            throw new IOException(AppI18n.trf(
                "tar falló (exit %d): %s",
                "tar failed (exit %d): %s",
                rc, err.isEmpty() ? AppI18n.tr("sin detalles", "no details") : err
            ));
        }
    }

    private static Thread drainAsync(final InputStream is, final ByteArrayOutputStream dst) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[4096];
            int n;
            try {
                while ((n = is.read(buf)) != -1) {
                    dst.write(buf, 0, n);
                }
            } catch (IOException ignored) {
            }
        }, "tar-drain");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private interface DownloadProgress {
        void onBytes(long downloaded, long total);
    }

    private static HttpURLConnection openFollowingRedirects(String urlStr, AtomicBoolean cancelled) throws IOException {
        URL current = new URL(urlStr);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (cancelled != null && cancelled.get()) {
                throw new IOException(AppI18n.tr("Cancelado", "Cancelled"));
            }
            HttpURLConnection conn = (HttpURLConnection) current.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "DebianTerm/1.0");
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                || code == HttpURLConnection.HTTP_MOVED_TEMP
                || code == HttpURLConnection.HTTP_SEE_OTHER
                || code == 307
                || code == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException(AppI18n.trf(
                        "Redirect %d sin cabecera Location",
                        "Redirect %d missing Location header",
                        code
                    ));
                }
                current = new URL(current, location);
                continue;
            }
            if (code < 200 || code >= 300) {
                conn.disconnect();
                throw new IOException(AppI18n.trf(
                    "HTTP %d al descargar %s",
                    "HTTP %d downloading %s",
                    code, current
                ));
            }
            return conn;
        }
        throw new IOException(AppI18n.tr("Demasiados redirects desde ", "Too many redirects from ") + urlStr);
    }

    private static String fetchString(String urlStr, AtomicBoolean cancelled) throws IOException {
        HttpURLConnection conn = openFollowingRedirects(urlStr, cancelled);
        try (InputStream is = conn.getInputStream();
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                if (cancelled != null && cancelled.get()) {
                    throw new IOException(AppI18n.tr("Cancelado", "Cancelled"));
                }
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static void downloadFile(String urlStr, File dst, AtomicBoolean cancelled, DownloadProgress progress) throws IOException {
        HttpURLConnection conn = openFollowingRedirects(urlStr, cancelled);
        long total = conn.getContentLengthLong();
        try (InputStream is = conn.getInputStream();
             FileOutputStream fos = new FileOutputStream(dst)) {
            byte[] buf = new byte[32768];
            long downloaded = 0L;
            long lastReportMs = 0L;
            int n;
            while ((n = is.read(buf)) != -1) {
                if (cancelled != null && cancelled.get()) {
                    throw new IOException(AppI18n.tr("Cancelado", "Cancelled"));
                }
                fos.write(buf, 0, n);
                downloaded += n;
                long now = System.currentTimeMillis();
                if (now - lastReportMs >= 250) {
                    lastReportMs = now;
                    progress.onBytes(downloaded, total);
                }
            }
            fos.flush();
            progress.onBytes(downloaded, total);
        } finally {
            conn.disconnect();
        }
    }

    private static String computeFileSha256(File file, AtomicBoolean cancelled) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream is = new BufferedInputStream(new FileInputStream(file), 65536)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) != -1) {
                if (cancelled != null && cancelled.get()) {
                    throw new IOException(AppI18n.tr("Cancelado", "Cancelled"));
                }
                md.update(buf, 0, n);
            }
        }
        byte[] digest = md.digest();
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static final class CountingInputStream extends InputStream {
        private final InputStream delegate;
        long bytesRead = 0L;

        CountingInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            if (b != -1) bytesRead++;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = delegate.read(b, off, len);
            if (n > 0) bytesRead += n;
            return n;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
