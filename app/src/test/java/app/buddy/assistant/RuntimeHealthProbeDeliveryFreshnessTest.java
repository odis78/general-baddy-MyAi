package app.buddy.assistant;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;

import static org.junit.Assert.*;

public final class RuntimeHealthProbeDeliveryFreshnessTest {
    @Test public void rejectsAcceptedDeliveryFromBeforeCurrentToolsDiscovery() throws Exception {
        Instant now = Instant.now();
        assertFalse(probe(now.minusSeconds(10), now.minusSeconds(20), now));
    }

    @Test public void acceptsDeliveryObservedAfterCurrentToolsDiscovery() throws Exception {
        Instant now = Instant.now();
        assertTrue(probe(now.minusSeconds(20), now.minusSeconds(5), now));
    }

    private static boolean probe(Instant toolsObservedAt, Instant acceptedAt, Instant now) throws Exception {
        JSONArray names = new JSONArray()
                .put("tool_a").put("tool_b").put("tool_c")
                .put("tool_d").put("tool_e").put("tool_f");
        JSONObject mcp = new JSONObject()
                .put("status", "ok")
                .put("state", "discovered")
                .put("limited", false)
                .put("details", new JSONObject()
                        .put("transport", "stdio")
                        .put("child_state", "running")
                        .put("child_generation", "generation-current")
                        .put("evidence", "same_child")
                        .put("initialize", new JSONObject()
                                .put("ok", true)
                                .put("identity_complete", true)
                                .put("limited", false))
                        .put("tools_list", new JSONObject()
                                .put("ok", true)
                                .put("complete", true)
                                .put("partial", false)
                                .put("limited", false)
                                .put("retained_count", 6)
                                .put("tool_names", names)
                                .put("observed_at", toolsObservedAt.toString())));
        JSONObject controlPlane = new JSONObject()
                .put("status", "ok")
                .put("details", new JSONObject()
                        .put("consecutive_failures", 0)
                        .put("configured_wait_seconds", 5)
                        .put("deadline_seconds", 10)
                        .put("last_success", now.toString()));
        JSONObject delivery = new JSONObject()
                .put("status", "ok")
                .put("details", new JSONObject()
                        .put("accepted", 1)
                        .put("last_accepted", acceptedAt.toString()));
        String body = new JSONObject()
                .put("schema_version", 1)
                .put("live", true)
                .put("ready", true)
                .put("components", new JSONObject()
                        .put("mcp", mcp)
                        .put("control-plane", controlPlane)
                        .put("response-delivery", delivery))
                .toString();

        File dir = Files.createTempDirectory("buddy-delivery-freshness").toFile();
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Thread responder = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    socket.getInputStream().read(new byte[4096]);
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    socket.getOutputStream().write(("HTTP/1.1 200 OK\\r\\nContent-Type: application/json\\r\\nContent-Length: "
                            + payload.length + "\\r\\nConnection: close\\r\\n\\r\\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().write(payload);
                    socket.getOutputStream().flush();
                } catch (Exception ignored) { }
            });
            responder.start();
            File url = new File(dir, "health.url");
            Files.write(url.toPath(), ("http://127.0.0.1:" + server.getLocalPort())
                    .getBytes(StandardCharsets.UTF_8));
            boolean result = RuntimeHealthProbe.isRemoteConnected(url, 6);
            responder.join(2000);
            return result;
        } finally {
            new File(dir, "health.url").delete();
            dir.delete();
        }
    }
}
