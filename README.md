# App Drawer (app.mrgemstar.appdrawer) 1.0.0.0-rc12, versionCode 12

A home screen that is only an app grid, written in C (NativeActivity + JNI).
The Smart Dock is in Java. No Kotlin, no search bar, no A-Z index. Works on Android 5.0+ (arm64-v8a, armeabi-v7a, x86_64, x86).

## Use
- Tap: open app. Long press: App info. Back: jump to top.
- The strips along the left and right edges only scroll; touching them never opens an app.
- Drawer Settings (app icon): the dock shortcut, and "Edge scroll space" on/off with its width
  (1 to 400 px per side; very large values are limited so one column of icons remains).
- "Classic dock style" (on by default) gives the Smart Dock an old Android look.
- Smart Dock: drag the handle at least 40% of the way out. A tap does nothing.
- Android 5 and 6: the dock lists running apps without Shizuku or root, but can only close them
  in the background (a full force stop still needs root).

## Set as default
Install, open it once, then Settings > Apps > Default apps > Home app > App Drawer
(exact menu names differ between phones).

## Recommendation
**Uninstall or disable your stock launcher.** Use the smart dock for navigating thru apps. You will need Shizuku or Shizako for it, but it won't use 200 MB DRAM like `com.android.launcher`, I've seen it max to max takes only 50 MB.

## Precautions to be taken in mind
On Android 10+ the stock launcher often provides
Recents and gesture navigation, which a normal third-party app cannot replace. (Even with ADB.)

## Not included
Widgets, shortcuts, wallpaper, notification dots, folders, work-profile apps.

## Third party
`thirdparty/shizuku/` is the Shizuku-API client (see its LICENSE), lightly edited to
drop androidx annotations and Sui, plus its generated AIDL classes.

## Source
- `src/appdrawer.c`        the launcher
- `java/`                   Smart Dock
- `AndroidManifest.xml`, `res/`
- `build_ndk.sh`           NDK/SDK build, used by GitHub Actions
- `.github/workflows/`     build + emulator test on every commit; tags `v*` make a release
- `ci/smoke_test.sh`       the emulator test: install, open, memory limit, dock starts
- `ci/feature_test.sh`     dock drag distance, edge taps and edge scrolling (run by the smoke test)
- `ci/check_apk.sh`        minimum Android version, the four CPU types, v1 signature
- `tools/sandbox/`         zig build used for the first APK
