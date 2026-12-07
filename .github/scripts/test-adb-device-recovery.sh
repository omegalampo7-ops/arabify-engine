#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
HELPER="${SCRIPT_DIR}/adb-device-recovery.sh"
bash -n "$HELPER"
# Parse the consumer script before the workflow spends time building Android.
bash -n "${SCRIPT_DIR}/run-andorstrail-resources.sh"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/bin"
cat > "$TMP/bin/adb" <<'MOCK_ADB'
#!/usr/bin/env bash
set -euo pipefail
case "${1:-}" in
  start-server)
    exit 0
    ;;
  get-state)
    state="$(cat "$ADB_TEST_STATE")"
    if [[ "$state" == "device" ]]; then
      printf 'device\n'
      exit 0
    fi
    printf '%s\n' "$state"
    exit 1
    ;;
  reconnect)
    if [[ "${ADB_TEST_MODE:-}" == "recover" ]]; then
      printf 'device\n' > "$ADB_TEST_STATE"
    fi
    exit 0
    ;;
  devices)
    printf 'List of devices attached\n'
    printf 'emulator-5554\t%s\n' "$(cat "$ADB_TEST_STATE")"
    exit 0
    ;;
  *)
    exit 0
    ;;
esac
MOCK_ADB
cat > "$TMP/bin/sleep" <<'MOCK_SLEEP'
#!/usr/bin/env bash
exit 0
MOCK_SLEEP
chmod +x "$TMP/bin/adb" "$TMP/bin/sleep"
export PATH="$TMP/bin:$PATH"
export ADB_TEST_STATE="$TMP/state"

source "$HELPER"

# A healthy transport should return immediately.
printf 'device\n' > "$ADB_TEST_STATE"
export ADB_TEST_MODE=never
wait_for_adb_device 1

# An offline transport should recover after adb reconnect offline.
printf 'offline\n' > "$ADB_TEST_STATE"
export ADB_TEST_MODE=recover
wait_for_adb_device 3
[[ "$(cat "$ADB_TEST_STATE")" == "device" ]]

# A dead transport must remain a failure after the bounded retry window.
printf 'offline\n' > "$ADB_TEST_STATE"
export ADB_TEST_MODE=never
if wait_for_adb_device 2 2>"$TMP/adb-diagnostics.txt"; then
  echo 'Expected an unrecoverable ADB transport to fail.' >&2
  exit 1
fi
grep -q 'offline' "$TMP/adb-diagnostics.txt"

if wait_for_adb_device 0 >/dev/null 2>&1; then
  echo 'Expected invalid timeout to be rejected.' >&2
  exit 1
fi

printf 'PASS: online, offline-recovery, timeout, and invalid-timeout cases.\n'
