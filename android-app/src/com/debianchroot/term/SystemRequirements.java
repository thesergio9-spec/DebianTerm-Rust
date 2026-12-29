package com.debianchroot.term;

import android.app.ActivityManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.os.Build;
import android.os.StatFs;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Evaluates device hardware, OS, storage, network, root, and bundled PRoot readiness
 * against the minimum requirements for running Debian 12 (Bookworm).
 */
public final class SystemRequirements {

    public static final int MIN_API_LEVEL = 24;
    public static final long MIN_RAM_MB = 512L;
    public static final long RECOMMENDED_RAM_MB = 2048L;
    public static final long MIN_STORAGE_FOR_INSTALL_MB = 800L;
    public static final long RECOMMENDED_STORAGE_MB = 1500L;

    public enum Status {
        PASS,
        WARN,
        FAIL,
        INFO
    }

    public static final class CheckItem {
        public final String id;
        public final String title;
        public final String value;
        public final String detail;
        public final Status status;

        public CheckItem(String id, String title, String value, String detail, Status status) {
            this.id = id;
            this.title = title;
            this.value = value;
            this.detail = detail;
            this.status = status;
        }
    }

    public static final class Report {
        public final List<CheckItem> items;
        public int apiLevel;
        public String androidVersion = "";
        public String primaryAbi = "";
        public String debianArch = "";
        public long totalRamMb;
        public long availRamMb;
        public long freeStorageMb;
        public long totalStorageMb;
        public boolean hasNetwork;
        public boolean mirrorReachable;
        public boolean hasRoot;
        public String suPath = "";
        public String suVersion = "";
        public boolean prootBinariesReady;
        public ChrootManager.ChrootStatus rootStatus = new ChrootManager.ChrootStatus();
        public ProotManager.ProotStatus prootStatus = new ProotManager.ProotStatus();
        public DesktopManager.DesktopStatus desktopStatus = new DesktopManager.DesktopStatus();
        public boolean ignoringBatteryOptimizations;
        public boolean notificationsEnabled;
        public boolean sharedStorageGranted;
        public PhantomProcessManager.Status phantomStatus;

        public Report(List<CheckItem> items) {
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
        }

        public boolean meetsMinimumRequirements() {
            return apiLevel >= MIN_API_LEVEL
                && isSupportedAbi(primaryAbi)
                && totalRamMb >= MIN_RAM_MB;
        }

        public boolean hasEnoughStorageForInstall() {
            return freeStorageMb >= MIN_STORAGE_FOR_INSTALL_MB;
        }

        public boolean canUseRootPath() {
            return meetsMinimumRequirements() && hasRoot;
        }

        public boolean canUseProotPath() {
            return meetsMinimumRequirements() && prootBinariesReady;
        }

        public String recommendedMode() {
            return hasRoot ? TerminalSettings.MODE_ROOT : TerminalSettings.MODE_PROOT;
        }
    }

    private static volatile boolean sCachedMirrorReachable = false;
    private static volatile long sCachedMirrorAtMs = 0L;

    private SystemRequirements() {}

