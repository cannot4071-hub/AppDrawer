#!/usr/bin/env bash
# Checks "Auto-set process limit": nothing without SET_PROCESS_LIMIT, the chosen limit with it.
# Run after smoke_test.sh has installed the app.
set -euo pipefail
. "$(dirname "$0")/common.sh"
PKG=app.mrgemstar.appdrawer
PERMISSION=android.permission.SET_PROCESS_LIMIT
mkdir -p test-output
apk=$(adb shell pm path "$PKG" | tr -d '\r' | head -n 1 | sed 's/^package://')

# as the shell user, which may always read and set the limit
limit() { adb shell "CLASSPATH='$apk' app_process /system/bin $PKG.ProcessLimit $1" | tr -d '\r' | grep '^limit=' | cut -d= -f2; }
relaunch() {
  adb shell am force-stop "$PKG"
  start_app -n "$PKG/android.app.NativeActivity" > /dev/null
  sleep 10
}
check() {  # $1 = expected, $2 = description
  got=$(limit get)
  if [ "$got" = "$1" ]; then
    echo "PASS: $2" | tee -a test-output/features.txt
  else
    echo "FAIL: $2 (limit is $got, expected $1)" | tee -a test-output/features.txt
    adb logcat -d > test-output/limit-logcat.txt
    exit 1
  fi
}

adb shell pm revoke "$PKG" "$PERMISSION" || true
limit -1 > /dev/null
relaunch
check -1 "without the permission the process limit is left alone"

adb shell pm grant "$PKG" "$PERMISSION"
relaunch
check 4 "with the permission the app sets the process limit to 4"

limit -1 > /dev/null        # leave the emulator as it was
