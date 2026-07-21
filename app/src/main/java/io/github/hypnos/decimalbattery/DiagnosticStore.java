package io.github.hypnos.decimalbattery;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Small ring-buffer store for hook state, concise events and recent battery samples. */
public final class DiagnosticStore {
    private static final String PREFS = "diagnostic_state";
    private static final String KEY_EVENTS = "events";
    private static final String KEY_SAMPLES = "samples";
    private static final int MAX_EVENTS = 100;
    private static final int MAX_SAMPLES = 720;

    private DiagnosticStore() {}

    public static synchronized void saveStatus(Context context, Bundle extras) {
        Intent intent = new Intent();
        intent.putExtras(extras);
        saveStatus(context, intent);
    }

    public static synchronized void saveStatus(Context context, Intent intent) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long timestamp = intent.getLongExtra(StatusContract.EXTRA_TIMESTAMP,
                System.currentTimeMillis());
        int stage = intent.getIntExtra(StatusContract.EXTRA_STAGE,
                p.getInt(StatusContract.EXTRA_STAGE, StatusContract.STAGE_NONE));
        String event = clean(intent.getStringExtra(StatusContract.EXTRA_EVENT));

        SharedPreferences.Editor editor = p.edit()
                .putLong(StatusContract.EXTRA_TIMESTAMP, timestamp)
                .putLong(StatusContract.EXTRA_BOOT_ELAPSED,
                        intent.getLongExtra(StatusContract.EXTRA_BOOT_ELAPSED, 0L))
                .putInt(StatusContract.EXTRA_STAGE, stage)
                .putString(StatusContract.EXTRA_VERSION,
                        clean(intent.getStringExtra(StatusContract.EXTRA_VERSION)))
                .putString(StatusContract.EXTRA_PACKAGE,
                        clean(intent.getStringExtra(StatusContract.EXTRA_PACKAGE)))
                .putString(StatusContract.EXTRA_PROCESS,
                        clean(intent.getStringExtra(StatusContract.EXTRA_PROCESS)))
                .putString(StatusContract.EXTRA_HOOK_CLASS,
                        clean(intent.getStringExtra(StatusContract.EXTRA_HOOK_CLASS)))
                .putString(StatusContract.EXTRA_HOOK_METHOD,
                        clean(intent.getStringExtra(StatusContract.EXTRA_HOOK_METHOD)))
                .putInt(StatusContract.EXTRA_TARGET_COUNT,
                        intent.getIntExtra(StatusContract.EXTRA_TARGET_COUNT, 0))
                .putBoolean(StatusContract.EXTRA_RUNTIME_DISABLED,
                        intent.getBooleanExtra(StatusContract.EXTRA_RUNTIME_DISABLED, false))
                .putString(StatusContract.EXTRA_LAST_ERROR,
                        clean(intent.getStringExtra(StatusContract.EXTRA_LAST_ERROR)))
                .putString(StatusContract.EXTRA_LAST_APPLIED,
                        clean(intent.getStringExtra(StatusContract.EXTRA_LAST_APPLIED)))
                .putInt(StatusContract.EXTRA_LEVEL,
                        intent.getIntExtra(StatusContract.EXTRA_LEVEL, -1))
                .putLong(StatusContract.EXTRA_COUNTER,
                        intent.getLongExtra(StatusContract.EXTRA_COUNTER, -1))
                .putLong(StatusContract.EXTRA_FULL,
                        intent.getLongExtra(StatusContract.EXTRA_FULL, -1))
                .putString(StatusContract.EXTRA_STATUS,
                        clean(intent.getStringExtra(StatusContract.EXTRA_STATUS)))
                .putLong("estimated_bits", Double.doubleToRawLongBits(
                        intent.getDoubleExtra(StatusContract.EXTRA_ESTIMATED, Double.NaN)))
                .putBoolean(StatusContract.EXTRA_SYSFS_READABLE,
                        intent.getBooleanExtra(StatusContract.EXTRA_SYSFS_READABLE, false));

