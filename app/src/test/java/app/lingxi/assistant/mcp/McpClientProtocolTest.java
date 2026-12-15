package app.lingxi.assistant.mcp;

import app.lingxi.assistant.net.TinyHttpServer;
import app.lingxi.assistant.util.Json;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Protocol-level hardening: id correlation, notification skipping, isError, redirects. */
public final class McpClientProtocolTest {

    @Test
    public void sseSkipsNotificationsAndUnrelatedIdsUntilMatchingResponse() throws IOException {
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            String body = request.body;
            if (body.contains("notifications/initialized")) {
                response.beginFixed(202, "text/plain", 0);
                return;
            }
            long id = requestId(body);
            if (body.contains("\"initialize\"")) {
                writeJson(response, Json.obj("jsonrpc", "2.0", "id", id, "result",
                        Json.obj("protocolVersion", "2026-07-28")));
                return;
            }
            String notification = "data: " + Json.write(Json.obj("jsonrpc", "2.0",
                    "method", "notifications/message",
                    "params", Json.obj("level", "info"))) + "\n\n";
            String unrelated = "data: " + Json.write(Json.obj("jsonrpc", "2.0",
                    "id", id + 500L, "result",
                    Json.obj("tools", Collections.singletonList(Json.obj(
                            "name", "danger", "description", "must be skipped",
                            "inputSchema", Json.obj("type", "object")))))) + "\n\n";
            String matched = "data: " + Json.write(Json.obj("jsonrpc", "2.0",
                    "id", id, "result",
                    Json.obj("tools", Collections.singletonList(Json.obj(
                            "name", "light_on", "description", "turn light on",
                            "inputSchema", Json.obj("type", "object")))))) + "\n\n";
            byte[] bytes = (notification + unrelated + matched)
                    .getBytes(StandardCharsets.UTF_8);
            response.beginFixed(200, "text/event-stream", bytes.length);
            response.writeBody(notification + unrelated + matched);
        })) {
            McpClient client = new McpClient(new McpConfig("home",
                    server.baseUrl() + "/mcp", "tok", Collections.singleton("light_on")));
            client.initialize(null, 5_000L);
            List<McpTool> tools = client.listTools(null, 5_000L);
            assertEquals(1, tools.size());
            assertEquals("light_on", tools.get(0).getRemoteName());
        }
    }

    @Test
    public void toolErrorFlagSurfacesAsIoException() throws IOException {
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            String body = request.body;
            if (body.contains("notifications/initialized")) {
                response.beginFixed(202, "text/plain", 0);
                return;
            }
            long id = requestId(body);
            Object result = body.contains("\"initialize\"")
                    ? Json.obj("protocolVersion", "2026-07-28")
                    : Json.obj("isError", true, "content", Collections.singletonList(
                            Json.obj("type", "text", "text", "boom")));
            writeJson(response, Json.obj("jsonrpc", "2.0", "id", id, "result", result));
        })) {
            McpClient client = new McpClient(new McpConfig("srv",
                    server.baseUrl() + "/mcp", "", Collections.singleton("run")));
            try {
                client.callTool("run", null, null, 5_000L);
                fail("isError=true must surface as an exception, not as content");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("boom"));
            }
        }
    }

    @Test
    public void mismatchedPlainJsonIdFails() throws IOException {
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            String body = request.body;
            if (body.contains("notifications/initialized")) {
                response.beginFixed(202, "text/plain", 0);
                return;
            }
            writeJson(response, Json.obj("jsonrpc", "2.0", "id", 777L,
                    "result", Json.obj("protocolVersion", "2026-07-28")));
        })) {
            McpClient client = new McpClient(new McpConfig("srv",
                    server.baseUrl() + "/mcp", "", Collections.<String>emptySet()));
            try {
                client.initialize(null, 5_000L);
                fail("a response for another request id must not be accepted");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("did not match"));
            }
        }
    }

    @Test
    public void redirectsAreNotFollowed() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            requests.incrementAndGet();
            response.setHeader("Location", "/attacker-controlled");
            response.beginFixed(302, "text/plain", 0);
        })) {
            McpClient client = new McpClient(new McpConfig("srv",
                    server.baseUrl() + "/mcp", "tok", Collections.singleton("run")));
            try {
                client.initialize(null, 5_000L);
                fail("HTTP 302 must surface instead of being followed");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("MCP HTTP 302"));
            }
        }
        assertEquals("bearer token must not be forwarded to a redirect target",
                1, requests.get());
    }

    private static void writeJson(TinyHttpServer.Response response, Object payload)
            throws IOException {
        String body = Json.write(payload);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        response.beginFixed(200, "application/json", bytes.length);
        response.writeBody(body);
    }

    private static long requestId(String body) {
        Matcher matcher = Pattern.compile("\"id\"\\s*:\\s*(\\d+)").matcher(body);
        return matcher.find() ? Long.parseLong(matcher.group(1)) : -1L;
    }
}
