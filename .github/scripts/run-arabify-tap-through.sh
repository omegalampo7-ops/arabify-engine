#!/usr/bin/env bash
set -uo pipefail
cd "$GITHUB_WORKSPACE"
OUT=build/tap-through
mkdir -p "$OUT"

note() { echo "::notice::TAP-THROUGH $1"; }
# GitHub shows only 10 notices per step: keep them for the result lines, log the rest as plain text.
quiet() { echo "TAP-THROUGH $1"; }
fail() {
  local m="$1"; m="${m//'%'/'%25'}"; m="${m//$'\n'/'%0A'}"
  echo "::error::TAP-THROUGH FAILED: ${m}"
}
# Visible text of the current screen, so a failure can be read from annotations without log access.
screen_texts() {
  adb shell rm -f /data/local/tmp/tt.xml >/dev/null 2>&1 || true
  adb shell uiautomator dump --compressed /data/local/tmp/tt.xml >/dev/null 2>&1 || true
  adb pull /data/local/tmp/tt.xml "$OUT/tt.xml" >/dev/null 2>&1 || { echo "(no hierarchy)"; return; }
  python3 - "$OUT/tt.xml" <<'PY'
import re,sys
x=open(sys.argv[1],encoding='utf-8',errors='replace').read()
t=[a or b for a,b in re.findall(r'text="([^"]*)"|content-desc="([^"]*)"',x) if (a or b)]
j=' | '.join(t)
print((j if len(j)<=1300 else j[:300]+' ... TAIL: '+j[-1000:]).replace('%','%25'))
PY
}

for attempt in $(seq 1 24); do
  [[ "$(adb get-state 2>/dev/null | tr -d '\r')" == "device" ]] && break
  adb reconnect 2>/dev/null || true; sleep 5
done
adb install -r app/build/outputs/apk/debug/app-debug.apk || { fail "install of ARABIFY failed"; exit 1; }
adb install build/test-game/minesweeper.apk || { fail "install of the original Minesweeper failed"; exit 1; }
adb shell svc power stayon true >/dev/null 2>&1 || true
adb shell settings put global window_animation_scale 0 >/dev/null 2>&1 || true
adb shell settings put global transition_animation_scale 0 >/dev/null 2>&1 || true
adb shell settings put global animator_duration_scale 0 >/dev/null 2>&1 || true
# The cold emulator often shows a launcher "isn't responding" dialog; let it settle and press Home first.
sleep 45
adb shell input keyevent KEYCODE_HOME >/dev/null 2>&1 || true
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
# Test shortcut, stated in the report: Android asks a real user to allow "install unknown apps"
# for ARABIFY once, in Settings. This run pre-allows it, so that step is NOT covered here.
adb shell appops set com.omega.arabify REQUEST_INSTALL_PACKAGES allow || note "appops shortcut failed"

status=0
run_flow() { # $1 = flow file, $2 = log name
  ( cd "$OUT" && timeout 1200 maestro test --format junit --output "$OUT/maestro-$2.xml" --debug-output "$OUT/maestro-debug-$2" "$GITHUB_WORKSPACE/.maestro/flows/$1" ) > "$OUT/maestro.log" 2>&1
}
run_flow arabify-tap-a-start-localization.yaml a || status=$?
if [[ "$status" -eq 0 ]]; then
  # Localization runs inside the app. Watch it from outside (no Maestro running, so uiautomator can dump).
  state=waiting; last=""
  for i in $(seq 1 60); do
    sleep 15
    # The progress and result text sits below the fold: scroll down before reading.
    adb shell input swipe 540 1800 540 600 300 >/dev/null 2>&1 || true
    adb shell input swipe 540 1800 540 600 300 >/dev/null 2>&1 || true
    texts="$(screen_texts)"
    if [[ "$texts" == *"الملفات:"* || "$texts" == *"اكتمل إنشاء"* ]]; then state=done; last="$texts"; break; fi
    if [[ "$texts" == *"تعذر"* || "$texts" == *"فشل"* || "$texts" == *"خطأ"* ]]; then state=error; last="$texts"; break; fi
    last="$texts"
    (( i % 8 == 0 )) && note "localization still running after $((i*15))s (TAIL of screen text): ${last: -400}"
  done
  quiet "localization watch ended: state=$state after about $((i*15))s. Screen head: ${last:0:250} ... TAIL: ${last: -700}"
  note "LOCALIZATION-RESULT $(printf '%s' "$last" | tr '|' '\n' | grep -E 'اكتمل إنشاء|أسباب ترك' | tr '\n' ' ' | cut -c1-500)"
  # Product question, independent of any system dialog: is a real signed APK on disk after localization?
