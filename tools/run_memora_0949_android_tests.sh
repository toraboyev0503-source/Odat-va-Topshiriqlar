#!/usr/bin/env bash
set -Eeuo pipefail
: "${PROJECT_DIR:?Missing PROJECT_DIR}"
: "${GITHUB_WORKSPACE:?Missing GITHUB_WORKSPACE}"
test -f "$PROJECT_DIR/settings.gradle.kts"
test -f "$PROJECT_DIR/gradlew"
mkdir -p "$GITHUB_WORKSPACE/final-evidence"
trap 'adb logcat -d > "$GITHUB_WORKSPACE/final-evidence/android-logcat.txt" 2>&1 || true' EXIT
adb shell getprop sys.boot_completed | tr -d '\r' | grep -qx 1
adb devices -l > "$GITHUB_WORKSPACE/final-evidence/emulator-devices.txt"
bash "$PROJECT_DIR/gradlew" -p "$PROJECT_DIR" --no-daemon --max-workers=2 --stacktrace :app:connectedDebugAndroidTest
adb logcat -d -s MemoryTreeScale:I > "$GITHUB_WORKSPACE/final-evidence/scale-log.txt"
