#!/usr/bin/env bash
# Checks what the APK claims to support: minimum Android version, CPU types, signature.
set -euo pipefail
APK="$(ls build/*.apk | head -n 1)"
BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)"
badging="$("$BT/aapt" dump badging "$APK")"
grep -q "sdkVersion:'21'" <<< "$badging" || { echo "minSdkVersion is not 21"; exit 1; }
files="$(unzip -Z1 "$APK")"
for abi in armeabi-v7a arm64-v8a x86 x86_64; do
  grep -qx "lib/$abi/libappdrawer.so" <<< "$files" || { echo "Missing native library for $abi"; exit 1; }
done
# the counter's font, and the Read Me its licence says must travel with it
for asset in repet___.ttf ReadMe.txt; do
  grep -qx "assets/$asset" <<< "$files" || { echo "Missing assets/$asset"; exit 1; }
done
# Android 5 and 6 only understand the old v1 (JAR) signature
signature="$("$BT/apksigner" verify --verbose --min-sdk-version 21 "$APK")"
grep -q "v1 scheme (JAR signing): true" <<< "$signature" \
  || { echo "No v1 signature"; exit 1; }
echo "APK checks passed"
