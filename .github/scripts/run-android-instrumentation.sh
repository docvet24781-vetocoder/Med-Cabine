#!/usr/bin/env bash
set -uo pipefail

adb wait-for-device
adb logcat -c || echo "::warning::Could not clear emulator log buffer; continuing with timestamped diagnostics."

echo "=== Preflight: install the exact debug APK before Gradle instrumentation ==="
adb install -r -t android-app/app/build/outputs/apk/debug/app-debug.apk
install_status=$?
if [ "$install_status" -ne 0 ]; then
  echo "::error::Debug APK installation failed before instrumentation (exit $install_status)."
  echo "=== APK manifest: service declarations ==="
  "$ANDROID_HOME/build-tools/36.0.0/aapt" dump xmltree android-app/app/build/outputs/apk/debug/app-debug.apk AndroidManifest.xml | grep -A18 -B4 -E "E: service|A: android:(name|process|exported)" || true
  echo "=== Package-manager and parser diagnostics ==="
  adb logcat -d -t 12000 | grep -Ei "PackageManager|PackageParser|ParsedService|INSTALL_PARSE_FAILED|FATAL EXCEPTION|medcabine" | tail -n 500 || true
  exit "$install_status"
fi

echo "=== Installed app package ==="
adb shell pm path com.medcabine.app || exit 1

set +e
bash .github/scripts/gradle-retry.sh -p android-app :app:connectedDebugAndroidTest --info
instrumentation_status=$?
set -e

echo "=== Installed instrumentation components ==="
adb shell pm list instrumentation -f || true
echo "=== Installed Med-Cabine packages ==="
adb shell pm list packages | grep -E 'medcabine|androidx.test' || true
echo "=== Instrumentation and process diagnostics ==="
adb logcat -d -t 12000 | grep -Ei 'AndroidJUnitRunner|Instrumentation|medcabine|FATAL EXCEPTION|am_crash|Force finishing|Process.*died|Killing|INSTALL_PARSE_FAILED|ParsedService' | tail -n 500 || true
exit "$instrumentation_status"
