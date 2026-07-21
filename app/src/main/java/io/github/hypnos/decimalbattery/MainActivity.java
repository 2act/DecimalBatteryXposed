package io.github.hypnos.decimalbattery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Dependency-free MIUIX-like configuration, diagnostics and battery telemetry UI. */
public final class MainActivity extends Activity {
    private static final int C_BG_TOP = 0xFFF4F7F4;
    private static final int C_BG_BOTTOM = 0xFFEFF4EF;
    private static final int C_CARD = 0xF7FFFFFF;
    private static final int C_TEXT = 0xFF161D18;
    private static final int C_MUTED = 0xFF69736A;
    private static final int C_LINE = 0xFFE2E9E1;
    private static final int C_GREEN = 0xFF20B66B;
    private static final int C_ORANGE = 0xFFFF8A2A;
    private static final int C_RED = 0xFFE5484D;

    private static final String[] FONT_LABELS = {
            "跟随系统", "常规", "中等（Medium）", "粗体", "等宽"
    };
    private static final String[] FONT_VALUES = {
            "system", "normal", "medium", "bold", "monospace"
    };

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ArrayList<BatteryPoint> history = new ArrayList<>();
    private final Runnable telemetryTicker = new Runnable() {
        @Override public void run() {
            updateTelemetry();
            handler.postDelayed(this, 5_000);
        }
    };

    private SharedPreferences preferences;
    private TextView activationStatus;
    private TextView hookStatus;
    private TextView prefsStatus;
    private TextView diagnosticSummary;
    private TextView decimalValue;
    private TextView sensorDetails;
    private TextView preview;
    private TextView fontScaleLabel;
    private TextView logView;
    private Button refreshLogButton;
    private BatteryChartView chartView;

    /** Replaced to true by LSPosed when the module is enabled for this app scope. */
    public static boolean isModuleActive() {
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = ModuleConfig.openForUi(this);
        ensureDefaults();
        setContentView(buildUi());
        updatePreview();
        updateActivationCards(null);
        updateTelemetry();
        handler.postDelayed(telemetryTicker, 5_000);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        super.onDestroy();
    }

    private void ensureDefaults() {
        if (!preferences.contains(ModuleConfig.KEY_ENABLED)) {
            preferences.edit()
                    .putBoolean(ModuleConfig.KEY_ENABLED, true)
                    .putInt(ModuleConfig.KEY_DECIMALS, ModuleConfig.DEFAULT_DECIMALS)
                    .putInt(ModuleConfig.KEY_FONT_SCALE, ModuleConfig.DEFAULT_FONT_SCALE)
                    .putString(ModuleConfig.KEY_FONT_STYLE, ModuleConfig.DEFAULT_FONT_STYLE)
                    .putBoolean(ModuleConfig.KEY_SHOW_PERCENT, true)
                    .putBoolean(ModuleConfig.KEY_FALLBACK_HOOK, false)
                    .putBoolean(ModuleConfig.KEY_DEBUG_LOG, false)
                    .apply();
        }
    }