    public static Report evaluateBaseChecks(
        int apiLevel,
        String androidVersion,
        String primaryAbi,
        long totalRamMb,
        long availRamMb,
        long freeStorageMb,
        long totalStorageMb,
        boolean hasNetwork,
        boolean mirrorReachable,
        boolean hasRoot,
        String suPath,
        String suVersion,
        boolean prootBinariesReady,
        boolean anyRootfsAlreadyInstalled
    ) {
        List<CheckItem> items = new ArrayList<>();

        // 1. Android OS
        Status osStatus = apiLevel >= MIN_API_LEVEL ? Status.PASS : Status.FAIL;
        String verLabel = (androidVersion == null || androidVersion.isEmpty())
            ? ("API " + apiLevel)
            : ("Android " + androidVersion + " (API " + apiLevel + ")");
        items.add(new CheckItem(
            "os",
            AppI18n.tr("Sistema Android", "Android System"),
            verLabel,
            apiLevel >= MIN_API_LEVEL
                ? AppI18n.tr("Compatible (mínimo Android 7.0 / API 24)", "Compatible (minimum Android 7.0 / API 24)")
                : AppI18n.tr("Requiere al menos Android 7.0 (API 24)", "Requires at least Android 7.0 (API 24)"),
            osStatus
        ));

        // 2. CPU ABI
        String debArch = abiToDebianArch(primaryAbi);
        Status abiStatus;
        String abiDetail;
        if ("arm64-v8a".equals(primaryAbi)) {
            abiStatus = Status.PASS;
            abiDetail = AppI18n.tr("Arquitectura nativa 64-bit recomendada", "Recommended native 64-bit architecture");
        } else if ("armeabi-v7a".equals(primaryAbi) || "x86_64".equals(primaryAbi) || "x86".equals(primaryAbi)) {
            abiStatus = Status.WARN;
            abiDetail = AppI18n.trf(
                "Soporte secundario (%s); binarios PRoot empaquetados para ARM/ARM64",
                "Secondary support (%s); bundled PRoot binaries target ARM/ARM64",
                debArch
            );
        } else {
            abiStatus = Status.FAIL;
            abiDetail = AppI18n.tr("ABI no soportada para Debian 12 Chroot/PRoot", "Unsupported ABI for Debian 12 Chroot/PRoot");
        }
        items.add(new CheckItem(
            "abi",
            AppI18n.tr("Arquitectura CPU", "CPU Architecture"),
            (primaryAbi == null || primaryAbi.isEmpty() ? AppI18n.tr("desconocida", "unknown") : primaryAbi)
                + " → Debian " + debArch,
            abiDetail,
            abiStatus
        ));

        // 3. RAM
        Status ramStatus;
        String ramDetail;
        if (totalRamMb >= RECOMMENDED_RAM_MB) {
            ramStatus = Status.PASS;
            ramDetail = AppI18n.tr("Memoria óptima para apt, compilación y sesiones CLI", "Optimal memory for apt, builds, and CLI sessions");
        } else if (totalRamMb >= MIN_RAM_MB) {
            ramStatus = Status.WARN;
            ramDetail = AppI18n.tr("Memoria justa (< 2 GB); se recomienda evitar compilaciones pesadas", "Tight memory (< 2 GB); avoid heavy compilations");
        } else {
            ramStatus = Status.FAIL;
            ramDetail = AppI18n.tr("Inferior al mínimo recomendado de 512 MB", "Below the 512 MB recommended minimum");
        }
        items.add(new CheckItem(
            "ram",
            AppI18n.tr("Memoria RAM", "RAM Memory"),
            AppI18n.trf("%d MB totales (%d MB libres)", "%d MB total (%d MB free)", totalRamMb, availRamMb),
            ramDetail,
            ramStatus
        ));

        // 4. Storage
        Status storageStatus;
        String storageDetail;
        if (freeStorageMb >= RECOMMENDED_STORAGE_MB) {
            storageStatus = Status.PASS;
            storageDetail = AppI18n.tr("Espacio suficiente para rootfs base y paquetes Debian 12", "Enough space for base rootfs and Debian 12 packages");
        } else if (freeStorageMb >= MIN_STORAGE_FOR_INSTALL_MB) {
            storageStatus = Status.WARN;
            storageDetail = AppI18n.tr("Espacio justo (mínimo 800 MB; recomendado ≥ 1.5 GB)", "Tight storage (minimum 800 MB; recommended ≥ 1.5 GB)");
        } else {
            storageStatus = Status.FAIL;
            storageDetail = anyRootfsAlreadyInstalled
                ? AppI18n.tr(
                    "Menos de 800 MB libres para nueva instalación (un Debian ya instalado sigue funcionando)",
                    "Less than 800 MB free for a new install (an already installed Debian keeps working)"
                )
                : AppI18n.tr(
                    "Se requieren al menos 800 MB libres para descargar y extraer Debian 12",
                    "At least 800 MB free is required to download and extract Debian 12"
                );
        }
        items.add(new CheckItem(
            "storage",
            AppI18n.tr("Almacenamiento interno", "Internal Storage"),
            AppI18n.trf("%s libres / %s", "%s free / %s", formatMb(freeStorageMb), formatMb(totalStorageMb)),
            storageDetail,
            storageStatus
        ));

        // 5. Network & Debian Mirror
        Status netStatus;
        String netVal;
        String netDetail;
        if (hasNetwork && mirrorReachable) {
            netStatus = Status.PASS;
            netVal = AppI18n.tr("Conectado • Mirror LXC OK", "Connected • LXC Mirror OK");
            netDetail = AppI18n.tr("Acceso verificado a images.linuxcontainers.org", "Verified access to images.linuxcontainers.org");
        } else if (hasNetwork) {
            netStatus = Status.WARN;
            netVal = AppI18n.tr("Con red • Mirror sin respuesta", "Online • Mirror unreachable");
            netDetail = AppI18n.tr(
                "No se pudo contactar images.linuxcontainers.org (necesario solo al instalar)",
                "Could not reach images.linuxcontainers.org (only needed during installation)"
            );
        } else {
            netStatus = Status.WARN;
            netVal = AppI18n.tr("Sin conexión", "Offline");
            netDetail = AppI18n.tr(
                "Necesitarás internet para descargar Debian 12 por primera vez",
                "Internet is required to download Debian 12 for the first time"
            );
        }
        items.add(new CheckItem("network", AppI18n.tr("Red y Repositorio", "Network & Repository"), netVal, netDetail, netStatus));

        // 6. Root (Path 1)
        Status rootStatusEnum = hasRoot ? Status.PASS : Status.INFO;
        String rootVal = hasRoot
            ? AppI18n.trf("Detectado (%s)", "Detected (%s)", (suPath == null || suPath.isEmpty() ? "su" : suPath))
            : AppI18n.tr("No detectado", "Not detected");
        String rootDetail;
        if (hasRoot) {
            rootDetail = (suVersion != null && !suVersion.isEmpty())
                ? AppI18n.tr("Camino 1 (Chroot nativo) habilitado • ", "Path 1 (Native Chroot) enabled • ") + suVersion
                : AppI18n.tr("Camino 1 (Chroot nativo) habilitado", "Path 1 (Native Chroot) enabled");
        } else {
            rootDetail = AppI18n.tr(
                "Sin root usarás el Camino 2 (PRoot integrado); si usas Magisk/KernelSU concede permiso",
                "Without root you will use Path 2 (built-in PRoot); if using Magisk/KernelSU, grant permission"
            );
        }
        items.add(new CheckItem("root", AppI18n.tr("Camino 1: Acceso Root (su)", "Path 1: Root Access (su)"), rootVal, rootDetail, rootStatusEnum));

        // 7. PRoot Engine (Path 2)
        Status prootCheckStatus = prootBinariesReady ? Status.PASS : Status.FAIL;
        items.add(new CheckItem(
            "proot",
            AppI18n.tr("Camino 2: Motor PRoot", "Path 2: PRoot Engine"),
            prootBinariesReady
                ? AppI18n.tr("Integrado en APK", "Bundled in APK")
                : AppI18n.tr("No disponible", "Unavailable"),
            prootBinariesReady
                ? AppI18n.tr("Listo para instalar y ejecutar Debian 12 sin root", "Ready to install and run rootless Debian 12")
                : AppI18n.tr("Falta binario libproot.so para la arquitectura del dispositivo", "Missing libproot.so binary for this device architecture"),
            prootCheckStatus
        ));

        Report report = new Report(items);
        report.apiLevel = apiLevel;
        report.androidVersion = androidVersion != null ? androidVersion : "";
        report.primaryAbi = primaryAbi != null ? primaryAbi : "";
        report.debianArch = debArch;
        report.totalRamMb = totalRamMb;
        report.availRamMb = availRamMb;
        report.freeStorageMb = freeStorageMb;
        report.totalStorageMb = totalStorageMb;
        report.hasNetwork = hasNetwork;
        report.mirrorReachable = mirrorReachable;
        report.hasRoot = hasRoot;
        report.suPath = suPath != null ? suPath : "";
        report.suVersion = suVersion != null ? suVersion : "";
        report.prootBinariesReady = prootBinariesReady;
        return report;
    }

