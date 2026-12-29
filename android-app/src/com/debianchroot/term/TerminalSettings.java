package com.debianchroot.term;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Properties;

/**
 * Persistent preferences for DebianTerm UI, terminal behavior, and chroot paths.
 */
public final class TerminalSettings {

    static final String PREFS_NAME = "debianterm_prefs";

    static final String KEY_APP_LANGUAGE = "app_language";
    private static final String KEY_SOFT_KEYBOARD_PAN_MAIN_SCREEN = "soft_keyboard_pan_main_screen";
    private static final String KEY_FONT_SIZE_PX = "font_size_px";
    private static final String KEY_COLOR_SCHEME = "color_scheme";
    private static final String KEY_EXTRA_KEYS_MODE = "extra_keys_mode";
    private static final String KEY_HAPTIC_ENABLED = "haptic_enabled";
    private static final String KEY_CHROOT_PATH = "chroot_path";
    private static final String KEY_ENTRY_SCRIPT_PATH = "entry_script_path";
    private static final String KEY_DEBIAN_RELEASE = "debian_release";
    private static final String KEY_INSTALL_MODE = "install_mode";
    private static final String KEY_AUTO_ENTER_TERMINAL = "auto_enter_terminal";
    private static final String KEY_PROOT_DISABLE_SECCOMP = "proot_disable_seccomp";
    private static final String KEY_LAUNCH_UI_MODE = "launch_ui_mode";
    private static final String KEY_DESKTOP_ENV = "desktop_env";
    private static final String KEY_GUI_BACKEND = "gui_backend";
    private static final String KEY_GUI_RESOLUTION = "gui_resolution";
    private static final String KEY_GUI_ORIENTATION = "gui_orientation";
    private static final String KEY_AUTO_WAKELOCK = "auto_wakelock";
    private static final String KEY_SNIPPETS_DATA = "snippets_data_v1";
    private static final String KEY_FONT_ID = "font_id";
    private static final String KEY_CUSTOM_EXTRA_KEYS = "custom_extra_keys_v1";
    private static final String KEY_MATERIAL_YOU = "material_you_enabled";
    private static final String KEY_BOOT_AUTOSTART_ENABLED = "boot_autostart_enabled";
    private static final String KEY_BOOT_AUTOSTART_TARGET = "boot_autostart_target";
    private static final String KEY_BOOT_AUTOSTART_SCRIPT = "boot_autostart_script";
    private static final String KEY_BOOT_AUTOSTART_WAKELOCK = "boot_autostart_wakelock";
    private static final String KEY_BOOT_AUTOSTART_KEEP_SESSION = "boot_autostart_keep_session";
    private static final String KEY_SIXEL_ENABLED = "sixel_enabled";
    private static final String KEY_ROOT_CONTAINERS_V1 = "root_containers_v1";
    private static final String KEY_ACTIVE_ROOT_CONTAINER_ID = "active_root_container_id";
    private static final String KEY_PROOT_SPACES_V1 = "proot_spaces_v1";
    private static final String KEY_ACTIVE_PROOT_SPACE_ID = "active_proot_space_id";
    private static final String KEY_SPACE_BIND_MOUNTS_PREFIX = "space_bind_mounts_v1_";
    private static final String KEY_SPACE_AUTOSTART_SERVICES_PREFIX = "space_autostart_services_v1_";

    public static final String MODE_ROOT = "root";
    public static final String MODE_PROOT = "proot";

    public static final String BOOT_TARGET_AUTO = "auto";
    public static final String BOOT_TARGET_ROOT = "root";
    public static final String BOOT_TARGET_PROOT = "proot";

    public static final String DEFAULT_BOOT_SCRIPT =
        "# Comandos ejecutados automáticamente al encender Android\n" +
        "# También se ejecutan scripts colocados en ~/.debianterm/boot/*.sh\n" +
        "# Ejemplo:\n" +
        "# service ssh start\n";

    public static final String UI_MODE_CLI = "cli";
    public static final String UI_MODE_GUI = "gui";

    public static final String FONT_NERD_MESLO = "nerd_meslo";
    public static final String FONT_SYSTEM_MONO = "system_mono";
    public static final String FONT_CUSTOM = "custom_ttf";

    public static final String[] ALL_FONT_IDS = {
        FONT_NERD_MESLO,
        FONT_SYSTEM_MONO,
        FONT_CUSTOM
    };

    public static final String[] ALL_FONT_NAMES = {
        "MesloLGS Nerd Font (Integrada • iconos)",
        "Monospace del sistema (Android)",
        "Fuente personalizada (.ttf / .otf)"
    };

    public static final String GUI_RESOLUTION_FIT = "fit";

    public static final String[] ALL_GUI_RESOLUTIONS = {
        GUI_RESOLUTION_FIT,
        "1280x720",
        "960x540",
        "1600x900"
    };

    public static final String GUI_ORIENTATION_AUTO = "auto";
    public static final String GUI_ORIENTATION_PORTRAIT = "portrait";
    public static final String GUI_ORIENTATION_LANDSCAPE = "landscape";

    public static final int MIN_FONT_SIZE_PX = 16;
    public static final int MAX_FONT_SIZE_PX = 68;
    public static final int DEFAULT_FONT_SIZE_PX = 30;

    public static final String EXTRA_KEYS_FULL = "full";
    public static final String EXTRA_KEYS_COMPACT = "compact";
    public static final String EXTRA_KEYS_HIDDEN = "hidden";

