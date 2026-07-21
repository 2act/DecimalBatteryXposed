package io.github.hypnos.decimalbattery;

import android.content.Context;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.util.Log;
import android.util.TypedValue;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed entry point. All file access and preference reloads run on a daemon worker.
 * Hook callbacks never perform sysfs or preference I/O and are protected by a circuit breaker.
 */
public final class DecimalBatteryHook implements IXposedHookLoadPackage {
    private static final String TAG = "DecimalBattery";
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String EXTRA_ORIGINAL_SIZE = TAG + ".originalSize";
    private static final String EXTRA_ORIGINAL_TYPEFACE = TAG + ".originalTypeface";
    private static final String EXTRA_APPLIED_FONT_KEY = TAG + ".appliedFontKey";

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean RUNTIME_DISABLED = new AtomicBoolean(false);
    private static final AtomicBoolean SENSOR_REFRESH_QUEUED = new AtomicBoolean(false);
    private static final ThreadLocal<Boolean> INTERNAL_SET_TEXT = new ThreadLocal<>();
    private static final ScheduledExecutorService WORKER = Executors.newSingleThreadScheduledExecutor(
            new LowPriorityDaemonFactory());

    private static final ConcurrentHashMap<Class<?>, ViewAccessor> VIEW_ACCESSORS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, LevelAccessor> LEVEL_ACCESSORS =
            new ConcurrentHashMap<>();

    private static volatile ModuleConfig.RuntimeConfig config = ModuleConfig.RuntimeConfig.defaults();
    private static volatile XSharedPreferences preferences;
    private static volatile SensorSnapshot sensorSnapshot = SensorSnapshot.invalid();

    private static final Object ESTIMATOR_LOCK = new Object();
    private static int anchorLevel = -1;
    private static long anchorCounter = Long.MIN_VALUE;
    private static long lastCounter = Long.MIN_VALUE;
    private static double lastDisplayed = -1;
    private static String lastStatus = "Unknown";

