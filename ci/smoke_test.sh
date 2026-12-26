#!/usr/bin/env bash
# Runs on the CI emulator: install, open, scroll, and fail if the app crashed.
set -euo pipefail
PKG=app.mrgemstar.appdrawer
mkdir -p test-output
adb install -r build/*.apk
adb logcat -c || true     # some emulator images refuse; old lines in the log do no harm
adb shell am start -W -n "$PKG/android.app.NativeActivity"
sleep 10
# a fresh install shows the how-to window once; close it
ok=""
for attempt in 1 2 3 4 5 6; do            # the dump can fail on old images: retry
  adb shell rm -f /data/local/tmp/ui.xml || true
  adb shell uiautomator dump /data/local/tmp/ui.xml || true
  xml=$(adb shell cat /data/local/tmp/ui.xml || true)
  ok=$(echo "$xml" | grep -o 'text="OK"[^>]*' | grep -o 'bounds="[^"]*"' | head -n 1 | tr -c '0-9\n' ' ' || true)
  [ -n "$ok" ] && break
  sleep 3
done
[ -n "$ok" ] || { echo "No first-launch window"; adb exec-out screencap -p > test-output/welcome.png; echo "$xml" > test-output/welcome-ui.xml; exit 1; }
read -r x1 y1 x2 y2 <<< "$ok"
adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
sleep 2
# start over, so memory is measured without that window; it must not come back
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/android.app.NativeActivity"
sleep 10
windows=$(adb shell dumpsys activity activities)
if grep -qE "ResumedActivity.*$PKG/\.?[a-z.]*Welcome" <<< "$windows"; then
  echo "The first-launch window came back after a force stop"; exit 1
fi
adb shell input swipe 500 1400 500 400 200
sleep 2
adb shell input keyevent KEYCODE_BACK
sleep 2
adb exec-out screencap -p > test-output/screen.png

# RAM trace: PSS once a second for 15 seconds. The median is what gets judged,
# so one startup spike does not decide the result.
RAM_LIMIT_KB=$((27 * 1024))
trace_ram() {  # $1 = name of the output files
  echo "second,pss_kb" > "test-output/$1.csv"
  for second in $(seq 1 15); do
    info=$(adb shell dumpsys meminfo "$PKG")
    pss=$(echo "$info" | awk '$1 == "TOTAL" && !kb { kb = ($2 == "PSS:") ? $3 : $2 } END { print kb }')
    [ -n "$pss" ] || { echo "No memory reading: is the app still running?"; echo "$info"; exit 1; }
    echo "$second,$pss" >> "test-output/$1.csv"
    sleep 1
  done
  echo "$info" > "test-output/$1-meminfo.txt"
  median=$(tail -n +2 "test-output/$1.csv" | cut -d, -f2 | sort -n | sed -n 8p)
  peak=$(tail -n +2 "test-output/$1.csv" | cut -d, -f2 | sort -n | tail -n 1)
  echo "$1: median $median KB, peak $peak KB" | tee -a test-output/ram.txt
}
trace_ram launcher
if [ "$median" -gt "$RAM_LIMIT_KB" ]; then
  echo "RAM limit exceeded: $median KB > $RAM_LIMIT_KB KB"; exit 1
fi
adb logcat -d > test-output/logcat.txt
adb logcat -d -b crash > test-output/crash.txt
if grep -q "$PKG" test-output/crash.txt; then
  echo "App crashed:"; cat test-output/crash.txt; exit 1
fi
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
# before Android 6 the overlay permission comes with the install
if [ "$SDK" -ge 23 ]; then adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow; fi
adb shell am start -W -n "$PKG/.DockIcon"
sleep 5
services=$(adb shell dumpsys activity services "$PKG")
grep -q DockService <<< "$services" || { adb logcat -d > test-output/logcat.txt; echo "Dock did not start"; exit 1; }
# pidof is missing on Android 5
processes=$(adb shell ps)
grep -q "$PKG" <<< "$processes" || { echo "App is not running"; exit 1; }
# with the dock running: held to the same limit
# clear the restart notice (BACK can't) and the settings screen, so only the dock is left
sleep 2
adb shell uiautomator dump /sdcard/ui.xml >/dev/null || true
ok=$(adb shell cat /sdcard/ui.xml | grep -o 'text="OK"[^>]*' | grep -o 'bounds="[^"]*"' | head -n 1 | tr -c '0-9\n' ' ' || true)
if [ -n "$ok" ]; then
  read -r x1 y1 x2 y2 <<< "$ok"
  adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
  sleep 2
else
  echo "Restart notice not found; the dock reading may include it"
fi
adb shell input keyevent KEYCODE_BACK
sleep 2
adb shell input keyevent KEYCODE_HOME
sleep 5
trace_ram with_dock
if [ "$median" -gt "$RAM_LIMIT_KB" ]; then
  echo "RAM limit exceeded with dock: $median KB > $RAM_LIMIT_KB KB"; exit 1
fi
echo "Smoke test passed"
bash ci/feature_test.sh
bash ci/limit_test.sh
bash ci/dock_list_test.sh
