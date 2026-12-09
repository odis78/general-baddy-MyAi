package app.buddy.assistant.gt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Single source of truth for the GT-managed internal runtime topology.
 * The four remote profiles are separate Tunnel Client instances: Buddy, Bridge,
 * DroidMCP and REA Android. Optional Buddy features are deliberately not registered
 * as tunnel profiles.
 */
public final class ComponentRegistry {
    private final Map<String, ComponentSpec> byId;

    public ComponentRegistry(List<ComponentSpec> components) {
        Map<String, ComponentSpec> map = new LinkedHashMap<>();
        for (ComponentSpec item : components) {
            if (item == null) throw new IllegalArgumentException("null component");
            if (map.put(item.id, item) != null) throw new IllegalArgumentException("duplicate component: " + item.id);
        }
        for (ComponentSpec item : components) {
            for (String dependency : item.dependencies) {
                if (!map.containsKey(dependency)) throw new IllegalArgumentException(
                        "unknown dependency " + dependency + " for " + item.id);
            }
        }
        byId = Collections.unmodifiableMap(map);
    }

    public ComponentSpec get(String id) { return byId.get(id); }
    public List<ComponentSpec> all() { return Collections.unmodifiableList(new ArrayList<>(byId.values())); }
    public Set<String> ids() { return Collections.unmodifiableSet(new LinkedHashSet<>(byId.keySet())); }

    public static ComponentRegistry internalBuddyTopology() {
        List<ComponentSpec> c = new ArrayList<>();
        c.add(spec("android", "Android OS", "platform", "Android host process and service lifecycle", EvidenceStatus.PRESENT_CONFIGURED, set()));
        c.add(spec("buddy-app", "Buddy Android app", "application", "Existing Buddy app and UI remain unchanged", EvidenceStatus.CONFIRMED_WORKING, set("android")));
        c.add(spec("buddy-service", "BuddyService", "android-service", "Hosts the local Buddy MCP endpoint", EvidenceStatus.CONFIRMED_WORKING, set("buddy-app")));
        c.add(new ComponentSpec("buddy-mcp", "Buddy MCP", "mcp-server", "127.0.0.1:8766/mcp; authenticated HTTP MCP", EvidenceStatus.CONFIRMED_WORKING, set("buddy-service"), false, "http://127.0.0.1:8766/mcp"));
        c.add(spec("tunnel-client-binary", "Tunnel Client 0.0.19 ARM64", "runtime", "One pinned executable may own multiple independently identified profile processes", EvidenceStatus.PRESENT_CONFIGURED, set("android")));
        c.add(spec("control-plane", "OpenAI Control Plane", "network", "Remote control-plane availability and authentication", EvidenceStatus.CONFIRMED_WORKING, set()));
        c.add(spec("remote-buddy", "Buddy remote tunnel", "remote-tunnel", "tunnel_6b02e7e420948191a1829df4a5373d20", EvidenceStatus.CONFIRMED_WORKING, set("control-plane")));
        c.add(spec("profile-buddy", "Buddy Tunnel Client profile", "tunnel-profile", "Local target 127.0.0.1:8766/mcp; candidate process has not yet passed GT-owned Android health and remote-delivery acceptance", EvidenceStatus.PRESENT_CONFIGURED, set("tunnel-client-binary", "buddy-mcp", "remote-buddy")));
        c.add(spec("bridge-runtime", "REA-Termux-Bridge 0.1.3 MCP", "mcp-runtime", "Internal Node MCP bridge runtime; Termux is not a dependency", EvidenceStatus.PRESENT_CONFIGURED, set("buddy-app")));
        c.add(spec("remote-bridge", "Bridge remote tunnel", "remote-tunnel", "tunnel_6ae28b8f01788191b42901f090964502", EvidenceStatus.CONFIRMED_WORKING, set("control-plane")));
        c.add(spec("profile-bridge", "Bridge Tunnel Client profile", "tunnel-profile", "Dedicated stdio channel; readiness must be probed before marking ready", EvidenceStatus.PRESENT_CONFIGURED, set("tunnel-client-binary", "bridge-runtime", "remote-bridge")));
        c.add(spec("droidmcp-runtime", "DroidMCP Filesystem 0.4.0", "mcp-runtime", "Read-only filesystem MCP runtime; Android storage permission is conditional", EvidenceStatus.PRESENT_CONFIGURED, set("buddy-app")));
        c.add(spec("remote-droidmcp", "DroidMCP remote tunnel", "remote-tunnel", "tunnel_6af1637e86788191aa429d5518d41938", EvidenceStatus.CONFIRMED_WORKING, set("control-plane")));
        c.add(spec("profile-droidmcp", "DroidMCP Tunnel Client profile", "tunnel-profile", "Dedicated stdio channel; filesystem scope must remain read-only", EvidenceStatus.PRESENT_CONFIGURED, set("tunnel-client-binary", "droidmcp-runtime", "remote-droidmcp")));
        c.add(spec("rea-runtime", "REA 6.5.0 MCP", "mcp-runtime", "Internal Alpine/PRoot REA MCP; expected inventory 207 tools and 6 prompts", EvidenceStatus.PRESENT_CONFIGURED, set("buddy-app")));
        c.add(spec("remote-rea", "REA Android remote tunnel", "remote-tunnel", "tunnel_6b0070cbe1508191b1b1463fa6ffeaa2", EvidenceStatus.CONFIRMED_WORKING, set("control-plane")));
        c.add(spec("profile-rea", "REA Android Tunnel Client profile", "tunnel-profile", "Dedicated stdio channel; verify 207 tools and 6 prompts before readiness", EvidenceStatus.PRESENT_CONFIGURED, set("tunnel-client-binary", "rea-runtime", "remote-rea")));
        return new ComponentRegistry(c);
    }

    /** Script-defined GT helper launch order; deliberately not modelled as hard dependency edges. */
    public static List<String> helperProfileLaunchOrder() {
        return Collections.unmodifiableList(Arrays.asList("profile-bridge", "profile-droidmcp", "profile-rea"));
    }

    private static ComponentSpec spec(String id, String title, String category, String detail,
                                      EvidenceStatus evidence, Set<String> dependencies) {
        return new ComponentSpec(id, title, category, detail, evidence, dependencies, false, null);
    }

    private static Set<String> set(String... values) {
        return new LinkedHashSet<>(Arrays.asList(values));
    }
}
