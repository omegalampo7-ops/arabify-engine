#!/usr/bin/env bash
# Second Mindustry pass: same locale-slot pipeline, but the instrumented test
# translates every string through the production OfflineArabicTranslator
# (ML Kit English-Arabic model) instead of the deterministic pseudo stand-in.
# Produces a real-translation screenshot for human review of label quality.
# Runs in the same emulator session as run-mindustry-slot.sh: the emulator is
# already booted and switched to ar-EG.
set -uo pipefail
cd "$GITHUB_WORKSPACE"

note_failure() {
  local message="$1"
  message="${message//'%'/'%25'}"
  message="${message//$'\n'/'%0A'}"
  message="${message//$'\r'/'%0D'}"
  echo "::error::${message}"
}

# Keep screenshots inside the workflow artifact. Never upload screenshot bytes
# to third-party hosts or embed them in public log annotations.
retain_shot() {
  local file="$1" label="$2"
  if [[ ! -s "$file" ]]; then
    echo "::notice::SCREENSHOT ${label}: no file captured"
    return 0
  fi
  echo "::notice::SCREENSHOT ${label}: retained only in GitHub Actions artifact (${file})"
}

mkdir -p build/test-game/localized/real

# Standalone-capable: install the pinned game APK (no-op if already installed).
adb install build/test-game/mindustry.apk || { note_failure "adb install of pinned Mindustry APK failed"; exit 1; }

# Clear stale published evidence: on a reused AVD the MediaStore renames a
# duplicate display name on disk, so an unprefixed adb pull would fetch the
# PREVIOUS run's report (observed: identical stale skipReasons across runs).
adb shell rm -rf /sdcard/Download/ARABIFY >/dev/null 2>&1 || true

# The emulator should already be in ar-EG from the pseudo pass; if not (for
# example when this script runs alone), switch and reboot exactly once.
LOCALE_NOW="$(adb shell settings get system system_locales | tr -d '\r')"
if [[ "$LOCALE_NOW" != "ar-EG" ]]; then
  adb shell settings put system system_locales ar-EG || { note_failure "failed to switch emulator system locale to ar-EG"; exit 1; }
  timeout 30 adb reboot || { note_failure "adb reboot after locale switch failed"; exit 1; }
  timeout 180 adb wait-for-device || { note_failure "emulator did not return after Arabic locale reboot"; exit 1; }
  for attempt in $(seq 1 90); do
    BOOTED="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')"
    [[ "$BOOTED" == "1" ]] && break
    sleep 2
  done
fi

# Environment preflight: the model has to be on the device AND able to infer
# before anything is measured against a translation threshold. A model that is
# present but falls back to the bundled engine used to read as "too few strings
# translated", which looks like a translation regression; this states it first.
if ! gradle connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.omega.arabify.MlKitModelReadinessInstrumentedTest \
  --stacktrace; then
  readiness_details=$(python3 - <<'PYX'
import glob
import xml.etree.ElementTree as ET

messages = []
for path in sorted(glob.glob('app/build/outputs/androidTest-results/connected/**/*.xml', recursive=True)):
    try:
        root = ET.parse(path).getroot()
    except Exception:
        continue
    for testcase in root.iter('testcase'):
        for failure in list(testcase.iter('failure')) + list(testcase.iter('error')):
            text = ((failure.get('message') or '') + ' ' + (failure.text or '')).strip()
            messages.append(f"{testcase.get('classname')}.{testcase.get('name')}: {text[:900]}")
print(' || '.join(messages)[:1500] or 'no failure details found in connected test result XML')
PYX
)
  readiness_details="${readiness_details//'%'/'%25'}"
  readiness_details="${readiness_details//$'\n'/' '}"
  note_failure "ML_KIT_ENVIRONMENT preflight failed before the real-translation test: ${readiness_details}"
  exit 1
fi

