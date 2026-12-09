#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

MCP="app/src/main/java/app/buddy/assistant/McpServer.java"
LAUNCHER="app/src/main/java/app/buddy/assistant/RuntimeProcessLauncher.java"
PROFILE="app/src/main/java/app/buddy/assistant/RuntimeProfileWriter.java"
POLICY="app/src/main/java/app/buddy/assistant/RuntimeStartupPolicy.java"
RECOVERY="app/src/main/java/app/buddy/assistant/RuntimeRecoveryPolicy.java"
REA_PROBE="app/src/main/assets/runtime/rea_tools_list_probe.mjs"
LINUX="app/src/main/java/app/buddy/assistant/Linux.java"
SERVICE="app/src/main/java/app/buddy/assistant/BuddyRuntimeService.java"
REA_INSTALLER="app/src/main/java/app/buddy/assistant/ReaRuntimeInstaller.java"
MANIFEST="app/src/main/AndroidManifest.xml"
BRIDGE="app/src/main/assets/runtime/termux-bridge-0.1.3.mjs"
DROID="app/src/main/assets/runtime/droidmcp-filesystem-0.4.0.mjs"

grep -Fq 'PORT = 8766' "$MCP"
grep -Fq '"/readyz".equals(path)' "$MCP"
grep -Fq 'static List<String> commandAt(' "$LINUX"
grep -Fq 'commandAtWithSystem(' "$LINUX"
grep -Fq 'commandAtWithStorage(' "$LINUX"
grep -Fq 'tunnel_6b02e7e420948191a1829df4a5373d20' "$LAUNCHER"
grep -Fq 'tunnel_6ae28b8f01788191b42901f090964502' "$LAUNCHER"
grep -Fq 'tunnel_6af1637e86788191aa429d5518d41938' "$LAUNCHER"
grep -Fq 'channel: rea' "$PROFILE"
grep -Fq 'startBridgeConfigured' "$LAUNCHER"
grep -Fq 'startDroidMcpConfigured' "$LAUNCHER"
grep -Fq 'BUDDY_BRIDGE_REA_ROOT' "$LAUNCHER"
grep -Fq 'BUDDY_ANDROID_PACKAGE' "$LAUNCHER"
grep -Fq 'app.getPackageName()' "$LAUNCHER"
! grep -Fq 'BuildConfig.APPLICATION_ID' "$LAUNCHER"

# HTTP Buddy MCP receives the existing bearer token; stdio helpers do not need HTTP headers.
grep -Fq 'Bearer " + buddyToken' "$LAUNCHER"
stdio_block="$(sed -n '/startStdioConfigured(/,/createProcessBuilder(/p' "$LAUNCHER")"
! printf '%s' "$stdio_block" | grep -Eq 'buddyToken|authHeaderFifo|discoveryHeaderFifo'

