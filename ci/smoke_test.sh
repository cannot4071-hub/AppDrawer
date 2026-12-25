#!/usr/bin/env bash
# Runs on the CI emulator: install, open, scroll, and fail if the app crashed.
set -euo pipefail
PKG=app.mrgemstar.appdrawer
mkdir -p test-output
adb install -r build/*.apk
adb logcat -c
adb shell am start -W -n "$PKG/android.app.NativeActivity"
sleep 10
adb shell input swipe 500 1400 500 400 200
sleep 2
adb shell input keyevent KEYCODE_BACK
sleep 2
adb exec-out screencap -p > test-output/screen.png
adb logcat -d > test-output/logcat.txt
adb logcat -d -b crash > test-output/crash.txt
if grep -q "$PKG" test-output/crash.txt; then
  echo "App crashed:"; cat test-output/crash.txt; exit 1
fi
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
adb shell appops set "$PKG" GET_USAGE_STATS allow
adb shell am start -W -n "$PKG/.DockIcon"
sleep 5
adb shell dumpsys activity services "$PKG" | grep -q DockService || { adb logcat -d > test-output/logcat.txt; echo "Dock did not start"; exit 1; }
adb shell pidof "$PKG" || { echo "App is not running"; exit 1; }
echo "Smoke test passed"