    private static final AtomicInteger failureCount = new AtomicInteger(0);
    private static final AtomicInteger slowCount = new AtomicInteger(0);
    private static volatile long failureWindowStart = 0L;
    private static volatile long lastRateLimitedLog = 0L;
    private static volatile long lastDebugLog = 0L;
    private static volatile long lastPreferenceCheck = 0L;
    private static volatile long slowWindowStart = 0L;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!SYSTEM_UI.equals(lpparam.packageName)) return;
        // Avoid duplicate hooks in auxiliary SystemUI processes.
        if (lpparam.processName != null && !SYSTEM_UI.equals(lpparam.processName)) return;
        if (!INSTALLED.compareAndSet(false, true)) return;

        try {
            initPreferences();

            boolean directHook = hookBatteryMeterView(lpparam.classLoader);
            boolean fallbackHook = config.fallbackHook && hookTargetedTextViewFallback();

            if (!directHook && !fallbackHook) {
                logError("No compatible hook found. No worker was started and SystemUI is untouched.");
            } else {
                startBackgroundRefresh();
                logInfo("Hooks installed safely. direct=" + directHook
                        + ", fallback=" + fallbackHook + ", " + config);
            }
        } catch (Throwable t) {
            RUNTIME_DISABLED.set(true);
            logThrowable("Initialization failed; runtime disabled without changing SystemUI", t);
        }
    }

    private static void initPreferences() {
        try {
            XSharedPreferences p = new XSharedPreferences(
                    ModuleConfig.MODULE_PACKAGE, ModuleConfig.PREFS_NAME);
            if (p.getFile() != null && p.getFile().canRead()) {
                preferences = p;
                config = readRuntimeConfig(p);
                logInfo("Preferences loaded: " + config);
            } else {
                preferences = p;
                config = ModuleConfig.RuntimeConfig.defaults();
                logInfo("Preferences are not readable yet; using safe defaults.");
            }
        } catch (Throwable t) {
            preferences = null;
            config = ModuleConfig.RuntimeConfig.defaults();
            logThrowable("Preference initialization failed; using safe defaults", t);
        }
    }

    private static ModuleConfig.RuntimeConfig readRuntimeConfig(XSharedPreferences p) {
        if (p == null) return ModuleConfig.RuntimeConfig.defaults();
        try {
            return new ModuleConfig.RuntimeConfig(
                    p.getBoolean(ModuleConfig.KEY_ENABLED, true),
                    clamp(p.getInt(ModuleConfig.KEY_DECIMALS, ModuleConfig.DEFAULT_DECIMALS), 0, 3),
                    clamp(p.getInt(ModuleConfig.KEY_FONT_SCALE, ModuleConfig.DEFAULT_FONT_SCALE), 70, 140),
                    normalizeFontStyle(p.getString(ModuleConfig.KEY_FONT_STYLE,
                            ModuleConfig.DEFAULT_FONT_STYLE)),
                    p.getBoolean(ModuleConfig.KEY_SHOW_PERCENT, true),
                    p.getBoolean(ModuleConfig.KEY_FALLBACK_HOOK, false),
                    p.getBoolean(ModuleConfig.KEY_DEBUG_LOG, false)
            );
        } catch (Throwable t) {
            logThrowable("Invalid preferences; using defaults", t);
            return ModuleConfig.RuntimeConfig.defaults();
        }
    }

    private static void startBackgroundRefresh() {
        WORKER.scheduleWithFixedDelay(() -> {
            try {
                if (RUNTIME_DISABLED.get()) return;
                long now = SystemClock.elapsedRealtime();
                if (now - lastPreferenceCheck >= 10_000) {
                    lastPreferenceCheck = now;
                    refreshPreferences();
                }
                if (config.enabled) {
                    refreshSensors(null);
                    debugSnapshotIfNeeded();
                }
            } catch (Throwable t) {
                logRateLimited("Background refresh failed: " + compactThrowable(t));
            }
        }, 0, 2, TimeUnit.SECONDS);
    }

    private static void refreshPreferences() {
        XSharedPreferences p = preferences;
        if (p == null) return;
        try {
            if (p.hasFileChanged()) {
                p.reload();
                ModuleConfig.RuntimeConfig newConfig = readRuntimeConfig(p);
                config = newConfig;
                logInfo("Preferences reloaded: " + newConfig
                        + ". Fallback-hook changes require a SystemUI restart.");
            }
        } catch (Throwable t) {
            logRateLimited("Preference reload failed: " + compactThrowable(t));
        }
    }

    private static void refreshSensors(Context context) {
        long counter = readLongFile("/sys/class/power_supply/battery/charge_counter");
        if (counter <= 0 && context != null) {
            try {
                BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) {
                    counter = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
                }
            } catch (Throwable ignored) {
                // Keep invalid value; estimator will safely fall back to integer SOC.
            }
        }
        long full = readLongFile("/sys/class/power_supply/battery/charge_full");
        String status = readTextFile("/sys/class/power_supply/battery/status");
        sensorSnapshot = new SensorSnapshot(counter, full,
                status == null ? "Unknown" : status, SystemClock.elapsedRealtime());
    }

    private static boolean hookBatteryMeterView(ClassLoader loader) {
        String[] candidates = {
                "com.android.systemui.battery.BatteryMeterView",
                "com.android.systemui.statusbar.policy.BatteryMeterView",
                "com.android.systemui.BatteryMeterView"
        };
        String[] methodNames = {
                "updatePercentText",
                "updatePercentView",
                "onBatteryLevelChanged",
                "setBatteryLevel"
        };

        for (String className : candidates) {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, loader);
            if (clazz == null) continue;

            int installedCount = 0;
            for (String methodName : methodNames) {
                try {
                    Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(
                            clazz, methodName, SAFE_DIRECT_CALLBACK);
                    if (unhooks != null) installedCount += unhooks.size();
                } catch (Throwable t) {
                    logRateLimited("Could not hook " + className + "#" + methodName
                            + ": " + compactThrowable(t));
                }
            }

            if (installedCount > 0) {
                logInfo("Directly hooked " + className + " methods=" + installedCount);
                return true;
            }
        }
        return false;
    }

    private static final XC_MethodHook SAFE_DIRECT_CALLBACK = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (RUNTIME_DISABLED.get() || !config.enabled) return;
            long start = SystemClock.elapsedRealtimeNanos();
            try {
                updateBatteryMeterObject(param.thisObject);
            } catch (Throwable t) {
                recordFailure("Direct hook callback", t);
            } finally {
                recordDuration(start);
            }
        }
    };

    private static boolean hookTargetedTextViewFallback() {
        try {
            Set<XC_MethodHook.Unhook> hooks = XposedBridge.hookAllMethods(
                    TextView.class, "setText", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (RUNTIME_DISABLED.get() || !config.enabled
                                    || Boolean.TRUE.equals(INTERNAL_SET_TEXT.get())
                                    || param.args.length == 0) return;

                            long start = SystemClock.elapsedRealtimeNanos();
                            try {
                                CharSequence incoming = param.args[0] instanceof CharSequence
                                        ? (CharSequence) param.args[0] : null;
                                int level = parseIntegerPercent(incoming);
                                if (level < 0) return;

                                TextView view = (TextView) param.thisObject;
                                if (!looksLikeBatteryPercentView(view)) return;
                                param.args[0] = formatDecimal(level);
                                applyFont(view);
                            } catch (Throwable t) {
                                recordFailure("Fallback hook callback", t);
                            } finally {
                                recordDuration(start);
                            }
                        }
                    });
            boolean installed = hooks != null && !hooks.isEmpty();
            if (installed) logInfo("Targeted TextView fallback installed by explicit user setting.");
            return installed;
        } catch (Throwable t) {
            logThrowable("Fallback installation failed; fallback stays inactive", t);
            return false;
        }
    }

    private static void updateBatteryMeterObject(Object batteryMeterView) {
        if (batteryMeterView == null) return;
        TextView percentView = findPercentTextView(batteryMeterView);
        if (percentView == null) return;

        // Give the background reader an Android context for BatteryManager fallback.
        SensorSnapshot snapshot = sensorSnapshot;
        if (!snapshot.isUsable() && snapshot.ageMs() > 2_000
                && SENSOR_REFRESH_QUEUED.compareAndSet(false, true)) {
            Context context = percentView.getContext();
            WORKER.execute(() -> {
                try {
                    refreshSensors(context);
                } finally {
                    SENSOR_REFRESH_QUEUED.set(false);
                }
            });
        }

        int level = readLevelFromObject(batteryMeterView, percentView);
        if (level < 0 || level > 100) return;
        setDecimalText(percentView, level);
        applyFont(percentView);
    }

    private static TextView findPercentTextView(Object obj) {
        Class<?> clazz = obj.getClass();
        ViewAccessor accessor = VIEW_ACCESSORS.get(clazz);
        if (accessor == null) {
            accessor = buildViewAccessor(clazz);
            VIEW_ACCESSORS.put(clazz, accessor);
        }
        return accessor.get(obj);
    }

    private static ViewAccessor buildViewAccessor(Class<?> clazz) {
        String[] preferred = {
                "mBatteryPercentView", "batteryPercentView", "mPercentView", "percentView"
        };
        for (String fieldName : preferred) {
            Field field = findField(clazz, fieldName);
            if (field != null && TextView.class.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return new FieldViewAccessor(field);
            }
        }

        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (!TextView.class.isAssignableFrom(field.getType())) continue;
                String name = field.getName().toLowerCase(Locale.ROOT);
                if (!name.contains("percent") && !name.contains("battery")) continue;
                field.setAccessible(true);
                return new FieldViewAccessor(field);
            }
        }
        logRateLimited("No percent TextView field found in " + clazz.getName());
        return ViewAccessor.NONE;
    }

    private static int readLevelFromObject(Object obj, TextView view) {
        Class<?> clazz = obj.getClass();
        LevelAccessor accessor = LEVEL_ACCESSORS.get(clazz);
        if (accessor == null) {
            accessor = buildLevelAccessor(clazz);
            LEVEL_ACCESSORS.put(clazz, accessor);
        }
        int level = accessor.get(obj);
        return level >= 0 ? level : parseIntegerPercent(view.getText());
    }

    private static LevelAccessor buildLevelAccessor(Class<?> clazz) {
        String[] fields = {"mLevel", "level", "mBatteryLevel", "batteryLevel"};
        for (String fieldName : fields) {
            Field field = findField(clazz, fieldName);
            if (field != null && (field.getType() == int.class || field.getType() == Integer.class)) {
                field.setAccessible(true);
                return new FieldLevelAccessor(field);
            }
        }
        return LevelAccessor.NONE;
    }

    private static Field findField(Class<?> clazz, String name) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Continue through superclasses.
            }
        }
        return null;
    }

    private static boolean looksLikeBatteryPercentView(TextView view) {
        try {
            int id = view.getId();
            if (id != 0 && id != -1) {
                String entry = view.getResources().getResourceEntryName(id)
                        .toLowerCase(Locale.ROOT);
                if (entry.contains("battery")
                        && (entry.contains("percent") || entry.contains("percentage"))) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
            // Resource names can be stripped on vendor builds.
        }

        try {
            Object parent = view.getParent();
            for (int i = 0; i < 4 && parent != null; i++) {
                String name = parent.getClass().getName().toLowerCase(Locale.ROOT);
                if (name.contains("batterymeterview")
                        || (name.contains("battery") && name.contains("meter"))) {
                    return true;
                }
                if (parent instanceof android.view.View) {
                    parent = ((android.view.View) parent).getParent();
                } else {
                    break;
                }
            }
        } catch (Throwable ignored) {
            // False is the safe choice.
        }
        return false;
    }

    private static void setDecimalText(TextView view, int level) {
        CharSequence text = formatDecimal(level);
        if (text.toString().contentEquals(view.getText())) return;
        INTERNAL_SET_TEXT.set(true);
        try {
            view.setText(text);
        } finally {
            INTERNAL_SET_TEXT.remove();
        }
    }

    private static CharSequence formatDecimal(int level) {
        ModuleConfig.RuntimeConfig local = config;
        String suffix = local.showPercentSymbol ? "%" : "";
        if (local.decimals <= 0) return level + suffix;
        double value = estimate(level, sensorSnapshot);
        return String.format(Locale.getDefault(), "%." + local.decimals + "f%s", value, suffix);
    }

    private static double estimate(int level, SensorSnapshot snapshot) {
        if (level >= 100) return 100.0;
        if (level <= 0) return 0.0;
        if (snapshot == null || !snapshot.isUsable() || snapshot.ageMs() > 15_000) {
            return level;
        }

        synchronized (ESTIMATOR_LOCK) {
            long counter = snapshot.counter;
            long full = snapshot.full;
            String status = snapshot.status;
            boolean charging = "Charging".equalsIgnoreCase(status)
                    || "Full".equalsIgnoreCase(status);
            boolean directionChanged = !"Unknown".equals(lastStatus)
                    && !lastStatus.equalsIgnoreCase(status);
            boolean levelChanged = anchorLevel != level;
            boolean counterJump = lastCounter != Long.MIN_VALUE
                    && Math.abs(counter - lastCounter) > full / 20; // More than 5% at once.

            if (levelChanged || directionChanged || counterJump || anchorCounter == Long.MIN_VALUE) {
                anchorLevel = level;
                anchorCounter = counter;
                lastDisplayed = charging ? level + 0.01 : level + 0.99;
            }

            double onePercentCharge = full / 100.0;
            double deltaPercent = (counter - anchorCounter) / onePercentCharge;
            double estimated = charging
                    ? level + 0.01 + Math.max(0.0, deltaPercent)
                    : level + 0.99 + Math.min(0.0, deltaPercent);
            estimated = Math.max(level, Math.min(level + 0.999, estimated));

            if (lastDisplayed >= 0 && anchorLevel == level) {
                estimated = charging
                        ? Math.max(lastDisplayed, estimated)
                        : Math.min(lastDisplayed, estimated);
            }

            lastCounter = counter;
            lastDisplayed = estimated;
            lastStatus = status;
            return estimated;
        }
    }

    private static void applyFont(TextView view) {
        ModuleConfig.RuntimeConfig local = config;
        try {
            String fontKey = local.fontScalePercent + ":" + local.fontStyle;
            Object appliedKey = XposedHelpers.getAdditionalInstanceField(
                    view, EXTRA_APPLIED_FONT_KEY);
            if (fontKey.equals(appliedKey)) return;

            Object originalSizeValue = XposedHelpers.getAdditionalInstanceField(
                    view, EXTRA_ORIGINAL_SIZE);
            float originalSize;
            if (originalSizeValue instanceof Float) {
                originalSize = (Float) originalSizeValue;
            } else {
                originalSize = view.getTextSize();
                XposedHelpers.setAdditionalInstanceField(view, EXTRA_ORIGINAL_SIZE, originalSize);
            }

            Object originalTypefaceValue = XposedHelpers.getAdditionalInstanceField(
                    view, EXTRA_ORIGINAL_TYPEFACE);
            Typeface originalTypeface;
            if (originalTypefaceValue instanceof Typeface) {
                originalTypeface = (Typeface) originalTypefaceValue;
            } else {
                originalTypeface = view.getTypeface();
                XposedHelpers.setAdditionalInstanceField(
                        view, EXTRA_ORIGINAL_TYPEFACE, originalTypeface);
            }

            float targetSize = originalSize * local.fontScalePercent / 100f;
            if (Math.abs(view.getTextSize() - targetSize) > 0.5f) {
                view.setTextSize(TypedValue.COMPLEX_UNIT_PX, targetSize);
            }

            Typeface targetTypeface;
            switch (local.fontStyle) {
                case "normal":
                    targetTypeface = Typeface.create(originalTypeface, Typeface.NORMAL);
                    break;
                case "medium":
                    targetTypeface = Typeface.create("sans-serif-medium", Typeface.NORMAL);
                    break;
                case "bold":
                    targetTypeface = Typeface.create(originalTypeface, Typeface.BOLD);
                    break;
                case "monospace":
                    targetTypeface = Typeface.MONOSPACE;
                    break;
                case "system":
                default:
                    targetTypeface = originalTypeface;
                    break;
            }
            if (view.getTypeface() != targetTypeface) {
                view.setTypeface(targetTypeface);
            }
            XposedHelpers.setAdditionalInstanceField(view, EXTRA_APPLIED_FONT_KEY, fontKey);
        } catch (Throwable t) {
            recordFailure("Font application", t);
        }
    }

    private static int parseIntegerPercent(CharSequence text) {
        if (text == null) return -1;
        String value = text.toString().trim();
        if (!value.matches("^(100|[0-9]{1,2})\\s*%$")) return -1;
        try {
            return Integer.parseInt(value.replace("%", "").trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static void recordDuration(long startNanos) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(
                SystemClock.elapsedRealtimeNanos() - startNanos);
        if (durationMs < 20) return;

        long now = SystemClock.elapsedRealtime();
        if (now - slowWindowStart > 60_000) {
            slowWindowStart = now;
            slowCount.set(0);
        }
        int count = slowCount.incrementAndGet();
        logRateLimited("Slow hook callback detected: " + durationMs + " ms (" + count + "/3)");
        if (count >= 3 && RUNTIME_DISABLED.compareAndSet(false, true)) {
            logError("Circuit breaker disabled the module for this SystemUI process after repeated slow callbacks.");
        }
    }

    private static void recordFailure(String location, Throwable throwable) {
        long now = SystemClock.elapsedRealtime();
        if (now - failureWindowStart > 60_000) {
            failureWindowStart = now;
            failureCount.set(0);
        }
        int count = failureCount.incrementAndGet();
        logRateLimited(location + " failed (" + count + "/3): " + compactThrowable(throwable));
        if (count >= 3 && RUNTIME_DISABLED.compareAndSet(false, true)) {
            logError("Circuit breaker disabled the module for this SystemUI process after repeated errors. Original SystemUI behavior continues.");
        }
    }

    private static void debugSnapshotIfNeeded() {
        ModuleConfig.RuntimeConfig local = config;
        if (!local.debugLog) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastDebugLog < 60_000) return;
        lastDebugLog = now;
        SensorSnapshot snapshot = sensorSnapshot;
        logInfo("diagnostic: levelAnchor=" + anchorLevel
                + ", counter=" + snapshot.counter
                + ", full=" + snapshot.full
                + ", status=" + snapshot.status
                + ", runtimeDisabled=" + RUNTIME_DISABLED.get());
    }

    private static long readLongFile(String path) {
        String value = readTextFile(path);
        if (value == null) return -1;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    private static String readTextFile(String path) {
        File file = new File(path);
        if (!file.isFile() || !file.canRead()) return null;
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            return reader.readLine();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void logInfo(String message) {
        try {
            // XposedBridge.log is reserved for errors; regular diagnostics stay in logcat.
            Log.i(TAG, message);
        } catch (Throwable ignored) {
            // Logging must never affect SystemUI.
        }
    }

    private static void logError(String message) {
        try {
            Log.e(TAG, message);
            XposedBridge.log(TAG + " [ERROR]: " + message);
        } catch (Throwable ignored) {
            // Logging must never affect SystemUI.
        }
    }

    private static void logThrowable(String message, Throwable throwable) {
        try {
            Log.e(TAG, message, throwable);
            XposedBridge.log(TAG + " [ERROR]: " + message + ": " + compactThrowable(throwable));
        } catch (Throwable ignored) {
            // Logging must never affect SystemUI.
        }
    }

    private static void logRateLimited(String message) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastRateLimitedLog < 30_000) return;
        lastRateLimitedLog = now;
        logError(message);
    }

    private static String compactThrowable(Throwable throwable) {
        if (throwable == null) return "unknown";
        String message = throwable.getMessage();
        return throwable.getClass().getSimpleName()
                + (message == null || message.isEmpty() ? "" : ": " + message);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String normalizeFontStyle(String style) {
        if (style == null) return ModuleConfig.DEFAULT_FONT_STYLE;
        switch (style) {
            case "system":
            case "normal":
            case "medium":
            case "bold":
            case "monospace":
                return style;
            default:
                return ModuleConfig.DEFAULT_FONT_STYLE;
        }
    }

    private interface ViewAccessor {
        ViewAccessor NONE = ignored -> null;
        TextView get(Object object);
    }

    private static final class FieldViewAccessor implements ViewAccessor {
        private final Field field;

        private FieldViewAccessor(Field field) {
            this.field = field;
        }

        @Override
        public TextView get(Object object) {
            try {
                Object value = field.get(object);
                return value instanceof TextView ? (TextView) value : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private interface LevelAccessor {
        LevelAccessor NONE = ignored -> -1;
        int get(Object object);
    }

    private static final class FieldLevelAccessor implements LevelAccessor {
        private final Field field;

        private FieldLevelAccessor(Field field) {
            this.field = field;
        }

        @Override
        public int get(Object object) {
            try {
                Object value = field.get(object);
                return value instanceof Number ? ((Number) value).intValue() : -1;
            } catch (Throwable ignored) {
                return -1;
            }
        }
    }

    private static final class SensorSnapshot {
        final long counter;
        final long full;
        final String status;
        final long elapsedRealtime;

        SensorSnapshot(long counter, long full, String status, long elapsedRealtime) {
            this.counter = counter;
            this.full = full;
            this.status = status;
            this.elapsedRealtime = elapsedRealtime;
        }

        static SensorSnapshot invalid() {
            return new SensorSnapshot(-1, -1, "Unknown", 0);
        }

        boolean isUsable() {
            return counter > 0 && full > 100_000;
        }

        long ageMs() {
            if (elapsedRealtime <= 0) return Long.MAX_VALUE;
            return Math.max(0, SystemClock.elapsedRealtime() - elapsedRealtime);
        }
    }

    private static final class LowPriorityDaemonFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "DecimalBattery-Worker");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        }
    }
}
