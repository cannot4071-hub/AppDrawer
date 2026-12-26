#!/usr/bin/env bash
# Checks that the dock lists running apps without Shizuku once DUMP and usage stats are granted.
# Run after smoke_test.sh, which installs the app and allows the overlay.
set -euo pipefail
PKG=app.mrgemstar.appdrawer
mkdir -p test-output

read -r W H <<< "$(adb shell wm size | tr -d '\r' | tail -n 1 | grep -o '[0-9]*x[0-9]*' | tr x ' ')"

adb shell pm grant "$PKG" android.permission.DUMP
adb shell pm grant "$PKG" android.permission.PACKAGE_USAGE_STATS
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/android.app.NativeActivity" > /dev/null
sleep 5
adb shell am start -W -a android.settings.SETTINGS > /dev/null     # something to list
sleep 3
adb shell am start -W -n "$PKG/android.app.NativeActivity" > /dev/null
sleep 3
adb logcat -c || true
adb shell input swipe $((W - 3)) $((H / 2)) $((W / 3)) $((H / 2)) 400     # open the dock
sleep 6
adb exec-out screencap -p > test-output/dock-list.png || true
log=$(adb logcat -d -s AppDrawer:I | tr -d '\r')
echo "$log" > test-output/dock-list-log.txt
if grep -qE "dock list via dumpsys: [1-9]" <<< "$log"; then
  echo "PASS: the dock lists running apps without Shizuku" | tee -a test-output/features.txt
else
  echo "FAIL: no running apps listed without Shizuku" | tee -a test-output/features.txt
  adb logcat -d > test-output/dock-list-full-log.txt
  exit 1
fi
