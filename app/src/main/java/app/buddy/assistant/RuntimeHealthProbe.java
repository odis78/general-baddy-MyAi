package app.buddy.assistant;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileReader;
import java.io.InputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import app.jiti.controlcenter.core.ToolCatalogAudit;
import java.time.Instant;

/** Local-only Tunnel Client probes. Process, MCP discovery and remote delivery are separate signals. */
final class RuntimeHealthProbe {
    private static final int CONNECT_TIMEOUT_MS = 1200;
    private static final int READ_TIMEOUT_MS = 1200;
    private static final int MAX_HEALTH_BYTES = 1024 * 1024;
    private static final long DELIVERY_FRESH_MS = 10L * 60L * 1000L;

    private RuntimeHealthProbe() { }

    static final class BuddyMcpProbeResult {
        final boolean identityVerified;
        final boolean pingVerified;
        final ToolCatalogAudit catalog;
        final String failure;

        BuddyMcpProbeResult(boolean identityVerified, boolean pingVerified,
                            ToolCatalogAudit catalog, String failure) {
            this.identityVerified = identityVerified;
            this.pingVerified = pingVerified;
            this.catalog = catalog;
            this.failure = failure == null ? "" : failure;
        }

        boolean isAuthenticated() {
            return identityVerified && pingVerified && catalog != null;
        }

        boolean hasCompleteBaseCatalog() {
            return catalog != null && catalog.baseCatalogReady();
        }

        boolean isReady() {
            return isAuthenticated() && hasCompleteBaseCatalog();
        }

        String summary() {
            String audit = catalog == null
                    ? "Authenticated tools/list: unavailable"
                    : catalog.summary("Buddy MCP bearer token (value redacted)");
            return "identity=" + (identityVerified ? "verified" : "failed")
                    + ", ping=" + (pingVerified ? "passed" : "failed")
                    + ", base_catalog=" + (catalog != null && catalog.baseCatalogReady() ? "complete" : "incomplete")
                    + ", " + audit
                    + (failure.isEmpty() ? "" : ", probe_error=" + failure);
        }
    }

    /** Port-open alone is not identity: another installed Buddy test build can own the same port. */
    static boolean isBuddyMcpAvailable(android.content.Context context) {
        return probeBuddyMcp(context).isReady();
    }

    static String buddyMcpAuditSummary(android.content.Context context) {
        return probeBuddyMcp(context).summary();
    }

