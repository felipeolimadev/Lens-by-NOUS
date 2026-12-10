#!/usr/bin/env bash
set -euo pipefail
out="$GITHUB_WORKSPACE/photo-benchmark-results"
mkdir -p "$out"
pkg=com.nous.camera
collect() {
  adb logcat -d -t 5000 > "$out/logcat.txt" 2>&1 || true
  adb exec-out run-as "$pkg" cat files/hosted-photo-benchmark/progress.txt > "$out/progress.txt" 2>/dev/null || true
  if adb exec-out run-as "$pkg" cat files/hosted-photo-benchmark/Lens_Test_Session.zip > "$out/Lens_Test_Session.zip" 2>/dev/null &&
      python3 -m zipfile -t "$out/Lens_Test_Session.zip" >/dev/null 2>&1; then
    :
  else
    rm -f "$out/Lens_Test_Session.zip"
    # Public test corpus only; this job runs on a fresh disposable emulator.
    adb exec-out run-as "$pkg" tar -C no_backup -cf - photo-test-session-v1 > "$out/partial-session.tar" 2>/dev/null || rm -f "$out/partial-session.tar"
  fi
}
trap collect EXIT
adb shell getprop ro.product.cpu.abilist | tee "$out/abi.txt"
adb shell getprop ro.build.fingerprint > "$out/emulator-fingerprint.txt"
adb install -t app/build/outputs/apk/debug/app-debug.apk
adb install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
# adb itself may exit successfully even if instrumentation fails. Check the runner summary.
timeout 35m adb shell am instrument -w -e nousHostedPhotoBenchmark true \
  -e class com.nous.camera.feature.tests.HostedPhotoBenchmarkTest \
  com.nous.camera.test/androidx.test.runner.AndroidJUnitRunner | tee "$out/instrumentation.txt"
grep -Eq 'OK \(1 test\)' "$out/instrumentation.txt"
collect
test -s "$out/Lens_Test_Session.zip"
trap - EXIT
