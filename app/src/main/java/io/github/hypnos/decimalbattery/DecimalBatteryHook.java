package io.github.hypnos.decimalbattery;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.graphics.Typeface;
import android.graphics.Color;
import android.os.BatteryManager;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.AndroidAppHelper;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed entry point for SystemUI.
 *
 * Safety rules:
 * 1. Hook callbacks never read sysfs or preferences.
 * 2. All I/O runs on a single low-priority daemon worker.
 * 3. Xiaomi/AOSP direct hooks are tried first.
 * 4. A low-frequency TextView attach discovery hook provides a strict secondary path.
 * 5. The high-frequency TextView#setText compatibility hook remains opt-in.
 * 6. Repeated exceptions or slow callbacks trip a per-process circuit breaker.
 */
public final class DecimalBatteryHook implements IXposedHookLoadPackage {
    private static final String TAG = "DecimalBattery";
    private static final String VERSION = "3.3.0";
    private static final String LOG_PREFIX = "[DBX " + VERSION + "] ";
    private static final String SYSTEM_UI = "com.android.systemui";

    private static final String EXTRA_ORIGINAL_SIZE = TAG + ".originalSize";
    private static final String EXTRA_ORIGINAL_TYPEFACE = TAG + ".originalTypeface";
    private static final String EXTRA_APPLIED_FONT_KEY = TAG + ".appliedFontKey";
    private static final String EXTRA_WATCHER = TAG + ".watcher";
    private static final String EXTRA_TARGET_REGISTERED = TAG + ".targetRegistered";
    private static final String EXTRA_SEPARATE_PERCENT_MARK = TAG + ".separatePercentMark";
    private static final String EXTRA_TARGET_INDEX = TAG + ".targetIndex";
    private static final String EXTRA_SYNTHETIC_PERCENT_VIEW = TAG + ".syntheticPercentView";

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean RUNTIME_DISABLED = new AtomicBoolean(false);
    private static final AtomicBoolean WORKER_STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean SENSOR_REFRESH_QUEUED = new AtomicBoolean(false);
    private static final ThreadLocal<Boolean> INTERNAL_SET_TEXT = new ThreadLocal<>();

    private static final ScheduledExecutorService WORKER =
            Executors.newSingleThreadScheduledExecutor(new LowPriorityDaemonFactory());

    private static final ConcurrentHashMap<Class<?>, ViewAccessor> VIEW_ACCESSORS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, LevelAccessor> LEVEL_ACCESSORS =
            new ConcurrentHashMap<>();
    private static final Set<String> HOOKED_METHOD_KEYS = ConcurrentHashMap.newKeySet();
    private static final CopyOnWriteArrayList<TargetRef> TARGETS = new CopyOnWriteArrayList<>();

    private static volatile ModuleConfig.RuntimeConfig config = ModuleConfig.RuntimeConfig.defaults();
    private static volatile XSharedPreferences preferences;
    private static volatile SensorSnapshot sensorSnapshot = SensorSnapshot.invalid();
    private static volatile Context systemUiContext;

    private static final DecimalEstimator ESTIMATOR = new DecimalEstimator();

    private static volatile int diagnosticStage = StatusContract.STAGE_LOADED;
    private static volatile String diagnosticHookClass = "";
    private static volatile String diagnosticHookMethod = "";
    private static volatile String diagnosticLastError = "";
    private static volatile String diagnosticLastApplied = "";
    private static volatile long lastHeartbeatSent = 0L;
    private static volatile String loadedProcess = SYSTEM_UI;