    public static Report runCheck(Context context, TerminalSettings settings) {
        return runCheck(context, settings, true);
    }

    public static Report runCheck(Context context, TerminalSettings settings, boolean forceRefresh) {
        String primaryAbi = (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0)
            ? Build.SUPPORTED_ABIS[0]
            : "arm64-v8a";

        long totalRamMb = 0L;
        long availRamMb = 0L;
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            totalRamMb = mi.totalMem / (1024L * 1024L);
            availRamMb = mi.availMem / (1024L * 1024L);
        }

        File filesDir = context.getFilesDir();
        StatFs stat = new StatFs(filesDir.getAbsolutePath());
        long freeStorageMb = stat.getAvailableBytes() / (1024L * 1024L);
        long totalStorageMb = stat.getTotalBytes() / (1024L * 1024L);

        boolean hasNetwork = checkNetworkAvailable(context);
        boolean mirrorReachable = false;
        if (hasNetwork) {
            long now = System.currentTimeMillis();
            if (!forceRefresh && sCachedMirrorAtMs > 0L
                    && (now - sCachedMirrorAtMs) < ChrootManager.ROOT_STATUS_CACHE_TTL_MS) {
                mirrorReachable = sCachedMirrorReachable;
            } else {
                mirrorReachable = checkMirrorReachable();
                sCachedMirrorReachable = mirrorReachable;
                sCachedMirrorAtMs = now;
            }
        }

