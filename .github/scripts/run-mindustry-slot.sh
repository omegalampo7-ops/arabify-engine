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

mkdir -p build/test-game/localized
# Wait for a stable adb device before anything else (observed 2026-11-26
# on d54f46b: step died at 4m42s of a usual 10m with NO annotation - adb
# never came up or hung before the first annotated command).
adb_ready=0
for attempt in $(seq 1 24); do
  adb_state=$(adb get-state 2>/dev/null | tr -d '\r')
  [[ "$adb_state" == "device" ]] && { adb_ready=1; break; }
  adb reconnect 2>/dev/null || adb reconnect offline 2>/dev/null || true
  sleep 5
done
if [[ "$adb_ready" -ne 1 ]]; then
  note_failure "emulator never became adb-ready before the Mindustry slot test (adb state: ${adb_state:-unknown})"
  exit 1
fi
adb install build/test-game/mindustry.apk || { install_rc=$?; note_failure "adb install of pinned Mindustry APK failed (exit $install_rc)"; exit $install_rc; }

test_status=0
run_connected_test com.omega.arabify.MindustryLocaleSlotInstrumentedTest || test_status=$?

OUTPUT_DIR="build/test-game/localized/pulled-evidence"
mkdir -p "$OUTPUT_DIR"
adb pull /sdcard/Download/ARABIFY/mindustry-arabic.apk "$OUTPUT_DIR/mindustry-arabic.apk" || true
adb pull /sdcard/Download/ARABIFY/mindustry-report.txt "$OUTPUT_DIR/mindustry-report.txt" || true

