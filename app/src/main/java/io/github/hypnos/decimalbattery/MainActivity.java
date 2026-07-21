package io.github.hypnos.decimalbattery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Space;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** MIUIX-inspired control center and end-to-end diagnostics dashboard. */
public final class MainActivity extends Activity {

    private static final long PROBE_INTERVAL_MS = 10_000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "DecimalBattery-AppWorker");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean probeInFlight = new AtomicBoolean(false);
    private final DecimalEstimator localEstimator = new DecimalEstimator();

    private SharedPreferences preferences;
    private BatteryProbe.Result localProbe = BatteryProbe.Result.invalid("尚未检测");
    private long lastProbeTime;
    private boolean dark;
    private boolean uiReady;
    private String startupFailure = "";

    private int backgroundColor;
    private int cardColor;
    private int cardSecondaryColor;
    private int primaryTextColor;
    private int secondaryTextColor;
    private int dividerColor;
    private int accentColor;
    private int successColor;
    private int warningColor;
    private int errorColor;

    private TextView heroValue;
    private TextView heroSource;
    private TextView moduleChip;
    private TextView hookChip;
    private TextView conclusionText;
    private TextView stageValue;
    private TextView classValue;
    private TextView targetValue;
    private TextView calculationValue;
    private TextView sensorValue;
    private TextView rootValue;
    private String rootState = "尚未检测";
    private TextView previewValue;
    private TextView fontScaleValue;
    private BatteryCurveView curveView;
    private ProgressBar levelProgress;
    private final List<Button> decimalButtons = new ArrayList<>();
    private final List<Button> fontButtons = new ArrayList<>();

    private final Runnable refreshRunnable = new Runnable() {
        @Override public void run() {
            if (!uiReady) return;
            try {
                refreshDashboard();
                long now = System.currentTimeMillis();
                if (now - lastProbeTime >= PROBE_INTERVAL_MS) requestLocalProbe(false);
                mainHandler.postDelayed(this, 1_000L);
            } catch (Throwable error) {
                uiReady = false;
                startupFailure = stackTrace(error);
                saveStartupFailure(startupFailure);
                showRecoveryUi(startupFailure);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            initializeUi();
            uiReady = true;
        } catch (Throwable error) {
            uiReady = false;
            startupFailure = stackTrace(error);
            saveStartupFailure(startupFailure);
            showRecoveryUi(startupFailure);
        }
    }

    private void initializeUi() {
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        initColors();
        configureWindow();
        preferences = ModuleConfig.openForUi(this);
        ModuleConfig.sanitizeForUi(preferences);
        View content = buildContent();
        setContentView(content);
        applySystemBarAppearanceAfterAttach();
        updateSettingControls();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!uiReady) return;
        mainHandler.removeCallbacks(refreshRunnable);
        mainHandler.post(refreshRunnable);
        requestLocalProbe(true);
    }

    @Override
    protected void onPause() {
        if (uiReady) mainHandler.removeCallbacks(refreshRunnable);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private void initColors() {
        accentColor = Color.rgb(52, 130, 255);
        successColor = Color.rgb(43, 164, 95);
        warningColor = Color.rgb(236, 151, 31);
        errorColor = Color.rgb(232, 73, 73);
        if (dark) {
            backgroundColor = Color.rgb(14, 14, 16);
            cardColor = Color.rgb(28, 28, 31);
            cardSecondaryColor = Color.rgb(38, 38, 42);
            primaryTextColor = Color.rgb(245, 245, 247);
            secondaryTextColor = Color.rgb(162, 162, 170);
            dividerColor = Color.rgb(53, 53, 58);
        } else {
            backgroundColor = Color.rgb(245, 245, 247);
            cardColor = Color.WHITE;
            cardSecondaryColor = Color.rgb(242, 243, 247);
            primaryTextColor = Color.rgb(28, 28, 30);
            secondaryTextColor = Color.rgb(116, 116, 124);
            dividerColor = Color.rgb(225, 225, 230);
        }
    }

    private void configureWindow() {
        Window window = getWindow();
        window.setStatusBarColor(backgroundColor);
        window.setNavigationBarColor(backgroundColor);
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                window.setDecorFitsSystemWindows(false);
            } catch (Throwable ignored) {
                // Insets listener below remains the fallback.
            }
        }
        // Do not call Window#getInsetsController before the decor view is attached. Some
        // HyperOS builds return a PhoneWindow whose DecorView is still null at this point.
        if (android.os.Build.VERSION.SDK_INT < 30 && !dark) {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                            | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    private void applySystemBarAppearanceAfterAttach() {
        View decor = getWindow().getDecorView();
        decor.post(() -> {
            try {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    WindowInsetsController controller = decor.getWindowInsetsController();
                    if (controller != null) {
                        int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        controller.setSystemBarsAppearance(dark ? 0 : mask, mask);
                    }
                }
            } catch (Throwable ignored) {
                // Theme attributes already provide a safe fallback.
            }
        });
    }

    private View buildContent() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(backgroundColor);
        scroll.setClipToPadding(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        applySystemBarInsets(scroll);

        LinearLayout root = vertical();
        int side = dp(18);
        root.setPadding(side, dp(16), side, dp(36));
        scroll.addView(root, matchWrap());

        LinearLayout header = vertical();
        header.setPadding(dp(4), dp(8), dp(4), dp(18));
        TextView title = text("小数电量", 31, primaryTextColor, Typeface.BOLD);
        header.addView(title, matchWrap());
        TextView subtitle = text("HyperOS 状态栏小数电量", 13,
                secondaryTextColor, Typeface.NORMAL);
        subtitle.setPadding(0, dp(3), 0, 0);
        header.addView(subtitle, matchWrap());
        root.addView(header, matchWrap());

        root.addView(buildHeroCard(), matchWrapWithBottom(14));
        root.addView(buildDiagnosisCard(), matchWrapWithBottom(14));
        root.addView(buildCurveCard(), matchWrapWithBottom(14));
        root.addView(buildSettingsCard(), matchWrapWithBottom(14));
        root.addView(buildActionsCard(), matchWrapWithBottom(14));

        TextView footer = text("v3.3.0 · 作用域 com.android.systemui",
                12, secondaryTextColor, Typeface.NORMAL);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(8), 0, dp(10));
        root.addView(footer, matchWrap());
        return scroll;
    }

    private void applySystemBarInsets(View view) {
        view.setOnApplyWindowInsetsListener((target, insets) -> {
            try {
                int top;
                int bottom;
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    Insets bars = insets.getInsets(WindowInsets.Type.systemBars()
                            | WindowInsets.Type.displayCutout());
                    top = bars.top;
                    bottom = bars.bottom;
                } else {
                    top = insets.getSystemWindowInsetTop();
                    bottom = insets.getSystemWindowInsetBottom();
                }
                target.setPadding(0, top, 0, bottom);
            } catch (Throwable ignored) {
                target.setPadding(0, dp(28), 0, dp(16));
            }
            return insets;
        });
        view.post(view::requestApplyInsets);
    }

    private View buildHeroCard() {
        LinearLayout card = card();
        LinearLayout top = horizontal();
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout valueBox = vertical();
        TextView label = text("当前小数电量", 13, secondaryTextColor, Typeface.NORMAL);
        valueBox.addView(label, matchWrap());
        heroValue = text("—", 46, primaryTextColor, Typeface.BOLD);
        // Avoid vendor TextView implementation differences during startup.
        heroValue.setLetterSpacing(0f);
        valueBox.addView(heroValue, matchWrap());
        heroSource = text("正在读取电池数据", 13, secondaryTextColor, Typeface.NORMAL);
        valueBox.addView(heroSource, matchWrap());
        top.addView(valueBox, weightWrap(1));

        ImageView batteryIcon = new ImageView(this);
        batteryIcon.setImageResource(io.github.hypnos.decimalbattery.R.drawable.ic_battery_status);
        batteryIcon.setImageTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        batteryIcon.setPadding(dp(15), dp(15), dp(15), dp(15));
        batteryIcon.setBackground(round(accentColor, 20));
        top.addView(batteryIcon, fixed(dp(58), dp(58)));
        card.addView(top, matchWrap());

        levelProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        levelProgress.setMax(1000);
        levelProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(accentColor));
        levelProgress.setProgressBackgroundTintList(
                android.content.res.ColorStateList.valueOf(cardSecondaryColor));
        LinearLayout.LayoutParams progressParams = match(dp(5));
        progressParams.topMargin = dp(18);
        card.addView(levelProgress, progressParams);

        LinearLayout chips = horizontal();
        chips.setPadding(0, dp(16), 0, 0);
        moduleChip = chip("模块状态待检测", secondaryTextColor, cardSecondaryColor);
        hookChip = chip("Hook 状态待检测", secondaryTextColor, cardSecondaryColor);
        chips.addView(moduleChip, wrapWrapWithEnd(8));
        chips.addView(hookChip, wrapWrap());
        card.addView(chips, matchWrap());
        return card;
    }

    private View buildDiagnosisCard() {
        LinearLayout card = card();
        addSectionHeader(card, "运行状态", "模块加载、Hook 与电量计算状态");

        conclusionText = text("正在检测 SystemUI 模块状态…", 15, primaryTextColor, Typeface.BOLD);
        conclusionText.setPadding(dp(14), dp(12), dp(14), dp(12));
        conclusionText.setBackground(round(cardSecondaryColor, 16));
        card.addView(conclusionText, matchWrapWithBottom(12));

        stageValue = addStatusRow(card, "模块连接", "等待检测");
        classValue = addStatusRow(card, "电池类与方法", "等待检测");
        targetValue = addStatusRow(card, "状态栏文字视图", "等待检测");
        calculationValue = addStatusRow(card, "小数计算链路", "正在独立检测");
        sensorValue = addStatusRow(card, "电池传感器", "正在读取");
        rootValue = addStatusRow(card, "Root 授权", "尚未检测");
        return card;
    }

    private View buildCurveCard() {
        LinearLayout card = card();
        addSectionHeader(card, "电量曲线", "最近采样的小数电量变化");
        curveView = new BatteryCurveView(this);
        curveView.setDark(dark);
        card.addView(curveView, match(dp(210)));
        return card;
    }

    @SuppressWarnings("deprecation")
    private View buildSettingsCard() {
        LinearLayout card = card();
        addSectionHeader(card, "显示设置", "修改后约 10 秒内同步到 SystemUI");

        Switch enabled = addSwitch(card, "启用小数电量", "关闭后保留原系统显示",
                preferences.getBoolean(ModuleConfig.KEY_ENABLED, true));
        enabled.setOnCheckedChangeListener((button, checked) -> saveBoolean(
                ModuleConfig.KEY_ENABLED, checked));

        addSmallLabel(card, "小数位数");
        LinearLayout decimals = horizontal();
        for (int i = 0; i <= 3; i++) {
            final int value = i;
            Button button = pillButton(i + " 位");
            button.setOnClickListener(v -> {
                preferences.edit().putInt(ModuleConfig.KEY_DECIMALS, value).apply();
                updateSettingControls();
            });
            decimalButtons.add(button);
            decimals.addView(button, weightWrap(1));
        }
        card.addView(decimals, matchWrapWithBottom(14));

        LinearLayout fontLine = horizontal();
        fontLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView fontLabel = text("字体大小", 16, primaryTextColor, Typeface.NORMAL);
        fontLine.addView(fontLabel, weightWrap(1));
        fontScaleValue = text("100%", 14, accentColor, Typeface.BOLD);
        fontLine.addView(fontScaleValue, wrapWrap());
        card.addView(fontLine, matchWrap());

        SeekBar fontScale = new SeekBar(this);
        fontScale.setMax(70);
        fontScale.setProgress(preferences.getInt(ModuleConfig.KEY_FONT_SCALE,
                ModuleConfig.DEFAULT_FONT_SCALE) - 70);
        fontScale.setProgressTintList(android.content.res.ColorStateList.valueOf(accentColor));
        fontScale.setThumbTintList(android.content.res.ColorStateList.valueOf(accentColor));
        fontScale.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int scale = progress + 70;
                fontScaleValue.setText(scale + "%");
                if (fromUser) preferences.edit().putInt(ModuleConfig.KEY_FONT_SCALE, scale).apply();
                updatePreview();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        card.addView(fontScale, matchWrapWithBottom(12));

        addSmallLabel(card, "字体样式");
        HorizontalScrollView fontScroll = new HorizontalScrollView(this);
        fontScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout fontPills = horizontal();
        String[][] styles = {
                {"system", "系统"}, {"normal", "常规"}, {"medium", "Medium"},
                {"bold", "粗体"}, {"monospace", "等宽"}
        };
        for (String[] style : styles) {
            Button button = pillButton(style[1]);
            button.setTag(style[0]);
            button.setOnClickListener(v -> {
                preferences.edit().putString(ModuleConfig.KEY_FONT_STYLE,
                        String.valueOf(v.getTag())).apply();
                updateSettingControls();
            });
            fontButtons.add(button);
            fontPills.addView(button, wrapWrapWithEnd(8));
        }
        fontScroll.addView(fontPills, wrapWrap());
        card.addView(fontScroll, matchWrapWithBottom(14));

        Switch percent = addSwitch(card, "显示 % 符号", "检测到小米独立百分号视图时自动避免重复",
                preferences.getBoolean(ModuleConfig.KEY_SHOW_PERCENT, true));
        percent.setOnCheckedChangeListener((button, checked) -> saveBoolean(
                ModuleConfig.KEY_SHOW_PERCENT, checked));

        Switch fallback = addSwitch(card, "兼容回退 Hook", "异常机型才开启；开启后需重启 SystemUI",
                preferences.getBoolean(ModuleConfig.KEY_FALLBACK_HOOK, false));
        fallback.setOnCheckedChangeListener((button, checked) -> saveBoolean(
                ModuleConfig.KEY_FALLBACK_HOOK, checked));

        Switch debug = addSwitch(card, "详细调试日志", "日常建议关闭，诊断卡不依赖此开关",
                preferences.getBoolean(ModuleConfig.KEY_DEBUG_LOG, false));
        debug.setOnCheckedChangeListener((button, checked) -> saveBoolean(
                ModuleConfig.KEY_DEBUG_LOG, checked));

        previewValue = text("38.7%", 27, primaryTextColor, Typeface.BOLD);
        previewValue.setGravity(Gravity.CENTER);
        previewValue.setPadding(dp(12), dp(18), dp(12), dp(18));
        previewValue.setBackground(round(cardSecondaryColor, 18));
        card.addView(previewValue, matchWrap());
        return card;
    }

    private View buildActionsCard() {
        LinearLayout card = card();
        addSectionHeader(card, "维护工具", "重新加载模块与查看诊断信息");

        Button restart = primaryButton("重启系统界面");
        restart.setOnClickListener(v -> restartSystemUi());
        card.addView(restart, match(dp(50)));

        LinearLayout row = horizontal();
        row.setPadding(0, dp(10), 0, 0);
        Button refresh = secondaryButton("立即诊断");
        refresh.setOnClickListener(v -> requestLocalProbe(true));
        Button events = secondaryButton("查看事件");
        events.setOnClickListener(v -> showEvents());
        row.addView(refresh, weightMatch(1));
        LinearLayout.LayoutParams second = weightMatch(1);
        second.leftMargin = dp(10);
        row.addView(events, second);
        card.addView(row, match(dp(48)));

        LinearLayout debugRow = horizontal();
        debugRow.setPadding(0, dp(10), 0, 0);
        Button testTarget = secondaryButton("测试下一个目标 100%");
        testTarget.setOnClickListener(v -> testNextTarget());
        Button clearTarget = secondaryButton("关闭目标测试");
        clearTarget.setOnClickListener(v -> clearTargetTest());
        debugRow.addView(testTarget, weightMatch(1));
        LinearLayout.LayoutParams clearParams = weightMatch(1);
        clearParams.leftMargin = dp(10);
        debugRow.addView(clearTarget, clearParams);
        card.addView(debugRow, match(dp(48)));

        Button raw = textButton("查看模块日志");
        raw.setOnClickListener(v -> showRawLogs());
        card.addView(raw, match(dp(46)));
        return card;
    }

    private void refreshDashboard() {
        DiagnosticStore.Snapshot snapshot = DiagnosticStore.read(this);
        long now = System.currentTimeMillis();
        boolean fresh = snapshot.heartbeatFresh(now);
        double displayValue = Double.NaN;
        String source;

        if (fresh && !Double.isNaN(snapshot.estimated)) {
            displayValue = snapshot.estimated;
            source = "SystemUI 模块实时计算";
        } else if (localProbe.usable()) {
            displayValue = localEstimator.estimate(localProbe.level, localProbe.counter,
                    localProbe.full, localProbe.status);
            source = "应用本地计算";
        } else {
            source = "尚无有效电量采样";
        }

        int decimals = preferences.getInt(ModuleConfig.KEY_DECIMALS,
                ModuleConfig.DEFAULT_DECIMALS);
        boolean showPercent = preferences.getBoolean(ModuleConfig.KEY_SHOW_PERCENT, true);
        if (Double.isNaN(displayValue)) {
            heroValue.setText("—");
            levelProgress.setProgress(0);
        } else {
            heroValue.setText(String.format(Locale.getDefault(), "%."
                    + decimals + "f%s", displayValue, showPercent ? "%" : ""));
            levelProgress.setProgress((int) Math.round(displayValue * 10));
        }
        heroSource.setText(source);

        if (fresh) {
            styleChip(moduleChip, "SystemUI 已连接", successColor);
        } else {
            styleChip(moduleChip, "SystemUI 未连接", errorColor);
        }

        if (fresh && snapshot.stage >= StatusContract.STAGE_APPLIED
                && !snapshot.runtimeDisabled) {
            styleChip(hookChip, "Hook 已生效", successColor);
        } else if (fresh && snapshot.stage >= StatusContract.STAGE_HOOK_INSTALLED) {
            styleChip(hookChip, "Hook 已安装", warningColor);
        } else {
            styleChip(hookChip, "Hook 未生效", errorColor);
        }

        stageValue.setText(fresh
                ? StatusContract.stageName(snapshot.stage) + " · " + relativeTime(snapshot.timestamp)
                : "未收到 SystemUI 模块心跳");
        String classMethod = joinNonEmpty(snapshot.hookClass, snapshot.hookMethod, " # ");
        int debugTarget = preferences.getInt(ModuleConfig.KEY_DEBUG_TARGET_INDEX, -1);
        String debugSuffix = debugTarget >= 0 ? " · 测试 #" + debugTarget + "=100%" : "";
        classValue.setText(classMethod.isEmpty() ? "尚未命中" : classMethod);
        targetValue.setText(snapshot.targetCount > 0
                ? snapshot.targetCount + " 个目标 · 最近写入 "
                        + emptyAs(snapshot.lastApplied, "等待刷新") + debugSuffix
                : "尚未识别电量文字视图");

        String hookCalculation = snapshot.sysfsReadable && !Double.isNaN(snapshot.estimated)
                ? String.format(Locale.getDefault(), "SystemUI %.3f%%", snapshot.estimated)
                : "SystemUI 未产出有效计算";
        String localCalculation = localProbe.usable()
                ? String.format(Locale.getDefault(), "；本地 %.3f%%（原始比值 %.3f%%）",
                        localEstimator.estimate(localProbe.level, localProbe.counter,
                                localProbe.full, localProbe.status), localProbe.rawRatio())
                : "；本地读取失败";
        calculationValue.setText(hookCalculation + localCalculation);

        if (localProbe.usable()) {
            sensorValue.setText(String.format(Locale.getDefault(),
                    "capacity=%d · counter=%d · full=%d · %s%s",
                    localProbe.level, localProbe.counter, localProbe.full, localProbe.status,
                    localProbe.usedRoot ? " · Root" : " · 直接读取"));
        } else {
            sensorValue.setText("不可读：" + emptyAs(localProbe.error, "未知原因"));
        }
        if (rootValue != null) {
            rootValue.setText(rootState);
        }

        conclusionText.setText(buildConclusion(snapshot, fresh));
        int conclusionColor = diagnosisColor(snapshot, fresh);
        conclusionText.setTextColor(conclusionColor);
        conclusionText.setBackground(round(withAlpha(conclusionColor, dark ? 35 : 24), 16));

        curveView.setSamples(DiagnosticStore.samples(this));
        updatePreview();
    }

    private String buildConclusion(DiagnosticStore.Snapshot snapshot, boolean fresh) {
        if (!fresh) {
            if (localProbe.usable()) {
                return "本地电量计算正常，但未收到 SystemUI 模块心跳。请确认 LSPosed 已启用模块、作用域已勾选 com.android.systemui，然后重启系统界面。";
            }
            return "未收到 SystemUI 模块心跳，电池节点读取也未成功。请检查 LSPosed 模块开关、com.android.systemui 作用域和 Root 授权。";
        }
        if (snapshot.runtimeDisabled) {
            return "模块已进入安全保护状态，SystemUI 保持原始显示。原因："
                    + emptyAs(snapshot.lastError, "连续异常或回调耗时过长");
        }
        if (snapshot.stage == StatusContract.STAGE_LOADED) {
            return "模块已加载到 SystemUI，但尚未识别电池视图类。";
        }
        if (snapshot.stage == StatusContract.STAGE_CLASS_FOUND) {
            return "已识别电池视图类，但刷新方法尚未完成 Hook。";
        }
        if (snapshot.stage == StatusContract.STAGE_HOOK_INSTALLED) {
            return "刷新方法已完成 Hook，正在等待状态栏电量文字视图创建。";
        }
        if (!snapshot.sysfsReadable || Double.isNaN(snapshot.estimated)) {
            return "Hook 已命中状态栏视图，但 SystemUI 无法读取电量计数节点，当前保留系统整数显示。";
        }
        if (snapshot.stage >= StatusContract.STAGE_APPLIED) {
            return "运行正常：状态栏已写入 "
                    + emptyAs(snapshot.lastApplied, "小数电量")
                    + "，已识别 " + snapshot.targetCount + " 个目标视图。";
        }
        return "模块通信正常，正在等待下一次状态栏电量刷新。";
    }

    private int diagnosisColor(DiagnosticStore.Snapshot snapshot, boolean fresh) {
        if (snapshot.runtimeDisabled) return errorColor;
        if (!fresh) return errorColor;
        if (snapshot.stage >= StatusContract.STAGE_APPLIED && snapshot.sysfsReadable) {
            return successColor;
        }
        return warningColor;
    }

    private void requestLocalProbe(boolean userInitiated) {
        if (!probeInFlight.compareAndSet(false, true)) return;
        lastProbeTime = System.currentTimeMillis();
        executor.execute(() -> {
            BatteryProbe.Result result = BatteryProbe.read();
            String newRootState = probeRootState();
            double estimated = Double.NaN;
            if (result.usable()) {
                estimated = localEstimator.estimate(result.level, result.counter,
                        result.full, result.status);
                DiagnosticStore.appendLocalSample(this, System.currentTimeMillis(),
                        estimated, result.level, result.counter, result.status);
            }
            localProbe = result;
            rootState = newRootState;
            probeInFlight.set(false);
            mainHandler.post(() -> {
                refreshDashboard();
                if (userInitiated) {
                    Toast.makeText(this, result.usable()
                            ? "诊断数据已刷新" : "电池节点读取失败：" + result.error,
                            Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private String probeRootState() {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) output.append(line).append(' ');
            }
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return "授权超时或被拒绝";
            }
            String text = output.toString().trim();
            if (process.exitValue() == 0 && "0".equals(text)) return "已授权（uid=0）";
            return "未获得 Root：su 返回 " + process.exitValue()
                    + (TextUtils.isEmpty(text) ? "" : " · " + text);
        } catch (Throwable t) {
            return "未获得 Root：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " · " + t.getMessage());
        } finally {
            if (process != null) process.destroy();
        }
    }


    private void testNextTarget() {
        DiagnosticStore.Snapshot snapshot = DiagnosticStore.read(this);
        int count = Math.max(0, snapshot.targetCount);
        if (count <= 0 || !snapshot.heartbeatFresh(System.currentTimeMillis())) {
            Toast.makeText(this, "还没有可测试目标，请先重启 SystemUI 并等待 Hook 命中",
                    Toast.LENGTH_LONG).show();
            return;
        }
        int current = preferences.getInt(ModuleConfig.KEY_DEBUG_TARGET_INDEX, -1);
        int next = (current + 1) % count;
        preferences.edit()
                .putInt(ModuleConfig.KEY_DEBUG_TARGET_INDEX, next)
                .putInt(ModuleConfig.KEY_DEBUG_TARGET_VALUE, 100)
                .apply();
        Toast.makeText(this, "正在测试目标 #" + next + " = 100%，请观察状态栏",
                Toast.LENGTH_LONG).show();
    }

    private void clearTargetTest() {
        preferences.edit()
                .putInt(ModuleConfig.KEY_DEBUG_TARGET_INDEX, -1)
                .putInt(ModuleConfig.KEY_DEBUG_TARGET_VALUE, 100)
                .apply();
        Toast.makeText(this, "已关闭目标测试，SystemUI 将恢复正常小数显示",
                Toast.LENGTH_LONG).show();
    }


    private void restartSystemUi() {
        DiagnosticStore.clearAll(this);
        refreshDashboard();
        Toast.makeText(this, "正在重启系统界面，状态栏会短暂消失",
                Toast.LENGTH_LONG).show();
        executor.execute(() -> {
            int code = runRootCommand("pkill -TERM -f com.android.systemui 2>/dev/null "
                    + "|| killall com.android.systemui 2>/dev/null");
            mainHandler.post(() -> Toast.makeText(this,
                    code == 0 ? "系统界面已重启，正在重新检测模块状态"
                            : "重启失败，请确认 Magisk Root 授权",
                    Toast.LENGTH_LONG).show());
        });
    }

    private void showEvents() {
        DiagnosticStore.Snapshot snapshot = DiagnosticStore.read(this);
        String events = snapshot.events;
        if (TextUtils.isEmpty(events)) events = "暂无诊断事件。重启系统界面后将记录模块载入、Hook、视图识别和文字写入状态。";
        String[] lines = events.split("\\n");
        StringBuilder reversed = new StringBuilder();
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM);
        for (int i = lines.length - 1; i >= 0; i--) {
            String[] parts = lines[i].split("\\t", 2);
            if (parts.length == 2) {
                try {
                    reversed.append(format.format(new Date(Long.parseLong(parts[0]))))
                            .append("  ").append(parts[1]).append('\n');
                } catch (NumberFormatException ignored) {
                    reversed.append(lines[i]).append('\n');
                }
            }
        }
        showTextDialog("诊断事件（最新在前）", reversed.toString(), true,
                () -> {
                    DiagnosticStore.clearEvents(this);
                    Toast.makeText(this, "事件已清空", Toast.LENGTH_SHORT).show();
                });
    }

    private void showRawLogs() {
        Toast.makeText(this, "正在读取模块日志", Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            String output = runRootOutput("logcat -d -v time -t 3000 2>/dev/null "
                    + "| grep -F '[DBX' | tail -n 200");
            if (TextUtils.isEmpty(output)) {
                output = "未找到模块日志。请先重启系统界面，再返回首页查看模块连接状态。";
            }
            String finalOutput = output;
            mainHandler.post(() -> showTextDialog("模块日志（最近 200 条）",
                    finalOutput, false, null));
        });
    }

    private void showTextDialog(String title, String content, boolean canClear,
                                Runnable clearAction) {
        TextView view = text(content, 12, primaryTextColor, Typeface.NORMAL);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextIsSelectable(true);
        view.setPadding(dp(18), dp(12), dp(18), dp(12));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view, matchWrap());
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(title)
                .setView(scroll)
                .setPositiveButton("复制", (dialog, which) -> copy(content))
                .setNegativeButton("关闭", null);
        if (canClear) builder.setNeutralButton("清空", (dialog, which) -> {
            if (clearAction != null) clearAction.run();
        });
        builder.show();
    }

    private void copy(String text) {
        ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (manager != null) manager.setPrimaryClip(ClipData.newPlainText("DecimalBattery", text));
        Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
    }

    private int runRootCommand(String command) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return -1;
            }
            return process.exitValue();
        } catch (Throwable ignored) {
            return -1;
        } finally {
            if (process != null) process.destroy();
        }
    }

    private String runRootOutput(String command) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) output.append(line).append('\n');
            }
            if (!process.waitFor(8, TimeUnit.SECONDS)) process.destroyForcibly();
            return output.toString().trim();
        } catch (Throwable t) {
            return "读取失败：" + t.getClass().getSimpleName() + " · " + t.getMessage();
        } finally {
            if (process != null) process.destroy();
        }
    }

    private void saveBoolean(String key, boolean value) {
        preferences.edit().putBoolean(key, value).apply();
        updateSettingControls();
    }

    private void updateSettingControls() {
        int selectedDecimals = preferences.getInt(ModuleConfig.KEY_DECIMALS,
                ModuleConfig.DEFAULT_DECIMALS);
        for (int i = 0; i < decimalButtons.size(); i++) {
            stylePill(decimalButtons.get(i), i == selectedDecimals);
        }
        String selectedFont = preferences.getString(ModuleConfig.KEY_FONT_STYLE,
                ModuleConfig.DEFAULT_FONT_STYLE);
        for (Button button : fontButtons) {
            stylePill(button, String.valueOf(button.getTag()).equals(selectedFont));
        }
        if (fontScaleValue != null) {
            fontScaleValue.setText(preferences.getInt(ModuleConfig.KEY_FONT_SCALE,
                    ModuleConfig.DEFAULT_FONT_SCALE) + "%");
        }
        updatePreview();
    }

    private void updatePreview() {
        if (previewValue == null || preferences == null) return;
        int decimals = preferences.getInt(ModuleConfig.KEY_DECIMALS,
                ModuleConfig.DEFAULT_DECIMALS);
        boolean percent = preferences.getBoolean(ModuleConfig.KEY_SHOW_PERCENT, true);
        previewValue.setText(String.format(Locale.getDefault(), "%."
                + decimals + "f%s", 38.742, percent ? "%" : ""));
        int scale = preferences.getInt(ModuleConfig.KEY_FONT_SCALE,
                ModuleConfig.DEFAULT_FONT_SCALE);
        previewValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 27f * scale / 100f);
        String style = preferences.getString(ModuleConfig.KEY_FONT_STYLE,
                ModuleConfig.DEFAULT_FONT_STYLE);
        switch (style == null ? "system" : style) {
            case "normal": previewValue.setTypeface(Typeface.DEFAULT, Typeface.NORMAL); break;
            case "medium": previewValue.setTypeface(Typeface.create("sans-serif-medium",
                    Typeface.NORMAL)); break;
            case "bold": previewValue.setTypeface(Typeface.DEFAULT, Typeface.BOLD); break;
            case "monospace": previewValue.setTypeface(Typeface.MONOSPACE); break;
            default: previewValue.setTypeface(Typeface.DEFAULT); break;
        }
    }

    private void showRecoveryUi(String details) {
        try {
            mainHandler.removeCallbacks(refreshRunnable);
            LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setPadding(dp(22), dp(28), dp(22), dp(28));
            root.setBackgroundColor(Color.rgb(245, 245, 247));

            TextView title = new TextView(this);
            title.setText("小数电量 · 安全恢复模式");
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 25);
            title.setTextColor(Color.rgb(28, 28, 30));
            title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            root.addView(title, new LinearLayout.LayoutParams(-1, -2));

            TextView summary = new TextView(this);
            summary.setText("主界面初始化发生异常，应用已进入安全恢复模式。请先点击“重置界面设置并重开”；若问题仍然存在，再复制下方崩溃信息。");
            summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            summary.setTextColor(Color.rgb(80, 80, 86));
            summary.setPadding(0, dp(12), 0, dp(18));
            root.addView(summary, new LinearLayout.LayoutParams(-1, -2));

            Button reset = new Button(this);
            reset.setText("重置界面设置并重开");
            reset.setAllCaps(false);
            reset.setOnClickListener(v -> {
                try {
                    SharedPreferences prefs = getSharedPreferences(
                            ModuleConfig.PREFS_NAME, Context.MODE_PRIVATE);
                    prefs.edit().clear().commit();
                    DiagnosticStore.clearAll(this);
                    recreate();
                } catch (Throwable ignored) {
                    recreate();
                }
            });
            root.addView(reset, new LinearLayout.LayoutParams(-1, dp(52)));

            Button copy = new Button(this);
            copy.setText("复制崩溃信息");
            copy.setAllCaps(false);
            copy.setOnClickListener(v -> copy(details));
            LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(-1, dp(48));
            copyParams.topMargin = dp(10);
            root.addView(copy, copyParams);

            TextView trace = new TextView(this);
            trace.setText(details);
            trace.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            trace.setTextColor(Color.rgb(110, 35, 35));
            trace.setTypeface(Typeface.MONOSPACE);
            trace.setTextIsSelectable(true);
            trace.setPadding(0, dp(18), 0, dp(30));

            ScrollView scroll = new ScrollView(this);
            applySystemBarInsets(scroll);
            scroll.addView(root, new ScrollView.LayoutParams(-1, -2));
            root.addView(trace, new LinearLayout.LayoutParams(-1, -2));
            setContentView(scroll);
            applySystemBarAppearanceAfterAttach();
        } catch (Throwable ignored) {
            TextView emergency = new TextView(this);
            emergency.setText("小数电量启动失败\n\n" + details);
            emergency.setTextIsSelectable(true);
            emergency.setPadding(24, 24, 24, 24);
            setContentView(emergency);
        }
    }

    private void saveStartupFailure(String details) {
        try {
            getSharedPreferences("startup_crash", Context.MODE_PRIVATE)
                    .edit().putLong("time", System.currentTimeMillis())
                    .putString("trace", details).commit();
        } catch (Throwable ignored) {
            // Never throw while handling a crash.
        }
    }

    private String stackTrace(Throwable error) {
        try {
            java.io.StringWriter writer = new java.io.StringWriter();
            java.io.PrintWriter printer = new java.io.PrintWriter(writer);
            error.printStackTrace(printer);
            printer.flush();
            return writer.toString();
        } catch (Throwable ignored) {
            return error.getClass().getName() + ": " + error.getMessage();
        }
    }

    private TextView addStatusRow(LinearLayout card, String label, String initial) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(11), 0, dp(11));
        TextView name = text(label, 14, secondaryTextColor, Typeface.NORMAL);
        row.addView(name, fixed(dp(118), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView value = text(initial, 14, primaryTextColor, Typeface.NORMAL);
        value.setGravity(Gravity.END);
        row.addView(value, weightWrap(1));
        card.addView(row, matchWrap());
        View divider = new View(this);
        divider.setBackgroundColor(dividerColor);
        LinearLayout.LayoutParams dp = match(1);
        dp.leftMargin = dp(118);
        card.addView(divider, dp);
        return value;
    }

    private Switch addSwitch(LinearLayout card, String title, String subtitle, boolean checked) {
        LinearLayout row = horizontal();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(11), 0, dp(11));
        LinearLayout labels = vertical();
        labels.addView(text(title, 16, primaryTextColor, Typeface.NORMAL), matchWrap());
        TextView sub = text(subtitle, 12, secondaryTextColor, Typeface.NORMAL);
        sub.setPadding(0, dp(2), dp(8), 0);
        labels.addView(sub, matchWrap());
        row.addView(labels, weightWrap(1));
        Switch toggle = new Switch(this);
        toggle.setChecked(checked);
        // Do not call setButtonTintList(null): some vendor framework Switch implementations
        // dereference a missing button drawable during construction.
        row.addView(toggle, wrapWrap());
        card.addView(row, matchWrap());
        return toggle;
    }

    private void addSectionHeader(LinearLayout card, String title, String subtitle) {
        TextView heading = text(title, 20, primaryTextColor, Typeface.BOLD);
        card.addView(heading, matchWrap());
        TextView sub = text(subtitle, 12, secondaryTextColor, Typeface.NORMAL);
        sub.setPadding(0, dp(2), 0, dp(12));
        card.addView(sub, matchWrap());
    }

    private void addSmallLabel(LinearLayout card, String label) {
        TextView view = text(label, 13, secondaryTextColor, Typeface.BOLD);
        view.setPadding(0, dp(10), 0, dp(8));
        card.addView(view, matchWrap());
    }

    private LinearLayout card() {
        LinearLayout card = vertical();
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        card.setBackground(round(cardColor, 24));
        card.setElevation(dp(1));
        return card;
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout horizontal() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        return layout;
    }

    private TextView text(String value, float sp, int color, int style) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create("sans-serif", style));
        view.setLineSpacing(0, 1.08f);
        return view;
    }

    private TextView chip(String value, int color, int background) {
        TextView view = text(value, 12, color, Typeface.BOLD);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(11), dp(7), dp(11), dp(7));
        view.setBackground(round(background, 50));
        return view;
    }

    private void styleChip(TextView chip, String value, int color) {
        chip.setText(value);
        chip.setTextColor(color);
        chip.setBackground(round(withAlpha(color, dark ? 40 : 25), 50));
    }

    private Button pillButton(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        button.setAllCaps(false);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        stylePill(button, false);
        return button;
    }

    private void stylePill(Button button, boolean selected) {
        button.setTextColor(selected ? Color.WHITE : primaryTextColor);
        button.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
        button.setBackground(round(selected ? accentColor : cardSecondaryColor, 18));
    }

    private Button primaryButton(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextColor(Color.WHITE);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setAllCaps(false);
        button.setBackground(round(accentColor, 17));
        return button;
    }

    private Button secondaryButton(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextColor(primaryTextColor);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        button.setAllCaps(false);
        button.setBackground(round(cardSecondaryColor, 16));
        return button;
    }

    private Button textButton(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextColor(accentColor);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        button.setAllCaps(false);
        button.setBackgroundColor(Color.TRANSPARENT);
        return button;
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    private String relativeTime(long timestamp) {
        long seconds = Math.max(0, (System.currentTimeMillis() - timestamp) / 1000);
        if (seconds < 5) return "刚刚";
        if (seconds < 60) return seconds + " 秒前";
        return (seconds / 60) + " 分钟前";
    }

    private String joinNonEmpty(String first, String second, String separator) {
        boolean a = !TextUtils.isEmpty(first);
        boolean b = !TextUtils.isEmpty(second);
        if (a && b) return first + separator + second;
        if (a) return first;
        return b ? second : "";
    }

    private String emptyAs(String value, String fallback) {
        return TextUtils.isEmpty(value) ? fallback : value;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams match(int height) {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
    }

    private LinearLayout.LayoutParams fixed(int width, int height) {
        return new LinearLayout.LayoutParams(width, height);
    }

    private LinearLayout.LayoutParams weightWrap(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    private LinearLayout.LayoutParams weightMatch(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
    }

    private LinearLayout.LayoutParams wrapWrapWithEnd(int endDp) {
        LinearLayout.LayoutParams params = wrapWrap();
        params.rightMargin = dp(endDp);
        return params;
    }

    private LinearLayout.LayoutParams matchWrapWithBottom(int bottomDp) {
        LinearLayout.LayoutParams params = matchWrap();
        params.bottomMargin = dp(bottomDp);
        return params;
    }
}