        RootContainerManager.ContainerSpec activeRoot = settings.getActiveRootContainer();
        ChrootManager.ChrootStatus rootSt = ChrootManager.inspectStatusCached(
            activeRoot.rootfsPath,
            activeRoot.entryScriptPath,
            activeRoot.imagePath,
            forceRefresh
        );
        ProotManager.ProotStatus prootSt = ProotManager.inspectStatus(context);

        Report report = evaluateBaseChecks(
            Build.VERSION.SDK_INT,
            Build.VERSION.RELEASE,
            primaryAbi,
            totalRamMb,
            availRamMb,
            freeStorageMb,
            totalStorageMb,
            hasNetwork,
            mirrorReachable,
            rootSt.hasRoot,
            rootSt.suPath,
            rootSt.suVersion,
            prootSt.binariesAvailable,
            rootSt.rootfsExists || prootSt.rootfsExists
        );
        report.rootStatus = rootSt;
        report.prootStatus = prootSt;
        DesktopManager.DesktopStatus deskSt = DesktopManager.inspectDesktopStatus(
            context, report, activeRoot.rootfsPath);
        boolean ignoringDoze = DebianTermService.isIgnoringBatteryOptimizations(context);
        boolean notifOk = DebianTermService.areNotificationsEnabled(context);
        boolean storageGranted = ProotManager.hasSharedStorageAccess(context);
        PhantomProcessManager.Status phantomSt = PhantomProcessManager.inspect(context, rootSt);

