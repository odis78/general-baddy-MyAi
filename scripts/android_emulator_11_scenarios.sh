#!/usr/bin/env bash
set -euo pipefail

PKG="app.buddy.assistant.internal"
ARTIFACTS="emulator-artifacts"
mkdir -p "$ARTIFACTS"
PASS=0
fail() { echo "TEST_FAILURE=$1"; exit 1; }
record() { PASS=$((PASS + 1)); echo "SCENARIO_$PASS=PASS:$1"; }
capture_test_screenshot() {
  local name="$1"
  adb exec-out screencap -p > "$ARTIFACTS/$name.png"
  test -s "$ARTIFACTS/$name.png"
  echo "SCREENSHOT_CAPTURED=$ARTIFACTS/$name.png"
}
wait_for_app() {
  local n
  for n in $(seq 1 60); do
    if adb shell pidof "$PKG" >/dev/null 2>&1; then return 0; fi
    sleep 2
  done
  adb logcat -d -t 4000 > "$ARTIFACTS/logcat-failure.txt" || true
  fail "app process did not become ready"
}
launch_app() {
  adb shell monkey -p "$PKG" 1 >/dev/null
  wait_for_app
}
wait_for_mcp() {
  local n
  for n in $(seq 1 45); do
    if adb shell run-as "$PKG" cat shared_prefs/buddy.xml 2>/dev/null | grep -q 'name="token"'; then
      return 0
    fi
    sleep 2
  done
  fail "Buddy accessibility/MCP service did not initialize"
}

trap 'adb logcat -d > "$ARTIFACTS/logcat-final.txt" 2>&1 || true; adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true; adb pull /sdcard/window.xml "$ARTIFACTS/window.xml" >/dev/null 2>&1 || true; adb exec-out screencap -p > "$ARTIFACTS/screen.png" 2>/dev/null || true; adb devices -l > "$ARTIFACTS/adb-devices.txt" 2>&1 || true' EXIT

APK="$(find dist -maxdepth 1 -type f -name '*.apk' -print -quit)"
test -s "$APK" || fail "APK artifact missing"
EMULATOR_ABI="$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
[ "$EMULATOR_ABI" = "x86_64" ] || fail "emulator ABI is not x86_64: $EMULATOR_ABI"
EMULATOR_ABILIST="$(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"
NATIVE_BRIDGE="$(adb shell getprop ro.dalvik.vm.native.bridge | tr -d '\r')"
echo "EMULATOR_ABI=$EMULATOR_ABI"
echo "EMULATOR_ABILIST=$EMULATOR_ABILIST"
echo "EMULATOR_NATIVE_BRIDGE=$NATIVE_BRIDGE"

# Scenario 1: fresh install, accessibility service activation and first launch.
adb install "$APK"
adb shell settings put secure enabled_accessibility_services "$PKG/app.buddy.assistant.BuddyService"
adb shell settings put secure accessibility_enabled 1
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
launch_app
wait_for_mcp
capture_test_screenshot "01-fresh-install-first-launch"
record "fresh-install-first-launch"

# Scenario 2: cold process start after a clean force-stop.
adb shell am force-stop "$PKG"
launch_app
record "cold-start-after-force-stop"

# Scenario 3: move Buddy to background, kill its cached process, then relaunch.
adb shell input keyevent 3
sleep 2
adb shell am kill "$PKG" || true
launch_app
record "process-death-and-relaunch"

# Scenario 4: background and foreground transitions.
adb shell input keyevent 3
sleep 3
launch_app
capture_test_screenshot "02-background-foreground-transition"
record "background-foreground-transition"

# Scenario 5: orientation changes without losing the service.
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1
sleep 2
adb shell settings put system user_rotation 0
sleep 2
adb shell settings put system accelerometer_rotation 1
wait_for_app
record "portrait-landscape-portrait"

# Scenario 6: Wi-Fi outage and recovery.
adb shell svc wifi disable
sleep 3
adb shell svc wifi enable
sleep 5
wait_for_app
record "wifi-offline-recovery"

# Scenario 7: airplane mode on/off recovery.
adb shell settings put global airplane_mode_on 1
adb shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true >/dev/null
sleep 3
adb shell settings put global airplane_mode_on 0
adb shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false >/dev/null
sleep 5
wait_for_app
capture_test_screenshot "03-airplane-mode-recovery"
record "airplane-mode-recovery"

# Scenario 8: screen sleep/wake while Buddy remains installed.
adb shell input keyevent 26
sleep 2
adb shell input keyevent 26
sleep 3
wait_for_app
record "screen-sleep-wake"