    public static final String SCHEME_DEBIAN_DARK = "debian_dark";
    public static final String SCHEME_AMOLED = "amoled";
    public static final String SCHEME_CATPPUCCIN = "catppuccin";
    public static final String SCHEME_GRUVBOX = "gruvbox";
    public static final String SCHEME_SOLARIZED_LIGHT = "solarized_light";

    public static final String[] ALL_SCHEME_IDS = {
        SCHEME_DEBIAN_DARK,
        SCHEME_AMOLED,
        SCHEME_CATPPUCCIN,
        SCHEME_GRUVBOX,
        SCHEME_SOLARIZED_LIGHT
    };

    public static final String[] ALL_SCHEME_NAMES = {
        "Debian Dark (Por defecto)",
        "AMOLED Negro Puro",
        "Catppuccin Mocha",
        "Gruvbox Dark",
        "Solarized Light"
    };

    public static final String DEFAULT_CHROOT_PATH = "/data/local/debian";
    public static final String DEFAULT_ENTRY_SCRIPT_PATH = "/data/local/bin/debian";
    public static final String DEFAULT_DEBIAN_RELEASE = "bookworm";

    private final SharedPreferences mPrefs;

    public TerminalSettings(Context context) {
        mPrefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getAppLanguage() {
        return AppI18n.normalizeLanguage(mPrefs.getString(KEY_APP_LANGUAGE, AppI18n.LANG_SYSTEM));
    }

    public void setAppLanguage(String lang) {
        String norm = AppI18n.normalizeLanguage(lang);
        mPrefs.edit().putString(KEY_APP_LANGUAGE, norm).apply();
        AppI18n.setLanguage(norm);
    }

    public boolean isSoftKeyboardPanMainScreen() {
        return mPrefs.getBoolean(KEY_SOFT_KEYBOARD_PAN_MAIN_SCREEN, true);
    }

    public void setSoftKeyboardPanMainScreen(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_SOFT_KEYBOARD_PAN_MAIN_SCREEN, enabled).apply();
    }

    public int getFontSizePx() {
        int size = mPrefs.getInt(KEY_FONT_SIZE_PX, DEFAULT_FONT_SIZE_PX);
        return clampFontSize(size);
    }

    public void setFontSizePx(int sizePx) {
        mPrefs.edit().putInt(KEY_FONT_SIZE_PX, clampFontSize(sizePx)).apply();
    }

    public static int clampFontSize(int sizePx) {
        return Math.max(MIN_FONT_SIZE_PX, Math.min(MAX_FONT_SIZE_PX, sizePx));
    }

    public String getColorSchemeId() {
        String id = mPrefs.getString(KEY_COLOR_SCHEME, SCHEME_DEBIAN_DARK);
        return isValidScheme(id) ? id : SCHEME_DEBIAN_DARK;
    }

    public void setColorSchemeId(String schemeId) {
        if (!isValidScheme(schemeId)) schemeId = SCHEME_DEBIAN_DARK;
        mPrefs.edit().putString(KEY_COLOR_SCHEME, schemeId).apply();
    }

    private static boolean isValidScheme(String id) {
        if (id == null) return false;
        for (String s : ALL_SCHEME_IDS) {
            if (s.equals(id)) return true;
        }
        return false;
    }

    public String getExtraKeysMode() {
        String mode = mPrefs.getString(KEY_EXTRA_KEYS_MODE, EXTRA_KEYS_FULL);
        if (EXTRA_KEYS_COMPACT.equals(mode) || EXTRA_KEYS_HIDDEN.equals(mode)) {
            return mode;
        }
        return EXTRA_KEYS_FULL;
    }

    public void setExtraKeysMode(String mode) {
        if (!EXTRA_KEYS_COMPACT.equals(mode) && !EXTRA_KEYS_HIDDEN.equals(mode)) {
            mode = EXTRA_KEYS_FULL;
        }
        mPrefs.edit().putString(KEY_EXTRA_KEYS_MODE, mode).apply();
    }

    public boolean isHapticEnabled() {
        return mPrefs.getBoolean(KEY_HAPTIC_ENABLED, true);
    }