GENERATED_APK="$OUTPUT_DIR/mindustry-arabic.apk"
launch_status=0
if [[ -s "$GENERATED_APK" ]]; then
  APKSIGNER="$(find "$ANDROID_HOME/build-tools" -type f -name apksigner | sort -V | tail -n1)"
  if [[ ! -x "$APKSIGNER" ]] || ! "$APKSIGNER" verify --verbose "$GENERATED_APK"; then
    launch_status=1
    note_failure "apksigner verification failed for the generated localized Mindustry APK"
  else
    adb uninstall io.anuke.mindustry || true
    adb install "$GENERATED_APK" || { launch_status=$?; note_failure "install of generated localized Mindustry APK failed (exit $launch_status)"; }
    if [[ "$launch_status" -eq 0 ]]; then
      # Mindustry resolves the locale from the Android system locale through
      # libGDX; switch the emulator to Arabic so it selects bundle_ar.
      adb shell settings put system system_locales ar-EG || { launch_status=$?; note_failure "failed to switch emulator system locale to ar-EG (exit $launch_status)"; }
      if [[ "$launch_status" -eq 0 ]]; then
        timeout 30 adb reboot || { launch_status=$?; note_failure "adb reboot after locale switch failed or timed out"; }
        if [[ "$launch_status" -eq 0 ]]; then
          if ! timeout 180 adb wait-for-device; then
            echo "Emulator did not return to ADB after switching to Arabic." >&2
            note_failure "emulator did not return to ADB within 180s after the Arabic locale reboot"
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
            echo "Emulator did not finish booting after switching to Arabic." >&2
            note_failure "emulator did not finish booting after the Arabic locale reboot (sys.boot_completed != 1)"
            launch_status=1
          fi
        fi
      fi
      if [[ "$launch_status" -eq 0 ]]; then
        launch_ok=0
        # The pinned F-Droid manifest declares this exact exported MAIN/LAUNCHER
        # activity. monkey -p reported "No activities found" on API 35 even
        # though the APK installed, so launch the manifest component directly.
        LAUNCH_COMPONENT="io.anuke.mindustry/mindustry.android.AndroidLauncher"
        # Android shows a "Viewing full screen" confirmation over a fullscreen
        # game on first launch; it takes window focus and Mindustry stops. The
        # 11:29 failure frame proved it. Pre-confirm it before launching.
        # Hypothesis from the game's last_log + logcat: right before Mindustry
        # pauses and exits, Android logs "ApplicationInfo updating for
        # io.anuke.mindustry" (post-install dexopt refreshing the package),
        # and Mindustry quits on that. Finish the compile BEFORE launching.
        adb shell cmd package compile -m speed -f io.anuke.mindustry > build/test-game/localized/dexopt.txt 2>&1 || true
        sleep 5
        adb shell settings put secure immersive_mode_confirmations confirmed >/dev/null 2>&1 || true
        adb shell settings put global policy_control immersive.confirmations=confirmed >/dev/null 2>&1 || true
        # Fresh -no-snapshot boots can still show the keyguard; with it up,
        # am start leaves the game behind the lock screen and the launcher
        # stays top-resumed, which matches the intermittent tick-1 foreground
        # loss seen on loaded runners. Dismiss it explicitly.
        adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
        for attempt in 1 2 3; do
          adb shell am force-stop io.anuke.mindustry >/dev/null 2>&1 || true
          start_output="$(adb shell am start -W -n "$LAUNCH_COMPONENT" 2>&1 || true)"
          printf '%s\n' "$start_output" > build/test-game/localized/launch-attempt-"$attempt".txt
          for wait_attempt in $(seq 1 30); do
            game_pid="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
            foreground="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
            if [[ -n "$game_pid" && "$foreground" == *"io.anuke.mindustry"* ]]; then
              launch_ok=1
              printf 'pid=%s\nforeground=%s\n' "$game_pid" "$foreground" > build/test-game/localized/game-process.txt
              break
            fi
            sleep 2
          done
          [[ "$launch_ok" -eq 1 ]] && break
          sleep 3
        done
        if [[ "$launch_ok" -eq 0 ]]; then
          launch_status=1
          activity_dump="$(adb shell dumpsys package io.anuke.mindustry 2>/dev/null | grep -E -A2 -B2 'mindustry.android.AndroidLauncher|android.intent.action.MAIN|android.intent.category.LAUNCHER' | head -30 | tr '\n' ' ' | cut -c1-1200)"
          logcat_tail="$(adb logcat -d -t 700 2>/dev/null | grep -iE 'mindustry|AndroidRuntime|FATAL|libc|ActivityTaskManager' | tail -30 | tr '\n' ' ' | cut -c1-1200)"
          note_failure "Mindustry did not remain in the foreground after explicit activity launch; component=$LAUNCH_COMPONENT :: activities=$activity_dump :: logcat=$logcat_tail"
        else
          # A live process alone is insufficient: only capture evidence while
          # Android reports the game package as the resumed foreground app.
          # The first captured frame (8s) was Mindustry's asset-loading screen,
          # not the menu. Give the game time to reach its first interactive screen.
          # Keep the screen on (a screen timeout can destroy the activity; Mindustry
          # then calls System.exit(0)) and capture frames while the game is alive,
          # so a late exit still leaves genuine last-foreground evidence.
          adb shell svc power stayon true >/dev/null 2>&1 || true
          adb shell settings put system screen_off_timeout 1800000 >/dev/null 2>&1 || true
          adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
          last_ok_shot="build/test-game/localized/mindustry-last-foreground.png"
          tick_capture() {
            last_ok_tick=0
            for tick in $(seq 1 12); do
              sleep 5
              fg_now="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
              if [[ "$fg_now" == *"io.anuke.mindustry"* ]]; then
                adb exec-out screencap -p > "$last_ok_shot.tmp" 2>/dev/null && [[ -s "$last_ok_shot.tmp" ]] && mv "$last_ok_shot.tmp" "$last_ok_shot" && last_ok_tick=$tick
              else
                echo "game left foreground at tick $tick (~$((tick*5))s)" > build/test-game/localized/game-exit-tick.txt
                return 1
              fi
            done
            return 0
          }
          tick_capture || true
          foreground="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
          game_pid="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
          if [[ -z "$game_pid" || "$foreground" != *"io.anuke.mindustry"* ]]; then
            adb logcat -d -v time > build/test-game/localized/game-exit-logcat.txt || true
            adb logcat -d -b crash -v time >> build/test-game/localized/game-exit-logcat.txt 2>/dev/null || true
            game_files="$( (adb shell 'ls -R /sdcard/Android/data/io.anuke.mindustry/files 2>/dev/null | head -40'; for f in $(adb shell 'ls /sdcard/Android/data/io.anuke.mindustry/files/crashes/* /sdcard/Android/data/io.anuke.mindustry/files/last_log.txt /sdcard/Android/data/io.anuke.mindustry/files/logs/* 2>/dev/null' | tr -d '\r' | head -3); do echo "== $f"; adb shell "tail -n 40 $f" 2>/dev/null; done) | cut -c1-200 | tr '\n' '|' | cut -c1-4500)"
            echo "::error::MINDUSTRY-OWN-FILES ${game_files:-none}"
            game_lines="$(grep -E '/anuke\.mindustry\(|/Mindustry\(|io\.anuke\.mindustry' build/test-game/localized/game-exit-logcat.txt | grep -vE 'ApkAssets|ImeTracker|InputManager|nativeloader|ActivityTaskManager|WindowManager' | tail -45 | cut -c1-210 | tr '\n' '|' | cut -c1-4200)"
            sys_lines="$(grep -E 'FATAL EXCEPTION IN SYSTEM PROCESS|lowmemorykiller|Low on memory|am_kill|am_proc_died|ANR in|has died|Killing [0-9]+:io' build/test-game/localized/game-exit-logcat.txt | tail -8 | cut -c1-200 | tr '\n' '|')"
            logcat_tail="GAME[${game_lines}] SYSTEM[${sys_lines}]"
            if [[ -s "build/test-game/localized/mindustry-last-foreground.png" ]]; then
              retain_shot build/test-game/localized/mindustry-last-foreground.png "mindustry-last-foreground-frame-tick-${last_ok_tick:-0}"
            fi
            # Only an actual kill/crash OF THE GAME blocks the retry. The LMK
            # daemon logs benign bookkeeping lines (e.g. "process_mrelease ...
            # failed: No such process") on healthy runs; matching the bare
            # token "lowmemorykiller" misclassified the documented
            # package-refresh race as a kill and suppressed the one relaunch
            # that clears it (1a66ecd run 46351871107).
            if [[ "$sys_lines" == *"FATAL"* || "$sys_lines" == *"Killing"*"mindustry"* || "$sys_lines" == *"am_kill"*"mindustry"* || "$sys_lines" == *"ANR in"*"mindustry"* || "$game_lines" == *"FATAL EXCEPTION"* ]]; then
              # A crash or system kill is a real defect signal; never retry past it.
              launch_status=1
              note_failure "Mindustry CRASHED or was killed before screenshot capture ($(cat build/test-game/localized/game-exit-tick.txt 2>/dev/null)); pid=$game_pid foreground=$foreground :: logcat: ${logcat_tail:-unavailable}"
            else
              # Documented startup race: Android refreshes package info
              # ("ApplicationInfo updating") right after launch and Mindustry
              # quits on the pause (System.exit status 0, no crash). The
              # 16:12 run proved it. Relaunch once; the refresh is done by then.
              echo "::warning::Mindustry exited during the startup frame loop without a crash signature (documented package-refresh race); relaunching once before failing :: logcat: ${logcat_tail:-unavailable}"
              adb shell am force-stop io.anuke.mindustry >/dev/null 2>&1 || true
              adb shell am start -W -n "$LAUNCH_COMPONENT" >/dev/null 2>&1 || true
              for relaunch_wait in $(seq 1 30); do
                game_pid="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
                foreground="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
                [[ -n "$game_pid" && "$foreground" == *"io.anuke.mindustry"* ]] && break
                sleep 2
              done
              rm -f build/test-game/localized/game-exit-tick.txt
              tick_capture || true
              foreground="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
              game_pid="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
              if [[ -z "$game_pid" || "$foreground" != *"io.anuke.mindustry"* ]]; then
                launch_status=1
                note_failure "Mindustry left the foreground ($(cat build/test-game/localized/game-exit-tick.txt 2>/dev/null)) before screenshot capture even after one relaunch; pid=$game_pid foreground=$foreground :: logcat: ${logcat_tail:-unavailable}"
              fi
            fi
          fi
          if [[ "$launch_status" -eq 0 ]]; then
            printf 'pid=%s\nforeground=%s\n' "$game_pid" "$foreground" > build/test-game/localized/game-process.txt
            echo "foreground_package=io.anuke.mindustry" > build/test-game/localized/ui-smoke-validation.txt
            echo "foreground_activity=$foreground" >> build/test-game/localized/ui-smoke-validation.txt
            echo "uiautomator_note=libGDX renders game text in OpenGL; Android accessibility text is not evidence of in-game Arabic." >> build/test-game/localized/ui-smoke-validation.txt
            echo "visual_arabic_check=required; this workflow only proves the screenshot belongs to the foreground game." >> build/test-game/localized/ui-smoke-validation.txt
            HIERARCHY_DEVICE_PATH="/data/local/tmp/arabify-mindustry-window.xml"
            HIERARCHY_HOST_PATH="build/test-game/localized/mindustry-window.xml"
            adb shell uiautomator dump --compressed "$HIERARCHY_DEVICE_PATH" >/tmp/arabify-uiautomator-dump.log 2>&1 || true
            adb pull "$HIERARCHY_DEVICE_PATH" "$HIERARCHY_HOST_PATH" >/dev/null 2>&1 || true
            adb exec-out screencap -p > build/test-game/localized/mindustry-foreground-screen.png || launch_status=$?
            bash .github/scripts/ocr-annotate.sh build/test-game/localized/mindustry-foreground-screen.png mindustry || true
            if [[ ! -s build/test-game/localized/mindustry-foreground-screen.png ]]; then
              note_failure "localized Mindustry screenshot missing or empty after foreground verification"
              launch_status=1
            elif python3 - <<'PY'
