package io.github.hypnos.decimalbattery;

/**
 * Stateful estimator anchored to Android's integer SOC while using charge_counter for motion
 * inside the current one-percent interval.
 */
public final class DecimalEstimator {
    private int anchorLevel = -1;
    private long anchorCounter = Long.MIN_VALUE;
    private long lastCounter = Long.MIN_VALUE;
    private double lastDisplayed = -1.0;
    private String lastStatus = "Unknown";

    public synchronized double estimate(int level, long counter, long full, String status) {
        if (level >= 100) return 100.0;
        if (level <= 0) return 0.0;
        if (counter <= 0 || full <= 100_000) return level;

        String safeStatus = status == null ? "Unknown" : status;
        boolean charging = "Charging".equalsIgnoreCase(safeStatus)
                || "Full".equalsIgnoreCase(safeStatus);
        boolean directionChanged = !"Unknown".equals(lastStatus)
                && !lastStatus.equalsIgnoreCase(safeStatus);
        boolean levelChanged = anchorLevel != level;
        boolean counterJump = lastCounter != Long.MIN_VALUE
                && Math.abs(counter - lastCounter) > full / 20;

        if (levelChanged || directionChanged || counterJump
                || anchorCounter == Long.MIN_VALUE) {
            anchorLevel = level;
            anchorCounter = counter;
            lastDisplayed = charging ? level + 0.001 : level + 0.999;
        }

        double onePercentCharge = full / 100.0;
        double deltaPercent = (counter - anchorCounter) / onePercentCharge;
        double estimated = charging
                ? level + 0.001 + Math.max(0.0, deltaPercent)
                : level + 0.999 + Math.min(0.0, deltaPercent);
        estimated = Math.max(level, Math.min(level + 0.999, estimated));

        if (lastDisplayed >= 0 && anchorLevel == level) {
            estimated = charging
                    ? Math.max(lastDisplayed, estimated)
                    : Math.min(lastDisplayed, estimated);
        }

        lastCounter = counter;
        lastDisplayed = estimated;
        lastStatus = safeStatus;
        return estimated;
    }

    public synchronized void reset() {
        anchorLevel = -1;
        anchorCounter = Long.MIN_VALUE;
        lastCounter = Long.MIN_VALUE;
        lastDisplayed = -1.0;
        lastStatus = "Unknown";
    }
}