# Real-translation pass of the same instrumented test.
gradle connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.omega.arabify.MindustryLocaleSlotInstrumentedTest \
  -Pandroid.testInstrumentationRunnerArguments.translationMode=real \
  --stacktrace
test_status=$?
if [[ "$test_status" -ne 0 ]]; then
  details=$(python3 - <<'PYX'
import glob
import xml.etree.ElementTree as ET

messages = []
for path in sorted(glob.glob('app/build/outputs/androidTest-results/connected/**/*.xml', recursive=True)):
    try:
        root = ET.parse(path).getroot()
    except Exception:
        continue
    for testcase in root.iter('testcase'):
        failures = list(testcase.iter('failure')) + list(testcase.iter('error'))
        for failure in failures:
            text = ((failure.get('message') or '') + ' ' + (failure.text or '')).strip()
            messages.append(f"{testcase.get('classname')}.{testcase.get('name')}: {text[:600]}")
output = ' || '.join(messages)[:1800] or 'no failure details found in connected test result XML'
print(output.replace('%', '%25').replace('\n', ' ').replace('\r', ' '))
PYX
)
  # The label is derived from the failure itself. It used to say "ML Kit model download or translation unavailable"
  # for every non-zero exit, which sent four investigations after the model when the real error was an assertion
  # about the font. A failure label that guesses is worse than no label.
  if [[ "$details" == *"AssertionError"* ]]; then
    reason="assertion failed in the instrumented test"
  elif [[ "$details" == *"ML Kit"* || "$details" == *"model"* || "$details" == *"MlKit"* ]]; then
    reason="ML Kit model unavailable on this emulator"
  elif [[ "$details" == *"0 tests"* || "$details" == *"No tests found"* ]]; then
    reason="the test did not run"
  else
    reason="instrumented test failed"
  fi
  note_failure "real-translation Mindustry test failed (exit $test_status): ${reason} :: ${details}"
  exit "$test_status"
fi

adb pull /sdcard/Download/ARABIFY/mindustry-arabic-real.apk build/test-game/localized/real/mindustry-arabic-real.apk || true
adb pull /sdcard/Download/ARABIFY/mindustry-report-real.txt build/test-game/localized/real/mindustry-report-real.txt || true
adb pull /sdcard/Download/ARABIFY/mindustry-roundtrip-real.txt build/test-game/localized/real/mindustry-roundtrip-real.txt || true
if [[ -s build/test-game/localized/real/mindustry-roundtrip-real.txt ]]; then
  echo "::notice::ROUNDTRIP-AUDIT $(head -2 build/test-game/localized/real/mindustry-roundtrip-real.txt | tr '\n' ' ')"
  tail -n +3 build/test-game/localized/real/mindustry-roundtrip-real.txt | head -5 | while IFS= read -r sample; do
    [[ -n "$sample" ]] && echo "::notice::ROUNDTRIP-FLAGGED ${sample:0:250}"
  done
fi

GENERATED_APK="build/test-game/localized/real/mindustry-arabic-real.apk"
if [[ ! -s "$GENERATED_APK" ]]; then
  note_failure "real-translation Mindustry APK was not exported"
  [[ -s "$last_ok_shot" ]] && retain_shot "$last_ok_shot" "mindustry-real-last-foreground-frame-tick-${last_ok_tick}"
  exit 1
fi

# Surface translated menu labels as ONE concise annotation for quick review.
# Screenshot bytes and URLs stay out of logs; image evidence remains in the
# GitHub Actions artifact.
if [[ -s build/test-game/localized/real/mindustry-report-real.txt ]]; then
  python3 - <<'PYANN'
from pathlib import Path

lines = Path("build/test-game/localized/real/mindustry-report-real.txt").read_text(encoding="utf-8").splitlines()
counts = [l for l in lines if l.startswith(("translatedStrings=", "skippedStrings=", "skipReasons=", "repairedStrings=", "repairReasons=", "qualitySummary="))]
try:
    start = lines.index("menuTranslations:") + 1
