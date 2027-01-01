# App Drawer

A launcher, which is a simple app grid, written in C (NativeActivity + JNI).

Includes an optional Smart Dock for power users that will uninstall/disable the stock launcher, (is in Java).

No Kotlin, no search bar, no A-Z index. Works on Android 5.0+ (arm64-v8a, armeabi-v7a, x86_64, x86).
#
##### Build

[![Android](https://github.com/cannot4071-hub/AppDrawer/actions/workflows/android.yml/badge.svg)](https://github.com/cannot4071-hub/AppDrawer/actions/workflows/android.yml)

##### Release

[![Android](https://github.com/cannot4071-hub/AppDrawer/actions/workflows/android.yml/badge.svg?event=release)](https://github.com/cannot4071-hub/AppDrawer/actions/workflows/android.yml)

#

## Use
- Tap to open an app.
- Long press for app info.
- Press back key to jump back on top.
- The strips along the left and right edges only scroll touching them never opens an app.
- A-Z bar on the left of the drawer: slide on it to jump by first letter (can be switched off)
- Dock Settings (app icon): the dock shortcut, and "Edge scroll space" on/off with its width
  (1 to 400 px per side; very large values are limited so one column of icons remains).
- "Classic dock style" (on by default) gives the Smart Dock an old Android look.
- "LZ4 compression" (off by default, under "Debug options"): compresses the home screen's icons
  and labels further, for a little more CPU work while drawing. Only affects App Drawer.
- "DRAM usage counter" (off by default, under "Debug options"): App Drawer's own memory (PSS) in the top-left corner,
  updated every 200 to 2000 ms. Needs "Display over other apps".
- App names and icons are saved after they are first read, so other apps' APKs are not reopened.
- The home screen keeps icons and labels compressed (lossless) in memory and draws them from that
  form. When Android runs low on memory it keeps only what is on screen.
- "Unload off-screen icons" (on by default): keeps only the icons on screen plus one row each
  way.
- Leaving the home screen always drops the launcher's and dock's icons; they reload when needed.
- "Color options": home screen bit depth (4, 8, 16, 32, and 64 on wide-colour or HDR screens)
  or grayscale, one at a time. 4 to 16-bit use 16-bit screen buffers, except over the wallpaper.
- "Home screen FPS": steps of 5 up to the screen's refresh rate; starts at the full rate.
- "Rendering": CPU (default) or GPU, separately for the Smart Dock, Dock Settings, the icon
  editor and the DRAM counter. The home screen grid always draws with the CPU.
- After a restart (Android 14+) a message appears. It closes after 3 presses of OK, and has a
  button for Developer Options. "Debug options" > "Preview restart message" shows it any time.
  "Debug options" > "Restart message" switches it off.
- Hidden apps: "Debug options" has a see-through button to the right of "Preview restart
  message". It opens a black launcher of hidden apps. "+" adds one, which removes it from the
  home screen grid. Tap to open; hold 5 seconds to put it back.
- Every slider and switch has a light at its right: tap it to lock (red) or unlock (green).
- Smart Dock: drag the handle at least 40% of the way out. A tap does nothing.
- Android 5 and 6: the dock lists running apps without Shizuku or root, but can only close them
  in the background (a full force stop still needs root).

## Background process limit and the dock list, without Shizuku
Allow once from a PC (survives restarts):

    adb shell "pm grant app.mrgemstar.appdrawer android.permission.SET_PROCESS_LIMIT; pm grant app.mrgemstar.appdrawer android.permission.DUMP; pm grant app.mrgemstar.appdrawer android.permission.PACKAGE_USAGE_STATS"

(or through Shizuku/Shizako with "Grant now", in the first-launch window or under "Debug options").
"Debug options" > "Remove permissions" takes them away again after 10 presses.
- "Debug options" > "Auto-set process limit": 0 to 4, set after every restart. App Drawer must be
  your home app for it to happen by itself.
- "Standard limit while Shizuku is on" (off by default): goes back to the system's own limit
  while Shizuku answers.
- The dock lists running apps. Without the PC step, "Usage access" (tap the message in the dock)
  lists recently used apps instead; some may already have been closed by Android.
- Without Shizuku or root, Android 14+ can't close apps from the dock; it opens App info instead.

## Set as default
Install, open it once, then Settings > Apps > Default apps > Home app > App Drawer
(exact menu names differ between phones).

## Recommendation
**Uninstall or disable your stock launcher.** Use the smart dock for navigating thru apps. Using Shizuku or Shizako is necessary,
won't use 200 MB DRAM like `com.android.launcher`, I promise it takes 50 MB max to max. (Is higher on first launch and/or phone restarts, goes down eventually)

## Precautions to be taken in mind
On Android 10+ the stock launcher often provides
Recents and gesture navigation, which a normal third-party app cannot replace. (Even with ADB.)

## Not included
Widgets, shortcuts, wallpaper, notification dots, folders, work-profile apps.

## Third party
`thirdparty/shizuku/` is the Shizuku-API client (see its LICENSE), lightly edited to
drop androidx annotations and Sui, plus its generated AIDL classes.

`thirdparty/TepidMonkey/` is the Repetition Scrolling font by Tepid Monkey Fonts, unaltered,
with its ReadMe.txt (both are also packaged in the APK).

## LICENSE.fake.txt (THIS FILE IS A JOKE DON'T TAKE IT SERIOUSLY, IT IS FOR THE MEMES)

SHA-256: `f39dd44911a7d88a420d83a58704b1f0e7321ef4ad4149df61f0f53e961fe2a0`

Check it with:

```sh
sha256sum LICENSE.fake.txt
```

## Source
- `src/appdrawer.c`        the launcher
- `src/pack.h`             lossless packing of icons and labels in memory and on disk
- `src/lz4.h`              the optional LZ4 layer on top of it
- `java/`                   Smart Dock
- `AndroidManifest.xml`, `res/`
- `build_ndk.sh`           NDK/SDK build, used by GitHub Actions
- `.github/workflows/`     build + emulator test on every commit; tags `v*` make a release
- `ci/smoke_test.sh`       the emulator test: install, open, memory limit, dock starts
- `ci/feature_test.sh`     dock drag distance, edge taps and edge scrolling (run by the smoke test)
- `ci/limit_test.sh`       the process limit is set only once the permission is granted
- `ci/dock_list_test.sh`   the dock lists running apps without Shizuku
- `ci/common.sh`           time limit on every adb call, and app starting that works on Android 5
- `ci/check_apk.sh`        minimum Android version, the four CPU types, v1 signature
- `tools/sandbox/`         zig build used for the first APK
