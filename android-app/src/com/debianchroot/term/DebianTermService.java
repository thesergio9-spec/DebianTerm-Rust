package com.debianchroot.term;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Foreground service hosting terminal sessions across Activity lifecycle changes.
 */
public final class DebianTermService extends Service {

    private static final String CHANNEL_ID = "debianterm_sessions";
    private static final int NOTIFICATION_ID = 1001;

    public static final String ACTION_STOP_ALL = "com.debianchroot.term.ACTION_STOP_ALL";
    public static final String ACTION_TOGGLE_WAKELOCK = "com.debianchroot.term.ACTION_TOGGLE_WAKELOCK";
    public static final String ACTION_ACQUIRE_WAKELOCK = "com.debianchroot.term.ACTION_ACQUIRE_WAKELOCK";
    public static final String ACTION_RELEASE_WAKELOCK = "com.debianchroot.term.ACTION_RELEASE_WAKELOCK";
    public static final String ACTION_RUN_BOOT_TASKS = "com.debianchroot.term.ACTION_RUN_BOOT_TASKS";

    private static final int DEFAULT_TRANSCRIPT_ROWS = 10000;
    private static final long GRACEFUL_EXIT_TIMEOUT_MS = 1500L;

    public enum SessionKind {
        DEBIAN_ROOT,
        DEBIAN_PROOT,
        ANDROID_ROOT,
        ANDROID_SHELL,
        DESKTOP_VNC,
        DESKTOP_X11,
        COMMAND
    }

    public final class LocalBinder extends Binder {
        public DebianTermService getService() {
            return DebianTermService.this;
        }
    }

    public interface ServiceEventListener {
        void onServiceStopAllRequested();
        void onWakeLockStateChanged(boolean held);
    }

    private final IBinder mBinder = new LocalBinder();
    private final List<TerminalSession> mSessions = new ArrayList<>();
    private final Map<TerminalSession, String> mSessionNames = new HashMap<>();
    private final Map<TerminalSession, SessionKind> mSessionKinds = new HashMap<>();
    private final Map<TerminalSession, Boolean> mSessionIsRoot = new HashMap<>();
    private final Map<TerminalSession, String> mSessionSpaceKeys = new HashMap<>();
    private PowerManager.WakeLock mWakeLock;
    private WifiManager.WifiLock mWifiLock;
    private boolean mClientVisible = false;
    private boolean mIsForeground = false;
    private ServiceEventListener mEventListener;
    private final android.os.Handler mMainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final ExecutorService mBootExecutor = Executors.newSingleThreadExecutor();

    public static boolean isIgnoringBatteryOptimizations(Context context) {
        if (context == null) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    public static boolean areNotificationsEnabled(Context context) {
        if (context == null) return false;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            return nm.areNotificationsEnabled();
        }
        return true;
    }