except ValueError:
    start = len(lines)
labels = [l for l in lines[start:] if l.strip()][:20]
encoded = "%0A".join(l.replace("%", "%25") for l in counts + ["---"] + labels)
print(f"::notice::TRANSLATIONS%0A{encoded}")
# Per-class token-gate rejections, five rejected strings verbatim, and the segmented-placeholder count on its own
# line: a placeholder split across a segment is either a real translation break or a false reject, and the count
# alone cannot say which, so the samples go out with it.
def kv(prefix):
    out = []
    for l in lines:
        if l.startswith(prefix):
            for part in l[len(prefix):].split(","):
                part = part.strip()
                if part:
                    out.append(part)
    return out
token = [c for c in kv("skipReasons=") if c.startswith("token:")]
seg = [c for c in kv("repairReasons=") if c.startswith("segmented_placeholders:")]
samples = []
try:
    start = lines.index("tokenRejectSamples:") + 1
except ValueError:
    start = len(lines)
for l in lines[start:start + 5]:
    if l.strip():
        samples.append(l.strip()[:250].replace("%", "%25"))
wraps = [l for l in lines if l.startswith(("bracketSyntax=", "bracketSyntaxUndeclared=", "wrapModes="))]
zero_samples = []
try:
    zs = lines.index("zeroRouteSamples:") + 1
except ValueError:
    zs = len(lines)
for l in lines[zs:]:
    if not l.strip() or l.endswith(":") or "=" in l.split(" ")[0]:
        break
    zero_samples.append(l.strip()[:250].replace("%", "%25"))
body = ["zeroRoutes=" + (", ".join([c for c in kv("repairReasons=") if c.startswith("zero_")]) or "none (this bundle has no plural entries)"),
        "tokenRejectByClass=" + (", ".join(token) if token else "none"),
        "segmentedPlaceholders=" + (seg[0].split(":")[-1] if seg else "0")] + wraps + ["---"] + zero_samples + ["---"] + samples
print("::notice::TOKEN-GATE%0A" + "%0A".join(body))
# Quality review samples and the repeated-word diagnostic, one warning each (annotation cap is 10).
def section(name):
    if name not in lines:
        return []
    out = []
    for l in lines[lines.index(name) + 1:]:
        if not l.strip() or l.endswith(":") or "=" in l.split(" ")[0]:
            break
        out.append(l)
    return out
for l in section("qualitySamples:")[:0]:
    print("::warning::QUALITY-FLAG " + l.replace("%", "%25").replace("\r", " "))
for name, tag, n in (("flagSamplesGlossary:", "FLAG-GLOSSARY", 12), ("flagSamplesLeftover:", "FLAG-LEFTOVER", 10), ("skipSamples:", "SKIPPED", 12)):
    rows = section(name)[:n]
    if rows:
        print(f"::warning::{tag}%0A" + "%0A".join(r.replace("%", "%25").replace("\r", " ") for r in rows))
for l in section("repeatedTokenInMtOutput:")[:2]:
    print("::warning::MT-REPEAT " + l.replace("%", "%25").replace("\r", " "))
PYANN
fi

APKSIGNER="$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n1)"
if [[ ! -x "$APKSIGNER" ]] || ! "$APKSIGNER" verify --verbose "$GENERATED_APK"; then
  note_failure "apksigner verification failed for the real-translation Mindustry APK"
  exit 1
fi

adb uninstall io.anuke.mindustry || true
adb install "$GENERATED_APK" || { note_failure "install of real-translation Mindustry APK failed"; exit 1; }

LAUNCH_COMPONENT="io.anuke.mindustry/mindustry.android.AndroidLauncher"
adb shell cmd package compile -m speed -f io.anuke.mindustry > build/test-game/localized/real/dexopt.txt 2>&1 || true
sleep 5
adb shell settings put secure immersive_mode_confirmations confirmed >/dev/null 2>&1 || true
adb shell settings put global policy_control immersive.confirmations=confirmed >/dev/null 2>&1 || true

