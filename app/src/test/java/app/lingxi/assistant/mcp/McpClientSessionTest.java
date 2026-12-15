package app.lingxi.assistant.mcp;

import app.lingxi.assistant.net.TinyHttpServer;
import app.lingxi.assistant.util.Json;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

public final class McpClientSessionTest {
    @Test
    public void sendsInitializedNotificationAndReusesServerSession() throws IOException {
        List<String> methods = new ArrayList<>();
        List<String> sessionHeaders = new ArrayList<>();
        List<String> bodies = new ArrayList<>();
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            String body = request.body;
            String method = body.contains("notifications/initialized")
                    ? "notifications/initialized"
                    : body.contains("tools/list") ? "tools/list" : "initialize";
            methods.add(method);
            bodies.add(body);
            sessionHeaders.add(request.header("MCP-Session-Id"));
            if ("notifications/initialized".equals(method)) {
                response.beginFixed(202, "text/plain", 0);
                return;
            }
            if ("initialize".equals(method)) {
                response.setHeader("MCP-Session-Id", "session-123");
            }
            String payload = Json.write(Json.obj("jsonrpc", "2.0",
                    "id", "initialize".equals(method) ? 1 : 2,
                    "result", "initialize".equals(method)
                            ? Json.obj("protocolVersion", "2026-07-28")
                            : Json.obj("tools", Collections.emptyList())));
            response.beginFixed(200, "application/json",
                    payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            response.writeBody(payload);
        })) {
            McpClient client = new McpClient(new McpConfig("session", server.baseUrl() + "/mcp",
                    "", Collections.<String>emptySet()));
            client.listTools(null, 5_000L);

            assertEquals(Arrays.asList("initialize", "notifications/initialized", "tools/list"),
                    methods);
            assertNull(sessionHeaders.get(0));
            assertEquals("session-123", sessionHeaders.get(1));
            assertEquals("session-123", sessionHeaders.get(2));
            assertFalse(bodies.get(1).contains("\"id\""));
        }
    }
}
