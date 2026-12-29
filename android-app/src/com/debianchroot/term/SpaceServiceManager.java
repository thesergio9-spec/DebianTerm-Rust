package com.debianchroot.term;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Per-space background services & autostart manager for DebianTerm Root spaces.
 * Uses the static Safe-Rust helper ({@code libdebianterm_rt.so services}) for ~15 ms live probing
 * with automatic POSIX sh fallback, and starts daemons with {@code DEBIANTERM_KEEP_ALIVE=1} so
 * session exit & orphan reaping always preserve running services.
 */
public final class SpaceServiceManager {

    public static final class ServiceMeta {
        public final String id;
        public final String title;
        public final String subtitleEs;
        public final String subtitleEn;
        public final String commPattern;

        ServiceMeta(String id, String title, String subtitleEs, String subtitleEn, String commPattern) {
            this.id = id;
            this.title = title;
            this.subtitleEs = subtitleEs;
            this.subtitleEn = subtitleEn;
            this.commPattern = commPattern;
        }

        public String getSubtitle() {
            return AppI18n.tr(subtitleEs, subtitleEn);
        }
    }

    public static final List<ServiceMeta> CATALOG = Collections.unmodifiableList(Arrays.asList(
        new ServiceMeta("sshd", "OpenSSH Server", "Acceso remoto SSH (puerto 22)", "Remote SSH access (port 22)", "sshd"),
        new ServiceMeta("tailscaled", "Tailscale VPN", "Red privada Mesh / DERP", "Mesh private VPN / DERP", "tailscaled"),
        new ServiceMeta("nginx", "Nginx", "Servidor web / proxy inverso", "Web server / reverse proxy", "nginx"),
        new ServiceMeta("mariadb", "MariaDB / MySQL", "Base de datos relacional SQL", "SQL relational database", "mariadbd"),
        new ServiceMeta("redis", "Redis", "Caché y almacén clave-valor", "In-memory key-value store", "redis-server"),
        new ServiceMeta("postgresql", "PostgreSQL", "Base de datos PostgreSQL", "PostgreSQL database server", "postgres"),
        new ServiceMeta("php-fpm", "PHP-FPM", "FastCGI Process Manager", "FastCGI Process Manager", "php-fpm"),
        new ServiceMeta("cron", "Cron", "Tareas programadas en segundo plano", "Scheduled background jobs", "cron"),
        new ServiceMeta("dockerd", "Docker", "Motor de contenedores Docker", "Docker container daemon", "dockerd")
    ));

    private static final Map<String, ServiceMeta> CATALOG_BY_ID = new LinkedHashMap<>();
    static {
        for (ServiceMeta m : CATALOG) {
            CATALOG_BY_ID.put(m.id, m);
        }
    }

    public static final class ServiceStatus {
        public final String id;
        public final String title;
        public final String subtitle;
        public final boolean installed;
        public final boolean running;
        public final int mainPid;
        public final int procCount;
        public final long rssKb;
        public final boolean autostart;

        public ServiceStatus(
            String id,
            String title,
            String subtitle,
            boolean installed,
            boolean running,
            int mainPid,
            int procCount,
            long rssKb,
            boolean autostart
        ) {
            this.id = id;
            this.title = title;
            this.subtitle = subtitle;
            this.installed = installed;
            this.running = running;
            this.mainPid = Math.max(0, mainPid);
            this.procCount = Math.max(0, procCount);
            this.rssKb = Math.max(0L, rssKb);
            this.autostart = autostart;
        }
    }

    public static final class ServiceScanResult {
        public final List<ServiceStatus> services = new ArrayList<>();
        public final List<String> customScripts = new ArrayList<>();
        public int installedCount;
        public int runningCount;
        public long totalRssKb;
        public boolean usedNativeRuntime;
    }

    private SpaceServiceManager() {}

    public static boolean isKnownServiceId(String id) {
        return id != null && CATALOG_BY_ID.containsKey(id.trim().toLowerCase(Locale.US));
    }

    public static String serializeAutostartSet(Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        Set<String> seen = new HashSet<>();
        for (String raw : ids) {
            if (raw == null) continue;
            String id = raw.trim().toLowerCase(Locale.US);
            if (CATALOG_BY_ID.containsKey(id) && seen.add(id)) {
                if (sb.length() > 0) sb.append(',');
                sb.append(id);
            }
        }
        return sb.toString();
    }