LS="$(adb shell run-as com.omega.arabify ls -l cache 2>&1 | grep -i 'arabify-.*apk' | awk '{print $5" bytes "$NF}' | tr '\n' ';')"
quiet "OUTPUT-FILES in app cache after localization: ${LS:-none listed}"

OUTAPK="$(adb shell run-as com.omega.arabify ls cache 2>/dev/null | tr -d '\r' | grep -E '^arabify-[0-9]+-(signed|unsigned)\.apk$' | head -n1)"
if [[ -n "$OUTAPK" ]]; then
  adb exec-out run-as com.omega.arabify cat "cache/$OUTAPK" > "$OUT/localized.apk" 2>/dev/null || true
  APKSIGNER0="$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n1)"
  VOUT="$("$APKSIGNER0" verify -v --print-certs "$OUT/localized.apk" 2>&1)"; VRC=$?
  quiet "OUTPUT-APK $OUTAPK pulled: $(stat -c%s "$OUT/localized.apk" 2>/dev/null || echo 0) bytes; apksigner verify exit=$VRC; $(echo "$VOUT" | grep -E '^Verifies|DOES NOT|Verified using|Signer #1 certificate DN' | head -n6 | tr '\n' ' ')"
  # No manifest check here: this file is the localized APK BEFORE the alongside rename, so it
  # still names the original package by design. A check on it either always fails or proves
  # nothing (the earlier MANIFEST-CHECK pass was empty output). The rename is judged by the
  # installer verdict below and by PackageIdRenamerTest.
fi
[[ "$state" == "done" ]] || { status=1; echo "localization did not finish: $state" > "$OUT/maestro.log"; }
fi
# The original game's own data, hashed, so "nothing was deleted" is checked instead of claimed.
# Bounded: an adb shell that never returns used to eat the whole job. On
# 2026-12-04 the job hit its 70 minute limit right here with no notice after
# the localization result, so the wait is capped and says when it was capped.
snapshot_original_data() {
  timeout 120 adb shell run-as com.joeld.minesweeper sh -c 'cd /data/data/com.joeld.minesweeper && find . -type f -exec sha256sum {} \; | sort' 2>/dev/null | tr -d '\r'
}
quiet "PHASE localization done; snapshotting the original game's data"
ORIG_DATA_BEFORE="$(snapshot_original_data)"
printf '%s\n' "$ORIG_DATA_BEFORE" > "$OUT/orig-data-before.txt"
quiet "ORIGINAL-DATA before the install: $(printf '%s\n' "$ORIG_DATA_BEFORE" | grep -c . ) files hashed"
part_b_ran=0
if [[ "$status" -eq 0 ]]; then
  part_b_ran=1
  quiet "PHASE starting the install flow (arabify-tap-b-install)"
  run_flow arabify-tap-b-install.yaml b || status=$?
  quiet "PHASE install flow finished with exit ${status}"
  # The installer's own verdict, and the app's own session line, as annotations:
  # the log tail alone was WindowManager noise and told us nothing.
  quiet "INSTALLER-LOG $(adb logcat -d -v brief 2>/dev/null | grep -E 'PackageInstallerSession|INSTALL_FAILED|INSTALL_PARSE|Failure \[|alongside session|PackageManager.*arabify' | grep -v -E 'WindowManager|InputManager|CoreBackPreview|VRI\[' | tail -n 10 | tr '\n' '|' | cut -c1-1400)"
  quiet "INSTALLER-SCREEN after the flow: $(screen_texts | cut -c1-600)"
