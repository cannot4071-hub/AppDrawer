# App Drawer (app.mrgemstar.appdrawer) 1.0.0.0-rc10, versionCode 10

A home screen that is only an app grid, written in C (NativeActivity + JNI).
The optional Smart Dock is Java. No Kotlin, no search bar, no A-Z index. Android 8.0+ (arm64-v8a, x86_64).

## Use
- Tap: open app. Long press: App info. Back: jump to top. Scroll/fling as usual.

## Set as default
Install, open it once, then Settings > Apps > Default apps > Home app > App Drawer
(exact menu names differ between phones).

**Do not uninstall or disable your stock launcher.** On Android 10+ it often provides
Recents and gesture navigation, which a normal third-party app cannot replace.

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
- `ci/smoke_test.sh`       the emulator test
- `tools/sandbox/`         zig build used for the first APK

Signing uses the repository secrets KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS
and KEY_PASSWORD. Never commit the keystore.
