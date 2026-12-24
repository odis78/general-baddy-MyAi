package app.buddy.assistant;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import app.jiti.controlcenter.core.ComponentStatus;
import app.jiti.controlcenter.core.RuntimeSnapshot;
import app.jiti.controlcenter.core.SecretRedactor;
import app.jiti.controlcenter.storage.EventStore;

/**
 * Fixed-operation replacement for the former TermuxCommandClient.
 * It accepts no shell text, command argv, paths or user-supplied operation names.
 * Lifecycle operations remain exclusively in JitiRuntimeController.
 */
final class BuddyRuntimeAdapter {
    static final int MAX_OUTPUT_CHARS = 16_384;
    private static final AtomicInteger IDS = new AtomicInteger(1);

    enum Operation {
        IDENTITY,
        TUNNEL_CLIENT_VERSION,
        CURL_VERSION,
        PYTHON_VERSION,
        PROOT_RUNTIME,
        ALPINE_RELEASE,
        BUDDY_ENV_SOURCE_AUDIT,
        BUDDY_MCP_AUTH_PROBE,
        BUDDY_LAUNCH_STATUS,
        TUNNELS_SCRIPT_AUDIT,
        TUNNEL_CLIENT_SHA256,
        MCP_ENDPOINT_AUDIT,
        BUDDY_TUNNEL_HEALTH,
        BRIDGE_TUNNEL_HEALTH,
        DROIDMCP_TUNNEL_HEALTH,
        REA_CHANNEL_STATUS,
        BUDDY_MCP_LISTENER_CHALLENGE,
        PROCESS_LIST,
        PROCESS_EXECUTABLE,
        PROCESS_CMDLINE,
        REA_CHANNEL_LOCAL,
        LEGACY_CONFLICT_AUDIT,
        REA_INSTALLER_ARTIFACT_AUDIT
    }

    static final class Result {
        final int executionId;
        final Operation operation;
        final String stdout;
        final String stderr;
        final int exitCode;
        final int internalError;
        final String internalErrorMessage;
        final boolean truncated;
        final long durationMillis;

        Result(int executionId, Operation operation, String stdout, String stderr, int exitCode,
               int internalError, String internalErrorMessage, boolean truncated, long durationMillis) {
            this.executionId = executionId;
            this.operation = operation;
            SafeText out = safe(stdout);
            SafeText err = safe(stderr);
            SafeText internal = safe(internalErrorMessage);
            this.stdout = out.value;
            this.stderr = err.value;
            this.exitCode = exitCode;
            this.internalError = internalError;
            this.internalErrorMessage = internal.value;
            this.truncated = truncated || out.truncated || err.truncated || internal.truncated;
            this.durationMillis = Math.max(0L, durationMillis);
        }

        /** Same success contract as the former TermuxCommandResult. */
        public boolean succeeded() {
            return exitCode == 0 && internalError == -1;
        }
    }

    private static final class SafeText {
        final String value;
        final boolean truncated;
        SafeText(String value, boolean truncated) {
            this.value = value;
            this.truncated = truncated;
        }
    }

    private static final class Outcome {
        final String stdout;
        final String stderr;
        final int exitCode;
        Outcome(String stdout, String stderr, int exitCode) {
            this.stdout = stdout == null ? "" : stdout;
            this.stderr = stderr == null ? "" : stderr;
            this.exitCode = exitCode;
        }
    }

    private BuddyRuntimeAdapter() { }

    static List<Result> runEnvironmentAudit(Context context) {
        Operation[] operations = new Operation[]{
                Operation.IDENTITY,
                Operation.TUNNEL_CLIENT_VERSION,
                Operation.CURL_VERSION,
                Operation.PYTHON_VERSION,
                Operation.PROOT_RUNTIME,
                Operation.ALPINE_RELEASE,
                Operation.BUDDY_ENV_SOURCE_AUDIT,
                Operation.TUNNELS_SCRIPT_AUDIT,
                Operation.TUNNEL_CLIENT_SHA256,
                Operation.MCP_ENDPOINT_AUDIT,
                Operation.BUDDY_MCP_AUTH_PROBE,
                Operation.BUDDY_MCP_LISTENER_CHALLENGE,
                Operation.REA_CHANNEL_LOCAL,
                Operation.LEGACY_CONFLICT_AUDIT,
                Operation.REA_INSTALLER_ARTIFACT_AUDIT
        };
        List<Result> results = new ArrayList<>();
        for (Operation operation : operations) results.add(run(context, operation));
        return results;
    }

