#!/usr/bin/env bash
# Standard build with the Android NDK + SDK.
# (Not the path used for the shipped APK; see tools/sandbox/build_sandbox.sh.)
#   export ANDROID_HOME=~/Android/Sdk
#   export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/<version>
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
: "${ANDROID_HOME:?set ANDROID_HOME}" "${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME}"
BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
JAR="$ANDROID_HOME/platforms/android-34/android.jar"
CCDIR="$(ls -d "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin | head -1)"
OUT="$ROOT/build"; rm -rf "$OUT"; mkdir -p "$OUT/apk"

for pair in arm64-v8a:aarch64-linux-android armeabi-v7a:armv7a-linux-androideabi \
            x86_64:x86_64-linux-android x86:i686-linux-android; do
  abi="${pair%:*}"; triple="${pair#*:}"
  mkdir -p "$OUT/apk/lib/$abi"
  "$CCDIR/${triple}21-clang" -shared -fPIC -O2 -s -fvisibility=hidden \
    -Wall -Wextra -Wno-unused-parameter \
    -Wl,--no-undefined -Wl,-z,max-page-size=16384 \
    -o "$OUT/apk/lib/$abi/libappdrawer.so" "$ROOT/src/appdrawer.c" \
    -landroid -llog -ljnigraphics -lm -ldl
done

# the Smart Dock (Java)
mkdir -p "$OUT/classes"
javac -nowarn --release 8 -cp "$JAR" -d "$OUT/classes" $(find "$ROOT/java" "$ROOT/thirdparty" -name "*.java")
"$BT/d8" --min-api 21 --lib "$JAR" --output "$OUT/apk" $(find "$OUT/classes" -name "*.class")

"$BT/aapt" package -f -M "$ROOT/AndroidManifest.xml" -S "$ROOT/res" -A "$ROOT/thirdparty/TepidMonkey" -I "$JAR" -F "$OUT/unaligned.apk"
(cd "$OUT/apk" && zip -q -r "$OUT/unaligned.apk" lib classes.dex)
"$BT/zipalign" -f -p 4 "$OUT/unaligned.apk" "$OUT/aligned.apk"
# Signing: use the key from the environment, else a throwaway one (test builds only).
if [ -n "${KEYSTORE_FILE:-}" ]; then
  : "${KEYSTORE_PASSWORD:?}" "${KEY_ALIAS:?}" "${KEY_PASSWORD:?}"
  SUFFIX=""
else
  KEYSTORE_FILE="$OUT/test.keystore" KEY_ALIAS=test
  KEYSTORE_PASSWORD=testtest KEY_PASSWORD=testtest
  export KEYSTORE_PASSWORD KEY_PASSWORD
  keytool -genkeypair -keystore "$KEYSTORE_FILE" -storepass:env KEYSTORE_PASSWORD \
    -keypass:env KEY_PASSWORD -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 30 -dname "CN=test"
  SUFFIX="-TEST-SIGNED"
fi

VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$ROOT/AndroidManifest.xml")"
APK="$OUT/appdrawer-$VERSION$SUFFIX.apk"
"$BT/apksigner" sign --ks "$KEYSTORE_FILE" --ks-pass env:KEYSTORE_PASSWORD \
  --ks-key-alias "$KEY_ALIAS" --key-pass env:KEY_PASSWORD --out "$APK" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$APK"
rm -f "$APK.idsig" "$OUT/unaligned.apk" "$OUT/aligned.apk"
echo "Built $APK"
