#!/usr/bin/env bash
# Shared by the CI scripts.

# No adb call may wait for ever: a stuck one is named in the log and fails the test.
adb() {
  local status=0
  timeout --foreground -k 5 "${ADB_TIMEOUT:-60}" adb "$@" || status=$?
  if [ "$status" -eq 124 ] || [ "$status" -eq 137 ]; then echo "TIMEOUT: adb $*" >&2; fi
  return "$status"
}

SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')

# "am start -W" may never return on Android 5 (an activity that only comes to the front, or
# closes itself at once, is never reported), so old versions start and simply wait.
start_app() {
  if [ "$SDK" -ge 24 ]; then
    adb shell am start -W "$@"
  else
    adb shell am start "$@"
    sleep 3
  fi
}
