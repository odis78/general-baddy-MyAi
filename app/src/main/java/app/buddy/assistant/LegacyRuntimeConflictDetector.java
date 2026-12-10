package app.buddy.assistant;

/**
 * Read-only detection of historical Termux tunnel listeners. An occupied legacy port is a
 * conflict signal only: this class never connects to, stops, or modifies the process owning it.
 */
final class LegacyRuntimeConflictDetector {
    private static final int LEGACY_REA_HEALTH_PORT = 41145;
    private static final int LEGACY_BRIDGE_HEALTH_PORT = 18080;
    private static final int[] LEGACY_DROIDMCP_PORTS = {33395, 38879, 44611};
    private static final int[] LEGACY_BUDDY_PORTS = {39073, 18766, 18767, 18768, 18769};

    private LegacyRuntimeConflictDetector() { }

    static boolean hasLegacyReaConflict() {
        return RuntimeHealthProbe.isLoopbackPortOpen(LEGACY_REA_HEALTH_PORT);
    }

    static boolean hasLegacyBridgeConflict() {
        return RuntimeHealthProbe.isLoopbackPortOpen(LEGACY_BRIDGE_HEALTH_PORT);
    }

    static boolean hasLegacyDroidMcpConflict() {
        for (int port : LEGACY_DROIDMCP_PORTS) {
            if (RuntimeHealthProbe.isLoopbackPortOpen(port)) return true;
        }
        return false;
    }

    static boolean hasLegacyBuddyConflict() {
        for (int port : LEGACY_BUDDY_PORTS) {
            if (port != McpServer.PORT && port != McpServer.COMPAT_PORT
                    && RuntimeHealthProbe.isLoopbackPortOpen(port)) return true;
        }
        return false;
    }
}
