package app.lingxi.assistant.mcp;

import app.lingxi.assistant.net.TinyHttpServer;
import app.lingxi.assistant.util.Json;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class McpClientTest {
    @Test
    public void initializationAndPaginationShareOneAbsoluteDeadline() throws Exception {
        List<String> methods = Collections.synchronizedList(new ArrayList<>());
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            String body = request.body;
            if (body.contains("notifications/initialized")) methods.add("initialized");
            else if (body.contains("\"tools/list\"")) methods.add("list");
            else if (body.contains("\"initialize\"")) methods.add("initialize");
            java.util.concurrent.locks.LockSupport.parkNanos(100_000_000L);
            if (body.contains("notifications/initialized")) {
                response.beginFixed(202, "text/plain", 0);
                return;
            }
            Object id = Json.parseObject(body).get("id");
            Object result = body.contains("\"initialize\"")
                    ? Json.obj("protocolVersion", "2026-07-28")
                    : Json.obj("tools", Collections.emptyList());
            String payload = Json.write(Json.obj("jsonrpc", "2.0", "id", id,
                    "result", result));
            response.beginFixed(200, "application/json",
                    payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            response.writeBody(payload);
        })) {
            McpClient client = new McpClient(new McpConfig("home", server.baseUrl(),
                    "", Collections.singleton("missing")));
            long started = System.nanoTime();
            try {
                client.listTools(null, 150L);
                fail("the shared deadline must expire during initialization");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("deadline")
                        || expected.getMessage().contains("timed out"));
            }
            long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
            assertTrue("each RPC received a fresh budget: " + elapsedMs, elapsedMs < 450L);
            assertFalse("listing started after the shared deadline", methods.contains("list"));
        }
    }

    @Test
    public void schemaKeysAreCanonicalInsideNestedArrays() throws Exception {
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            if (request.body.contains("notifications/initialized")) {
                response.beginFixed(202, "text/plain", 0);
                return;
            }
            Object id = Json.parseObject(request.body).get("id");
            Object result;
            if (request.body.contains("\"initialize\"")) {
                result = Json.obj("protocolVersion", "2026-07-28");
            } else {
                Map<String, Object> nested = Json.obj("z", Json.obj("type", "string"),
                        "a", Json.obj("type", "string"));
                Map<String, Object> item = Json.obj("type", "object", "properties", nested);
                Map<String, Object> array = Json.obj("type", "array", "items", item);
                result = Json.obj("tools", Collections.singletonList(Json.obj(
                        "name", "ordered", "inputSchema", Json.obj("type", "object",
                                "properties", Json.obj("values", array)))));
            }
            String payload = Json.write(Json.obj("jsonrpc", "2.0", "id", id,
                    "result", result));
            response.beginFixed(200, "application/json",
                    payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            response.writeBody(payload);
        })) {
            McpClient client = new McpClient(new McpConfig("home", server.baseUrl(),
                    "", Collections.singleton("ordered")));
            List<McpTool> tools = client.listTools(null, 2_000L);
            assertEquals(1, tools.size());
            assertEquals("{\"properties\":{\"values\":{\"items\":{\"properties\":"
                            + "{\"a\":{\"type\":\"string\"},\"z\":{\"type\":\"string\"}},"
                            + "\"type\":\"object\"},\"type\":\"array\"}},\"type\":\"object\"}",
                    Json.write(tools.get(0).toToolSpec().getParameters()));
        }
    }

    @Test
    public void initializesListsAndCallsToolsOverSse() throws IOException {
        AtomicReference<String> protocolHeader = new AtomicReference<>();
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            protocolHeader.set(request.header("MCP-Protocol-Version"));
            String body = request.body;
            String payload;
            if (body.contains("notifications/initialized")) {
                response.beginFixed(202, "text/plain", 0);
                return;
            } else if (body.contains("\"initialize\"")) {
                payload = Json.write(Json.obj("jsonrpc", "2.0", "id", 1, "result",
                        Json.obj("protocolVersion", "2026-07-28", "capabilities", Json.obj())));
            } else if (body.contains("\"tools/list\"")) {
                payload = Json.write(Json.obj("jsonrpc", "2.0", "id", 2, "result",
                        Json.obj("tools", java.util.Arrays.asList(
                                Json.obj("name", "light_on", "description", "turn light on",
                                        "inputSchema", Json.obj("type", "object")),
                                Json.obj("name", "light_off", "description", "turn light off",
                                        "inputSchema", Json.obj("type", "object"))))));
            } else {
                payload = Json.write(Json.obj("jsonrpc", "2.0", "id", 3, "result",
                        Json.obj("content", Collections.singletonList(
                                Json.obj("type", "text", "text", "light on ok")))));
            }
            byte[] bytes = ("data: " + payload + "\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            response.beginFixed(200, "text/event-stream", bytes.length);
            response.writeBody("data: " + payload + "\n\n");
        })) {
            McpConfig config = new McpConfig("home", server.baseUrl() + "/mcp",
                    "tok", Collections.singleton("light_on"));
            McpClient client = new McpClient(config);
            client.initialize(null, 5_000L);
            assertEquals("2026-07-28", protocolHeader.get());

            List<McpTool> tools = client.listTools(null, 5_000L);
            assertEquals(1, tools.size());
            assertEquals("light_on", tools.get(0).getRemoteName());
            assertEquals("mcp_home_light_on", tools.get(0).getLocalName());

            assertEquals("light on ok",
                    client.callTool("light_on", null, null, 5_000L));
            try {
                client.callTool("light_off", null, null, 5_000L);
                fail("expected allow-list rejection");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("not allowed"));
            }
        }
    }
}
