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
