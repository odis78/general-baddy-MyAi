#!/usr/bin/env bash
set -euo pipefail

GT="app/src/main/java/app/buddy/assistant/gt"
test -s "$GT/ComponentRegistry.java"
test -s "$GT/DependencyPlanner.java"
test -s "$GT/RecoveryPolicy.java"
test -s "$GT/CircuitBreaker.java"
test -s "$GT/CommandGate.java"
test -s "$GT/GTControlCenter.java"
test -s "$GT/storage/EventStore.java"

# The GT policy/runtime core must not call Termux or RUN_COMMAND.
if grep -R -nE 'com\\.termux|RUN_COMMAND|TERMUX_PACKAGE|RunCommandService' "$GT"; then
  echo "GT core still contains a Termux runtime dependency" >&2
  exit 1
fi

# Active internal topology is Buddy + Bridge + DroidMCP. REA is embedded in Buddy.
for id in profile-buddy profile-bridge profile-droidmcp; do
  grep -Fq "\"$id\"" "$GT/ComponentRegistry.java"
done
if grep -Eq '"(profile-rea|remote-rea)"' "$GT/ComponentRegistry.java"; then
  echo "REA must remain a channel inside the Buddy profile, not a fourth tunnel" >&2
  exit 1
fi
grep -Fq 'rea-channel' "$GT/ComponentRegistry.java"
grep -Fq 'tunnel_6b0070cbe1508191b1b1463fa6ffeaa2' "$GT/ComponentRegistry.java"
for id in \
  tunnel_6b02e7e420948191a1829df4a5373d20 \
  tunnel_6ae28b8f01788191b42901f090964502 \
  tunnel_6af1637e86788191aa429d5518d41938; do
  grep -Fq "$id" "$GT/ComponentRegistry.java"
done

grep -Fq 'profile-bridge", "profile-droidmcp' "$GT/ComponentRegistry.java"

# Mirror the topology invariant in the executable Tunnel Client profile registry.
PROFILE="app/src/main/java/app/buddy/assistant/gt/GTProfileSpec.java"
test -s "$PROFILE"
grep -Fq 'LEGACY_REA_TUNNEL_ID' "$PROFILE"
grep -Fq 'profile-buddy' "$PROFILE"
grep -Fq 'profile-bridge' "$PROFILE"
grep -Fq 'profile-droidmcp' "$PROFILE"
if grep -Eq '"profile-rea"|"profile-rea"|"--profile-file"' "$PROFILE"; then
  echo "GTProfileSpec must not activate a separate REA tunnel profile" >&2
  exit 1
fi
grep -Fq 'reaUsesBuddyProfileInsteadOfFourthTunnel' app/src/test/java/app/buddy/assistant/RuntimeProcessLauncherTest.java
grep -Fq 'exposesExactlyThreeActiveRemoteProfiles' app/src/test/java/app/buddy/assistant/gt/GTProfileSpecTest.java
grep -Fq 'CommandGate.locked()' "$GT/GTControlCenter.java"
grep -Fq 'SecretRedactor.redact' "$GT/DiagnosticEvent.java"
grep -Fq 'SecretRedactor.redact' "$GT/RuntimeSnapshot.java"

echo "GT_CONTROL_CENTER_STATIC_AUDIT=PASS"
