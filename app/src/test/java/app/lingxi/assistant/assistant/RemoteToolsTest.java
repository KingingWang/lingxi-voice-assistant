package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.mcp.McpClient;
import app.lingxi.assistant.mcp.McpConfig;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

public final class RemoteToolsTest {
    private static TaskSession task(String mcp) {
        TaskSession task = new TaskSession(1L, new AppSettings.Snapshot(Json.obj(
                "api_base_url", "https://example.org", "api_key", "test",
                "mcp_json", mcp, "screen_all_requests", true)), () -> 0L, LoopMode.BASELINE);
        task.budget = new TaskBudget(0);
        return task;
    }

    private static String config(String name, String url, String token, String... allow) {
        return Json.write(Collections.singletonList(Json.obj(
                "name", name, "url", url, "token", token, "allow", Arrays.asList(allow))));
    }

    private static McpTool tool(String remoteName) {
        McpClient client = new McpClient(new McpConfig("unused", "https://example.org", "",
                Collections.emptySet()));
        return new McpTool(client, remoteName, "测试工具",
                Json.obj("type", "object", "properties", Json.obj()));
    }

    /** RemoteTools only needs the discovery surface, not a live HTTP connection. */
    private static final class FakeEndpoint implements RemoteTools.Endpoint {
        final List<McpTool> tools;
        volatile boolean fail;

        FakeEndpoint(List<McpTool> tools) { this(tools, false); }

        FakeEndpoint(List<McpTool> tools, boolean fail) {
            this.tools = tools;
            this.fail = fail;
        }

        @Override public List<McpTool> listTools(
                app.lingxi.assistant.llm.CancelToken token, long timeoutMs)
                throws IOException {
            if (fail) throw new IOException("offline");
            return tools;
        }

        @Override public boolean isLastListComplete() { return true; }
    }

    @Test public void declaresAllAllowedToolsAcrossEndpointsAndPagesWithoutKeywords() {
        List<McpTool> firstTools = new ArrayList<>();
        List<McpTool> secondTools = new ArrayList<>();
        for (int i = 1; i <= 13; i++) {
            (i <= 7 ? firstTools : secondTools).add(tool("tool_" + i));
        }
        String[] firstAllow = new String[7];
        String[] secondAllow = new String[6];
        for (int i = 0; i < 7; i++) firstAllow[i] = "tool_" + (i + 1);
        for (int i = 0; i < 6; i++) secondAllow[i] = "tool_" + (i + 8);
        String mcp = Json.write(Arrays.asList(
                Json.obj("name", "home", "url", "https://a.example/mcp", "token", "secret",
                        "allow", Arrays.asList(firstAllow)),
                Json.obj("name", "office", "url", "https://b.example/mcp", "token", "secret",
                        "allow", Arrays.asList(secondAllow))));
        RemoteTools tools = new RemoteTools();
        FakeEndpoint first = new FakeEndpoint(firstTools);
        FakeEndpoint second = new FakeEndpoint(secondTools);
        tools.setEndpointFactoryForTest(endpoint -> "home".equals(endpoint.getName()) ? first : second);

        Map<String, McpTool> result = tools.discover(task(mcp));

        assertEquals(13, result.size());
        List<String> sorted = new ArrayList<>(result.keySet());
        Collections.sort(sorted);
        assertEquals(sorted, new ArrayList<>(result.keySet()));
        assertFalse(Json.write(result.keySet()).contains("secret"));
        assertFalse(Json.write(result.keySet()).contains("a.example"));
        assertTrue(tools.lastSummary().contains("configured=2"));
        assertTrue(tools.lastSummary().contains("declared=13"));
        assertTrue(tools.lastSummary().contains("missing=0"));
    }

