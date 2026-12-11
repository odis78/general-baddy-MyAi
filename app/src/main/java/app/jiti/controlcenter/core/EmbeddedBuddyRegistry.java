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
            String detail = source.detail;
            EvidenceStatus evidence = source.evidence;
            if (isLegacyTermux(source.id)) {
                title = "Legacy reference: " + source.title;
                detail = "Retained for audit/conflict detection only. Buddy does not install, launch, or depend on Termux.";
                evidence = EvidenceStatus.UNVERIFIED;
            }
            if ("jiti-monitor-service".equals(source.id)) {
                title = "JITI foreground monitor (separate service required)";
                detail = "Separate user-started specialUse foreground service; owns 60-second monitoring, notification and bounded WakeLock, never runtime process launch/stop.";
                evidence = EvidenceStatus.UNVERIFIED;
            } else if ("tunnels-manager".equals(source.id)) {
                title = "JITI embedded process controller";
                detail = "Single lifecycle owner inside Buddy; fixed operation IDs, no generic shell or Termux RUN_COMMAND.";
            } else if ("rea-android".equals(source.id)) {
                title = "REA MCP channel inside Buddy main tunnel";
                detail = "REA 6.5.0 is a stdio channel named rea, not a separate fourth Tunnel Client profile; live target 207 tools / 6 prompts.";
            } else if ("remote-tunnel-rea".equals(source.id)) {
                title = "Legacy REA-Termux-Android identity";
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
            if ("rea-android".equals(source.id)) {
                dependencies.clear();
                dependencies.add("buddy-linux");
                dependencies.add("rea-mcp");
            }
            boolean controllable = source.controllable || "buddy-tunnel".equals(source.id)
                    || "rea-bridge".equals(source.id) || "droidmcp".equals(source.id);
            adapted.add(new ComponentSpec(source.id, title, source.category, detail, evidence,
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
