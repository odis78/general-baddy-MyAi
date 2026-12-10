package app.jiti.controlcenter.runtime;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The embedded Buddy topology. This is deliberately separate from JITI's historical
 * Termux inventory: legacy profile identities are references for conflict detection,
 * not processes that the embedded runtime may start.
 */
public final class EmbeddedTunnelTopology {
    public static final String BUDDY_TUNNEL_ID = "tunnel_6b02e7e420948191a1829df4a5373d20";
    public static final String BRIDGE_TUNNEL_ID = "tunnel_6ae28b8f01788191b42901f090964502";
    public static final String DROIDMCP_TUNNEL_ID = "tunnel_6af1637e86788191aa429d5518d41938";

    public static final String BUDDY_MCP_ENDPOINT = "http://127.0.0.1:8766/mcp";
    public static final int BUDDY_MCP_PORT = 8766;
    public static final int BUDDY_COMPATIBILITY_PORT = 8765;

    public static final String REA_CHANNEL = "rea";
    public static final String LEGACY_REA_ANDROID_TUNNEL_ID =
            "tunnel_6b0070cbe1508191b1b1463fa6ffeaa2";

    public static final class Profile {
        public final String id;
        public final String tunnelId;
        public final String runtimeDirectory;
        public final String healthUrlFile;

        private Profile(String id, String tunnelId, String runtimeDirectory) {
            this.id = id;
            this.tunnelId = tunnelId;
            this.runtimeDirectory = runtimeDirectory;
            this.healthUrlFile = runtimeDirectory + "/health.url";
        }
    }

    private static final List<Profile> ACTIVE = Collections.unmodifiableList(Arrays.asList(
            new Profile("buddy", BUDDY_TUNNEL_ID, "runtime/tunnel-client"),
            new Profile("bridge", BRIDGE_TUNNEL_ID, "runtime/bridge-tunnel"),
            new Profile("droidmcp", DROIDMCP_TUNNEL_ID, "runtime/droidmcp-tunnel")
    ));

    private EmbeddedTunnelTopology() { }

    public static List<Profile> activeProfiles() {
        return ACTIVE;
    }

    public static boolean isLegacyReaAndroidTunnel(String tunnelId) {
        return LEGACY_REA_ANDROID_TUNNEL_ID.equals(tunnelId);
    }

    public static boolean isActiveTunnelId(String tunnelId) {
        for (Profile profile : ACTIVE) {
            if (profile.tunnelId.equals(tunnelId)) return true;
        }
        return false;
    }

    public static boolean reaIsSeparateTunnel() {
        return false;
    }
}
