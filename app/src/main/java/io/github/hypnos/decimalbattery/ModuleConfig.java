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
    public static final String KEY_DEBUG_TARGET_INDEX = "debug_target_index";
    public static final String KEY_DEBUG_TARGET_VALUE = "debug_target_value";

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
        } catch (Throwable ignored) {
            // Android 7+ normally throws SecurityException. Some vendor frameworks wrap or replace
            // it with another RuntimeException, so never let preference mode selection crash the UI.
            lastOpenWasWorldReadable = false;
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        }
    }

    /**
     * Migrates settings left by older builds and repairs keys whose stored type is incompatible.
     * SharedPreferences getters throw ClassCastException when an old build used a different type.
     */
    public static void sanitizeForUi(SharedPreferences preferences) {
        if (preferences == null) return;
        try {
            java.util.Map<String, ?> all = preferences.getAll();
            SharedPreferences.Editor editor = preferences.edit();
            putBoolean(editor, all, KEY_ENABLED, true);
            putInt(editor, all, KEY_DECIMALS, DEFAULT_DECIMALS, 0, 3);
            putInt(editor, all, KEY_FONT_SCALE, DEFAULT_FONT_SCALE, 70, 140);
            putString(editor, all, KEY_FONT_STYLE, DEFAULT_FONT_STYLE);
            putBoolean(editor, all, KEY_SHOW_PERCENT, true);
            putBoolean(editor, all, KEY_FALLBACK_HOOK, false);
            putBoolean(editor, all, KEY_DEBUG_LOG, false);
            putInt(editor, all, KEY_DEBUG_TARGET_INDEX, -1, -1, 200);
            putInt(editor, all, KEY_DEBUG_TARGET_VALUE, 100, 0, 100);
            editor.commit();
        } catch (Throwable ignored) {
            try {
                preferences.edit().clear()
                        .putBoolean(KEY_ENABLED, true)
                        .putInt(KEY_DECIMALS, DEFAULT_DECIMALS)
                        .putInt(KEY_FONT_SCALE, DEFAULT_FONT_SCALE)
                        .putString(KEY_FONT_STYLE, DEFAULT_FONT_STYLE)
                        .putBoolean(KEY_SHOW_PERCENT, true)
                        .putBoolean(KEY_FALLBACK_HOOK, false)
                        .putBoolean(KEY_DEBUG_LOG, false)
                        .putInt(KEY_DEBUG_TARGET_INDEX, -1)
                        .putInt(KEY_DEBUG_TARGET_VALUE, 100)
                        .commit();
            } catch (Throwable ignoredAgain) {
                // The recovery Activity can still open with in-memory defaults.
            }
        }
    }

    private static void putBoolean(SharedPreferences.Editor editor, java.util.Map<String, ?> all,
                                   String key, boolean fallback) {
        Object value = all.get(key);
        if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
        else if (value instanceof Number) editor.putBoolean(key, ((Number) value).intValue() != 0);
        else if (value instanceof String) editor.putBoolean(key,
                Boolean.parseBoolean(((String) value).trim()));
        else editor.putBoolean(key, fallback);
    }

    private static void putInt(SharedPreferences.Editor editor, java.util.Map<String, ?> all,
                               String key, int fallback, int min, int max) {
        Object value = all.get(key);
        int parsed = fallback;
        try {
            if (value instanceof Number) parsed = ((Number) value).intValue();
            else if (value instanceof String) parsed = Integer.parseInt(((String) value).trim());
        } catch (Throwable ignored) {
            parsed = fallback;
        }
        editor.putInt(key, clamp(parsed, min, max));
    }

    private static void putString(SharedPreferences.Editor editor, java.util.Map<String, ?> all,
                                  String key, String fallback) {
        Object value = all.get(key);
        editor.putString(key, value == null ? fallback : String.valueOf(value));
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
                    preferences.getBoolean(KEY_DEBUG_LOG, false),
                    clamp(preferences.getInt(KEY_DEBUG_TARGET_INDEX, -1), -1, 200),
                    clamp(preferences.getInt(KEY_DEBUG_TARGET_VALUE, 100), 0, 100)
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
        public final int debugTargetIndex;
        public final int debugTargetValue;

        public RuntimeConfig(boolean enabled,
                             int decimals,
                             int fontScalePercent,
                             String fontStyle,
                             boolean showPercentSymbol,
                             boolean fallbackHook,
                             boolean debugLog,
                             int debugTargetIndex,
                             int debugTargetValue) {
            this.enabled = enabled;
            this.decimals = decimals;
            this.fontScalePercent = fontScalePercent;
            this.fontStyle = fontStyle;
            this.showPercentSymbol = showPercentSymbol;
            this.fallbackHook = fallbackHook;
            this.debugLog = debugLog;
            this.debugTargetIndex = debugTargetIndex;
            this.debugTargetValue = debugTargetValue;
        }

        public static RuntimeConfig defaults() {
            return new RuntimeConfig(true, DEFAULT_DECIMALS, DEFAULT_FONT_SCALE,
                    DEFAULT_FONT_STYLE, true, false, false, -1, 100);
        }

        @Override
        public String toString() {
            return "enabled=" + enabled
                    + ", decimals=" + decimals
                    + ", fontScale=" + fontScalePercent
                    + ", fontStyle=" + fontStyle
                    + ", percentSymbol=" + showPercentSymbol
                    + ", fallback=" + fallbackHook
                    + ", debug=" + debugLog
                    + ", debugTarget=" + debugTargetIndex
                    + ", debugValue=" + debugTargetValue;
        }
    }
}
