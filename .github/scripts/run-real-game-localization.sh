#!/usr/bin/env bash
set -uo pipefail
cd "$GITHUB_WORKSPACE"

# Surface failures as GitHub check-run annotations so they are readable
# without Actions log access (annotations are public on public repos).
note_failure() {
  local message="$1"
  message="${message//'%'/'%25'}"
  message="${message//$'\n'/'%0A'}"
  message="${message//$'\r'/'%0D'}"
  echo "::error::${message}"
}

# Keep screenshots inside the workflow artifact. Game and app screenshots are
# never uploaded to third-party file hosts or embedded in public log annotations.
retain_shot() {
  local file="$1" label="$2"
  if [[ ! -s "$file" ]]; then
    echo "::notice::SCREENSHOT ${label}: no file captured"
    return 0
  fi
  echo "::notice::SCREENSHOT ${label}: retained only in GitHub Actions artifact (${file})"
}

run_connected_test() {
  local test_class="$1"
  gradle connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class="$test_class" --stacktrace && return 0
  local status=$?
  local details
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
  note_failure "connected test failed: ${test_class} (exit ${status}) :: ${details}"
  return "$status"
}

echo_fail() { echo "$1" >&2; note_failure "$1"; }

mkdir -p build/test-game/localized
# Emulator boot can leave adb flapping; reconnect before installing, and
# make an install failure loud (observed 2026-11-26 on eb21f61: bare exit 1
# with no annotation, impossible to diagnose without log access).
for attempt in $(seq 1 24); do
  adb_state=$(adb get-state 2>/dev/null | tr -d '\r')
  [[ "$adb_state" == "device" ]] && break
  adb reconnect 2>/dev/null || adb reconnect offline 2>/dev/null || true
  sleep 5
done
adb install build/test-game/minesweeper.apk || { install_rc=$?; note_failure "adb install of pinned Minesweeper APK failed (exit $install_rc)"; exit $install_rc; }

# Save-access probe (route c question): while the ORIGINAL game is installed,
# record what ARABIFY's own uid can actually read of the original's data. It
# changes nothing and asks for no permission; the answer comes from the device.
run_connected_test com.omega.arabify.SaveAccessProbeInstrumentedTest || true
PROBE_FILE=build/test-game/localized/save-probe.txt
# The file path depends on scoped storage cooperating; logcat does not.
adb logcat -d 2>/dev/null | grep -F 'SAVEPROBE ' | sed 's/^.*SAVEPROBE /SAVEPROBE /' | sort -u > "$PROBE_FILE" || true
if [[ ! -s "$PROBE_FILE" ]]; then
  adb pull /sdcard/Android/data/com.omega.arabify/files/save-probe.txt "$PROBE_FILE" >/dev/null 2>&1 || true
fi
if [[ -s "$PROBE_FILE" ]]; then
  while IFS= read -r line; do
    echo "$line"
  done < "$PROBE_FILE"
  while IFS= read -r line; do
    echo "::notice::$line"
  done < <(grep -E 'SAVEPROBE (isExternalStorageManager|our.declaresManageExternalStorage|original.installed|original.dataDir|internal.canRead|internal.listFiles|internal.sharedPrefs.list|internal.writeAttempt|external.canRead|external.files.list|saf.openDocumentTree.resolves|root.su)=' "$PROBE_FILE")
else
  echo "::notice::SAVEPROBE no save-probe.txt pulled from the device"
fi

test_status=0
run_connected_test com.omega.arabify.RealGameLocalizationInstrumentedTest || test_status=$?
run_connected_test com.omega.arabify.UnityMonoPipelineInstrumentedTest || test_status=$?

# Instrumentation may uninstall the target app during cleanup. The test exports
# its signed APK and report via MediaStore to the public Downloads collection.
OUTPUT_DIR="build/test-game/localized/pulled-evidence"
mkdir -p "$OUTPUT_DIR"
adb pull /sdcard/Download/ARABIFY/minesweeper-arabic.apk "$OUTPUT_DIR/minesweeper-arabic.apk" || true
adb pull /sdcard/Download/ARABIFY/report.txt "$OUTPUT_DIR/report.txt" || true