        List<CheckItem> fullItems = new ArrayList<>(report.items);
        if (!report.hasRoot && rootSt.lastProbeError != null && !rootSt.lastProbeError.isEmpty()) {
            for (int i = 0; i < fullItems.size(); i++) {
                CheckItem it = fullItems.get(i);
                if ("root".equals(it.id)) {
                    fullItems.set(i, new CheckItem(
                        it.id,
                        it.title,
                        it.value,
                        it.detail + " • " + rootSt.lastProbeError,
                        it.status
                    ));
                    break;
                }
            }
        }
        if (deskSt.builtInX11Available) {
            fullItems.add(new CheckItem(
                "gui",
                AppI18n.tr("Modo Gráfico (Integrado)", "Graphical Mode (Built-in)"),
                AppI18n.tr("X11 Nativo (60 FPS) + VNC", "Native X11 (60 FPS) + VNC"),
                AppI18n.tr(
                    "Motor X11 nativo (Lorie) y visor VNC integrados — sin apps externas",
                    "Built-in native X11 (Lorie) engine and VNC viewer — no external apps needed"
                ),
                Status.PASS
            ));
        } else if (deskSt.termuxX11Installed) {
            fullItems.add(new CheckItem(
                "gui",
                AppI18n.tr("Modo Gráfico (Híbrido)", "Graphical Mode (Hybrid)"),
                "Termux:X11 v" + deskSt.termuxX11Version + " + VNC",
                AppI18n.tr(
                    "Visor VNC integrado y aceleración Termux:X11 detectados",
                    "Built-in VNC viewer and Termux:X11 acceleration detected"
                ),
                Status.PASS
            ));
        } else {
            fullItems.add(new CheckItem(
                "gui",
                AppI18n.tr("Modo Gráfico (Híbrido)", "Graphical Mode (Hybrid)"),
                AppI18n.tr("Visor VNC listo (Termux:X11 opcional)", "VNC viewer ready (Termux:X11 optional)"),
                AppI18n.tr(
                    "VNC integrado disponible ya; puedes descargar Termux:X11 APK para 60 FPS",
                    "Built-in VNC available now; you can download Termux:X11 APK for 60 FPS"
                ),
                Status.INFO
            ));
        }
        if (ignoringDoze && notifOk) {
            fullItems.add(new CheckItem(
                "power",
                AppI18n.tr("Segundo plano y Wake Lock", "Background & Wake Lock"),
                AppI18n.tr("Sin restricciones • Notif. OK", "Unrestricted • Notif. OK"),
                AppI18n.tr(
                    "Excluida de Doze y notificaciones activas para mantener CPU/Wi-Fi en segundo plano",
                    "Excluded from Doze with active notifications to keep CPU/Wi-Fi alive in the background"
                ),
                Status.PASS
            ));
        } else {
            fullItems.add(new CheckItem(
                "power",
                AppI18n.tr("Segundo plano y Wake Lock", "Background & Wake Lock"),
                (ignoringDoze ? AppI18n.tr("Sin Doze", "No Doze") : AppI18n.tr("Optimizada (Doze)", "Optimized (Doze)"))
                    + " • "
                    + (notifOk ? AppI18n.tr("Notif. OK", "Notif. OK") : AppI18n.tr("Notif. bloqueadas", "Notif. blocked")),
                AppI18n.tr(
                    "Para evitar cortes al apagar la pantalla, desactiva la optimización de batería y activa notificaciones.",
                    "To prevent disconnects when the screen turns off, disable battery optimization and enable notifications."
                ),
                Status.WARN
            ));
        }
        if (storageGranted) {
            fullItems.add(new CheckItem(
                "shared_storage",
                AppI18n.tr("Almacenamiento compartido (/sdcard)", "Shared Storage (/sdcard)"),
                AppI18n.tr("Concedido (PRoot + Root OK)", "Granted (PRoot + Root OK)"),
                AppI18n.tr(
                    "Acceso completo a /sdcard y ~/storage listo para Camino 1 y Camino 2",
                    "Full access to /sdcard and ~/storage ready for Path 1 and Path 2"
                ),
                Status.PASS
            ));
        } else if (report.hasRoot) {
            fullItems.add(new CheckItem(
                "shared_storage",
                AppI18n.tr("Almacenamiento compartido (/sdcard)", "Shared Storage (/sdcard)"),
                AppI18n.tr("Root OK • Sin permiso PRoot", "Root OK • No PRoot permission"),
                AppI18n.tr(
                    "Camino 1 (Root) ya monta /sdcard; usa setup-storage si quieres /sdcard en Camino 2 (Sin Root)",
                    "Path 1 (Root) already mounts /sdcard; use setup-storage if you want /sdcard in Path 2 (Rootless)"
                ),
                Status.INFO
            ));
        } else {
            fullItems.add(new CheckItem(
                "shared_storage",
                AppI18n.tr("Almacenamiento compartido (/sdcard)", "Shared Storage (/sdcard)"),
                AppI18n.tr("Pendiente (setup-storage)", "Pending (setup-storage)"),
                AppI18n.tr(
                    "Concede acceso a archivos para leer y escribir /sdcard y ~/storage en Camino 2 (Sin Root)",
                    "Grant file access to read and write /sdcard and ~/storage in Path 2 (Rootless)"
                ),
                Status.WARN
            ));
        }
        if (!phantomSt.affectedApi) {
            fullItems.add(new CheckItem(
                "phantom",
                AppI18n.tr("Procesos en segundo plano (Phantom)", "Background Processes (Phantom)"),
                phantomSt.summary,
                AppI18n.tr("Tu versión de Android no tiene Phantom Process Killer.", "Your Android version does not have Phantom Process Killer."),
                Status.PASS
            ));
        } else if (phantomSt.knownMitigated) {
            fullItems.add(new CheckItem(
                "phantom",
                "Phantom Process Killer (Android 12+)",
                phantomSt.summary,
                AppI18n.tr(
                    "Protegido contra cierres inesperados (signal 9) en sesiones largas y PRoot.",
                    "Protected against unexpected kills (signal 9) in long sessions and PRoot."
                ),
                Status.PASS
            ));
        } else {
            fullItems.add(new CheckItem(
                "phantom",
                "Phantom Process Killer (Android 12+)",
                phantomSt.summary,
                report.hasRoot
                    ? AppI18n.tr(
                        "Puede matar procesos con signal 9. Pulsa 'Corregir Phantom Killer' para desactivarlo con root.",
                        "Can kill processes with signal 9. Tap 'Fix Phantom Killer' to disable it with root."
                    )
                    : AppI18n.tr(
                        "Puede matar sesiones PRoot con signal 9. Pulsa el botón de abajo para desactivarlo en Opciones de desarrollador o ADB.",
                        "Can kill PRoot sessions with signal 9. Tap the button below to disable it in Developer Options or via ADB."
                    ),
                Status.WARN
            ));
        }
        Report fullReport = new Report(fullItems);
        fullReport.apiLevel = report.apiLevel;
        fullReport.androidVersion = report.androidVersion;
        fullReport.primaryAbi = report.primaryAbi;
        fullReport.debianArch = report.debianArch;
        fullReport.totalRamMb = report.totalRamMb;
        fullReport.availRamMb = report.availRamMb;
        fullReport.freeStorageMb = report.freeStorageMb;
        fullReport.totalStorageMb = report.totalStorageMb;
        fullReport.hasNetwork = report.hasNetwork;
        fullReport.mirrorReachable = report.mirrorReachable;
        fullReport.hasRoot = report.hasRoot;
        fullReport.suPath = report.suPath;
        fullReport.suVersion = report.suVersion;
        fullReport.prootBinariesReady = report.prootBinariesReady;
        fullReport.rootStatus = rootSt;
        fullReport.prootStatus = prootSt;
        fullReport.desktopStatus = deskSt;
        fullReport.ignoringBatteryOptimizations = ignoringDoze;
        fullReport.notificationsEnabled = notifOk;
        fullReport.sharedStorageGranted = storageGranted;
        fullReport.phantomStatus = phantomSt;
        return fullReport;
    }

    public static boolean isSupportedAbi(String abi) {
        return "arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi)
            || "x86_64".equals(abi) || "x86".equals(abi);
    }

    public static String abiToDebianArch(String abi) {
        if ("arm64-v8a".equals(abi)) return "arm64";
        if ("armeabi-v7a".equals(abi)) return "armhf";
        if ("x86_64".equals(abi)) return "amd64";
        if ("x86".equals(abi)) return "i386";
        return "arm64";
    }

    private static String formatMb(long mb) {
        if (mb >= 1024L) {
            return String.format(Locale.US, "%.1f GB", mb / 1024.0);
        }
        return mb + " MB";
    }

    @SuppressWarnings("deprecation")
    private static boolean checkNetworkAvailable(Context context) {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network active = cm.getActiveNetwork();
                if (active == null) return false;
                NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            } else {
                NetworkInfo ni = cm.getActiveNetworkInfo();
                return ni != null && ni.isConnected();
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean checkMirrorReachable() {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://images.linuxcontainers.org/meta/1.0/index-system");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("HEAD");
            conn.setConnectTimeout(3500);
            conn.setReadTimeout(3500);
            conn.setRequestProperty("User-Agent", "DebianTerm/2.0");
            int code = conn.getResponseCode();
            return code >= 200 && code < 400;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
