package com.debianchroot.term;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.LocaleList;

import java.util.Locale;

/**
 * Zero-dependency bilingual (Spanish / English) localization engine for DebianTerm.
 *
 * <p>Synchronizes Android resource locales ({@code res/values} / {@code res/values-es}) via
 * {@link #wrapContext(Context)} while also providing lightweight {@link #tr(String, String)}
 * helpers usable from both Android UI components and pure-JVM unit tests ({@code VerifyAll}).
 */
public final class AppI18n {

    public static final String LANG_SYSTEM = "system";
    public static final String LANG_ES = "es";
    public static final String LANG_EN = "en";

    private static volatile String sConfiguredLanguage = LANG_SYSTEM;

    private AppI18n() {}

    /** Normalizes any stored/user language tag to {@code system}, {@code es}, or {@code en}. */
    public static String normalizeLanguage(String lang) {
        if (lang == null) return LANG_SYSTEM;
        String lower = lang.trim().toLowerCase(Locale.US);
        if (LANG_ES.equals(lower) || lower.startsWith("es-") || lower.startsWith("es_")) {
            return LANG_ES;
        }
        if (LANG_EN.equals(lower) || lower.startsWith("en-") || lower.startsWith("en_")) {
            return LANG_EN;
        }
        return LANG_SYSTEM;
    }

    /** Updates the in-memory active language preference. */
    public static void setLanguage(String lang) {
        sConfiguredLanguage = normalizeLanguage(lang);
    }

    /** Returns the currently configured preference ({@code system}, {@code es}, or {@code en}). */
    public static String getConfiguredLanguage() {
        return sConfiguredLanguage;
    }

    /** Detects the host OS system locale without being masked by in-app overrides. */
    public static Locale getSystemLocale() {
        try {
            Resources sysRes = Resources.getSystem();
            if (sysRes != null) {
                Configuration cfg = sysRes.getConfiguration();
                if (cfg != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        LocaleList list = cfg.getLocales();
                        if (list != null && !list.isEmpty()) {
                            return list.get(0);
                        }
                    } else if (cfg.locale != null) {
                        return cfg.locale;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Pure-JVM test environment where android.jar stubs throw RuntimeException.
        }
        Locale def = Locale.getDefault();
        return def != null ? def : Locale.US;
    }

    /** Resolves a configured preference into the effective language ({@code es} or {@code en}). */
    public static String resolveEffectiveLanguage(String configured) {
        String norm = normalizeLanguage(configured);
        if (LANG_ES.equals(norm)) return LANG_ES;
        if (LANG_EN.equals(norm)) return LANG_EN;
        Locale sys = getSystemLocale();
        String lang = sys != null ? sys.getLanguage() : "";
        return (lang != null && lang.toLowerCase(Locale.US).startsWith("es")) ? LANG_ES : LANG_EN;
    }

    /** Returns the effective active language ({@code es} or {@code en}). */
    public static String getEffectiveLanguage() {
        return resolveEffectiveLanguage(sConfiguredLanguage);
    }

    /** Returns {@code true} when the active UI language is Spanish. */
    public static boolean isSpanish() {
        return LANG_ES.equals(getEffectiveLanguage());
    }

    /** Returns {@code es} when Spanish is active, or {@code en} otherwise. */
    public static String tr(String es, String en) {
        return isSpanish() ? es : en;
    }

    /** Formats a localized string using the active locale (never crashes UI on format error). */
    public static String trf(String esFmt, String enFmt, Object... args) {
        boolean es = isSpanish();
        String fmt = es ? esFmt : enFmt;
        if (fmt == null) return "";
        Locale loc = es ? new Locale(LANG_ES) : Locale.US;
        try {
            return String.format(loc, fmt, args);
        } catch (java.util.IllegalFormatException e) {
            return fmt;
        }
    }

    /** Returns a localized display label for a stored language option. */
    public static String getLanguageDisplayName(String langCode) {
        String norm = normalizeLanguage(langCode);
        if (LANG_ES.equals(norm)) return "Español";
        if (LANG_EN.equals(norm)) return "English";
        return tr("Automático (Sistema)", "Automatic (System)");
    }

    /**
     * Wraps an Android base {@link Context} (from {@code attachBaseContext}) with the stored
     * language preference so both {@code R.string.*} and {@link #tr(String, String)} match.
     */
    public static Context wrapContext(Context base) {
        if (base == null) return null;
        String stored = LANG_SYSTEM;
        try {
            SharedPreferences prefs = base.getSharedPreferences(TerminalSettings.PREFS_NAME, Context.MODE_PRIVATE);
            stored = prefs.getString(TerminalSettings.KEY_APP_LANGUAGE, LANG_SYSTEM);
        } catch (Throwable ignored) {
        }
        setLanguage(stored);
        return createLocalizedContext(base, getEffectiveLanguage());
    }

    /** Creates a configuration-updated context for an explicit effective language ({@code es}/{@code en}). */
    public static Context createLocalizedContext(Context base, String effectiveLang) {
        if (base == null) return null;
        try {
            Locale target = LANG_ES.equals(effectiveLang) ? new Locale(LANG_ES) : Locale.US;
            Configuration config = new Configuration(base.getResources().getConfiguration());
            config.setLocale(target);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                config.setLocales(new LocaleList(target));
            }
            return base.createConfigurationContext(config);
        } catch (Throwable ignored) {
            return base;
        }
    }
}