from pathlib import Path
import struct

path = Path("build/test-game/localized/mindustry-foreground-screen.png")
data = path.read_bytes()
if len(data) < 24 or data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR":
    raise SystemExit("Localized Mindustry screenshot is not a valid PNG.")
width, height = struct.unpack(">II", data[16:24])
if width < 320 or height < 480:
    raise SystemExit(f"Localized Mindustry screenshot dimensions are too small: {width}x{height}.")
print(f"Foreground Mindustry screenshot verified: {width}x{height}, {len(data)} bytes.")
PY
            then
              retain_shot build/test-game/localized/mindustry-foreground-screen.png "mindustry-foreground-screen"
              final_foreground="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
              final_pid="$(adb shell pidof io.anuke.mindustry 2>/dev/null | tr -d '\r')"
              if [[ -z "$final_pid" || "$final_foreground" != *"io.anuke.mindustry"* ]]; then
                launch_status=1
                note_failure "Mindustry exited or lost foreground during screenshot capture; refusing to publish non-game screenshot"
              fi
            else
              launch_status=1
              note_failure "Mindustry screenshot PNG validation failed"
            fi
            adb logcat -d -v time > build/test-game/localized/game-launch-logcat.txt || true
          fi
        fi
      fi
    fi
  fi
else
  echo "Translated Mindustry APK was not exported to the shared Downloads collection." >&2
  if [[ "$test_status" -eq 0 ]]; then test_status=1; fi
