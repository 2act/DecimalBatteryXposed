package io.github.hypnos.decimalbattery;

import android.content.Context;
import android.content.SharedPreferences;

/** Shared preference keys and immutable runtime configuration. */
public final class ModuleConfig {
    public static final String MODULE_PACKAGE = "io.github.hypnos.decimalbattery";
    public static final String PREFS_NAME = "decimal_battery_settings";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_DECIMALS = "decimal_places";
    public static final String KEY_FONT_SCALE = "font_scale_percent";
    public static final String KEY_FONT_STYLE = "font_style";
    public static final String KEY_SHOW_PERCENT = "show_percent_symbol";
    public static final String KEY_FALLBACK_HOOK = "fallback_hook";
    public static final String KEY_DEBUG_LOG = "debug_log";

    public static final int DEFAULT_DECIMALS = 1;
    public static final int DEFAULT_FONT_SCALE = 100;
    public static final String DEFAULT_FONT_STYLE = "system";

    private static volatile boolean lastOpenWasWorldReadable;

    private ModuleConfig() {}

    @SuppressWarnings("deprecation")
    public static SharedPreferences openForUi(Context context) {
        try {
            SharedPreferences preferences = context.getSharedPreferences(
                    PREFS_NAME, Context.MODE_WORLD_READABLE);
            lastOpenWasWorldReadable = true;
            return preferences;
        } catch (SecurityException ignored) {
            // This happens when the module is not enabled/loaded yet. The UI still remains usable,
            // but the user should enable the module and reopen it before expecting SystemUI to read it.
            lastOpenWasWorldReadable = false;
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
    }

    public static boolean wasWorldReadableOpenSuccessful() {
        return lastOpenWasWorldReadable;
    }

    public static RuntimeConfig from(SharedPreferences preferences) {
        if (preferences == null) return RuntimeConfig.defaults();
        try {
            return new RuntimeConfig(
                    preferences.getBoolean(KEY_ENABLED, true),
                    clamp(preferences.getInt(KEY_DECIMALS, DEFAULT_DECIMALS), 0, 3),
                    clamp(preferences.getInt(KEY_FONT_SCALE, DEFAULT_FONT_SCALE), 70, 140),
                    normalizeFontStyle(preferences.getString(KEY_FONT_STYLE, DEFAULT_FONT_STYLE)),
                    preferences.getBoolean(KEY_SHOW_PERCENT, true),
                    preferences.getBoolean(KEY_FALLBACK_HOOK, false),
                    preferences.getBoolean(KEY_DEBUG_LOG, false)
            );
        } catch (Throwable ignored) {
            return RuntimeConfig.defaults();
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String normalizeFontStyle(String style) {
        if (style == null) return DEFAULT_FONT_STYLE;
        switch (style) {
            case "normal":
            case "medium":
            case "bold":
            case "monospace":
            case "system":
                return style;
            default:
                return DEFAULT_FONT_STYLE;
        }
    }

    public static final class RuntimeConfig {
        public final boolean enabled;
        public final int decimals;
        public final int fontScalePercent;
        public final String fontStyle;
        public final boolean showPercentSymbol;
        public final boolean fallbackHook;
        public final boolean debugLog;

        public RuntimeConfig(boolean enabled,
                             int decimals,
                             int fontScalePercent,
                             String fontStyle,
                             boolean showPercentSymbol,
                             boolean fallbackHook,
                             boolean debugLog) {
            this.enabled = enabled;
            this.decimals = decimals;
            this.fontScalePercent = fontScalePercent;
            this.fontStyle = fontStyle;
            this.showPercentSymbol = showPercentSymbol;
            this.fallbackHook = fallbackHook;
            this.debugLog = debugLog;
        }

        public static RuntimeConfig defaults() {
            return new RuntimeConfig(true, DEFAULT_DECIMALS, DEFAULT_FONT_SCALE,
                    DEFAULT_FONT_STYLE, true, false, false);
        }

        @Override
        public String toString() {
            return "enabled=" + enabled
                    + ", decimals=" + decimals
                    + ", fontScale=" + fontScalePercent
                    + ", fontStyle=" + fontStyle
                    + ", percentSymbol=" + showPercentSymbol
                    + ", fallback=" + fallbackHook
                    + ", debug=" + debugLog;
        }
    }
}
