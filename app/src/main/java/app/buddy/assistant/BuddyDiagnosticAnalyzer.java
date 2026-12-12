package app.buddy.assistant;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Read-only cause analysis over fixed-operation evidence collected by BuddyRuntimeAdapter.
 * It never starts, stops, repairs, or changes a runtime component.
 */
final class BuddyDiagnosticAnalyzer {
    private BuddyDiagnosticAnalyzer() { }

    static String analyze(List<BuddyRuntimeAdapter.Result> environment,
                          List<BuddyRuntimeAdapter.Result> live) {
        StringBuilder out = new StringBuilder("\nAUTOMATED CAUSE ASSESSMENT\n");
        out.append("Mode: read-only; no process or configuration changes.\n");
        Set<String> findings = new LinkedHashSet<>();
        if (environment != null) {
            for (BuddyRuntimeAdapter.Result r : environment) {
                if (r == null) continue;
                String evidence = (r.stdout + "\n" + r.stderr + "\n" + r.internalErrorMessage);
                String lower = evidence.toLowerCase(Locale.ROOT);
                switch (r.operation) {
                    case BUDDY_ENV_SOURCE_AUDIT:
                        if (lower.contains("missing") || lower.contains("not available")) {
                            add(findings, "CONFIRMED | Control Plane credential is missing or cannot be decrypted",
                                    "Impact: Buddy Tunnel startup/authentication is blocked. Evidence: " + compact(evidence)
                                    + " Repair location: in-app Control Plane API Key settings / Android Keystore. "
                                    + "Do not place the key in logs or exported reports.");
                        }
                        break;
                    case BUDDY_MCP_AUTH_PROBE:
                        if (!r.succeeded()) {
                            String kind = lower.contains("http 401") || lower.contains("http 403")
                                    || lower.contains("unauthorized") || lower.contains("bearer token")
                                    ? "authentication/token rejection"
                                    : lower.contains("refused") || lower.contains("connect")
                                    ? "local MCP listener/connectivity failure"
                                    : "authenticated MCP handshake or discovery failure";
                            add(findings, "CONFIRMED | Buddy MCP " + kind,
                                    "Impact: the phone-control MCP cannot be treated as ready. Evidence: "
                                    + compact(evidence) + " Repair location: Buddy MCP host, token store, listener, "
                                    + "or tools/list implementation according to the exact evidence.");
                        }
                        break;
                    case MCP_ENDPOINT_AUDIT:
                        if (lower.contains("config missing")) {
                            add(findings, "CONFIRMED | One or more fixed tunnel profile configurations are missing",
                                    "Impact: the affected profile cannot start with its intended endpoint/channel. Evidence: "
                                    + compact(evidence) + " Repair location: the matching internal profile writer/config migration.");
                        }
                        break;
                    case LEGACY_CONFLICT_AUDIT:
                        if (lower.contains("occupied")) {
                            add(findings, "CONFIRMED | A legacy tunnel/health port conflict is present",
                                    "Impact: the corresponding new profile is deliberately blocked to avoid a duplicate process. "
                                    + "Evidence: " + compact(evidence)
                                    + " Repair location: identify the owner of the reported legacy port; this diagnostic does not stop it.");
                        }
                        break;
                    case TUNNEL_CLIENT_VERSION:
                    case PROOT_RUNTIME:
                    case ALPINE_RELEASE:
                        if (!r.succeeded()) {
                            add(findings, "CONFIRMED | Required embedded runtime prerequisite is unavailable: " + r.operation,
                                    "Impact: dependent REA/tunnel setup may not proceed. Evidence: " + compact(evidence)
                                    + " Repair location: pinned runtime payload installation and integrity checks.");
                        }
                        break;
                    case REA_CHANNEL_LOCAL:
                        if (!r.succeeded()) {
                            add(findings, "CONFIRMED | REA local runtime did not pass its readiness probe",
                                    "Impact: REA channel cannot be considered locally ready; this does not by itself prove the Buddy main tunnel is down. "
                                    + "Evidence: " + compact(evidence)
                                    + " Repair location: REA installer, Node.js/package state, bundled skill/probe, and 207-tool/6-prompt live probe.");
                        }
                        break;
                    case REA_INSTALLER_ARTIFACT_AUDIT:
                        if (lower.contains("backup: parameter not set")) {
                            add(findings, "CONFIRMED | REA installer shell failed on an unset backup variable",
                                    "Impact: staged REA installation/rollback may have stopped before commit. Evidence: "
                                    + compact(evidence) + " Repair location: ReaRuntimeInstaller generated POSIX shell and its EXIT cleanup trap.");
                        } else if (lower.contains("failure marker") || lower.contains("installer log")) {
                            add(findings, "CONFIRMED | Persistent REA installer failure artifacts were found; the underlying cause needs the recorded output",
                                    "Impact: a previous install/repair attempt did not complete cleanly. Evidence: "
                                    + compact(evidence) + " Repair location: the exact installer stage named in the artifact; preserve rollback directories.");
                        }
                        break;
                    default:
                        break;
                }
            }
        }

        if (live != null) {
            for (BuddyRuntimeAdapter.Result r : live) {
                if (r == null || r.stdout == null) continue;
                String value = r.stdout;
                String lower = value.toLowerCase(Locale.ROOT);
                String component = componentFrom(value, r.operation.name());
                if (lower.contains("status=blocked") || lower.contains(": blocked")) {
                    add(findings, "CONFIRMED | " + component + " is BLOCKED by a safety/identity/conflict guard",
                            "Impact: JITI correctly refuses to start, signal, or adopt an unverified process. Evidence: "
                            + compact(value) + " Repair location: process identity, PID marker, or reported legacy conflict. "
                            + "Do not kill the process manually based only on its PID.");
                } else if (lower.contains("status=not_ready") || lower.contains(": not_ready")) {
                    add(findings, "CONFIRMED | " + component + " is running/visible but has not passed readiness",
                            "Impact: process presence is not equivalent to a working MCP/remote tunnel. Evidence: "
                            + compact(value) + " Repair location: the health URL, MCP discovery, or remote accepted-delivery stage named in the detail.");
                } else if (lower.contains("status=running") || lower.contains(": running")) {
                    add(findings, "PROBABLE | " + component + " process exists but full readiness is not yet confirmed",
                            "Impact: do not mark the component READY until health, MCP discovery and delivery checks pass. Evidence: "
                            + compact(value));
                } else if (lower.contains("status=error") || lower.contains(": error")) {
                    add(findings, "CONFIRMED | " + component + " has a recorded runtime error",
                            "Impact and next repair location depend on the exact recorded detail. Evidence: " + compact(value));
                } else if (lower.contains("status=unavailable") || lower.contains(": unavailable")) {
                    add(findings, "CONFIRMED | " + component + " is unavailable or not installed",
                            "Impact: dependent features cannot be verified. Evidence: " + compact(value));
                }
            }
        }

        if (findings.isEmpty()) {
            out.append("No confirmed fault was identified in the collected evidence. This is not a blanket READY claim.\n");
        } else {
            int index = 1;
            for (String finding : findings) out.append(index++).append(". ").append(finding).append("\n");
        }
        out.append("Confidence rules: CONFIRMED means a direct failing status/error was observed; PROBABLE means the evidence shows incomplete readiness but not its root cause.\n");
        out.append("Not inferred: remote Control Plane acceptance, external tunnel delivery, or a cause absent from the captured logs/snapshots.\n");
        out.append("Next safe step: use the named evidence and repair location; no automatic repair was attempted.\n");
        return out.toString();
    }

    private static void add(Set<String> findings, String title, String detail) {
        findings.add(title + "\n   " + detail);
    }

    private static String componentFrom(String value, String fallback) {
        int equals = value.indexOf("status=");
        if (equals > 0) return value.substring(0, equals).trim();
        int colon = value.indexOf(':');
        if (colon > 0) return value.substring(0, colon).trim();
        return fallback;
    }

    private static String compact(String value) {
        String safe = app.jiti.controlcenter.core.SecretRedactor.redact(value == null ? "" : value)
                .replace('\n', ' ').replace('\r', ' ').trim();
        if (safe.length() > 700) safe = safe.substring(0, 700) + " [evidence shortened]";
        return safe.isEmpty() ? "no detail returned" : safe;
    }
}