    public void setHapticEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_HAPTIC_ENABLED, enabled).apply();
    }

    public String getChrootPath() {
        String p = mPrefs.getString(KEY_CHROOT_PATH, DEFAULT_CHROOT_PATH);
        if (p == null || p.trim().isEmpty() || p.trim().equals("/")) {
            return DEFAULT_CHROOT_PATH;
        }
        return sanitizePath(p);
    }

    public void setChrootPath(String path) {
        String sanitized = (path == null || path.trim().isEmpty() || path.trim().equals("/")) ? DEFAULT_CHROOT_PATH : sanitizePath(path);
        mPrefs.edit().putString(KEY_CHROOT_PATH, sanitized).apply();
    }

    public String getEntryScriptPath() {
        String p = mPrefs.getString(KEY_ENTRY_SCRIPT_PATH, DEFAULT_ENTRY_SCRIPT_PATH);
        if (p == null || p.trim().isEmpty() || p.trim().equals("/")) {
            return DEFAULT_ENTRY_SCRIPT_PATH;
        }
        return sanitizePath(p);
    }

    public void setEntryScriptPath(String path) {
        String sanitized = (path == null || path.trim().isEmpty() || path.trim().equals("/")) ? DEFAULT_ENTRY_SCRIPT_PATH : sanitizePath(path);
        mPrefs.edit().putString(KEY_ENTRY_SCRIPT_PATH, sanitized).apply();
    }

    public String getDebianRelease() {
        String rel = mPrefs.getString(KEY_DEBIAN_RELEASE, DEFAULT_DEBIAN_RELEASE);
        return "trixie".equals(rel) ? "trixie" : DEFAULT_DEBIAN_RELEASE;
    }

    public void setDebianRelease(String release) {
        mPrefs.edit().putString(KEY_DEBIAN_RELEASE, "trixie".equals(release) ? "trixie" : DEFAULT_DEBIAN_RELEASE).apply();
    }

    public String getInstallMode() {
        String mode = mPrefs.getString(KEY_INSTALL_MODE, MODE_ROOT);
        return MODE_PROOT.equals(mode) ? MODE_PROOT : MODE_ROOT;
    }

    public void setInstallMode(String mode) {
        mPrefs.edit().putString(KEY_INSTALL_MODE, MODE_PROOT.equals(mode) ? MODE_PROOT : MODE_ROOT).apply();
    }

    public boolean isAutoEnterTerminal() {
        return mPrefs.getBoolean(KEY_AUTO_ENTER_TERMINAL, false);
    }

    public void setAutoEnterTerminal(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_AUTO_ENTER_TERMINAL, enabled).apply();
    }

    public boolean isAutoWakeLockEnabled() {
        return mPrefs.getBoolean(KEY_AUTO_WAKELOCK, false);
    }

    public void setAutoWakeLockEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_AUTO_WAKELOCK, enabled).apply();
    }

    public java.util.List<SnippetManager.Snippet> getSnippets() {
        if (!mPrefs.contains(KEY_SNIPPETS_DATA)) {
            return SnippetManager.getDefaultSnippets();
        }
        return SnippetManager.deserialize(mPrefs.getString(KEY_SNIPPETS_DATA, ""));
    }

    public void saveSnippets(java.util.List<SnippetManager.Snippet> snippets) {
        mPrefs.edit().putString(KEY_SNIPPETS_DATA, SnippetManager.serialize(snippets)).apply();
    }

    public String getFontId() {
        String id = mPrefs.getString(KEY_FONT_ID, FONT_NERD_MESLO);
        for (String valid : ALL_FONT_IDS) {
            if (valid.equals(id)) return valid;
        }
        return FONT_NERD_MESLO;
    }

    public void setFontId(String fontId) {
        String chosen = FONT_NERD_MESLO;
        for (String valid : ALL_FONT_IDS) {
            if (valid.equals(fontId)) {
                chosen = valid;
                break;
            }
        }
        mPrefs.edit().putString(KEY_FONT_ID, chosen).apply();
    }

    public String getCustomExtraKeysSpec() {
        String spec = mPrefs.getString(KEY_CUSTOM_EXTRA_KEYS, ExtraKeysBarView.PRESET_STANDARD);
        return (spec == null || spec.trim().isEmpty()) ? ExtraKeysBarView.PRESET_STANDARD : spec;
    }

    public void setCustomExtraKeysSpec(String spec) {
        String clean = (spec == null || spec.trim().isEmpty()) ? ExtraKeysBarView.PRESET_STANDARD : spec.trim();
        mPrefs.edit().putString(KEY_CUSTOM_EXTRA_KEYS, clean).apply();
    }

    public boolean isMaterialYouEnabled() {
        return mPrefs.getBoolean(KEY_MATERIAL_YOU, false);
    }

    public void setMaterialYouEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_MATERIAL_YOU, enabled).apply();
    }

    public boolean isBootAutostartEnabled() {
        return mPrefs.getBoolean(KEY_BOOT_AUTOSTART_ENABLED, false);
    }

    public void setBootAutostartEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_BOOT_AUTOSTART_ENABLED, enabled).apply();
    }

    public String getBootAutostartTarget() {
        String t = mPrefs.getString(KEY_BOOT_AUTOSTART_TARGET, BOOT_TARGET_AUTO);
        if (BOOT_TARGET_ROOT.equals(t) || BOOT_TARGET_PROOT.equals(t)) {
            return t;
        }
        return BOOT_TARGET_AUTO;
    }

    public void setBootAutostartTarget(String target) {
        String clean = BOOT_TARGET_AUTO;
        if (BOOT_TARGET_ROOT.equals(target) || BOOT_TARGET_PROOT.equals(target)) {
            clean = target;
        }
        mPrefs.edit().putString(KEY_BOOT_AUTOSTART_TARGET, clean).apply();
    }

    public String getBootAutostartScript() {
        return mPrefs.getString(KEY_BOOT_AUTOSTART_SCRIPT, DEFAULT_BOOT_SCRIPT);
    }

    public void setBootAutostartScript(String script) {
        mPrefs.edit().putString(KEY_BOOT_AUTOSTART_SCRIPT, script == null ? "" : script).apply();
    }

    public boolean isBootAutostartWakeLock() {
        return mPrefs.getBoolean(KEY_BOOT_AUTOSTART_WAKELOCK, true);
    }

    public void setBootAutostartWakeLock(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_BOOT_AUTOSTART_WAKELOCK, enabled).apply();
    }

    public boolean isBootAutostartKeepSession() {
        return mPrefs.getBoolean(KEY_BOOT_AUTOSTART_KEEP_SESSION, true);
    }

    public void setBootAutostartKeepSession(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_BOOT_AUTOSTART_KEEP_SESSION, enabled).apply();
    }

    public boolean isSixelEnabled() {
        return mPrefs.getBoolean(KEY_SIXEL_ENABLED, true);
    }

    public void setSixelEnabled(boolean enabled) {
        mPrefs.edit().putBoolean(KEY_SIXEL_ENABLED, enabled).apply();
    }

    public java.util.List<RootContainerManager.ContainerSpec> getCustomRootContainers() {
        return RootContainerManager.deserializeSpecs(mPrefs.getString(KEY_ROOT_CONTAINERS_V1, ""));
    }

    public void saveCustomRootContainers(java.util.List<RootContainerManager.ContainerSpec> containers) {
        mPrefs.edit().putString(KEY_ROOT_CONTAINERS_V1, RootContainerManager.serializeSpecs(containers)).apply();
    }

    public java.util.List<RootContainerManager.ContainerSpec> getAllRootContainers() {
        return RootContainerManager.mergeWithDefaultLegacy(
            getCustomRootContainers(), getChrootPath(), getEntryScriptPath());
    }

    public String getActiveRootContainerId() {
        String id = mPrefs.getString(KEY_ACTIVE_ROOT_CONTAINER_ID, RootContainerManager.DEFAULT_LEGACY_ID);
        return (id == null || id.trim().isEmpty()) ? RootContainerManager.DEFAULT_LEGACY_ID : id.trim();
    }

    public void setActiveRootContainerId(String containerId) {
        String clean = (containerId == null || containerId.trim().isEmpty())
            ? RootContainerManager.DEFAULT_LEGACY_ID
            : containerId.trim();
        mPrefs.edit().putString(KEY_ACTIVE_ROOT_CONTAINER_ID, clean).apply();
    }

    public RootContainerManager.ContainerSpec getActiveRootContainer() {
        return RootContainerManager.findById(getAllRootContainers(), getActiveRootContainerId());
    }

    public void upsertCustomRootContainer(RootContainerManager.ContainerSpec spec) {
        if (spec == null || spec.isDefaultLegacy) return;
        java.util.List<RootContainerManager.ContainerSpec> list = getCustomRootContainers();
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (spec.id.equals(list.get(i).id)) {
                list.set(i, spec);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            list.add(spec);
        }
        saveCustomRootContainers(list);
    }

    public void removeCustomRootContainer(String containerId) {
        if (containerId == null || RootContainerManager.DEFAULT_LEGACY_ID.equals(containerId)) return;
        java.util.List<RootContainerManager.ContainerSpec> list = getCustomRootContainers();
        java.util.List<RootContainerManager.ContainerSpec> kept = new java.util.ArrayList<>();
        for (RootContainerManager.ContainerSpec spec : list) {
            if (spec != null && !containerId.equals(spec.id)) {
                kept.add(spec);
            }
        }
        saveCustomRootContainers(kept);
        if (containerId.equals(getActiveRootContainerId())) {
            setActiveRootContainerId(RootContainerManager.DEFAULT_LEGACY_ID);
        }
    }

    public java.util.List<ProotSpaceManager.ProotSpaceSpec> getCustomProotSpaces() {
        return ProotSpaceManager.parseList(mPrefs.getString(KEY_PROOT_SPACES_V1, ""));
    }

    public void saveCustomProotSpaces(java.util.List<ProotSpaceManager.ProotSpaceSpec> spaces) {
        mPrefs.edit().putString(KEY_PROOT_SPACES_V1, ProotSpaceManager.serializeList(spaces)).apply();
    }

    public java.util.List<ProotSpaceManager.ProotSpaceSpec> getAllProotSpaces() {
        java.util.List<ProotSpaceManager.ProotSpaceSpec> merged = new java.util.ArrayList<>();
        merged.add(ProotSpaceManager.ProotSpaceSpec.createDefaultLegacy());
        merged.addAll(getCustomProotSpaces());
        return merged;
    }

    public String getActiveProotSpaceId() {
        String id = mPrefs.getString(KEY_ACTIVE_PROOT_SPACE_ID, ProotSpaceManager.DEFAULT_LEGACY_ID);
        return (id == null || id.trim().isEmpty()) ? ProotSpaceManager.DEFAULT_LEGACY_ID : id.trim();
    }

    public void setActiveProotSpaceId(String spaceId) {
        String clean = (spaceId == null || spaceId.trim().isEmpty())
            ? ProotSpaceManager.DEFAULT_LEGACY_ID
            : spaceId.trim();
        mPrefs.edit().putString(KEY_ACTIVE_PROOT_SPACE_ID, clean).apply();
    }

    public ProotSpaceManager.ProotSpaceSpec getActiveProotSpace() {
        String activeId = getActiveProotSpaceId();
        java.util.List<ProotSpaceManager.ProotSpaceSpec> all = getAllProotSpaces();
        for (ProotSpaceManager.ProotSpaceSpec s : all) {
            if (s.id.equals(activeId)) return s;
        }
        return all.get(0);
    }

    public void upsertCustomProotSpace(ProotSpaceManager.ProotSpaceSpec spec) {
        if (spec == null || spec.isDefaultLegacy) return;
        java.util.List<ProotSpaceManager.ProotSpaceSpec> list = new java.util.ArrayList<>(getCustomProotSpaces());
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            if (spec.id.equals(list.get(i).id)) {
                list.set(i, spec);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            list.add(spec);
        }
        saveCustomProotSpaces(list);
    }

    public void removeCustomProotSpace(String spaceId) {
        if (spaceId == null || ProotSpaceManager.DEFAULT_LEGACY_ID.equals(spaceId)) return;
        java.util.List<ProotSpaceManager.ProotSpaceSpec> list = getCustomProotSpaces();
        java.util.List<ProotSpaceManager.ProotSpaceSpec> kept = new java.util.ArrayList<>();
        for (ProotSpaceManager.ProotSpaceSpec spec : list) {
            if (spec != null && !spaceId.equals(spec.id)) {
                kept.add(spec);
            }
        }
        saveCustomProotSpaces(kept);
        if (spaceId.equals(getActiveProotSpaceId())) {
            setActiveProotSpaceId(ProotSpaceManager.DEFAULT_LEGACY_ID);
        }
        mPrefs.edit().remove(KEY_SPACE_BIND_MOUNTS_PREFIX + SpaceBindMount.spaceKey(false, spaceId)).apply();
    }

    public java.util.List<SpaceBindMount> getSpaceBindMounts(String spaceKey) {
        if (spaceKey == null || spaceKey.trim().isEmpty()) {
            return java.util.Collections.emptyList();
        }
        String raw = mPrefs.getString(KEY_SPACE_BIND_MOUNTS_PREFIX + spaceKey.trim(), "");
        return SpaceBindMount.deserializeList(raw);
    }

    public void setSpaceBindMounts(String spaceKey, java.util.List<SpaceBindMount> mounts) {
        if (spaceKey == null || spaceKey.trim().isEmpty()) return;
        String serialized = SpaceBindMount.serializeList(mounts);
        if (serialized.isEmpty()) {
            mPrefs.edit().remove(KEY_SPACE_BIND_MOUNTS_PREFIX + spaceKey.trim()).apply();
        } else {
            mPrefs.edit().putString(KEY_SPACE_BIND_MOUNTS_PREFIX + spaceKey.trim(), serialized).apply();
        }
    }

    public java.util.Set<String> getSpaceAutostartServices(String spaceKey) {
        if (spaceKey == null || spaceKey.trim().isEmpty()) {
            return java.util.Collections.emptySet();
        }
        String raw = mPrefs.getString(KEY_SPACE_AUTOSTART_SERVICES_PREFIX + spaceKey.trim(), "");
        return SpaceServiceManager.deserializeAutostartSet(raw);
    }

    public void setSpaceAutostartServices(String spaceKey, java.util.Collection<String> serviceIds) {
        if (spaceKey == null || spaceKey.trim().isEmpty()) return;
        String serialized = SpaceServiceManager.serializeAutostartSet(serviceIds);
        if (serialized.isEmpty()) {
            mPrefs.edit().remove(KEY_SPACE_AUTOSTART_SERVICES_PREFIX + spaceKey.trim()).apply();
        } else {
            mPrefs.edit().putString(KEY_SPACE_AUTOSTART_SERVICES_PREFIX + spaceKey.trim(), serialized).apply();
        }
    }

    public static byte[] serializePropertiesMap(Properties props) {
        if (props == null) return new byte[0];
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try {
            props.store(baos, "DebianTerm Settings Backup");
        } catch (IOException ignored) {
        }
        return baos.toByteArray();
    }

    public static Properties deserializePropertiesMap(byte[] bytes) {
        Properties props = new Properties();
        if (bytes == null || bytes.length == 0) return props;
        try {
            props.load(new ByteArrayInputStream(bytes));
        } catch (IOException | IllegalArgumentException ignored) {
        }
        return props;
    }

    public byte[] exportMetadataBytes() {
        Properties p = new Properties();
        p.setProperty(KEY_APP_LANGUAGE, getAppLanguage());
        p.setProperty(KEY_COLOR_SCHEME, getColorSchemeId());
        p.setProperty(KEY_FONT_SIZE_PX, Integer.toString(getFontSizePx()));
        p.setProperty(KEY_FONT_ID, getFontId());
        p.setProperty(KEY_EXTRA_KEYS_MODE, getExtraKeysMode());
        p.setProperty(KEY_CUSTOM_EXTRA_KEYS, getCustomExtraKeysSpec());
        p.setProperty(KEY_MATERIAL_YOU, Boolean.toString(isMaterialYouEnabled()));
        p.setProperty(KEY_HAPTIC_ENABLED, Boolean.toString(isHapticEnabled()));
        p.setProperty(KEY_AUTO_WAKELOCK, Boolean.toString(isAutoWakeLockEnabled()));
        p.setProperty(KEY_SOFT_KEYBOARD_PAN_MAIN_SCREEN, Boolean.toString(isSoftKeyboardPanMainScreen()));
        p.setProperty(KEY_LAUNCH_UI_MODE, getLaunchUiMode());
        p.setProperty(KEY_DESKTOP_ENV, getDesktopEnv());
        p.setProperty(KEY_GUI_BACKEND, getGuiBackend());
        p.setProperty(KEY_GUI_RESOLUTION, getGuiResolution());
        p.setProperty(KEY_GUI_ORIENTATION, getGuiOrientation());
        p.setProperty(KEY_BOOT_AUTOSTART_ENABLED, Boolean.toString(isBootAutostartEnabled()));
        p.setProperty(KEY_BOOT_AUTOSTART_TARGET, getBootAutostartTarget());
        p.setProperty(KEY_BOOT_AUTOSTART_SCRIPT, getBootAutostartScript());
        p.setProperty(KEY_BOOT_AUTOSTART_WAKELOCK, Boolean.toString(isBootAutostartWakeLock()));
        p.setProperty(KEY_BOOT_AUTOSTART_KEEP_SESSION, Boolean.toString(isBootAutostartKeepSession()));
        p.setProperty(KEY_SIXEL_ENABLED, Boolean.toString(isSixelEnabled()));
        p.setProperty(KEY_SNIPPETS_DATA, SnippetManager.serialize(getSnippets()));
        p.setProperty(KEY_ROOT_CONTAINERS_V1, RootContainerManager.serializeSpecs(getCustomRootContainers()));
        p.setProperty(KEY_ACTIVE_ROOT_CONTAINER_ID, getActiveRootContainerId());
        p.setProperty(KEY_PROOT_SPACES_V1, ProotSpaceManager.serializeList(getCustomProotSpaces()));
        p.setProperty(KEY_ACTIVE_PROOT_SPACE_ID, getActiveProotSpaceId());
        return serializePropertiesMap(p);
    }

    public boolean importMetadataBytes(byte[] bytes) {
        Properties p = deserializePropertiesMap(bytes);
        if (p.isEmpty()) return false;
        if (p.containsKey(KEY_APP_LANGUAGE)) setAppLanguage(p.getProperty(KEY_APP_LANGUAGE));
        if (p.containsKey(KEY_COLOR_SCHEME)) setColorSchemeId(p.getProperty(KEY_COLOR_SCHEME));
        if (p.containsKey(KEY_FONT_SIZE_PX)) {
            try {
                setFontSizePx(Integer.parseInt(p.getProperty(KEY_FONT_SIZE_PX).trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        if (p.containsKey(KEY_FONT_ID)) setFontId(p.getProperty(KEY_FONT_ID));
        if (p.containsKey(KEY_EXTRA_KEYS_MODE)) setExtraKeysMode(p.getProperty(KEY_EXTRA_KEYS_MODE));
        if (p.containsKey(KEY_CUSTOM_EXTRA_KEYS)) setCustomExtraKeysSpec(p.getProperty(KEY_CUSTOM_EXTRA_KEYS));
        if (p.containsKey(KEY_MATERIAL_YOU)) setMaterialYouEnabled(Boolean.parseBoolean(p.getProperty(KEY_MATERIAL_YOU)));
        if (p.containsKey(KEY_HAPTIC_ENABLED)) setHapticEnabled(Boolean.parseBoolean(p.getProperty(KEY_HAPTIC_ENABLED)));
        if (p.containsKey(KEY_AUTO_WAKELOCK)) setAutoWakeLockEnabled(Boolean.parseBoolean(p.getProperty(KEY_AUTO_WAKELOCK)));
        if (p.containsKey(KEY_SOFT_KEYBOARD_PAN_MAIN_SCREEN)) {
            setSoftKeyboardPanMainScreen(Boolean.parseBoolean(p.getProperty(KEY_SOFT_KEYBOARD_PAN_MAIN_SCREEN)));
        }
        if (p.containsKey(KEY_LAUNCH_UI_MODE)) setLaunchUiMode(p.getProperty(KEY_LAUNCH_UI_MODE));
        if (p.containsKey(KEY_DESKTOP_ENV)) setDesktopEnv(p.getProperty(KEY_DESKTOP_ENV));
        if (p.containsKey(KEY_GUI_BACKEND)) setGuiBackend(p.getProperty(KEY_GUI_BACKEND));
        if (p.containsKey(KEY_GUI_RESOLUTION)) setGuiResolution(p.getProperty(KEY_GUI_RESOLUTION));
        if (p.containsKey(KEY_GUI_ORIENTATION)) setGuiOrientation(p.getProperty(KEY_GUI_ORIENTATION));
        if (p.containsKey(KEY_BOOT_AUTOSTART_ENABLED)) {
            setBootAutostartEnabled(Boolean.parseBoolean(p.getProperty(KEY_BOOT_AUTOSTART_ENABLED)));
        }
        if (p.containsKey(KEY_BOOT_AUTOSTART_TARGET)) setBootAutostartTarget(p.getProperty(KEY_BOOT_AUTOSTART_TARGET));
        if (p.containsKey(KEY_BOOT_AUTOSTART_SCRIPT)) setBootAutostartScript(p.getProperty(KEY_BOOT_AUTOSTART_SCRIPT));
        if (p.containsKey(KEY_BOOT_AUTOSTART_WAKELOCK)) {
            setBootAutostartWakeLock(Boolean.parseBoolean(p.getProperty(KEY_BOOT_AUTOSTART_WAKELOCK)));
        }
        if (p.containsKey(KEY_BOOT_AUTOSTART_KEEP_SESSION)) {
            setBootAutostartKeepSession(Boolean.parseBoolean(p.getProperty(KEY_BOOT_AUTOSTART_KEEP_SESSION)));
        }
        if (p.containsKey(KEY_SIXEL_ENABLED)) {
            setSixelEnabled(Boolean.parseBoolean(p.getProperty(KEY_SIXEL_ENABLED)));
        }
        if (p.containsKey(KEY_SNIPPETS_DATA)) {
            saveSnippets(SnippetManager.deserialize(p.getProperty(KEY_SNIPPETS_DATA)));
        }
        if (p.containsKey(KEY_ROOT_CONTAINERS_V1)) {
            saveCustomRootContainers(RootContainerManager.deserializeSpecs(p.getProperty(KEY_ROOT_CONTAINERS_V1)));
        }
        if (p.containsKey(KEY_ACTIVE_ROOT_CONTAINER_ID)) {
            setActiveRootContainerId(p.getProperty(KEY_ACTIVE_ROOT_CONTAINER_ID));
        }
        if (p.containsKey(KEY_PROOT_SPACES_V1)) {
            saveCustomProotSpaces(ProotSpaceManager.parseList(p.getProperty(KEY_PROOT_SPACES_V1)));
        }
        if (p.containsKey(KEY_ACTIVE_PROOT_SPACE_ID)) {
            setActiveProotSpaceId(p.getProperty(KEY_ACTIVE_PROOT_SPACE_ID));
        }
        return true;
    }

    public boolean isProotDisableSeccomp() {
        return mPrefs.getBoolean(KEY_PROOT_DISABLE_SECCOMP, false);
    }

    public void setProotDisableSeccomp(boolean disabled) {
        mPrefs.edit().putBoolean(KEY_PROOT_DISABLE_SECCOMP, disabled).apply();
    }

    public String getLaunchUiMode() {
        String m = mPrefs.getString(KEY_LAUNCH_UI_MODE, UI_MODE_CLI);
        return UI_MODE_GUI.equals(m) ? UI_MODE_GUI : UI_MODE_CLI;
    }

    public void setLaunchUiMode(String mode) {
        mPrefs.edit().putString(KEY_LAUNCH_UI_MODE, UI_MODE_GUI.equals(mode) ? UI_MODE_GUI : UI_MODE_CLI).apply();
    }

    public String getDesktopEnv() {
        String d = mPrefs.getString(KEY_DESKTOP_ENV, DesktopManager.DESKTOP_XFCE);
        return DesktopManager.DESKTOP_LXDE.equals(d) ? DesktopManager.DESKTOP_LXDE : DesktopManager.DESKTOP_XFCE;
    }

    public void setDesktopEnv(String env) {
        mPrefs.edit().putString(KEY_DESKTOP_ENV,
            DesktopManager.DESKTOP_LXDE.equals(env) ? DesktopManager.DESKTOP_LXDE : DesktopManager.DESKTOP_XFCE).apply();
    }

    public String getGuiBackend() {
        String b = mPrefs.getString(KEY_GUI_BACKEND, DesktopManager.BACKEND_TERMUX_X11);
        return DesktopManager.BACKEND_VNC.equals(b) ? DesktopManager.BACKEND_VNC : DesktopManager.BACKEND_TERMUX_X11;
    }

    public void setGuiBackend(String backend) {
        mPrefs.edit().putString(KEY_GUI_BACKEND,
            DesktopManager.BACKEND_TERMUX_X11.equals(backend) ? DesktopManager.BACKEND_TERMUX_X11 : DesktopManager.BACKEND_VNC).apply();
    }

    public String getGuiResolution() {
        String r = mPrefs.getString(KEY_GUI_RESOLUTION, ALL_GUI_RESOLUTIONS[0]);
        for (String valid : ALL_GUI_RESOLUTIONS) {
            if (valid.equals(r)) return valid;
        }
        return ALL_GUI_RESOLUTIONS[0];
    }

    public void setGuiResolution(String res) {
        String chosen = ALL_GUI_RESOLUTIONS[0];
        for (String valid : ALL_GUI_RESOLUTIONS) {
            if (valid.equals(res)) {
                chosen = valid;
                break;
            }
        }
        mPrefs.edit().putString(KEY_GUI_RESOLUTION, chosen).apply();
    }

    public static String getGuiResolutionDisplayLabel(String resOpt) {
        return GUI_RESOLUTION_FIT.equals(resOpt) ? AppI18n.tr("Ajustar", "Fit") : resOpt;
    }

    public String getGuiOrientation() {
        String o = mPrefs.getString(KEY_GUI_ORIENTATION, GUI_ORIENTATION_AUTO);
        if (GUI_ORIENTATION_PORTRAIT.equals(o) || GUI_ORIENTATION_LANDSCAPE.equals(o)) {
            return o;
        }
        return GUI_ORIENTATION_AUTO;
    }

    public void setGuiOrientation(String orientation) {
        String chosen = GUI_ORIENTATION_AUTO;
        if (GUI_ORIENTATION_PORTRAIT.equals(orientation) || GUI_ORIENTATION_LANDSCAPE.equals(orientation)) {
            chosen = orientation;
        }
        mPrefs.edit().putString(KEY_GUI_ORIENTATION, chosen).apply();
    }

    private static String sanitizePath(String raw) {
        String trimmed = raw.trim();
        while (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public static String getFontDisplayName(String fontId) {
        if (FONT_SYSTEM_MONO.equals(fontId)) {
            return AppI18n.tr("Monospace del sistema (Android)", "System Monospace (Android)");
        }
        if (FONT_CUSTOM.equals(fontId)) {
            return AppI18n.tr("Fuente personalizada (.ttf / .otf)", "Custom font (.ttf / .otf)");
        }
        return AppI18n.tr("MesloLGS Nerd Font (Integrada • iconos)", "MesloLGS Nerd Font (Built-in • icons)");
    }

    public static String[] getAllFontDisplayNames() {
        String[] out = new String[ALL_FONT_IDS.length];
        for (int i = 0; i < ALL_FONT_IDS.length; i++) {
            out[i] = getFontDisplayName(ALL_FONT_IDS[i]);
        }
        return out;
    }

    public static String[] getAllSchemeDisplayNames() {
        String[] out = new String[ALL_SCHEME_IDS.length];
        for (int i = 0; i < ALL_SCHEME_IDS.length; i++) {
            out[i] = getSchemeDisplayName(ALL_SCHEME_IDS[i]);
        }
        return out;
    }

    public static String getSchemeDisplayName(String schemeId) {
        if (SCHEME_AMOLED.equals(schemeId)) {
            return AppI18n.tr("AMOLED Negro Puro", "AMOLED Pure Black");
        }
        if (SCHEME_CATPPUCCIN.equals(schemeId)) {
            return "Catppuccin Mocha";
        }
        if (SCHEME_GRUVBOX.equals(schemeId)) {
            return "Gruvbox Dark";
        }
        if (SCHEME_SOLARIZED_LIGHT.equals(schemeId)) {
            return "Solarized Light";
        }
        return AppI18n.tr("Debian Dark (Por defecto)", "Debian Dark (Default)");
    }

    public static int getBackgroundColorInt(String schemeId) {
        Properties props = getColorProperties(schemeId);
        return Color.parseColor(props.getProperty("background", "#0D1117"));
    }

    public static int getForegroundColorInt(String schemeId) {
        Properties props = getColorProperties(schemeId);
        return Color.parseColor(props.getProperty("foreground", "#E6EDF3"));
    }

    public static boolean isLightScheme(String schemeId) {
        return SCHEME_SOLARIZED_LIGHT.equals(schemeId);
    }

    public static Properties getColorProperties(String schemeId) {
        Properties p = new Properties();
        if (SCHEME_AMOLED.equals(schemeId)) {
            p.setProperty("background", "#000000");
            p.setProperty("foreground", "#F0F6FC");
            p.setProperty("cursor", "#FF2A7A");
            p.setProperty("color0", "#161B22");
            p.setProperty("color1", "#FF6B6B");
            p.setProperty("color2", "#51CF66");
            p.setProperty("color3", "#FCC419");
            p.setProperty("color4", "#4DABF7");
            p.setProperty("color5", "#CC5DE8");
            p.setProperty("color6", "#22B8CF");
            p.setProperty("color7", "#D0D7DE");
            p.setProperty("color8", "#6E7681");
            p.setProperty("color9", "#FF8787");
            p.setProperty("color10", "#69DB7C");
            p.setProperty("color11", "#FFD43B");
            p.setProperty("color12", "#74C0FC");
            p.setProperty("color13", "#DA77F2");
            p.setProperty("color14", "#3BC9DB");
            p.setProperty("color15", "#FFFFFF");
            return p;
        }
        if (SCHEME_CATPPUCCIN.equals(schemeId)) {
            p.setProperty("background", "#1E1E2E");
            p.setProperty("foreground", "#CDD6F4");
            p.setProperty("cursor", "#F5E0DC");
            p.setProperty("color0", "#45475A");
            p.setProperty("color1", "#F38BA8");
            p.setProperty("color2", "#A6E3A1");
            p.setProperty("color3", "#F9E2AF");
            p.setProperty("color4", "#89B4FA");
            p.setProperty("color5", "#F5C2E7");
            p.setProperty("color6", "#94E2D5");
            p.setProperty("color7", "#BAC2DE");
            p.setProperty("color8", "#585B70");
            p.setProperty("color9", "#F38BA8");
            p.setProperty("color10", "#A6E3A1");
            p.setProperty("color11", "#F9E2AF");
            p.setProperty("color12", "#89B4FA");
            p.setProperty("color13", "#F5C2E7");
            p.setProperty("color14", "#94E2D5");
            p.setProperty("color15", "#A6ADC8");
            return p;
        }
        if (SCHEME_GRUVBOX.equals(schemeId)) {
            p.setProperty("background", "#1D2021");
            p.setProperty("foreground", "#EBDBB2");
            p.setProperty("cursor", "#FE8019");
            p.setProperty("color0", "#282828");
            p.setProperty("color1", "#CC241D");
            p.setProperty("color2", "#98971A");
            p.setProperty("color3", "#D79921");
            p.setProperty("color4", "#458588");
            p.setProperty("color5", "#B16286");
            p.setProperty("color6", "#689D6A");
            p.setProperty("color7", "#A89984");
            p.setProperty("color8", "#928374");
            p.setProperty("color9", "#FB4934");
            p.setProperty("color10", "#B8BB26");
            p.setProperty("color11", "#FABD2F");
            p.setProperty("color12", "#83A598");
            p.setProperty("color13", "#D3869B");
            p.setProperty("color14", "#8EC07C");
            p.setProperty("color15", "#EBDBB2");
            return p;
        }
        if (SCHEME_SOLARIZED_LIGHT.equals(schemeId)) {
            p.setProperty("background", "#FDF6E3");
            p.setProperty("foreground", "#586E75");
            p.setProperty("cursor", "#D70A53");
            p.setProperty("color0", "#073642");
            p.setProperty("color1", "#DC322F");
            p.setProperty("color2", "#859900");
            p.setProperty("color3", "#B58900");
            p.setProperty("color4", "#268BD2");
            p.setProperty("color5", "#D33682");
            p.setProperty("color6", "#2AA198");
            p.setProperty("color7", "#EEE8D5");
            p.setProperty("color8", "#002B36");
            p.setProperty("color9", "#CB4B16");
            p.setProperty("color10", "#586E75");
            p.setProperty("color11", "#657B83");
            p.setProperty("color12", "#839496");
            p.setProperty("color13", "#6C71C4");
            p.setProperty("color14", "#93A1A1");
            p.setProperty("color15", "#FDF6E3");
            return p;
        }

        // Default: Debian Dark
        p.setProperty("background", "#0D1117");
        p.setProperty("foreground", "#E6EDF3");
        p.setProperty("cursor", "#D70A53");
        p.setProperty("color0", "#21262D");
        p.setProperty("color1", "#FF7B72");
        p.setProperty("color2", "#3FB950");
        p.setProperty("color3", "#D29922");
        p.setProperty("color4", "#58A6FF");
        p.setProperty("color5", "#BC8CFF");
        p.setProperty("color6", "#39C5CF");
        p.setProperty("color7", "#B1BAC4");
        p.setProperty("color8", "#6E7681");
        p.setProperty("color9", "#FFA198");
        p.setProperty("color10", "#56D364");
        p.setProperty("color11", "#E3B341");
        p.setProperty("color12", "#79C0FF");
        p.setProperty("color13", "#D2A8FF");
        p.setProperty("color14", "#56D4DD");
        p.setProperty("color15", "#F0F6FC");
        return p;
    }
}