    /**
     * Returns the lowest positive session index (1, 2, 3...) not currently used
     * by an active session name sharing {@code prefix}.
     */
    public static int nextAvailableSessionNumber(Collection<String> existingNames, String prefix) {
        if (existingNames == null || existingNames.isEmpty() || prefix == null) {
            return 1;
        }
        Set<Integer> used = new HashSet<>();
        for (String name : existingNames) {
            if (name == null || !name.startsWith(prefix)) continue;
            String suffix = name.substring(prefix.length()).trim();
            if (suffix.isEmpty()) continue;
            try {
                int n = Integer.parseInt(suffix);
                if (n >= 1) {
                    used.add(n);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        int candidate = 1;
        while (used.contains(candidate)) {
            candidate++;
        }
        return candidate;
    }

    private String allocateSessionName(String prefix) {
        pruneCleanlyFinishedSessions();
        return prefix + nextAvailableSessionNumber(mSessionNames.values(), prefix);
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(AppI18n.wrapContext(newBase));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_STOP_ALL.equals(action)) {
                if (!mIsForeground) {
                    startForeground(NOTIFICATION_ID, buildNotification());
                    mIsForeground = true;
                }
                stopAllSessionsAndSelf();
                return START_NOT_STICKY;
            } else if (ACTION_ACQUIRE_WAKELOCK.equals(action)) {
                new TerminalSettings(this).setAutoWakeLockEnabled(true);
                if (!mSessions.isEmpty()) {
                    setWakeLockEnabled(true, false);
                }
            } else if (ACTION_RELEASE_WAKELOCK.equals(action)) {
                new TerminalSettings(this).setAutoWakeLockEnabled(false);
                if (!mSessions.isEmpty()) {
                    setWakeLockEnabled(false, false);
                }
            } else if (ACTION_TOGGLE_WAKELOCK.equals(action)) {
                boolean willEnable = !isWakeLockHeld();
                new TerminalSettings(this).setAutoWakeLockEnabled(willEnable);
                if (!mSessions.isEmpty()) {
                    setWakeLockEnabled(willEnable, false);
                }
            } else if (ACTION_RUN_BOOT_TASKS.equals(action)) {
                if (!mIsForeground) {
                    startForeground(NOTIFICATION_ID, buildNotification());
                    mIsForeground = true;
                }
                handleBootTasksAsync();
                return START_NOT_STICKY;
            }
        }
        if (mSessions.isEmpty()) {
            if (!mIsForeground) {
                startForeground(NOTIFICATION_ID, buildNotification());
                mIsForeground = true;
            }
            stopForegroundAndSelfIfEmpty();
        } else if (!mIsForeground) {
            startForeground(NOTIFICATION_ID, buildNotification());
            mIsForeground = true;
        } else {
            updateNotification();
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return mBinder;
    }

    @Override
    public void onDestroy() {
        mBootExecutor.shutdownNow();
        releaseWakeLock();
        List<TerminalSession> closing = new ArrayList<>(mSessions);
        List<Integer> rootPids = new ArrayList<>();
        for (TerminalSession s : closing) {
            SessionKind k = mSessionKinds.get(s);
            boolean wasRoot = Boolean.TRUE.equals(mSessionIsRoot.get(s));
            int pid = s.getPid();
            s.finishGracefully(500L);
            if (isRootBackedSession(k, wasRoot) && pid > 1 && (s.wasSignalPermissionDenied() || s.isRunning())) {
                rootPids.add(pid);
            }
        }
        if (!rootPids.isEmpty()) {
            ChrootManager.terminateRootSessionPidsAsync(rootPids, 500L);
        }
        mSessions.clear();
        mSessionNames.clear();
        mSessionKinds.clear();
        mSessionIsRoot.clear();
        mSessionSpaceKeys.clear();
        mIsForeground = false;
        super.onDestroy();
    }

    public void setEventListener(ServiceEventListener listener) {
        mEventListener = listener;
    }

    public void setClientVisible(boolean visible) {
        mClientVisible = visible;
        if (!visible) {
            pruneCleanlyFinishedSessions();
            if (mSessions.isEmpty()) {
                stopForegroundAndSelfIfEmpty();
            }
        }
    }

    public List<TerminalSession> getSessions() {
        return mSessions;
    }

    public boolean hasSession(TerminalSession session) {
        return session != null && mSessions.contains(session);
    }

    public int getRunningSessionCount() {
        int count = 0;
        for (TerminalSession s : mSessions) {
            if (s.isRunning()) {
                count++;
            }
        }
        return count;
    }

    public TerminalSession findRunningSession(SessionKind kind) {
        if (kind == null) return null;
        for (int i = mSessions.size() - 1; i >= 0; i--) {
            TerminalSession s = mSessions.get(i);
            if (kind == mSessionKinds.get(s) && s.isRunning()) {
                return s;
            }
        }
        return null;
    }

    public String getSessionSpaceKey(TerminalSession session) {
        return session != null ? mSessionSpaceKeys.get(session) : null;
    }

    public TerminalSession findRunningSessionForSpace(String spaceKey) {
        if (spaceKey == null || spaceKey.isEmpty()) return null;
        for (int i = mSessions.size() - 1; i >= 0; i--) {
            TerminalSession s = mSessions.get(i);
            if (spaceKey.equals(mSessionSpaceKeys.get(s)) && s.isRunning()) {
                return s;
            }
        }
        return null;
    }

    public List<TerminalSession> findRunningSessionsForSpace(String spaceKey) {
        List<TerminalSession> out = new ArrayList<>();
        if (spaceKey == null || spaceKey.isEmpty()) return out;
        for (TerminalSession s : mSessions) {
            if (spaceKey.equals(mSessionSpaceKeys.get(s)) && s.isRunning()) {
                out.add(s);
            }
        }
        return out;
    }

    public SessionKind getSessionKind(TerminalSession session) {
        return session != null ? mSessionKinds.get(session) : null;
    }

    public static boolean isInteractiveShellKind(SessionKind kind) {
        return kind == SessionKind.DEBIAN_ROOT
            || kind == SessionKind.DEBIAN_PROOT
            || kind == SessionKind.ANDROID_ROOT
            || kind == SessionKind.ANDROID_SHELL;
    }

    public static boolean shouldExitAppAfterSessionClosed(SessionKind closedKind, int remainingSessionsCount) {
        return remainingSessionsCount <= 0 && isInteractiveShellKind(closedKind);
    }

    public int pruneCleanlyFinishedSessions() {
        int removed = 0;
        Iterator<TerminalSession> it = mSessions.iterator();
        while (it.hasNext()) {
            TerminalSession s = it.next();
            if (!s.isRunning() && s.getExitStatus() == 0) {
                it.remove();
                mSessionNames.remove(s);
                mSessionKinds.remove(s);
                mSessionIsRoot.remove(s);
                mSessionSpaceKeys.remove(s);
                removed++;
            }
        }
        if (removed > 0) {
            refreshForegroundState();
        }
        return removed;
    }

    public int pruneFinishedSessions(SessionKind kind) {
        int removed = 0;
        Iterator<TerminalSession> it = mSessions.iterator();
        while (it.hasNext()) {
            TerminalSession s = it.next();
            if (!s.isRunning() && (kind == null || kind == mSessionKinds.get(s))) {
                it.remove();
                mSessionNames.remove(s);
                mSessionKinds.remove(s);
                mSessionIsRoot.remove(s);
                mSessionSpaceKeys.remove(s);
                removed++;
            }
        }
        if (removed > 0) {
            refreshForegroundState();
        }
        return removed;
    }

    public void onSessionStateChanged() {
        refreshForegroundState();
    }

    public String getSessionDisplayName(TerminalSession session) {
        if (session == null) return AppI18n.tr("Sesión", "Session");
        String custom = mSessionNames.get(session);
        if (custom != null && !custom.isEmpty()) return custom;
        String title = session.getTitle();
        if (title != null && !title.trim().isEmpty()) return title.trim();
        return "Terminal";
    }

    public void renameSession(TerminalSession session, String newName) {
        if (session != null && newName != null && !newName.trim().isEmpty()) {
            mSessionNames.put(session, newName.trim());
            session.mSessionName = newName.trim();
            updateNotification();
        }
    }

    public TerminalSession createDebianSession(String chrootPath, String scriptPath, TerminalSessionClient client) {
        String rootLabel = DebianUpgradeManager.shortDisplayName(ChrootManager.getCachedDebianPrettyName()) + " (Root) #";
        String sKey = SpaceBindMount.spaceKey(true, RootContainerManager.DEFAULT_LEGACY_ID);
        return createDebianSessionWithLabel(chrootPath, scriptPath, rootLabel, sKey, client);
    }

    public TerminalSession createRootContainerSession(
        RootContainerManager.ContainerSpec spec,
        TerminalSessionClient client
    ) {
        TerminalSettings settings = new TerminalSettings(this);
        if (spec == null || spec.isDefaultLegacy) {
            String cp = (spec != null) ? spec.rootfsPath : settings.getChrootPath();
            String sp = (spec != null) ? spec.entryScriptPath : settings.getEntryScriptPath();
            String sKey = SpaceBindMount.spaceKey(true, RootContainerManager.DEFAULT_LEGACY_ID);
            ChrootManager.upgradeGeneratedEntryScriptIfOutdatedAsync(cp, sp, settings.getSpaceBindMounts(sKey));
            SpaceServiceManager.triggerAutostartServicesAsync(
                cp, "/data/local/debian".equals(cp) ? "/dev/chroot_sessions" : "", settings.getSpaceAutostartServices(sKey));
            return createDebianSession(cp, sp, client);
        }
        String sKey = SpaceBindMount.spaceKey(true, spec.id);
        RootContainerManager.upgradeManagedContainerScriptIfOutdatedAsync(spec, settings.getSpaceBindMounts(sKey));
        SpaceServiceManager.triggerAutostartServicesAsync(
            spec.rootfsPath, "/dev/chroot_sessions/dt_" + spec.id, settings.getSpaceAutostartServices(sKey));
        String tag = spec.isImageContainer() ? "IMG" : "Root";
        String label = spec.name + " (" + tag + ") #";
        return createDebianSessionWithLabel(spec.rootfsPath, spec.entryScriptPath, label, sKey, client);
    }

    private TerminalSession createDebianSessionWithLabel(
        String chrootPath,
        String scriptPath,
        String labelPrefix,
        String spaceKey,
        TerminalSessionClient client
    ) {
        String suBin = ChrootManager.resolveWorkingSuPath();
        String qScript = ChrootManager.shellQuote(scriptPath);
        String qChroot = ChrootManager.shellQuote(chrootPath);
        String rtPath = ChrootManager.getRuntimeHelperPath();
        String rtExport = "export DEBIANTERM_KEEP_MOUNTED=1; "
            + (!rtPath.isEmpty() ? ("export DEBIANTERM_RT=" + ChrootManager.shellQuote(rtPath) + "; ") : "");

        // Se ejecuta directamente dentro de root (su) para no ser bloqueado por SELinux untrusted_app
        String missingScriptMsg = AppI18n.tr(
            "Aviso: script no encontrado en " + scriptPath + ", arrancando Debian directamente...",
            "Warning: script not found at " + scriptPath + ", starting Debian directly..."
        );
        String missingChrootMsg = AppI18n.tr(
            "Chroot Debian no encontrado en " + chrootPath + ". Usa el panel Contenedores/Chroot para instalarlo.",
            "Debian chroot not found at " + chrootPath + ". Use the Containers/Chroot panel to install it."
        );
        String rootCmd =
            rtExport +
            "if [ -x " + qScript + " ]; then " +
            "  exec " + qScript + "; " +
            "elif [ -x " + qChroot + "/bin/bash ] || [ -x " + qChroot + "/usr/bin/bash ]; then " +
            "  echo " + ChrootManager.shellQuote(missingScriptMsg) + "; " +
            "  exec chroot " + qChroot + " /bin/bash -l; " +
            "elif [ -x " + qChroot + "/bin/ash ] || [ -L " + qChroot + "/bin/ash ]; then " +
            "  echo " + ChrootManager.shellQuote(missingScriptMsg) + "; " +
            "  exec chroot " + qChroot + " /bin/ash -l; " +
            "elif [ -x " + qChroot + "/bin/sh ] || [ -L " + qChroot + "/bin/sh ]; then " +
            "  echo " + ChrootManager.shellQuote(missingScriptMsg) + "; " +
            "  exec chroot " + qChroot + " /bin/sh -l; " +
            "else " +
            "  echo " + ChrootManager.shellQuote(missingChrootMsg) + "; " +
            "  exec /system/bin/sh; " +
            "fi";

        String shCmd = ChrootManager.buildSuShellCommand(suBin, true, rootCmd);
        return markSpaceKey(
            markRoot(
                createRawSession("/system/bin/sh", shCmd, allocateSessionName(labelPrefix), SessionKind.DEBIAN_ROOT, client),
                true
            ),
            spaceKey
        );
    }

    public TerminalSession createProotDebianSession(TerminalSessionClient client) {
        return createProotSpaceSession(ProotSpaceManager.ProotSpaceSpec.createDefaultLegacy(), client);
    }

    public TerminalSession createProotSpaceSession(
        ProotSpaceManager.ProotSpaceSpec spec,
        TerminalSessionClient client
    ) {
        ProotSpaceManager.ProotSpaceSpec eff = (spec != null)
            ? spec
            : ProotSpaceManager.ProotSpaceSpec.createDefaultLegacy();
        java.io.File rootfs = eff.getRootfsDir(this);
        java.io.File script = eff.getLauncherScript(this);
        if (!ProotManager.isRootfsInstalled(rootfs)) {
            String missingProotMsg = AppI18n.tr(
                "Espacio PRoot no encontrado en " + rootfs.getAbsolutePath() + ". Vuelve al panel de inicio para instalarlo.",
                "PRoot space not found at " + rootfs.getAbsolutePath() + ". Return to the Home panel to install it."
            );
            String msgCmd = "echo " + ChrootManager.shellQuote(missingProotMsg) + "; exec /system/bin/sh";
            return createRawSession("/system/bin/sh", msgCmd,
                allocateSessionName(eff.name + " (PRoot) #"), SessionKind.DEBIAN_PROOT, client);
        }
        String prootLabel;
        if (eff.isDefaultLegacy) {
            String prootShort = DebianUpgradeManager.shortDisplayName(
                DebianUpgradeManager.inspectProotState(rootfs, 0L).prettyName);
            prootLabel = prootShort + " (PRoot) #";
        } else {
            prootLabel = eff.name + " (PRoot) #";
        }
        try {
            TerminalSettings ts = new TerminalSettings(this);
            boolean noSeccomp = ts.isProotDisableSeccomp();
            java.util.List<SpaceBindMount> customMounts = ts.getSpaceBindMounts(SpaceBindMount.spaceKey(false, eff.id));
            script = ProotManager.installLauncherScript(this, rootfs, script, noSeccomp, customMounts);
            ProotManager.ensureStorageLinksIfMissing(rootfs);
        } catch (java.io.IOException e) {
            String errCmd = "echo " + ChrootManager.shellQuote(
                AppI18n.tr("Error preparando script PRoot: ", "Error preparing PRoot script: ") + e.getMessage())
                + "; exec /system/bin/sh";
            return createRawSession("/system/bin/sh", errCmd, allocateSessionName(prootLabel), SessionKind.DEBIAN_PROOT, client);
        }
        String spaceKey = SpaceBindMount.spaceKey(false, eff.isDefaultLegacy ? ProotSpaceManager.DEFAULT_LEGACY_ID : eff.id);
        String shCmd = "exec " + ChrootManager.shellQuote(script.getAbsolutePath());
        return markSpaceKey(
            createRawSession("/system/bin/sh", shCmd, allocateSessionName(prootLabel), SessionKind.DEBIAN_PROOT, client),
            spaceKey
        );
    }

    public TerminalSession createDebianCommandSession(
        boolean isRootMode,
        String chrootPath,
        String scriptPath,
        String innerDebianCmd,
        String label,
        TerminalSessionClient client
    ) {
        return createDebianCommandSession(
            isRootMode, chrootPath, scriptPath, innerDebianCmd, label, SessionKind.COMMAND, client);
    }

    private TerminalSession createDebianCommandSession(
        boolean isRootMode,
        String chrootPath,
        String scriptPath,
        String innerDebianCmd,
        String label,
        SessionKind kind,
        TerminalSessionClient client
    ) {
        String name = (label != null && !label.isEmpty()) ? label : allocateSessionName("Debian GUI #");
        if (isRootMode) {
            String suBin = ChrootManager.resolveWorkingSuPath();
            String rootCmd = ChrootManager.buildRootExecCommand(chrootPath, scriptPath, innerDebianCmd);
            String shCmd = ChrootManager.buildSuShellCommand(suBin, true, rootCmd);
            return markRoot(createRawSession("/system/bin/sh", shCmd, name, kind, client), isRootMode);
        } else {
            java.io.File rootfs = (chrootPath != null && !chrootPath.trim().isEmpty())
                ? new java.io.File(chrootPath.trim())
                : ProotManager.getRootfsDir(this);
            java.io.File script = (scriptPath != null && !scriptPath.trim().isEmpty())
                ? new java.io.File(scriptPath.trim())
                : ProotManager.getLauncherScript(this);
            try {
                boolean noSeccomp = new TerminalSettings(this).isProotDisableSeccomp();
                // Always refresh launcher so -c invocation is supported even for existing installs
                script = ProotManager.installLauncherScript(this, rootfs, script, noSeccomp);
            } catch (java.io.IOException e) {
                String errCmd = "echo " + ChrootManager.shellQuote(
                    AppI18n.tr("Error preparando script PRoot: ", "Error preparing PRoot script: ") + e.getMessage())
                    + "; exec /system/bin/sh";
                return markRoot(createRawSession("/system/bin/sh", errCmd, name, kind, client), isRootMode);
            }
            String shCmd = "exec " + ChrootManager.shellQuote(script.getAbsolutePath()) + " -c "
                + ChrootManager.shellQuote(innerDebianCmd);
            return markRoot(createRawSession("/system/bin/sh", shCmd, name, kind, client), isRootMode);
        }
    }

    public TerminalSession createDesktopVncSession(
        boolean isRootMode,
        String chrootPath,
        String scriptPath,
        String desktopId,
        int width,
        int height,
        TerminalSessionClient client
    ) {
        String vncCmd = DesktopManager.generateVncStartCommand(desktopId, width, height);
        String label = (DesktopManager.DESKTOP_LXDE.equals(desktopId) ? "LXDE VNC" : "XFCE4 VNC")
            + (isRootMode ? " (Root)" : " (PRoot)");
        return createDebianCommandSession(
            isRootMode, chrootPath, scriptPath, vncCmd, label, SessionKind.DESKTOP_VNC, client);
    }

    public TerminalSession createDesktopX11Session(
        boolean isRootMode,
        String chrootPath,
        String scriptPath,
        String desktopId,
        DesktopManager.DesktopStatus deskStatus,
        TerminalSessionClient client
    ) {
        String rootfsHost = isRootMode
            ? chrootPath
            : ((chrootPath != null && !chrootPath.trim().isEmpty())
                ? chrootPath.trim()
                : ProotManager.getRootfsDir(this).getAbsolutePath());
        String sharedTmp = rootfsHost + "/tmp";
        android.content.pm.ApplicationInfo appInfo = getApplicationInfo();
        String apkPath = (deskStatus != null && deskStatus.termuxX11ApkPath != null && !deskStatus.termuxX11ApkPath.isEmpty())
            ? deskStatus.termuxX11ApkPath
            : (appInfo != null && appInfo.sourceDir != null ? appInfo.sourceDir : "");
        String libDir = (deskStatus != null && deskStatus.termuxX11LibDir != null && !deskStatus.termuxX11LibDir.isEmpty())
            ? deskStatus.termuxX11LibDir
            : (appInfo != null && appInfo.nativeLibraryDir != null ? appInfo.nativeLibraryDir : "");
        String x11ServerCmd = DesktopManager.generateBuiltInX11ServerCommand(
            apkPath, libDir, sharedTmp, rootfsHost);
        String x11ClientCmd = DesktopManager.generateTermuxX11StartCommand(desktopId);
        String label = (DesktopManager.DESKTOP_LXDE.equals(desktopId) ? "LXDE X11" : "XFCE4 X11")
            + (isRootMode ? " (Root)" : " (PRoot)");

        if (isRootMode) {
            String suBin = ChrootManager.resolveWorkingSuPath();
            StringBuilder envPrep = new StringBuilder();
            for (String key : ANDROID_RUNTIME_ENV_KEYS) {
                String val = System.getenv(key);
                if (val != null && !val.isEmpty()) {
                    envPrep.append("export ").append(key).append('=').append(ChrootManager.shellQuote(val)).append('\n');
                }
            }
            // Prepare container (.img loop if applicable) and chroot mounts first so built-in X11 creates .X11-unix/X0 inside mounted tmpfs
            String qScript = ChrootManager.shellQuote(scriptPath != null ? scriptPath : "");
            String mountPrep =
                "if [ -x " + qScript + " ] && grep -Eq '^[[:space:]]*mount\\)' " + qScript + " 2>/dev/null; then\n" +
                "    " + qScript + " mount || exit 1\n" +
                "else\n" +
                ChrootManager.buildEnsureRootMountsSnippet(chrootPath) +
                "fi\n";
            String rootCmd = mountPrep
                + envPrep.toString()
                + x11ServerCmd + "\n"
                + ChrootManager.buildRootExecCommand(chrootPath, scriptPath, x11ClientCmd);
            String shCmd = ChrootManager.buildSuShellCommand(suBin, true, rootCmd);
            return markRoot(createRawSession("/system/bin/sh", shCmd, label, SessionKind.DESKTOP_X11, client), isRootMode);
        } else {
            java.io.File rootfs = (chrootPath != null && !chrootPath.trim().isEmpty())
                ? new java.io.File(chrootPath.trim())
                : ProotManager.getRootfsDir(this);
            java.io.File script = (scriptPath != null && !scriptPath.trim().isEmpty())
                ? new java.io.File(scriptPath.trim())
                : ProotManager.getLauncherScript(this);
            try {
                boolean noSeccomp = new TerminalSettings(this).isProotDisableSeccomp();
                script = ProotManager.installLauncherScript(this, rootfs, script, noSeccomp);
            } catch (java.io.IOException e) {
                String errCmd = "echo " + ChrootManager.shellQuote(
                    AppI18n.tr("Error preparando script PRoot: ", "Error preparing PRoot script: ") + e.getMessage())
                    + "; exec /system/bin/sh";
                return markRoot(createRawSession("/system/bin/sh", errCmd, label, SessionKind.DESKTOP_X11, client), isRootMode);
            }
            String shCmd = x11ServerCmd + "\n" + ChrootManager.shellQuote(script.getAbsolutePath())
                + " -c " + ChrootManager.shellQuote(x11ClientCmd) + "\n";
            return markRoot(createRawSession("/system/bin/sh", shCmd, label, SessionKind.DESKTOP_X11, client), isRootMode);
        }
    }

    public TerminalSession createDesktopInstallSession(
        boolean isRootMode,
        String chrootPath,
        String scriptPath,
        String desktopId,
        TerminalSessionClient client
    ) {
        String installCmd = DesktopManager.generateDesktopInstallCommand(desktopId)
            + "\nexec /bin/bash -l\n";
        String label = AppI18n.tr("Instalar ", "Install ")
            + (DesktopManager.DESKTOP_LXDE.equals(desktopId) ? "LXDE" : "XFCE4")
            + (isRootMode ? " (Root)" : AppI18n.tr(" (Sin Root)", " (Rootless)"));
        return createDebianCommandSession(isRootMode, chrootPath, scriptPath, installCmd, label, client);
    }

    public TerminalSession createDebianUpgradeSession(
        boolean isRootMode,
        String chrootPath,
        String scriptPath,
        String upgradeCmd,
        String label,
        TerminalSessionClient client
    ) {
        return createDebianUpgradeSession(isRootMode, chrootPath, scriptPath, upgradeCmd, label, null, client);
    }

    public TerminalSession createDebianUpgradeSession(
        boolean isRootMode,
        String chrootPath,
        String scriptPath,
        String upgradeCmd,
        String label,
        String autoDeleteBackupPath,
        TerminalSessionClient client
    ) {
        String sessionLabel = (label != null && !label.isEmpty())
            ? label
            : (AppI18n.tr("Actualizar Debian", "Upgrade Debian")
                + (isRootMode ? " (Root)" : AppI18n.tr(" (Sin Root)", " (Rootless)")));

        if (isRootMode) {
            String suBin = ChrootManager.resolveWorkingSuPath();
            boolean useMm = ChrootManager.isMountMasterSupported();
            String runRootCmd = ChrootManager.buildRootExecCommand(chrootPath, scriptPath, upgradeCmd);
            String runHostCmd = ChrootManager.buildSuShellCommand(suBin, useMm, runRootCmd, false);

            String qScript = ChrootManager.shellQuote(scriptPath);
            String qChroot = ChrootManager.shellQuote(chrootPath);
            String interactiveRootCmd =
                "if [ -x " + qScript + " ]; then exec " + qScript + "; " +
                "elif [ -x " + qChroot + "/bin/bash ]; then exec chroot " + qChroot + " /bin/bash -l; " +
                "else exec /system/bin/sh; fi";
            String interactiveHostCmd = ChrootManager.buildSuShellCommand(suBin, useMm, interactiveRootCmd, false);

            String wrapper = DebianUpgradeManager.buildHostUpgradeWrapperCommand(
                runHostCmd, interactiveHostCmd, autoDeleteBackupPath, true, suBin);
            return markRoot(createRawSession("/system/bin/sh", wrapper, sessionLabel, SessionKind.COMMAND, client), true);
        } else {
            java.io.File rootfs = (chrootPath != null && !chrootPath.trim().isEmpty())
                ? new java.io.File(chrootPath.trim())
                : ProotManager.getRootfsDir(this);
            java.io.File targetScript = (scriptPath != null && !scriptPath.trim().isEmpty())
                ? new java.io.File(scriptPath.trim())
                : ProotManager.getLauncherScript(this);
            java.io.File dpkgDir = new java.io.File(rootfs, "var/lib/dpkg");
            java.io.File statusFile = new java.io.File(dpkgDir, "status");
            if (statusFile.isFile() && statusFile.length() > 0L) {
                // Remove stale PRoot --link2symlink backup symlinks that can trigger EPERM in dpkg
                //noinspection ResultOfMethodCallIgnored
                new java.io.File(dpkgDir, "status-old").delete();
                //noinspection ResultOfMethodCallIgnored
                new java.io.File(dpkgDir, "available-old").delete();
            }
            java.io.File script;
            try {
                boolean noSeccomp = new TerminalSettings(this).isProotDisableSeccomp();
                script = ProotManager.installLauncherScript(this, rootfs, targetScript, noSeccomp);
            } catch (java.io.IOException e) {
                String errCmd = "echo " + ChrootManager.shellQuote(
                    AppI18n.tr("Error preparando script PRoot: ", "Error preparing PRoot script: ") + e.getMessage())
                    + "; exec /system/bin/sh";
                return markRoot(createRawSession("/system/bin/sh", errCmd, sessionLabel, SessionKind.COMMAND, client), false);
            }
            String qScript = ChrootManager.shellQuote(script.getAbsolutePath());
            String runHostCmd = qScript + " -c " + ChrootManager.shellQuote(upgradeCmd);
            String wrapper = DebianUpgradeManager.buildHostUpgradeWrapperCommand(
                runHostCmd, qScript, autoDeleteBackupPath, false, null);
            return markRoot(createRawSession("/system/bin/sh", wrapper, sessionLabel, SessionKind.COMMAND, client), false);
        }
    }

    public TerminalSession createAndroidRootSession(TerminalSessionClient client) {
        String suBin = ChrootManager.resolveWorkingSuPath();
        String shCmd = ChrootManager.buildSuShellCommand(suBin, true, null);
        return markRoot(
            createRawSession("/system/bin/sh", shCmd, allocateSessionName("Android root #"), SessionKind.ANDROID_ROOT, client),
            true
        );
    }

    public TerminalSession createAndroidShellSession(TerminalSessionClient client) {
        return createRawSession("/system/bin/sh", "exec /system/bin/sh", allocateSessionName("Android sh #"), SessionKind.ANDROID_SHELL, client);
    }

    private static final String[] ANDROID_RUNTIME_ENV_KEYS = {
        "BOOTCLASSPATH",
        "DEX2OATBOOTCLASSPATH",
        "SYSTEMSERVERCLASSPATH",
        "ANDROID_ROOT",
        "ANDROID_DATA",
        "ANDROID_STORAGE",
        "ANDROID_ASSETS",
        "ANDROID_ART_ROOT",
        "ANDROID_RUNTIME_ROOT",
        "ANDROID_I18N_ROOT",
        "ANDROID_TZDATA_ROOT"
    };

    public static String[] buildRawSessionEnv(String cwd) {
        List<String> envList = new ArrayList<>();
        envList.add("TERM=xterm-256color");
        envList.add("COLORTERM=truecolor");
        envList.add("LANG=C.UTF-8");
        envList.add("HOME=" + (cwd != null ? cwd : "/"));
        envList.add("PATH=/debug_ramdisk:/sbin:/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin");
        for (String key : ANDROID_RUNTIME_ENV_KEYS) {
            String val = System.getenv(key);
            if (val != null && !val.isEmpty()) {
                envList.add(key + "=" + val);
            }
        }
        return envList.toArray(new String[0]);
    }

    private TerminalSession createRawSession(String shellPath, String shCommand, String defaultName, SessionKind kind, TerminalSessionClient client) {
        String cwd = getFilesDir().getAbsolutePath();
        String[] args = { shellPath, "-c", shCommand };
        String[] env = buildRawSessionEnv(cwd);

        TerminalSession session = new TerminalSession(shellPath, cwd, args, env, DEFAULT_TRANSCRIPT_ROWS, client);
        session.mSessionName = defaultName;
        mSessions.add(session);
        mSessionNames.put(session, defaultName);
        mSessionKinds.put(session, kind);
        if (!isWakeLockHeld() && new TerminalSettings(this).isAutoWakeLockEnabled()) {
            acquireWakeLock();
            notifyWakeLockChanged();
        }
        ensureForegroundStarted();
        return session;
    }

    public void removeSession(TerminalSession session) {
        removeSessionInternal(session, true);
    }

    /** Removes a session without sweeping X11/VNC processes (used right before relaunching a desktop). */
    public void removeSessionKeepDesktopProcesses(TerminalSession session) {
        removeSessionInternal(session, false);
    }

    private static boolean isRootBackedSession(SessionKind kind, boolean wasRoot) {
        return wasRoot || kind == SessionKind.DEBIAN_ROOT || kind == SessionKind.ANDROID_ROOT;
    }

    private void removeSessionInternal(TerminalSession session, boolean stopDesktopProcesses) {
        if (session == null) return;
        SessionKind kind = mSessionKinds.get(session);
        boolean wasRoot = Boolean.TRUE.equals(mSessionIsRoot.get(session));
        int pid = session.getPid();
        if (session.isRunning()) {
            session.finishGracefully(GRACEFUL_EXIT_TIMEOUT_MS);
            if (isRootBackedSession(kind, wasRoot) && pid > 1) {
                if (session.wasSignalPermissionDenied()) {
                    ChrootManager.terminateRootSessionPidsAsync(java.util.Collections.singletonList(pid), GRACEFUL_EXIT_TIMEOUT_MS);
                } else {
                    final TerminalSession targetSession = session;
                    final int targetPid = pid;
                    Thread fallback = new Thread(() -> {
                        try {
                            Thread.sleep(250L);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                        if (targetSession.isRunning()) {
                            ChrootManager.terminateRootSessionPidsAsync(
                                java.util.Collections.singletonList(targetPid),
                                GRACEFUL_EXIT_TIMEOUT_MS
                            );
                        }
                    }, "DebianTerm-RootCloseCheck[pid=" + pid + "]");
                    fallback.setDaemon(true);
                    fallback.start();
                }
            }
        }
        mSessions.remove(session);
        mSessionNames.remove(session);
        mSessionKinds.remove(session);
        mSessionIsRoot.remove(session);
        mSessionSpaceKeys.remove(session);
        refreshForegroundState();
        if (wasRoot || kind == SessionKind.DEBIAN_ROOT) {
            ChrootManager.invalidateStatusCache();
        }
        if (stopDesktopProcesses && (kind == SessionKind.DESKTOP_X11 || kind == SessionKind.DESKTOP_VNC)) {
            stopDesktopProcessesAsync(wasRoot, kind == SessionKind.DESKTOP_X11);
        }
    }

    public boolean isSessionRootMode(TerminalSession session) {
        return Boolean.TRUE.equals(mSessionIsRoot.get(session));
    }

    private TerminalSession markRoot(TerminalSession session, boolean isRootMode) {
        mSessionIsRoot.put(session, isRootMode);
        return session;
    }

    private TerminalSession markSpaceKey(TerminalSession session, String spaceKey) {
        if (session != null && spaceKey != null && !spaceKey.isEmpty()) {
            mSessionSpaceKeys.put(session, spaceKey);
        }
        return session;
    }

    /**
     * Root (su) X11/VNC servers run as UID 0 and cannot be signalled from the app UID, so they would
     * survive "Detener" and block the next launch ("server already running"). This sweeps them.
     */
    public static void stopDesktopProcessesAsync(final boolean isRootMode, final boolean isX11) {
        Thread t = new Thread(() -> {
            String cmd = DesktopManager.buildCleanupDisplayProcessesSnippet(
                isX11 ? DesktopManager.X11_DISPLAY : DesktopManager.VNC_DISPLAY, true);
            if (isRootMode) {
                try {
                    ChrootManager.execSu(cmd, 8, true);
                } catch (Throwable ignored) {
                }
            }
            Process p = null;
            try {
                p = new ProcessBuilder("/system/bin/sh", "-c", cmd).redirectErrorStream(true).start();
                try {
                    p.getOutputStream().close();
                } catch (java.io.IOException ignored) {
                }
                long deadline = System.currentTimeMillis() + 4000L;
                while (System.currentTimeMillis() < deadline) {
                    try {
                        p.exitValue();
                        break;
                    } catch (IllegalThreadStateException running) {
                        Thread.sleep(80L);
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (p != null) {
                    p.destroy();
                }
            }
        }, "DebianTerm-DesktopCleanup");
        t.setDaemon(true);
        t.start();
    }

    public void stopAllSessionsAndSelf() {
        final List<TerminalSession> toClose = new ArrayList<>(mSessions);
        final List<TerminalSession> rootSessions = new ArrayList<>();
        final List<Integer> rootSessionPids = new ArrayList<>();
        boolean hadX11 = false;
        boolean hadVnc = false;
        boolean x11Root = false;
        boolean vncRoot = false;
        for (TerminalSession s : toClose) {
            SessionKind k = mSessionKinds.get(s);
            boolean isRoot = Boolean.TRUE.equals(mSessionIsRoot.get(s));
            if (isRootBackedSession(k, isRoot) && s.getPid() > 1) {
                rootSessions.add(s);
                rootSessionPids.add(s.getPid());
            }
            if (k == SessionKind.DESKTOP_X11) {
                hadX11 = true;
                x11Root = isRoot;
            } else if (k == SessionKind.DESKTOP_VNC) {
                hadVnc = true;
                vncRoot = isRoot;
            }
        }
        mSessions.clear();
        mSessionNames.clear();
        mSessionKinds.clear();
        mSessionIsRoot.clear();
        mSessionSpaceKeys.clear();
        if (hadX11) stopDesktopProcessesAsync(x11Root, true);
        if (hadVnc) stopDesktopProcessesAsync(vncRoot, false);
        releaseWakeLock();
        notifyWakeLockChanged();

        final List<Integer> immediateRootPids = new ArrayList<>();
        for (int i = 0; i < toClose.size(); i++) {
            TerminalSession s = toClose.get(i);
            s.finishGracefully(GRACEFUL_EXIT_TIMEOUT_MS);
            int rIdx = rootSessions.indexOf(s);
            if (rIdx >= 0 && s.wasSignalPermissionDenied()) {
                immediateRootPids.add(rootSessionPids.get(rIdx));
            }
        }
        if (!immediateRootPids.isEmpty()) {
            ChrootManager.terminateRootSessionPidsAsync(immediateRootPids, GRACEFUL_EXIT_TIMEOUT_MS);
        }

        if (toClose.isEmpty()) {
            if (mIsForeground) {
                stopForeground(true);
                mIsForeground = false;
            }
            stopSelf();
            if (mEventListener != null) {
                mEventListener.onServiceStopAllRequested();
            }
            return;
        }

        Thread waiter = new Thread(() -> {
            long startMs = System.currentTimeMillis();
            long deadline = startMs + GRACEFUL_EXIT_TIMEOUT_MS + 500L;
            boolean rootFallbackTriggered = !immediateRootPids.isEmpty();
            while (System.currentTimeMillis() < deadline) {
                boolean anyAlive = false;
                for (TerminalSession s : toClose) {
                    if (s.isRunning()) {
                        anyAlive = true;
                        break;
                    }
                }
                if (!anyAlive) {
                    break;
                }
                if (!rootFallbackTriggered && (System.currentTimeMillis() - startMs) >= 250L) {
                    rootFallbackTriggered = true;
                    List<Integer> stillRootPids = new ArrayList<>();
                    for (int i = 0; i < rootSessions.size(); i++) {
                        if (rootSessions.get(i).isRunning()) {
                            stillRootPids.add(rootSessionPids.get(i));
                        }
                    }
                    if (!stillRootPids.isEmpty()) {
                        ChrootManager.terminateRootSessionPidsAsync(stillRootPids, GRACEFUL_EXIT_TIMEOUT_MS);
                    }
                }
                try {
                    Thread.sleep(50L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            mMainHandler.post(() -> {
                if (mIsForeground) {
                    stopForeground(true);
                    mIsForeground = false;
                }
                stopSelf();
                if (mEventListener != null) {
                    mEventListener.onServiceStopAllRequested();
                }
            });
        }, "DebianTermGracefulStopAll");
        waiter.setDaemon(true);
        waiter.start();
    }

    public boolean isWakeLockHeld() {
        return mWakeLock != null && mWakeLock.isHeld();
    }

    public boolean isWifiLockHeld() {
        return mWifiLock != null && mWifiLock.isHeld();
    }

    public void setWakeLockEnabled(boolean enabled) {
        setWakeLockEnabled(enabled, true);
    }

    private void setWakeLockEnabled(boolean enabled, boolean postNotification) {
        if (enabled) {
            acquireWakeLock();
        } else {
            releaseWakeLock();
        }
        if (postNotification) {
            updateNotification();
        }
        notifyWakeLockChanged();
    }

    public void toggleWakeLock() {
        boolean willEnable = !isWakeLockHeld();
        new TerminalSettings(this).setAutoWakeLockEnabled(willEnable);
        setWakeLockEnabled(willEnable, true);
    }

    @SuppressWarnings("deprecation")
    private void acquireWakeLock() {
        if (mWakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                try {
                    mWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DebianTerm:SessionWakeLock");
                    mWakeLock.setReferenceCounted(false);
                } catch (RuntimeException ignored) {
                    mWakeLock = null;
                }
            }
        }
        if (mWakeLock != null && !mWakeLock.isHeld()) {
            try {
                mWakeLock.acquire();
            } catch (RuntimeException ignored) {
            }
        }

        if (mWifiLock == null) {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                try {
                    mWifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "DebianTerm:SessionWifiLock");
                    mWifiLock.setReferenceCounted(false);
                } catch (RuntimeException ignored) {
                    mWifiLock = null;
                }
            }
        }
        if (mWifiLock != null && !mWifiLock.isHeld()) {
            try {
                mWifiLock.acquire();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void releaseWakeLock() {
        if (mWakeLock != null && mWakeLock.isHeld()) {
            try {
                mWakeLock.release();
            } catch (RuntimeException ignored) {
            }
        }
        if (mWifiLock != null && mWifiLock.isHeld()) {
            try {
                mWifiLock.release();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void notifyWakeLockChanged() {
        if (mEventListener != null) {
            final boolean held = isWakeLockHeld();
            mMainHandler.post(() -> {
                if (mEventListener != null) {
                    mEventListener.onWakeLockStateChanged(held);
                }
            });
        }
    }

    private void ensureForegroundStarted() {
        Intent self = new Intent(this, DebianTermService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(self);
        } else {
            startService(self);
        }
        startForeground(NOTIFICATION_ID, buildNotification());
        mIsForeground = true;
    }

    private void stopForegroundAndSelfIfEmpty() {
        if (!mSessions.isEmpty()) return;
        releaseWakeLock();
        notifyWakeLockChanged();
        if (mIsForeground) {
            stopForeground(true);
            mIsForeground = false;
        }
        stopSelf();
    }

    private void refreshForegroundState() {
        if (mSessions.isEmpty()) {
            stopForegroundAndSelfIfEmpty();
        } else if (mIsForeground) {
            updateNotification();
        }
    }

    private Context getLocalizedContext() {
        Context loc = AppI18n.createLocalizedContext(this, AppI18n.getEffectiveLanguage());
        return loc != null ? loc : this;
    }

    /** Refreshes notification channel name and active foreground notification after a runtime locale switch. */
    public void refreshNotificationLocale() {
        ensureNotificationChannel();
        if (mIsForeground && !mSessions.isEmpty()) {
            updateNotification();
        }
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                Context locCtx = getLocalizedContext();
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    locCtx.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
                );
                ch.setShowBadge(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void updateNotification() {
        if (!mIsForeground || mSessions.isEmpty()) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIFICATION_ID, buildNotification());
        }
    }

    public static String formatWakeNotificationLabel(boolean wakeHeld, boolean wifiHeld) {
        if (wakeHeld) {
            return wifiHeld ? "⚡ Wake: CPU+WiFi" : "⚡ Wake: CPU";
        }
        return "Wake: OFF";
    }

    public static String formatWakeActionLabel(boolean wakeHeld) {
        return wakeHeld
            ? AppI18n.tr("Soltar Wake", "Release Wake")
            : AppI18n.tr("Activar Wake", "Enable Wake");
    }

    private PendingIntent createServiceActionPendingIntent(int requestCode, Intent intent, int flags) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !mIsForeground) {
            return PendingIntent.getForegroundService(this, requestCode, intent, flags);
        }
        return PendingIntent.getService(this, requestCode, intent, flags);
    }

    private Notification buildNotification() {
        Context locCtx = getLocalizedContext();
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent, flags);

        Intent exitIntent = new Intent(this, DebianTermService.class);
        exitIntent.setAction(ACTION_STOP_ALL);
        PendingIntent exitPi = createServiceActionPendingIntent(1, exitIntent, flags);

        boolean wakeHeld = isWakeLockHeld();
        boolean wifiHeld = isWifiLockHeld();

        Intent wakeIntent = new Intent(this, DebianTermService.class);
        wakeIntent.setAction(wakeHeld ? ACTION_RELEASE_WAKELOCK : ACTION_ACQUIRE_WAKELOCK);
        PendingIntent wakePi = createServiceActionPendingIntent(wakeHeld ? 3 : 2, wakeIntent, flags);

        int running = getRunningSessionCount();
        int total = mSessions.size();
        String text;
        if (running > 0) {
            text = running == 1
                ? AppI18n.tr("1 sesión activa", "1 active session")
                : AppI18n.trf("%d sesiones activas", "%d active sessions", running);
        } else if (total > 0) {
            text = total == 1
                ? AppI18n.tr("1 sesión finalizada", "1 finished session")
                : AppI18n.trf("%d sesiones finalizadas", "%d finished sessions", total);
        } else {
            text = AppI18n.tr("Sin sesiones activas", "No active sessions");
        }
        text += " • " + formatWakeNotificationLabel(wakeHeld, wifiHeld);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ? new Notification.Builder(this, CHANNEL_ID)
            : new Notification.Builder(this).setPriority(Notification.PRIORITY_LOW);

        builder
            .setSmallIcon(R.drawable.ic_stat_debianterm)
            .setColor(0xFFD70A53)
            .setContentTitle(locCtx.getString(R.string.notification_title))
            .setContentText(text)
            .setContentIntent(contentPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .addAction(new Notification.Action.Builder(
                (android.graphics.drawable.Icon) null,
                formatWakeActionLabel(wakeHeld),
                wakePi
            ).build())
            .addAction(new Notification.Action.Builder(
                (android.graphics.drawable.Icon) null,
                locCtx.getString(R.string.action_exit),
                exitPi
            ).build());

        return builder.build();
    }

    private static boolean isBootSessionName(String name) {
        return name != null && (name.startsWith("Autoarranque (") || name.startsWith("Autostart ("));
    }

    private void handleBootTasksAsync() {
        for (TerminalSession s : mSessions) {
            String name = mSessionNames.get(s);
            if (isBootSessionName(name) && s.isRunning()) {
                return;
            }
        }

        mBootExecutor.execute(() -> {
            final TerminalSettings settings = new TerminalSettings(DebianTermService.this);
            if (!settings.isBootAutostartEnabled()) {
                mMainHandler.post(this::stopForegroundAndSelfIfEmpty);
                return;
            }

            final String targetPref = settings.getBootAutostartTarget();
            final String chrootPath = settings.getChrootPath();
            final String scriptPath = settings.getEntryScriptPath();

            boolean hasRoot = false;
            boolean rootInstalled = false;
            if (!TerminalSettings.BOOT_TARGET_PROOT.equals(targetPref)) {
                ChrootManager.ChrootStatus rootSt = ChrootManager.inspectStatus(chrootPath, scriptPath);
                hasRoot = rootSt.hasRoot;
                rootInstalled = rootSt.rootfsExists;
            }

            File prootDir = ProotManager.getRootfsDir(DebianTermService.this);
            boolean prootInstalled = prootDir.isDirectory() && new File(prootDir, "bin/bash").exists();

            final Boolean useRoot = BootReceiver.resolveBootMode(
                targetPref, settings.getInstallMode(), hasRoot, rootInstalled, prootInstalled);
            if (useRoot == null) {
                mMainHandler.post(this::stopForegroundAndSelfIfEmpty);
                return;
            }

            final String bootCmd = BootReceiver.buildBootCommand(
                settings.getBootAutostartScript(), settings.isBootAutostartKeepSession());
            final String label = AppI18n.tr("Autoarranque (", "Autostart (")
                + (useRoot ? "Root" : AppI18n.tr("Sin Root", "Rootless")) + ")";

            mMainHandler.post(() -> {
                for (TerminalSession s : mSessions) {
                    String n = mSessionNames.get(s);
                    if (isBootSessionName(n) && s.isRunning()) {
                        return;
                    }
                }
                TerminalSession session = createDebianCommandSession(
                    useRoot,
                    chrootPath,
                    scriptPath,
                    bootCmd,
                    label,
                    SessionKind.COMMAND,
                    createHeadlessBootClient()
                );
                if (session.getEmulator() == null) {
                    session.initializeEmulator(80, 24, 16, 32);
                }
                TerminalEmulator em = session.getEmulator();
                if (em != null) {
                    em.setSixelEnabled(settings.isSixelEnabled());
                }
                if (settings.isBootAutostartWakeLock() && !isWakeLockHeld()) {
                    setWakeLockEnabled(true);
                } else {
                    updateNotification();
                }
            });
        });
    }

    private TerminalSessionClient createHeadlessBootClient() {
        return new TerminalSessionClient() {
            @Override public void onTextChanged(TerminalSession changedSession) {}
            @Override
            public void onTitleChanged(TerminalSession changedSession) {
                updateNotification();
            }
            @Override
            public void onSessionFinished(TerminalSession finishedSession) {
                if (finishedSession != null && finishedSession.getExitStatus() == 0) {
                    removeSession(finishedSession);
                } else {
                    onSessionStateChanged();
                }
            }
            @Override public void onCopyTextToClipboard(TerminalSession session, String text) {}
            @Override public void onPasteTextFromClipboard(TerminalSession session) {}
            @Override public void onBell(TerminalSession session) {}
            @Override public void onColorsChanged(TerminalSession session) {}
            @Override public void onTerminalCursorStateChange(boolean state) {}
            @Override public Integer getTerminalCursorStyle() { return TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK; }
            @Override public void logError(String tag, String message) {}
            @Override public void logWarn(String tag, String message) {}
            @Override public void logInfo(String tag, String message) {}
            @Override public void logDebug(String tag, String message) {}
            @Override public void logVerbose(String tag, String message) {}
            @Override public void logStackTraceWithMessage(String tag, String message, Exception e) {}
            @Override public void logStackTrace(String tag, Exception e) {}
        };
    }
}
