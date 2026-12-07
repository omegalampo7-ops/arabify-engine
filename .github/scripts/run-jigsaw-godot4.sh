#!/usr/bin/env bash
# Jigsaw (Godot 4.4, io.gitlab.derjosef.jigsaw build 10302) rebuilt with an Arabic `.translation` resource,
# installed on an arm64 emulator with the device locale set to Arabic, and read back with OCR.
# Every phase result is an annotation, so the evidence is readable without Actions log access.
# Frames stay in the artifact and are never uploaded or embedded.
set -uo pipefail
cd "$GITHUB_WORKSPACE"
PKG=io.gitlab.derjosef.jigsaw
OUT=build/jigsaw
mkdir -p "$OUT"

note() { local m="$1"; m="${m//'%'/'%25'}"; m="${m//$'\n'/'%0A'}"; m="${m//$'\r'/'%0D'}"; echo "::notice::$m"; }
fail() { local m="$1"; m="${m//'%'/'%25'}"; m="${m//$'\n'/'%0A'}"; m="${m//$'\r'/'%0D'}"; echo "::error::$m"; exit 1; }

for attempt in $(seq 1 24); do
  [[ "$(adb get-state 2>/dev/null | tr -d '\r')" == "device" ]] && break
  adb reconnect 2>/dev/null || true; sleep 5
done
[[ "$(adb get-state 2>/dev/null | tr -d '\r')" == "device" ]] || fail "phase boot: no device"
note "phase boot OK: $(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"

BT="$(find "${ANDROID_HOME:-$HOME/Library/Android/sdk}/build-tools" -maxdepth 1 -type d -name '3*' 2>/dev/null | sort -V | tail -n1)"
[[ -x "$BT/apksigner" ]] || fail "phase sign: apksigner not found"
"$BT/zipalign" -c -P 16 4 "$OUT/jigsaw-ar-unsigned.apk" || fail "phase sign: rebuilt APK is not aligned"
keytool -genkeypair -keystore "$OUT/ci.jks" -storepass arabifyci -keypass arabifyci -alias ci -keyalg RSA -keysize 2048 -validity 2 -dname "CN=arabify-ci" >/dev/null 2>&1 || fail "phase sign: keytool failed"
"$BT/apksigner" sign --ks "$OUT/ci.jks" --ks-pass pass:arabifyci --key-pass pass:arabifyci --out "$OUT/jigsaw-ar.apk" "$OUT/jigsaw-ar-unsigned.apk" || fail "phase sign: apksigner sign failed"
"$BT/apksigner" verify "$OUT/jigsaw-ar.apk" || fail "phase sign: apksigner verify failed"
note "phase sign OK: rebuilt APK aligned and signed with a throwaway CI key"

# The game reads the device locale, so the device has to be Arabic before the localized build can show Arabic.
adb root >/dev/null 2>&1 || true
sleep 3
adb shell setprop persist.sys.locale ar-EG
adb shell setprop persist.sys.language ar
adb shell setprop persist.sys.country EG
adb shell stop >/dev/null 2>&1 || true
sleep 3
adb shell start >/dev/null 2>&1 || true
for attempt in $(seq 1 30); do
  sleep 5
  [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]] && break
done
LOC="$(adb shell getprop persist.sys.locale | tr -d '\r')"
note "phase locale: persist.sys.locale=${LOC:-unset}"

# Control: the publisher APK first, so any difference is attributable to our rebuild.
adb install -r -t "$OUT/jigsaw-orig.apk" > "$OUT/install-orig.txt" 2>&1
if grep -q Success "$OUT/install-orig.txt"; then
  adb logcat -c || true
  adb shell am start -W -n "$PKG/com.godot.game.GodotAppLauncher" > "$OUT/start-orig.txt" 2>&1 || true
  sleep 45
  adb exec-out screencap -p > "$OUT/frame-orig.png" || true
  bash .github/scripts/ocr-annotate.sh "$OUT/frame-orig.png" jigsaw-original || true
else
  note "CONTROL install failed: $(tr '\n' ' ' < "$OUT/install-orig.txt" | cut -c1-300)"
fi
adb uninstall "$PKG" >/dev/null 2>&1 || true

adb install -r -t "$OUT/jigsaw-ar.apk" > "$OUT/install.txt" 2>&1
grep -q Success "$OUT/install.txt" || fail "phase install FAILED: $(tr '\n' ' ' < "$OUT/install.txt" | cut -c1-400)"
note "phase install OK"

adb logcat -c || true
adb shell am start -W -n "$PKG/com.godot.game.GodotAppLauncher" > "$OUT/start.txt" 2>&1 || true
note "phase launch: $(tr '\n' ' ' < "$OUT/start.txt" | cut -c1-300)"
sleep 45
PID="$(adb shell pidof "$PKG" | tr -d '\r')"
[[ -n "$PID" ]] || fail "phase run: the localized game is not running"
note "phase run: pid=$PID"
adb logcat -d -v time > "$OUT/logcat.txt" || true
grep -h -m4 -E "FATAL EXCEPTION|ANR in|signal 11|Fatal signal" "$OUT/logcat.txt" | cut -c1-200 || true

adb exec-out screencap -p > "$OUT/frame-ar.png" || true
OCR_FRAMES=4 OCR_INTERVAL=6 bash .github/scripts/ocr-annotate.sh "$OUT/frame-ar.png" jigsaw-arabic || true

# The proof this job exists for: Arabic letters on the localized build's screen. A frame with none is a failure,
# not a note, or the job would pass while proving nothing.
arabic_on_localized=""
for f in "$OUT"/frame-ar.ocr-frame-*.txt "$OUT"/frame-ar.ocr-frame-*.best.txt; do
  [[ -s "$f" ]] || continue
  n="$(python3 -c "import re,sys; print(len(re.findall('[\u0600-\u06FF]', open(sys.argv[1], encoding='utf-8', errors='replace').read())))" "$f")"
  [[ -n "$arabic_on_localized" && "$n" -le "$arabic_on_localized" ]] || arabic_on_localized="$n"
done
note "phase render: arabic_letters_on_localized_frames=${arabic_on_localized:-unknown}"
[[ "${arabic_on_localized:-0}" -ge 5 ]] || fail "phase render FAILED: the localized build shows ${arabic_on_localized:-0} Arabic letters on screen"
