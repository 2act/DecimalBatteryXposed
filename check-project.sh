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
)

for file in "${required[@]}"; do
  [[ -f "$file" ]] || { echo "Missing required file: $file" >&2; exit 1; }
done

grep -qx 'io.github.hypnos.decimalbattery.DecimalBatteryHook' app/src/main/assets/xposed_init
grep -qx 'com.android.systemui' app/src/main/assets/xposed_scope
grep -q 'xposedsharedprefs' app/src/main/AndroidManifest.xml
grep -q 'branches:' .github/workflows/build.yml
grep -q '\*dev\*' .github/workflows/build.yml

echo "Project structure check passed."
