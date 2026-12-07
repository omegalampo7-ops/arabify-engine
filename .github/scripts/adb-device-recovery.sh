#!/usr/bin/env bash

# Recover a transient offline ADB transport without hiding a genuinely dead
# emulator. The caller decides whether a failed recovery should abort the job.
wait_for_adb_device() {
  local timeout_seconds="${1:-60}"
  if ! [[ "$timeout_seconds" =~ ^[1-9][0-9]*$ ]]; then
    return 2
  fi

  adb start-server >/dev/null 2>&1 || true
  for ((attempt = 0; attempt < timeout_seconds; attempt++)); do
    local state
    state="$(adb get-state 2>/dev/null || true)"
    if [[ "$state" == "device" ]]; then
      return 0
    fi

    adb reconnect offline >/dev/null 2>&1 || true
    if ((attempt + 1 < timeout_seconds)); then
      sleep 1
    fi
  done

  adb devices -l >&2 || true
  return 1
}
