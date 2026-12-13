#!/usr/bin/env bash
# Waits until an emulator is really ready to install and run tests, not just "booted".
# On Android 17 sys.boot_completed and a responding package manager were not enough:
# system_server was still starting user 0, and the first install crashed inside it
# (NullPointerException in PackageInstallerSession, "User 0 is not ready"; issue #56).
# Ready means three consecutive checks, 5 s apart, where the activity service reports the
# current user, user 0's storage is unlocked and the package manager answers.
# Usage: tools/ci/wait_for_device.sh [timeout seconds, default 300]
set -uo pipefail
timeout=${1:-300}
adb wait-for-device

ready() {
  [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] &&
    [ "$(adb shell getprop sys.user.0.ce_available | tr -d '\r')" = "true" ] &&
    [ "$(adb shell cmd activity get-current-user 2> /dev/null | tr -d '\r')" = "0" ] &&
    adb shell pm path android > /dev/null 2>&1
}

streak=0
start=$SECONDS
while [ $((SECONDS - start)) -lt "$timeout" ]; do
  if ready; then
    streak=$((streak + 1))
    if [ "$streak" -ge 3 ]; then
      echo "device ready after $((SECONDS - start)) s"
      # Free space where APKs are installed: installs that need storage freed first crashed
      # inside system_server on Android 17 (issue #56).
      adb shell df -h /data | tail -1
      exit 0
    fi
  else
    streak=0
  fi
  sleep 5
done
echo "::error::device not ready after ${timeout} s (boot $(adb shell getprop sys.boot_completed | tr -d '\r'), user 0 storage $(adb shell getprop sys.user.0.ce_available | tr -d '\r'))"
exit 1