launch_ok=0
for attempt in 1 2 3; do
  adb shell am force-stop io.anuke.mindustry >/dev/null 2>&1 || true
  adb shell am start -W -n "$LAUNCH_COMPONENT" > build/test-game/localized/real/launch-attempt-"$attempt".txt 2>&1 || true
  for wait_attempt in $(seq 1 30); do
    game_pid="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
    foreground="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
    if [[ -n "$game_pid" && "$foreground" == *"io.anuke.mindustry"* ]]; then
      launch_ok=1
      break
    fi
    sleep 2
  done
  [[ "$launch_ok" -eq 1 ]] && break
  sleep 3
done
if [[ "$launch_ok" -eq 0 ]]; then
  note_failure "real-translation Mindustry did not stay in the foreground"
  exit 1
fi

adb shell svc power stayon true >/dev/null 2>&1 || true
adb shell settings put system screen_off_timeout 1800000 >/dev/null 2>&1 || true
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
last_ok_shot="build/test-game/localized/real/mindustry-real-last-foreground.png"
last_ok_tick=0
for tick in $(seq 1 12); do
  sleep 5
  fg_now="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
  if [[ "$fg_now" == *"io.anuke.mindustry"* ]]; then
    adb exec-out screencap -p > "$last_ok_shot.tmp" 2>/dev/null && [[ -s "$last_ok_shot.tmp" ]] && mv "$last_ok_shot.tmp" "$last_ok_shot" && last_ok_tick=$tick
  else
    echo "game left foreground at tick $tick" > build/test-game/localized/real/game-exit-tick.txt
    break
  fi
done
foreground="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
game_pid="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
if [[ -z "$game_pid" || "$foreground" != *"io.anuke.mindustry"* ]]; then
  note_failure "real-translation Mindustry left the foreground before screenshot capture"
  exit 1
fi
adb exec-out screencap -p > build/test-game/localized/real/mindustry-real-translation-screen.png
if [[ ! -s build/test-game/localized/real/mindustry-real-translation-screen.png ]]; then
  note_failure "real-translation Mindustry screenshot missing or empty"
  exit 1
fi
final_foreground="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
final_pid="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
if [[ -z "$final_pid" || "$final_foreground" != *"io.anuke.mindustry"* ]]; then
  note_failure "Mindustry exited during real-translation screenshot capture; refusing to publish"
  exit 1
fi
retain_shot build/test-game/localized/real/mindustry-real-translation-screen.png "mindustry-real-translation-screen"

# In-game screen tour: the main menu alone does not prove in-game Arabic
# (Omega, 2026-11-24: "all of this only translates the main menu?"). Visit
# real screens and capture each one for human review. Tap coordinates are
# measured on the fixed pixel_5 (1080x2340) menu layout.
tour_status=0
snap_screen() {
  local name="$1"
  adb exec-out screencap -p > "build/test-game/localized/real/mindustry-tour-${name}.png" || true
  if [[ ! -s "build/test-game/localized/real/mindustry-tour-${name}.png" ]]; then
    note_failure "in-game tour screenshot missing: ${name}"
    tour_status=1
    return 1
  fi
  retain_shot "build/test-game/localized/real/mindustry-tour-${name}.png" "mindustry-tour-${name}"
  OCR_FRAMES=2 OCR_INTERVAL=3 bash .github/scripts/ocr-annotate.sh "build/test-game/localized/real/mindustry-tour-${name}.png" "mindustry-tour-${name}" || true
  return 0
}

mindustry_foreground() {
  adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r'
}