# Scenario 9: full Android guest reboot and service recovery.
adb reboot
adb wait-for-device
BOOTED=""
for n in $(seq 1 90); do
  BOOTED="$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  [ "$BOOTED" = "1" ] && break
  sleep 2
done
[ "$BOOTED" = "1" ] || fail "Android emulator did not finish reboot"
sleep 12
if ! adb shell pidof "$PKG" >/dev/null 2>&1; then launch_app; fi
wait_for_app
capture_test_screenshot "04-android-reboot-recovery"
record "android-reboot-recovery"

# Scenario 10: install the same candidate over itself and verify app-private data survives.
adb shell run-as "$PKG" sh -c 'printf emulator-preserve-check > files/.emulator-preserve-check'
adb install -r "$APK"
adb shell run-as "$PKG" grep -q emulator-preserve-check files/.emulator-preserve-check
adb shell am force-stop "$PKG"
launch_app
record "in-place-update-preserves-private-data"

# Scenario 11: live local port audit plus tunnel topology and readiness checks.
wait_for_mcp
TOKEN="$(adb shell run-as "$PKG" cat shared_prefs/buddy.xml | tr -d '\r' | sed -n 's/.*<string name="token">\([^<]*\)<\/string>.*/\1/p')"
[ -n "$TOKEN" ] || fail "local MCP auth token was not created"
adb forward tcp:18766 tcp:8766 >/dev/null
adb forward tcp:18765 tcp:8765 >/dev/null
for PORT in 18766 18765; do
  READY=""
  for n in $(seq 1 30); do
    READY="$(curl --fail --silent -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$PORT/readyz" 2>/dev/null || true)"
    echo "$READY" | grep -q '"ready":true' && break
    sleep 2
  done
  echo "$READY" | grep -q '"ready":true' || fail "MCP readiness failed on forwarded port $PORT"
  HEALTH="$(curl --fail --silent --show-error -H "Authorization: Bearer $TOKEN" "http://127.0.0.1:$PORT/health")"
  echo "$HEALTH" | grep -q '"ok":true' || fail "MCP health failed on forwarded port $PORT"
done
# Source-level topology assertions complement live listeners. The Control Plane API key is intentionally
# not injected into CI; remote tunnel authentication must never be faked with a dummy credential.
grep -Fq 'PORT = 8766' app/src/main/java/app/buddy/assistant/McpServer.java
grep -Fq 'COMPAT_PORT = 8765' app/src/main/java/app/buddy/assistant/McpServer.java
grep -Fq 'tunnel_6b02e7e420948191a1829df4a5373d20' app/src/main/java/app/buddy/assistant/RuntimeProcessLauncher.java
grep -Fq 'tunnel_6ae28b8f01788191b42901f090964502' app/src/main/java/app/buddy/assistant/RuntimeProcessLauncher.java
grep -Fq 'tunnel_6af1637e86788191aa429d5518d41938' app/src/main/java/app/buddy/assistant/RuntimeProcessLauncher.java
grep -Fq 'channel: rea' app/src/main/java/app/buddy/assistant/RuntimeProfileWriter.java
grep -Fq 'startBridgeConfigured' app/src/main/java/app/buddy/assistant/RuntimeProcessLauncher.java
grep -Fq 'startDroidMcpConfigured' app/src/main/java/app/buddy/assistant/RuntimeProcessLauncher.java
grep -Fq 'static final int PORT = 8767;' app/src/main/java/app/buddy/assistant/SshServer.java
grep -Fq 'return RuntimeHealthProbe.isLoopbackPortOpen(41145);' app/src/main/java/app/buddy/assistant/BuddyRuntimeService.java
grep -Fq 'return RuntimeHealthProbe.isLoopbackPortOpen(18080);' app/src/main/java/app/buddy/assistant/BuddyRuntimeService.java
grep -Fq 'int[] legacyPorts = {33395, 38879, 44611};' app/src/main/java/app/buddy/assistant/BuddyRuntimeService.java
grep -Fq 'int[] legacyPorts = {39073, 8766, 18766, 18767, 18768, 18769};' app/src/main/java/app/buddy/assistant/BuddyRuntimeService.java
bash scripts/test_buddy_internal_runtime.sh
record "live-mcp-ports-and-tunnel-topology-audit"
echo "BUDDY_EMULATOR_SCENARIOS_PASSED=$PASS/11"
echo "REMOTE_CONTROL_PLANE_AUTH=NOT_TESTED_NO_REAL_TEST_KEY"