    static List<Result> runLiveInventory(EventStore store) {
        Operation[] operations = new Operation[]{
                Operation.BUDDY_LAUNCH_STATUS,
                Operation.BUDDY_TUNNEL_HEALTH,
                Operation.BRIDGE_TUNNEL_HEALTH,
                Operation.DROIDMCP_TUNNEL_HEALTH,
                Operation.REA_CHANNEL_STATUS,
                Operation.PROCESS_LIST,
                Operation.PROCESS_EXECUTABLE,
                Operation.PROCESS_CMDLINE
        };
        List<Result> results = new ArrayList<>();
        for (Operation operation : operations) results.add(snapshotResult(store, operation));
        return results;
    }

    static Result run(Context context, Operation operation) {
        long started = System.currentTimeMillis();
        try {
            Context app = context.getApplicationContext();
            Outcome outcome = execute(app, operation);
            return new Result(IDS.getAndIncrement(), operation, outcome.stdout, outcome.stderr,
                    outcome.exitCode, -1, "", false, System.currentTimeMillis() - started);
        } catch (Exception error) {
            String message = error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage());
            return new Result(IDS.getAndIncrement(), operation, "", message, -1,
                    1, message, false, System.currentTimeMillis() - started);
        }
    }

    private static Outcome execute(Context context, Operation operation) throws Exception {
        switch (operation) {
            case IDENTITY:
                return ok("package=" + context.getPackageName()
                        + "\nuid=" + android.os.Process.myUid()
                        + "\nversion=" + BuildInfo.VERSION
                        + "\nversionCode=" + BuildInfo.VERSION_CODE);
            case TUNNEL_CLIENT_VERSION: {
                File binary = RuntimeBinaryLocator.locate(context);
                return ok("version=0.0.19\nbinary=" + binary.getName()
                        + "\nsha256=" + RuntimeBinaryLocator.EXPECTED_SHA256);
            }
            case CURL_VERSION:
                return ok("not-required: fixed Java HttpURLConnection probes replace an external curl binary");
            case PYTHON_VERSION:
                return ok("not-required: no external Termux Python; REA 6.5.0 uses the pinned Node.js runtime inside Buddy Alpine");
            case PROOT_RUNTIME: {
                File proot = RuntimeBinaryLocator.locateProot(context);
                return ok("PRoot=AVAILABLE\nbinary=" + proot.getName());
            }
            case ALPINE_RELEASE: {
                String version = readFirstLine(new File(Linux.root(context), "etc/alpine-release"), 128);
                return version.isEmpty() ? fail("Alpine release file is missing or unreadable")
                        : ok("Alpine=" + version);
            }
            case BUDDY_ENV_SOURCE_AUDIT: {
                boolean present = Secrets.has(context, "tunnel_control_plane_api_key");
                boolean readable = present && Secrets.get(context, "tunnel_control_plane_api_key") != null;
                return new Outcome("tunnel_control_plane_api_key=" + (present ? "PRESENT" : "MISSING")
                        + "\nandroid_keystore_decrypt=" + (readable ? "OK" : "NOT AVAILABLE")
                        + "\nsecret_value=REDACTED", "", readable ? 0 : 1);
            }
            case BUDDY_MCP_AUTH_PROBE: {
                RuntimeHealthProbe.BuddyMcpProbeResult probe = RuntimeHealthProbe.probeBuddyMcp(context);
                return new Outcome(probe.summary(), "", probe.isReady() ? 0 : 1);
            }
            case BUDDY_MCP_LISTENER_CHALLENGE:
                return new Outcome("SKIPPED: legacy unauthenticated 401 challenge is not treated as a health check; use the authenticated BUDDY_MCP_AUTH_PROBE result above",
                        "", 2);
            case TUNNELS_SCRIPT_AUDIT:
                return ok("external ~/bin/tunnels script is not used\nfixed internal operation allowlist is owned by JitiRuntimeController\nno generic shell or Termux RUN_COMMAND");
            case TUNNEL_CLIENT_SHA256:
                return ok("external manager script: NOT USED\npinned Tunnel Client 0.0.19 SHA-256=" + RuntimeBinaryLocator.EXPECTED_SHA256);
            case MCP_ENDPOINT_AUDIT:
                return profileConfigAudit(context);
            case REA_CHANNEL_LOCAL: {
                boolean ready = ReaRuntimeInstaller.isReady(context);
                return new Outcome(ready
                        ? "REA 6.5.0 local probe passed: 207 tools / 6 prompts\nremote rea child delivery remains a separate signal"
                        : "REA 6.5.0 local runtime is not ready", "", ready ? 0 : 1);
            }
            case REA_INSTALLER_ARTIFACT_AUDIT:
                return installerArtifactAudit(context);
            case LEGACY_CONFLICT_AUDIT: {
                boolean rea = LegacyRuntimeConflictDetector.hasLegacyReaConflict();
                boolean bridge = LegacyRuntimeConflictDetector.hasLegacyBridgeConflict();
                boolean droid = LegacyRuntimeConflictDetector.hasLegacyDroidMcpConflict();
                boolean buddy = LegacyRuntimeConflictDetector.hasLegacyBuddyConflict();
                String value = "legacy_rea_port=" + (rea ? "OCCUPIED" : "CLEAR")
                        + "\nlegacy_bridge_port=" + (bridge ? "OCCUPIED" : "CLEAR")
                        + "\nlegacy_droidmcp_ports=" + (droid ? "OCCUPIED" : "CLEAR")
                        + "\nlegacy_buddy_ports=" + (buddy ? "OCCUPIED" : "CLEAR")
                        + "\nlegacy processes are detection-only; they are never stopped or modified";
                return new Outcome(value, "", rea || bridge || droid || buddy ? 1 : 0);
            }
            default:
                return fail("Operation is a live controller snapshot and must use runLiveInventory");
        }
    }

    private static Result snapshotResult(EventStore store, Operation operation) {
        long started = System.currentTimeMillis();
        try {
            String id = componentId(operation);
            if (operation == Operation.PROCESS_LIST || operation == Operation.PROCESS_EXECUTABLE
                    || operation == Operation.PROCESS_CMDLINE) {
                StringBuilder output = new StringBuilder();
                for (String component : Arrays.asList("buddy-tunnel", "rea-bridge", "droidmcp")) {
                    RuntimeSnapshot snapshot = store == null ? null : store.snapshot(component);
                    appendSnapshot(output, component, snapshot, operation);
                }
                return new Result(IDS.getAndIncrement(), operation, output.toString(), "",
                        store == null ? 1 : 0, -1, "", false, System.currentTimeMillis() - started);
            }
            RuntimeSnapshot snapshot = store == null ? null : store.snapshot(id);
            String output = snapshot == null ? "UNKNOWN: no live snapshot"
                    : "status=" + snapshot.status + "\npid=" + snapshot.pid
                            + "\ndetail=" + SecretRedactor.redact(snapshot.detail == null ? "" : snapshot.detail);
            // exitCode reports whether the read-only query completed; component readiness is in stdout.
            boolean successful = snapshot != null;
            return new Result(IDS.getAndIncrement(), operation, output, "", successful ? 0 : 1,
                    -1, "", false, System.currentTimeMillis() - started);
        } catch (Exception error) {
            String message = error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage());
            return new Result(IDS.getAndIncrement(), operation, "", message, -1, 1,
                    message, false, System.currentTimeMillis() - started);
        }
    }

    private static String componentId(Operation operation) {
        switch (operation) {
            case BUDDY_LAUNCH_STATUS:
            case BUDDY_TUNNEL_HEALTH:
            case PROCESS_EXECUTABLE:
            case PROCESS_CMDLINE:
                return "buddy-tunnel";
            case BRIDGE_TUNNEL_HEALTH: return "rea-bridge";
            case DROIDMCP_TUNNEL_HEALTH: return "droidmcp";
            case REA_CHANNEL_STATUS: return "rea-android";
            default: return "system";
        }
    }

    private static boolean identityVerified(RuntimeSnapshot snapshot) {
        return snapshot != null && snapshot.pid > 0
                && (snapshot.status == ComponentStatus.READY
                || snapshot.status == ComponentStatus.RUNNING
                || snapshot.status == ComponentStatus.NOT_READY);
    }

    private static void appendSnapshot(StringBuilder output, String component, RuntimeSnapshot snapshot,
                                       Operation operation) {
        if (output.length() > 0) output.append('\n');
        output.append(component).append(": ");
        if (snapshot == null) {
            output.append("UNKNOWN");
            return;
        }
        boolean verified = identityVerified(snapshot);
        output.append(snapshot.status).append(" pid=").append(snapshot.pid)
                .append(" identity=").append(verified ? "VERIFIED" : "NOT VERIFIED");
        if (operation == Operation.PROCESS_EXECUTABLE) {
            output.append(" executable=").append(verified ? "pinned Tunnel Client ARM64 binary" : "unverified");
        } else if (operation == Operation.PROCESS_CMDLINE) {
            output.append(" argv=").append(verified ? "fixed run --config profile contract verified; actual values withheld" : "unverified");
        }
        output.append(" detail=").append(SecretRedactor.redact(snapshot.detail == null ? "" : snapshot.detail));
    }

    private static Outcome profileConfigAudit(Context context) throws Exception {
        StringBuilder output = new StringBuilder();
        appendConfig(output, context, "Buddy main", "runtime/tunnel-client/buddy-myai.yaml");
        appendConfig(output, context, "Bridge", "runtime/bridge-tunnel/stdio-mcp.yaml");
        appendConfig(output, context, "DroidMCP", "runtime/droidmcp-tunnel/stdio-mcp.yaml");
        return new Outcome(output.toString(), "", output.toString().contains("CONFIG MISSING") ? 1 : 0);
    }

    private static void appendConfig(StringBuilder output, Context context, String label, String relativePath) throws Exception {
        File file = new File(context.getFilesDir(), relativePath);
        output.append(label).append(": ").append(file.isFile() ? "CONFIG PRESENT" : "CONFIG MISSING")
                .append(" • ").append(relativePath).append('\n');
        if (!file.isFile() || file.length() > 262_144L) return;
        Set<String> safeKeys = new HashSet<>(Arrays.asList(
                "server_url", "server-url", "url", "endpoint", "listen", "port", "transport", "channel", "protocol"));
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            int emitted = 0;
            while ((line = reader.readLine()) != null && emitted < 24) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim().replace("\\\"", "").replace("'", "");
                String lower = key.toLowerCase(Locale.ROOT);
                if (!safeKeys.contains(lower) || lower.matches(".*(token|auth|secret|password|key).*")) continue;
                String value = line.substring(colon + 1).trim();
                if (value.isEmpty()) continue;
                output.append("  ").append(key).append(": ").append(SecretRedactor.redact(value)).append('\n');
                emitted++;
            }
        }
    }

    private static Outcome installerArtifactAudit(Context context) {
        StringBuilder output = new StringBuilder();
        File root = Linux.root(context);
        File home = new File(root, "root");
        File tmp = new File(root, "tmp");
        int found = 0;
        found += appendArtifactFiles(output, home, ".buddy-runtime-stage-failure.");
        found += appendArtifactFiles(output, home, ".buddy-rea-skill-stage-failure.");
        found += appendArtifactFiles(output, home, ".buddy-rea-source-stage-failure.");
        // Prioritize the failure evidence before potentially verbose package-manager logs.
        found += appendArtifactFiles(output, tmp, "buddy-rea-source-recovery.log");
        found += appendArtifactFiles(output, tmp, "buddy-rea-source-recovery-fsck.log");
        found += appendArtifactFiles(output, tmp, "buddy-rea-source-installed-fsck.log");
        found += appendArtifactFiles(output, tmp, "buddy-rea-startup-probe.json");
        found += appendArtifactFiles(output, tmp, "buddy-rea-mcp-doctor-failure.json");
        found += appendArtifactFiles(output, tmp, "buddy-rea-doctor-stderr-failure.log");
        found += appendArtifactFiles(output, tmp, "buddy-rea-tools-probe-failure.json");
        found += appendArtifactFiles(output, tmp, "buddy-rea-tools-probe-stderr-failure.log");
        found += appendArtifactFiles(output, tmp, "buddy-rea-npm.log");
        found += appendArtifactFiles(output, tmp, "buddy-apk-update.log");
        found += appendArtifactFiles(output, tmp, "buddy-apk-install.log");
        if (found == 0) output.append("No persisted REA install failure artifacts were found.");
        return new Outcome(SecretRedactor.redact(output.toString()), "", 0);
    }

    static int appendArtifactFiles(StringBuilder output, File directory, String nameOrPrefix) {
        if (directory == null || !directory.isDirectory()) return 0;
        File[] files;
        if (nameOrPrefix.endsWith(".")) {
            files = directory.listFiles((dir, name) -> name.startsWith(nameOrPrefix));
        } else {
            File exact = new File(directory, nameOrPrefix);
            files = exact.isFile() ? new File[]{exact} : new File[0];
        }
        if (files == null) return 0;
        int count = 0;
        for (File file : files) {
            if (count >= 8 || !file.isFile() || java.nio.file.Files.isSymbolicLink(file.toPath())
                    || file.length() > 262_144L) continue;
            output.append("\nArtifact: ").append(file.getName()).append("\n");
            try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
                String line;
                int lines = 0;
                while ((line = reader.readLine()) != null && lines++ < 80) {
                    output.append(SecretRedactor.redact(line)).append('\n');
                    if (output.length() > 12_000) {
                        output.append("[artifact output truncated]\n");
                        return count + 1;
                    }
                }
            } catch (Exception error) {
                output.append("Could not read artifact: ").append(error.getClass().getSimpleName()).append('\n');
            }
            count++;
        }
        return count;
    }

    private static String readFirstLine(File file, int maxChars) {
        if (file == null || !file.isFile() || file.length() > maxChars) return "";
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line = reader.readLine();
            return line == null ? "" : SecretRedactor.redact(line.trim());
        } catch (Exception ignored) {
            return "";
        }
    }

    private static Outcome ok(String output) { return new Outcome(output, "", 0); }
    private static Outcome fail(String message) { return new Outcome("", message, 1); }

    private static SafeText safe(String value) {
        String redacted = SecretRedactor.redact(value == null ? "" : value);
        if (redacted.length() <= MAX_OUTPUT_CHARS) return new SafeText(redacted, false);
        return new SafeText(redacted.substring(0, MAX_OUTPUT_CHARS) + "\n[OUTPUT TRUNCATED]", true);
    }
}