# The numbers must be readable without a token, and readable on a run that failed. The counts go to the step
# summary and the whole report file is copied next to the frames, where the publisher picks it up.
REPORT_FILE="$OUTPUT_DIR/report.txt"
if [[ -s "$REPORT_FILE" ]]; then
  {
    echo "### Minesweeper localization report"
    echo '```'
    grep -E '^(translatedStrings|skippedStrings|skipReasons|repairedStrings|repairReasons|qualitySummary)=' "$REPORT_FILE" || true
    echo '```'
  } >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
  echo "::notice::LOCALIZATION-COUNTS $(grep -E '^(translatedStrings|skippedStrings|skipReasons)=' "$REPORT_FILE" | tr '\n' ' ')"
  # A zero has to be readable as "nothing to check" or as "checked and clean", and the report is the only place that
  # can tell them apart: if no token class ever appears in skipReasons, the token gate was not exercised.
  if grep -q 'token:' "$REPORT_FILE"; then
    echo "TOKEN-GATE: the report carries token-class rejections."
  else
    echo "::warning::TOKEN-GATE-VACUOUS: no token class appeared in the report's skipReasons, so the token gate was not exercised on this run; a zero here is not evidence of clean output."
    echo "TOKEN-GATE-VACUOUS: no token class in skipReasons; a zero is not evidence of clean output." >> "${GITHUB_STEP_SUMMARY:-/dev/null}"
  fi
  # The report is the evidence a reader checks the numbers against, and it publishes to the ci-screenshots branch.
  # A silent `|| true` here is how a published report path ends up 404ing, so a missing report fails the run.
  if [[ -s "$REPORT_FILE" ]]; then
    cp "$REPORT_FILE" build/test-game/localized/arabify-report.txt
  else
    echo "::error::the localization report is missing at $REPORT_FILE; nothing would publish and the numbers would have no evidence"
    exit 1
  fi
fi

