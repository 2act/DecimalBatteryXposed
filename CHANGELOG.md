# v3.0.1

- 修复应用启动即闪退：兼容厂商对 MODE_WORLD_READABLE 的非标准异常。
- 自动迁移/修复旧版 SharedPreferences 类型。
- 增加安全恢复界面和可复制启动堆栈。
- 移除可能触发厂商 Switch 实现异常的空 tint 调用。
- 诊断缓存损坏时自动清除，不再拖垮首页。

# Changelog

## 3.0.0

- Rebuild the application as a MIUIX-inspired light/dark dashboard.
- Add explicit SystemUI-to-app heartbeat diagnostics.
- Add exact Xiaomi HyperOS hook for `MiuiBatteryMeterView#updateAll$1`.
- Read `mBatteryPercentView` and `mBatteryTextDigitView` directly.
- Detect `mBatteryPercentMarkView` to prevent duplicated percent signs.
- Add local root battery probing independent from LSPosed.
- Add recent two-hour decimal battery curve.
- Add concise stage-based diagnosis and ring-buffer event history.
- Keep raw DBX logs as an optional secondary tool.
- Preserve background I/O, weak targets, circuit breaker and opt-in setText fallback.

## 2.1.0

- Add Xiaomi class candidates and target refresh tracking.
- Add in-app SystemUI restart and `[DBX 2.1.0]` logs.

## 2.0.0

- Add settings UI, logging, GitHub Actions rules and safety circuit breaker.