collect_crash_evidence() {
  # Native deaths (swiftshader GL kills) bypass the Java crash path; sweep the
  # main logcat buffer and the tombstone dir so the annotation can tell an
  # environment GPU kill from a real defect in the localized build.
  local pid_state crash_tail native_tail tombstones
  pid_state="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
  crash_tail=$(adb logcat -d -b crash -v time 2>/dev/null | tail -12 | cut -c1-180 | tr '\n' '|' | cut -c1-1200)
  native_tail=$(adb logcat -d -v time 2>/dev/null | grep -iE 'Fatal signal|tombstone|DEBUG' | tail -10 | cut -c1-180 | tr '\n' '|' | cut -c1-1200)
  tombstones=$(adb shell 'ls -t /data/tombstones/ 2>/dev/null | head -3' 2>/dev/null | tr -d '\r' | tr '\n' ',')
  echo "pid=${pid_state:-dead} tombstones=${tombstones:-none} crash=${crash_tail:-none} native=${native_tail:-none}"
}

tour_step() {
  local name="$1" wait_s="$2" tap_x="$3" tap_y="$4"
  adb shell input tap "$tap_x" "$tap_y" || true
  sleep "$wait_s"
  local fg
  fg="$(mindustry_foreground)"
  if [[ "$fg" == *"io.anuke.mindustry"* ]]; then
    snap_screen "$name" || true
    return
  fi
  # Evidence first, before touching anything: capture what IS on screen
  # (crash dialog? launcher?) plus crash/tombstone state.
  adb exec-out screencap -p > "build/test-game/localized/real/mindustry-tour-${name}-FAILSTATE.png" 2>/dev/null || true
  [[ -s "build/test-game/localized/real/mindustry-tour-${name}-FAILSTATE.png" ]] && retain_shot "build/test-game/localized/real/mindustry-tour-${name}-FAILSTATE.png" "mindustry-tour-${name}-FAILSTATE"
  local evidence
  evidence="$(collect_crash_evidence)"
  if [[ "$evidence" == *"Fatal signal"* ]]; then
    note_failure "Mindustry CRASHED (native) during the in-game tour before ${name}; refusing to mask a possible real defect :: $evidence"
    tour_status=1
    return
  fi
  # No crash trace: swiftshader can silently kill or background the game on
  # GPU-heavy screens (the 3D campaign planet). Relaunch once, re-navigate
  # from the freshly loaded main menu, and label the retry capture honestly.
  adb shell monkey -p io.anuke.mindustry -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
  sleep 25
  adb shell input tap "$tap_x" "$tap_y" || true
  sleep "$wait_s"
  fg="$(mindustry_foreground)"
  if [[ "$fg" != *"io.anuke.mindustry"* ]]; then
    note_failure "Mindustry left the foreground during the in-game tour before ${name} even after one relaunch (foreground=${fg}) :: $evidence"
    tour_status=1
    return
  fi
  # A native backtrace (F/DEBUG), a tombstone or "Fatal signal" means the game probably crashed. Never call that "no crash".
  if [[ "$evidence" == *"F/DEBUG"* || "$evidence" == *"Fatal signal"* || "$evidence" != *"tombstones=none"* ]]; then
    echo "::warning::CRASH SUSPECTED before ${name}: native backtrace or tombstone present, cause UNCONFIRMED (could also predate this step); game was relaunched once and the capture is labeled after-relaunch :: ${evidence}"
  else
    echo "::warning::in-game tour needed one relaunch before ${name}; capture labeled after-relaunch; no native crash signal found in the crash buffer, logcat or tombstones (cause of the foreground loss unknown) :: ${evidence}"
  fi
  snap_screen "${name}-after-relaunch" || true
}

# Settings screen: right column, third tile row on the pixel_5 menu grid.
tour_step settings 6 670 1364
adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
sleep 3
# Campaign planet/sector screen: left column, first tile row. The 3D planet
# needs render time on swiftshader.
tour_step campaign-map 20 411 845
adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
sleep 3
# Custom game map list: left column, second tile row.
tour_step custom-game-maps 8 411 1105

[[ "$tour_status" -ne 0 ]] && exit "$tour_status"
exit 0
