#!/usr/bin/env bash
# Temporary (issue #56): why does connectedDebugAndroidTest run no test on API 37?
# Runs one quick test through Gradle, then directly with adb, and prints what each saw.
set -uo pipefail
adb wait-for-device
for _ in $(seq 1 120); do
  if [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && adb shell pm path android > /dev/null 2>&1; then break; fi
  sleep 2
done
echo "::group::device"
adb shell getprop ro.build.version.sdk
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk_minor 2>/dev/null || true
echo "::endgroup::"
adb logcat -c || true

echo "::group::gradle connectedDebugAndroidTest (AppSmokeTest)"
./gradlew --console=plain :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=app.rakho.AppSmokeTest --info 2>&1 \
  | grep -iE "device|install|instrument|test(s)? |skip|api|sdk|error|warn" | tail -80
echo "::endgroup::"
echo "::group::result XML"
find app/build/outputs/androidTest-results -name '*.xml' -print -exec head -c 3000 {} \; 2>/dev/null || echo "no results"
echo "::endgroup::"
echo "::group::packages after gradle"
adb shell pm list packages | grep -i rakho || echo "no rakho package installed"
echo "::endgroup::"

echo "::group::adb install + am instrument"
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list instrumentation
runner=$(adb shell pm list instrumentation | tr -d '\r' | grep -o 'app\.rakho[^ ]*/[^ ]*' | head -1)
echo "runner: $runner"
adb shell am instrument -w -r -e class app.rakho.AppSmokeTest "$runner" | tail -40
echo "::endgroup::"
echo "::group::logcat (errors, TestRunner, PackageManager)"
adb logcat -d | grep -iE " E |TestRunner|PackageManager|app.rakho|AndroidRuntime" | tail -120
echo "::endgroup::"
