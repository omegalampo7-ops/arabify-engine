#!/usr/bin/env bash
# The device half of A10, on a FIXTURE (fixtures/binding-button), not a game.
#
# The fixture APK travels inside the test APK as an asset, staged by the workflow step before
# "Build instrumentation test APK". Nothing is pushed to /sdcard: the instrumentation process
# cannot read it on API 35 (the first attempt failed with EACCES on /sdcard/Download).
#
# The test localizes the fixture through the real pipeline
# (AndroidResourceLocalizer.transformEnglishStringsToUnsigned), signs it, installs it, reads the
# label off the device hierarchy, presses the button and asserts the interact action fired. This
# script only runs that one test class and keeps the evidence; it makes no claim of its own.
set -euo pipefail
cd "$GITHUB_WORKSPACE"

EVIDENCE_DIR="$GITHUB_WORKSPACE/build/binding-fixture-device"
mkdir -p "$EVIDENCE_DIR"

STAGED="app/src/androidTest/assets/binding-fixture/binding-button-debug.apk"
if [[ ! -s "$STAGED" ]]; then
  echo "::error::the binding fixture APK is not staged in the test APK assets ($STAGED); the device proof cannot run"
  exit 1
fi
echo "::notice::Binding fixture (not a game) staged inside the test APK: $(ls -la "$STAGED" | tr '\n' ' ')"

adb get-state >/dev/null
adb shell pm uninstall com.omega.fixture.binding >/dev/null 2>&1 || true
adb logcat -G 4M || true

# Record mode measures instead of asserting. It is on only while .github/binding-fixture-record.txt exists, and its
# one line is the source every expected value in the test is written from.
EXTRA_ARGS=()
if [[ -f .github/binding-fixture-record.txt ]]; then
  echo "::notice::Binding fixture (not a game) is in RECORD mode: it measures and prints, it does not assert."
  EXTRA_ARGS+=("-Pandroid.testInstrumentationRunnerArguments.record=true")
fi

test_status=0
if gradle connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.omega.arabify.BindingFixtureDeviceInstrumentedTest \
  "${EXTRA_ARGS[@]}" \
  --stacktrace; then
  test_status=0
else
  test_status=$?
fi

adb logcat -d -v threadtime > "$EVIDENCE_DIR/device-logcat.txt" || true

# The record line is the measurement the test's expected values are written from, so it has to leave the artifact and
# reach the run page. It is printed once per run, whichever way the run went.
python3 - <<'PYREC' || true
import glob, re
for path in glob.glob('app/build/outputs/androidTest-results/**/*.xml', recursive=True):
    try:
        text = open(path, encoding='utf-8', errors='replace').read()
    except Exception:
        continue
    for line in re.findall(r'FIXTURE-RECORD[^<\n]*', text):
        print('::notice::' + line.replace('%', '%25')[:900])
PYREC
adb shell pm uninstall com.omega.fixture.binding >/dev/null 2>&1 || true

if [[ "$test_status" -ne 0 ]]; then
  python3 - <<'PY' >&2 || true
import glob, xml.etree.ElementTree as ET
for path in glob.glob('app/build/outputs/androidTest-results/**/*.xml', recursive=True):
    try:
        root = ET.parse(path).getroot()
    except Exception:
        continue
    for case in root.iter('testcase'):
        for failure in list(case.iter('failure')) + list(case.iter('error')):
            print(f"::error::FIXTURE-DEVICE-FAILED {case.get('name')}: {(failure.text or '')[:600]}")
PY
  exit "$test_status"
fi