    @Test public void aliasCollisionsUseStableHashesAndOfflineEndpointsDoNotShiftThem() {
        // Two configured endpoints both expose a tool whose sanitized public name collides.
        String bothConfig = Json.write(Arrays.asList(
                Json.obj("name", "home", "url", "https://a.example/one", "token", "t",
                        "allow", Collections.singletonList("灯")),
                Json.obj("name", "home", "url", "https://b.example/two", "token", "t",
                        "allow", Collections.singletonList("灯"))));
        RemoteTools tools = new RemoteTools();
        tools.setEndpointFactoryForTest(endpoint -> new FakeEndpoint(
                Collections.singletonList(tool("灯"))));
        Map<String, McpTool> both = tools.discover(task(bothConfig));
        assertEquals(2, both.size());
        assertEquals(2, new java.util.HashSet<>(both.keySet()).size());
        for (McpTool tool : both.values()) {
            assertTrue(tool.getLocalName().length() <= 64);
            assertTrue(tool.getLocalName().matches("[a-z0-9_]{1,64}"));
        }

        // Same configuration, but endpoint A is offline: B's alias must not shift.
        RemoteTools offline = new RemoteTools();
        FakeEndpoint dead = new FakeEndpoint(Collections.singletonList(tool("灯")), true);
        FakeEndpoint alive = new FakeEndpoint(Collections.singletonList(tool("灯")));
        offline.setEndpointFactoryForTest(endpoint ->
                "https://a.example/one".equals(endpoint.getUrl()) ? dead : alive);
        Map<String, McpTool> recovered = offline.discover(task(bothConfig));
        assertEquals(1, recovered.size());
        String survivor = recovered.keySet().iterator().next();
        assertTrue(both.containsKey(survivor));
        assertFalse(both.get(survivor).getRemoteName().isEmpty());

        // A single-endpoint configuration has no collision, so the legacy name is kept
        // and it is a stable cross-task byte sequence for identical configurations.
        String aloneConfig = Json.write(Collections.singletonList(Json.obj(
                "name", "home", "url", "https://b.example/two", "token", "t",
                "allow", Collections.singletonList("灯"))));
        RemoteTools next = new RemoteTools();
        next.setEndpointFactoryForTest(endpoint ->
                new FakeEndpoint(Collections.singletonList(tool("灯"))));
        Map<String, McpTool> alone = next.discover(task(aloneConfig));
        assertEquals(1, alone.size());
        String aloneName = alone.keySet().iterator().next();
        RemoteTools again = new RemoteTools();
        again.setEndpointFactoryForTest(e -> new FakeEndpoint(Collections.singletonList(tool("灯"))));
        assertEquals(aloneName, again.discover(task(aloneConfig)).keySet().iterator().next());
    }

    @Test public void failedEndpointIsMissingNotCachedAndNextTaskRecovers() {
        String mcp = config("home", "https://a.example/mcp", "secret", "weather");
        RemoteTools tools = new RemoteTools();
        FakeEndpoint endpoint = new FakeEndpoint(Collections.singletonList(tool("weather")));
        endpoint.fail = true;
        tools.setEndpointFactoryForTest(ignored -> endpoint);
        assertTrue(tools.discover(task(mcp)).isEmpty());
        assertTrue(tools.lastSummary().contains("missing=1"));
        assertTrue(tools.lastSummary().contains("endpoint_unavailable"));

        endpoint.fail = false;
        assertEquals(1, tools.discover(task(mcp)).size());
    }

    @Test public void cacheDoesNotCrossConfigurationRevisions() {
        String original = config("home", "https://a.example/mcp", "one", "weather");
        RemoteTools tools = new RemoteTools();
        AtomicInteger created = new AtomicInteger();
        tools.setEndpointFactoryForTest(endpoint -> {
            created.incrementAndGet();
            return new FakeEndpoint(Collections.singletonList(tool("weather")));
        });
        assertEquals(1, tools.discover(task(original)).size());
        int afterFirst = created.get();
        assertEquals(1, tools.discover(task(original)).size());
        assertEquals(afterFirst, created.get());

        String revised = config("home", "https://a.example/mcp", "two", "weather");
        assertEquals(1, tools.discover(task(revised)).size());
        assertTrue(created.get() > afterFirst);
    }

