#!/usr/bin/env bash
# Screenshot the Arabify app's own UI on the emulator (design review evidence).
set -euo pipefail
cd "$GITHUB_WORKSPACE"

note_failure() {
  local message="$1"
  message="${message//'%'/'%25'}"
  message="${message//$'\n'/'%0A'}"
  message="${message//$'\r'/'%0D'}"
  echo "::error::${message}"
}

DEAD_HOSTS_FILE="build/.upload-shot-dead-hosts"
host_dead() { [[ -f "$DEAD_HOSTS_FILE" ]] && grep -qx "$1" "$DEAD_HOSTS_FILE"; }
mark_host_dead() { mkdir -p build; echo "$1" >> "$DEAD_HOSTS_FILE"; }
# A host that fails once this run stays dead for the rest of the run:
# 12 swipe screenshots x 5 hosts x per-attempt timeout otherwise eats the
# whole 60-minute job budget when the hosts are down (observed 2026-11-25:
# run cancelled at the 1h cap with the test green and evidence pulled).
# Screenshots stay inside the repository's Actions artifact; never send
# installed-app UI evidence to third-party file hosts.

dump_hierarchy() {
  local destination="$1"
  adb shell uiautomator dump --compressed /sdcard/arabify-window.xml >/dev/null 2>&1 || return 1
  adb exec-out cat /sdcard/arabify-window.xml > "$destination" || return 1
  [[ -s "$destination" ]]
}

# A software-rendered emulator can temporarily hang System UI while ARABIFY is
# foregrounded. Recover only through Android's explicit Wait button, and only
# twice per run. Never press Close app or continue without ARABIFY's own nodes.
ANR_RECOVERY_COUNT=0
ANR_RECOVERY_LOG="build/arabify-ui/anr-recovery.txt"

recover_system_anr() {
  local xml="$1"
  local coordinates x y
  (( ANR_RECOVERY_COUNT < 2 )) || return 1
  if ! coordinates="$(python3 .github/scripts/anr_dialog_recovery.py "$xml")"; then
    return 1
  fi
  read -r x y <<< "$coordinates"
  [[ "$x" =~ ^[0-9]+$ && "$y" =~ ^[0-9]+$ ]] || return 1
  ANR_RECOVERY_COUNT=$((ANR_RECOVERY_COUNT + 1))
  printf 'recovery=%s action=wait tap=%s,%s\n' "$ANR_RECOVERY_COUNT" "$x" "$y" >> "$ANR_RECOVERY_LOG"
  adb shell input tap "$x" "$y" >/dev/null 2>&1 || return 1
  sleep 12
  dump_hierarchy "$xml"
}

assert_app_hierarchy() {
  local xml="$1"
  while ! grep -q 'package="com.omega.arabify"' "$xml"; do
    if (( ANR_RECOVERY_COUNT >= 2 )); then break; fi
    if ! recover_system_anr "$xml"; then break; fi
  done
  if ! grep -q 'package="com.omega.arabify"' "$xml"; then
    adb logcat -d -t 5000 > build/arabify-ui/logcat.txt 2>&1 || true
    adb shell dumpsys activity activities > build/arabify-ui/activity-state.txt 2>&1 || true
    if grep -Eiq 'not responding|لا يستجيب' "$xml"; then
      note_failure "Android displayed a system/application ANR dialog instead of ARABIFY content; logcat and activity state are saved in the workflow artifact"
    else
      note_failure "ARABIFY accessibility nodes are missing; logcat and activity state are saved in the workflow artifact"
    fi
    exit 1
  fi
}

mkdir -p build/arabify-ui
APK="app/build/outputs/apk/debug/app-debug.apk"
[[ -s "$APK" ]] || { note_failure "app-debug.apk missing"; exit 1; }
adb install -r "$APK" || { note_failure "adb install of Arabify failed"; exit 1; }

# Arabic UI: switch the emulator to ar-EG so the app renders its Arabic strings
# with RTL layout, reboot once, then launch.
adb shell settings put system system_locales ar-EG || true
timeout 30 adb reboot || true
timeout 180 adb wait-for-device || { note_failure "emulator did not return after locale switch"; exit 1; }
for attempt in $(seq 1 90); do
  BOOTED="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')"
  [[ "$BOOTED" == "1" ]] && break
  sleep 2
done

adb shell svc power stayon true >/dev/null 2>&1 || true
# The workflow keeps animations ON (motion is the evidence this job captures).
# Force the scales explicitly: Compose infinite transitions freeze at t=0
# under animator_duration_scale=0.
adb shell settings put global window_animation_scale 1.0 >/dev/null 2>&1 || true
adb shell settings put global transition_animation_scale 1.0 >/dev/null 2>&1 || true
adb shell settings put global animator_duration_scale 1.0 >/dev/null 2>&1 || true
adb shell settings put system screen_off_timeout 1800000 >/dev/null 2>&1 || true
adb shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
adb shell am force-stop com.omega.arabify >/dev/null 2>&1 || true
adb shell am start -W -n com.omega.arabify/.MainActivity > build/arabify-ui/launch.txt 2>&1 || { note_failure "Arabify launch failed: $(tail -c 300 build/arabify-ui/launch.txt)"; exit 1; }