    public static Set<String> deserializeAutostartSet(String raw) {
        Set<String> out = new HashSet<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        for (String tok : raw.split("[,\\s]+")) {
            String id = tok.trim().toLowerCase(Locale.US);
            if (CATALOG_BY_ID.containsKey(id)) {
                out.add(id);
            }
        }
        return out;
    }

    public static ServiceScanResult parseServicesOutput(String stdout, Set<String> autostartIds, boolean usedNative) {
        ServiceScanResult res = new ServiceScanResult();
        res.usedNativeRuntime = usedNative;
        Set<String> auto = autostartIds != null ? autostartIds : Collections.emptySet();
        if (stdout == null || stdout.isEmpty()) {
            return res;
        }
        Map<String, ServiceStatus> byId = new LinkedHashMap<>();
        for (String raw : stdout.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("SVC=")) {
                String[] parts = line.substring("SVC=".length()).split("\\|", -1);
                if (parts.length >= 6) {
                    String id = parts[0].trim().toLowerCase(Locale.US);
                    ServiceMeta meta = CATALOG_BY_ID.get(id);
                    if (meta == null) continue;
                    boolean installed = "1".equals(parts[1].trim());
                    boolean running = "1".equals(parts[2].trim());
                    int pid = parseIntSafe(parts[3], 0);
                    int pcnt = parseIntSafe(parts[4], 0);
                    long rss = parseLongSafe(parts[5], 0L);
                    ServiceStatus st = new ServiceStatus(
                        id, meta.title, meta.getSubtitle(),
                        installed, running, pid, pcnt, rss, auto.contains(id)
                    );
                    byId.put(id, st);
                    if (installed) res.installedCount++;
                    if (running) {
                        res.runningCount++;
                        res.totalRssKb += rss;
                    }
                }
            } else if (line.startsWith("CUSTOM_SVC=")) {
                String[] parts = line.substring("CUSTOM_SVC=".length()).split("\\|", 2);
                if (parts.length >= 1 && !parts[0].trim().isEmpty()) {
                    res.customScripts.add(parts[0].trim());
                }
            }
        }
        // Order: running first, then installed, then others
        for (ServiceMeta m : CATALOG) {
            ServiceStatus st = byId.get(m.id);
            if (st != null && st.running) res.services.add(st);
        }
        for (ServiceMeta m : CATALOG) {
            ServiceStatus st = byId.get(m.id);
            if (st != null && !st.running && st.installed) res.services.add(st);
        }
        for (ServiceMeta m : CATALOG) {
            ServiceStatus st = byId.get(m.id);
            if (st != null && !st.installed) res.services.add(st);
        }
        return res;
    }

    public static ServiceScanResult inspectServices(String chrootPath, String sessionDir, Set<String> autostartIds) {
        String cleanRoot = SpaceBindMount.normalizePath(chrootPath);
        if (cleanRoot.isEmpty()) cleanRoot = TerminalSettings.DEFAULT_CHROOT_PATH;
        String suBin = ChrootManager.resolveWorkingSuPath();
        String rt = ChrootManager.getRuntimeHelperPath();
        if (!rt.isEmpty()) {
            StringBuilder cmd = new StringBuilder();
            cmd.append(ChrootManager.shellQuote(rt))
                .append(" services --chroot ").append(ChrootManager.shellQuote(cleanRoot));
            if (sessionDir != null && !sessionDir.trim().isEmpty()) {
                cmd.append(" --session-dir ").append(ChrootManager.shellQuote(sessionDir.trim()));
            }
            ChrootManager.ExecResult r = ChrootManager.execWithBinary(suBin, true, cmd.toString(), 12);
            if (r.isOk() && r.stdout.contains("TOTAL_SERVICES=")) {
                return parseServicesOutput(r.stdout, autostartIds, true);
            }
        }
        // POSIX sh fallback
        String fallback = buildPosixInspectServicesCommand(cleanRoot);
        ChrootManager.ExecResult r = ChrootManager.execWithBinary(suBin, true, fallback, 15);
        return parseServicesOutput(r.stdout, autostartIds, false);
    }

    public static String buildPosixInspectServicesCommand(String chrootPath) {
        String qRoot = ChrootManager.shellQuote(SpaceBindMount.normalizePath(chrootPath));
        return "C=" + qRoot + "\n" +
            "_cr=$(cd \"$C\" 2>/dev/null && pwd -P 2>/dev/null || printf '%s' \"$C\")\n" +
            "_ls=$(ls -ld /proc/[0-9]*/root 2>/dev/null | sed -n 's|.* /proc/\\([0-9][0-9]*\\)/root -> \\(.*\\)|\\1 \\2|p' || true)\n" +
            "_cpids=$(printf '%s\\n' \"$_ls\" | while IFS=' ' read -r _p _r; do case \"$_r\" in \"$C\"|\"$C\"/*|\"$_cr\"|\"$_cr\"/*) printf '%s ' \"$_p\" ;; esac; done)\n" +
            "_emit() {\n" +
            "  _id=\"$1\"; _pat=\"$2\"; _inst=\"$3\"\n" +
            "  _cnt=0; _mpid=0; _rss=0\n" +
            "  for _pid in $_cpids; do\n" +
            "    _cm=$(cat \"/proc/$_pid/comm\" 2>/dev/null || true)\n" +
            "    case \"$_cm\" in\n" +
            "      $_pat)\n" +
            "        _cnt=$((_cnt + 1))\n" +
            "        [ \"$_mpid\" -eq 0 ] && _mpid=$_pid\n" +
            "        _k=$(awk '/^VmRSS:/{print $2; exit}' \"/proc/$_pid/status\" 2>/dev/null || printf '0')\n" +
            "        _rss=$((_rss + ${_k:-0}))\n" +
            "        ;;\n" +
            "    esac\n" +
            "  done\n" +
            "  _run=0; [ \"$_cnt\" -gt 0 ] && _run=1 && _inst=1\n" +
            "  printf 'SVC=%s|%s|%s|%s|%s|%s\\n' \"$_id\" \"$_inst\" \"$_run\" \"$_mpid\" \"$_cnt\" \"$_rss\"\n" +
            "}\n" +
            "_b() { [ -x \"$C/$1\" ] && printf '1' || printf '0'; }\n" +
            "_emit sshd 'sshd' $([ -x \"$C/usr/sbin/sshd\" ] || [ -x \"$C/sbin/sshd\" ] && echo 1 || echo 0)\n" +
            "_emit tailscaled 'tailscaled' $([ -x \"$C/usr/sbin/tailscaled\" ] || [ -x \"$C/usr/bin/tailscaled\" ] && echo 1 || echo 0)\n" +
            "_emit nginx 'nginx' $([ -x \"$C/usr/sbin/nginx\" ] || [ -x \"$C/sbin/nginx\" ] && echo 1 || echo 0)\n" +
            "_emit mariadb 'mariadbd|mysqld' $([ -x \"$C/usr/sbin/mariadbd\" ] || [ -x \"$C/usr/sbin/mysqld\" ] && echo 1 || echo 0)\n" +
            "_emit redis 'redis-server' $([ -x \"$C/usr/bin/redis-server\" ] || [ -x \"$C/usr/sbin/redis-server\" ] && echo 1 || echo 0)\n" +
            "_emit postgresql 'postgres' $([ -x \"$C/usr/bin/postgres\" ] || ls \"$C\"/usr/lib/postgresql/*/bin/postgres >/dev/null 2>&1 && echo 1 || echo 0)\n" +
            "_emit php-fpm 'php-fpm*' $(ls \"$C\"/usr/sbin/php-fpm* \"$C\"/usr/bin/php-fpm* >/dev/null 2>&1 && echo 1 || echo 0)\n" +
            "_emit cron 'cron|crond' $([ -x \"$C/usr/sbin/cron\" ] || [ -x \"$C/usr/sbin/crond\" ] || [ -x \"$C/sbin/crond\" ] && echo 1 || echo 0)\n" +
            "_emit dockerd 'dockerd' $([ -x \"$C/usr/bin/dockerd\" ] || [ -x \"$C/usr/sbin/dockerd\" ] && echo 1 || echo 0)\n" +
            "echo 'TOTAL_SERVICES=0|0|0'\n";
    }

    public static String buildStartServiceCommand(String chrootPath, String rawServiceId) {
        String id = rawServiceId != null ? rawServiceId.trim().toLowerCase(Locale.US) : "";
        if (!CATALOG_BY_ID.containsKey(id)) {
            throw new IllegalArgumentException("Unknown service id: " + rawServiceId);
        }
        String cleanRoot = SpaceBindMount.normalizePath(chrootPath);
        String qRoot = ChrootManager.shellQuote(cleanRoot);
        String inner;
        switch (id) {
            case "sshd":
                inner = "mkdir -p /run/sshd /var/run/sshd 2>/dev/null || true; " +
                    "[ -f /etc/ssh/ssh_host_ed25519_key ] || ssh-keygen -A >/dev/null 2>&1 || true; " +
                    "service ssh start 2>/dev/null || service sshd start 2>/dev/null || /etc/init.d/ssh start 2>/dev/null || rc-service sshd start 2>/dev/null || /usr/sbin/sshd";
                break;
            case "tailscaled":
                inner = "mkdir -p /var/lib/tailscale /run/tailscale /var/run/tailscale 2>/dev/null || true; " +
                    "if ! pgrep -x tailscaled >/dev/null 2>&1; then " +
                    "  nohup /usr/sbin/tailscaled --state=/var/lib/tailscale/tailscaled.state --socket=/run/tailscale/tailscaled.sock >/tmp/tailscaled.log 2>&1 </dev/null & " +
                    "fi";
                break;
            case "nginx":
                inner = "mkdir -p /run/nginx /var/log/nginx 2>/dev/null || true; " +
                    "service nginx start 2>/dev/null || /etc/init.d/nginx start 2>/dev/null || rc-service nginx start 2>/dev/null || /usr/sbin/nginx";
                break;
            case "mariadb":
                inner = "mkdir -p /run/mysqld 2>/dev/null || true; chown mysql:mysql /run/mysqld 2>/dev/null || true; " +
                    "service mariadb start 2>/dev/null || service mysql start 2>/dev/null || /etc/init.d/mariadb start 2>/dev/null || rc-service mariadb start 2>/dev/null || nohup /usr/bin/mariadbd-safe >/tmp/mariadb.log 2>&1 </dev/null &";
                break;
            case "redis":
                inner = "mkdir -p /run/redis 2>/dev/null || true; " +
                    "service redis-server start 2>/dev/null || /etc/init.d/redis-server start 2>/dev/null || rc-service redis start 2>/dev/null || /usr/bin/redis-server --daemonize yes";
                break;
            case "postgresql":
                inner = "service postgresql start 2>/dev/null || /etc/init.d/postgresql start 2>/dev/null || rc-service postgresql start 2>/dev/null || true";
                break;
            case "php-fpm":
                inner = "mkdir -p /run/php 2>/dev/null || true; " +
                    "_s=$(ls /etc/init.d/php*-fpm 2>/dev/null | head -n 1); " +
                    "if [ -n \"$_s\" ]; then \"$_s\" start; else _b=$(ls /usr/sbin/php-fpm* /usr/bin/php-fpm* 2>/dev/null | head -n 1); [ -n \"$_b\" ] && \"$_b\" -D; fi";
                break;
            case "cron":
                inner = "service cron start 2>/dev/null || /etc/init.d/cron start 2>/dev/null || rc-service crond start 2>/dev/null || /usr/sbin/cron 2>/dev/null || /usr/sbin/crond";
                break;
            case "dockerd":
                inner = "service docker start 2>/dev/null || /etc/init.d/docker start 2>/dev/null || nohup /usr/bin/dockerd >/tmp/dockerd.log 2>&1 </dev/null &";
                break;
            default:
                throw new IllegalArgumentException("Unhandled service id: " + id);
        }
        return ChrootManager.buildEnsureRootMountsSnippet(cleanRoot) +
            "CH=" + qRoot + "\n" +
            "_GSH='/bin/sh'; [ -x \"$CH/bin/bash\" ] && _GSH='/bin/bash'\n" +
            "env -i HOME=/root USER=root LOGNAME=root LANG=C.UTF-8 TMPDIR=/tmp DEBIANTERM_KEEP_ALIVE=1 " +
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin " +
            "chroot \"$CH\" \"$_GSH\" -c " + ChrootManager.shellQuote(inner) + "\n";
    }

    public static String buildStopServiceCommand(String chrootPath, String rawServiceId, int knownPid) {
        String id = rawServiceId != null ? rawServiceId.trim().toLowerCase(Locale.US) : "";
        if (!CATALOG_BY_ID.containsKey(id)) {
            throw new IllegalArgumentException("Unknown service id: " + rawServiceId);
        }
        String cleanRoot = SpaceBindMount.normalizePath(chrootPath);
        String qRoot = ChrootManager.shellQuote(cleanRoot);
        String inner;
        switch (id) {
            case "sshd":
                inner = "service ssh stop 2>/dev/null || service sshd stop 2>/dev/null || /etc/init.d/ssh stop 2>/dev/null || rc-service sshd stop 2>/dev/null || true";
                break;
            case "nginx":
                inner = "service nginx stop 2>/dev/null || /etc/init.d/nginx stop 2>/dev/null || /usr/sbin/nginx -s quit 2>/dev/null || true";
                break;
            case "mariadb":
                inner = "service mariadb stop 2>/dev/null || service mysql stop 2>/dev/null || /etc/init.d/mariadb stop 2>/dev/null || true";
                break;
            case "redis":
                inner = "service redis-server stop 2>/dev/null || /etc/init.d/redis-server stop 2>/dev/null || redis-cli shutdown nosave 2>/dev/null || true";
                break;
            case "postgresql":
                inner = "service postgresql stop 2>/dev/null || /etc/init.d/postgresql stop 2>/dev/null || true";
                break;
            case "php-fpm":
                inner = "_s=$(ls /etc/init.d/php*-fpm 2>/dev/null | head -n 1); [ -n \"$_s\" ] && \"$_s\" stop 2>/dev/null || true";
                break;
            case "cron":
                inner = "service cron stop 2>/dev/null || /etc/init.d/cron stop 2>/dev/null || rc-service crond stop 2>/dev/null || true";
                break;
            case "dockerd":
                inner = "service docker stop 2>/dev/null || /etc/init.d/docker stop 2>/dev/null || true";
                break;
            default:
                inner = "true";
                break;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("CH=").append(qRoot).append('\n');
        sb.append("_GSH='/bin/sh'; [ -x \"$CH/bin/bash\" ] && _GSH='/bin/bash'\n");
        sb.append("if grep -Fq \" $CH/proc \" /proc/mounts 2>/dev/null; then\n");
        sb.append("  env -i HOME=/root USER=root PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin ")
            .append("chroot \"$CH\" \"$_GSH\" -c ").append(ChrootManager.shellQuote(inner)).append(" >/dev/null 2>&1 || true\n");
        sb.append("fi\n");
        if (knownPid > 1) {
            String rt = ChrootManager.getRuntimeHelperPath();
            if (!rt.isEmpty()) {
                sb.append("if [ -d '/proc/").append(knownPid).append("' ] && [ -x ").append(ChrootManager.shellQuote(rt)).append(" ]; then\n");
                sb.append("  ").append(ChrootManager.shellQuote(rt))
                    .append(" kill --chroot ").append(qRoot).append(" --pid ").append(knownPid).append(" >/dev/null 2>&1 || true\n");
                sb.append("fi\n");
            } else {
                sb.append("if [ -d '/proc/").append(knownPid).append("' ]; then\n");
                sb.append("  _r=$(readlink '/proc/").append(knownPid).append("/root' 2>/dev/null || true)\n");
                sb.append("  case \"$_r\" in \"$CH\"|\"$CH\"/*) kill -TERM ").append(knownPid).append(" 2>/dev/null || true ;; esac\n");
                sb.append("fi\n");
            }
        }
        sb.append("echo 'STOPPED=").append(id).append("'\n");
        return sb.toString();
    }

    public static ChrootManager.ExecResult startService(String chrootPath, String serviceId) {
        String suBin = ChrootManager.resolveWorkingSuPath();
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(
            suBin, true, buildStartServiceCommand(chrootPath, serviceId), 20);
        ChrootManager.invalidateStatusCache();
        return res;
    }

    public static ChrootManager.ExecResult stopService(String chrootPath, String serviceId, int knownPid) {
        String suBin = ChrootManager.resolveWorkingSuPath();
        ChrootManager.ExecResult res = ChrootManager.execWithBinary(
            suBin, true, buildStopServiceCommand(chrootPath, serviceId, knownPid), 15);
        ChrootManager.invalidateStatusCache();
        return res;
    }

    /**
     * Asynchronously starts any configured autostart services that are not already running.
     */
    public static void triggerAutostartServicesAsync(
        final String chrootPath,
        final String sessionDir,
        final Set<String> autostartIds
    ) {
        if (autostartIds == null || autostartIds.isEmpty()) return;
        final Set<String> targetIds = new HashSet<>(autostartIds);
        Thread t = new Thread(() -> {
            try {
                ServiceScanResult scan = inspectServices(chrootPath, sessionDir, targetIds);
                for (ServiceStatus st : scan.services) {
                    if (st.installed && !st.running && targetIds.contains(st.id)) {
                        startService(chrootPath, st.id);
                    }
                }
            } catch (Throwable ignored) {
            }
        }, "DebianTerm-SpaceAutostart");
        t.setDaemon(true);
        t.start();
    }

    private static int parseIntSafe(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private static long parseLongSafe(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (Exception e) {
            return def;
        }
    }
}