    @Test public void allowedNameMissingFromRemoteListIsNotFabricated() {
        String mcp = config("home", "https://a.example/mcp", "", "missing_tool");
        RemoteTools tools = new RemoteTools();
        tools.setEndpointFactoryForTest(endpoint -> new FakeEndpoint(Collections.emptyList()));
        Map<String, McpTool> result = tools.discover(task(mcp));
        assertTrue(result.isEmpty());
        assertTrue(tools.lastSummary().contains("missing=1"));
    }

    @Test public void realPaginationUsesNextCursorAndStopsOnRepeatedCursor() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        app.lingxi.assistant.net.TinyHttpServer http = app.lingxi.assistant.net.TinyHttpServer.start(
                (request, response) -> {
                    calls.incrementAndGet();
                    boolean initialize = request.body.contains("\"initialize\"");
                    Map<String, Object> result;
                    if (initialize) {
                        result = Json.obj("protocolVersion", "2026-07-28");
                    } else if (request.body.contains("notifications/initialized")) {
                        response.beginFixed(202, "text/plain", 0);
                        return;
                    } else if (request.body.contains("page-2")) {
                        result = Json.obj("tools", Collections.singletonList(Json.obj(
                                "name", "tool_2", "inputSchema",
                                Json.obj("type", "object"))));
                    } else {
                        result = Json.obj("tools", Collections.singletonList(Json.obj(
                                "name", "tool_1", "inputSchema",
                                Json.obj("type", "object"))), "nextCursor", "page-2");
                    }
                    Object requestId = Json.parseObject(request.body).get("id");
                    String payload = Json.write(Json.obj("jsonrpc", "2.0",
                            "id", requestId, "result", result));
                    response.beginFixed(200, "application/json",
                            payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                    response.writeBody(payload);
                });
        try {
            McpClient client = new McpClient(new McpConfig("home", http.baseUrl() + "/mcp", "t",
                    new java.util.LinkedHashSet<>(Arrays.asList("tool_1", "tool_2"))));
            List<McpTool> tools = client.listTools(null, 5_000L);
            assertEquals(2, tools.size());
            assertTrue(client.isLastListComplete());
        } finally {
            http.close();
        }
    }

    @Test public void repeatedCursorIsIncompleteAndNeverCachedAsSuccess() throws IOException {
        List<String> bodies = new ArrayList<>();
        app.lingxi.assistant.net.TinyHttpServer http = app.lingxi.assistant.net.TinyHttpServer.start(
                (request, response) -> {
                    bodies.add(request.body);
                    boolean initialize = request.body.contains("\"initialize\"");
                    Map<String, Object> result;
                    if (initialize) {
                        result = Json.obj("protocolVersion", "2026-07-28");
                    } else if (request.body.contains("notifications/initialized")) {
                        response.beginFixed(202, "text/plain", 0);
                        return;
                    } else {
                        result = Json.obj("tools", Collections.singletonList(Json.obj(
                                "name", "tool_1", "inputSchema", Json.obj("type", "object"))),
                                "nextCursor", "same-page");
                    }
                    Object requestId = Json.parseObject(request.body).get("id");
                    String payload = Json.write(Json.obj("jsonrpc", "2.0",
                            "id", requestId, "result", result));
                    response.beginFixed(200, "application/json",
                            payload.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                    response.writeBody(payload);
                });
        try {
            McpClient client = new McpClient(new McpConfig("home", http.baseUrl() + "/mcp", "t",
                    new java.util.LinkedHashSet<>(Arrays.asList("tool_1", "tool_2"))));
            List<McpTool> tools = client.listTools(null, 5_000L);
            assertEquals(1, tools.size());
            assertFalse(client.isLastListComplete());
        } finally {
            http.close();
        }
    }
}