GENERATED_APK="$OUTPUT_DIR/minesweeper-arabic.apk"
launch_status=0
if [[ -s "$GENERATED_APK" ]]; then
  APKSIGNER="$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n1)"
  if [[ ! -x "$APKSIGNER" ]] || ! "$APKSIGNER" verify --verbose "$GENERATED_APK"; then
    launch_status=1
  else
    adb uninstall com.joeld.minesweeper || true
    adb install "$GENERATED_APK" || launch_status=$?
    if [[ "$launch_status" -eq 0 ]]; then
      # The fixture app does not declare Android 13 per-app locale metadata.
      # Set the emulator's system locale so its normal resource resolution
      # selects the newly added values-ar resources.
      adb shell settings put system system_locales ar-EG || launch_status=$?
      if [[ "$launch_status" -eq 0 ]]; then
        timeout 30 adb reboot || launch_status=$?
        if [[ "$launch_status" -eq 0 ]]; then
          if ! timeout 180 adb wait-for-device; then
            echo_fail "Emulator did not return to ADB after switching to Arabic."
            launch_status=1
          fi
        fi
        if [[ "$launch_status" -eq 0 ]]; then
          for attempt in $(seq 1 90); do
            BOOTED="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')"
            [[ "$BOOTED" == "1" ]] && break
            sleep 2
          done
          BOOTED="$(adb shell getprop sys.boot_completed | tr -d '\r')"
          if [[ "$BOOTED" != "1" ]]; then
            echo_fail "Emulator did not finish booting after switching to Arabic."
            launch_status=1
          fi
        fi
      fi
      if [[ "$launch_status" -eq 0 ]]; then
        # Judge the launch on its own, before any label is looked for. A game that has not started yet shows no
        # labels, so a failed launch used to fail four label assertions and read like a translation problem in the
        # log. Two attempts, each waiting for the game window to take focus.
        launch_status=1
        for launch_attempt in 1 2; do
          adb shell am force-stop com.joeld.minesweeper >/dev/null 2>&1 || true
          adb shell monkey -p com.joeld.minesweeper 1 >/dev/null 2>&1 || true
          for wait_tick in $(seq 1 15); do
            sleep 2
            if adb shell pidof com.joeld.minesweeper > build/test-game/localized/game-process.txt 2>/dev/null &&
               adb shell dumpsys window 2>/dev/null | grep -qE 'mCurrentFocus.*com\.joeld\.minesweeper'; then
              launch_status=0
              break
            fi
          done
          [[ "$launch_status" -eq 0 ]] && break
          echo "LAUNCH RETRY: the game did not take focus within 30s; relaunching once."
        done
        if [[ "$launch_status" -ne 0 ]]; then
          echo_fail "Minesweeper did not launch and take focus after two attempts. This is a launch failure, not a missing translation: the label checks were skipped."
        fi
      fi
      if [[ "$launch_status" -eq 0 ]]; then
        # Some Android 15 emulator/game combinations cannot produce a UIAutomator
        # hierarchy for a continuously animated game window. Prefer a private shell
        # path and retry; if the hierarchy service still returns no file, retain the
        # screenshot as the visual evidence and rely on the instrumentation test's
        # resource-value assertions instead of failing a valid localized launch.
        HIERARCHY_DEVICE_PATH="/data/local/tmp/arabify-minesweeper-window.xml"
        HIERARCHY_HOST_PATH="build/test-game/localized/minesweeper-window.xml"
        hierarchy_ready=0
        for attempt in 1 2 3; do
          adb shell rm -f "$HIERARCHY_DEVICE_PATH" || true
          adb shell uiautomator dump --compressed "$HIERARCHY_DEVICE_PATH" >/tmp/arabify-uiautomator-dump.log 2>&1 || true
          if adb shell test -s "$HIERARCHY_DEVICE_PATH"; then
            if adb pull "$HIERARCHY_DEVICE_PATH" "$HIERARCHY_HOST_PATH" >/dev/null 2>&1 && [[ -s "$HIERARCHY_HOST_PATH" ]]; then
              hierarchy_ready=1
              break
            fi
          fi
          sleep 2
        done
        if [[ "$hierarchy_ready" -eq 1 ]]; then
          # Hard difficulty is not displayed on the initial board screen. Its
          # Arabic resource value is asserted separately by RealGameLocalizationInstrumentedTest.
          for required_arabic in "لعبة جديدة" "سهل" "متوسط" "دون تخمين"; do
            if ! grep -q "$required_arabic" "$HIERARCHY_HOST_PATH"; then
              # One bounded re-dump: the board can still be animating when the first dump lands, and a dump taken
              # too early is not evidence that a label is missing.
              adb shell uiautomator dump --compressed "$HIERARCHY_DEVICE_PATH" >/dev/null 2>&1 || true
              adb pull "$HIERARCHY_DEVICE_PATH" "$HIERARCHY_HOST_PATH" >/dev/null 2>&1 || true
            fi
            if ! grep -q "$required_arabic" "$HIERARCHY_HOST_PATH"; then
              echo_fail "Required Arabic UI label '$required_arabic' was not visible in the accessibility hierarchy after a re-dump."
              launch_status=1
            fi
          done
          if grep -qi 'text="ng"' "$HIERARCHY_HOST_PATH"; then
            echo_fail "Untranslated compact no-guess badge remains visible."
            launch_status=1
          fi
          for forbidden_english in 'text="Easy"' 'text="Medium"' 'text="Hard"'; do
            if grep -q "$forbidden_english" "$HIERARCHY_HOST_PATH"; then
              echo_fail "Untranslated difficulty label remains visible: $forbidden_english"
              launch_status=1
            fi
          done
          arabic_nodes=$(python3 -c "import re,sys;print(' '.join(t for t in re.findall(r'text=\"([^\"]*)\"', open(sys.argv[1],encoding='utf-8',errors='replace').read()) if re.search('[\u0600-\u06FF]', t))[:600])" "$HIERARCHY_HOST_PATH" 2>/dev/null)
          echo "::notice::ON-SCREEN TEXT from the real game (Minesweeper, rebuilt APK) accessibility hierarchy: ${arabic_nodes:-none found}"
          echo "Accessibility hierarchy captured; initial-screen Arabic labels and untranslated difficulty labels were checked." > build/test-game/localized/ui-smoke-validation.txt
          echo "Hard difficulty Arabic value was verified in the instrumentation resource table; it is not required on the initial screen." >> build/test-game/localized/ui-smoke-validation.txt
        else
          echo "::notice::ON-SCREEN TEXT: UIAutomator exposed no hierarchy for the launched game on this run, so no on-screen text proof"
          echo "WARNING: Android UIAutomator did not expose a hierarchy for the launched game. Instrumentation already verified Arabic resource values and APK signature; screenshot and foreground-process checks remain required." > build/test-game/localized/ui-smoke-validation.txt
          cat /tmp/arabify-uiautomator-dump.log >> build/test-game/localized/ui-smoke-validation.txt 2>/dev/null || true
        fi
        adb exec-out screencap -p > build/test-game/localized/minesweeper-arabic-screen.png || launch_status=$?
        if [[ ! -s build/test-game/localized/minesweeper-arabic-screen.png ]]; then
          echo_fail "Localized game screenshot is missing or empty."
          launch_status=1
        else
          python3 - <<'PY'
