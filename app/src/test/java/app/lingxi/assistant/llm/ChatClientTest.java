package app.lingxi.assistant.llm;

import app.lingxi.assistant.net.TinyHttpServer;
import app.lingxi.assistant.util.Json;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class ChatClientTest {
    @Test
    public void normalizesBaseUrl() {
        assertEquals("https://h/v1/chat/completions",
                ChatClient.normalizeChatUrl("https://h/"));
        assertEquals("https://h/v1/chat/completions",
                ChatClient.normalizeChatUrl("https://h/v1"));
        assertEquals("https://h/v1/chat/completions",
                ChatClient.normalizeChatUrl("https://h/v1/chat/completions"));
        assertEquals("http://127.0.0.1:18080/v1/chat/completions",
                ChatClient.normalizeChatUrl("http://127.0.0.1:18080"));
    }

    @Test
    public void streamsContentAndAssemblesToolCalls() throws IOException {
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> authHeader = new AtomicReference<>();
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            requestBody.set(request.body);
            authHeader.set(request.header("Authorization"));
            response.beginStream(200, "text/event-stream");
            response.writeChunk(sse(Json.obj("choices", Collections.singletonList(
                    Json.obj("delta", Json.obj("content", "好"))))));
            Object toolDelta1 = Json.obj("index", 0, "id", "c1", "function", Json.obj(
                    "name", "sharjeck_execute", "arguments", "{\"text\":\"播放"));
            Object delta1 = Json.obj("delta", Json.obj("tool_calls",
                    Collections.singletonList(toolDelta1)));
            response.writeChunk(sse(Json.obj("choices", Collections.singletonList(delta1))));
            Object toolDelta2 = Json.obj("index", 0, "function", Json.obj(
                    "arguments", "音乐\"}"));
            Object delta2 = Json.obj("delta", Json.obj("tool_calls",
                    Collections.singletonList(toolDelta2)));
            response.writeChunk(sse(Json.obj("choices", Collections.singletonList(delta2))));
            response.writeChunk(sse(Json.obj("choices", Collections.singletonList(
                    Json.obj("delta", Json.obj(), "finish_reason", "tool_calls")))));
            response.writeChunk(sse(Json.obj("choices", Collections.emptyList(), "usage",
                    Json.obj("prompt_tokens", 120, "prompt_cache_hit_tokens", 64,
                            "prompt_cache_miss_tokens", 56))));
            response.writeChunk("data: [DONE]\n\n");
            response.finishChunked();
        })) {
            ChatClient client = new ChatClient(server.baseUrl(), "secret");
            ToolSpec tool = new ToolSpec("sharjeck_execute", "run",
                    Json.obj("type", "object"));
            ChatResponse response = client.stream(
                    Collections.singletonList(
                            Json.obj("role", "user", "content", "播放音乐")),
                    Collections.singletonList(tool), "ds-v4f", null, 5_000L);
            assertEquals("好", response.getContent());
            assertEquals(1, response.getToolCalls().size());
            ToolCall call = response.getToolCalls().get(0);
            assertEquals("sharjeck_execute", call.getName());
            assertEquals("播放音乐", call.argumentString("text"));
            assertEquals("tool_calls", response.getFinishReason());
            assertEquals(120L, response.getPromptTokens());
            assertEquals(64L, response.getPromptCacheHitTokens());
            assertEquals(56L, response.getPromptCacheMissTokens());

            Map<String, Object> body = Json.parseObject(requestBody.get());
            assertEquals("disabled", ((Map<?, ?>) body.get("thinking")).get("type"));
            assertEquals(Boolean.TRUE, body.get("stream"));
            assertEquals(Boolean.TRUE,
                    ((Map<?, ?>) body.get("stream_options")).get("include_usage"));
            assertEquals("Bearer secret", authHeader.get());
        }
    }

    @Test
    public void httpErrorsKeepStatusAndBoundedDiagnostic() throws IOException {
        String body = "{\"error\":{\"message\":\"visual request rejected: "
                + "012345678901234567890123456789012345678901234567890123456789"
                + "012345678901234567890123456789012345678901234567890123456789\"}}";
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            response.beginFixed(400, "application/json", body.getBytes().length);
            response.writeBody(body);
        })) {
            ChatClient client = new ChatClient(server.baseUrl(), "secret");
            try {
                client.stream(Collections.singletonList(Json.obj("role", "user", "content", "图")),
                        Collections.emptyList(), "ds-v4f", null, 5_000L);
                fail("HTTP 400 must fail");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("HTTP 400"));
                assertTrue(expected.getMessage().contains("visual request rejected"));
                assertTrue(expected.getMessage().length() < 160);
            }
        }
    }

    @Test
    public void non200IsRetriedThreeTimesBeforeFailing() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        String body = "{\"error\":\"busy\"}";
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            requests.incrementAndGet();
            response.beginFixed(429, "application/json", body.getBytes().length);
            response.writeBody(body);
        })) {
            ChatClient client = new ChatClient(server.baseUrl(), "secret");
            try {
                client.stream(Collections.emptyList(), Collections.emptyList(),
                        "ds-v4f", null, 5_000L);
                fail("four HTTP 429 responses must fail");
            } catch (ChatClient.HttpStatusException expected) {
                assertTrue(expected.getMessage().contains("HTTP 429"));
                assertTrue(expected.getMessage().contains("attempt 4/4"));
            }
        }
        assertEquals(4, requests.get());
    }

    @Test
    public void non200RetryStopsImmediatelyAfterSuccess() throws IOException {
        AtomicInteger requests = new AtomicInteger();
        String body = "{\"error\":\"busy\"}";
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            if (requests.incrementAndGet() < 3) {
                response.beginFixed(503, "application/json", body.getBytes().length);
                response.writeBody(body);
                return;
            }
            response.beginStream(200, "text/event-stream");
            response.writeChunk(sse(Json.obj("choices", Collections.singletonList(
                    Json.obj("delta", Json.obj("content", "恢复"))))));
            response.writeChunk("data: [DONE]\n\n");
            response.finishChunked();
        })) {
            ChatClient client = new ChatClient(server.baseUrl(), "secret");
            ChatResponse result = client.stream(Collections.emptyList(), Collections.emptyList(),
                    "ds-v4f", null, 5_000L);
            assertEquals("恢复", result.getContent());
        }
        assertEquals(3, requests.get());
    }

    private static String sse(Object event) {
        return "data: " + Json.write(event) + "\n\n";
    }
}
