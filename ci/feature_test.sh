#!/usr/bin/env bash
# Checks the launcher and Smart Dock behaviour on a CI emulator.
# Run after smoke_test.sh, which installs the app and starts the dock.
set -euo pipefail
. "$(dirname "$0")/common.sh"
PKG=app.mrgemstar.appdrawer
mkdir -p test-output
failed=0
pass() { echo "PASS: $1" | tee -a test-output/features.txt; }
fail() { echo "FAIL: $1" | tee -a test-output/features.txt; failed=1; }

read -r W H <<< "$(adb shell wm size | tr -d '\r' | tail -n 1 | grep -o '[0-9]*x[0-9]*' | tr x ' ')"
DPI=$(adb shell wm density | tr -d '\r' | tail -n 1 | grep -o '[0-9]*$')
dp() { echo $(($1 * DPI / 160)); }

home() { start_app -n "$PKG/android.app.NativeActivity" > /dev/null; sleep 3; }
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

# dp 28 on the left: inside the dead strip but right of the A-Z bar
for edge_x in $(dp 28) $((W - $(dp 14))); do
  adb shell input tap "$edge_x" "$row_y"; sleep 2
  on_launcher && pass "tap at x=$edge_x (edge) opens nothing" || { fail "tap at x=$edge_x (edge) opened something"; home; }
done
adb shell input swipe $(dp 28) "$row_y" $(dp 28) "$row_y" 900; sleep 2    # held still
on_launcher && pass "long press on the edge does nothing" || { fail "long press on the edge opened something"; home; }

adb shell input tap $(($(dp 32) + cell / 2)) "$row_y"; sleep 4
if on_launcher; then fail "tap on an icon did not open it"; else pass "tap on an icon opens it"; fi

# ---- Edge scrolling. A shorter screen makes sure the emulator's few apps overflow it.
adb shell wm size "${W}x$((H / 2))"
trap 'adb shell wm size reset' EXIT
H=$((H / 2))
for edge_x in $(dp 28) $((W - $(dp 14))); do
  adb shell am force-stop "$PKG"; home          # a fresh start is at the top
  sleep 4                                       # let the icons load
  before=$(shot)
  adb shell input swipe "$edge_x" $((H * 9 / 10)) "$edge_x" $((H / 5)) 250; sleep 4
  after=$(shot)
  [ "$before" != "$after" ] && on_launcher && pass "swipe at x=$edge_x (edge) scrolls" || fail "swipe at x=$edge_x (edge) did not scroll"
done

# ---- A-Z bar (still on the short screen)
fresh() { adb shell am force-stop "$PKG"; adb logcat -c || true; home; sleep 4; }
fresh
geo=$(adb logcat -d -s AppDrawer:I | grep -o 'az top=[0-9]* span=[0-9]*' | tail -n 1 || true)
if [ -z "$geo" ]; then
  fail "the A-Z bar was not drawn"
else
  read -r top span <<< "$(echo "$geo" | tr -c '0-9\n' ' ')"
  letter_y() { echo $((top + span * (2 * $1 + 1) / 52)); }   # 0 is A, 25 is Z
  bar_x=$(dp 12)

  before=$(shot)
  adb shell input tap "$bar_x" "$(letter_y 25)"; sleep 3
  [ "$before" = "$(shot)" ] && on_launcher && pass "a letter with no apps (Z) moves nothing" || fail "Z changed the screen"

  adb shell input tap "$bar_x" "$(letter_y 18)"; sleep 3       # S: at least Settings
  [ "$before" != "$(shot)" ] && on_launcher && pass "letter S jumps down the list" || fail "letter S did not move the list"
fi

# ---- A-Z bar switched off in Dock Settings
adb shell wm size reset
H=$((H * 2))
start_app -n "$PKG/.DockIcon" > /dev/null; sleep 3
bounds=""
for attempt in 1 2 3 4 5 6 7 8; do
  adb shell rm -f /data/local/tmp/ui.xml || true
  adb shell uiautomator dump /data/local/tmp/ui.xml || true
  xml=$(adb shell cat /data/local/tmp/ui.xml || true)
  bounds=$(echo "$xml" | grep -o 'text="A-Z bar"[^>]*' | grep -o 'bounds="[^"]*"' | head -n 1 | tr -c '0-9\n' ' ' || true)
  [ -n "$bounds" ] && break
  if [[ "$xml" != *"<hierarchy"* ]]; then
    sleep 3                                  # the dump failed: retry without scrolling
  elif [ "$attempt" -le 4 ]; then
    adb shell input swipe $((W / 2)) $((H * 3 / 4)) $((W / 2)) $((H / 2)) 400; sleep 2
  else
    adb shell input swipe $((W / 2)) $((H / 4)) $((W / 2)) $((H * 3 / 4)) 200; sleep 2
  fi
done
if [ -z "$bounds" ]; then
  fail "no A-Z bar switch in Dock Settings"
  adb exec-out screencap -p > test-output/settings.png || true
  echo "$xml" > test-output/settings-ui.xml
else
  read -r x1 y1 x2 y2 <<< "$bounds"
  adb shell input tap $((x2 + $(dp 20))) $(((y1 + y2) / 2)); sleep 2   # left end of the slider: OFF
  fresh
  # Old images can refuse "logcat -c", so only count lines from the process running now.
  info=$(adb shell dumpsys meminfo "$PKG")
  pid=$(echo "$info" | grep -o 'MEMINFO in pid [0-9]*' | grep -o '[0-9]*$' || true)
  adb logcat -d -v brief -s AppDrawer:I > test-output/az-off-log.txt || true
  adb exec-out screencap -p > test-output/az-off.png || true
  if [ -z "$pid" ]; then
    fail "the launcher is not running after switching A-Z off"
  elif grep -qE "AppDrawer *\( *$pid\): az top=" test-output/az-off-log.txt; then
    fail "the A-Z bar is still drawn after switching it off"
  else
    pass "the A-Z bar can be switched off"
  fi
  sleep 10                                   # startup memory is not what we judge
  samples=""
  for second in $(seq 1 15); do
    info=$(adb shell dumpsys meminfo "$PKG")
    samples+="$(echo "$info" | awk '$1 == "TOTAL" && !kb { kb = ($2 == "PSS:") ? $3 : $2 } END { print kb }')"$'\n'
    sleep 1
  done
  echo "$info" > test-output/az-off-meminfo.txt
  pss=$(printf '%s' "$samples" | sort -n | sed -n 8p)
  echo "launcher, A-Z off: median ${pss} KB" | tee -a test-output/ram.txt
  [ "${pss:-999999}" -le $((27 * 1024)) ] && pass "RAM within limit with A-Z off" || fail "RAM over limit with A-Z off"
fi

adb logcat -d -b crash > test-output/crash.txt
grep -q "$PKG" test-output/crash.txt && fail "the app crashed (see crash.txt)" || pass "no crashes"
exit $failed