    private View buildUi() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(false);
        GradientDrawable background = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{C_BG_TOP, C_BG_BOTTOM});
        scrollView.setBackground(background);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(24));
        scrollView.addView(root, new ScrollView.LayoutParams(-1, -2));

        TextView title = text("小数电量", 30, C_TEXT, true);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        root.addView(title, matchWrap());

        TextView subtitle = text("MIUIX 风格控制台 · LSPosed / SystemUI 诊断 / 电池估算", 14, C_MUTED, false);
        subtitle.setPadding(0, dp(4), 0, dp(12));
        root.addView(subtitle, matchWrap());

        LinearLayout hero = card(root, 24, dp(16));
        TextView heroLabel = text("当前估算小数电量", 13, C_MUTED, false);
        hero.addView(heroLabel, matchWrap());
        decimalValue = text("--.-%", 44, C_TEXT, true);
        decimalValue.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        hero.addView(decimalValue, matchWrap());
        sensorDetails = text("等待电池传感器数据", 13, C_MUTED, false);
        sensorDetails.setPadding(0, dp(4), 0, 0);
        hero.addView(sensorDetails, matchWrap());

        chartView = new BatteryChartView(this);
        LinearLayout.LayoutParams chartParams = new LinearLayout.LayoutParams(-1, dp(156));
        chartParams.topMargin = dp(14);
        hero.addView(chartView, chartParams);

        LinearLayout statusGrid = new LinearLayout(this);
        statusGrid.setOrientation(LinearLayout.VERTICAL);
        statusGrid.setPadding(0, dp(10), 0, 0);
        root.addView(statusGrid, matchWrap());
        activationStatus = statusPill(statusGrid, "模块激活", C_ORANGE);
        hookStatus = statusPill(statusGrid, "Hook 状态", C_ORANGE);
        prefsStatus = statusPill(statusGrid, "配置共享", C_ORANGE);

        diagnosticSummary = text("点击刷新诊断后会判断：模块是否被 LSPosed 加载、SystemUI 是否进入 Hook、是否注册到电量 TextView、传感器是否能算出小数。", 13, C_MUTED, false);
        diagnosticSummary.setPadding(dp(4), dp(8), dp(4), dp(4));
        root.addView(diagnosticSummary, matchWrap());

        LinearLayout controls = card(root, 22, dp(14));
        addSectionTitle(controls, "显示设置");

        Switch enabled = addSwitch(controls, "启用状态栏小数电量",
                preferences.getBoolean(ModuleConfig.KEY_ENABLED, true));
        enabled.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean(ModuleConfig.KEY_ENABLED, checked).apply();
            updatePreview();
        });

        addLabel(controls, "小数位数");
        Spinner decimalSpinner = new Spinner(this);
        String[] decimalLabels = {"0 位（整数）", "1 位", "2 位", "3 位"};
        decimalSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, decimalLabels));
        decimalSpinner.setSelection(clamp(preferences.getInt(
                ModuleConfig.KEY_DECIMALS, ModuleConfig.DEFAULT_DECIMALS), 0, 3));
        decimalSpinner.setOnItemSelectedListener(new SimpleItemSelectedListener(position -> {
            preferences.edit().putInt(ModuleConfig.KEY_DECIMALS, position).apply();
            updatePreview();
            updateTelemetry();
        }));
        controls.addView(decimalSpinner, matchWrap());

        Switch showPercent = addSwitch(controls, "显示 % 符号",
                preferences.getBoolean(ModuleConfig.KEY_SHOW_PERCENT, true));
        showPercent.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean(ModuleConfig.KEY_SHOW_PERCENT, checked).apply();
            updatePreview();
            updateTelemetry();
        });

        addLabel(controls, "字体样式");
        Spinner fontSpinner = new Spinner(this);
        fontSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, FONT_LABELS));
        fontSpinner.setSelection(indexOfFont(preferences.getString(
                ModuleConfig.KEY_FONT_STYLE, ModuleConfig.DEFAULT_FONT_STYLE)));
        fontSpinner.setOnItemSelectedListener(new SimpleItemSelectedListener(position -> {
            preferences.edit().putString(ModuleConfig.KEY_FONT_STYLE,
                    FONT_VALUES[clamp(position, 0, FONT_VALUES.length - 1)]).apply();
            updatePreview();
        }));
        controls.addView(fontSpinner, matchWrap());

        int fontScale = clamp(preferences.getInt(ModuleConfig.KEY_FONT_SCALE,
                ModuleConfig.DEFAULT_FONT_SCALE), 70, 140);
        fontScaleLabel = addLabel(controls, "字体大小：" + fontScale + "%");
        SeekBar fontScaleBar = new SeekBar(this);
        fontScaleBar.setMax(70);
        fontScaleBar.setProgress(fontScale - 70);
        fontScaleBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int value = progress + 70;
                fontScaleLabel.setText("字体大小：" + value + "%");
                if (fromUser) updatePreviewWithScale(value);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                int value = seekBar.getProgress() + 70;
                preferences.edit().putInt(ModuleConfig.KEY_FONT_SCALE, value).apply();
                updatePreview();
            }
        });
        controls.addView(fontScaleBar, matchWrap());

        preview = text("38.7%", 22, C_TEXT, true);
        preview.setGravity(Gravity.CENTER);
        preview.setPadding(dp(10), dp(18), dp(10), dp(18));
        preview.setBackground(round(18, 0xFFF1F5F1, 0));
        LinearLayout.LayoutParams previewParams = matchWrap();
        previewParams.topMargin = dp(10);
        controls.addView(preview, previewParams);

        LinearLayout compat = card(root, 22, dp(14));
        addSectionTitle(compat, "兼容与安全");
        Switch fallback = addSwitch(compat,
                "启用 TextView 兼容回退 Hook（需重启 SystemUI）",
                preferences.getBoolean(ModuleConfig.KEY_FALLBACK_HOOK, false));
        fallback.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean(ModuleConfig.KEY_FALLBACK_HOOK, checked).apply();
            Toast.makeText(this, "此项需要重启 SystemUI 或手机后生效", Toast.LENGTH_LONG).show();
        });
        Switch debug = addSwitch(compat, "详细诊断日志（每分钟一条状态快照）",
                preferences.getBoolean(ModuleConfig.KEY_DEBUG_LOG, false));
        debug.setOnCheckedChangeListener((buttonView, checked) ->
                preferences.edit().putBoolean(ModuleConfig.KEY_DEBUG_LOG, checked).apply());
        TextView safety = text("直接 Hook 已修复 com.miui.systemui 类层级跳过问题，并补充 statusbar.phone 等候选类。若看到“模块激活”正常但“Hook 状态”异常，优先点重启 SystemUI，再打开详细诊断日志。", 13, C_MUTED, false);
        safety.setPadding(0, dp(10), 0, 0);
        compat.addView(safety, matchWrap());

        LinearLayout logs = card(root, 22, dp(14));
        addSectionTitle(logs, "诊断日志");
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        refreshLogButton = actionButton("刷新诊断");
        refreshLogButton.setOnClickListener(v -> loadLogs());
        buttons.addView(refreshLogButton, weightWrap(1));
        Button copyButton = actionButton("复制");
        copyButton.setOnClickListener(v -> copyLogs());
        buttons.addView(copyButton, weightWrap(1));
        Button clearButton = actionButton("清空");
        clearButton.setOnClickListener(v -> logView.setText(""));
        buttons.addView(clearButton, weightWrap(1));
        logs.addView(buttons, matchWrap());

        Button restartSystemUiButton = actionButton("重启 SystemUI 使 Hook 重新加载");
        restartSystemUiButton.setOnClickListener(v -> confirmRestartSystemUi());
        LinearLayout.LayoutParams restartParams = matchWrap();
        restartParams.topMargin = dp(8);
        logs.addView(restartSystemUiButton, restartParams);

        logView = text("诊断输出会先给出结论，再显示过滤后的 DecimalBattery / DBX 日志。首次读取可能出现 Magisk 授权弹窗。", 12, C_TEXT, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(dp(12), dp(12), dp(12), dp(12));
        logView.setBackground(round(18, 0xFFF4F7F4, C_LINE));
        LinearLayout.LayoutParams logParams = new LinearLayout.LayoutParams(-1, dp(360));
        logParams.topMargin = dp(10);
        logs.addView(logView, logParams);

        TextView help = text("使用顺序：在 LSPosed 中启用模块，作用域勾选 SystemUI 和本模块自身，打开本应用确认“模块激活”为绿色，然后重启 SystemUI。状态栏系统电量百分比仍需开启。", 13, C_MUTED, false);
        help.setPadding(dp(4), dp(12), dp(4), dp(0));
        root.addView(help, matchWrap());

        return scrollView;
    }

    private void updateActivationCards(String diagnostics) {
        setStatus(activationStatus, "模块激活", isModuleActive()
                ? "LSPosed 已 Hook 本应用" : "未确认，请勾选本模块自身作用域并重启应用", isModuleActive() ? C_GREEN : C_ORANGE);
        boolean prefsOk = ModuleConfig.wasWorldReadableOpenSuccessful();
        setStatus(prefsStatus, "配置共享", prefsOk ? "可被 XSharedPreferences 读取" : "未进入 LSPosed 共享模式", prefsOk ? C_GREEN : C_ORANGE);

        if (diagnostics == null) {
            setStatus(hookStatus, "Hook 状态", "等待刷新诊断", C_ORANGE);
            return;
        }
        boolean entry = diagnostics.contains("entry loaded");
        boolean ready = diagnostics.contains("hooks ready");
        boolean target = diagnostics.contains("target registered");
        if (target) {
            setStatus(hookStatus, "Hook 状态", "已命中电量 TextView", C_GREEN);
        } else if (ready) {
            setStatus(hookStatus, "Hook 状态", "Hook 已安装，尚未注册目标视图", C_ORANGE);
        } else if (entry) {
            setStatus(hookStatus, "Hook 状态", "SystemUI 已加载入口，但 Hook 未 ready", C_RED);
        } else {
            setStatus(hookStatus, "Hook 状态", "没有 SystemUI 入口日志", C_RED);
        }
    }

    private void updateTelemetry() {
        BatterySample sample = BatterySample.read(this);
        ModuleConfig.RuntimeConfig config = ModuleConfig.from(preferences);
        double decimal = sample.estimateDecimal();
        String suffix = config.showPercentSymbol ? "%" : "";
        if (Double.isNaN(decimal)) {
            decimalValue.setText("--.-" + suffix);
        } else if (config.decimals <= 0) {
            decimalValue.setText(String.format(Locale.getDefault(), "%.0f%s", decimal, suffix));
        } else {
            String pattern = "%" + "." + config.decimals + "f%s";
            decimalValue.setText(String.format(Locale.getDefault(), pattern, decimal, suffix));
        }
        sensorDetails.setText(sample.describe());
        diagnosticSummary.setText(sample.explain());

        if (!Double.isNaN(decimal)) {
            history.add(new BatteryPoint(System.currentTimeMillis(), (float) decimal));
            while (history.size() > 72) history.remove(0);
            chartView.setPoints(history);
        }
    }

    private void loadLogs() {
        refreshLogButton.setEnabled(false);
        logView.setText("正在读取诊断……");
        executor.execute(() -> {
            String raw = runRootLogCommand();
            String summary = summarizeDiagnostics(raw);
            String output = summary + "\n\n" + (TextUtils.isEmpty(raw) ? "没有读取到日志。" : raw);
            runOnUiThread(() -> {
                refreshLogButton.setEnabled(true);
                updateActivationCards(raw);
                logView.setText(output);
            });
        });
    }

    private String summarizeDiagnostics(String log) {
        BatterySample sample = BatterySample.read(this);
        boolean entry = log != null && log.contains("entry loaded");
        boolean ready = log != null && log.contains("hooks ready");
        boolean target = log != null && log.contains("target registered");
        boolean prefsReadable = log != null && (log.contains(ModuleConfig.PREFS_NAME + ".xml")
                || log.contains("Preferences loaded"));
        StringBuilder sb = new StringBuilder();
        sb.append("=== 结论 ===\n");
        sb.append("模块激活自检：").append(isModuleActive() ? "通过" : "未通过").append('\n');
        sb.append("SystemUI 入口：").append(entry ? "已加载" : "未看到 entry loaded").append('\n');
        sb.append("Hook 安装：").append(ready ? "已 ready" : "未确认").append('\n');
        sb.append("目标 TextView：").append(target ? "已注册" : "未注册").append('\n');
        sb.append("配置共享：").append(prefsReadable || ModuleConfig.wasWorldReadableOpenSuccessful() ? "正常/疑似正常" : "未确认").append('\n');
        sb.append("小数计算：").append(sample.calculable() ? "可计算，" + sample.describe() : "不可计算，" + sample.describe()).append('\n');
        sb.append("判断：").append(makeVerdict(entry, ready, target, sample));
        return sb.toString();
    }

    private String makeVerdict(boolean entry, boolean ready, boolean target, BatterySample sample) {
        if (!isModuleActive()) return "LSPosed 没有 Hook 到本应用，优先检查模块是否启用以及是否勾选本模块自身作用域。";
        if (!entry) return "SystemUI 没有加载模块，优先检查 SystemUI 作用域并重启 SystemUI。";
        if (!ready) return "模块入口进入了，但候选类或方法 Hook 失败，请开启详细诊断日志后重启 SystemUI。";
        if (!target) return "Hook 已安装但没有找到电量文字视图，请确认系统电量百分比已开启，必要时启用兼容回退。";
        if (!sample.calculable()) return "Hook 命中了，但本机传感器无法提供 charge_counter/full，只能显示整数或近似值。";
        return "链路完整：Hook 命中且小数计算可用。";
    }

    private String runRootLogCommand() {
        String script = "echo '=== DecimalBattery diagnostic ==='; "
                + "date; id; "
                + "echo '-- package --'; pm path " + ModuleConfig.MODULE_PACKAGE + " 2>&1; "
                + "echo '-- process --'; echo systemui_pid=$(pidof com.android.systemui); "
                + "echo '-- preferences --'; "
                + "for f in /data/user/0/" + ModuleConfig.MODULE_PACKAGE + "/shared_prefs/"
                + ModuleConfig.PREFS_NAME + ".xml /data/user_de/0/" + ModuleConfig.MODULE_PACKAGE
                + "/shared_prefs/" + ModuleConfig.PREFS_NAME + ".xml; do "
                + "[ -e \"$f\" ] || continue; ls -lZ \"$f\" 2>/dev/null; sed -n '1,80p' \"$f\" 2>/dev/null; done; "
                + "echo '-- battery sysfs --'; "
                + "for f in capacity charge_counter charge_full charge_full_design status current_now voltage_now temp; do "
                + "p=/sys/class/power_supply/battery/$f; [ -e \"$p\" ] && echo $f=$(cat \"$p\" 2>/dev/null); done; "
                + "echo '-- DecimalBattery hook logs --'; "
                + "{ logcat -d -v threadtime 2>/dev/null; "
                + "for d in /data/adb/lspd/log /data/adb/lspd/log/verbose; do "
                + "[ -d \"$d\" ] || continue; for f in $(ls -1t \"$d\"/*.log 2>/dev/null | head -n 8); do tail -n 1600 \"$f\" 2>/dev/null; done; done; } "
                + "| grep -Ei 'DecimalBattery|\\[DBX' | tail -n 700";

        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", script)
                    .redirectErrorStream(true)
                    .start();
            final Process runningProcess = process;
            List<String> lines = java.util.Collections.synchronizedList(new ArrayList<>());
            Thread readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(runningProcess.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (lines.size() < 1_200) lines.add(line);
                    }
                } catch (Throwable ignored) {}
            }, "DecimalBattery-LogReader");
            readerThread.setDaemon(true);
            readerThread.start();

            boolean finished = process.waitFor(12, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                readerThread.join(500);
                return "读取超时。请检查 Magisk 是否已向本应用授予 Root 权限。";
            }
            readerThread.join(1_000);

            String settingsHeader = "DecimalBattery UI settings: "
                    + ModuleConfig.from(preferences).toString();
            if (process.exitValue() != 0 && lines.isEmpty()) {
                return settingsHeader + "\n读取失败，退出码=" + process.exitValue()
                        + "。请在 Magisk 中允许本应用获取 Root 权限。";
            }
            return settingsHeader + "\n" + TextUtils.join("\n", lines);
        } catch (Throwable t) {
            return "读取失败：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " - " + t.getMessage());
        } finally {
            if (process != null) process.destroy();
        }
    }

    private void confirmRestartSystemUi() {
        new AlertDialog.Builder(this)
                .setTitle("重启 SystemUI")
                .setMessage("状态栏和控制中心会短暂消失并自动恢复。该操作不会重启手机。")
                .setNegativeButton("取消", null)
                .setPositiveButton("继续", (dialog, which) -> restartSystemUi())
                .show();
    }

    private void restartSystemUi() {
        Toast.makeText(this, "正在重启 SystemUI……", Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            String result;
            try {
                Process process = new ProcessBuilder("su", "-c",
                        "killall com.android.systemui 2>/dev/null || pkill -f '^com.android.systemui$' 2>/dev/null")
                        .redirectErrorStream(true)
                        .start();
                boolean finished = process.waitFor(6, TimeUnit.SECONDS);
                if (!finished) {
                    process.destroyForcibly();
                    result = "重启命令超时，请直接重启手机";
                } else {
                    result = "SystemUI 重启命令已执行，请等待状态栏恢复";
                }
            } catch (Throwable t) {
                result = "执行失败：" + t.getClass().getSimpleName();
            }
            String finalResult = result;
            runOnUiThread(() -> Toast.makeText(this, finalResult, Toast.LENGTH_LONG).show());
        });
    }

    private void copyLogs() {
        CharSequence text = logView.getText();
        if (TextUtils.isEmpty(text)) {
            Toast.makeText(this, "当前没有日志内容", Toast.LENGTH_SHORT).show();
            return;
        }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("DecimalBattery logs", text));
        Toast.makeText(this, "日志已复制", Toast.LENGTH_SHORT).show();
    }

    private void updatePreview() {
        int scale = clamp(preferences.getInt(ModuleConfig.KEY_FONT_SCALE,
                ModuleConfig.DEFAULT_FONT_SCALE), 70, 140);
        updatePreviewWithScale(scale);
    }

    private void updatePreviewWithScale(int scale) {
        if (preview == null) return;
        int decimals = clamp(preferences.getInt(ModuleConfig.KEY_DECIMALS,
                ModuleConfig.DEFAULT_DECIMALS), 0, 3);
        boolean showPercent = preferences.getBoolean(ModuleConfig.KEY_SHOW_PERCENT, true);
        String suffix = showPercent ? "%" : "";
        preview.setText(decimals == 0
                ? "38" + suffix
                : String.format(Locale.getDefault(), "%." + decimals + "f%s", 38.7, suffix));
        preview.setTextSize(22f * scale / 100f);
        applyPreviewTypeface(preferences.getString(ModuleConfig.KEY_FONT_STYLE,
                ModuleConfig.DEFAULT_FONT_STYLE));
    }

    private void applyPreviewTypeface(String style) {
        switch (style == null ? "system" : style) {
            case "normal": preview.setTypeface(Typeface.DEFAULT, Typeface.NORMAL); break;
            case "medium": preview.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); break;
            case "bold": preview.setTypeface(Typeface.DEFAULT, Typeface.BOLD); break;
            case "monospace": preview.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL); break;
            case "system":
            default: preview.setTypeface(Typeface.DEFAULT); break;
        }
    }

    private LinearLayout card(LinearLayout root, int radiusDp, int paddingPx) {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(paddingPx, paddingPx, paddingPx, paddingPx);
        view.setBackground(round(radiusDp, C_CARD, C_LINE));
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = dp(12);
        root.addView(view, params);
        return view;
    }

    private TextView statusPill(LinearLayout root, String label, int color) {
        TextView view = text(label, 13, C_TEXT, true);
        view.setPadding(dp(12), dp(9), dp(12), dp(9));
        view.setBackground(round(16, tint(color), 0));
        LinearLayout.LayoutParams params = matchWrap();
        params.topMargin = dp(6);
        root.addView(view, params);
        return view;
    }

    private void setStatus(TextView view, String label, String value, int color) {
        view.setText(label + "  ·  " + value);
        view.setTextColor(color == C_RED ? C_RED : C_TEXT);
        view.setBackground(round(16, tint(color), 0));
    }

    private Switch addSwitch(LinearLayout root, String text, boolean checked) {
        Switch view = new Switch(this);
        view.setText(text);
        view.setTextColor(C_TEXT);
        view.setTextSize(15);
        view.setChecked(checked);
        view.setPadding(0, dp(8), 0, dp(8));
        root.addView(view, matchWrap());
        return view;
    }

    private TextView addLabel(LinearLayout root, String text) {
        TextView view = text(text, 14, C_MUTED, false);
        view.setPadding(0, dp(10), 0, dp(4));
        root.addView(view, matchWrap());
        return view;
    }

    private void addSectionTitle(LinearLayout root, String text) {
        TextView view = text(text, 18, C_TEXT, true);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setPadding(0, 0, 0, dp(8));
        root.addView(view, matchWrap());
    }

    private Button actionButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(C_TEXT);
        button.setAllCaps(false);
        button.setBackground(round(16, 0xFFEAF1EA, 0));
        return button;
    }

    private TextView text(String value, int sp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setLineSpacing(dp(1), 1.0f);
        return view;
    }

    private GradientDrawable round(int radiusDp, int color, int strokeColor) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) drawable.setStroke(dp(1), strokeColor);
        return drawable;
    }

    private static int tint(int color) {
        return Color.argb(28, Color.red(color), Color.green(color), Color.blue(color));
    }

    private int indexOfFont(String value) {
        for (int i = 0; i < FONT_VALUES.length; i++) {
            if (FONT_VALUES[i].equals(value)) return i;
        }
        return 0;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private static LinearLayout.LayoutParams weightWrap(float weight) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, weight);
        params.leftMargin = 4;
        params.rightMargin = 4;
        return params;
    }

    private interface PositionConsumer { void accept(int position); }

    private static final class SimpleItemSelectedListener
            implements android.widget.AdapterView.OnItemSelectedListener {
        private final PositionConsumer consumer;
        private SimpleItemSelectedListener(PositionConsumer consumer) { this.consumer = consumer; }
        @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                             int position, long id) { consumer.accept(position); }
        @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
    }

    private static final class BatterySample {
        final int level;
        final long counter;
        final long full;
        final long currentNow;
        final long voltageNow;
        final int temp;
        final String status;

        BatterySample(int level, long counter, long full, long currentNow,
                      long voltageNow, int temp, String status) {
            this.level = level;
            this.counter = counter;
            this.full = full;
            this.currentNow = currentNow;
            this.voltageNow = voltageNow;
            this.temp = temp;
            this.status = status == null || status.isEmpty() ? "Unknown" : status;
        }

        static BatterySample read(Context context) {
            long rawLevel = readLong("/sys/class/power_supply/battery/capacity");
            int level = rawLevel == Long.MIN_VALUE ? -1 : (int) rawLevel;
            long counter = readLong("/sys/class/power_supply/battery/charge_counter");
            long full = readLong("/sys/class/power_supply/battery/charge_full");
            if (full <= 0) full = readLong("/sys/class/power_supply/battery/charge_full_design");
            long current = readLong("/sys/class/power_supply/battery/current_now");
            long voltage = readLong("/sys/class/power_supply/battery/voltage_now");
            long rawTemp = readLong("/sys/class/power_supply/battery/temp");
            int temp = rawTemp == Long.MIN_VALUE ? -1 : (int) rawTemp;
            String status = readText("/sys/class/power_supply/battery/status");

            try {
                BatteryManager manager = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
                if (manager != null) {
                    if (counter <= 0) counter = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
                    if (level < 0 || level > 100) level = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    if (current == Long.MIN_VALUE || current == 0) {
                        current = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                    }
                }
            } catch (Throwable ignored) {}

            try {
                Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (battery != null) {
                    if (level < 0 || level > 100) {
                        int rawLevel = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                        int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                        if (rawLevel >= 0 && scale > 0) level = Math.round(rawLevel * 100f / scale);
                    }
                    if (temp <= 0) temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                    if (status == null || status.isEmpty()) {
                        status = statusName(battery.getIntExtra(BatteryManager.EXTRA_STATUS,
                                BatteryManager.BATTERY_STATUS_UNKNOWN));
                    }
                    if (voltage <= 0) voltage = battery.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) * 1000L;
                }
            } catch (Throwable ignored) {}

            return new BatterySample(level, counter, full, current, voltage, temp, status);
        }

        boolean calculable() {
            return level >= 0 && level <= 100 && counter > 0 && full > 100_000;
        }

        double estimateDecimal() {
            if (level < 0 || level > 100) return Double.NaN;
            if (!calculable()) return level;
            double raw = counter * 100.0 / full;
            if (Double.isNaN(raw) || Double.isInfinite(raw)) return level;
            return Math.max(0.0, Math.min(100.0, raw));
        }

        String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append("整数=").append(level >= 0 ? level + "%" : "未知");
            sb.append("，状态=").append(status);
            if (counter > 0) sb.append("，剩余电量计=").append(counter).append("uAh");
            if (full > 0) sb.append("，满充估计=").append(full).append("uAh");
            if (currentNow != Long.MIN_VALUE && currentNow != 0) sb.append("，电流=").append(currentNow).append("uA");
            if (temp > 0) sb.append("，温度=").append(String.format(Locale.getDefault(), "%.1f℃", temp / 10f));
            return sb.toString();
        }

        String explain() {
            if (calculable()) {
                return "小数计算链路正常：charge_counter / charge_full 可读。若状态栏仍不是小数，问题在 Hook 命中或目标 TextView 注册。";
            }
            if (level >= 0 && level <= 100) {
                return "只能读到系统整数电量，charge_counter 或 charge_full 不可用。此时 App 能显示整数，Hook 即使命中也缺少高精度输入。";
            }
            return "电池基础数据也未读到，请检查系统 BatteryManager 或电池 sysfs 权限。";
        }

        private static long readLong(String path) {
            String value = readText(path);
            if (value == null) return Long.MIN_VALUE;
            try { return Long.parseLong(value.trim()); } catch (Throwable ignored) { return Long.MIN_VALUE; }
        }

        private static String readText(String path) {
            File file = new File(path);
            if (!file.isFile() || !file.canRead()) return null;
            try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                return reader.readLine();
            } catch (Throwable ignored) {
                return null;
            }
        }

        private static String statusName(int status) {
            switch (status) {
                case BatteryManager.BATTERY_STATUS_CHARGING: return "Charging";
                case BatteryManager.BATTERY_STATUS_DISCHARGING: return "Discharging";
                case BatteryManager.BATTERY_STATUS_FULL: return "Full";
                case BatteryManager.BATTERY_STATUS_NOT_CHARGING: return "Not charging";
                default: return "Unknown";
            }
        }
    }

    private static final class BatteryPoint {
        final long time;
        final float value;
        BatteryPoint(long time, float value) { this.time = time; this.value = value; }
    }

    private static final class BatteryChartView extends View {
        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path linePath = new Path();
        private final Path fillPath = new Path();
        private List<BatteryPoint> points = new ArrayList<>();

        BatteryChartView(Context context) {
            super(context);
            grid.setColor(C_LINE);
            grid.setStrokeWidth(1f);
            line.setColor(C_GREEN);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(5f);
            line.setStrokeCap(Paint.Cap.ROUND);
            line.setStrokeJoin(Paint.Join.ROUND);
            fill.setColor(0x3320B66B);
            fill.setStyle(Paint.Style.FILL);
            text.setColor(C_MUTED);
            text.setTextSize(28f);
        }

        void setPoints(List<BatteryPoint> points) {
            this.points = new ArrayList<>(points);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float left = 8f, right = w - 8f, top = 16f, bottom = h - 26f;
            canvas.drawLine(left, top, right, top, grid);
            canvas.drawLine(left, (top + bottom) / 2f, right, (top + bottom) / 2f, grid);
            canvas.drawLine(left, bottom, right, bottom, grid);
            if (points.size() < 2) {
                canvas.drawText("打开应用后开始记录曲线", left + 8f, h / 2f, text);
                return;
            }
            float min = Float.MAX_VALUE;
            float max = -Float.MAX_VALUE;
            for (BatteryPoint p : points) {
                min = Math.min(min, p.value);
                max = Math.max(max, p.value);
            }
            if (Math.abs(max - min) < 0.5f) { max += 0.25f; min -= 0.25f; }
            linePath.reset();
            fillPath.reset();
            for (int i = 0; i < points.size(); i++) {
                float x = left + (right - left) * i / Math.max(1, points.size() - 1);
                float y = bottom - (bottom - top) * (points.get(i).value - min) / (max - min);
                if (i == 0) {
                    linePath.moveTo(x, y);
                    fillPath.moveTo(x, bottom);
                    fillPath.lineTo(x, y);
                } else {
                    linePath.lineTo(x, y);
                    fillPath.lineTo(x, y);
                }
                if (i == points.size() - 1) {
                    fillPath.lineTo(x, bottom);
                    fillPath.close();
                }
            }
            canvas.drawPath(fillPath, fill);
            canvas.drawPath(linePath, line);
            canvas.drawText(String.format(Locale.getDefault(), "%.2f%%", points.get(points.size() - 1).value),
                    left + 8f, h - 4f, text);
        }
    }
}