grep -Fq 'port != McpServer.PORT' "$SERVICE"
grep -Fq 'hasLegacyMainConflict()' "$SERVICE"
grep -Fq 'hasLegacyBridgeConflict()' "$SERVICE"
grep -Fq 'private boolean hasLegacyBridgeConflict()' "$SERVICE"
grep -Fq 'hasLegacyDroidMcpConflict()' "$SERVICE"
grep -Fq 'RuntimeHelperBootstrap' "$SERVICE"
grep -Fq 'ensureBridgeServer(getApplicationContext())' "$SERVICE"
grep -Fq 'ensureDroidMcpServer(getApplicationContext())' "$SERVICE"
grep -Fq 'private static void ensureHelperServer(' "$REA_INSTALLER"
grep -Fq 'bridgeSupervisor.isMcpDiscovered(6)' "$SERVICE"
grep -Fq 'droidMcpSupervisor.isMcpDiscovered(5)' "$SERVICE"
grep -Fq 'occupied by a different Buddy build' app/src/main/java/app/buddy/assistant/RuntimeSupervisor.java
grep -Fq 'scheduleReaAttempt(0)' "$SERVICE"
grep -Fq '41145' "$SERVICE"
grep -Fq 'static boolean hasLegacyReaConflict()' "$SERVICE"
grep -Fq 'hasLegacyReaConflict()' "$LAUNCHER"
! grep -Fq 'shouldRestartMainToEnableRea' app/src/main/java/app/buddy/assistant/RuntimeStartupPolicy.java
! grep -Fq 'deferMainUntilReaReady' "$SERVICE"
! grep -Fq 'deferMainUntilReaReady' "$POLICY"
grep -Fq 'shouldEnableReaChannel' "$SERVICE"
grep -Fq 'shouldEnableReaChannel' "$POLICY"
grep -Fq 'return reaEnabled && reaRuntimeReady && !legacyReaConflict;' "$POLICY"
grep -Fq 'base Buddy tunnel and independent helpers will continue' "$SERVICE"
grep -Fq 'MAX_ATTEMPTS = 8' "$RECOVERY"
grep -Fq 'canRetry()' "$RECOVERY"
grep -Fq 'peekNextDelayMillis()' "$RECOVERY"
grep -Fq 'RETRY_LIMIT_REACHED' "$SERVICE"
grep -Fq 'private RuntimeRecoveryPolicy bridgeRecovery' "$SERVICE"
grep -Fq 'private RuntimeRecoveryPolicy droidMcpRecovery' "$SERVICE"
grep -Fq 'private RuntimeRecoveryPolicy helperOrchestrationRecovery' "$SERVICE"
grep -Fq 'bridgeRecovery.nextDelayMillis()' "$SERVICE"
grep -Fq 'droidMcpRecovery.nextDelayMillis()' "$SERVICE"
grep -Fq 'orchestrationRetryNeeded' "$SERVICE"
droid_start_line="$(grep -n 'boolean droidReady;' "$SERVICE" | head -n1 | cut -d: -f1)"
bridge_source_line="$(grep -n 'ensureSourceCheckout(getApplicationContext())' "$SERVICE" | head -n1 | cut -d: -f1)"
test "$droid_start_line" -lt "$bridge_source_line"
grep -Fq 'reaRecovery.nextDelayMillis()' "$SERVICE"
grep -Fq 'canRetryAnyHelper()' "$SERVICE"
grep -Fq 'private synchronized void scheduleMainRetry(boolean fromActiveAttempt)' "$SERVICE"
grep -Fq '(mainAttemptRunning && !fromActiveAttempt)' "$SERVICE"
! grep -Fq 'scheduleAttempt(recovery.nextDelayMillis())' "$SERVICE"
grep -Fq 'private boolean mainAttemptRunning;' "$SERVICE"
grep -Fq 'retryScheduled || mainAttemptRunning' "$SERVICE"
grep -Fq 'enqueueMainAttempt(TimeUnit.SECONDS.toMillis(30))' "$SERVICE"
grep -Fq 'private boolean reaAttemptRunning;' "$SERVICE"
grep -Fq 'reaRetryScheduled || reaAttemptRunning' "$SERVICE"
grep -Fq 'private synchronized void enqueueReaAttempt(long delayMs)' "$SERVICE"
grep -Fq 'enqueueReaAttempt(nextHelperDelay)' "$SERVICE"
grep -Fq 'if (executor == null || stopping || retryScheduled || recovery == null) return;' "$SERVICE"
grep -Fq 'recovery.nextDelayMillis()' "$SERVICE"
grep -Fq 'enqueueMainAttempt(delay)' "$SERVICE"
grep -Fq 'private synchronized void scheduleReaProfileReconcile()' "$SERVICE"
grep -Fq 'if (supervisor.isProcessAlive()) supervisor.stop();' "$SERVICE"
grep -Fq 'mainRemoteVerified = false;' "$SERVICE"
grep -Fq 'client.listPrompts()' "$REA_PROBE"
grep -Fq 'prompts.length !== 6' "$REA_PROBE"
grep -Fq 'tools.length !== 207' "$REA_PROBE"
grep -Fq 'client.callTool({ name: "binary_session", arguments: {} })' "$REA_PROBE"
grep -Fq 'static boolean isInstalled(Context context)' "$REA_INSTALLER"
grep -Fq 'static boolean isReady(Context context)' "$REA_INSTALLER"
! grep -Fq 'node --check \"$tmp\"' "$REA_INSTALLER"
test "$(grep -Fc 'node --check \"$src\";' "$REA_INSTALLER")" -eq 2
grep -Fq 'markerValue.equals(verifiedRuntimeMarker)' "$REA_INSTALLER"
grep -Fq 'reaChannelConfigured ? 207 : 0' "$SERVICE"
grep -Fq 'isMcpDiscovered(expectedMainTools)' "$SERVICE"
grep -Fq 'isRemoteConnected(expectedMainTools)' "$SERVICE"
grep -Fq 'isControlPlanePolling(expectedMainTools)' "$SERVICE"
grep -Fq 'ReaRuntimeInstaller.isReady(app)' "$LAUNCHER"

grep -Fq 'android.permission.MANAGE_EXTERNAL_STORAGE' "$MANIFEST"
grep -Fq 'android.permission.FOREGROUND_SERVICE_SPECIAL_USE' "$MANIFEST"
grep -Fq 'android:name=".BuddyRuntimeService"' "$MANIFEST"
grep -Fq 'android:name=".BuddyRuntimeBootReceiver"' "$MANIFEST"
grep -Fq 'android:name=".RuntimeSettingsActivity"' "$MANIFEST"

