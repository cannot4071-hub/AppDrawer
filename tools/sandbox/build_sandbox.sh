#!/usr/bin/env bash
# The exact build used to produce the shipped APK (no NDK/SDK download needed).
# Needs: pip install ziglang ; apt install aapt apksigner zipalign ; a JDK (for jni.h)
#        ANDROID_JAR=/path/to/android-34/android.jar
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
: "${ANDROID_JAR:?set ANDROID_JAR to an android.jar (API 34)}"
JDK="${JDK:-/usr/lib/jvm/java-21-openjdk-amd64}"
OUT="$ROOT/build"; rm -rf "$OUT"; mkdir -p "$OUT/apk"
ZIG=(python3 -m ziglang cc)
# symbols each system library provides (only what the app uses)
declare -A SYMS=(
  [c]="pthread_create pthread_join usleep clock_gettime malloc calloc free qsort memcpy memset memcmp realloc strlen strcmp strcasecmp strdup strchr fopen fread fwrite fclose rename remove"
  [dl]="dlopen dlsym"
  [m]="expf"
  [log]="__android_log_print"
  [android]="ANativeActivity_setWindowFormat ANativeActivity_setWindowFlags ALooper_prepare ALooper_pollOnce ALooper_wake ANativeWindow_setBuffersGeometry ANativeWindow_lock ANativeWindow_unlockAndPost ANativeWindow_getWidth ANativeWindow_getHeight AInputQueue_attachLooper AInputQueue_detachLooper AInputQueue_getEvent AInputQueue_preDispatchEvent AInputQueue_finishEvent AInputEvent_getType AKeyEvent_getKeyCode AKeyEvent_getAction AMotionEvent_getAction AMotionEvent_getEventTime AMotionEvent_getX AMotionEvent_getY AMotionEvent_getAxisValue"
  [jnigraphics]="AndroidBitmap_getInfo AndroidBitmap_lockPixels AndroidBitmap_unlockPixels"
)

for pair in arm64-v8a:aarch64-linux-none armeabi-v7a:arm-linux-musleabi \
            x86_64:x86_64-linux-none x86:x86-linux-none; do
  abi="${pair%:*}"; target="${pair#*:}"
  stubs="$OUT/stubs/$abi"; mkdir -p "$stubs" "$OUT/apk/lib/$abi"
  stubargs=()
  for l in c m dl log android jnigraphics; do   # link-time stand-ins, never packaged
    for sym in ${SYMS[$l]}; do echo "void $sym(void) {}"; done > "$stubs/$l.c"
    "${ZIG[@]}" -target "$target" -shared -nostdlib -fPIC -fno-builtin \
      -Wl,-soname,"lib$l.so" -o "$stubs/lib$l.so" "$stubs/$l.c"
    stubargs+=("$stubs/lib$l.so")
  done
  extra=()
  [ "$abi" = arm64-v8a ] && extra=(-mno-outline-atomics)
  # NO_NEON: zig crashes on NEON for 32-bit ARM. The NDK build (build_ndk.sh) does use it.
  [ "$abi" = armeabi-v7a ] && extra=(-mcpu=cortex_a8 -mfloat-abi=softfp -mthumb -DNO_NEON)
  "${ZIG[@]}" -target "$target" -shared -nostdlib -fPIC -O2 -s \
    -ffreestanding -fno-stack-protector -fno-sanitize=all -fvisibility=hidden "${extra[@]}" \
    -Wall -Wextra -Wno-unused-parameter \
    -I"$ROOT/tools/sandbox/shim" -I"$JDK/include" -I"$JDK/include/linux" \
    -Wl,-soname,libappdrawer.so -Wl,-z,max-page-size=16384 -Wl,-z,noexecstack -Wl,-z,defs \
    -o "$OUT/apk/lib/$abi/libappdrawer.so" "$ROOT/src/appdrawer.c" "${stubargs[@]}"
done

# the Smart Dock (Java)
mkdir -p "$OUT/classes"
javac -nowarn --release 8 -cp "$ANDROID_JAR" -d "$OUT/classes" $(find "$ROOT/java" "$ROOT/thirdparty" -name "*.java")
dalvik-exchange --dex --min-sdk-version=21 --output="$OUT/apk/classes.dex" "$OUT/classes"

aapt package -f -M "$ROOT/AndroidManifest.xml" -S "$ROOT/res" -A "$ROOT/thirdparty/TepidMonkey" -I "$ANDROID_JAR" -F "$OUT/unaligned.apk"
(cd "$OUT/apk" && zip -q -r "$OUT/unaligned.apk" lib classes.dex)
zipalign -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"

KS="$ROOT/signing.keystore"
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass appdrawer -keypass appdrawer \
  -alias appdrawer -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=mrgemstar"
apksigner sign --ks "$KS" --ks-pass pass:appdrawer --key-pass pass:appdrawer \
  --ks-key-alias appdrawer --out "$OUT/appdrawer-1.0.0.0-rc32.apk" "$OUT/aligned.apk"
apksigner verify "$OUT/appdrawer-1.0.0.0-rc32.apk"
echo "Built $OUT/appdrawer-1.0.0.0-rc32.apk"
