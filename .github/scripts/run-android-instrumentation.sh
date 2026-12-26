#!/usr/bin/env bash
set -uo pipefail

adb wait-for-device
adb logcat -c || echo "::warning::Could not clear emulator log buffer; continuing with timestamped diagnostics."

echo "=== Preflight: inspect the exact debug APK manifest without installing it ==="
"$ANDROID_HOME/build-tools/36.0.0/aapt" dump xmltree android-app/app/build/outputs/apk/debug/app-debug.apk AndroidManifest.xml | grep -A18 -B4 -E "E: service|A: android:(name|process|exported)" || true

# Do not install the application APK here. Gradle's connected test runner owns
# installation, test-APK pairing, and cleanup. A manual pre-install leaves API 26
# PackageManager with a stale app/test package pair and causes INSTALL_FAILED_ALREADY_EXISTS.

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
