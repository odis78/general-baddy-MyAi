package app.buddy.assistant.gt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Canonical app-private descriptions of the four historical GT remote profiles.
 * These paths are new private runtime locations, not legacy Termux filesystem paths.
 */
public final class GTProfileSpec {
    public final String id;
    public final String tunnelId;
    public final String runtimeDirectory;
    public final String configFile;
    public final String healthUrlFile;
    public final String launcherPidFile;
    public final String tunnelPidFile;
    public final String launchFlag;
    public final String localMcpTarget;
    public final int helperLaunchOrder;

    private GTProfileSpec(String id, String tunnelId, String runtimeDirectory,
                          String configFile, String healthUrlFile,
                          String launcherPidFile, String tunnelPidFile,
                          String launchFlag, String localMcpTarget, int helperLaunchOrder) {
        this.id = require(id, "id");
        this.tunnelId = require(tunnelId, "tunnelId");
        if (!this.tunnelId.matches("tunnel_[a-fA-F0-9]{32}")) {
            throw new IllegalArgumentException("Invalid remote tunnel id for " + id);
        }
        this.runtimeDirectory = requireRelative(runtimeDirectory, "runtimeDirectory");
        this.configFile = requireRelative(configFile, "configFile");
        this.healthUrlFile = requireRelative(healthUrlFile, "healthUrlFile");
        this.launcherPidFile = requireRelative(launcherPidFile, "launcherPidFile");
        this.tunnelPidFile = requireRelative(tunnelPidFile, "tunnelPidFile");
        if (!"--config".equals(launchFlag) && !"--profile-file".equals(launchFlag)) {
            throw new IllegalArgumentException("Unsupported launch flag for " + id);
        }
        this.launchFlag = launchFlag;
        this.localMcpTarget = localMcpTarget;
        this.helperLaunchOrder = helperLaunchOrder;
        if (helperLaunchOrder < 0 || helperLaunchOrder > 3) {
            throw new IllegalArgumentException("Invalid helper launch order for " + id);
        }
        if (("profile-buddy".equals(id)) != (localMcpTarget != null)) {
            throw new IllegalArgumentException("Only Buddy may declare the local HTTP MCP target");
        }
    }

    private static final List<GTProfileSpec> PROFILES;
    private static final Map<String, GTProfileSpec> BY_ID;

    static {
        List<GTProfileSpec> profiles = new ArrayList<>();
        profiles.add(new GTProfileSpec(
                "profile-buddy", "tunnel_6b02e7e420948191a1829df4a5373d20",
                "tunnel-client", "buddy-myai.yaml", "health.url",
                "buddy-supervisor.pid", "tunnel-client.pid",
                "--config", "http://127.0.0.1:8766/mcp", 0));
        profiles.add(new GTProfileSpec(
                "profile-bridge", "tunnel_6ae28b8f01788191b42901f090964502",
                "bridge-tunnel", "stdio-mcp.yaml", "health.url",
                "buddy-supervisor.pid", "tunnel-client.pid",
                "--config", null, 1));
        profiles.add(new GTProfileSpec(
                "profile-droidmcp", "tunnel_6af1637e86788191aa429d5518d41938",
                "droidmcp-tunnel", "stdio-mcp.yaml", "health.url",
                "buddy-supervisor.pid", "tunnel-client.pid",
                "--config", null, 2));
        profiles.add(new GTProfileSpec(
                "profile-rea", "tunnel_6b0070cbe1508191b1b1463fa6ffeaa2",
                "rea-android-tunnel", "rea-android.yaml", "health.url",
                "buddy-supervisor.pid", "tunnel-client.pid",
                "--profile-file", null, 3));
        validateUnique(profiles);
        PROFILES = Collections.unmodifiableList(profiles);
        Map<String, GTProfileSpec> byId = new LinkedHashMap<>();
        for (GTProfileSpec spec : profiles) byId.put(spec.id, spec);
        BY_ID = Collections.unmodifiableMap(byId);
    }

    public static List<GTProfileSpec> all() { return PROFILES; }

    public static GTProfileSpec get(String id) { return BY_ID.get(id); }

    /** Script-defined helper launch order: Bridge, DroidMCP, then REA Android. */
    public static List<GTProfileSpec> helperLaunchOrder() {
        List<GTProfileSpec> helpers = new ArrayList<>();
        for (GTProfileSpec spec : PROFILES) {
            if (spec.helperLaunchOrder > 0) helpers.add(spec);
        }
        return Collections.unmodifiableList(helpers);
    }

    private static void validateUnique(List<GTProfileSpec> profiles) {
        Set<String> ids = new HashSet<>();
        Set<String> tunnelIds = new HashSet<>();
        Set<String> runtimeDirs = new HashSet<>();
        Set<String> configPaths = new HashSet<>();
        Set<String> healthPaths = new HashSet<>();
        Set<String> launcherPidPaths = new HashSet<>();
        Set<String> tunnelPidPaths = new HashSet<>();
        for (GTProfileSpec spec : profiles) {
            if (!ids.add(spec.id)) throw new IllegalArgumentException("Duplicate profile id: " + spec.id);
            if (!tunnelIds.add(spec.tunnelId)) throw new IllegalArgumentException("Duplicate tunnel id: " + spec.tunnelId);
            if (!runtimeDirs.add(spec.runtimeDirectory)) throw new IllegalArgumentException(
                    "Duplicate runtime directory: " + spec.runtimeDirectory);
            if (!configPaths.add(spec.runtimeDirectory + "/" + spec.configFile)) {
                throw new IllegalArgumentException("Duplicate profile config path: " + spec.id);
            }
            if (!healthPaths.add(spec.runtimeDirectory + "/" + spec.healthUrlFile)) {
                throw new IllegalArgumentException("Duplicate health URL path: " + spec.id);
            }
            if (!launcherPidPaths.add(spec.runtimeDirectory + "/" + spec.launcherPidFile)) {
                throw new IllegalArgumentException("Duplicate launcher PID path: " + spec.id);
            }
            if (!tunnelPidPaths.add(spec.runtimeDirectory + "/" + spec.tunnelPidFile)) {
                throw new IllegalArgumentException("Duplicate Tunnel Client PID path: " + spec.id);
            }
        }
    }

    private static String require(String value, String field) {
        if (value == null || value.trim().isEmpty()) throw new IllegalArgumentException(field + " is required");
        return value;
    }

    private static String requireRelative(String value, String field) {
        require(value, field);
        if (value.startsWith("/") || value.contains("..") || value.indexOf('\\\\') >= 0
                || value.indexOf('\\n') >= 0 || value.indexOf('\\r') >= 0) {
            throw new IllegalArgumentException(field + " must be a safe relative path");
        }
        return value;
    }
}