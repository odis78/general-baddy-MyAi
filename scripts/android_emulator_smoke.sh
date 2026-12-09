#!/usr/bin/env bash
set -euo pipefail

cd "$GITHUB_WORKSPACE"
mkdir -p dist
APK="$GITHUB_WORKSPACE/candidate/buddy-internal-runtime-preview.apk"
test -s "$APK"

SDK="$(adb shell getprop ro.build.version.sdk | tr -d '\r')"
test "$SDK" = "35"
adb shell getprop ro.product.cpu.abilist | tr -d '\r' > dist/emulator-abis.txt
adb shell getprop ro.dalvik.vm.native.bridge | tr -d '\r' > dist/native-bridge.txt

adb install "$APK"
adb shell pm path app.buddy.assistant.internal | tee dist/package-path.txt
adb logcat -c
adb shell am force-stop app.buddy.assistant.internal
adb shell am start -W -n app.buddy.assistant.internal/app.buddy.assistant.MainActivity | tee dist/activity-start.txt
grep -F "Status: ok" dist/activity-start.txt

for attempt in $(seq 1 30); do
  if adb shell pidof app.buddy.assistant.internal >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
adb shell pidof app.buddy.assistant.internal | tee dist/app-pid.txt
adb shell dumpsys package app.buddy.assistant.internal > dist/package-dump.txt
grep -F "versionCode=422" dist/package-dump.txt
grep -F "versionName=2.7.3-internal" dist/package-dump.txt
adb shell dumpsys activity activities > dist/activities.txt
grep -F "app.buddy.assistant.internal/app.buddy.assistant.MainActivity" dist/activities.txt

adb shell uiautomator dump /sdcard/buddy-window.xml
adb pull /sdcard/buddy-window.xml dist/window.xml
adb exec-out screencap -p > dist/emulator-screen.png
adb logcat -d -v threadtime > dist/logcat.txt

if grep -E "FATAL EXCEPTION|Fatal signal|UnsatisfiedLinkError|NoClassDefFoundError" dist/logcat.txt; then
  echo "ANDROID_EMULATOR_SMOKE=FAIL"
  exit 1
fi

adb shell pidof app.buddy.assistant.internal
echo "ANDROID_EMULATOR_SMOKE=PASS"
