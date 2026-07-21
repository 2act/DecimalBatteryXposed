#!/usr/bin/env bash
set -euo pipefail

required=(
  "settings.gradle.kts"
  "build.gradle.kts"
  "app/build.gradle.kts"
  "app/src/main/AndroidManifest.xml"
  "app/src/main/assets/xposed_init"
  "app/src/main/assets/xposed_scope"
  "app/src/main/java/io/github/hypnos/decimalbattery/DecimalBatteryHook.java"
  "app/src/main/java/io/github/hypnos/decimalbattery/ModuleConfig.java"
  "app/src/main/java/io/github/hypnos/decimalbattery/MainActivity.java"
  "app/src/main/java/io/github/hypnos/decimalbattery/StatusReceiver.java"
  "app/src/main/java/io/github/hypnos/decimalbattery/StatusProvider.java"
  "app/src/main/java/io/github/hypnos/decimalbattery/DiagnosticStore.java"
  "app/src/main/java/io/github/hypnos/decimalbattery/BatteryCurveView.java"
  "app/src/main/java/io/github/hypnos/decimalbattery/BatteryProbe.java"
  "app/src/main/java/io/github/hypnos/decimalbattery/DecimalEstimator.java"
  "app/libs/xposed-api-82-stubs.jar"
)

for file in "${required[@]}"; do
  [[ -f "$file" ]] || { echo "Missing required file: $file" >&2; exit 1; }
done

grep -qx 'io.github.hypnos.decimalbattery.DecimalBatteryHook' app/src/main/assets/xposed_init
grep -qx 'com.android.systemui' app/src/main/assets/xposed_scope
grep -qx 'io.github.hypnos.decimalbattery' app/src/main/assets/xposed_scope
grep -q 'xposedsharedprefs' app/src/main/AndroidManifest.xml
grep -q 'versionName = "3.1.1"' app/build.gradle.kts
grep -q 'compileOnly(files("libs/xposed-api-82-stubs.jar"))' app/build.gradle.kts
grep -q 'com.android.systemui.statusbar.views.MiuiBatteryMeterView' app/src/main/java/io/github/hypnos/decimalbattery/DecimalBatteryHook.java
grep -q 'updateAll\$1' app/src/main/java/io/github/hypnos/decimalbattery/DecimalBatteryHook.java
grep -q 'hookSafeTextViewAttachDiscovery' app/src/main/java/io/github/hypnos/decimalbattery/DecimalBatteryHook.java
grep -q 'branches:' .github/workflows/build.yml
grep -q '\*dev\*' .github/workflows/build.yml
grep -q 'tags:' .github/workflows/build.yml

# Ordinary main/private pushes must not be present as build triggers.
! grep -qE '^\s+- "?(main|private)"?$' .github/workflows/build.yml

echo "Project structure check passed."