        if (!event.isEmpty()) {
            editor.putString(KEY_EVENTS, appendLine(p.getString(KEY_EVENTS, ""),
                    timestamp + "\t" + event, MAX_EVENTS));
        }

        double estimated = intent.getDoubleExtra(StatusContract.EXTRA_ESTIMATED, Double.NaN);
        int level = intent.getIntExtra(StatusContract.EXTRA_LEVEL, -1);
        long counter = intent.getLongExtra(StatusContract.EXTRA_COUNTER, -1);
        String status = clean(intent.getStringExtra(StatusContract.EXTRA_STATUS));
        if (!Double.isNaN(estimated) && level >= 0) {
            String line = timestamp + "," + String.format(Locale.US, "%.4f", estimated)
                    + "," + level + "," + counter + "," + status.replace(',', '_');
            editor.putString(KEY_SAMPLES,
                    appendSample(p.getString(KEY_SAMPLES, ""), line));
        }
        editor.apply();
    }

    public static synchronized void appendLocalSample(Context context, long timestamp,
                                                       double estimated, int level,
                                                       long counter, String status) {
        if (Double.isNaN(estimated) || level < 0) return;
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String line = timestamp + "," + String.format(Locale.US, "%.4f", estimated)
                + "," + level + "," + counter + ",local-" + clean(status).replace(',', '_');
        p.edit().putString(KEY_SAMPLES,
                appendSample(p.getString(KEY_SAMPLES, ""), line)).apply();
    }

    public static Snapshot read(Context context) {
        SharedPreferences p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            return new Snapshot(
                    p.getLong(StatusContract.EXTRA_TIMESTAMP, 0L),
                    p.getLong(StatusContract.EXTRA_BOOT_ELAPSED, 0L),
                    p.getInt(StatusContract.EXTRA_STAGE, StatusContract.STAGE_NONE),
                    p.getString(StatusContract.EXTRA_VERSION, ""),
                    p.getString(StatusContract.EXTRA_HOOK_CLASS, ""),
                    p.getString(StatusContract.EXTRA_HOOK_METHOD, ""),
                    p.getInt(StatusContract.EXTRA_TARGET_COUNT, 0),
                    p.getBoolean(StatusContract.EXTRA_RUNTIME_DISABLED, false),
                    p.getString(StatusContract.EXTRA_LAST_ERROR, ""),
                    p.getString(StatusContract.EXTRA_LAST_APPLIED, ""),
                    p.getInt(StatusContract.EXTRA_LEVEL, -1),
                    p.getLong(StatusContract.EXTRA_COUNTER, -1L),
                    p.getLong(StatusContract.EXTRA_FULL, -1L),
                    p.getString(StatusContract.EXTRA_STATUS, "Unknown"),
                    Double.longBitsToDouble(p.getLong("estimated_bits",
                            Double.doubleToRawLongBits(Double.NaN))),
                    p.getBoolean(StatusContract.EXTRA_SYSFS_READABLE, false),
                    p.getString(KEY_EVENTS, "")
            );
        } catch (Throwable corruptState) {
            // v3.0.0 must never crash because an older diagnostic key had another type.
            try { p.edit().clear().commit(); } catch (Throwable ignored) {}
            return new Snapshot(0L, 0L, StatusContract.STAGE_NONE, "", "", "", 0,
                    false, "诊断缓存已自动修复", "", -1, -1L, -1L,
                    "Unknown", Double.NaN, false, "");
        }
    }

    public static List<Sample> samples(Context context) {
        String raw;
        try {
            raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_SAMPLES, "");
        } catch (Throwable corruptSamples) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_SAMPLES).apply();
            return Collections.emptyList();
        }
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        ArrayList<Sample> result = new ArrayList<>();
        for (String line : raw.split("\\n")) {
            String[] fields = line.split(",", 5);
            if (fields.length < 5) continue;
            try {
                result.add(new Sample(Long.parseLong(fields[0]),
                        Double.parseDouble(fields[1]), Integer.parseInt(fields[2]),
                        Long.parseLong(fields[3]), fields[4]));
            } catch (NumberFormatException ignored) {
                // Ignore one corrupt line rather than dropping the whole graph.
            }
        }
        return result;
    }

    public static void clearEvents(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_EVENTS).apply();
    }

    public static void clearAll(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
    }

    private static String appendSample(String existing, String line) {
        if (existing == null || existing.isEmpty()) return line;
        String[] previous = existing.split("\\n");
        if (previous.length > 0) {
            String[] last = previous[previous.length - 1].split(",", 3);
            String[] incoming = line.split(",", 3);
            if (last.length >= 2 && incoming.length >= 2) {
                try {
                    long lastTime = Long.parseLong(last[0]);
                    long newTime = Long.parseLong(incoming[0]);
                    double lastValue = Double.parseDouble(last[1]);
                    double newValue = Double.parseDouble(incoming[1]);
                    if (newTime - lastTime < 8_000 && Math.abs(newValue - lastValue) < 0.005) {
                        return existing;
                    }
                } catch (NumberFormatException ignored) {
                    // Append normally.
                }
            }
        }
        return appendLine(existing, line, MAX_SAMPLES);
    }

    private static String appendLine(String existing, String line, int maxLines) {
        String combined = existing == null || existing.isEmpty() ? line : existing + "\n" + line;
        String[] lines = combined.split("\\n");
        if (lines.length <= maxLines) return combined;
        StringBuilder out = new StringBuilder();
        for (int i = lines.length - maxLines; i < lines.length; i++) {
            if (out.length() > 0) out.append('\n');
            out.append(lines[i]);
        }
        return out.toString();
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ').trim();
    }

    public static final class Snapshot {
        public final long timestamp;
        public final long bootElapsed;
        public final int stage;
        public final String version;
        public final String hookClass;
        public final String hookMethod;
        public final int targetCount;
        public final boolean runtimeDisabled;
        public final String lastError;
        public final String lastApplied;
        public final int level;
        public final long counter;
        public final long full;
        public final String batteryStatus;
        public final double estimated;
        public final boolean sysfsReadable;
        public final String events;

        Snapshot(long timestamp, long bootElapsed, int stage, String version, String hookClass,
                 String hookMethod, int targetCount, boolean runtimeDisabled,
                 String lastError, String lastApplied, int level, long counter,
                 long full, String batteryStatus, double estimated,
                 boolean sysfsReadable, String events) {
            this.timestamp = timestamp;
            this.bootElapsed = bootElapsed;
            this.stage = stage;
            this.version = version;
            this.hookClass = hookClass;
            this.hookMethod = hookMethod;
            this.targetCount = targetCount;
            this.runtimeDisabled = runtimeDisabled;
            this.lastError = lastError;
            this.lastApplied = lastApplied;
            this.level = level;
            this.counter = counter;
            this.full = full;
            this.batteryStatus = batteryStatus;
            this.estimated = estimated;
            this.sysfsReadable = sysfsReadable;
            this.events = events;
        }

        public boolean heartbeatFresh(long now) {
            if (timestamp <= 0) return false;
            long wallAge = now - timestamp;
            long elapsedAge = bootElapsed > 0
                    ? SystemClock.elapsedRealtime() - bootElapsed : wallAge;
            return wallAge >= 0
                    && wallAge < StatusContract.HEARTBEAT_FRESH_MS
                    && elapsedAge >= 0
                    && elapsedAge < StatusContract.HEARTBEAT_FRESH_MS;
        }
    }

    public static final class Sample {
        public final long timestamp;
        public final double estimated;
        public final int level;
        public final long counter;
        public final String status;

        Sample(long timestamp, double estimated, int level, long counter, String status) {
            this.timestamp = timestamp;
            this.estimated = estimated;
            this.level = level;
            this.counter = counter;
            this.status = status;
        }
    }
}
