#!/usr/bin/env bash
# Proves the split-APK set chain on an emulator: rebuild + single-signer sign
# + stage through the production PackageInstaller.Session path + real install.
set -euo pipefail
cd "$GITHUB_WORKSPACE"

EVIDENCE_DIR="$GITHUB_WORKSPACE/build/split-set-install"
mkdir -p "$EVIDENCE_DIR"

bash .github/scripts/build-split-fixture.sh

adb get-state >/dev/null
adb shell rm -rf /data/local/tmp/arabify-splitfixture || true
adb shell mkdir -p /data/local/tmp/arabify-splitfixture
adb push build/split-fixture/base.apk /data/local/tmp/arabify-splitfixture/base.apk >/dev/null
adb push build/split-fixture/split_config_mdpi.apk /data/local/tmp/arabify-splitfixture/split_config_mdpi.apk >/dev/null
staged_listing="$(adb shell ls -la /data/local/tmp/arabify-splitfixture 2>&1 | tr '\n' '|')"
echo "::notice::Split fixture staged on device: $staged_listing"
echo "$staged_listing" | grep -q 'base.apk' || { echo "::error::split fixture base.apk missing on device after push: $staged_listing"; exit 1; }
echo "$staged_listing" | grep -q 'split_config_mdpi.apk' || { echo "::error::split fixture split_config_mdpi.apk missing on device after push: $staged_listing"; exit 1; }
adb shell pm uninstall com.omega.arabify.splitfixture >/dev/null 2>&1 || true

# Install the app + test APKs first, then grant the runtime
# REQUEST_INSTALL_PACKAGES op ("install unknown apps"), which starts denied
# and makes PMS reject any app-created install session at commit. The op
# survives the reinstall connectedDebugAndroidTest performs.
gradle installDebug installDebugAndroidTest
adb shell appops set com.omega.arabify REQUEST_INSTALL_PACKAGES allow
# The instrumented test runs in the test APK's process, so sessions it
# creates are owned by com.omega.arabify.test - grant that package too.
adb shell appops set com.omega.arabify.test REQUEST_INSTALL_PACKAGES allow
adb shell appops get com.omega.arabify REQUEST_INSTALL_PACKAGES
adb shell appops get com.omega.arabify.test REQUEST_INSTALL_PACKAGES

# The bundled-model translation can log for minutes; keep the ring buffer
# large enough that SplitSetInstall/ApkRestore stage lines survive until the
# post-run dump.
adb logcat -G 4M || true

test_status=0
if gradle connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.omega.arabify.SplitApkSetInstallInstrumentedTest \
  --stacktrace; then
  test_status=0
else
  test_status=$?
fi

adb logcat -d -v threadtime -s SplitSetInstall:I ApkRestore:I > "$EVIDENCE_DIR/instrumentation.log" || true
adb logcat -b crash -d -v threadtime > "$EVIDENCE_DIR/crash-logcat.txt" || true
adb shell pm path com.omega.arabify.splitfixture > "$EVIDENCE_DIR/pm-path-after.txt" || true
adb shell pm uninstall com.omega.arabify.splitfixture >/dev/null 2>&1 || true
adb shell rm -rf /data/local/tmp/arabify-splitfixture || true

if [[ "$test_status" -ne 0 ]]; then
  python3 - <<'PY' >&2 || true
import glob, xml.etree.ElementTree as ET
found = False
for path in glob.glob('app/build/outputs/androidTest-results/**/*.xml', recursive=True):
    try:
        root = ET.parse(path).getroot()
    except Exception:
        continue
    for case in root.iter('testcase'):
        for failure in list(case):
            if failure.tag in ('failure', 'error'):
                found = True
                msg = (failure.get('message') or '').replace('"', "'").replace('%', ' ')[:200].replace('\n', ' ')
                first = (failure.text or '').strip().split('\n')
                body = first[0][:200].replace('"', "'").replace('%', ' ') if first else ''
                print(f"::error::SplitSetInstall {case.get('classname')}.{case.get('name')}: {msg} | {body}")
if not found:
    print("::error::SplitSetInstall: no failure details parsed from test XMLs (test may not have run)")
PY
  adb logcat -d -v threadtime > "$EVIDENCE_DIR/full-logcat.txt" || true
  grep -E 'PackageManager|PackageInstaller|installd|InstallSession|ActivityTaskManager|AndroidRuntime' "$EVIDENCE_DIR/full-logcat.txt" 2>/dev/null \
    | grep -vE ':[[:space:]]+at[[:space:]]' \
    | tail -n 30 | sed 's/["%]//g' | while IFS= read -r pm_line; do
    [[ -n "$pm_line" ]] && echo "::error::SplitSetInstall pm-logcat: ${pm_line:0:400}" >&2
  done || true
  tail -n 5 "$EVIDENCE_DIR/instrumentation.log" 2>/dev/null | sed 's/["%]//g' | while IFS= read -r log_line; do
    [[ -n "$log_line" ]] && echo "::error::SplitSetInstall logcat: ${log_line:0:400}" >&2
  done || true
  echo "::error::SplitApkSetInstallInstrumentedTest failed with exit $test_status; device and crash evidence were captured." >&2
  exit "$test_status"
fi

# The logcat marker is evidence only; it can be lost to ring-buffer wrap on
# slow runs. The authoritative proof is pm path below (PackageManager's own
# record) plus the test's own in-process assertions.
if ! grep -q 'split-set-installed=true members=2 splitNames=config_mdpi' "$EVIDENCE_DIR/instrumentation.log"; then
  echo "::warning::SplitSetInstall logcat marker missing (capture issue); relying on the pm path proof below." >&2
fi
grep -q 'base.apk' "$EVIDENCE_DIR/pm-path-after.txt" || {
  echo "::error::PackageManager did not report base.apk after split-set install." >&2
  cat "$EVIDENCE_DIR/pm-path-after.txt" >&2 || true
  exit 1
}
grep -q 'split_config_mdpi.apk' "$EVIDENCE_DIR/pm-path-after.txt" || {
  echo "::error::PackageManager did not report split_config_mdpi.apk after split-set install." >&2
  cat "$EVIDENCE_DIR/pm-path-after.txt" >&2 || true
  exit 1
}

echo "::notice::SplitApkSetInstallInstrumentedTest PASSED: base + config_mdpi rebuilt, re-signed with one signer, staged through the production PackageInstaller.Session path, and installed on an API 35 x86_64 emulator."
