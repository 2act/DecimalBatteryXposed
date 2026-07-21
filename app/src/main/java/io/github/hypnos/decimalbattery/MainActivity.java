package io.github.hypnos.decimalbattery;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Bundle;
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
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Minimal dependency-free configuration and log viewer UI. */
public final class MainActivity extends Activity {
    private static final String[] FONT_LABELS = {
            "跟随系统", "常规", "中等（Medium）", "粗体", "等宽"
    };
    private static final String[] FONT_VALUES = {
            "system", "normal", "medium", "bold", "monospace"
    };

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private SharedPreferences preferences;
    private TextView preview;
    private TextView fontScaleLabel;
    private TextView logView;
    private Button refreshLogButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        preferences = ModuleConfig.openForUi(this);
        ensureDefaults();
        setContentView(buildUi());
        updatePreview();
    }

    @Override
    protected void onDestroy() {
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
        int pad = dp(18);
        int smallPad = dp(10);

        ScrollView scrollView = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scrollView.addView(root, new ScrollView.LayoutParams(-1, -2));

        TextView title = new TextView(this);
        title.setText("小数电量 · LSPosed v2.1.0");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title, matchWrap());

        TextView summary = new TextView(this);
        summary.setText("仅作用于 com.android.systemui。配置会在后台自动重载；兼容回退开关需要重启 SystemUI。\n"
                + (ModuleConfig.wasWorldReadableOpenSuccessful()
                ? "配置共享：正常"
                : "配置共享：当前未进入 LSPosed 共享模式。请先启用模块，再重新打开本应用保存设置。"));
        summary.setTextSize(14);
        summary.setPadding(0, smallPad, 0, smallPad);
        root.addView(summary, matchWrap());

        Switch enabled = addSwitch(root, "启用状态栏小数电量",
                preferences.getBoolean(ModuleConfig.KEY_ENABLED, true));
        enabled.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean(ModuleConfig.KEY_ENABLED, checked).apply();
            updatePreview();
        });

        addSectionTitle(root, "显示设置");

        addLabel(root, "小数位数");
        Spinner decimalSpinner = new Spinner(this);
        String[] decimalLabels = {"0 位（整数）", "1 位", "2 位", "3 位"};
        decimalSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, decimalLabels));
        decimalSpinner.setSelection(clamp(preferences.getInt(
                ModuleConfig.KEY_DECIMALS, ModuleConfig.DEFAULT_DECIMALS), 0, 3));
        decimalSpinner.setOnItemSelectedListener(new SimpleItemSelectedListener(position -> {
            preferences.edit().putInt(ModuleConfig.KEY_DECIMALS, position).apply();
            updatePreview();
        }));
        root.addView(decimalSpinner, matchWrap());

        Switch showPercent = addSwitch(root, "显示 % 符号",
                preferences.getBoolean(ModuleConfig.KEY_SHOW_PERCENT, true));
        showPercent.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean(ModuleConfig.KEY_SHOW_PERCENT, checked).apply();
            updatePreview();
        });

        addLabel(root, "字体样式");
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
        root.addView(fontSpinner, matchWrap());

        int fontScale = clamp(preferences.getInt(ModuleConfig.KEY_FONT_SCALE,
                ModuleConfig.DEFAULT_FONT_SCALE), 70, 140);
        fontScaleLabel = addLabel(root, "字体大小：" + fontScale + "%");
        SeekBar fontScaleBar = new SeekBar(this);
        fontScaleBar.setMax(70);
        fontScaleBar.setProgress(fontScale - 70);
        fontScaleBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int value = progress + 70;
                fontScaleLabel.setText("字体大小：" + value + "%");
                if (fromUser) updatePreviewWithScale(value);
            }

            @Override public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                int value = seekBar.getProgress() + 70;
                preferences.edit().putInt(ModuleConfig.KEY_FONT_SCALE, value).apply();
                updatePreview();
            }
        });
        root.addView(fontScaleBar, matchWrap());

        preview = new TextView(this);
        preview.setGravity(Gravity.CENTER);
        preview.setPadding(smallPad, pad, smallPad, pad);
        preview.setBackgroundColor(0x11000000);
        root.addView(preview, matchWrap());

        addSectionTitle(root, "兼容与安全");

        Switch fallback = addSwitch(root,
                "启用 TextView 兼容回退 Hook（默认关闭）",
                preferences.getBoolean(ModuleConfig.KEY_FALLBACK_HOOK, false));
        fallback.setOnCheckedChangeListener((buttonView, checked) -> {
            preferences.edit().putBoolean(ModuleConfig.KEY_FALLBACK_HOOK, checked).apply();
            Toast.makeText(this, "此项需要重启 SystemUI 或手机后生效", Toast.LENGTH_LONG).show();
        });

        TextView safety = new TextView(this);
        safety.setText("安全策略：优先使用小米/AOSP 精确 Hook；低频视图发现只接受明确的电池身份；回调不读文件；连续 3 次异常或慢调用会触发熔断，"
                + "本次 SystemUI 进程内自动停用模块并保留原始界面。只有直接 Hook 不生效时，才建议尝试兼容回退。");
        safety.setTextSize(14);
        safety.setPadding(0, smallPad, 0, smallPad);
        root.addView(safety, matchWrap());

        Switch debug = addSwitch(root, "详细诊断日志（每分钟最多一条状态日志）",
                preferences.getBoolean(ModuleConfig.KEY_DEBUG_LOG, false));
        debug.setOnCheckedChangeListener((buttonView, checked) ->
                preferences.edit().putBoolean(ModuleConfig.KEY_DEBUG_LOG, checked).apply());

        addSectionTitle(root, "模块日志");

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        refreshLogButton = new Button(this);
        refreshLogButton.setText("刷新日志");
        refreshLogButton.setOnClickListener(v -> loadLogs());
        buttons.addView(refreshLogButton, weightWrap(1));

        Button copyButton = new Button(this);
        copyButton.setText("复制");
        copyButton.setOnClickListener(v -> copyLogs());
        buttons.addView(copyButton, weightWrap(1));

        Button clearButton = new Button(this);
        clearButton.setText("清空显示");
        clearButton.setOnClickListener(v -> logView.setText(""));
        buttons.addView(clearButton, weightWrap(1));
        root.addView(buttons, matchWrap());

        Button restartSystemUiButton = new Button(this);
        restartSystemUiButton.setText("重启 SystemUI 使 Hook 立即重新加载");
        restartSystemUiButton.setOnClickListener(v -> confirmRestartSystemUi());
        root.addView(restartSystemUiButton, matchWrap());

        logView = new TextView(this);
        logView.setText("点击“刷新日志”后会同时检查：SystemUI 进程、模块安装路径、配置文件权限、"
                + "logcat 与 LSPosed 日志。只保留 DecimalBattery/DBX 模块日志，不显示小米权限扫描噪声。\n"
                + "首次读取可能出现 Magisk 授权弹窗。此操作在后台线程执行。");
        logView.setTextSize(12);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        logView.setPadding(smallPad, smallPad, smallPad, smallPad);
        logView.setBackgroundColor(0x11000000);
        LinearLayout.LayoutParams logParams = new LinearLayout.LayoutParams(-1, dp(360));
        logParams.topMargin = smallPad;
        root.addView(logView, logParams);

        TextView help = new TextView(this);
        help.setText("使用：在 LSPosed 中启用本模块，并仅勾选用户 0 下的“系统界面 / "
                + "com.android.systemui”，随后点击上方按钮重启 SystemUI 或重启手机。\n"
                + "v2.1 已加入小米 MiuiBatteryMeterView 入口、低频视图发现和每两秒主动刷新。\n\n"
                + "注意：小数是基于 charge_counter 的区间内估算，不是小米公开的原生小数 SOC。" );
        help.setTextSize(14);
        help.setPadding(0, pad, 0, pad);
        root.addView(help, matchWrap());

        return scrollView;
    }

    private void loadLogs() {
        refreshLogButton.setEnabled(false);
        logView.setText("正在读取日志……");
        executor.execute(() -> {
            String output = runRootLogCommand();
            runOnUiThread(() -> {
                refreshLogButton.setEnabled(true);
                logView.setText(TextUtils.isEmpty(output)
                        ? "没有找到 DecimalBattery 日志。请确认模块已启用、作用域包含 SystemUI，并重启过手机。"
                        : output);
            });
        });
    }

    private String runRootLogCommand() {
        String script = "echo '=== DecimalBattery v2.1 diagnostic ==='; "
                + "date; id; "
                + "echo '-- package --'; pm path " + ModuleConfig.MODULE_PACKAGE + " 2>&1; "
                + "echo '-- SystemUI --'; echo pid=$(pidof com.android.systemui); "
                + "echo '-- preferences --'; "
                + "for f in "
                + "/data/user/0/" + ModuleConfig.MODULE_PACKAGE + "/shared_prefs/"
                + ModuleConfig.PREFS_NAME + ".xml "
                + "/data/user_de/0/" + ModuleConfig.MODULE_PACKAGE + "/shared_prefs/"
                + ModuleConfig.PREFS_NAME + ".xml; do "
                + "[ -e \"$f\" ] || continue; ls -lZ \"$f\" 2>/dev/null; "
                + "sed -n '1,80p' \"$f\" 2>/dev/null; done; "
                + "echo '-- DecimalBattery hook logs --'; "
                + "{ logcat -d -v threadtime 2>/dev/null; "
                + "for d in /data/adb/lspd/log /data/adb/lspd/log/verbose; do "
                + "[ -d \"$d\" ] || continue; "
                + "for f in $(ls -1t \"$d\"/*.log 2>/dev/null | head -n 6); do "
                + "tail -n 1200 \"$f\" 2>/dev/null; done; done; } "
                + "| grep -Ei 'DecimalBattery|\\[DBX' | tail -n 600";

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
                        if (lines.size() < 900) lines.add(line);
                    }
                } catch (Throwable ignored) {
                    // The process may be destroyed after timeout.
                }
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
            if (lines.isEmpty()) {
                return settingsHeader + "\n诊断命令没有返回内容。";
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
                        "killall com.android.systemui 2>/dev/null || "
                                + "pkill -f '^com.android.systemui$' 2>/dev/null")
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
            case "normal":
                preview.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
                break;
            case "medium":
                preview.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                break;
            case "bold":
                preview.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                break;
            case "monospace":
                preview.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
                break;
            case "system":
            default:
                preview.setTypeface(Typeface.DEFAULT);
                break;
        }
    }

    private Switch addSwitch(LinearLayout root, String text, boolean checked) {
        Switch view = new Switch(this);
        view.setText(text);
        view.setChecked(checked);
        view.setPadding(0, dp(6), 0, dp(6));
        root.addView(view, matchWrap());
        return view;
    }

    private TextView addLabel(LinearLayout root, String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(15);
        view.setPadding(0, dp(8), 0, dp(4));
        root.addView(view, matchWrap());
        return view;
    }

    private void addSectionTitle(LinearLayout root, String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(18);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, dp(20), 0, dp(8));
        root.addView(view, matchWrap());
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
        return new LinearLayout.LayoutParams(0, -2, weight);
    }

    private interface PositionConsumer {
        void accept(int position);
    }

    private static final class SimpleItemSelectedListener
            implements android.widget.AdapterView.OnItemSelectedListener {
        private final PositionConsumer consumer;

        private SimpleItemSelectedListener(PositionConsumer consumer) {
            this.consumer = consumer;
        }

        @Override
        public void onItemSelected(android.widget.AdapterView<?> parent, View view,
                                   int position, long id) {
            consumer.accept(position);
        }

        @Override
        public void onNothingSelected(android.widget.AdapterView<?> parent) {}
    }
}
