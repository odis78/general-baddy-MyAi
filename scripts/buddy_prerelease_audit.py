#!/usr/bin/env python3
"""Static architecture gate for the Buddy Test227 pre-release pipeline."""
from pathlib import Path
import hashlib
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
def read(path):
    p = ROOT / path
    if not p.is_file():
        raise AssertionError(f"required source file missing: {path}")
    return p.read_text(encoding="utf-8")

def require(condition, message):
    if not condition:
        raise AssertionError(message)

gradle = read("app/build.gradle.kts")
mcp = read("app/src/main/java/app/buddy/assistant/McpServer.java")
runtime = read("app/src/main/java/app/buddy/assistant/BuddyRuntimeService.java")
supervisor = read("app/src/main/java/app/buddy/assistant/RuntimeSupervisor.java")
launcher = read("app/src/main/java/app/buddy/assistant/RuntimeProcessLauncher.java")
installer = read("app/src/main/java/app/buddy/assistant/ReaRuntimeInstaller.java")
health = read("app/src/main/java/app/buddy/assistant/RuntimeHealthProbe.java")
workflow = read(".github/workflows/test227.yml")

# One app-owned MCP listener. Keep it separate from the historical variants.
gradle_ports = re.findall(r'buildConfigField\("int",\s*"MCP_PORT",\s*"(\d+)"\)', gradle)
java_ports = re.findall(r'static final int PORT\s*=\s*(\d+)\s*;', mcp)
require(gradle_ports == ["18770"], f"expected one Test227 MCP port 18770, got {gradle_ports}")
require(java_ports == ["18770"], f"McpServer port must match 18770, got {java_ports}")
require("8766" not in gradle and "8766" not in mcp, "legacy shared port 8766 reintroduced")

# Exactly one supervisor implementation; the service owns one supervisor per distinct runtime.
require("final class RuntimeSupervisor" in supervisor, "single RuntimeSupervisor implementation missing")
supervisor_declarations = [p for p in (ROOT / "app/src/main/java").rglob("*.java")
                          if "class RuntimeSupervisor" in p.read_text(encoding="utf-8")]
require(len(supervisor_declarations) == 1, f"duplicate supervisor implementations: {supervisor_declarations}")
require("synchronized boolean start()" in supervisor and "synchronized void stop()" in supervisor,
        "supervisor start/stop lifecycle methods missing")
require("destroy()" in supervisor and "waitFor(STOP_TIMEOUT_MS" in supervisor,
        "supervisor must attempt graceful stop and bounded wait before force termination")
require("private final Process" in supervisor or "Process tunnelProcess" in supervisor,
        "RuntimeSupervisor must own the exact Process handle")
require("tunnelProcess.isAlive()" in supervisor, "supervisor must verify the owned process is alive")
require("preserveOrRejectExistingSupervisor" in launcher,
        "launcher must validate existing PID/supervisor ownership before reuse")
require("supervisorPid.delete()" not in launcher,
        "launcher must not blindly delete a possibly foreign PID file")
require("kill -9" not in launcher and "kill -9" not in runtime,
        "runtime must not kill processes by stale PID alone")
require(runtime.count("new RuntimeSupervisor(") == 3,
        "BuddyRuntimeService must own exactly REA, Bridge and DroidMCP supervisors")

# Process recovery is serialized and bounded, with separate helper-channel switches.
require("ScheduledExecutorService" in runtime and "helperExecutor" in runtime,
        "serialized helper recovery executor missing")
require("attemptReaStart" in runtime, "REA recovery path missing")
require("startBridgeConfigured" in runtime and "startDroidMcpConfigured" in runtime,
        "Bridge/DroidMCP configured launch paths missing")
require("hasLegacyBridgeConflict" in runtime, "legacy port conflict guard missing")
legacy_port_arrays = re.findall(r'int\[\] legacyPorts = \{([^}]+)\}', runtime)
require(len(legacy_port_arrays) >= 2, "expected legacy-port conflict registries for helper runtimes")
for group in legacy_port_arrays:
    ports = {int(value.strip()) for value in group.split(",")}
    require(18770 not in ports, "Test227 MCP port collides with a legacy runtime port")
require("preserveOrRejectExistingSupervisor" in launcher, "PID ownership guard missing")

# Readiness must mean protocol-level checks, not just a listening TCP socket.
require('"initialize"' in health and '"tools/list"' in health,
        "MCP initialize/tools/list probes are required")
require("serverInfo" in health, "MCP server identity must be checked")
require('"read_screen".equals(name)' in health and '"tap".equals(name)' in health
        and '"phone_shell".equals(name)' in health,
        "full phone-control catalog is not part of readiness")

# Runtime readiness is independent of the source checkout's Git metadata.
ready = installer.split("static boolean isReady", 1)[1].split("private static String readRuntimeMarker", 1)[0]
require("/root/rea-source" not in ready and "git " not in ready,
        "installed REA runtime readiness must not depend on Git metadata")

# Pin and verify the full original REA runtime and the two helper servers.
lock = ROOT / "app/src/main/assets/runtime/rea-package-lock.json"
require(lock.is_file(), "REA 6.5.0 package lock missing")
lock_hash = hashlib.sha256(lock.read_bytes()).hexdigest()
expected_lock = re.search(r'REA_LOCK_SHA256\s*=\s*"([0-9a-f]{64})"', installer)
require(expected_lock and expected_lock.group(1) == lock_hash,
        f"REA lock digest mismatch: file={lock_hash}")
for name, digest in [
    ("termux-bridge-0.1.3.mjs", "de8b033446e82b3e54570d681151cae5a8df2ef16e22f5d9bcc2757ecd0bb292"),
    ("droidmcp-filesystem-0.4.0.mjs", "75156254216e1b524d9e5eaac03fe113b432529a9bd1009e8698558c8d03a265"),
]:
    asset = ROOT / "app/src/main/assets/runtime" / name
    require(asset.is_file(), f"missing bundled helper asset {name}")
    actual = hashlib.sha256(asset.read_bytes()).hexdigest()
    require(actual == digest, f"{name} digest mismatch: {actual}")

# Source pin, Alpine smoke and real stdio MCP protocol tests are mandatory prerequisites.
require("rea-agents-6.5.0" in workflow and "3b79af28e80785afce9f5998d8f03289402a1847" in workflow,
        "pinned original REA source tag/commit missing from CI")
for token in ["git -C /root/rea-source fsck --full",
              "mcp_stdio_smoke.mjs bridge", "mcp_stdio_smoke.mjs droidmcp",
              "verify_rea_mcp_doctor.mjs", "rea_tools_list_probe.mjs"]:
    require(token in workflow, f"required REA/MCP CI check missing: {token}")

print("BUDDY_ARCHITECTURE_AUDIT=PASS")
print(f"MCP_PORT={java_ports[0]}")
print(f"REA_LOCK_SHA256={lock_hash}")
print("SUPERVISORS=REA,Bridge,DroidMCP")
print("MCP_READINESS=initialize,serverInfo,tools/list,phone-control-catalog")