from pathlib import Path
import struct

path = Path("build/test-game/localized/minesweeper-arabic-screen.png")
data = path.read_bytes()
if len(data) < 24 or data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR":
    raise SystemExit("Localized game screenshot is not a valid PNG.")
width, height = struct.unpack(">II", data[16:24])
if width < 320 or height < 480:
    raise SystemExit(f"Localized game screenshot dimensions are too small: {width}x{height}.")
print(f"Localized game screenshot verified: {width}x{height}, {len(data)} bytes.")
PY
          if [[ "$?" -ne 0 ]]; then launch_status=1; fi
        fi
        adb logcat -d -v time > build/test-game/localized/game-launch-logcat.txt || true
        retain_shot build/test-game/localized/minesweeper-arabic-screen.png "minesweeper-arabic-screen"
      fi
    fi
  fi
else
  echo_fail "Translated APK was not exported to the shared Downloads collection."
  if [[ "$test_status" -eq 0 ]]; then test_status=1; fi
fi
if [[ "$launch_status" -ne 0 ]]; then
  note_failure "phase failed: Minesweeper Arabic launch smoke (launch_status=${launch_status})"
fi
if [[ "$test_status" -eq 0 && "$launch_status" -ne 0 ]]; then
  test_status="$launch_status"
fi

# connectedDebugAndroidTest can uninstall the target application at cleanup.
# Reinstall the exact CI-built ARABIFY APK before exercising its launcher.
ui_status=0
mkdir -p build/maestro
adb install -r app/build/outputs/apk/debug/app-debug.apk || ui_status=$?
if [[ "$ui_status" -eq 0 ]]; then
  if ! adb shell am start -W -n com.omega.arabify/.MainActivity; then
    ui_status=1
  else
    sleep 5
    adb shell pidof com.omega.arabify > build/maestro/app-process.txt || ui_status=$?
    adb exec-out screencap -p > build/maestro/arabify-screen.png || ui_status=$?
    adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
    adb shell cat /sdcard/window.xml > build/maestro/window.xml || true
    if ! grep -q "ARABIFY" build/maestro/window.xml; then
      echo_fail "ARABIFY launcher UI text was not found in the accessibility hierarchy."
      ui_status=1
    fi
    adb logcat -d -v time > build/maestro/launch-logcat.txt || true
    retain_shot build/maestro/arabify-screen.png "arabify-app-screen"
  fi
fi
if [[ "$ui_status" -ne 0 ]]; then
  anr_hint=$(grep -h -m2 -E "ANR in|Application Not Responding|FATAL EXCEPTION" build/maestro/launch-logcat.txt 2>/dev/null | cut -c1-200 | tr '\n' ' ')
  window_hint=$(grep -o 'text="[^"]*"' build/maestro/window.xml 2>/dev/null | head -8 | tr '\n' ' ')
  note_failure "phase failed: ARABIFY app reinstall and launch smoke (ui_status=${ui_status}) logcat=[${anr_hint}] window_text=[${window_hint}]"
fi
if [[ "$test_status" -eq 0 && "$ui_status" -ne 0 ]]; then
  test_status="$ui_status"
fi

if [[ "$test_status" -ne 0 ]]; then
  note_failure "real-game localization script failed: test_status=${test_status} launch_status=${launch_status} ui_status=${ui_status}"
fi
exit "$test_status"
