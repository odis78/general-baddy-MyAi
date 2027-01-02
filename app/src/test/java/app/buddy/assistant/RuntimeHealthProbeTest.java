package app.buddy.assistant;

import org.junit.Test;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.File;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.nio.file.Files;
import static org.junit.Assert.*;

public class RuntimeHealthProbeTest {
    @Test public void acceptsOnlySuccessfulLoopbackReadyz() throws Exception {
        File dir = Files.createTempDirectory("buddy-health-test").toFile();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    byte[] request = new byte[2048];
                    socket.getInputStream().read(request);
                    OutputStream out = socket.getOutputStream();
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                            .getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                } catch (Exception ignored) { }
            });
            responder.start();
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort())
                    .getBytes(StandardCharsets.UTF_8));
            assertTrue(RuntimeHealthProbe.isReady(url));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }


    @Test public void checksBuddyMcpPortOnlyOnLoopback() throws Exception {
        int port;
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = server.getLocalPort();
            assertTrue(RuntimeHealthProbe.isLoopbackPortOpen(port));
        }
        assertFalse(RuntimeHealthProbe.isLoopbackPortOpen(port));
    }

    @Test public void acceptsOnlyAuthenticatedBuddyPhoneMcpIdentity() throws Exception {
        JSONObject valid = new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("result", new JSONObject().put("serverInfo",
                        new JSONObject().put("name", "buddy-phone").put("version", BuildInfo.VERSION)));
        assertTrue(RuntimeHealthProbe.isBuddyMcpIdentity(valid));

        JSONObject wrongServer = new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("result", new JSONObject().put("serverInfo",
                        new JSONObject().put("name", "another-buddy").put("version", BuildInfo.VERSION)));
        assertFalse(RuntimeHealthProbe.isBuddyMcpIdentity(wrongServer));

        JSONObject wrongVersion = new JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("result", new JSONObject().put("serverInfo",
                        new JSONObject().put("name", "buddy-phone").put("version", "2.3.20")));
        assertFalse(RuntimeHealthProbe.isBuddyMcpIdentity(wrongVersion));
        assertFalse(RuntimeHealthProbe.isBuddyMcpIdentity(new JSONObject().put("jsonrpc", "2.0")));
    }

    @Test public void requiresReadScreenAndTapInBuddyMcpCatalog() throws Exception {
        JSONObject response = new JSONObject().put("jsonrpc", "2.0").put("id", 2)
                .put("result", new JSONObject().put("tools", new JSONArray()
                        .put(new JSONObject().put("name", "read_screen"))
                        .put(new JSONObject().put("name", "tap"))
                        .put(new JSONObject().put("name", "phone_shell"))
                        .put(new JSONObject().put("name", "list_apps"))));
        assertTrue(RuntimeHealthProbe.hasBuddyControlTools(response));
    }

    @Test public void authenticatedBuddyAuditRequiresEveryBaseCatalogTool() throws Exception {
        JSONArray tools = new JSONArray();
        for (app.jiti.controlcenter.core.ToolSpec spec : app.jiti.controlcenter.core.ToolCatalog.all()) {
            if (!spec.optionalFeature) tools.put(new JSONObject().put("name", spec.name));
        }
        app.jiti.controlcenter.core.ToolCatalogAudit complete =
                RuntimeHealthProbe.auditBuddyToolCatalog(tools);
        assertTrue(complete.baseCatalogReady());
        assertTrue(complete.missingBase.isEmpty());
        assertEquals(app.jiti.controlcenter.core.ToolCatalog.optionalCount(),
                complete.missingOptional.size());

        tools.remove(0);
        tools.put(new JSONObject().put("name", "unexpected_live_tool"));
        app.jiti.controlcenter.core.ToolCatalogAudit incomplete =
                RuntimeHealthProbe.auditBuddyToolCatalog(tools);
        assertFalse(incomplete.baseCatalogReady());
        assertEquals(1, incomplete.missingBase.size());
        assertTrue(incomplete.extra.contains("unexpected_live_tool"));
    }

    @Test public void separatesBuddyMcpAuthenticationFromBaseToolCatalogReadiness() throws Exception {
        JSONArray names = new JSONArray();
        for (app.jiti.controlcenter.core.ToolSpec spec : app.jiti.controlcenter.core.ToolCatalog.all()) {
            if (!spec.optionalFeature) names.put(new JSONObject().put("name", spec.name));
        }
        app.jiti.controlcenter.core.ToolCatalogAudit complete =
                RuntimeHealthProbe.auditBuddyToolCatalog(names);
        RuntimeHealthProbe.BuddyMcpProbeResult fullyReady =
                new RuntimeHealthProbe.BuddyMcpProbeResult(true, true, complete, "");
        assertTrue(fullyReady.isAuthenticated());
        assertTrue(fullyReady.hasCompleteBaseCatalog());
        assertTrue(fullyReady.isReady());

        names.remove(0);
        app.jiti.controlcenter.core.ToolCatalogAudit incomplete =
                RuntimeHealthProbe.auditBuddyToolCatalog(names);
        RuntimeHealthProbe.BuddyMcpProbeResult authenticatedButIncomplete =
                new RuntimeHealthProbe.BuddyMcpProbeResult(true, true, incomplete, "");
        assertTrue(authenticatedButIncomplete.isAuthenticated());
        assertFalse(authenticatedButIncomplete.hasCompleteBaseCatalog());
        assertFalse(authenticatedButIncomplete.isReady());

        RuntimeHealthProbe.BuddyMcpProbeResult wrongIdentity =
                new RuntimeHealthProbe.BuddyMcpProbeResult(false, true, complete, "identity mismatch");
        assertFalse(wrongIdentity.isAuthenticated());
        assertFalse(wrongIdentity.isReady());
    }

    @Test public void rejectsBuddyCatalogMissingPhoneControlTools() throws Exception {
        JSONObject response = new JSONObject().put("jsonrpc", "2.0").put("id", 2)
                .put("result", new JSONObject().put("tools", new JSONArray()
                        .put(new JSONObject().put("name", "read_screen"))
                        .put(new JSONObject().put("name", "tap"))
                        .put(new JSONObject().put("name", "list_apps"))));
        assertFalse(RuntimeHealthProbe.hasBuddyControlTools(response));
    }

    @Test public void requiresSuccessfulHarmlessMcpPingAfterCatalogDiscovery() throws Exception {
        JSONObject ping = new JSONObject().put("jsonrpc", "2.0").put("id", 3)
                .put("result", new JSONObject());
        assertTrue(RuntimeHealthProbe.isMcpRpcSuccess(ping, 3));
        assertFalse(RuntimeHealthProbe.isMcpRpcSuccess(ping, 2));
        assertFalse(RuntimeHealthProbe.isMcpRpcSuccess(new JSONObject()
                .put("jsonrpc", "2.0").put("id", 3)
                .put("error", new JSONObject().put("code", -32000)), 3));
    }

    @Test public void rejectsRemoteHealthUrlWithoutConnecting() throws Exception {
        File dir = Files.createTempDirectory("buddy-health-test").toFile();
        File url = new File(dir, "health.url");
        try {
            Files.write(url.toPath(), "http://example.com:8080".getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isReady(url));
        } finally {
            url.delete();
            dir.delete();
        }
    }

    @Test public void rejectsNonReadyResponse() throws Exception {
        File dir = Files.createTempDirectory("buddy-health-test").toFile();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    socket.getInputStream().read(new byte[2048]);
                    socket.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            .getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (Exception ignored) { }
            });
            responder.start();
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort())
                    .getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isReady(url));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void requiresSameChildInitializeAndCompleteToolsList() throws Exception {
        File dir = Files.createTempDirectory("buddy-mcp-health-test").toFile();
        String body = "{\"schema_version\":1,\"component\":\"mcp\",\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,"
                + "\"details\":{\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"]}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertTrue(RuntimeHealthProbe.isMcpDiscovered(url, 2));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void acceptsModernServerDiscoverAndCompleteToolsListFromSameChild() throws Exception {
        File dir = Files.createTempDirectory("buddy-modern-mcp-health-test").toFile();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-modern-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":false,\"identity_complete\":false,\"limited\":false},"
                + "\"server_discover\":{\"ok\":true,\"limited\":false,\"protocol_version\":\"2026-07-28\"},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"]}}}}}";
        String mcpBody = "{\"schema_version\":1,\"component\":\"mcp\",\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,"
                + "\"details\":{\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-modern-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":false,\"identity_complete\":false,\"limited\":false},"
                + "\"server_discover\":{\"ok\":true,\"limited\":false,\"protocol_version\":\"2026-07-28\"},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"]}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, mcpBody);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertTrue(RuntimeHealthProbe.isMcpDiscovered(url, 2));
            responder.join(2000);
        }
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            String summary = RuntimeHealthProbe.diagnostics(url);
            assertTrue(summary.contains("serverDiscover=ok"));
            assertTrue(summary.contains("initialize=not-used"));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void rejectsHttpStreamableStartupProbeAsMcpReadiness() throws Exception {
        File dir = Files.createTempDirectory("buddy-http-streamable-health-test").toFile();
        String body = new JSONObject()
                .put("schema_version", 1)
                .put("component", "mcp")
                .put("status", "unknown")
                .put("state", "not_observed")
                .put("limited", false)
                .put("details", new JSONObject()
                        .put("transport", "http-streamable")
                        .put("channel", "main")
                        .put("evidence", "unsupported_transport")
                        .put("startup_probe", new JSONObject()
                                .put("state", "succeeded")
                                .put("observed_at", Instant.now().toString())))
                .toString();
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = new Thread(() -> {
                for (int i = 0; i < 2; i++) {
                    try (Socket socket = server.accept()) {
                        socket.getInputStream().read(new byte[2048]);
                        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                        socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                + payload.length + "\r\nConnection: close\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                        socket.getOutputStream().write(payload);
                        socket.getOutputStream().flush();
                    } catch (Exception ignored) { return; }
                }
            });
            responder.start();
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort())
                    .getBytes(StandardCharsets.UTF_8));
            assertTrue(RuntimeHealthProbe.isMcpTransportUnsupported(url));
            assertFalse("HTTP endpoint startup is not an MCP initialize/discovery proof",
                    RuntimeHealthProbe.isMcpDiscovered(url, 0));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void acceptsBuddyMainHttpOnlyWithSameTransportAndAcceptedCompleteCatalog() throws Exception {
        Instant observedAt = Instant.now().minusSeconds(2);
        Instant acceptedAt = Instant.now();
        JSONObject initialize = new JSONObject().put("ok", true).put("identity_complete", true).put("limited", false)
                .put("server_name", "buddy-phone").put("server_version", BuildInfo.VERSION);
        JSONObject tools = new JSONObject().put("ok", true).put("complete", true).put("partial", false)
                .put("limited", false).put("retained_count", 2)
                .put("tool_names", new JSONArray().put("read_screen").put("tap"))
                .put("observed_at", observedAt.toString());
        JSONObject receipt = new JSONObject().put("accepted", true).put("method", "tools/list")
                .put("transport_epoch", "main-http-epoch-1").put("catalog_revision", 7)
                .put("accepted_at", acceptedAt.toString());
        JSONObject details = new JSONObject().put("channel", "main").put("transport", "http-streamable")
                .put("evidence", "same_transport").put("transport_state", "running")
                .put("transport_epoch", "main-http-epoch-1").put("catalog_revision", 7)
                .put("initialize", initialize).put("tools_list", tools).put("request_response", receipt);
        JSONObject valid = new JSONObject().put("schema_version", 1).put("component", "mcp")
                .put("status", "ok").put("state", "discovered").put("limited", false).put("details", details);
        assertTrue(isMcpBodyReady(valid));

        JSONObject wrongEpoch = new JSONObject(valid.toString());
        wrongEpoch.getJSONObject("details").put("transport_epoch", "new-epoch");
        assertFalse(isMcpBodyReady(wrongEpoch));

        JSONObject staleCatalog = new JSONObject(valid.toString());
        staleCatalog.getJSONObject("details").put("catalog_revision", 8);
        assertFalse(isMcpBodyReady(staleCatalog));

        JSONObject wrongIdentity = new JSONObject(valid.toString());
        wrongIdentity.getJSONObject("details").getJSONObject("initialize").put("server_name", "other-server");
        assertFalse(isMcpBodyReady(wrongIdentity));

        JSONObject unaccepted = new JSONObject(valid.toString());
        unaccepted.getJSONObject("details").getJSONObject("request_response").put("accepted", false);
        assertFalse(isMcpBodyReady(unaccepted));

        JSONObject receiptBeforeCatalog = new JSONObject(valid.toString());
        receiptBeforeCatalog.getJSONObject("details").getJSONObject("request_response")
                .put("accepted_at", observedAt.minusSeconds(1).toString());
        assertFalse(isMcpBodyReady(receiptBeforeCatalog));

        JSONObject partialCatalog = new JSONObject(valid.toString());
        partialCatalog.getJSONObject("details").getJSONObject("tools_list").put("complete", false);
        assertFalse(isMcpBodyReady(partialCatalog));
    }

    private boolean isMcpBodyReady(JSONObject body) throws Exception {
        File dir = Files.createTempDirectory("buddy-main-http-mcp-test").toFile();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body.toString());
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            boolean ready = RuntimeHealthProbe.isMcpDiscovered(url, 0);
            responder.join(2000);
            return ready;
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void requiresAtLeastOneToolWhenNoExactCountIsRequested() throws Exception {
        File dir = Files.createTempDirectory("buddy-mcp-health-test").toFile();
        String body = "{\"schema_version\":1,\"component\":\"mcp\",\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,"
                + "\"details\":{\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":0,\"tool_names\":[]}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isMcpDiscovered(url, 0));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }
    @Test public void rejectsIncompleteOrWrongToolCatalogEvidence() throws Exception {
        File dir = Files.createTempDirectory("buddy-mcp-health-test").toFile();
        String body = "{\"schema_version\":1,\"component\":\"mcp\",\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,"
                + "\"details\":{\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":false,\"partial\":true,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"]}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isMcpDiscovered(url, 2));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }


    @Test public void requiresRecentPollAndAcceptedRemoteResponse() throws Exception {
        File dir = Files.createTempDirectory("buddy-remote-health-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"],\"observed_at\":\"" + now + "\"}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"consecutive_failures\":0,\"configured_wait_seconds\":30,\"deadline_seconds\":60,\"last_success\":\"" + now + "\"}},"
                + "\"response-delivery\":{\"status\":\"ok\",\"state\":\"accepted\",\"details\":{\"accepted\":1,\"last_accepted\":\"" + now + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertTrue(RuntimeHealthProbe.isRemoteConnected(url, 2));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void acceptedDeliveryRemainsValidDuringIdleAfterCurrentDiscovery() throws Exception {
        File dir = Files.createTempDirectory("buddy-remote-idle-health-test").toFile();
        String now = Instant.now().toString();
        String toolsObservedAt = Instant.now().minusSeconds(720).toString();
        String acceptedAt = Instant.now().minusSeconds(660).toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"],\"observed_at\":\"" + toolsObservedAt + "\"}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"consecutive_failures\":0,\"configured_wait_seconds\":30,\"deadline_seconds\":60,\"last_success\":\"" + now + "\"}},"
                + "\"response-delivery\":{\"status\":\"ok\",\"state\":\"accepted\",\"details\":{\"accepted\":1,\"last_accepted\":\"" + acceptedAt + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertTrue("An accepted response after current discovery must remain valid while the control-plane poll is fresh",
                    RuntimeHealthProbe.isRemoteConnected(url, 2));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void acceptsSuccessfulControlPlanePollBeforeAnyResponseIsDelivered() throws Exception {
        File dir = Files.createTempDirectory("buddy-control-plane-health-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"]}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"consecutive_failures\":0,\"configured_wait_seconds\":30,\"deadline_seconds\":60,\"last_success\":\"" + now + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertTrue(RuntimeHealthProbe.isControlPlanePolling(url, 2));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }
    @Test public void doesNotMarkRemoteConnectedBeforeAnyResponseIsAccepted() throws Exception {
        File dir = Files.createTempDirectory("buddy-remote-health-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"]}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"consecutive_failures\":0,\"configured_wait_seconds\":30,\"deadline_seconds\":60,\"last_success\":\"" + now + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isRemoteConnected(url, 2));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void rejectsAcceptedDeliveryPredatingCurrentToolsDiscovery() throws Exception {
        File dir = Files.createTempDirectory("buddy-remote-health-test").toFile();
        String now = Instant.now().toString();
        String stale = Instant.now().minusSeconds(7200).toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"],\"observed_at\":\"" + now + "\"}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"consecutive_failures\":0,\"configured_wait_seconds\":30,\"deadline_seconds\":60,\"last_success\":\"" + now + "\"}},"
                + "\"response-delivery\":{\"status\":\"ok\",\"state\":\"accepted\",\"details\":{\"accepted\":1,\"last_accepted\":\"" + stale + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isRemoteConnected(url, 2));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void diagnosticsExposePidIndependentHealthPortTransportToolsAndLastOk() throws Exception {
        File dir = Files.createTempDirectory("buddy-health-diagnostics-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":2,\"tool_names\":[\"alpha\",\"beta\"]}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"last_success\":\"" + now + "\"}},"
                + "\"response-delivery\":{\"status\":\"ok\",\"state\":\"accepted\",\"details\":{\"accepted\":1,\"last_accepted\":\"" + now + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            String summary = RuntimeHealthProbe.diagnostics(url);
            assertTrue(summary.contains("healthPort=" + server.getLocalPort()));
            assertTrue(summary.contains("transport=stdio"));
            assertTrue(summary.contains("mcp=ok/discovered"));
            assertTrue(summary.contains("child=running/child-1"));
            assertTrue(summary.contains("evidence=same_child"));
            assertTrue(summary.contains("tools=complete:2"));
            assertTrue(summary.contains("controlPlane=ok"));
            assertTrue(summary.contains("delivery=ok/1"));
            assertTrue(summary.contains("lastOK=" + now));
            assertTrue(summary.contains("lastAccepted=" + now));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }


    @Test public void diagnosticsDistinguishUnobservedToolsFromSuccessfulEmptyCatalog() throws Exception {
        File dir = Files.createTempDirectory("buddy-stdio-discovery-state-test").toFile();
        String unobserved = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"unknown\",\"state\":\"not_observed\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-1\",\"evidence\":\"same_child\","
                + "\"tools_list\":{\"ok\":false,\"complete\":false,\"partial\":false,\"limited\":false,\"retained_count\":0,\"tool_names\":[]}}}}}";
        String empty = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"ok\",\"state\":\"discovered\",\"limited\":false,\"details\":{"
                + "\"transport\":\"stdio\",\"child_state\":\"running\",\"child_generation\":\"child-2\",\"evidence\":\"same_child\","
                + "\"initialize\":{\"ok\":true,\"identity_complete\":true,\"limited\":false},"
                + "\"tools_list\":{\"ok\":true,\"complete\":true,\"partial\":false,\"limited\":false,\"retained_count\":0,\"tool_names\":[]}}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, unobserved);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            String summary = RuntimeHealthProbe.diagnostics(url);
            assertTrue(summary.contains("mcp=unknown/not_observed"));
            assertTrue(summary.contains("tools=not-observed:0"));
            responder.join(2000);
        }
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, empty);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            String summary = RuntimeHealthProbe.diagnostics(url);
            assertTrue(summary.contains("mcp=ok/discovered"));
            assertTrue(summary.contains("tools=complete-empty:0"));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void rejectsHttpStreamableMainChannelWithoutProtocolObservation() throws Exception {
        File dir = Files.createTempDirectory("buddy-http-mcp-health-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"component\":\"mcp\",\"status\":\"unknown\",\"state\":\"not_observed\",\"limited\":false,"
                + "\"details\":{\"channel\":\"main\",\"transport\":\"http-streamable\",\"evidence\":\"unsupported_transport\","
                + "\"startup_probe\":{\"state\":\"succeeded\",\"observed_at\":\"" + now + "\"}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isMcpDiscovered(url, 0));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }


    @Test public void rejectsHttpStreamableMainChannelWhenUnexpectedToolCountIsRequested() throws Exception {
        File dir = Files.createTempDirectory("buddy-http-mcp-count-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"component\":\"mcp\",\"status\":\"unknown\",\"state\":\"not_observed\",\"limited\":false,"
                + "\"details\":{\"channel\":\"main\",\"transport\":\"http-streamable\",\"evidence\":\"unsupported_transport\","
                + "\"startup_probe\":{\"state\":\"succeeded\",\"observed_at\":\"" + now + "\"}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isMcpDiscovered(url, 5));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void rejectsHttpStreamableMainChannelWhileStartupProbeIsPending() throws Exception {
        File dir = Files.createTempDirectory("buddy-http-mcp-pending-test").toFile();
        String body = "{\"schema_version\":1,\"component\":\"mcp\",\"status\":\"unknown\",\"state\":\"not_observed\",\"limited\":false,"
                + "\"details\":{\"channel\":\"main\",\"transport\":\"http-streamable\",\"evidence\":\"unsupported_transport\","
                + "\"startup_probe\":{\"state\":\"pending\"}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isMcpDiscovered(url, 0));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void requiresAcceptedRemoteResponseForHttpStreamableTunnel() throws Exception {
        File dir = Files.createTempDirectory("buddy-http-remote-health-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"unknown\",\"state\":\"not_observed\",\"limited\":false,\"details\":{"
                + "\"channel\":\"main\",\"transport\":\"http-streamable\",\"evidence\":\"unsupported_transport\","
                + "\"startup_probe\":{\"state\":\"succeeded\",\"observed_at\":\"" + now + "\"}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"consecutive_failures\":0,\"configured_wait_seconds\":30,\"deadline_seconds\":60,\"last_success\":\"" + now + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isRemoteConnected(url, 0));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }


    @Test public void rejectsHttpStreamableTunnelWithoutProtocolObservation() throws Exception {
        File dir = Files.createTempDirectory("buddy-http-remote-accepted-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"unknown\",\"state\":\"not_observed\",\"limited\":false,\"details\":{"
                + "\"channel\":\"main\",\"transport\":\"http-streamable\",\"evidence\":\"unsupported_transport\","
                + "\"startup_probe\":{\"state\":\"succeeded\",\"observed_at\":\"" + now + "\"}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"consecutive_failures\":0,\"configured_wait_seconds\":30,\"deadline_seconds\":60,\"last_success\":\"" + now + "\"}},"
                + "\"response-delivery\":{\"status\":\"ok\",\"state\":\"accepted\",\"details\":{\"accepted\":1,\"last_accepted\":\"" + now + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            assertFalse(RuntimeHealthProbe.isRemoteConnected(url, 0));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void diagnosticsShowHttpToolCatalogAsNotObservedUntilForwardedTraffic() throws Exception {
        File dir = Files.createTempDirectory("buddy-http-health-diagnostics-test").toFile();
        String now = Instant.now().toString();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"mcp\":{\"status\":\"unknown\",\"state\":\"not_observed\",\"limited\":false,\"details\":{"
                + "\"channel\":\"main\",\"transport\":\"http-streamable\",\"evidence\":\"unsupported_transport\","
                + "\"tools_list\":{\"ok\":false,\"complete\":false,\"partial\":false,\"limited\":false,\"retained_count\":0,\"tool_names\":[]},"
                + "\"startup_probe\":{\"state\":\"succeeded\",\"observed_at\":\"" + now + "\"}}},"
                + "\"control-plane\":{\"status\":\"ok\",\"state\":\"idle\",\"details\":{\"last_success\":\"" + now + "\"}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort()).getBytes(StandardCharsets.UTF_8));
            String summary = RuntimeHealthProbe.diagnostics(url);
            assertTrue(summary.contains("transport=http-streamable"));
            assertTrue(summary.contains("tools=not-observed"));
            assertTrue(summary.contains("startupProbe=succeeded"));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void diagnosticsExposeBoundedQueueAndDispatcherState() throws Exception {
        File dir = Files.createTempDirectory("buddy-dispatcher-health-test").toFile();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{"
                + "\"queue\":{\"status\":\"ok\",\"details\":{\"depth\":2,\"capacity\":128,"
                + "\"utilization\":0.015625,\"backpressure_seconds\":0.4}},"
                + "\"dispatcher\":{\"status\":\"ok\",\"details\":{\"active\":1,\"pool_limit\":16,"
                + "\"oldest_active_age_seconds\":12.5,\"timeouts\":0,\"accepting\":true}}}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort())
                    .getBytes(StandardCharsets.UTF_8));
            String diagnostic = RuntimeHealthProbe.diagnostics(url);
            assertTrue(diagnostic.contains("queue=2/128@0.016/backpressure=0.4s"));
            assertTrue(diagnostic.contains("dispatcher=1/16/oldest=12.5s/timeouts=0/accepting=true"));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }

    @Test public void diagnosticsMarkMissingQueueAndDispatcherAsUnknown() throws Exception {
        File dir = Files.createTempDirectory("buddy-missing-health-components-test").toFile();
        String body = "{\"schema_version\":1,\"live\":true,\"ready\":true,\"components\":{}}";
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = respondOnce(server, body);
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort())
                    .getBytes(StandardCharsets.UTF_8));
            String diagnostic = RuntimeHealthProbe.diagnostics(url);
            assertTrue(diagnostic.contains("queue=unknown"));
            assertTrue(diagnostic.contains("dispatcher=unknown"));
            responder.join(2000);
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }
    private Thread respondOnce(ServerSocket server, String body) {
        Thread responder = new Thread(() -> {
            try (Socket socket = server.accept()) {
                byte[] request = new byte[2048];
                socket.getInputStream().read(request);
                byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                OutputStream out = socket.getOutputStream();
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                        + payload.length + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.write(payload);
                out.flush();
            } catch (Exception ignored) { }
        });
        responder.start();
        return responder;
    }

    @Test public void requiresFreshCompleteIndependentReaChannelEvidence() throws Exception {
        assertTrue(RuntimeHealthProbe.isReaChannelReadySnapshot(reaHealthSnapshot(207, true, true, Instant.now().toString()), 207));
        assertFalse(RuntimeHealthProbe.isReaChannelReadySnapshot(reaHealthSnapshot(206, true, true, Instant.now().toString()), 207));
        assertFalse(RuntimeHealthProbe.isReaChannelReadySnapshot(reaHealthSnapshot(207, false, true, Instant.now().toString()), 207));
        assertFalse(RuntimeHealthProbe.isReaChannelReadySnapshot(reaHealthSnapshot(207, true, false, Instant.now().toString()), 207));
        assertFalse(RuntimeHealthProbe.isReaChannelReadySnapshot(reaHealthSnapshot(207, true, true, Instant.now().minusSeconds(601).toString()), 207));
    }
    private JSONObject reaHealthSnapshot(int count, boolean accepted, boolean sameGeneration, String acceptedAt) throws Exception {
        String generation = "rea-generation-1";
        JSONObject initialize = new JSONObject().put("ok", true).put("identity_complete", true).put("limited", false);
        String toolsObservedAt = Instant.parse(acceptedAt).minusSeconds(1).toString();
        JSONObject tools = new JSONObject().put("ok", true).put("complete", true).put("partial", false).put("limited", false)
                .put("retained_count", count).put("observed_at", toolsObservedAt);
        JSONObject response = new JSONObject().put("accepted", accepted).put("method", "tools/call")
                .put("child_generation", sameGeneration ? generation : "stale-generation")
                .put("catalog_revision", 4).put("accepted_at", acceptedAt);
        JSONObject details = new JSONObject().put("channel", "rea").put("transport", "stdio").put("child_state", "running")
                .put("child_generation", generation).put("catalog_revision", 4)
                .put("initialize", initialize).put("tools_list", tools).put("request_response", response);
        JSONObject component = new JSONObject().put("status", "ok").put("state", "ready").put("limited", false).put("details", details);
        return new JSONObject().put("schema_version", 1).put("live", true).put("components", new JSONObject().put("mcp-rea", component));
    }
}