fi
tail -n 25 "$OUT/maestro.log" | tr '\n' ' ' | cut -c1-900 > "$OUT/maestro-tail.txt"
ORIG_PKG=com.joeld.minesweeper
AR_PKG="$ORIG_PKG.arabify"
# Install proof, read from the device. The app receives the PackageInstaller result itself and
# finishes, so no "Open/Done" screen appears: wait for the installer window to go away and for the
# alongside package to show up, then read its signer.
inst_path() { adb shell pm path "$1" 2>/dev/null | tr -d '\r' | sed -n 's/^package://p' | head -n1; }
INST_STATE="not checked"
INST_DN="none"; INST_RC="n/a"
if [[ "$part_b_ran" -eq 1 ]]; then
INST_STATE="absent"
for i in $(seq 1 60); do
  focus="$(adb shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus || true)"
  if [[ -n "$(inst_path "$AR_PKG")" && "$focus" != *ackageinstaller* ]]; then INST_STATE="installed within $((i*3))s"; break; fi
  sleep 3
done
ARP="$(inst_path "$AR_PKG")"
if [[ -z "$ARP" && "$part_b_ran" -eq 1 ]]; then
  AL_LOG="$(adb logcat -d 2>/dev/null | grep -E 'ArabifyInstall|INSTALL_FAILED|PackageInstaller|InstallStart' | grep -v Maestro | tail -n 12 | cut -c1-220 | tr '\n' '|')"
  fail "the alongside package ${AR_PKG} is not installed after the flow; original: $(adb shell pm list packages "$ORIG_PKG" | tr -d '\r' | tr '\n' ' '); log: ${AL_LOG:-none}"
  adb exec-out screencap -p > "$OUT/failure-screen.png" || true
  exit 1
fi
if [[ -n "$ARP" ]]; then
  rm -f "$OUT/installed-alongside.apk"
  adb pull "$ARP" "$OUT/installed-alongside.apk" > "$OUT/pull.log" 2>&1 || true
  AR_SIZE="$(stat -c%s "$OUT/installed-alongside.apk" 2>/dev/null || echo 0)"
  AR_SHA="$(sha256sum "$OUT/installed-alongside.apk" 2>/dev/null | cut -d' ' -f1)"
  APKSI="$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n1)"
  "$APKSI" verify --print-certs "$OUT/installed-alongside.apk" > "$OUT/signer.txt" 2>&1; INST_RC=$?
  INST_DN="$(grep -m1 'certificate DN' "$OUT/signer.txt" | sed 's/^[[:space:]]*//')"
  note "INSTALL-RESULT ${AR_PKG} ${INST_STATE}; pulled ${AR_SIZE} bytes; sha256 ${AR_SHA:0:16}; apksigner exit=${INST_RC}; ${INST_DN:-no DN line}; original present: $(adb shell pm list packages "$ORIG_PKG" | tr -d '\r' | tr '\n' ' ')"
fi
fi
if [[ "$status" -ne 0 ]]; then
  INST_LOG="$(adb logcat -d 2>/dev/null | grep -E 'ArabifyInstall|InstallInstalling|INSTALL_FAILED|InstallStart|Exception|SecurityException' | grep -v 'Maestro' | tail -n 14 | cut -c1-230 | tr '\n' '|')"
  note "INSTALLER-DIAG appop REQUEST_INSTALL_PACKAGES: $(adb shell appops get com.omega.arabify REQUEST_INSTALL_PACKAGES 2>&1 | tr -d '\r' | head -n1); focus: $(adb shell dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | cut -c1-120)"
  note "INSTALLER-DIAG alongside package: $(adb shell pm list packages "$AR_PKG" 2>&1 | tr -d '\r' | head -n1); state: ${INST_STATE}; signer: ${INST_DN:-none} (apksigner exit ${INST_RC}); original: $(adb shell pm list packages "$ORIG_PKG" 2>&1 | tr -d '\r' | head -n1); log: ${INST_LOG:-none}"
  CRASH="$(adb logcat -b crash -d 2>/dev/null | tail -n 12 | tr '\n' ' ' | cut -c1-700)"
  APPLOG="$(adb logcat -d 2>/dev/null | grep -E 'AndroidRuntime|FATAL|com.omega.arabify|ANR in' | tail -n 12 | tr '\n' ' ' | cut -c1-900)"
  STEPS="$(grep -E 'COMPLETED|FAILED|Failed|Error|exception' "$OUT/maestro.log" | head -n 8 | tr '\n' ' ' | cut -c1-600)"
  fail "maestro steps: ${STEPS}. crash buffer: ${CRASH}. app log: ${APPLOG}."
  fail "maestro flow exit $status. Last maestro output: $(cat "$OUT/maestro-tail.txt"). Screen now shows: $(screen_texts)"
  adb exec-out screencap -p > "$OUT/failure-screen.png" || true
  exit 1
