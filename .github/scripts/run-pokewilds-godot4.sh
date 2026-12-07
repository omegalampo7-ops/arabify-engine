#!/usr/bin/env bash
# Pokewilds (Godot 4.5) rebuilt with the GDSC v101 stage, installed on the CI emulator.
# The translator is a fixed Arabic stub, so this tests rendering and launch, NOT translation quality.
# Every phase result is an annotation (readable without Actions log access). Frames stay in the artifact.
set -uo pipefail
cd "$GITHUB_WORKSPACE"
PKG=com.pokewilds.godot
OUT=build/pokewilds
mkdir -p "$OUT"

note() { local m="$1"; m="${m//'%'/'%25'}"; m="${m//$'\n'/'%0A'}"; m="${m//$'\r'/'%0D'}"; echo "::notice::$m"; }
fail() { local m="$1"; m="${m//'%'/'%25'}"; m="${m//$'\n'/'%0A'}"; m="${m//$'\r'/'%0D'}"; echo "::error::$m"; exit 1; }

for attempt in $(seq 1 24); do
  [[ "$(adb get-state 2>/dev/null | tr -d '\r')" == "device" ]] && break
  adb reconnect 2>/dev/null || true; sleep 5
done

BT="$(find "$ANDROID_HOME/build-tools" -maxdepth 1 -type d -name '3*' | sort -V | tail -n1)"
[[ -x "$BT/apksigner" ]] || fail "phase sign: apksigner not found"
"$BT/zipalign" -c -P 16 4 "$OUT/pokewilds-ar-unsigned.apk" || fail "phase sign: rebuilt APK is not aligned"
keytool -genkeypair -keystore "$OUT/ci.jks" -storepass arabifyci -keypass arabifyci -alias ci -keyalg RSA -keysize 2048 -validity 2 -dname "CN=arabify-ci" >/dev/null 2>&1 || fail "phase sign: keytool failed"
"$BT/apksigner" sign --ks "$OUT/ci.jks" --ks-pass pass:arabifyci --key-pass pass:arabifyci --out "$OUT/pokewilds-ar.apk" "$OUT/pokewilds-ar-unsigned.apk" || fail "phase sign: apksigner sign failed"
"$BT/apksigner" verify "$OUT/pokewilds-ar.apk" || fail "phase sign: apksigner verify failed"
note "phase sign OK: rebuilt Pokewilds APK aligned and signed with a throwaway CI key"

ABIS="$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
note "emulator ABI list: ${ABIS}; Pokewilds ships arm64-v8a and armeabi-v7a only"

# Control: the UNMODIFIED publisher APK first, so a crash can be attributed to the emulator or to our rebuild.
adb install -r -t "$OUT/pokewilds-orig.apk" > "$OUT/install-orig.txt" 2>&1
if grep -q Success "$OUT/install-orig.txt"; then
  adb logcat -c || true
  adb shell am start -W -n "$PKG/com.godot.game.GodotAppLauncher" > "$OUT/start-orig.txt" 2>&1 || true
  sleep 60
  CPID="$(adb shell pidof "$PKG" | tr -d '\r')"
  adb logcat -d -v time > "$OUT/logcat-orig.txt" || true
  CHINT="$(grep -h -m4 -E "FATAL EXCEPTION|UnsatisfiedLinkError|Program linking failed|Vulkan|signal 11|Fatal signal" "$OUT/logcat-orig.txt" | cut -c1-200 | tr '\n' ' ')"
  note "CONTROL (unmodified publisher APK): pid=${CPID:-none} logcat_hint=[${CHINT}]"
  adb exec-out screencap -p > "$OUT/frame-orig.png" || true
  bash .github/scripts/ocr-annotate.sh "$OUT/frame-orig.png" pokewilds-original || true
else
  note "CONTROL install failed: $(tr '\n' ' ' < "$OUT/install-orig.txt" | cut -c1-300)"
fi
adb uninstall "$PKG" >/dev/null 2>&1 || true

adb install -r -t "$OUT/pokewilds-ar.apk" > "$OUT/install.txt" 2>&1
if ! grep -q Success "$OUT/install.txt"; then
  fail "phase install FAILED: $(tr '\n' ' ' < "$OUT/install.txt" | cut -c1-400)"
fi
note "phase install OK"

adb logcat -c || true
adb shell am start -W -n "$PKG/com.godot.game.GodotAppLauncher" > "$OUT/start.txt" 2>&1 || true
note "phase launch: $(tr '\n' ' ' < "$OUT/start.txt" | cut -c1-300)"
sleep 75
PID="$(adb shell pidof "$PKG" | tr -d '\r')"
adb logcat -d -v time > "$OUT/logcat.txt" || true
HINT="$(grep -h -m6 -E "FATAL EXCEPTION|ANR in|UnsatisfiedLinkError|dlopen failed|Vulkan|vkCreate|ERROR:|has stopped|signal 11|Fatal signal" "$OUT/logcat.txt" | cut -c1-220 | tr '\n' ' ')"
note "phase run: pid=${PID:-none} logcat_hint=[${HINT}]"
adb exec-out screencap -p > "$OUT/frame1.png" || true
[[ -s "$OUT/frame1.png" ]] || fail "phase screencap FAILED: no frame captured (pid=${PID:-none})"
[[ -n "$PID" ]] || fail "phase run FAILED: game process is not alive after 75 s; logcat_hint=[${HINT}]"

# Read the frame with OCR so the result is text in an annotation, not a published image.
sudo apt-get update -qq >/dev/null 2>&1; sudo apt-get install -y -qq tesseract-ocr tesseract-ocr-ara >/dev/null 2>&1 || note "phase ocr: tesseract install failed"
if command -v tesseract >/dev/null; then
  tesseract "$OUT/frame1.png" "$OUT/ocr-ara" -l ara+eng >/dev/null 2>&1 || true
  OCR="$(tr '\n' ' ' < "$OUT/ocr-ara.txt" | tr -s ' ' | cut -c1-500)"
  ARA="$(python3 -c "import re,sys;t=open(sys.argv[1],encoding='utf-8',errors='replace').read();print(len(re.findall('[\u0600-\u06FF]',t)))" "$OUT/ocr-ara.txt")"
  note "phase ocr: arabic_letters_read=${ARA} text=[${OCR}]"
fi
python3 - "$OUT/frame1.png" <<'PY'
import struct,sys
d=open(sys.argv[1],'rb').read()
w,h=struct.unpack(">II",d[16:24]); print(f"::notice::frame size {w}x{h}, {len(d)} bytes (artifact only)")
PY
exit 0