grep -Fq 'RuntimeCredentialImporter.importPending(this)' app/src/main/java/app/buddy/assistant/BuddyService.java
grep -Fq 'RuntimeCredentialImporter.importPending(app)' app/src/main/java/app/buddy/assistant/BuddyRuntimeBootReceiver.java
grep -Fq 'runtime-import/control-plane-key' app/src/main/java/app/buddy/assistant/RuntimeCredentialImporter.java
grep -Fq 'Secrets.put(context, RuntimeProcessLauncher.API_KEY_SECRET, key)' app/src/main/java/app/buddy/assistant/RuntimeCredentialImporter.java
grep -Fq 'runtime_import_api_key' app/src/main/java/app/buddy/assistant/RuntimeSettingsActivity.java
grep -Fq 'runtime_restore_previous_key' app/src/main/java/app/buddy/assistant/RuntimeSettingsActivity.java
grep -Fq 'control_plane_api_key_backup' app/src/main/java/app/buddy/assistant/RuntimeCredentialImporter.java
grep -Fq 'restorePreviousKey' app/src/main/java/app/buddy/assistant/RuntimeSettingsActivity.java
grep -Fq 'setup_control_plane_key_button' app/src/main/java/app/buddy/assistant/SetupActivity.java
grep -Fq 'runtime_add_api_key' app/src/main/java/app/buddy/assistant/RuntimeSettingsActivity.java
grep -Fq 'RuntimeCredentialImporter.saveDirect(this' app/src/main/java/app/buddy/assistant/RuntimeSettingsActivity.java
grep -Fq 'PasswordTransformationMethod.getInstance()' app/src/main/java/app/buddy/assistant/RuntimeSettingsActivity.java
grep -Fq 'Secrets.put(context, RuntimeProcessLauncher.API_KEY_SECRET, key)' app/src/main/java/app/buddy/assistant/RuntimeCredentialImporter.java
grep -Fq 'setup_control_plane_key_button' app/src/main/java/app/buddy/assistant/SetupActivity.java
! grep -Eq 'ClipboardManager|copySavedApiKey' app/src/main/java/app/buddy/assistant/RuntimeSettingsActivity.java
grep -Fq 'applicationIdSuffix = ".internal"' app/build.gradle.kts
grep -Fq 'android:authorities="${applicationId}.files"' "$MANIFEST"
grep -Fq 'getPackageName() + ".files"' app/src/main/java/app/buddy/assistant/FilesProvider.java
grep -Fq 'app.buddy.assistant.internal' scripts/migrate_buddy_runtime_credentials.sh
grep -Fq 'ENV_FILE="${CONTROL_PLANE_ENV_FILE:-$HOME/.config/rea-tunnel/runtime.env}"' scripts/migrate_buddy_runtime_credentials.sh
grep -Fq 'shared_prefs/buddy.xml' scripts/migrate_buddy_runtime_credentials.sh
! grep -Fq 'shared_prefs/prefs.xml' scripts/migrate_buddy_runtime_credentials.sh
grep -Fq 'bg_shell bg_shell_ask dev bg_default' scripts/migrate_buddy_runtime_credentials.sh
! grep -Fq 'ENV_FILE="${CONTROL_PLANE_ENV_FILE:-$HOME/.config/termux-bridge/runtime.env}"' scripts/migrate_buddy_runtime_credentials.sh

# The migration path must not print or trace credential values.
bash -n scripts/migrate_buddy_runtime_credentials.sh
! grep -Eq 'set -x|echo "\$control_key"|echo "\$token"' scripts/migrate_buddy_runtime_credentials.sh

node --check "$BRIDGE"
node --check "$DROID"
node --check scripts/mcp_stdio_smoke.mjs
node --check app/src/main/assets/runtime/rea_tools_list_probe.mjs

! grep -Eq 'name:[[:space:]]*"(write_file|delete_file|move_file|copy_file)"' "$DROID"
grep -Fq 'Path escapes the configured read-only root' "$DROID"
grep -Fq 'shell: false' "$BRIDGE"
grep -Fq 'args.confirmed !== true' "$BRIDGE"
! grep -Fq 'TERMUX_BRIDGE_REA_ROOT' "$BRIDGE"

# Verify committed helper payloads against the installer-pinned SHA-256 values.
test "$(sha256sum "$BRIDGE" | awk '{print $1}')" = "de8b033446e82b3e54570d681151cae5a8df2ef16e22f5d9bcc2757ecd0bb292"
test "$(sha256sum "$DROID" | awk '{print $1}')" = "75156254216e1b524d9e5eaac03fe113b432529a9bd1009e8698558c8d03a265"
test "$(sha256sum app/src/main/assets/runtime/rea-package-lock.json | awk '{print $1}')" = "0482085372c563c99b32519f51339eb280adc2bd83efdba6a8efd7cd4a49e9f0"
test "$(sha256sum app/src/main/assets/runtime/rea_tools_list_probe.mjs | awk '{print $1}')" = "f07c976c693e933a7c8b7e418fb609e1c4f7be231c0381bc81f31e5aa5368ec4"

echo "Buddy internal runtime source and asset checks passed."
