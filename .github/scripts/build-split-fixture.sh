#!/usr/bin/env bash
# Builds the synthetic split-APK set (base + config_mdpi split, same package)
# used by SplitApkSetInstallInstrumentedTest. Outputs land in
# build/split-fixture/ and are signed with the debug keystore so the whole
# set shares one signer, matching what SplitApkSetLocalizer produces.
set -euo pipefail
cd "$GITHUB_WORKSPACE"

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK_ROOT" ]]; then
  SDK_ROOT="$(awk -F= '/^sdk.dir=/{print $2}' local.properties)"
fi
BUILD_TOOLS="$(find "$SDK_ROOT/build-tools" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -1)"
AAPT2="$BUILD_TOOLS/aapt2"
APKSIGNER="$BUILD_TOOLS/apksigner"
ANDROID_JAR="$SDK_ROOT/platforms/android-36/android.jar"
KEYSTORE="$HOME/.android/debug.keystore"

if [[ ! -f "$KEYSTORE" ]]; then
  mkdir -p "$HOME/.android"
  keytool -genkeypair -v -keystore "$KEYSTORE" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 36500 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null
fi

OUT="$GITHUB_WORKSPACE/build/split-fixture"
rm -rf "$OUT"
mkdir -p "$OUT"

"$AAPT2" compile --dir splitfixture/split/res -o "$OUT/split-res.zip"
"$AAPT2" link -o "$OUT/base-unsigned.apk" -I "$ANDROID_JAR" \
  --manifest splitfixture/base/AndroidManifest.xml -A splitfixture/base/assets
"$AAPT2" link -o "$OUT/split-unsigned.apk" -I "$ANDROID_JAR" \
  --manifest splitfixture/split/AndroidManifest.xml -A splitfixture/split/assets "$OUT/split-res.zip"

"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:android \
  --out "$OUT/base.apk" "$OUT/base-unsigned.apk"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass pass:android \
  --out "$OUT/split_config_mdpi.apk" "$OUT/split-unsigned.apk"
"$APKSIGNER" verify "$OUT/base.apk"
"$APKSIGNER" verify "$OUT/split_config_mdpi.apk"

test -s "$OUT/base.apk" && test -s "$OUT/split_config_mdpi.apk"
sha256sum "$OUT/base.apk" "$OUT/split_config_mdpi.apk" | tee "$OUT/SHA256SUMS"
echo "::notice::Split fixture set built: base.apk + split_config_mdpi.apk (package com.omega.arabify.splitfixture)."