    /** Authenticated MCP discovery with bounded pagination and a full comparison to the JITI catalog. */
    static BuddyMcpProbeResult probeBuddyMcp(android.content.Context context) {
        if (context == null) return new BuddyMcpProbeResult(false, false, null, "context unavailable");
        String token = Prefs.token(context.getApplicationContext());
        if (token == null || token.trim().isEmpty()) {
            return new BuddyMcpProbeResult(false, false, null, "Buddy MCP bearer token unavailable");
        }
        try {
            URL url = new URL("http://127.0.0.1:" + McpServer.PORT + "/mcp");
            JSONObject initialize = postMcpRpc(url, token, new JSONObject()
                    .put("jsonrpc", "2.0").put("id", 1).put("method", "initialize")
                    .put("params", new JSONObject()
                            .put("protocolVersion", "2025-06-18")
                            .put("capabilities", new JSONObject())
                            .put("clientInfo", new JSONObject().put("name", "buddy-runtime-probe").put("version", "1"))));
            boolean identity = initialize.optInt("id", -1) == 1 && isBuddyMcpIdentity(initialize);
            if (!identity) return new BuddyMcpProbeResult(false, false, null, "Buddy MCP server identity did not match this app build");

            List<String> names = new ArrayList<>();
            int reportedCount = 0;
            int pageCount = 0;
            String cursor = null;
            boolean complete = false;
            for (int page = 0; page < 32; page++) {
                JSONObject params = new JSONObject();
                if (cursor != null) params.put("cursor", cursor);
                int requestId = 2 + page;
                JSONObject response = postMcpRpc(url, token, new JSONObject()
                        .put("jsonrpc", "2.0").put("id", requestId)
                        .put("method", "tools/list").put("params", params));
                if (!isMcpRpcSuccess(response, requestId)) {
                    ToolCatalogAudit partial = ToolCatalogAudit.analyze(names, reportedCount, pageCount);
                    return new BuddyMcpProbeResult(true, false, partial, "tools/list page " + (page + 1) + " failed");
                }
                JSONObject result = response.optJSONObject("result");
                JSONArray tools = result == null ? null : result.optJSONArray("tools");
                if (tools == null) {
                    ToolCatalogAudit partial = ToolCatalogAudit.analyze(names, reportedCount, pageCount);
                    return new BuddyMcpProbeResult(true, false, partial, "tools/list response did not contain a tools array");
                }
                pageCount++;
                reportedCount += tools.length();
                for (int i = 0; i < tools.length(); i++) {
                    JSONObject tool = tools.optJSONObject(i);
                    if (tool == null) continue;
                    String name = tool.optString("name", "").trim();
                    if (!name.isEmpty()) names.add(name);
                }
                cursor = result.isNull("nextCursor") ? null : result.optString("nextCursor", null);
                if (cursor == null || cursor.trim().isEmpty()) {
                    complete = true;
                    break;
                }
            }
            ToolCatalogAudit audit = ToolCatalogAudit.analyze(names, reportedCount, pageCount);
            if (!complete) return new BuddyMcpProbeResult(true, false, audit,
                    "tools/list pagination exceeded the 32-page safety limit");

            JSONObject ping = postMcpRpc(url, token, new JSONObject()
                    .put("jsonrpc", "2.0").put("id", 40).put("method", "ping")
                    .put("params", new JSONObject()));
            boolean pingOk = isMcpRpcSuccess(ping, 40);
            return new BuddyMcpProbeResult(true, pingOk, audit,
                    pingOk ? "" : "authenticated MCP ping failed");
        } catch (Exception error) {
            String detail = error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : ": " + error.getMessage());
            return new BuddyMcpProbeResult(false, false, null, detail);
        }
    }

    static ToolCatalogAudit auditBuddyToolCatalog(JSONArray tools) {
        List<String> names = new ArrayList<>();
        if (tools != null) {
            for (int i = 0; i < tools.length(); i++) {
                JSONObject tool = tools.optJSONObject(i);
                if (tool == null) continue;
                String name = tool.optString("name", "").trim();
                if (!name.isEmpty()) names.add(name);
            }
        }
        return ToolCatalogAudit.analyze(names, tools == null ? 0 : tools.length(),
                tools == null ? 0 : 1);
    }

    private static JSONObject postMcpRpc(URL url, String token, JSONObject request) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(700);
            connection.setReadTimeout(1500);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json");
            byte[] body = request.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try (java.io.OutputStream output = connection.getOutputStream()) {
                output.write(body);
            }
            if (connection.getResponseCode() != 200) throw new IOException("Buddy MCP returned HTTP " + connection.getResponseCode());
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > 1024 * 1024) throw new IOException("Buddy MCP probe response exceeded 1 MiB");
                    output.write(buffer, 0, count);
                }
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static boolean hasBuddyControlTools(JSONObject response) {
        if (!isMcpRpcSuccess(response, 2)) return false;
        JSONObject result = response.optJSONObject("result");
        JSONArray tools = result == null ? null : result.optJSONArray("tools");
        if (tools == null || tools.length() == 0) return false;
        boolean readScreen = false;
        boolean tap = false;
        boolean phoneShell = false;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject tool = tools.optJSONObject(i);
            if (tool == null) continue;
            String name = tool.optString("name", "");
            if ("read_screen".equals(name)) readScreen = true;
            if ("tap".equals(name)) tap = true;
            if ("phone_shell".equals(name)) phoneShell = true;
        }
        return readScreen && tap && phoneShell;
    }

    static boolean isMcpRpcSuccess(JSONObject response, int expectedId) {
        return response != null
                && "2.0".equals(response.optString("jsonrpc", ""))
                && response.optInt("id", -1) == expectedId
                && response.optJSONObject("result") != null
                && !response.has("error");
    }

    static boolean isBuddyMcpIdentity(JSONObject response) {
        if (response == null || !"2.0".equals(response.optString("jsonrpc", ""))) return false;
        JSONObject result = response.optJSONObject("result");
        JSONObject server = result == null ? null : result.optJSONObject("serverInfo");
        return server != null
                && "buddy-phone".equals(server.optString("name", ""))
                && BuildInfo.VERSION.equals(server.optString("version", ""));
    }

    static boolean isLoopbackPortOpen(int port) {
        if (port < 1 || port > 65535) return false;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 700);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Existing /readyz semantics: the process can accept work, not proof of MCP initialization. */
    static boolean isReady(File urlFile) {
        HttpURLConnection connection = null;
        try {
            connection = openLoopback(urlFile, "/readyz");
            return connection.getResponseCode() == 200;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    static boolean isReadyAtPort(int port) {
        HttpURLConnection connection = null;
        try {
            connection = openLoopback(port, "/readyz");
            return connection.getResponseCode() == 200;
        } catch (Exception ignored) {
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /** Confirms same-child MCP initialize/server-discover and complete tools/list evidence. */
    static boolean isMcpDiscovered(File urlFile, int expectedTools) {
        if (expectedTools < 0) return false;
        try {
            return isMcpComponent(getHealthJson(urlFile, "/health/mcp"), expectedTools);
        } catch (Exception ignored) {
            return false;
        }
    }

    /** True when the current HTTP transport has no MCP protocol-observation contract. */
    static boolean isMcpTransportUnsupported(File urlFile) {
        try {
            JSONObject root = getHealthJson(urlFile, "/health/mcp");
            JSONObject details = root.optJSONObject("details");
            return details != null
                    && "http-streamable".equals(details.optString("transport", ""))
                    && "unsupported_transport".equals(details.optString("evidence", ""));
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isMcpDiscoveredAtPort(int port, int expectedTools) {
        if (expectedTools < 0) return false;
        try {
            return isMcpComponent(getHealthJson(port, "/health/mcp"), expectedTools);
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Confirms fresh control-plane polling and at least one accepted response upload recorded by
     * the active Tunnel Client process, in addition to the complete MCP catalog. A live local
     * process alone is not remote connectivity; idle time alone does not invalidate an accepted session.
     */
    static boolean isRemoteConnectedAtPort(int port, int expectedTools) {
        if (expectedTools < 0) return false;
        try {
            return isRemoteSnapshotConnected(getHealthJson(port, "/health?details=true"), expectedTools);
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isReaChannelReady(File urlFile, int expectedTools) {
        if (expectedTools != 207) return false;
        try { return isReaChannelReadySnapshot(getHealthJson(urlFile, "/health?details=true"), expectedTools); }
        catch (Exception ignored) { return false; }
    }
    static boolean isReaChannelReadySnapshot(JSONObject root, int expectedTools) {
        if (root == null || expectedTools != 207 || root.optInt("schema_version", -1) != 1 || !root.optBoolean("live", false)) return false;
        JSONObject components = root.optJSONObject("components");
        JSONObject rea = components == null ? null : components.optJSONObject("mcp-rea");
        JSONObject details = rea == null ? null : rea.optJSONObject("details");
        if (rea == null || details == null || !"ok".equals(rea.optString("status", ""))
                || !"ready".equals(rea.optString("state", "")) || rea.optBoolean("limited", true)
                || !"rea".equals(details.optString("channel", "")) || !"stdio".equals(details.optString("transport", ""))
                || !"running".equals(details.optString("child_state", ""))) return false;
        String generation = details.optString("child_generation", "");
        JSONObject initialize = details.optJSONObject("initialize");
        JSONObject tools = details.optJSONObject("tools_list");
        JSONObject response = details.optJSONObject("request_response");
        if (generation.isEmpty() || initialize == null || tools == null || response == null
                || !initialize.optBoolean("ok", false) || !initialize.optBoolean("identity_complete", false)
                || initialize.optBoolean("limited", true) || !tools.optBoolean("ok", false)
                || !tools.optBoolean("complete", false) || tools.optBoolean("partial", true)
                || tools.optBoolean("limited", true) || tools.optInt("retained_count", -1) != expectedTools
                || !response.optBoolean("accepted", false) || !"tools/call".equals(response.optString("method", ""))
                || !generation.equals(response.optString("child_generation", ""))
                || response.optLong("catalog_revision", -1) != details.optLong("catalog_revision", -2)) return false;
        String acceptedAt = response.optString("accepted_at", "");
        String toolsObservedAt = tools.optString("observed_at", "");
        if (!isValidTimestamp(acceptedAt) || !isValidTimestamp(toolsObservedAt) || !isRecent(acceptedAt, DELIVERY_FRESH_MS)) return false;
        try { return !Instant.parse(acceptedAt).isBefore(Instant.parse(toolsObservedAt)); }
        catch (Exception ignored) { return false; }
    }
    static boolean isRemoteConnected(File urlFile, int expectedTools) {
        if (expectedTools < 0) return false;
        try {
            return isRemoteSnapshotConnected(getHealthJson(urlFile, "/health?details=true"), expectedTools);
        } catch (Exception ignored) {
            return false;
        }
    }

    /** Compact diagnostics for the settings screen; reads only the local loopback health endpoint. */
    static String diagnostics(File urlFile) {
        int port = healthPort(urlFile);
        String transport = "unknown";
        String mcpStatus = "unknown";
        String mcpState = "unknown";
        String mcpReason = "none";
        String childState = "unknown";
        String childGeneration = "unknown";
        String transportState = "unknown";
        String transportEpoch = "unknown";
        String evidence = "unknown";
        String initializeState = "not-reported";
        String serverDiscoverState = "not-reported";
        String toolsState = "unknown";
        int toolCount = -1;
        String lastOk = "not yet";
        String lastAccepted = "not yet";
        String lastError = "none";
        String startupProbe = "not reported";
        String controlStatus = "unknown";
        String deliveryStatus = "unknown";
        long acceptedCount = -1;
        String queueState = "unknown";
        String dispatcherState = "unknown";
        try {
            JSONObject root = getHealthJson(urlFile, "/health?details=true");
            JSONObject components = root.optJSONObject("components");
            JSONObject mcp = components == null ? null : components.optJSONObject("mcp");
            JSONObject mcpDetails = mcp == null ? null : mcp.optJSONObject("details");
            JSONObject tools = mcpDetails == null ? null : mcpDetails.optJSONObject("tools_list");
            if (mcp != null) {
                mcpStatus = mcp.optString("status", "unknown");
                mcpState = mcp.optString("state", "unknown");
                mcpReason = mcp.optString("reason_code", "none");
            }
            if (mcpDetails != null) {
                transport = mcpDetails.optString("transport", "unknown");
                childState = mcpDetails.optString("child_state", "unknown");
                transportState = mcpDetails.optString("transport_state", "unknown");
                String httpEpoch = mcpDetails.optString("transport_epoch", "");
                if (!httpEpoch.isEmpty()) transportEpoch = httpEpoch.substring(0, Math.min(8, httpEpoch.length()));
                evidence = mcpDetails.optString("evidence", "unknown");
                String generation = mcpDetails.optString("child_generation", "");
                if (!generation.isEmpty()) childGeneration = generation.substring(0, Math.min(8, generation.length()));
                JSONObject probe = mcpDetails.optJSONObject("startup_probe");
                if (probe != null) startupProbe = probe.optString("state", "unknown");
                JSONObject initialize = mcpDetails.optJSONObject("initialize");
                JSONObject discover = mcpDetails.optJSONObject("server_discover");
                boolean modernDiscovery = discover != null && discover.optBoolean("ok", false);
                if (discover != null) {
                    serverDiscoverState = discover.optBoolean("ok", false) ? "ok"
                            : discover.optBoolean("limited", false) ? "limited" : "failed";
                }
                if (initialize != null) {
                    initializeState = initialize.optBoolean("ok", false) ? "ok"
                            : initialize.optBoolean("limited", false) ? "limited"
                            : modernDiscovery ? "not-used"
                            : "not_observed".equals(mcpState) ? "not-observed" : "failed";
                }
            }
            if (tools != null) {
                toolCount = tools.optInt("retained_count", -1);
                boolean ok = tools.optBoolean("ok", false);
                boolean partial = tools.optBoolean("partial", false);
                boolean limited = tools.optBoolean("limited", false);
                boolean complete = tools.optBoolean("complete", false);
                if (ok && complete && !partial && !limited) {
                    toolsState = toolCount == 0 ? "complete-empty" : "complete";
                } else if (partial || limited) {
                    toolsState = "partial";
                } else if (!ok && "not_observed".equals(mcpState) && toolCount == 0) {
                    toolsState = "not-observed";
                } else if (!ok) {
                    toolsState = "failed";
                } else {
                    toolsState = "incomplete";
                }
            } else if ("not_observed".equals(mcpState)) {
                toolsState = "not-observed";
            }

            JSONObject control = components == null ? null : components.optJSONObject("control-plane");
            JSONObject controlDetails = control == null ? null : control.optJSONObject("details");
            if (control != null) controlStatus = control.optString("status", "unknown");
            if (controlDetails != null) {
                lastOk = controlDetails.optString("last_success", "not yet");
                lastError = controlDetails.optString("last_error", "");
            }
            JSONObject delivery = components == null ? null : components.optJSONObject("response-delivery");
            JSONObject deliveryDetails = delivery == null ? null : delivery.optJSONObject("details");
            if (delivery != null) deliveryStatus = delivery.optString("status", "unknown");
            if (deliveryDetails != null) {
                lastAccepted = deliveryDetails.optString("last_accepted", "not yet");
                acceptedCount = deliveryDetails.optLong("accepted", -1);
                if (lastError.isEmpty()) lastError = deliveryDetails.optString("last_error", "");
            }
            JSONObject queue = components == null ? null : components.optJSONObject("queue");
            JSONObject queueDetails = queue == null ? null : queue.optJSONObject("details");
            if (queueDetails != null) {
                queueState = queueDetails.optInt("depth", -1) + "/" + queueDetails.optInt("capacity", -1)
                        + "@" + String.format(java.util.Locale.ROOT, "%.3f", queueDetails.optDouble("utilization", -1))
                        + "/backpressure=" + String.format(java.util.Locale.ROOT, "%.1f",
                        queueDetails.optDouble("backpressure_seconds", -1)) + "s";
            }
            JSONObject dispatcher = components == null ? null : components.optJSONObject("dispatcher");
            JSONObject dispatcherDetails = dispatcher == null ? null : dispatcher.optJSONObject("details");
            if (dispatcherDetails != null) {
                dispatcherState = dispatcherDetails.optLong("active", -1) + "/"
                        + dispatcherDetails.optInt("pool_limit", -1) + "/oldest="
                        + String.format(java.util.Locale.ROOT, "%.1f",
                        dispatcherDetails.optDouble("oldest_active_age_seconds", -1)) + "s/timeouts="
                        + dispatcherDetails.optLong("timeouts", -1) + "/accepting="
                        + dispatcherDetails.optBoolean("accepting", false);
            }
            if (lastError == null || lastError.trim().isEmpty()) lastError = "none";
        } catch (Exception e) {
            lastError = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        }
        if (lastError.length() > 140) lastError = lastError.substring(0, 140);
        if (mcpReason.length() > 64) mcpReason = mcpReason.substring(0, 64);
        return "healthPort=" + (port > 0 ? port : "unknown")
                + " · transport=" + transport
                + " · mcp=" + mcpStatus + "/" + mcpState
                + " · mcpReason=" + mcpReason
                + " · child=" + childState + "/" + childGeneration
                + " · transportEpoch=" + transportState + "/" + transportEpoch
                + " · evidence=" + evidence
                + " · initialize=" + initializeState
                + " · serverDiscover=" + serverDiscoverState
                + " · tools=" + toolsState + ":" + (toolCount >= 0 ? toolCount : "unknown")
                + " · startupProbe=" + startupProbe
                + " · controlPlane=" + controlStatus
                + " · lastOK=" + lastOk
                + " · delivery=" + deliveryStatus + "/" + acceptedCount
                + " · lastAccepted=" + lastAccepted
                + " · queue=" + queueState
                + " · dispatcher=" + dispatcherState
                + " · lastError=" + lastError;
    }

    private static int healthPort(File urlFile) {
        if (urlFile == null || !urlFile.isFile()) return -1;
        try (BufferedReader reader = new BufferedReader(new FileReader(urlFile))) {
            String raw = reader.readLine();
            if (raw == null || raw.trim().isEmpty()) return -1;
            URI uri = URI.create(raw.trim());
            if (!"http".equalsIgnoreCase(uri.getScheme())
                    || !"127.0.0.1".equals(uri.getHost())
                    || uri.getPort() < 1
                    || (uri.getPath() != null && !uri.getPath().isEmpty() && !"/".equals(uri.getPath()))
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) return -1;
            return uri.getPort();
        } catch (Exception ignored) {
            return -1;
        }
    }

    static boolean isControlPlanePolling(File urlFile, int expectedTools) {
        if (expectedTools < 0) return false;
        try {
            return isControlPlaneSnapshotPolling(getHealthJson(urlFile, "/health?details=true"), expectedTools);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isControlPlaneSnapshotPolling(JSONObject root, int expectedTools) {
        if (root.optInt("schema_version", -1) != 1
                || !root.optBoolean("live", false)
                || !root.optBoolean("ready", false)) return false;
        JSONObject components = root.optJSONObject("components");
        if (components == null) return false;
        JSONObject mcp = components.optJSONObject("mcp");
        JSONObject polling = components.optJSONObject("control-plane");
        if (mcp == null || polling == null || !isMcpComponent(mcp, expectedTools)) return false;
        JSONObject pollDetails = polling.optJSONObject("details");
        if (pollDetails == null
                || !"ok".equals(polling.optString("status", ""))
                || pollDetails.optLong("consecutive_failures", -1) != 0) return false;
        long pollAgeLimitSeconds = (long) Math.max(180,
                pollDetails.optDouble("configured_wait_seconds", 0)
                        + pollDetails.optDouble("deadline_seconds", 0) + 60);
        pollAgeLimitSeconds = Math.min(pollAgeLimitSeconds, 1800);
        return isRecent(pollDetails.optString("last_success", ""), pollAgeLimitSeconds * 1000L);
    }

    private static boolean isRemoteSnapshotConnected(JSONObject root, int expectedTools) {
        if (!isControlPlaneSnapshotPolling(root, expectedTools)) return false;
        JSONObject components = root.optJSONObject("components");
        JSONObject delivery = components == null ? null : components.optJSONObject("response-delivery");
        JSONObject deliveryDetails = delivery == null ? null : delivery.optJSONObject("details");
        JSONObject mcp = components == null ? null : components.optJSONObject("mcp");
        JSONObject mcpDetails = mcp == null ? null : mcp.optJSONObject("details");
        JSONObject tools = mcpDetails == null ? null : mcpDetails.optJSONObject("tools_list");
        if (delivery == null || deliveryDetails == null || tools == null
                || !"ok".equals(delivery.optString("status", ""))
                || deliveryDetails.optLong("accepted", 0) < 1) return false;
        String acceptedAt = deliveryDetails.optString("last_accepted", "");
        String toolsObservedAt = tools.optString("observed_at", "");
        if (!isValidTimestamp(acceptedAt) || !isValidTimestamp(toolsObservedAt) || !isRecent(acceptedAt, DELIVERY_FRESH_MS)) return false;
        JSONObject details = mcp.optJSONObject("details");
        if (details != null && "http-streamable".equals(details.optString("transport", ""))) {
            JSONObject receipt = details.optJSONObject("request_response");
            String receiptAcceptedAt = receipt == null ? "" : receipt.optString("accepted_at", "");
            if (receipt == null || !receipt.optBoolean("accepted", false)
                    || !"tools/list".equals(receipt.optString("method", ""))
                    || !details.optString("transport_epoch", "").equals(receipt.optString("transport_epoch", ""))
                    || receipt.optLong("catalog_revision", -1) != details.optLong("catalog_revision", -2)
                    || !isValidTimestamp(receiptAcceptedAt)) return false;
            try {
                if (Instant.parse(receiptAcceptedAt).isBefore(Instant.parse(toolsObservedAt))) return false;
            } catch (Exception ignored) { return false; }
        }
        // Delivery evidence must belong to the current discovery epoch, not merely be
        // an old accepted response left over from an earlier child or catalog revision.
        try {
            return !Instant.parse(acceptedAt).isBefore(Instant.parse(toolsObservedAt));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isMcpComponent(JSONObject root, int expectedTools) {
        JSONObject details = root.optJSONObject("details");
        if (details == null) return false;

        JSONObject initialize = details.optJSONObject("initialize");
        JSONObject serverDiscover = details.optJSONObject("server_discover");
        JSONObject tools = details.optJSONObject("tools_list");
        if (tools == null) return false;

        boolean legacyInitialized = initialize != null
                && initialize.optBoolean("ok", false)
                && initialize.optBoolean("identity_complete", false)
                && !initialize.optBoolean("limited", true);
        boolean modernDiscovered = serverDiscover != null
                && serverDiscover.optBoolean("ok", false)
                && !serverDiscover.optBoolean("limited", true);
        JSONArray names = tools.optJSONArray("tool_names");
        int retained = tools.optInt("retained_count", -1);

        boolean catalogReady = root.optInt("schema_version", 1) == 1
                && (!root.has("component") || "mcp".equals(root.optString("component", "")))
                && "ok".equals(root.optString("status", ""))
                && "discovered".equals(root.optString("state", ""))
                && !root.optBoolean("limited", true)
                && tools.optBoolean("ok", false)
                && tools.optBoolean("complete", false)
                && !tools.optBoolean("partial", true)
                && !tools.optBoolean("limited", true)
                && retained > 0
                && names != null
                && names.length() == retained
                && (expectedTools == 0 || retained == expectedTools);
        if (!catalogReady) return false;

        String transport = details.optString("transport", "");
        if ("http-streamable".equals(transport)) {
            JSONObject receipt = details.optJSONObject("request_response");
            String epoch = details.optString("transport_epoch", "");
            String acceptedAt = receipt == null ? "" : receipt.optString("accepted_at", "");
            String toolsObservedAt = tools.optString("observed_at", "");
            if (!"main".equals(details.optString("channel", ""))
                    || !"running".equals(details.optString("transport_state", ""))
                    || epoch.isEmpty()
                    || !"same_transport".equals(details.optString("evidence", ""))
                    || !legacyInitialized
                    || !"buddy-phone".equals(initialize.optString("server_name", ""))
                    || !BuildInfo.VERSION.equals(initialize.optString("server_version", ""))
                    || receipt == null
                    || !receipt.optBoolean("accepted", false)
                    || !"tools/list".equals(receipt.optString("method", ""))
                    || !epoch.equals(receipt.optString("transport_epoch", ""))
                    || receipt.optLong("catalog_revision", -1) != details.optLong("catalog_revision", -2)
                    || !isValidTimestamp(acceptedAt)
                    || !isValidTimestamp(toolsObservedAt)) return false;
            try {
                return !Instant.parse(acceptedAt).isBefore(Instant.parse(toolsObservedAt));
            } catch (Exception ignored) {
                return false;
            }
        }

        return "stdio".equals(transport)
                && "running".equals(details.optString("child_state", ""))
                && "same_child".equals(details.optString("evidence", ""))
                && !details.optString("child_generation", "").isEmpty()
                && (legacyInitialized || modernDiscovered);
    }

    private static JSONObject getHealthJson(File urlFile, String path) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = openLoopback(urlFile, path);
            if (connection.getResponseCode() != 200) throw new IllegalStateException("Health endpoint is not available");
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > MAX_HEALTH_BYTES) throw new IllegalStateException("Health response exceeded the size limit");
                    output.write(buffer, 0, count);
                }
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static boolean isValidTimestamp(String timestamp) {
        try {
            Instant.parse(timestamp);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static boolean isRecent(String timestamp, long maxAgeMs) {
        if (timestamp == null || timestamp.trim().isEmpty()) return false;
        try {
            long age = System.currentTimeMillis() - Instant.parse(timestamp).toEpochMilli();
            return age >= -30000 && age <= maxAgeMs;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static HttpURLConnection openLoopback(File urlFile, String path) throws Exception {
        if (urlFile == null || !urlFile.isFile()) throw new IllegalArgumentException("Health URL file is unavailable");
        String raw;
        try (BufferedReader reader = new BufferedReader(new FileReader(urlFile))) {
            raw = reader.readLine();
        }
        if (raw == null || raw.trim().isEmpty()) throw new IllegalArgumentException("Health URL is empty");
        URI base = URI.create(raw.trim());
        if (!"http".equalsIgnoreCase(base.getScheme())
                || !"127.0.0.1".equals(base.getHost())
                || base.getPort() <= 0
                || (base.getPath() != null && !base.getPath().isEmpty() && !"/".equals(base.getPath()))
                || base.getUserInfo() != null
                || base.getQuery() != null
                || base.getFragment() != null) {
            throw new IllegalArgumentException("Health URL must be a plain loopback HTTP address");
        }
        return openLoopback(base.getPort(), path);
    }

    private static JSONObject getHealthJson(int port, String path) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = openLoopback(port, path);
            if (connection.getResponseCode() != 200) throw new IllegalStateException("Health endpoint is not available");
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > MAX_HEALTH_BYTES) throw new IllegalStateException("Health response exceeded the size limit");
                    output.write(buffer, 0, count);
                }
                return new JSONObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static HttpURLConnection openLoopback(int port, String path) throws Exception {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid health port");
        URL endpoint = new URL("http://127.0.0.1:" + port + path);
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setUseCaches(false);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("Accept", "application/json");
        return connection;
    }
}
