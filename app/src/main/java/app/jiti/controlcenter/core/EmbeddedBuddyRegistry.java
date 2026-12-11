package app.jiti.controlcenter.core;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Adapts JITI's original 44-entry inventory to the single-app Buddy runtime boundary. */
public final class EmbeddedBuddyRegistry {
    private EmbeddedBuddyRegistry() { }

    public static ComponentRegistry create() {
        ComponentRegistry original = ComponentRegistry.historicalBaseline();
        List<ComponentSpec> adapted = new ArrayList<>();
        for (ComponentSpec source : original.all()) {
            Set<String> dependencies = new LinkedHashSet<>();
            for (String dependency : source.dependencies) {
                if ("termux".equals(dependency) || "termux-curl".equals(dependency)
                        || "termux-python".equals(dependency) || "termux-api".equals(dependency)
                        || "termux-boot".equals(dependency)) {
                    dependencies.add("buddy-linux");
                } else if ("termux-run-command".equals(dependency)) {
                    dependencies.add("jiti-control-center");
                } else {
                    dependencies.add(dependency);
                }
            }

            String title = source.title;
            String category = source.category;
            String detail = source.detail;
            EvidenceStatus evidence = source.evidence;
            if (isLegacyTermux(source.id)) {
                title = "Legacy reference: " + source.title;
                detail = "Retained for audit/conflict detection only. Buddy does not install, launch, or depend on Termux.";
                evidence = EvidenceStatus.UNVERIFIED;
            }
            if ("jiti-monitor-service".equals(source.id)) {
                title = "JITI foreground monitor";
                detail = "Separate user-started specialUse foreground service; owns 60-second monitoring, notification and bounded WakeLock, never runtime process launch/stop.";
                evidence = EvidenceStatus.UNVERIFIED;
            } else if ("tunnels-manager".equals(source.id)) {
                title = "JITI embedded process controller";
                detail = "Single lifecycle owner inside Buddy; fixed operation IDs, no generic shell or Termux RUN_COMMAND.";
            } else if ("rea-android".equals(source.id)) {
                title = "REA MCP channel inside Buddy main tunnel";
                category = "MCP channel";
                detail = "REA 6.5.0 is a stdio channel named rea, not a separate fourth Tunnel Client profile; live target 207 tools / 6 prompts.";
            } else if ("remote-tunnel-rea".equals(source.id)) {
                title = "Legacy REA-Termux-Android identity";
                category = "Legacy conflict identity";
                detail = "Conflict/reference identity only. Never started by the embedded Buddy runtime.";
                evidence = EvidenceStatus.UNVERIFIED;
            } else if ("buddy-app".equals(source.id)) {
                title = "Buddy 2.7.2 Android app";
                detail = "Clean upstream Buddy base; existing features remain the host application.";
            } else if ("buddy-accessibility".equals(source.id)) {
                title = "BuddyService (single Accessibility + MCP host)";
                detail = "The existing Buddy AccessibilityService is reused; no separate JITI accessibility service is declared.";
            } else if ("buddy-mcp".equals(source.id)) {
                detail = "Hosted inside BuddyService; 127.0.0.1:8766; Bearer authentication required; 8765 retained for compatibility.";
            } else if ("buddy-mcp-auth".equals(source.id)) {
                detail = "Fixed authenticated initialize/tools/list/ping probe; no Termux or shell adapter; secret values never returned.";
            }
            switch (source.id) {
                case "termux":
                case "termux-run-command":
                case "termux-curl":
                case "termux-python":
                case "termux-api":
                case "termux-boot":
                    // Historical inventory only; no active component depends on Termux.
                    dependencies.clear();
                    break;
                case "jiti-monitor-service":
                    dependencies.clear();
                    dependencies.add("jiti-control-center");
                    dependencies.add("jiti-event-store");
                    break;
                case "tunnel-client":
                    dependencies.clear();
                    dependencies.add("buddy-app");
                    break;
                case "tunnels-manager":
                    dependencies.clear();
                    dependencies.add("buddy-app");
                    dependencies.add("tunnel-client");
                    dependencies.add("buddy-mcp");
                    break;
                case "mcp-endpoint-audit":
                    dependencies.clear();
                    dependencies.add("jiti-control-center");
                    break;
                case "buddy-mcp-auth":
                    dependencies.clear();
                    dependencies.add("buddy-mcp");
                    break;
                case "buddy-tunnel":
                    dependencies.clear();
                    dependencies.add("tunnel-client");
                    dependencies.add("buddy-mcp");
                    dependencies.add("remote-tunnel-buddy");
                    break;
                case "rea-bridge":
                    dependencies.clear();
                    dependencies.add("buddy-linux");
                    dependencies.add("tunnel-client");
                    dependencies.add("remote-tunnel-bridge");
                    title = "REA Bridge 0.1.3";
                    detail = "Embedded stdio MCP profile under Buddy Alpine/PRoot; fixed internal config, PID identity and dynamic health evidence.";
                    break;
                case "droidmcp":
                    dependencies.clear();
                    dependencies.add("buddy-linux");
                    dependencies.add("tunnel-client");
                    dependencies.add("remote-tunnel-droidmcp");
                    detail = "Embedded read-only DroidMCP stdio profile; fixed internal config, PID identity and dynamic health evidence; Android all-files permission required.";
                    break;
                case "rea-android":
                    dependencies.clear();
                    dependencies.add("buddy-linux");
                    dependencies.add("rea-mcp");
                    break;
                case "rea-mcp":
                case "bridge-mcp":
                case "droidmcp-server":
                    dependencies.clear();
                    dependencies.add("buddy-linux");
                    break;
                default:
                    break;
            }
            boolean controllable = source.controllable || "buddy-tunnel".equals(source.id)
                    || "rea-bridge".equals(source.id) || "droidmcp".equals(source.id);
            adapted.add(new ComponentSpec(source.id, title, category, detail, evidence,
                    dependencies, controllable, source.endpoint));
        }
        return new ComponentRegistry(adapted);
    }

    private static boolean isLegacyTermux(String id) {
        return "termux".equals(id) || "termux-run-command".equals(id)
                || "termux-curl".equals(id) || "termux-python".equals(id)
                || "termux-api".equals(id) || "termux-boot".equals(id);
    }
}
