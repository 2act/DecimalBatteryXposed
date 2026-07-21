package io.github.hypnos.decimalbattery;

/** Constants shared by the SystemUI hook and the module application's diagnostics UI. */
public final class StatusContract {
    public static final String ACTION_STATUS =
            "io.github.hypnos.decimalbattery.action.HOOK_STATUS";
    public static final String RECEIVER_CLASS =
            "io.github.hypnos.decimalbattery.StatusReceiver";
    public static final String STATUS_PROVIDER_URI =
            "content://io.github.hypnos.decimalbattery.status";
    public static final String PROVIDER_METHOD_PUBLISH = "publish";

    public static final String EXTRA_STAGE = "stage";
    public static final String EXTRA_EVENT = "event";
    public static final String EXTRA_VERSION = "version";
    public static final String EXTRA_PACKAGE = "package";
    public static final String EXTRA_PROCESS = "process";
    public static final String EXTRA_HOOK_CLASS = "hook_class";
    public static final String EXTRA_HOOK_METHOD = "hook_method";
    public static final String EXTRA_TARGET_COUNT = "target_count";
    public static final String EXTRA_RUNTIME_DISABLED = "runtime_disabled";
    public static final String EXTRA_LAST_ERROR = "last_error";
    public static final String EXTRA_LAST_APPLIED = "last_applied";
    public static final String EXTRA_LEVEL = "level";
    public static final String EXTRA_COUNTER = "counter";
    public static final String EXTRA_FULL = "full";
    public static final String EXTRA_STATUS = "battery_status";
    public static final String EXTRA_ESTIMATED = "estimated";
    public static final String EXTRA_SYSFS_READABLE = "sysfs_readable";
    public static final String EXTRA_TIMESTAMP = "timestamp";
    public static final String EXTRA_BOOT_ELAPSED = "boot_elapsed";

    public static final long SYSTEMUI_HEARTBEAT_INTERVAL_MS = 5_000L;
    public static final long HEARTBEAT_FRESH_MS = 18_000L;

    public static final int STAGE_NONE = 0;
    public static final int STAGE_LOADED = 1;
    public static final int STAGE_CLASS_FOUND = 2;
    public static final int STAGE_HOOK_INSTALLED = 3;
    public static final int STAGE_TARGET_FOUND = 4;
    public static final int STAGE_APPLIED = 5;

    private StatusContract() {}

    public static String stageName(int stage) {
        switch (stage) {
            case STAGE_LOADED: return "SystemUI 已载入模块";
            case STAGE_CLASS_FOUND: return "已找到小米电池类";
            case STAGE_HOOK_INSTALLED: return "刷新方法 Hook 已安装";
            case STAGE_TARGET_FOUND: return "已找到电量文字视图";
            case STAGE_APPLIED: return "小数电量已应用";
            default: return "未收到模块心跳";
        }
    }
}