fi
# Visual Arabic render evidence: the launch leg installed and launched the
# deterministic pseudo build; the instrumented visual test screenshots the
# RUNNING game and template-matches menu lines against the shaped pseudo word
# rendered with each coverage-complete catalog font. Pixel-level proof that
# pre-shaped presentation forms + the replaced font produce VISIBLE Arabic
# glyph shapes; frames stay in the private artifact per the privacy rule.
if [[ "$test_status" -eq 0 && "$launch_status" -eq 0 ]]; then
  visual_status=0
  # Foreground guard: the launch-leg flake (the game drops to the launcher
  # minutes after a good launch) must not let the visual test screenshot the
  # launcher. Verify and relaunch once before polling.
  fg_dump="$(adb shell dumpsys activity activities 2>/dev/null | grep -m 1 'topResumedActivity' || true)"
  if [[ "$fg_dump" != *"io.anuke.mindustry"* ]]; then
    adb shell am start -W -n "io.anuke.mindustry/mindustry.android.AndroidLauncher" > build/test-game/localized/visual-relaunch.txt 2>&1 || true
    sleep 10
    fg_dump="$(adb shell dumpsys activity activities 2>/dev/null | grep -m 1 'topResumedActivity' || true)"
    if [[ "$fg_dump" != *"io.anuke.mindustry"* ]]; then
      echo "::notice::MINDUSTRY-VISUAL foreground not confirmed before the visual test (top=$fg_dump); screenshots may miss the game"
    fi
  fi
  run_connected_test com.omega.arabify.MindustryVisualArabicInstrumentedTest || visual_status=$?
  adb pull /sdcard/Download/ARABIFY/mindustry-visual-frame.png "$OUTPUT_DIR/mindustry-visual-frame.png" || true
  adb pull /sdcard/Download/ARABIFY/mindustry-visual-report.txt "$OUTPUT_DIR/mindustry-visual-report.txt" || true
  if [[ "$visual_status" -eq 0 && -s "$OUTPUT_DIR/mindustry-visual-report.txt" ]]; then
    echo "::notice::MINDUSTRY-VISUAL-RENDER $(tr '\n' ' ' < "$OUTPUT_DIR/mindustry-visual-report.txt" | head -c 700) (best frame retained in the private workflow artifact per the privacy rule)"
  else
    # Emit the full report (histogram, per-mask band counts, ASCII luminance
    # map) so the failure is diagnosable without artifact access.
    [[ -s "$OUTPUT_DIR/mindustry-visual-report.txt" ]] && echo "::notice::MINDUSTRY-VISUAL-REPORT $(tr '\n' '~' < "$OUTPUT_DIR/mindustry-visual-report.txt" | head -c 3000)"
    note_failure "Mindustry visual Arabic render verification failed or produced no report (status $visual_status)"
    test_status=1
  fi
fi

if [[ "$test_status" -eq 0 && "$launch_status" -ne 0 ]]; then
  test_status="$launch_status"
fi

exit "$test_status"
