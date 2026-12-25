#!/usr/bin/env bash
# Checks the launcher and Smart Dock behaviour on a CI emulator.
# Run after smoke_test.sh, which installs the app and starts the dock.
set -euo pipefail
PKG=app.mrgemstar.appdrawer
mkdir -p test-output
failed=0
pass() { echo "PASS: $1" | tee -a test-output/features.txt; }
fail() { echo "FAIL: $1" | tee -a test-output/features.txt; failed=1; }

read -r W H <<< "$(adb shell wm size | tr -d '\r' | tail -n 1 | grep -o '[0-9]*x[0-9]*' | tr x ' ')"
DPI=$(adb shell wm density | tr -d '\r' | tail -n 1 | grep -o '[0-9]*$')
dp() { echo $(($1 * DPI / 160)); }

home() { adb shell am start -W -n "$PKG/android.app.NativeActivity" > /dev/null; sleep 3; }
# our activity has focus, as opposed to whatever it launched
# ("dumpsys window windows" has no mCurrentFocus line on Android 10+, so ask for everything.
#  Captured first: with pipefail, "adb | grep -q" can fail just because grep stopped early.)
on_launcher() {
  focus=$(adb shell dumpsys window | grep mCurrentFocus || true)
  echo "  focus: $focus"
  [[ "$focus" == *"$PKG/android.app.NativeActivity"* ]]
}
# overlay windows are titled with the bare package name: the handle, plus the panel when open
overlays() { adb shell dumpsys window windows | grep -cE "Window #[0-9]+ Window\{[0-9a-f]+ u[0-9]+ $PKG\}" || true; }
# the screen without its top eighth, where the clock changes
shot() { adb exec-out screencap > test-output/raw; tail -c $((W * (H - H / 8) * 4)) test-output/raw | md5sum | cut -d' ' -f1; rm test-output/raw; }

# ---- Smart Dock: a tap does nothing, a short drag springs back, 40%+ opens
home
closed=$(overlays)
[ "$closed" -ge 1 ] && pass "dock handle is shown" || fail "dock handle is missing"
x=$((W - $(dp 4))); y=$((H / 2)); panel=$(dp 84)

adb shell input tap "$x" "$y"; sleep 2
[ "$(overlays)" -eq "$closed" ] && pass "tapping the handle does not open the dock" || fail "a tap opened the dock"

adb shell input swipe "$x" "$y" $((x - panel * 25 / 100)) "$y" 600; sleep 2
[ "$(overlays)" -eq "$closed" ] && pass "a 25% drag springs back" || fail "a 25% drag opened the dock"

adb shell input swipe "$x" "$y" $((x - panel * 65 / 100)) "$y" 600; sleep 2
[ "$(overlays)" -gt "$closed" ] && pass "a 65% drag opens the dock" || fail "a 65% drag did not open the dock"
adb exec-out screencap -p > test-output/dock-open.png
adb shell input tap $(dp 60) $((H / 2)); sleep 2          # outside: closes it

# ---- Launcher: the side strips never open an app, the grid does
home
cols=$(((W - 2 * $(dp 32)) / $(dp 84)))
[ "$cols" -lt 3 ] && cols=3
[ "$cols" -gt 8 ] && cols=8
cell=$(((W - 2 * $(dp 32)) / cols))
row_y=$(dp 90)

for edge_x in $(dp 14) $((W - $(dp 14))); do
  adb shell input tap "$edge_x" "$row_y"; sleep 2
  on_launcher && pass "tap at x=$edge_x (edge) opens nothing" || { fail "tap at x=$edge_x (edge) opened something"; home; }
done
adb shell input swipe $(dp 14) "$row_y" $(dp 14) "$row_y" 900; sleep 2    # held still
on_launcher && pass "long press on the edge does nothing" || { fail "long press on the edge opened something"; home; }

adb shell input tap $(($(dp 32) + cell / 2)) "$row_y"; sleep 4
if on_launcher; then fail "tap on an icon did not open it"; else pass "tap on an icon opens it"; fi

# ---- Edge scrolling. A shorter screen makes sure the emulator's few apps overflow it.
adb shell wm size "${W}x$((H / 2))"
trap 'adb shell wm size reset' EXIT
H=$((H / 2))
for edge_x in $(dp 14) $((W - $(dp 14))); do
  adb shell am force-stop "$PKG"; home          # a fresh start is at the top
  sleep 4                                       # let the icons load
  before=$(shot)
  adb shell input swipe "$edge_x" $((H * 9 / 10)) "$edge_x" $((H / 5)) 250; sleep 4
  after=$(shot)
  [ "$before" != "$after" ] && on_launcher && pass "swipe at x=$edge_x (edge) scrolls" || fail "swipe at x=$edge_x (edge) did not scroll"
done

adb logcat -d -b crash > test-output/crash.txt
grep -q "$PKG" test-output/crash.txt && fail "the app crashed (see crash.txt)" || pass "no crashes"
exit $failed
