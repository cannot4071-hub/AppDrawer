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

# RAM trace: the app's memory once a second for 15 seconds, with the launcher on screen
echo "second,pss_kb" > test-output/ram.csv
for second in $(seq 1 15); do
  info=$(adb shell dumpsys meminfo "$PKG")
  pss=$(echo "$info" | awk '$1 == "TOTAL" && !kb { kb = ($2 == "PSS:") ? $3 : $2 } END { print kb }')
  [ -n "$pss" ] || { echo "No memory reading: is the app still running?"; echo "$info"; exit 1; }
  echo "$second,$pss" >> test-output/ram.csv
  sleep 1
done
echo "$info" > test-output/meminfo.txt
awk -F, 'NR > 1 { s += $2; n++; if (!min || $2 < min) min = $2; if ($2 > max) max = $2 }
  END { printf "RAM (PSS) over %d samples: min %.1f MB, avg %.1f MB, max %.1f MB\n", n, min/1024, s/n/1024, max/1024 }' \
  test-output/ram.csv | tee test-output/ram.txt
adb logcat -d > test-output/logcat.txt
adb logcat -d -b crash > test-output/crash.txt
if grep -q "$PKG" test-output/crash.txt; then
  echo "App crashed:"; cat test-output/crash.txt; exit 1
fi
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
adb shell am start -W -n "$PKG/.DockIcon"
sleep 5
adb shell dumpsys activity services "$PKG" | grep -q DockService || { adb logcat -d > test-output/logcat.txt; echo "Dock did not start"; exit 1; }
adb shell pidof "$PKG" || { echo "App is not running"; exit 1; }
echo "Smoke test passed"