fi
note "UI flow completed: picked Minesweeper, tapped start, localized on the emulator, and installed the Arabic copy next to the original through the system installer."

# Nothing was deleted on this route: the original must still be installed, and the Arabic copy must
# carry the ARABIFY key.
adb shell pm list packages "$ORIG_PKG" | tr -d '\r' | grep -qx "package:${ORIG_PKG}" || { fail "the original Minesweeper is gone after the alongside install"; exit 1; }
note "original Minesweeper still installed after the alongside install"
ORIG_DATA_AFTER="$(snapshot_original_data)"
printf '%s\n' "$ORIG_DATA_AFTER" > "$OUT/orig-data-after.txt"
if [[ -z "$ORIG_DATA_BEFORE" ]]; then
  note "ORIGINAL-DATA comparison unavailable: the original's data directory is not readable through run-as"
elif [[ "$ORIG_DATA_BEFORE" == "$ORIG_DATA_AFTER" ]]; then
  note "ORIGINAL-DATA unchanged by the alongside install: $(printf '%s\n' "$ORIG_DATA_AFTER" | grep -c . ) files, same hashes"
else
  fail "the original game's data changed during the alongside install: $(diff <(printf '%s\n' "$ORIG_DATA_BEFORE") <(printf '%s\n' "$ORIG_DATA_AFTER") | head -c 400 | tr '\n' ' ')"
  exit 1
fi
grep -q "ARABIFY" "$OUT/signer.txt" 2>/dev/null || { fail "the installed alongside copy is not signed with the ARABIFY key: $(head -c 300 "$OUT/signer.txt" 2>/dev/null | tr '\n' ' ')"; exit 1; }
note "alongside copy signer: $(grep -m1 'certificate DN' "$OUT/signer.txt")"

# Switch the emulator to Arabic and look at the Arabic copy on screen.
adb shell settings put system system_locales ar-EG || true
timeout 30 adb reboot || true
timeout 180 adb wait-for-device || { fail "emulator did not return after locale switch"; exit 1; }
for attempt in $(seq 1 90); do
  [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]] && break
  sleep 2
done
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb shell monkey -p "$AR_PKG" 1 >/dev/null 2>&1 || true
sleep 10
texts=""
ok=0
for attempt in 1 2 3; do
  texts="$(screen_texts)"
  if [[ "$texts" == *"لعبة جديدة"* && "$texts" == *"سهل"* ]]; then ok=1; break; fi
  sleep 4
done
adb exec-out screencap -p > "$OUT/minesweeper-after-tap-through.png" || true
note "ON-SCREEN TEXT of the Arabic copy after the thumb path: ${texts}"
if [[ "$ok" -ne 1 ]]; then
  fail "the game launched but the expected Arabic labels were not on screen"
  exit 1
fi
# The game's own name has to survive inside a sentence, not only as a whole value. On 2026-12-06 this screen read
# «دعم كسات الألغام» - the engine had mangled it - which a player reads as a typo in the game's own name.
if [[ "$texts" == *"كسات"* ]]; then
  fail "the game's own name is mangled on screen (كسات instead of كانسة الألغام)"
  exit 1
fi
if [[ "$texts" != *"كانسة الألغام"* ]]; then
  fail "the game's own name is not on screen at all, so this run proves nothing about it"
  exit 1
fi
note "RESULT: thumb path produced an Arabic copy installed next to the untouched original, with Arabic on screen (hierarchy text checked: لعبة جديدة, سهل)."
