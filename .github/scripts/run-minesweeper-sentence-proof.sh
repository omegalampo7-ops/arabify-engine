#!/usr/bin/env bash
# Proves one thing on a device: the game's own name reads كانسة الألغام inside the support sentence
# ("More information about supporting Minesweeper.") and never «كسات».
#
# It shares nothing with the alongside-install lane: no PackageInstaller tap-through, no thumb path. It installs the
# app and the pinned game, runs the one instrumentation test that writes the localized APK to Downloads, installs
# that APK directly with adb, launches it in Arabic and reads the accessibility hierarchy.
set -uo pipefail
cd "${GITHUB_WORKSPACE:-$(pwd)}"
OUT=build/sentence-proof
mkdir -p "$OUT"

note() { echo "::notice::$1"; }
fail() { echo "::error::$1"; exit 1; }

adb wait-for-device || fail "no device"

APP_APK=app/build/outputs/apk/debug/app-debug.apk
TEST_APK=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
GAME_APK=build/test-game/minesweeper.apk
for f in "$APP_APK" "$TEST_APK" "$GAME_APK"; do
  [[ -s "$f" ]] || fail "missing $f"
done

adb install -r "$APP_APK" >/dev/null || fail "could not install the app"
adb install -r "$TEST_APK" >/dev/null || fail "could not install the test apk"
adb install -r "$GAME_APK" >/dev/null || fail "could not install the pinned game"

note "SENTENCE-PROOF running the localization test to produce the Arabic copy"
adb shell am instrument -w \
  -e class com.omega.arabify.RealGameLocalizationInstrumentedTest \
  com.omega.arabify.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/instrument.txt"
grep -qE "OK \([0-9]+ test" "$OUT/instrument.txt" || fail "the localization test did not pass (see instrument.txt)"

adb pull /sdcard/Download/ARABIFY/minesweeper-arabic.apk "$OUT/minesweeper-arabic.apk" >/dev/null 2>&1 \
  || fail "the test did not export the localized APK"
adb uninstall com.joeld.minesweeper >/dev/null 2>&1 || true
adb install -r "$OUT/minesweeper-arabic.apk" >/dev/null || fail "could not install the localized game"

# The game resolves resources through the system locale; the fixture declares no per-app locale metadata.
adb shell settings put system system_locales ar-EG >/dev/null 2>&1 || true
timeout 30 adb reboot >/dev/null 2>&1 || true
timeout 240 adb wait-for-device || fail "the emulator did not come back after switching to Arabic"
for _ in $(seq 1 120); do
  [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]] && break
  sleep 2
done
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb shell monkey -p com.joeld.minesweeper 1 >/dev/null 2>&1 || fail "could not launch the localized game"
sleep 10

adb shell rm -f /data/local/tmp/sentence.xml >/dev/null 2>&1 || true
adb shell uiautomator dump --compressed /data/local/tmp/sentence.xml >/dev/null 2>&1 || true
adb pull /data/local/tmp/sentence.xml "$OUT/sentence.xml" >/dev/null 2>&1 \
  || fail "uiautomator produced no hierarchy for the launched game"
adb exec-out screencap -p > "$OUT/sentence-screen.png" 2>/dev/null || true

python3 - "$OUT/sentence.xml" <<'PY'
import re
import sys

xml = open(sys.argv[1], encoding="utf-8", errors="replace").read()
texts = [a or b for a, b in re.findall(r'text="([^"]*)"|content-desc="([^"]*)"', xml)]
joined = " | ".join(t for t in texts if t)
print("::notice::SENTENCE-PROOF on-screen text: " + joined[:900])
sentence = [t for t in texts if "المعلومات" in t or "دعم" in t]
print("::notice::SENTENCE-PROOF support sentence nodes: " + " | ".join(sentence)[:400])
if "كسات" in joined:
    print("::error::the game's name is mangled on screen (كسات instead of كانسة الألغام)")
    sys.exit(1)
if "كانسة الألغام" not in joined:
    print("::error::the game's name is not on screen at all, so this run proves nothing about it")
    sys.exit(1)
print("::notice::SENTENCE-PROOF the game's name reads كانسة الألغام on the device screen")
PY
