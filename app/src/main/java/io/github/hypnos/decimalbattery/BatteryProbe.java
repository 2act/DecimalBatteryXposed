package io.github.hypnos.decimalbattery;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Reads the same battery nodes from the app for independent calculation diagnostics. */
public final class BatteryProbe {
    private BatteryProbe() {}

    public static Result read() {
        Result direct = readFiles(false);
        if (direct.usable()) return direct;
        Result root = readWithRoot();
        return root.usable() ? root : direct.withError(root.error);
    }

    private static Result readFiles(boolean root) {
        long counter = readLong("/sys/class/power_supply/battery/charge_counter");
        long full = readLong("/sys/class/power_supply/battery/charge_full");
        if (full <= 0) full = readLong("/sys/class/power_supply/battery/charge_full_design");
        int level = (int) readLong("/sys/class/power_supply/battery/capacity");
        String status = readText("/sys/class/power_supply/battery/status");
        long current = readLong("/sys/class/power_supply/battery/current_now");
        long voltage = readLong("/sys/class/power_supply/battery/voltage_now");
        long temperature = readLong("/sys/class/power_supply/battery/temp");
        return new Result(counter, full, level, status, current, voltage, temperature,
                root, "");
    }

    private static Result readWithRoot() {
        String script = "for k in charge_counter charge_full charge_full_design capacity status "
                + "current_now voltage_now temp; do p=/sys/class/power_supply/battery/$k; "
                + "[ -r $p ] && echo $k=$(cat $p); done";
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", script).redirectErrorStream(true).start();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return Result.invalid("Root 读取超时");
            }
            Map<String, String> values = new HashMap<>();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    int equals = line.indexOf('=');
                    if (equals > 0) values.put(line.substring(0, equals),
                            line.substring(equals + 1).trim());
                }
            }
            long full = number(values.get("charge_full"));
            if (full <= 0) full = number(values.get("charge_full_design"));
            return new Result(number(values.get("charge_counter")), full,
                    (int) number(values.get("capacity")), values.get("status"),
                    number(values.get("current_now")), number(values.get("voltage_now")),
                    number(values.get("temp")), true,
                    process.exitValue() == 0 ? "" : "su 返回 " + process.exitValue());
        } catch (Throwable t) {
            return Result.invalid(t.getClass().getSimpleName() + ": "
                    + (t.getMessage() == null ? "Root 不可用" : t.getMessage()));
        } finally {
            if (process != null) process.destroy();
        }
    }

    private static long readLong(String path) {
        String value = readText(path);
        return number(value);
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

    private static long number(String value) {
        if (value == null) return -1;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    public static final class Result {
        public final long counter;
        public final long full;
        public final int level;
        public final String status;
        public final long current;
        public final long voltage;
        public final long temperature;
        public final boolean usedRoot;
        public final String error;

        Result(long counter, long full, int level, String status, long current,
               long voltage, long temperature, boolean usedRoot, String error) {
            this.counter = counter;
            this.full = full;
            this.level = level;
            this.status = status == null ? "Unknown" : status;
            this.current = current;
            this.voltage = voltage;
            this.temperature = temperature;
            this.usedRoot = usedRoot;
            this.error = error == null ? "" : error;
        }

        static Result invalid(String error) {
            return new Result(-1, -1, -1, "Unknown", -1, -1, -1, false, error);
        }

        Result withError(String newError) {
            return new Result(counter, full, level, status, current, voltage, temperature,
                    usedRoot, newError);
        }

        public boolean usable() {
            return counter > 0 && full > 100_000 && level >= 0 && level <= 100;
        }

        public double rawRatio() {
            return usable() ? counter * 100.0 / full : Double.NaN;
        }
    }
}
