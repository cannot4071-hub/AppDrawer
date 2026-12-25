# App Drawer (app.mrgemstar.appdrawer) 1.0.0.0-rc1, versionCode 1

A home screen that is only an app grid, written in C (NativeActivity + JNI).
No Java/Kotlin code, no search bar, no A-Z index. Android 8.0+ (arm64-v8a, x86_64).

## Use
- Tap: open app. Long press: App info. Back: jump to top. Scroll/fling as usual.

## Set as default
Install, open it once, then Settings > Apps > Default apps > Home app > App Drawer
(exact menu names differ between phones).

**Do not uninstall or disable your stock launcher.** On Android 10+ it often provides
Recents and gesture navigation, which a normal third-party app cannot replace.

## Not included
Widgets, shortcuts, wallpaper, notification dots, folders, work-profile apps.

## Source
- `src/appdrawer.c`        the whole app
- `AndroidManifest.xml`, `res/`
- `build_ndk.sh`           normal NDK/SDK build (untested)
- `tools/sandbox/`         the build actually used for the APK (zig + stub libraries)
- `signing.keystore`       self-signed key for this APK (password/alias: appdrawer).
                           Keep it to install updates over this build. It is not secret
                           if you share this zip, so make your own before publishing.