for attempt in $(seq 1 30); do
  fg="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
  [[ "$fg" == *"com.omega.arabify"* ]] && break
  sleep 2
done
fg="$(adb shell dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity|mResumedActivity' | tail -n 1 | tr -d '\r')"
if [[ "$fg" != *"com.omega.arabify"* ]]; then
  note_failure "Arabify did not come to the foreground: $fg"
  exit 1
fi

# Confirm the requested Arabic system locale is active before taking evidence.
# The setting can come back null right after boot on swiftshader (observed
# flake on 30c3956); re-apply and re-check a few times before failing.
locale=""
for attempt in 1 2 3 4 5 6; do
  locale="$(adb shell settings get system system_locales | tr -d '\r')"
  [[ "$locale" == *"ar-EG"* ]] && break
  adb shell settings put system system_locales ar-EG >/dev/null 2>&1 || true
  sleep 5
done
if [[ "$locale" != *"ar-EG"* ]]; then
  note_failure "emulator locale is not ar-EG after retries: $locale"
  exit 1
fi

# Capture the initial view and its accessibility hierarchy.
sleep 8
dump_hierarchy build/arabify-ui/before-scroll.xml || { note_failure "could not capture the initial accessibility hierarchy"; exit 1; }
assert_app_hierarchy build/arabify-ui/before-scroll.xml
adb exec-out screencap -p > build/arabify-ui/arabify-ui-top.png
[[ -s build/arabify-ui/arabify-ui-top.png ]] || { note_failure "top screenshot missing"; exit 1; }

# Motion evidence: a second capture of the same view 3s later. The animated
# backdrop (drifting glows, rising embers), wordmark shimmer, CTA glow pulse
# and spinning header diamonds must change pixels between the two frames; the
# upload step publishes both so the diff can be inspected.
sleep 3
adb exec-out screencap -p > build/arabify-ui/arabify-ui-top-motion.png
[[ -s build/arabify-ui/arabify-ui-top-motion.png ]] || { note_failure "motion screenshot missing"; exit 1; }

# Retry the gesture, and do not label a duplicate top-of-screen capture as a
# scrolled screenshot. The hierarchy must change after the scroll.
scrolled=0
# With animations enabled a swipe can land during a recomposition burst and
# do nothing; vary the gesture geometry per attempt and allow more settle
# time before concluding the screen did not scroll.
for attempt in 1 2 3 4 5 6 7 8; do
  if (( attempt % 2 == 1 )); then
    adb shell input swipe 540 2050 540 300 1200 || true
  else
    adb shell input swipe 540 1800 540 400 700 || true
  fi
  sleep 5
  dump_hierarchy build/arabify-ui/after-scroll.xml || { note_failure "could not capture the post-scroll accessibility hierarchy"; exit 1; }
  assert_app_hierarchy build/arabify-ui/after-scroll.xml
  if python3 - build/arabify-ui/before-scroll.xml build/arabify-ui/after-scroll.xml <<'PY'
import sys
import xml.etree.ElementTree as ET

def visible_app_nodes(path):
    root = ET.parse(path).getroot()
    return tuple(
        (
            node.get("class", ""),
            node.get("resource-id", ""),
            node.get("text", ""),
            node.get("content-desc", ""),
            node.get("bounds", ""),
        )
        for node in root.iter("node")
        if node.get("package") == "com.omega.arabify"
    )

before = visible_app_nodes(sys.argv[1])
after = visible_app_nodes(sys.argv[2])
if not before or not after:
    raise SystemExit("Could not identify ARABIFY nodes in both accessibility hierarchies")
raise SystemExit(0 if before != after else 1)
PY
  then
    scrolled=1
    break
  fi
done
if [[ "$scrolled" -ne 1 ]]; then
  note_failure "the app accessibility hierarchy did not change after eight scroll gestures; refusing to publish a false scrolled screenshot"
  exit 1
fi

adb exec-out screencap -p > build/arabify-ui/arabify-ui-scrolled.png
[[ -s build/arabify-ui/arabify-ui-scrolled.png ]] || { note_failure "scrolled screenshot missing"; exit 1; }

python3 - <<'PY'
from pathlib import Path
import struct

for name in ("arabify-ui-top.png", "arabify-ui-scrolled.png"):
    path = Path("build/arabify-ui") / name
    data = path.read_bytes()
    if len(data) < 24 or data[:8] != b"\x89PNG\r\n\x1a\n" or data[12:16] != b"IHDR":
        raise SystemExit(f"{name} is not a valid PNG")
    width, height = struct.unpack(">II", data[16:24])
    if width < 320 or height < 480:
        raise SystemExit(f"{name} has implausible dimensions: {width}x{height}")
    print(f"{name}: {width}x{height}, {len(data)} bytes")
PY
echo "::notice::UI screenshots and any diagnostics are retained only in the GitHub Actions artifact."
exit 0
