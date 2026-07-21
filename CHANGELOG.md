# Changelog

## 2.1.0

- Add Xiaomi/HyperOS `MiuiBatteryMeterView` candidates.
- Add strict low-frequency TextView attachment discovery.
- Keep high-frequency `TextView#setText` fallback opt-in.
- Track discovered battery percentage TextViews and refresh them from cached sensor data.
- Add in-app SystemUI restart and expanded diagnostics.
- Prefix module logs with `[DBX 2.1.0]`.
- Keep all sysfs/preference I/O off SystemUI hook callbacks.
- Preserve circuit breakers for repeated callback errors or slow calls.

## 2.0.0

- Add configuration UI, log viewer, decimal/font controls and safety guards.