    private static final AtomicInteger failureCount = new AtomicInteger(0);
    private static final AtomicInteger slowCount = new AtomicInteger(0);
    private static final AtomicInteger TARGET_SEQUENCE = new AtomicInteger(0);
    private static volatile long failureWindowStart = 0L;
    private static volatile long slowWindowStart = 0L;
    private static volatile long lastRateLimitedLog = 0L;
    private static volatile long lastDebugLog = 0L;
    private static volatile long lastPreferenceCheck = 0L;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!SYSTEM_UI.equals(lpparam.packageName)) return;
        if (lpparam.processName != null && !SYSTEM_UI.equals(lpparam.processName)) return;
        if (!INSTALLED.compareAndSet(false, true)) return;

        loadedProcess = lpparam.processName == null ? SYSTEM_UI : lpparam.processName;
        diagnosticStage = StatusContract.STAGE_LOADED;
        persistentInfo("entry loaded; package=" + lpparam.packageName
                + ", process=" + lpparam.processName);

        try {
            initPreferences();
            captureSystemUiContext();
            hookSystemUiContext(lpparam.classLoader);

            boolean directHook = hookBatteryMeterViews(lpparam.classLoader);
            // Direct SystemUI battery hooks are the normal path; broad TextView discovery is opt-in only.
            boolean attachDiscoveryHook = config.fallbackHook && hookSafeTextViewAttachDiscovery();

            boolean aggressiveFallback = config.fallbackHook && hookTargetedTextViewSetTextFallback();

            startBackgroundRefresh();
            if (!directHook && !attachDiscoveryHook && !aggressiveFallback) {
                diagnosticLastError = "未找到可安装的电量 Hook；SystemUI 未被修改";
                logError("No compatible hook could be installed. SystemUI remains untouched.");
                queueHeartbeat(true, "没有可用 Hook，已安全退出修改路径");
                return;
            }

            persistentInfo("hooks ready; direct=" + directHook
                    + ", attachDiscovery=" + attachDiscoveryHook
                    + ", setTextFallback=" + aggressiveFallback
                    + ", config={" + config + "}");
        } catch (Throwable t) {
            RUNTIME_DISABLED.set(true);
            logThrowable("Initialization failed; runtime disabled without changing SystemUI", t);
        }
    }



    private static Context captureSystemUiContext() {
        Context existing = systemUiContext;
        if (existing != null) return existing;
        try {
            android.app.Application application = AndroidAppHelper.currentApplication();
            if (application != null && SYSTEM_UI.equals(application.getPackageName())) {
                Context app = application.getApplicationContext();
                systemUiContext = app != null ? app : application;
            }
        } catch (Throwable ignored) {
            // Context hooks and view callbacks provide additional acquisition paths.
        }
        return systemUiContext;
    }

    private static void hookSystemUiContext(ClassLoader loader) {
        XC_MethodHook contextCallback = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!(param.thisObject instanceof Context)) return;
                    Context context = (Context) param.thisObject;
                    if (!SYSTEM_UI.equals(context.getPackageName())) return;
                    Context app = context.getApplicationContext();
                    systemUiContext = app != null ? app : context;
                    queueHeartbeat(true, "SystemUI 上下文已建立，模块心跳可用");
                } catch (Throwable t) {
                    diagnosticLastError = "建立 SystemUI 诊断通道失败：" + compactThrowable(t);
                    logRateLimited(diagnosticLastError);
                }
            }
        };

        try {
            Class<?> systemUiApplication = XposedHelpers.findClassIfExists(
                    "com.android.systemui.SystemUIApplication", loader);
            if (systemUiApplication != null) {
                XposedBridge.hookAllMethods(systemUiApplication, "onCreate", contextCallback);
            }
        } catch (Throwable t) {
            logRateLimited("SystemUIApplication context hook failed: " + compactThrowable(t));
        }

        try {
            Class<?> application = XposedHelpers.findClass("android.app.Application", loader);
            XposedBridge.hookAllMethods(application, "attach", contextCallback);
        } catch (Throwable t) {
            logRateLimited("Application.attach context hook failed: " + compactThrowable(t));
        }
    }

    private static void initPreferences() {
        try {
            XSharedPreferences p = new XSharedPreferences(
                    ModuleConfig.MODULE_PACKAGE, ModuleConfig.PREFS_NAME);
            preferences = p;
            if (p.getFile() != null && p.getFile().canRead()) {
                config = readRuntimeConfig(p);
                logInfo("Preferences loaded: " + config);
            } else {
                config = ModuleConfig.RuntimeConfig.defaults();
                persistentInfo("Preferences not readable at SystemUI start; safe defaults are active."
                        + " They will be checked again in the background.");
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
                    clamp(p.getInt(ModuleConfig.KEY_DECIMALS,
                            ModuleConfig.DEFAULT_DECIMALS), 0, 3),
                    clamp(p.getInt(ModuleConfig.KEY_FONT_SCALE,
                            ModuleConfig.DEFAULT_FONT_SCALE), 70, 140),
                    normalizeFontStyle(p.getString(ModuleConfig.KEY_FONT_STYLE,
                            ModuleConfig.DEFAULT_FONT_STYLE)),
                    p.getBoolean(ModuleConfig.KEY_SHOW_PERCENT, true),
                    p.getBoolean(ModuleConfig.KEY_FALLBACK_HOOK, false),
                    p.getBoolean(ModuleConfig.KEY_DEBUG_LOG, false),
                    clamp(p.getInt(ModuleConfig.KEY_DEBUG_TARGET_INDEX, -1), -1, 200),
                    clamp(p.getInt(ModuleConfig.KEY_DEBUG_TARGET_VALUE, 100), 0, 100)
            );
        } catch (Throwable t) {
            logThrowable("Invalid preferences; using defaults", t);
            return ModuleConfig.RuntimeConfig.defaults();
        }
    }

    private static boolean hookBatteryMeterViews(ClassLoader loader) {
        String[] candidates = {
                // Xiaomi / MIUI / HyperOS variants.
                "com.android.systemui.MiuiBatteryMeterView",
                "com.android.systemui.battery.MiuiBatteryMeterView",
                "com.android.systemui.statusbar.views.MiuiBatteryMeterView",
                "com.miui.systemui.statusbar.views.MiuiBatteryMeterView",
                // AOSP variants.
                "com.android.systemui.battery.BatteryMeterView",
                "com.android.systemui.statusbar.policy.BatteryMeterView",
                "com.android.systemui.BatteryMeterView"
        };

        boolean anyClassFound = false;
        int totalHooks = 0;
        for (String className : candidates) {
            Class<?> clazz = XposedHelpers.findClassIfExists(className, loader);
            if (clazz == null) continue;
            anyClassFound = true;
            diagnosticStage = Math.max(diagnosticStage, StatusContract.STAGE_CLASS_FOUND);
            diagnosticHookClass = className;
            persistentInfo("candidate class found: " + className);
            totalHooks += hookBatteryClassHierarchy(clazz);
        }

        if (!anyClassFound) {
            diagnosticLastError = "没有找到已知的 BatteryMeterView 类";
            persistentInfo("No known BatteryMeterView class found; enabling safe attach discovery.");
        } else if (totalHooks == 0) {
            persistentInfo("Known battery class found but no lifecycle/update method was hookable;"
                    + " enabling safe attach discovery.");
        }
        queueHeartbeat(true, totalHooks > 0
                ? "已安装电池刷新 Hook：" + diagnosticHookMethod
                : "找到电池类，但没有匹配的刷新方法");
        return totalHooks > 0;
    }

    private static int hookBatteryClassHierarchy(Class<?> startClass) {
        String[] methodNames = {
                // Current Xiaomi HyperOS implementation. The '$' is part of the real method name.
                "updateAll$1",
                "updatePercentText",
                "updatePercentView",
                "updateBatteryPercent",
                "updateShowPercent",
                "onBatteryLevelChanged",
                "setBatteryLevel",
                "setPercentShowMode",
                "onFinishInflate",
                "onAttachedToWindow"
        };

        int installedCount = 0;
        for (Class<?> clazz = startClass;
             clazz != null && clazz.getName().startsWith("com.android.systemui");
             clazz = clazz.getSuperclass()) {
            for (String methodName : methodNames) {
                String key = clazz.getName() + "#" + methodName;
                if (!HOOKED_METHOD_KEYS.add(key)) continue;
                try {
                    Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(
                            clazz, methodName, SAFE_DIRECT_CALLBACK);
                    if (unhooks != null && !unhooks.isEmpty()) {
                        installedCount += unhooks.size();
                        diagnosticStage = Math.max(diagnosticStage,
                                StatusContract.STAGE_HOOK_INSTALLED);
                        if (diagnosticHookMethod.isEmpty()
                                || "updateAll$1".equals(methodName)) {
                            diagnosticHookClass = clazz.getName();
                            diagnosticHookMethod = methodName;
                        }
                        persistentInfo("hooked " + key + " x" + unhooks.size());
                    }
                } catch (Throwable t) {
                    logRateLimited("Could not hook " + key + ": " + compactThrowable(t));
                }
            }
        }

        // HyperOS updates may rename synthetic helpers while keeping descriptive update methods.
        // Hook only methods declared on the battery view hierarchy and only names clearly related
        // to battery/percent refresh. Duplicate hooks are prevented by HOOKED_METHOD_KEYS.
        for (Class<?> clazz = startClass;
             clazz != null && clazz.getName().startsWith("com.android.systemui");
             clazz = clazz.getSuperclass()) {
            try {
                for (java.lang.reflect.Method method : clazz.getDeclaredMethods()) {
                    String name = method.getName();
                    String lower = name.toLowerCase(Locale.ROOT);
                    boolean candidate = name.startsWith("updateAll")
                            || (lower.contains("update")
                                && (lower.contains("battery") || lower.contains("percent")))
                            || lower.equals("onbatterylevelchanged");
                    if (!candidate || method.getParameterTypes().length > 4) continue;
                    String key = clazz.getName() + "#" + name;
                    if (!HOOKED_METHOD_KEYS.add(key)) continue;
                    Set<XC_MethodHook.Unhook> hooks = XposedBridge.hookAllMethods(
                            clazz, name, SAFE_DIRECT_CALLBACK);
                    if (hooks != null && !hooks.isEmpty()) {
                        installedCount += hooks.size();
                        diagnosticStage = Math.max(diagnosticStage,
                                StatusContract.STAGE_HOOK_INSTALLED);
                        if (diagnosticHookMethod.isEmpty()) {
                            diagnosticHookClass = clazz.getName();
                            diagnosticHookMethod = name;
                        }
                        persistentInfo("dynamically hooked " + key + " x" + hooks.size());
                    }
                }
            } catch (Throwable t) {
                logRateLimited("Dynamic method scan failed for " + clazz.getName()
                        + ": " + compactThrowable(t));
            }
        }
        return installedCount;
    }

    private static final XC_MethodHook SAFE_DIRECT_CALLBACK = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            if (RUNTIME_DISABLED.get() || !config.enabled) return;
            long start = SystemClock.elapsedRealtimeNanos();
            try {
                updateBatteryMeterObject(param.thisObject, "direct:" + param.method.getName());
                updateHookArguments(param.args, "direct-arg:" + param.method.getName());
            } catch (Throwable t) {
                recordFailure("Direct hook callback", t);
            } finally {
                recordDuration(start);
            }
        }
    };

    /**
     * Low-frequency compatibility path: TextView attachment happens far less often than setText.
     * It only registers views whose resource/ancestor identity is clearly battery-related.
     */
    private static boolean hookSafeTextViewAttachDiscovery() {
        try {
            Set<XC_MethodHook.Unhook> hooks = XposedBridge.hookAllMethods(
                    TextView.class, "onAttachedToWindow", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (RUNTIME_DISABLED.get() || !config.enabled) return;
                            long start = SystemClock.elapsedRealtimeNanos();
                            try {
                                TextView view = (TextView) param.thisObject;
                                if (!looksLikeBatteryPercentView(view)) return;
                                registerTarget(view, null, "safe-attach-discovery");
                                updateRegisteredTarget(view, null);
                            } catch (Throwable t) {
                                recordFailure("Attach discovery callback", t);
                            } finally {
                                recordDuration(start);
                            }
                        }
                    });
            boolean installed = hooks != null && !hooks.isEmpty();
            if (installed) persistentInfo("Safe TextView attach discovery installed.");
            return installed;
        } catch (Throwable t) {
            logThrowable("Safe attach discovery installation failed", t);
            return false;
        }
    }

    /**
     * Compatibility fallback. It hooks setText but exits after a few primitive checks and only
     * modifies views with a verified battery identity.
     */
    private static boolean hookTargetedTextViewSetTextFallback() {
        try {
            Set<XC_MethodHook.Unhook> hooks = XposedBridge.hookAllMethods(
                    TextView.class, "setText", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (RUNTIME_DISABLED.get() || !config.enabled
                                    || Boolean.TRUE.equals(INTERNAL_SET_TEXT.get())
                                    || param.args.length == 0) return;

                            CharSequence incoming = param.args[0] instanceof CharSequence
                                    ? (CharSequence) param.args[0] : null;
                            int level = parsePercentNumber(incoming);
                            if (level < 0) return;

                            long start = SystemClock.elapsedRealtimeNanos();
                            try {
                                TextView view = (TextView) param.thisObject;
                                Object registered = XposedHelpers.getAdditionalInstanceField(
                                        view, EXTRA_TARGET_REGISTERED);
                                boolean registeredTarget = Boolean.TRUE.equals(registered);
                                if (!registeredTarget
                                        && (!config.fallbackHook
                                        || !looksLikeBatteryPercentView(view))) return;

                                registerTarget(view, null, "setText-fallback");
                                int resolvedLevel = resolveLevel(null, view);
                                if (resolvedLevel < 0) resolvedLevel = level;
                                param.args[0] = formatDecimal(resolvedLevel);
                                applyFont(view);
                            } catch (Throwable t) {
                                recordFailure("setText fallback callback", t);
                            } finally {
                                recordDuration(start);
                            }
                        }
                    });
            boolean installed = hooks != null && !hooks.isEmpty();
            if (installed) persistentInfo("Opt-in TextView#setText fallback installed.");
            return installed;
        } catch (Throwable t) {
            logThrowable("setText fallback installation failed; fallback stays inactive", t);
            return false;
        }
    }

    private static void updateHookArguments(Object[] args, String source) {
        if (args == null || args.length == 0) return;
        for (Object arg : args) {
            if (arg instanceof TextView) {
                TextView view = (TextView) arg;
                if (looksLikeBatteryPercentView(view)) {
                    registerTarget(view, null, source);
                    updateRegisteredTarget(view, null);
                }
            } else if (arg != null) {
                String className = arg.getClass().getName().toLowerCase(Locale.ROOT);
                if (className.contains("batterymeterview")) {
                    updateBatteryMeterObject(arg, source);
                }
            }
        }
    }


    private static void updateBatteryMeterObject(Object batteryMeterView, String source) {
        if (batteryMeterView == null) return;
        ensureSyntheticPercentTarget(batteryMeterView, source);
        List<TextView> percentViews = findPercentTextViews(batteryMeterView);
        for (TextView percentView : percentViews) {
            if (percentView == null) continue;
            registerTarget(percentView, batteryMeterView, source);
            updateRegisteredTarget(percentView, batteryMeterView);
        }
    }

    private static void ensureSyntheticPercentTarget(Object owner, String source) {
        if (!(owner instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) owner;
        Object existing = XposedHelpers.getAdditionalInstanceField(group, EXTRA_SYNTHETIC_PERCENT_VIEW);
        if (existing instanceof TextView) {
            updateRegisteredTarget((TextView) existing, owner);
            return;
        }
        Context context = group.getContext();
        if (context == null) return;
        try {
            TextView synthetic = new TextView(context);
            synthetic.setTextColor(inferTextColor(group));
            synthetic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f);
            synthetic.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
            synthetic.setGravity(Gravity.CENTER);
            synthetic.setIncludeFontPadding(false);
            synthetic.setSingleLine(true);
            synthetic.setMinWidth(0);
            synthetic.setMinimumWidth(0);
            synthetic.setPadding(0, 0, 0, 0);
            group.addView(synthetic, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            XposedHelpers.setAdditionalInstanceField(group, EXTRA_SYNTHETIC_PERCENT_VIEW, synthetic);
            registerTarget(synthetic, owner, "synthetic-overlay:" + source);
            synthetic.bringToFront();
            updateRegisteredTarget(synthetic, owner);
        } catch (Throwable t) {
            recordFailure("Synthetic percent target", t);
        }
    }

    private static int inferTextColor(ViewGroup group) {
        try {
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child instanceof TextView) {
                    return ((TextView) child).getCurrentTextColor();
                }
            }
        } catch (Throwable ignored) {
            // Fallback below.
        }
        return Color.WHITE;
    }


    private static void registerTarget(TextView view, Object owner, String source) {
        if (view == null) return;
        Context context = view.getContext();
        if (context != null) {
            Context appContext = context.getApplicationContext();
            systemUiContext = appContext != null ? appContext : context;
        }

        Object existing = XposedHelpers.getAdditionalInstanceField(view, EXTRA_TARGET_REGISTERED);
        if (!Boolean.TRUE.equals(existing)) {
            XposedHelpers.setAdditionalInstanceField(view, EXTRA_TARGET_REGISTERED, true);
            int targetIndex = TARGET_SEQUENCE.getAndIncrement();
            XposedHelpers.setAdditionalInstanceField(view, EXTRA_TARGET_INDEX, targetIndex);
            TargetRef target = new TargetRef(view, owner, targetIndex);
            TARGETS.add(target);
            installTextWatcher(view, target);
            diagnosticStage = Math.max(diagnosticStage, StatusContract.STAGE_TARGET_FOUND);
            persistentInfo("target #" + targetIndex + " registered; source=" + source
                    + ", class=" + view.getClass().getName()
                    + ", id=" + safeResourceName(view)
                    + ", totalTargets=" + TARGETS.size());
            queueHeartbeat(true, "已找到电量文字视图 #" + targetIndex + "：" + safeResourceName(view));
        }

        SensorSnapshot snapshot = sensorSnapshot;
        if ((!snapshot.isUsable() || snapshot.ageMs() > 5_000)
                && SENSOR_REFRESH_QUEUED.compareAndSet(false, true)) {
            Context refreshContext = systemUiContext;
            WORKER.execute(() -> {
                try {
                    refreshSensors(refreshContext);
                    refreshRegisteredTargets();
                } finally {
                    SENSOR_REFRESH_QUEUED.set(false);
                }
            });
        }
    }

    private static void installTextWatcher(TextView view, TargetRef target) {
        Object existingWatcher = XposedHelpers.getAdditionalInstanceField(view, EXTRA_WATCHER);
        if (existingWatcher instanceof TextWatcher) return;

        WeakReference<TextView> viewReference = new WeakReference<>(view);
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable editable) {
                if (RUNTIME_DISABLED.get() || !config.enabled
                        || Boolean.TRUE.equals(INTERNAL_SET_TEXT.get())) return;
                TextView targetView = viewReference.get();
                if (targetView == null) return;
                target.queueUiRefresh();
            }
        };
        view.addTextChangedListener(watcher);
        XposedHelpers.setAdditionalInstanceField(view, EXTRA_WATCHER, watcher);
    }

    private static List<TextView> findPercentTextViews(Object obj) {
        ArrayList<TextView> result = new ArrayList<>(2);
        Class<?> clazz = obj.getClass();

        // Exact fields used by Xiaomi's current MiuiBatteryMeterView. The percent mark is
        // intentionally excluded because it contains only the '%' glyph.
        String[] exact = {"mBatteryPercentView", "mBatteryTextDigitView"};
        for (String fieldName : exact) {
            Field field = findField(clazz, fieldName);
            if (field == null || !TextView.class.isAssignableFrom(field.getType())) continue;
            try {
                field.setAccessible(true);
                Object value = field.get(obj);
                if (value instanceof TextView && !result.contains(value)) {
                    TextView exactView = (TextView) value;
                    result.add(exactView);
                    boolean separateMark = "mBatteryTextDigitView".equals(fieldName)
                            || findField(clazz, "mBatteryPercentMarkView") != null;
                    XposedHelpers.setAdditionalInstanceField(exactView,
                            EXTRA_SEPARATE_PERCENT_MARK, separateMark);
                    persistentInfo("exact percent field selected: "
                            + clazz.getName() + "." + fieldName);
                }
            } catch (Throwable t) {
                logRateLimited("Could not read " + fieldName + ": " + compactThrowable(t));
            }
        }
        if (!result.isEmpty()) return result;

        ViewAccessor accessor = VIEW_ACCESSORS.get(clazz);
        if (accessor == null) {
            accessor = buildViewAccessor(clazz);
            VIEW_ACCESSORS.put(clazz, accessor);
        }
        TextView fallback = accessor.get(obj);
        if (fallback != null) result.add(fallback);
        return result;
    }

    private static ViewAccessor buildViewAccessor(Class<?> clazz) {
        String[] preferred = {
                "mBatteryTextDigitView",
                "mBatteryPercentView",
                "batteryPercentView",
                "mPercentView",
                "percentView",
                "mBatteryPercentText",
                "mDigitalView",
                "mBatteryText"
        };
        for (String fieldName : preferred) {
            Field field = findField(clazz, fieldName);
            if (field != null && TextView.class.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                persistentInfo("percent field selected: " + clazz.getName() + "." + fieldName);
                return new FieldViewAccessor(field);
            }
        }

        for (Class<?> current = clazz; current != null; current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (!TextView.class.isAssignableFrom(field.getType())) continue;
                String name = field.getName().toLowerCase(Locale.ROOT);
                if (name.contains("mark")) continue;
                if (!name.contains("percent") && !name.contains("battery")
                        && !name.contains("digital") && !name.contains("digit")) continue;
                field.setAccessible(true);
                persistentInfo("heuristic percent field selected: "
                        + current.getName() + "." + field.getName());
                return new FieldViewAccessor(field);
            }
        }
        logRateLimited("No percent TextView field found in " + clazz.getName());
        return ViewAccessor.NONE;
    }

    private static int resolveLevel(Object owner, TextView view) {
        SensorSnapshot snapshot = sensorSnapshot;
        if (snapshot.level >= 0 && snapshot.level <= 100 && snapshot.isUsable()
                && snapshot.ageMs() <= 15_000) {
            return snapshot.level;
        }

        if (owner != null) {
            Class<?> clazz = owner.getClass();
            LevelAccessor accessor = LEVEL_ACCESSORS.get(clazz);
            if (accessor == null) {
                accessor = buildLevelAccessor(clazz);
                LEVEL_ACCESSORS.put(clazz, accessor);
            }
            int level = accessor.get(owner);
            if (level >= 0 && level <= 100) return level;
        }

        int fromSnapshot = snapshot.level;
        if (fromSnapshot >= 0 && fromSnapshot <= 100) return fromSnapshot;

        int fromText = parsePercentNumber(view == null ? null : view.getText());
        return fromText >= 0 ? fromText : -1;
    }

    private static LevelAccessor buildLevelAccessor(Class<?> clazz) {
        String[] fields = {
                "mLevel", "level", "mBatteryLevel", "batteryLevel", "mCurrentLevel"
        };
        for (String fieldName : fields) {
            Field field = findField(clazz, fieldName);
            if (field != null && (field.getType() == int.class
                    || field.getType() == Integer.class)) {
                field.setAccessible(true);
                persistentInfo("level field selected: " + clazz.getName() + "." + fieldName);
                return new FieldLevelAccessor(field);
            }
        }
        return LevelAccessor.NONE;
    }

    private static Field findField(Class<?> clazz, String name) {
        for (Class<?> current = clazz; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                // Continue through superclasses.
            }
        }
        return null;
    }

    private static boolean looksLikeBatteryPercentView(TextView view) {
        if (view == null) return false;

        String ownResource = safeResourceName(view).toLowerCase(Locale.ROOT);
        if (isBatteryPercentIdentity(ownResource)) return true;

        try {
            CharSequence description = view.getContentDescription();
            if (containsBatteryWord(description) && parsePercentNumber(description) >= 0) {
                return true;
            }
        } catch (Throwable ignored) {
            // Safe false path below.
        }

        try {
            Object parent = view.getParent();
            for (int i = 0; i < 6 && parent != null; i++) {
                String className = parent.getClass().getName().toLowerCase(Locale.ROOT);
                if (className.contains("miuibatterymeterview")
                        || className.contains("batterymeterview")
                        || (className.contains("battery") && className.contains("meter"))) {
                    return true;
                }
                if (parent instanceof View) {
                    View parentView = (View) parent;
                    String parentResource = safeResourceName(parentView)
                            .toLowerCase(Locale.ROOT);
                    if (isBatteryPercentIdentity(parentResource)
                            || parentResource.equals("battery")
                            || parentResource.contains("battery_meter")) {
                        return true;
                    }
                    CharSequence description = parentView.getContentDescription();
                    if (containsBatteryWord(description)) return true;
                    parent = parentView.getParent();
                } else {
                    break;
                }
            }
        } catch (Throwable ignored) {
            // False is safer than touching an unrelated percentage.
        }
        return false;
    }

    private static boolean isBatteryPercentIdentity(String value) {
        if (value == null || value.isEmpty()) return false;
        boolean battery = value.contains("battery") || value.contains("power");
        boolean percent = value.contains("percent") || value.contains("percentage")
                || value.contains("digital") || value.contains("number")
                || value.contains("level") || value.contains("text");
        return battery && percent;
    }

    private static boolean containsBatteryWord(CharSequence value) {
        if (value == null) return false;
        String text = value.toString().toLowerCase(Locale.ROOT);
        return text.contains("battery") || text.contains("电池") || text.contains("电量");
    }

    private static String safeResourceName(View view) {
        try {
            int id = view.getId();
            if (id == View.NO_ID || id == 0) return "no-id";
            return view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "unknown-id";
        }
    }

    private static void startBackgroundRefresh() {
        if (!WORKER_STARTED.compareAndSet(false, true)) return;
        WORKER.scheduleWithFixedDelay(() -> {
            try {
                if (RUNTIME_DISABLED.get()) {
                    queueHeartbeat(false, "");
                    return;
                }
                captureSystemUiContext();
                long now = SystemClock.elapsedRealtime();
                if (now - lastPreferenceCheck >= 2_000) {
                    lastPreferenceCheck = now;
                    refreshPreferences();
                }
                if (config.enabled) {
                    refreshSensors(systemUiContext);
                    refreshRegisteredTargets();
                    debugSnapshotIfNeeded();
                } else {
                    queueHeartbeat(false, "");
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
            File file = p.getFile();
            if (file != null && file.canRead() && p.hasFileChanged()) {
                p.reload();
                ModuleConfig.RuntimeConfig newConfig = readRuntimeConfig(p);
                config = newConfig;
                logInfo("Preferences reloaded: " + newConfig
                        + ". setText fallback changes require a SystemUI restart.");
                refreshRegisteredTargets();
            }
        } catch (Throwable t) {
            logRateLimited("Preference reload failed: " + compactThrowable(t));
        }
    }

    private static void refreshSensors(Context context) {
        long counter = readLongFile("/sys/class/power_supply/battery/charge_counter");
        long full = readLongFile("/sys/class/power_supply/battery/charge_full");
        if (full <= 0) {
            full = readLongFile("/sys/class/power_supply/battery/charge_full_design");
        }
        int level = (int) readLongFile("/sys/class/power_supply/battery/capacity");
        String status = readTextFile("/sys/class/power_supply/battery/status");

        Context safeContext = context != null ? context : systemUiContext;
        if (safeContext != null) {
            try {
                BatteryManager manager = (BatteryManager) safeContext.getSystemService(
                        Context.BATTERY_SERVICE);
                if (manager != null) {
                    if (counter <= 0) {
                        counter = manager.getLongProperty(
                                BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
                    }
                    if (level < 0 || level > 100) {
                        level = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    }
                }
            } catch (Throwable ignored) {
                // Sticky broadcast below is another safe fallback.
            }

            if (status == null || status.isEmpty() || level < 0 || level > 100) {
                try {
                    Intent battery = safeContext.registerReceiver(null,
                            new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                    if (battery != null) {
                        if (level < 0 || level > 100) {
                            int rawLevel = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                            int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                            if (rawLevel >= 0 && scale > 0) {
                                level = Math.round(rawLevel * 100f / scale);
                            }
                        }
                        if (status == null || status.isEmpty()) {
                            int rawStatus = battery.getIntExtra(
                                    BatteryManager.EXTRA_STATUS,
                                    BatteryManager.BATTERY_STATUS_UNKNOWN);
                            status = batteryStatusName(rawStatus);
                        }
                    }
                } catch (Throwable ignored) {
                    // Invalid values are handled safely by the estimator.
                }
            }
        }

        sensorSnapshot = new SensorSnapshot(counter, full, level,
                status == null ? "Unknown" : status,
                SystemClock.elapsedRealtime());
        queueHeartbeat(false, "");
    }

    private static String batteryStatusName(int status) {
        switch (status) {
            case BatteryManager.BATTERY_STATUS_CHARGING: return "Charging";
            case BatteryManager.BATTERY_STATUS_DISCHARGING: return "Discharging";
            case BatteryManager.BATTERY_STATUS_FULL: return "Full";
            case BatteryManager.BATTERY_STATUS_NOT_CHARGING: return "Not charging";
            default: return "Unknown";
        }
    }

    private static void refreshRegisteredTargets() {
        Iterator<TargetRef> iterator = TARGETS.iterator();
        while (iterator.hasNext()) {
            TargetRef target = iterator.next();
            if (!target.isAlive()) {
                TARGETS.remove(target);
                continue;
            }
            target.queueUiRefresh();
        }
    }

    private static void updateRegisteredTarget(TextView view, Object owner) {
        if (view == null || RUNTIME_DISABLED.get() || !config.enabled) return;
        int level = resolveLevel(owner, view);
        if (level < 0 || level > 100) return;
        setDecimalText(view, level, owner);
        applyFont(view);
    }

    private static void setDecimalText(TextView view, int level, Object owner) {
        boolean knownSeparateMark = Boolean.TRUE.equals(
                XposedHelpers.getAdditionalInstanceField(view, EXTRA_SEPARATE_PERCENT_MARK));
        ModuleConfig.RuntimeConfig local = config;
        int targetIndex = targetIndexOf(view);
        boolean appendPercent = config.showPercentSymbol
                && !knownSeparateMark && !hasVisiblePercentMark(owner);
        CharSequence text = targetIndex >= 0 && targetIndex == local.debugTargetIndex
                ? formatDebugValue(local.debugTargetValue, appendPercent)
                : formatDecimal(level, appendPercent);
        if (text.toString().contentEquals(view.getText())) return;
        INTERNAL_SET_TEXT.set(true);
        try {
            view.setText(text);
            diagnosticStage = Math.max(diagnosticStage, StatusContract.STAGE_APPLIED);
            diagnosticLastApplied = targetIndex >= 0
                    ? "#" + targetIndex + " " + text : text.toString();
            queueHeartbeat(true, "已应用状态栏文字：" + diagnosticLastApplied);
        } finally {
            INTERNAL_SET_TEXT.remove();
        }
    }

    private static int targetIndexOf(TextView view) {
        Object value = XposedHelpers.getAdditionalInstanceField(view, EXTRA_TARGET_INDEX);
        return value instanceof Number ? ((Number) value).intValue() : -1;
    }

    private static CharSequence formatDebugValue(int value, boolean appendPercent) {
        return value + (appendPercent ? "%" : "");
    }


    private static boolean hasVisiblePercentMark(Object owner) {
        if (owner == null) return false;
        try {
            Field markField = findField(owner.getClass(), "mBatteryPercentMarkView");
            if (markField == null) return false;
            markField.setAccessible(true);
            Object mark = markField.get(owner);
            return mark instanceof View && ((View) mark).getVisibility() == View.VISIBLE
                    && ((View) mark).getAlpha() > 0f;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static CharSequence formatDecimal(int level) {
        return formatDecimal(level, config.showPercentSymbol);
    }

    private static CharSequence formatDecimal(int level, boolean appendPercent) {
        ModuleConfig.RuntimeConfig local = config;
        String suffix = appendPercent ? "%" : "";
        if (local.decimals <= 0) return level + suffix;
        double value = estimate(level, sensorSnapshot);
        return String.format(Locale.getDefault(), "%." + local.decimals + "f%s", value, suffix);
    }

    private static double estimate(int level, SensorSnapshot snapshot) {
        if (snapshot == null || !snapshot.isUsable() || snapshot.ageMs() > 15_000) {
            return level;
        }
        return ESTIMATOR.estimate(level, snapshot.counter, snapshot.full, snapshot.status);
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

    /** Parses 0..100 from "38", "38%", or "38.7%" without regex allocation. */
    private static int parsePercentNumber(CharSequence text) {
        if (text == null) return -1;
        String value = text.toString().trim();
        if (value.isEmpty() || value.length() > 8) return -1;
        int length = value.length();
        int index = 0;
        int integer = 0;
        int digits = 0;
        while (index < length) {
            char c = value.charAt(index);
            if (c >= '0' && c <= '9') {
                integer = integer * 10 + (c - '0');
                digits++;
                if (digits > 3 || integer > 100) return -1;
                index++;
                continue;
            }
            break;
        }
        if (digits == 0) return -1;
        if (index < length && (value.charAt(index) == '.' || value.charAt(index) == ',')) {
            index++;
            int decimalDigits = 0;
            while (index < length) {
                char c = value.charAt(index);
                if (c < '0' || c > '9') break;
                decimalDigits++;
                if (decimalDigits > 3) return -1;
                index++;
            }
            if (decimalDigits == 0) return -1;
        }
        while (index < length && Character.isWhitespace(value.charAt(index))) index++;
        if (index < length && value.charAt(index) == '%') index++;
        while (index < length && Character.isWhitespace(value.charAt(index))) index++;
        return index == length && integer <= 100 ? integer : -1;
    }

    private static void recordDuration(long startNanos) {
        long durationMs = TimeUnit.NANOSECONDS.toMillis(
                SystemClock.elapsedRealtimeNanos() - startNanos);
        if (durationMs < 50) return;

        long now = SystemClock.elapsedRealtime();
        if (now - slowWindowStart > 60_000) {
            slowWindowStart = now;
            slowCount.set(0);
        }
        int count = slowCount.incrementAndGet();
        diagnosticLastError = "Hook 回调过慢：" + durationMs + " ms (" + count + "/3)";
        logRateLimited("Slow hook callback: " + durationMs + " ms (" + count + "/3)");
        if (count >= 3 && RUNTIME_DISABLED.compareAndSet(false, true)) {
            diagnosticLastError = "安全熔断：连续 Hook 回调过慢，已停止修改 SystemUI";
            logError("Circuit breaker disabled the module after repeated slow callbacks.");
            queueHeartbeat(true, diagnosticLastError);
        }
    }

    private static void recordFailure(String location, Throwable throwable) {
        long now = SystemClock.elapsedRealtime();
        if (now - failureWindowStart > 60_000) {
            failureWindowStart = now;
            failureCount.set(0);
        }
        int count = failureCount.incrementAndGet();
        diagnosticLastError = location + "：" + compactThrowable(throwable)
                + " (" + count + "/3)";
        logRateLimited(location + " failed (" + count + "/3): "
                + compactThrowable(throwable));
        if (count >= 3 && RUNTIME_DISABLED.compareAndSet(false, true)) {
            diagnosticLastError = "安全熔断：连续异常，已停止修改 SystemUI";
            logError("Circuit breaker disabled the module after repeated errors."
                    + " Original SystemUI behavior continues.");
            queueHeartbeat(true, diagnosticLastError);
        }
    }

    private static void debugSnapshotIfNeeded() {
        ModuleConfig.RuntimeConfig local = config;
        if (!local.debugLog) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastDebugLog < 60_000) return;
        lastDebugLog = now;
        SensorSnapshot snapshot = sensorSnapshot;
        persistentInfo("diagnostic: level=" + snapshot.level
                + ", estimated=" + estimate(snapshot.level, snapshot)
                + ", counter=" + snapshot.counter
                + ", full=" + snapshot.full
                + ", status=" + snapshot.status
                + ", targets=" + TARGETS.size()
                + ", runtimeDisabled=" + RUNTIME_DISABLED.get());
    }

    private static void queueHeartbeat(boolean force, String event) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastHeartbeatSent < StatusContract.SYSTEMUI_HEARTBEAT_INTERVAL_MS) return;
        Context context = systemUiContext != null ? systemUiContext : captureSystemUiContext();
        if (context == null) {
            if (force) logRateLimited("Heartbeat pending: SystemUI context is not ready");
            return;
        }
        lastHeartbeatSent = now;

        SensorSnapshot snapshot = sensorSnapshot;
        int stage = diagnosticStage;
        String hookClass = diagnosticHookClass;
        String hookMethod = diagnosticHookMethod;
        String error = diagnosticLastError;
        String applied = diagnosticLastApplied;
        boolean disabled = RUNTIME_DISABLED.get();
        int targets = TARGETS.size();
        double estimated = snapshot.level >= 0
                ? estimate(snapshot.level, snapshot) : Double.NaN;
        String safeEvent = event == null ? "" : event;

        try {
            WORKER.execute(() -> {
                try {
                    Bundle data = new Bundle();
                    data.putInt(StatusContract.EXTRA_STAGE, stage);
                    data.putString(StatusContract.EXTRA_EVENT, safeEvent);
                    data.putString(StatusContract.EXTRA_VERSION, VERSION);
                    data.putString(StatusContract.EXTRA_PACKAGE, SYSTEM_UI);
                    data.putString(StatusContract.EXTRA_PROCESS, loadedProcess);
                    data.putString(StatusContract.EXTRA_HOOK_CLASS, hookClass);
                    data.putString(StatusContract.EXTRA_HOOK_METHOD, hookMethod);
                    data.putInt(StatusContract.EXTRA_TARGET_COUNT, targets);
                    data.putBoolean(StatusContract.EXTRA_RUNTIME_DISABLED, disabled);
                    data.putString(StatusContract.EXTRA_LAST_ERROR, error);
                    data.putString(StatusContract.EXTRA_LAST_APPLIED, applied);
                    data.putInt(StatusContract.EXTRA_LEVEL, snapshot.level);
                    data.putLong(StatusContract.EXTRA_COUNTER, snapshot.counter);
                    data.putLong(StatusContract.EXTRA_FULL, snapshot.full);
                    data.putString(StatusContract.EXTRA_STATUS, snapshot.status);
                    data.putDouble(StatusContract.EXTRA_ESTIMATED, estimated);
                    data.putBoolean(StatusContract.EXTRA_SYSFS_READABLE, snapshot.isUsable());
                    data.putLong(StatusContract.EXTRA_TIMESTAMP, System.currentTimeMillis());
                    data.putLong(StatusContract.EXTRA_BOOT_ELAPSED, SystemClock.elapsedRealtime());

                    // Primary channel: an explicit ContentProvider call. It is not affected by
                    // broadcast sender-UID quirks found on some HyperOS builds.
                    try {
                        context.getContentResolver().call(
                                Uri.parse(StatusContract.STATUS_PROVIDER_URI),
                                StatusContract.PROVIDER_METHOD_PUBLISH, null, data);
                    } catch (Throwable providerError) {
                        logRateLimited("Status provider call failed: "
                                + compactThrowable(providerError));
                    }

                    // Secondary channel: explicit package component broadcast.
                    try {
                        Intent intent = new Intent(StatusContract.ACTION_STATUS);
                        intent.setComponent(new ComponentName(ModuleConfig.MODULE_PACKAGE,
                                StatusContract.RECEIVER_CLASS));
                        intent.putExtras(data);
                        context.sendBroadcast(intent);
                    } catch (Throwable broadcastError) {
                        logRateLimited("Status broadcast failed: "
                                + compactThrowable(broadcastError));
                    }
                } catch (Throwable t) {
                    logRateLimited("Diagnostic heartbeat failed: " + compactThrowable(t));
                }
            });
        } catch (Throwable ignored) {
            // A saturated or shutting-down worker must never affect SystemUI.
        }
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
            Log.i(TAG, LOG_PREFIX + message);
        } catch (Throwable ignored) {
            // Logging must never affect SystemUI.
        }
    }

    /** Writes a small number of lifecycle milestones to both logcat and LSPosed logs. */
    private static void persistentInfo(String message) {
        try {
            Log.i(TAG, LOG_PREFIX + message);
            enqueueXposedLog(TAG + " " + LOG_PREFIX + message);
        } catch (Throwable ignored) {
            // Logging must never affect SystemUI.
        }
    }

    private static void logError(String message) {
        try {
            Log.e(TAG, LOG_PREFIX + message);
            enqueueXposedLog(TAG + " " + LOG_PREFIX + "ERROR: " + message);
        } catch (Throwable ignored) {
            // Logging must never affect SystemUI.
        }
    }

    private static void logThrowable(String message, Throwable throwable) {
        try {
            Log.e(TAG, LOG_PREFIX + message, throwable);
            enqueueXposedLog(TAG + " " + LOG_PREFIX + "ERROR: " + message
                    + ": " + compactThrowable(throwable));
        } catch (Throwable ignored) {
            // Logging must never affect SystemUI.
        }
    }

    private static void enqueueXposedLog(String line) {
        try {
            WORKER.execute(() -> {
                try {
                    XposedBridge.log(line);
                } catch (Throwable ignored) {
                    // Persistent logging is best-effort only.
                }
            });
        } catch (Throwable ignored) {
            // Executor rejection must never affect SystemUI.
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

    private static final class TargetRef {
        private final WeakReference<TextView> viewReference;
        private final WeakReference<Object> ownerReference;
        private final int targetIndex;
        private final AtomicBoolean uiRefreshQueued = new AtomicBoolean(false);

        TargetRef(TextView view, Object owner, int targetIndex) {
            this.viewReference = new WeakReference<>(view);
            this.ownerReference = new WeakReference<>(owner);
            this.targetIndex = targetIndex;
        }

        boolean isAlive() {
            return viewReference.get() != null;
        }

        void queueUiRefresh() {
            if (RUNTIME_DISABLED.get() || !config.enabled
                    || !uiRefreshQueued.compareAndSet(false, true)) return;
            TextView view = viewReference.get();
            if (view == null) {
                uiRefreshQueued.set(false);
                return;
            }
            boolean posted = view.post(() -> {
                try {
                    if (!RUNTIME_DISABLED.get() && config.enabled) {
                        updateRegisteredTarget(viewReference.get(), ownerReference.get());
                    }
                } catch (Throwable t) {
                    recordFailure("Posted target refresh", t);
                } finally {
                    uiRefreshQueued.set(false);
                }
            });
            if (!posted) uiRefreshQueued.set(false);
        }
    }

    private static final class SensorSnapshot {
        final long counter;
        final long full;
        final int level;
        final String status;
        final long elapsedRealtime;

        SensorSnapshot(long counter, long full, int level,
                       String status, long elapsedRealtime) {
            this.counter = counter;
            this.full = full;
            this.level = level;
            this.status = status;
            this.elapsedRealtime = elapsedRealtime;
        }

        static SensorSnapshot invalid() {
            return new SensorSnapshot(-1, -1, -1, "Unknown", 0);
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
