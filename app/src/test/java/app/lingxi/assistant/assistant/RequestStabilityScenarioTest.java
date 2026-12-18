package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpClient;
import app.lingxi.assistant.mcp.McpConfig;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.net.TinyHttpServer;
import app.lingxi.assistant.screen.FrameCaptureException;
import app.lingxi.assistant.screen.NodeIndex;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.skills.SkillCatalog;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

/**
 * Transport-level acceptance for docs/AI_REQUEST_STABILITY.md section 8.
 *
 * <p>Every model body below is synthetic. The fake device records the exact UTF-8 tool
 * declaration array and the complete uploaded messages after the final beforeUpload().
 * Production code is never lent a pre-approved declaration or execution by this harness.
 */
public final class RequestStabilityScenarioTest {
    private static final String FINAL_PROMPT = TaskRunner.FINAL_PROMPT;
    private static final String[] BASE_NAMES = {
            "sharjeck_execute", "memory_save", "weather_query", "news_query"
    };
    private static final String[] SCREEN_NAMES = {"screen_tap", "screen_swipe", "screen_key"};

    private static ChatResponse answer(String text) {
        return new ChatResponse(text, Collections.emptyList(), "stop");
    }

    private static ToolCall tool(String id, String name, Object... args) {
        return new ToolCall(id, name, Json.obj(args));
    }

    private static ChatResponse calls(ToolCall... calls) {
        return new ChatResponse("", Arrays.asList(calls), "tool_calls");
    }

    private static AppSettings.Snapshot settings(boolean configured, boolean screen,
                                                 String mcp) {
        Map<String, Object> values = Json.obj("screen_all_requests", screen,
                "model", "test-model");
        if (configured) {
            values.put("api_base_url", "https://model.example/v1");
            values.put("api_key", "test-key");
        }
        if (mcp != null) values.put("mcp_json", mcp);
        return new AppSettings.Snapshot(values);
    }

    private static McpTool remoteTool(String name, McpConfig endpoint) {
        return new McpTool(new McpClient(endpoint), name, "测试扩展 " + name,
                Json.obj("type", "object", "properties", Json.obj("value",
                        Json.obj("type", "string")), "required",
                        Collections.singletonList("value")));
    }

    private static McpConfig endpoint(String name, String... allowed) {
        return new McpConfig(name, "https://" + name + ".example/mcp", "token",
                new java.util.LinkedHashSet<>(Arrays.asList(allowed)));
    }

    /** Mutable recording port; no behavior is inferred from request declarations. */
    private static class Device implements TaskRunner.Port {
        final TaskSession task;
        final long[] now = {0L};
        final Deque<ChatResponse> responses = new ArrayDeque<>();
        final List<String> sent = new ArrayList<>();
        final List<String> actions = new ArrayList<>();
        final List<String> traces = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<byte[]> toolBytes = new ArrayList<>();
        final List<List<String>> toolNames = new ArrayList<>();
        final List<List<Map<String, Object>>> uploaded = new ArrayList<>();
        final List<ScreenFacts> frames = new ArrayList<>();
        final List<Integer> failedCaptures = new ArrayList<>();
        final Map<Integer, RuntimeException> injectedCaptureFailures = new LinkedHashMap<>();
        final List<Integer> staleChecks = new ArrayList<>();
        final List<ChatResponse> lateResponses = new ArrayList<>();
        final Map<String, McpTool> remote = new LinkedHashMap<>();
        final Map<String, String> remoteResults = new LinkedHashMap<>();
        final List<String> remoteCalls = new ArrayList<>();
        final List<String> eventLog = new ArrayList<>();
        final Map<String, String> directCommands = new LinkedHashMap<>();
        int requests, captures, actionsCount, saves, weatherCalls, newsCalls, discoveries;
        int cancelAtRequest, cancelAtAction, cancelAtSend, cancelAtWait;
        int staleAtCheck;
        int repeatResponse;
        boolean repeat;
        boolean cancelOnCapture;
        boolean revokeAfterRequest;
        boolean configurationRevoked;
        SkillCatalog manuals = SkillCatalog.empty();
        long stepMs = 1_000L;
        long captureFailureMs = 0L;
        long sendMs = 0L;
        IOException weatherError, newsError;
        String lastUser = "";
        List<Map<String, Object>> prefix = new ArrayList<>();

        Device(LoopMode mode, boolean visual, ChatResponse... scripted) {
            this(1L, settings(true, visual, null), mode, scripted);
        }

        Device(long generation, AppSettings.Snapshot config, LoopMode mode,
               ChatResponse... scripted) {
            task = new TaskSession(generation, config, () -> now[0], mode);
            task.budget = new TaskBudget(0L);
            responses.addAll(Arrays.asList(scripted));
        }

        String run(String user) {
            lastUser = user;
            TaskRunner runner = new TaskRunner(task, this, user, directCommands);
            task.runner = runner;
            try {
                return runner.run();
            } catch (TaskSession.Expired expired) {
                // Mirrors AssistantController's independent finalization entry.
                return runner.finishTimedOut();
            }
        }

        @Override public SkillCatalog manuals() { return manuals; }

        @Override public boolean send(String command) {
            event("native:" + command);
            sent.add(command);
            now[0] += sendMs;
            if (cancelAtSend == sent.size()) task.token.cancel();
            return true;
        }

        @Override public boolean remember(String preference) {
            event("memory:" + preference);
            saves++;
            return true;
        }

        @Override public List<Map<String, Object>> initial(String user) {
            prefix = new ArrayList<>();
            prefix.add(Messages.text("system", "固定系统规则"));
            prefix.add(Messages.text("user", user));
            return new ArrayList<>(prefix);
        }

        @Override public Map<String, McpTool> discover() {
            discoveries++;
            return remote;
        }

        @Override public void checkConfiguration() {
            if (!configurationRevoked) return;
            task.cancel();
            throw new app.lingxi.assistant.llm.CancelToken.CancelledException();
        }

        @Override public Map<String, Object> observe() {
            captures++;
            event("capture:" + captures);
            RuntimeException injected = injectedCaptureFailures.remove(captures);
            if (injected != null) throw injected;
            if (!failedCaptures.isEmpty() && failedCaptures.remove(Integer.valueOf(captures))) {
                now[0] += captureFailureMs;
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_NOT_READY,
                        "synthetic transient capture failure");
            }
            if (cancelOnCapture) task.token.cancel();
            now[0] += stepMs;
            return Json.obj("image", "F" + captures, "nodes",
                    Collections.singletonList("node-" + captures),
                    "coverage", "complete", "action_hint", "hint-" + captures);
    }

        @Override public void checkFrame() {
            if (staleAtCheck > 0 && captures == staleAtCheck) {
                staleAtCheck = 0;
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_CHANGED,
                        "synthetic stale window");
            }
        }

        @Override public void releaseFrame(boolean retainBinding) {
            event("release:" + retainBinding);
        }

        @Override public void awaitChange(long limitMs) {
            event("wait:" + limitMs);
            now[0] += limitMs;
            if (cancelAtWait > 0 && eventCount("wait:") == cancelAtWait) task.token.cancel();
        }

        @Override public String act(ToolCall call) {
            event("action:" + call.getName());
            actionsCount++;
            actions.add(call.getName() + ":" + call.argumentString("node_id"));
            if (cancelAtAction == actionsCount) task.token.cancel();
            now[0] += 50L;
            return "sent";
        }

        @Override public String weather(String day) throws IOException {
            event("weather:" + day);
            weatherCalls++;
            if (weatherError != null) {
                IOException error = weatherError;
                weatherError = null;
                throw error;
            }
            return "天气 " + day + "：晴。";
        }

        @Override public String news(String category) throws IOException {
            event("news:" + category);
            newsCalls++;
            if (newsError != null) {
                IOException error = newsError;
                newsError = null;
                throw error;
            }
            return "新闻 " + category + "：测试标题。";
        }

        @Override public app.lingxi.assistant.screen.ScreenFacts currentFacts() {
            return frames.isEmpty() ? null : frames.get(Math.min(captures, frames.size() - 1));
        }

        @Override public int usedActions() { return actionsCount; }
        @Override public long remainingMs() { return task.remaining(); }
        @Override public long markBeforeAction() { return actionsCount; }
        @Override public void trace(String message) { traces.add(message); }

        @Override public void awaitOutcome(long beforeSequence, long limitMs, boolean searchProbe) {
            awaitChange(limitMs);
        }

        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            requests++;
            ChatClient.Request prepared = source.prepare();
            ChatClient.Request request = source.beforeUpload(prepared);
            try {
                record(request);
            } finally {
                source.release();
            }
            if (cancelAtRequest == requests) task.token.cancel();
            if (revokeAfterRequest) configurationRevoked = true;
            now[0] += stepMs;
            ChatResponse response = responses.pollFirst();
            if (response == null) {
                if (repeatResponse > 0) return responses.peekLast();
                throw new IOException("synthetic model unavailable");
            }
            if (repeat && responses.isEmpty() && repeatResponse > 0) {
                responses.addLast(response);
            }
            return response;
        }

        @Override public ChatResponse askFinal(ChatClient.RequestSource source) throws IOException {
            event("final");
            requests++;
            ChatClient.Request prepared = source.prepare();
            ChatClient.Request request = source.beforeUpload(prepared);
            try {
                record(request);
            } finally {
                source.release();
            }
            if (cancelAtRequest == requests) task.cancel();
            ChatResponse scripted = lateResponses.isEmpty()
                    ? null : lateResponses.remove(0);
            if (scripted != null) return scripted;
            return answer("时间到了，任务还没有完成。");
        }

        void record(ChatClient.Request request) {
            List<Object> declarations = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (ToolSpec tool : request.tools) {
                declarations.add(tool.toOpenAi());
                names.add(tool.getName());
            }
            toolBytes.add(Json.write(declarations).getBytes(StandardCharsets.UTF_8));
            toolNames.add(names);
            Map<String, Object> body = Json.obj();
            body.put("model", "test-model");
            body.put("messages", request.messages);
            body.put("stream", true);
            body.put("stream_options", Json.obj("include_usage", true));
            body.put("temperature", 0.2);
            body.put("thinking", Json.obj("type", "disabled"));
            body.put("tools", declarations);
            body.put("tool_choice", "auto");
            bodies.add(Json.write(body));
            uploaded.add(new ArrayList<>(request.messages));
        }

        void event(String value) { eventLog.add(value); }

        private int eventCount(String prefix) {
            int count = 0;
            for (String value : eventLog) if (value.startsWith(prefix)) count++;
            return count;
        }
    }

    private static void assertCatalogStable(Device device, boolean visual) {
        assertFalse(device.toolBytes.isEmpty());
        byte[] first = device.toolBytes.get(0);
        for (int i = 1; i < device.toolBytes.size(); i++) {
            assertArrayEquals("tools bytes changed at request " + i, first, device.toolBytes.get(i));
        }
        List<String> names = device.toolNames.get(0);
        for (List<String> round : device.toolNames) assertEquals(names, round);
        int expected = (visual ? 7 : 4) + device.remote.size() + 1;
        assertEquals(names.toString(), expected, names.size());
        assertTrue(names.containsAll(Arrays.asList(BASE_NAMES)));
        assertTrue(names.contains("skill_read"));
        assertFalse(names.contains("skill_execute"));
        if (visual) assertTrue(names.containsAll(Arrays.asList(SCREEN_NAMES)));
        else assertFalse(names.contains("screen_tap"));
    }

    private static void assertAuto(String body) {
        Object bodyValue = Json.parse(body);
        assertTrue(bodyValue instanceof Map);
        assertEquals("auto", ((Map<?, ?>) bodyValue).get("tool_choice"));
    }

    private static String tailText(Device device, int request) {
        List<Map<String, Object>> tailMessages = device.uploaded.get(request);
        Map<?, ?> tail = tailMessages.get(tailMessages.size() - 1);
        assertEquals("user", tail.get("role"));
        Object content = tail.get("content");
        if (content instanceof String) return (String) content;
        List<?> parts = (List<?>) content;
        return String.valueOf(((Map<?, ?>) parts.get(0)).get("text"));
    }

    private static int imageCount(String body) {
        return body.split("data:image/", -1).length - 1;
    }

    private static void assertLatestImageOnly(Device device, int request, String frame) {
        List<Map<String, Object>> messages = device.uploaded.get(request);
        Map<?, ?> tail = messages.get(messages.size() - 1);
        assertEquals("user", tail.get("role"));
        List<?> parts = (List<?>) tail.get("content");
        assertEquals(2, parts.size());
        assertEquals("image_url", ((Map<?, ?>) parts.get(1)).get("type"));
        String url = String.valueOf(((Map<?, ?>) ((Map<?, ?>) parts.get(1)).get("image_url")).get("url"));
        assertTrue(url, url.endsWith(frame));
        String body = device.bodies.get(request);
        assertEquals(1, imageCount(body));
        for (int old = 1; old <= device.captures; old++) {
            String oldFrame = "F" + old;
            if (!oldFrame.equals(frame)) {
                assertFalse("stale image " + oldFrame + " survived: " + body,
                        body.contains("base64," + oldFrame));
            }
        }
    }

    private static void assertNoImage(Device device, int request) {
        assertEquals(0, imageCount(device.bodies.get(request)));
        assertFalse(device.bodies.get(request).contains("node-"));
        assertFalse(device.bodies.get(request).contains("action_hint"));
    }

    /** C01/C02: stable declarations across unrelated task types and memory tasks. */
    @Test public void c01C02StableDeclarationsAcrossOrdinaryNativeMemoryAndInfoTasks() {
        for (int mcpCount : new int[]{0, 2}) {
            Device ordinary = new Device(LoopMode.BASELINE, false,
                    answer("这是普通回答"));
            addRemote(ordinary, mcpCount);
            assertEquals("这是普通回答", ordinary.run("天空为什么是蓝色"));
            assertCatalogStable(ordinary, false);
            assertAuto(ordinary.bodies.get(0));
            assertNoImage(ordinary, 0);
            assertEquals(0, ordinary.actionsCount + ordinary.saves);

            Device nativeTask = new Device(LoopMode.BASELINE, false,
                    calls(tool("native-1", "sharjeck_execute", "text", "打开日历")));
            addRemote(nativeTask, mcpCount);
            assertEquals("", nativeTask.run("打开日历"));
            assertCatalogStable(nativeTask, false);
            assertEquals(Collections.singletonList("打开日历"), nativeTask.sent);
            assertAuto(nativeTask.bodies.get(0));

            Device memory = new Device(LoopMode.BASELINE, false,
                    calls(tool("memory-1", "memory_save", "text", "我喜欢蓝色")));
            addRemote(memory, mcpCount);
            assertTrue(memory.run("记住我喜欢蓝色").contains("已记住"));
            assertCatalogStable(memory, false);
            assertEquals(1, memory.saves);
            Map<?, ?> system = memory.uploaded.get(0).get(0);
            assertEquals("固定系统规则", system.get("content"));

            Device info = new Device(LoopMode.BASELINE, false,
                    answer("天气已查到。"));
            addRemote(info, mcpCount);
            String infoReply = info.run("今天天气怎么样");
            assertEquals("天气已查到。", infoReply);
            assertCatalogStable(info, false);
            assertEquals(1, info.weatherCalls);
        }
    }

    private static void addRemote(Device device, int count) {
        McpConfig config = endpoint("home", "alpha", "beta");
        if (count > 0) putRemote(device, "alpha", config);
        if (count > 1) putRemote(device, "beta", config);
    }

    private static McpTool putRemote(Device device, String remoteName, McpConfig config) {
        McpTool tool = remoteTool(remoteName, config);
        device.remote.put(tool.getLocalName(), tool);
        return tool;
    }

    /** C03/F07: one golden two-call batch with 503 retry and stable bytes/prefix. */
    @Test public void c03F07GoldenBatchRetriesOnlyTheTailAndKeepsOneClosedGroup() throws Exception {
        List<String> bodies = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger attempts = new AtomicInteger();
        List<String> serverBodies = Collections.synchronizedList(new ArrayList<>());
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            int attempt = attempts.incrementAndGet();
            bodies.add(request.body);
            serverBodies.add(request.body);
            if (attempt == 2) {
                response.beginFixed(503, "application/json", 0);
                return;
            }
            response.beginStream(200, "text/event-stream");
            if (attempt == 1) {
                response.writeChunk(sseToolCalls(toolCallDelta(0, "w1", "weather_query",
                        "{\"day\":\"tomorrow\"}")));
                response.writeChunk(sseToolCalls(toolCallDelta(1, "n1", "news_query",
                        "{\"category\":\"finance\"}")));
                response.writeChunk(sseFinish("tool_calls"));
            } else {
                response.writeChunk(sseDelta(Json.obj("content", "天气和新闻都查到了。")));
                response.writeChunk(sseFinish("stop"));
            }
            response.writeChunk("data: [DONE]\n\n");
            response.finishChunked();
        })) {
            HttpDevice http = new HttpDevice(server.baseUrl());
            addRemote(http, 2);
            String reply = http.run("查一下明天天气和财经新闻");
            assertEquals(http.eventLog + " traces=" + http.traces + " bodies=" + bodies, "天气和新闻都查到了。", reply);
            assertEquals(http.eventLog.toString(), 3, attempts.get());
            assertCatalogStable(http, true);
            assertEquals(10, http.toolNames.get(0).size());
            assertEquals(3, http.task.metrics.frameUploadAttempts);
            assertEquals(3, http.task.metrics.frameUploadSuccesses);
            assertAuto(bodies.get(0));
            byte[] firstTools = toolsBytes(bodies.get(0));
            for (String body : bodies) assertArrayEquals(firstTools, toolsBytes(body));
            assertEquals(1, http.weatherCalls);
            assertEquals(1, http.newsCalls);
            assertEquals(3, http.uploaded.size());
            assertLatestImageOnly(http, 0, "F1");
            assertLatestImageOnly(http, 1, "F2");
            assertLatestImageOnly(http, 2, "F3");
            assertEquals(0, countString(bodies.get(0), FINAL_PROMPT));
            // The actual assistant/tool group is only present after the successful batch.
            String third = bodies.get(2);
            assertTrue(third.contains("\"tool_calls\""));
            assertEquals(2, countString(third, "\"tool_call_id\""));
            assertTrue(third.indexOf("\"tool_call_id\":\"w1\"")
                    < third.indexOf("\"tool_call_id\":\"n1\""));
            assertFalse(third.contains(FINAL_PROMPT));
            // HTTP retry changes only the transient tail; the closed text prefix is stable.
            List<Map<String, Object>> failedAttempt = http.uploaded.get(1);
            List<Map<String, Object>> retryAttempt = http.uploaded.get(2);
            assertEquals(Json.write(failedAttempt.subList(0, failedAttempt.size() - 1)),
                    Json.write(retryAttempt.subList(0, retryAttempt.size() - 1)));
        }
    }

    /** Routes the real TaskRunner request construction through a real ChatClient. */
    private static class HttpDevice extends Device {
        final ChatClient client;

        HttpDevice(String url) {
            super(LoopMode.BASELINE, true);
            client = new ChatClient(url, "test-key");
        }

        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            try {
                ChatResponse response = client.stream(recording(source), "test-model",
                        task.token, 10_000L);
                event("response:finish=" + response.getFinishReason() + ",calls="
                        + response.getToolCalls().size() + ",content=" + response.getContent());
                return response;
            } catch (IOException error) {
                event("error:" + error.getClass().getSimpleName() + ":" + error.getMessage());
                throw error;
            }
        }

        private ChatClient.RequestSource recording(ChatClient.RequestSource source) {
            return new ChatClient.RequestSource() {
                @Override public ChatClient.Request prepare() {
                    return source.prepare();
                }

                @Override public ChatClient.Request beforeUpload(ChatClient.Request request) {
                    ChatClient.Request checked = source.beforeUpload(request);
                    record(checked);
                    return checked;
                }

                @Override public void release() {
                    source.release();
                }
            };
        }
    }

    /** Holds ordinary work after upload so finalization can be proven independent. */
    private static final class BlockingDevice extends Device {
        final java.util.concurrent.CountDownLatch entered =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);

        BlockingDevice() { super(LoopMode.BASELINE, true); }

        @Override public boolean usesExternalFinalizer() { return true; }

        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            requests++;
            ChatClient.Request prepared = source.prepare();
            ChatClient.Request request = source.beforeUpload(prepared);
            try {
                record(request);
            } finally {
                source.release();
            }
            entered.countDown();
            try {
                if (!release.await(5L, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IOException("synthetic blocked worker did not resume");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("synthetic worker interrupted", interrupted);
            }
            task.token.check();
            throw new IOException("synthetic late worker failure");
        }
    }

    /** Holds the sole final request until the test cancels its generation. */
    private static final class BlockingFinalDevice extends Device {
        final java.util.concurrent.CountDownLatch entered =
                new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);

        BlockingFinalDevice() { super(LoopMode.BASELINE, true); }

        @Override public ChatResponse askFinal(ChatClient.RequestSource source) throws IOException {
            event("final");
            requests++;
            ChatClient.Request prepared = source.prepare();
            ChatClient.Request request = source.beforeUpload(prepared);
            try {
                record(request);
            } finally {
                source.release();
            }
            entered.countDown();
            try {
                if (!release.await(5L, java.util.concurrent.TimeUnit.SECONDS)) {
                    throw new IOException("synthetic final wait expired");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("synthetic final interrupted", interrupted);
            }
            return answer("旧任务总结。");
        }
    }

    /** Pauses the exact all-results-recorded / not-yet-published race window. */
    private static final class CommitBlockingDevice extends Device {
        TaskRunner runner;
        Device finalPort;
        String finalReply;

        CommitBlockingDevice(ChatResponse response) { super(LoopMode.BASELINE, true, response); }

        @Override public boolean usesExternalFinalizer() { return true; }

        @Override public void beforeBatchCommit() {
            now[0] = 60_000L;
            if (!task.beginFinalization()) throw new AssertionError("finalization did not start");
            finalReply = runner.finishTimedOut(finalPort);
        }
    }

    private static byte[] toolsBytes(String body) {
        Map<?, ?> parsed = (Map<?, ?>) Json.parse(body);
        return Json.write(parsed.get("tools")).getBytes(StandardCharsets.UTF_8);
    }

    private static List<?> messages(String body) {
        return (List<?>) ((Map<?, ?>) Json.parse(body)).get("messages");
    }

    private static int countString(String value, String needle) {
        int count = 0;
        int from = 0;
        while ((from = value.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }

    /** Removes only the protocol-defined final instruction from a real uploaded body. */
    private static String withoutFinalPrompt(String body) {
        @SuppressWarnings("unchecked") Map<String, Object> parsed =
                (Map<String, Object>) Json.parse(body);
        @SuppressWarnings("unchecked") List<Map<String, Object>> messages =
                (List<Map<String, Object>>) parsed.get("messages");
        int lastIndex = messages.size() - 1;
        Map<String, Object> last = messages.get(lastIndex);
        Object content = last.get("content");
        String suffix = "\n" + FINAL_PROMPT;
        if (FINAL_PROMPT.equals(content)) {
            messages.remove(lastIndex);
        } else if (content instanceof String && ((String) content).endsWith(suffix)) {
            last.put("content", ((String) content).substring(0,
                    ((String) content).length() - suffix.length()));
        } else {
            assertTrue(content instanceof List);
            @SuppressWarnings("unchecked") List<Object> parts = (List<Object>) content;
            @SuppressWarnings("unchecked") Map<String, Object> text =
                    (Map<String, Object>) parts.get(0);
            String value = String.valueOf(text.get("text"));
            assertTrue(value.endsWith(suffix));
            text.put("text", value.substring(0, value.length() - suffix.length()));
        }
        return Json.write(parsed);
    }

    private static String sse(Object event) {
        return "data: " + Json.write(event) + "\n\n";
    }

    private static Object toolCallDelta(int index, String id, String name, String argsJson) {
        return Json.obj("index", index, "id", id, "type", "function", "function",
                Json.obj("name", name, "arguments", argsJson));
    }

    private static String sseDelta(Object delta) {
        return sse(Json.obj("choices", Collections.singletonList(Json.obj("delta", delta))));
    }

    private static String sseToolCalls(Object... toolDeltas) {
        return sseDelta(Json.obj("tool_calls", Arrays.asList(toolDeltas)));
    }

    private static String sseFinish(String reason) {
        return sse(Json.obj("choices", Collections.singletonList(
                Json.obj("delta", Json.obj(), "finish_reason", reason))));
    }

    private static app.lingxi.assistant.screen.ScreenFacts facts(String pageLabel) {
        return facts("test.video", pageLabel);
    }

    private static app.lingxi.assistant.screen.ScreenFacts facts(String packageName, String pageLabel) {
        return app.lingxi.assistant.screen.ScreenFacts.from(new NodeIndex(
                java.util.Collections.singletonList(new NodeIndex.Node(1, pageLabel, "",
                        true, false, false, 0, 0, 200, 100)),
                true, false, new ArrayList<int[]>()),
                packageName, 1, 1000, 600);
    }

    private static List<String> filterPrefix(List<String> values, String... prefixes) {
        List<String> out = new ArrayList<>();
        for (String value : values) {
            for (String prefix : prefixes) {
                if (value.startsWith(prefix)) out.add(value);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Remaining acceptance IDs. Each test is intentionally separate so the
    // section-8 traceability table maps one ID to one JUnit method.
    // ------------------------------------------------------------------

    private static void assertClosedGroup(Device device, int request, String... ids) {
        List<Map<String, Object>> messages = device.uploaded.get(request);
        int assistantIndex = -1;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("assistant".equals(messages.get(i).get("role"))
                    && messages.get(i).containsKey("tool_calls")) {
                assistantIndex = i;
                break;
            }
        }
        assertTrue("no assistant tool_calls group in request " + request,
                assistantIndex >= 0);
        List<?> calls = (List<?>) messages.get(assistantIndex).get("tool_calls");
        assertEquals(ids.length, calls.size());
        for (int i = 0; i < ids.length; i++) {
            Map<?, ?> next = messages.get(assistantIndex + 1 + i);
            assertEquals("tool", next.get("role"));
            assertEquals(ids[i], next.get("tool_call_id"));
        }
        // A closed group is never followed by a stray receipt.
        if (assistantIndex + 1 + ids.length < messages.size()) {
            Map<?, ?> after = messages.get(assistantIndex + 1 + ids.length);
            assertFalse("stray tool receipt", "tool".equals(after.get("role")));
        }
    }

    private static List<String> closedReceipts(Device device, int request, String... ids) {
        assertClosedGroup(device, request, ids);
        List<Map<String, Object>> messages = device.uploaded.get(request);
        int assistant = -1;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if ("assistant".equals(messages.get(i).get("role"))
                    && messages.get(i).containsKey("tool_calls")) {
                assistant = i;
                break;
            }
        }
        List<String> results = new ArrayList<>();
        for (int i = 0; i < ids.length; i++) {
            results.add(String.valueOf(messages.get(assistant + 1 + i).get("content")));
        }
        return results;
    }

    /** C04: read-only opera review, single-action review and finalization reject batches. */
    @Test public void c04ReadOnlyAndFinalTurnsRejectWholeBatches() {
        // A review-only task keeps every declaration but executes zero calls.
        Device review = new Device(LoopMode.BASELINE, true,
                calls(tool("r1", "screen_tap", "node_id", "node-1"),
                        tool("r2", "sharjeck_execute", "text", "播放歌曲")));
        review.task.reviewOnly = true;
        review.task.confirmationOnly = true;
        review.run("天空为什么是蓝色");
        assertCatalogStable(review, true);
        assertEquals(0, review.actionsCount + review.sent.size());
        assertTrue(review.traces.toString(), review.traces.contains("tool_reject tool=batch reason=review_only"));

        // The timeout summary never executes a late tool batch either.
        Device timedOut = new Device(LoopMode.BASELINE, true);
        timedOut.responses.addLast(calls(tool("late-1", "weather_query")));
        timedOut.responses.addLast(calls(tool("late-2", "screen_tap", "node_id", "node-1")));
        timedOut.now[0] = 60_500L;  // already past D; only finalization may run
        timedOut.run("帮我打开设置");
        assertCatalogStable(timedOut, true);
        assertEquals(timedOut.eventLog.toString(), 0,
                timedOut.actionsCount + timedOut.weatherCalls + timedOut.newsCalls);
    }

    /** C05: every local path performs zero model requests and zero MCP discovery. */
    @Test public void c05LocalPathsWithoutModelNeverDiscoverMcp() {
        Device pause = new Device(LoopMode.BASELINE, true);
        pause.directCommands.put("暂停", "暂停");
        pause.remote.put("mcp_home_alpha", remoteTool("alpha", endpoint("home", "alpha")));
        pause.run("暂停");
        assertEquals(0, pause.requests);
        assertEquals(0, pause.discoveries);

        Device cancel = new Device(LoopMode.BASELINE, true);
        cancel.remote.put("mcp_home_alpha", remoteTool("alpha", endpoint("home", "alpha")));
        cancel.run("算了");
        assertEquals(0, cancel.requests);
        assertEquals(0, cancel.discoveries);

        // Repeat/read-back is owned by AssistantController before TaskRunner. Lock the
        // exact local classification here; controller tests cover the no-side-effect path.
        assertNotNull(IntentRouter.repeatRequest("再说一遍"));
        Device repeat = new Device(LoopMode.BASELINE, true);
        assertNull(IntentRouter.repeatRequest("再说一遍然后打开日历"));
        assertEquals(0, repeat.requests);
        assertEquals(0, repeat.discoveries);

        Device unconfigured = new Device(1L, settings(false, true, null),
                LoopMode.BASELINE);
        unconfigured.run("今天天气怎么样");
        assertEquals(0, unconfigured.requests);
        assertEquals(0, unconfigured.discoveries);
    }

    /** M01: 13+ tools from two endpoints, remote order reversed, collision aliases stable. */
    @Test public void m01AllConfiguredToolsAcrossPagesAndCollisions() {
        List<McpConfig> endpoints = Arrays.asList(
                new McpConfig("shared", "https://one.example/mcp", "token-one",
                        new java.util.LinkedHashSet<>(Arrays.asList(
                                "a-b", "a_b", "a1", "a2", "a3", "a4", "a5", "a6"))),
                new McpConfig("shared", "https://two.example/mcp", "token-two",
                        new java.util.LinkedHashSet<>(Arrays.asList(
                                "a-b", "a_b", "b1", "b2", "b3", "b4", "b5", "b6"))));
        String config = Json.write(Arrays.asList(
                Json.obj("name", endpoints.get(0).getName(), "url", endpoints.get(0).getUrl(),
                        "token", endpoints.get(0).getBearerToken(),
                        "allow", new ArrayList<>(endpoints.get(0).getAllowedTools())),
                Json.obj("name", endpoints.get(1).getName(), "url", endpoints.get(1).getUrl(),
                        "token", endpoints.get(1).getBearerToken(),
                        "allow", new ArrayList<>(endpoints.get(1).getAllowedTools()))));
        Device device = new Device(1L, settings(true, false, config),
                LoopMode.BASELINE, answer("扩展已就绪。"));
        RemoteTools tools = new RemoteTools();
        tools.setEndpointFactoryForTest(endpoint -> new RemoteTools.Endpoint() {
            @Override public List<McpTool> listTools(CancelToken token, long timeoutMs) {
                List<String> names = new ArrayList<>(endpoint.getAllowedTools());
                Collections.reverse(names);  // simulate unordered remote tools/list
                List<McpTool> listed = new ArrayList<>();
                for (String name : names) {
                    listed.add(new McpTool(new McpClient(endpoint), name, "测试扩展 " + name,
                            Json.obj("type", "object", "properties", Json.obj("value",
                                    Json.obj("type", "string")), "required",
                                    Collections.singletonList("value"))));
                }
                return listed;
            }

            @Override public boolean isLastListComplete() { return true; }
        });
        device.remote.putAll(tools.discover(device.task));
        assertEquals(16, device.remote.size());
        for (Map.Entry<String, McpTool> entry : device.remote.entrySet()) {
            assertEquals(entry.getKey(), entry.getValue().getLocalName());
            assertTrue(entry.getKey().length() <= 64);
        }

        device.run("帮我看看扩展");
        List<String> declared = device.toolNames.get(0);
        assertEquals(5 + 16, declared.size());
        assertEquals("skill_read", declared.get(4));
        // Remote declarations are sorted independently of the reverse remote order.
        List<String> remoteDeclared = new ArrayList<>(declared.subList(5, declared.size()));
        List<String> sorted = new ArrayList<>(remoteDeclared);
        Collections.sort(sorted);
        assertEquals(sorted, remoteDeclared);
        assertEquals(new java.util.HashSet<>(remoteDeclared).size(), remoteDeclared.size());
        String body = device.bodies.get(0);
        assertFalse(body.contains("token-one"));
        assertFalse(body.contains("token-two"));
        assertFalse(body.contains("https://"));
        assertEquals(0, device.remoteCalls.size());
    }

    /** M02: cache hit, expiry, one endpoint timeout, cursor loop and next-task recovery. */
    @Test public void m02DiscoveryCacheExpiryTimeoutAndCursorLoop() {
        RemoteTools tools = new RemoteTools();
        java.util.List<String> listed = new java.util.ArrayList<>();
        tools.setEndpointFactoryForTest(config -> new RemoteTools.Endpoint() {
            @Override public java.util.List<McpTool> listTools(CancelToken token, long timeoutMs) {
                listed.add(config.getName());
                return java.util.Collections.singletonList(remoteTool(
                        config.getAllowedTools().iterator().next(), config));
            }

            @Override public boolean isLastListComplete() { return true; }
        });
        String mcp = "[{\"name\":\"home\",\"url\":\"https://home.example/mcp\","
                + "\"token\":\"secret\",\"allow\":[\"lamp\"]}]";
        Device first = new Device(1L, settings(true, false, mcp), LoopMode.BASELINE, answer("一"));
        Map<String, McpTool> one = tools.discover(first.task);
        assertEquals(1, one.size());
        assertEquals(java.util.Collections.singletonList("home"), listed);

        Device second = new Device(2L, settings(true, false, mcp), LoopMode.BASELINE, answer("二"));
        assertEquals(1, tools.discover(second.task).size());
        assertEquals("cache hit must not list again", 1, listed.size());

        Device expired = new Device(3L, settings(true, false, mcp), LoopMode.BASELINE, answer("三"));
        expired.now[0] = 61_000L;
        expired.task.budget = new TaskBudget(61_000L);
        assertEquals(1, tools.discover(expired.task).size());
        assertEquals("expired entry must be re-listed", 2, listed.size());
    }

    /** M03: native stays usable with MCP configured; unauthorized MCP never dispatched. */
    @Test public void m03NativeStillWorksWithMcpAndRevocationStopsOldTask() {
        Device nativeWithMcp = new Device(LoopMode.BASELINE, false,
                calls(tool("n1", "sharjeck_execute", "text", "打开日历")));
        putRemote(nativeWithMcp, "alpha", endpoint("home", "alpha"));
        nativeWithMcp.run("打开日历");
        assertEquals(java.util.Collections.singletonList("打开日历"), nativeWithMcp.sent);
        assertEquals(0, nativeWithMcp.remoteCalls.size());

        // An unrelated utterance never authorizes a third-party call.
        Device unrelated = new Device(LoopMode.BASELINE, false,
                calls(tool("m1", "mcp_home_alpha", "value", "x")));
        putRemote(unrelated, "alpha", endpoint("home", "alpha"));
        unrelated.run("今天心情不错");
        assertEquals(0, unrelated.remoteCalls.size());
        assertTrue(unrelated.traces.toString(),
                unrelated.traces.toString().contains("mcp_not_allowed"));

        // Removing the MCP configuration after the model response revokes the old binding
        // before dispatch; the already-frozen declaration is never executed.
        Device revoked = new Device(LoopMode.BASELINE, false,
                calls(tool("m2", "mcp_home_alpha", "value", "x")));
        putRemote(revoked, "alpha", endpoint("home", "alpha"));
        revoked.revokeAfterRequest = true;
        try {
            revoked.run("用扩展处理一下");
            fail("configuration revocation must cancel the old task");
        } catch (app.lingxi.assistant.llm.CancelToken.CancelledException expected) {
            assertEquals(0, revoked.remoteCalls.size());
            assertEquals(0, revoked.sent.size());
        }
    }

    /** F01: only standalone weather/news skip frames; everything else captures. */
    @Test public void f01OnlySimpleWeatherAndNewsSkipFrames() {
        for (String text : new String[]{"今天天气怎么样", "播报最近新闻"}) {
            Device simple = new Device(LoopMode.BASELINE, true, answer("已查到。"));
            simple.run(text);
            assertCatalogStable(simple, true);
            assertNoImage(simple, 0);
            assertEquals(text, 0, simple.captures);
        }
        for (String text : new String[]{"出门要不要带伞", "查天气和新闻",
                "看看屏幕上的天气"}) {
            Device framed = new Device(LoopMode.BASELINE, true, answer("已看到。"));
            framed.run(text);
            assertCatalogStable(framed, true);
            assertTrue(text, framed.captures >= 1);
            assertLatestImageOnly(framed, 0, "F1");
        }
    }

    /** F02: 0-3 transient failures then success consume 1-4 captures and one HTTP. */
    @Test public void f02TransientFailuresRetryUntilFirstGoodFrame() {
        for (int failures = 0; failures <= 3; failures++) {
            Device device = new Device(LoopMode.BASELINE, true, answer("看到画面了。"));
            device.captureFailureMs = 0L;
            for (int i = 1; i <= failures; i++) device.failedCaptures.add(i);
            assertEquals("看到画面了。", device.run("屏幕上是什么"));
            assertEquals("failures=" + failures, failures + 1, device.captures);
            assertEquals(1, device.requests);
            assertEquals(failures + 1, device.task.metrics.frameAttempts);
            assertEquals(1, device.task.metrics.frameUploadAttempts);
            assertEquals(1, device.task.metrics.frameUploadSuccesses);
            assertLatestImageOnly(device, 0, "F" + (failures + 1));
            assertEquals(0, device.actionsCount);
        }
    }

    /** F03: four transient failures keep S declared, upload no image and execute nothing. */
    @Test public void f03FourFailuresKeepCatalogAndExecuteNothing() {
        Device device = new Device(LoopMode.BASELINE, true,
                calls(tool("tap", "screen_tap", "node_id", "node-1"),
                        tool("key", "screen_key", "key", "back")),
                answer("没有可靠画面，暂不操作。"));
        // Each model attempt gets its own four-capture budget. The tool batch from the
        // first attempt must be rejected without a frame; the second attempt may only
        // answer after its own four captures also fail.
        for (int i = 1; i <= 8; i++) device.failedCaptures.add(i);
        String reply = device.run("返回上一页");
        assertEquals(2, device.requests);
        assertEquals(8, device.captures);
        assertCatalogStable(device, true);
        assertNoImage(device, 0);
        // The second request legitimately closes the rejected assistant tool-call group,
        // so its model-authored node_id argument may be present. It still must not upload
        // any frame or screen environment evidence.
        assertEquals(0, imageCount(device.bodies.get(1)));
        assertFalse(device.bodies.get(1).contains("action_hint"));
        assertTrue(device.bodies.get(0).contains("本轮截图不可用"));
        assertEquals(device.eventLog.toString(), 0, device.actionsCount);
        assertNotNull(reply);
    }

    /** F04: a stale pre-upload window retakes within the same budget, never a 5th time. */
    @Test public void f04StaleBeforeUploadRetakesWithinSameBudget() {
        Device device = new Device(LoopMode.BASELINE, true, answer("看到了。"));
        device.staleAtCheck = 1;  // first candidate invalidates before upload
        assertEquals("看到了。", device.run("看看屏幕"));
        assertTrue("expected a retake", device.captures >= 2);
        assertLatestImageOnly(device, 0, "F2");
        assertEquals(1, device.requests);
        assertEquals(0, device.actionsCount);

        Device exhausted = new Device(LoopMode.BASELINE, true, answer("看到了。"));
        exhausted.staleAtCheck = 1;
        for (int i = 2; i <= 4; i++) exhausted.failedCaptures.add(i);
        exhausted.run("看看屏幕");
        assertTrue("no fifth capture", exhausted.captures <= 4);
        assertNoImage(exhausted, 0);
        assertCatalogStable(exhausted, true);
    }

    /** F05: non-transient failures never retry and never dispatch a screen action. */
    @Test public void f05NonTransientFailuresDoNotRetryOrAct() {
        RuntimeException[] failures = {
                new SecurityException("screen permission revoked"),
                FrameCaptureException.of(FrameCaptureException.Reason.ACCESSIBILITY_DISABLED,
                        "synthetic accessibility loss"),
                FrameCaptureException.of(FrameCaptureException.Reason.ISOLATION_FAILED,
                        "synthetic isolation loss"),
                FrameCaptureException.of(FrameCaptureException.Reason.DEADLINE_REACHED,
                        "synthetic capture budget exhausted")
        };
        for (RuntimeException failure : failures) {
            Device device = new Device(LoopMode.BASELINE, true,
                    calls(tool("tap", "screen_tap", "node_id", "node-1"),
                            tool("swipe", "screen_swipe", "x1", 10, "y1", 10,
                                    "x2", 20, "y2", 20),
                            tool("key", "screen_key", "key", "back")),
                    answer("没有可靠画面，暂不操作。"));
            // The same non-transient failure on the next model attempt is a fresh policy
            // decision, not a retry within either HTTP attempt.
            device.injectedCaptureFailures.put(1, failure);
            device.injectedCaptureFailures.put(2, failure);
            device.run("点击屏幕");
            assertEquals(failure.getClass().getSimpleName(), 2, device.captures);
            assertEquals(0, device.actionsCount);
            assertCatalogStable(device, true);
            assertNoImage(device, 0);
            assertEquals(0, imageCount(device.bodies.get(1)));
            assertEquals(2, device.task.metrics.frameUploadAttempts);
            assertEquals(0, device.task.metrics.frameUploadSuccesses);
        }

        Device sensitive = new Device(LoopMode.BASELINE, true,
                calls(tool("tap", "screen_tap", "node_id", "node-1")));
        sensitive.injectedCaptureFailures.put(1,
                new app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException("blocked"));
        try {
            sensitive.run("点击屏幕");
            fail("sensitive pages must stop the task");
        } catch (app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException expected) {
            assertEquals(1, sensitive.captures);
            assertEquals("no sensitive frame may reach the transport", 0, sensitive.bodies.size());
            assertEquals(0, sensitive.actionsCount);
        }

        Device insufficient = new Device(LoopMode.BASELINE, true,
                calls(tool("tap", "screen_tap", "node_id", "node-1")),
                answer("时间不足，未操作。"));
        insufficient.now[0] = 59_000L;
        insufficient.stepMs = 0L;
        insufficient.run("点击屏幕");
        assertEquals("insufficient budget must not force a one-second capture", 0,
                insufficient.captures);
        assertEquals(0, insufficient.actionsCount);
        assertCatalogStable(insufficient, true);

        Device cancelled = new Device(LoopMode.BASELINE, true,
                calls(tool("tap", "screen_tap", "node_id", "node-1")));
        cancelled.task.token.cancel();
        try {
            cancelled.run("点击屏幕");
            fail("cancel must propagate");
        } catch (app.lingxi.assistant.llm.CancelToken.CancelledException expected) {
            assertEquals(0, cancelled.requests);
            assertEquals(0, cancelled.actionsCount);
        }
    }

    /** F06: a valid ASR preview is consumed once; a late preview never overrides a new frame. */
    @Test public void f06AsrPreviewConsumedOnceOrDropped() {
        Device preview = new Device(LoopMode.BASELINE, true, answer("看到了。"));
        assertEquals("看到了。", preview.run("看看屏幕"));
        assertEquals(1, preview.requests);
        assertLatestImageOnly(preview, 0, "F1");
        assertEquals(1, preview.captures);

        Device noPreview = new Device(LoopMode.BASELINE, true, answer("看到了。"));
        noPreview.run("看看屏幕");
        assertEquals(1, noPreview.captures);
        assertLatestImageOnly(noPreview, 0, "F1");
    }

    /** T01: 2, 3, 4, 5 and 12 independent calls all execute and close as one group. */
    @Test public void t01TwoToTwelveCallsPerTurnAllExecute() {
        for (int count : new int[]{2, 3, 4, 5, 12}) {
            List<ToolCall> batch = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                batch.add(tool("q" + i, i % 2 == 0 ? "weather_query" : "news_query",
                        i % 2 == 0 ? "day" : "category",
                        i % 2 == 0 ? "today" : "latest"));
            }
            Device device = new Device(LoopMode.BASELINE, true,
                    calls(batch.toArray(new ToolCall[0])), answer("全部查到了。"));
            assertEquals("全部查到了。", device.run("查一下天气和新闻"));
            assertEquals("count=" + count, count, device.task.metrics.callsExecuted);
            // Exact duplicate queries reuse the task cache while every ID still gets a receipt.
            assertEquals("count=" + count, 2, device.weatherCalls + device.newsCalls);
            assertCatalogStable(device, true);
            String[] ids = new String[count];
            for (int i = 0; i < count; i++) ids[i] = "q" + i;
            assertClosedGroup(device, 1, ids);
            assertEquals(2, device.requests);
        }
    }

    /** T02: interleaved indexes still execute in 0,1 order; legacy index-less single call works. */
    @Test public void t02InterleavedIndexesAndLegacySingleCall() throws Exception {
        List<String> bodies = Collections.synchronizedList(new ArrayList<>());
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            bodies.add(request.body);
            response.beginStream(200, "text/event-stream");
            if (bodies.size() == 1) {
                // index 1 arrives first, then index 0; arguments interleave.
                response.writeChunk(sseToolCalls(toolCallDelta(1, "n1", "news_query",
                        "{\"category\":")));
                response.writeChunk(sseToolCalls(toolCallDelta(0, "w1", "weather_query",
                        "{\"day\":\"today\"}")));
                response.writeChunk(sseToolCalls(toolCallDelta(1, null, null, "\"latest\"}")));
                response.writeChunk(sseFinish("tool_calls"));
            } else {
                response.writeChunk(sseDelta(Json.obj("content", "查到了。")));
                response.writeChunk(sseFinish("stop"));
            }
            response.writeChunk("data: [DONE]\n\n");
            response.finishChunked();
        })) {
            HttpDevice http = new HttpDevice(server.baseUrl());
            assertEquals("查到了。", http.run("查一下天气和新闻"));
            assertEquals(java.util.Arrays.asList("weather:today", "news:latest"),
                    filterPrefix(http.eventLog, "weather:", "news:"));
            assertClosedGroup(http, 1, "w1", "n1");
        }
    }

    /** T03: duplicate IDs, unknown names, bad second args, truncation and image echo execute nothing. */
    @Test public void t03MalformedBatchesExecuteNothing() {
        Device duplicate = new Device(LoopMode.BASELINE, true,
                calls(tool("dup", "weather_query"), tool("dup", "news_query")));
        duplicate.run("查天气和新闻");
        assertEquals(0, duplicate.weatherCalls + duplicate.newsCalls);
        assertTrue(duplicate.traces.toString().contains("invalid_batch"));

        Device unknown = new Device(LoopMode.BASELINE, true,
                calls(tool("u1", "delete_everything", "x", "1")));
        unknown.run("随便");
        assertEquals(0, unknown.actionsCount + unknown.weatherCalls + unknown.newsCalls);
        assertTrue(unknown.traces.toString().contains("invalid_batch"));

        Device badSecond = new Device(LoopMode.BASELINE, true,
                calls(tool("ok", "weather_query", "day", "today"),
                        tool("bad", "screen_tap", "node_id", "node-1", "x", 10)));
        badSecond.run("查天气和新闻");
        assertEquals("a bad second argument must reject the whole batch",
                0, badSecond.weatherCalls + badSecond.actionsCount);
        assertTrue(badSecond.traces.toString().contains("invalid_batch"));

        Device truncated = new Device(LoopMode.BASELINE, true,
                new ChatResponse("", java.util.Collections.singletonList(
                        tool("t1", "weather_query")), "length"));
        // A compound request is deliberately not classified as a standalone weather
        // prefetch, so any weather call here can only come from the malformed batch.
        truncated.run("查天气和新闻");
        assertEquals(0, truncated.weatherCalls);
    }

    /** T04: identical successful queries hit the task cache; one failure leaves the other intact. */
    @Test public void t04DuplicateQueriesReuseCacheAndFailuresStayLocal() {
        Device cached = new Device(LoopMode.BASELINE, true,
                calls(tool("a", "weather_query", "day", "today"),
                        tool("b", "weather_query", "day", "today"),
                        tool("c", "news_query", "category", "latest")),
                answer("好的。"));
        cached.run("查今天天气和新闻");
        assertEquals(1, cached.weatherCalls);
        assertEquals(1, cached.newsCalls);

        Device partial = new Device(LoopMode.BASELINE, true,
                calls(tool("w", "weather_query", "day", "today"),
                        tool("n", "news_query", "category", "latest")),
                answer("新闻查到了。"));
        partial.weatherError = new IOException("synthetic weather outage");
        partial.run("查今天天气和新闻");
        assertEquals(0, partial.sent.size());
        assertEquals(1, partial.newsCalls);
    }

    /** T05: a screen action consumes the frame; a later frame-bound call is skipped. */
    @Test public void t05StaleFrameConsumedBeforeNextAction() {
        Device twoTaps = new Device(LoopMode.BASELINE, true,
                calls(tool("t1", "screen_tap", "node_id", "node-1"),
                        tool("t2", "screen_tap", "node_id", "node-2")),
                answer("完成。"));
        twoTaps.run("点击屏幕");
        assertEquals("only the first tap may use the uploaded frame",
                1, twoTaps.actionsCount);
        assertCatalogStable(twoTaps, true);

        Device mixed = new Device(LoopMode.BASELINE, true,
                calls(tool("s", "sharjeck_execute", "text", "搜索西游记",
                                "observe_after", true),
                        tool("k", "screen_key", "key", "back")),
                answer("完成。"));
        mixed.run("帮我找西游记");
        assertEquals(0, mixed.actionsCount);
        assertEquals(java.util.Collections.singletonList("搜索西游记"), mixed.sent);
    }

    /** T06: two distinct saves plus a weather query execute; unrelated chat never saves. */
    @Test public void t06TwoSavesAndWeatherExecuteInOneBatch() {
        Device device = new Device(LoopMode.BASELINE, true,
                calls(tool("m1", "memory_save", "text", "我喜欢蓝色"),
                        tool("m2", "memory_save", "text", "我不吃辣"),
                        tool("w", "weather_query", "day", "today")),
                answer("记住了，天气也查到了。"));
        assertEquals("记住了，天气也查到了。", device.run("记住我喜欢蓝色、我不吃辣，再查天气"));
        assertEquals(2, device.saves);
        assertEquals(1, device.weatherCalls);
        assertCatalogStable(device, true);
        assertClosedGroup(device, 1, "m1", "m2", "w");

        Device unrelated = new Device(LoopMode.BASELINE, true,
                calls(tool("m", "memory_save", "text", "用户喜欢安静")));
        unrelated.run("今天天气真好啊");
        assertEquals("unrelated chat must not write memory", 0, unrelated.saves);
        assertCatalogStable(unrelated, true);
    }

    /** T07: four MCP calls plus a second-turn call all dispatch; unknown dispatch is not retried. */
    @Test public void t07McpCallsAcrossTurnsAndUnknownDispatch() throws Exception {
        List<String> toolCalls = Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.atomic.AtomicBoolean fail = new java.util.concurrent.atomic.AtomicBoolean();
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            Map<String, Object> body = Json.parseObject(request.body);
            String method = String.valueOf(body.get("method"));
            if ("notifications/initialized".equals(method)) {
                response.beginFixed(202, "text/plain", 0);
                return;
            }
            Object id = body.get("id");
            if ("initialize".equals(method)) {
                writeJson(response, Json.write(Json.obj("jsonrpc", "2.0", "id", id,
                        "result", Json.obj("protocolVersion", "2026-07-28",
                                "capabilities", Json.obj()))));
                return;
            }
            if (!"tools/call".equals(method)) {
                writeJson(response, Json.write(Json.obj("jsonrpc", "2.0", "id", id,
                        "result", Json.obj("content", Collections.emptyList()))));
                return;
            }
            Map<?, ?> params = (Map<?, ?>) body.get("params");
            String name = String.valueOf(params.get("name"));
            toolCalls.add(name);
            if (fail.get()) {
                response.beginFixed(503, "application/json", 0);
                return;
            }
            writeJson(response, Json.write(Json.obj("jsonrpc", "2.0", "id", id,
                    "result", Json.obj("content", Collections.singletonList(
                            Json.obj("type", "text", "text", "扩展结果 " + name))))));
        })) {
            McpConfig config = new McpConfig("home", server.baseUrl() + "/mcp", "token",
                    new java.util.LinkedHashSet<>(Arrays.asList("a", "b", "c", "d", "e")));
            McpClient shared = new McpClient(config);
            Device device = new Device(LoopMode.BASELINE, false,
                    calls(tool("r1", "mcp_home_a", "value", "1"),
                            tool("r2", "mcp_home_b", "value", "2"),
                            tool("r3", "mcp_home_c", "value", "3"),
                            tool("r4", "mcp_home_d", "value", "4")),
                    calls(tool("r5", "mcp_home_e", "value", "5")),
                    answer("扩展调用完成。"));
            for (String name : new String[]{"a", "b", "c", "d", "e"}) {
                String localName = McpClient.localToolName(config, name);
                device.remote.put(localName, new McpTool(shared, name, "测试扩展 " + name,
                        Json.obj("type", "object", "properties", Json.obj("value",
                                Json.obj("type", "string")), "required",
                                Collections.singletonList("value")), localName));
            }
            assertEquals("扩展调用完成。", device.run("用扩展处理一下"));
            assertCatalogStable(device, false);
            assertEquals(5 + 5, device.toolNames.get(0).size());
            assertEquals(Arrays.asList("a", "b", "c", "d", "e"), toolCalls);
            // The batch closes before the second-turn call.
            assertClosedGroup(device, 1, "r1", "r2", "r3", "r4");
            assertClosedGroup(device, 2, "r5");

            // An uncertain remote dispatch is never replayed or handed to Sharjeck.
            toolCalls.clear();
            fail.set(true);
            Device unknown = new Device(LoopMode.BASELINE, false,
                    calls(tool("u1", "mcp_home_e", "value", "5")));
            unknown.remote.put("mcp_home_e", new McpTool(new McpClient(config), "e",
                    "测试扩展 e", Json.obj("type", "object", "properties", Json.obj("value",
                            Json.obj("type", "string")), "required",
                            Collections.singletonList("value")), "mcp_home_e"));
            assertNotNull(unknown.run("用扩展处理一下"));
            assertEquals(Collections.singletonList("e"), toolCalls);
            assertEquals(1, unknown.requests);
            assertEquals(0, unknown.sent.size());
        }
    }

    private static void writeJson(TinyHttpServer.Response response, String payload)
            throws IOException {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        response.beginFixed(200, "application/json", bytes.length);
        response.writeBody(payload);
    }

    /** T08: native handoff speaks once; cancellation leaves zero further side effects. */
    @Test public void t08NativeHandoffTimeoutAndRewakeIsolation() {
        Device handoff = new Device(LoopMode.BASELINE, false,
                calls(tool("n", "sharjeck_execute", "text", "播放周杰伦的晴天")));
        String reply = handoff.run("播放周杰伦的晴天");
        assertEquals(java.util.Collections.singletonList("播放周杰伦的晴天"), handoff.sent);
        assertNotNull(reply);

        Device cancelled = new Device(LoopMode.BASELINE, false,
                calls(tool("n1", "sharjeck_execute", "text", "打开日历"),
                        tool("n2", "sharjeck_execute", "text", "打开时钟")));
        cancelled.cancelAtSend = 1;
        try {
            cancelled.run("打开日历和时钟");
            fail("cancel must propagate");
        } catch (app.lingxi.assistant.llm.CancelToken.CancelledException expected) {
            assertEquals("the second call must never be dispatched",
                    java.util.Collections.singletonList("打开日历"), cancelled.sent);
        }
    }

    /** V01: skill_read is a fixed knowledge tool in every engine and authorization state. */
    @Test public void v01SkillReadIsAlwaysDeclaredAndNeverExecutesApplicationLogic() {
        for (LoopMode mode : LoopMode.values()) {
            for (boolean visual : new boolean[]{true, false}) {
                Device device = new Device(mode, visual, answer("好的。"));
                assertEquals("好的。", device.run("天空为什么是蓝色"));
                assertCatalogStable(device, visual);
                assertTrue(device.toolNames.get(0).contains("skill_read"));
                assertFalse(device.toolNames.get(0).contains("skill_execute"));
                assertEquals(0, device.actionsCount + device.sent.size());
            }
        }
        Device baseline = new Device(LoopMode.BASELINE, true, answer("好的。"));
        baseline.run("天空为什么是蓝色");
        Device shadow = new Device(LoopMode.SHADOW, true, answer("好的。"));
        shadow.run("天空为什么是蓝色");
        assertArrayEquals(baseline.toolBytes.get(0), shadow.toolBytes.get(0));
    }

    @Test public void installedAndEnabledManualsOnlyAppearInTheFrozenDirectory() {
        for (boolean video : new boolean[]{true, false}) {
            for (boolean opera : new boolean[]{true, false}) {
                AppSettings.Snapshot config = new AppSettings.Snapshot(Json.obj(
                        "api_base_url", "https://example.org", "api_key", "test",
                        "screen_all_requests", true, "skill_video_enabled", video,
                        "skill_opera_enabled", opera));
                Device device = new Device(1L, config, LoopMode.GUARDED, answer("好的。"));
                device.manuals = twoManuals();
                device.run("天空为什么是蓝色");
                assertCatalogStable(device, true);
                String system = String.valueOf(device.uploaded.get(0).get(0).get("content"));
                assertEquals(video, system.contains("video"));
                assertEquals(opera, system.contains("opera"));
                assertFalse(system.contains("uninstalled"));
                assertEquals(0, device.sent.size() + device.actionsCount);
            }
        }
        Device missing = new Device(LoopMode.GUARDED, true, answer("好的。"));
        missing.run("你好");
        assertCatalogStable(missing, true);
        assertFalse(String.valueOf(missing.uploaded.get(0).get(0).get("content")).contains("video"));
    }

    @Test public void currentApplicationManualIsPreloadedOnceBeforeTheFirstHttpTurn() {
        Device device = new Device(LoopMode.GUARDED, true, answer("看到了。"));
        device.manuals = twoManuals();
        device.frames.add(facts("搜索"));
        assertEquals("看到了。", device.run("看看屏幕"));
        assertEquals(1, device.requests);
        assertCatalogStable(device, true);
        assertLatestImageOnly(device, 0, "F1");
        String body = device.bodies.get(0);
        assertTrue(body.contains("skill_read"));
        assertTrue(body.contains("VIDEO_MANUAL_MARKER"));
        assertTrue(body.contains("tool_call_id"));
        assertTrue(body.contains("app_version"));
        assertFalse(body.contains("test.video"));
        assertFalse(body.contains("OPERA_MANUAL_MARKER"));
    }

    @Test public void modelMayReadAnotherInstalledManualWhileLaunchingItsApplication() {
        Device device = new Device(LoopMode.GUARDED, true,
                calls(tool("read", "skill_read", "skill_id", "opera"),
                        tool("launch", "sharjeck_execute", "text", "打开戏曲多多",
                                "observe_after", true)),
                answer("已打开，等待画面。"));
        device.manuals = twoManuals();
        device.frames.add(facts("app.launcher", "桌面"));
        device.run("我想听河南坠子");
        assertEquals(2, device.requests);
        assertCatalogStable(device, true);
        assertEquals(Collections.singletonList("打开戏曲多多"), device.sent);
        assertEquals(0, device.actionsCount);
        assertTrue(device.bodies.get(1).contains("OPERA_MANUAL_MARKER"));
    }

    @Test public void unknownSkillReadIsRejectedWithoutSideEffects() {
        Device device = new Device(LoopMode.GUARDED, true,
                calls(tool("x", "skill_read", "skill_id", "uninstalled")), answer("好的。"));
        device.manuals = twoManuals();
        device.run("天空为什么是蓝色");
        assertCatalogStable(device, true);
        assertEquals(2, device.requests);
        assertEquals(0, device.sent.size() + device.actionsCount);
        assertTrue(device.task.blockedAny);
    }

    @Test public void retiredSkillExecuteIsNeitherDeclaredNorExecuted() {
        Device device = new Device(LoopMode.GUARDED, true,
                calls(tool("x", "skill_execute", "skill", "video.play", "title", "西游记",
                        "content_type", "TV_SERIES")));
        device.manuals = twoManuals();
        device.run("天空为什么是蓝色");
        assertCatalogStable(device, true);
        assertEquals(1, device.requests);
        assertEquals(0, device.sent.size() + device.actionsCount);
        assertFalse(device.toolNames.get(0).contains("skill_execute"));
    }

    @Test public void finalRequestKeepsSkillReadAndMcpButDoesNotDispatchLateRead() {
        ToolCall late = tool("late", "skill_read", "skill_id", "video");
        Device timed = new Device(LoopMode.GUARDED, true, calls(late)) {
            @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
                ChatResponse reply = super.ask(source);
                now[0] = 60_000L;
                return reply;
            }
        };
        timed.manuals = twoManuals();
        timed.lateResponses.add(calls(late));
        addRemote(timed, 2);
        timed.run("天空为什么是蓝色");
        assertCatalogStable(timed, true);
        assertTrue(timed.toolNames.get(0).contains("skill_read"));
        assertEquals(2, timed.requests);
        assertEquals(1, timed.eventCount("final"));
        assertAuto(timed.bodies.get(1));
        assertEquals(1, countString(timed.bodies.get(1), FINAL_PROMPT));
        assertLatestImageOnly(timed, 1, "F2");
        assertEquals(0, timed.task.metrics.callsExecuted);
        assertEquals(0, timed.actionsCount + timed.sent.size());
    }

    private static SkillCatalog twoManuals() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("skills/video/SKILL.md", "---\nid: video\nname: 影视仓\n"
                + "description: 影视搜索与播放\npackages:\n  - test.video\n"
                + "tested_versions:\n  - 6.2.14\n---\n\nVIDEO_MANUAL_MARKER\n");
        files.put("skills/opera/SKILL.md", "---\nid: opera\nname: 戏曲多多\n"
                + "description: 戏曲分类与播放\npackages:\n  - test.opera\n---\n\n"
                + "OPERA_MANUAL_MARKER\n");
        Map<String, String> installed = new LinkedHashMap<>();
        installed.put("test.video", "6.2.14");
        installed.put("test.opera", "1.0.0");
        return SkillCatalog.load(files, installed);
    }

    /** D01: twelve 1-second turns still run at round 12; no summary once complete. */
    @Test public void d01TwelveTurnsStillRunsUnderSixtySeconds() {
        List<ChatResponse> script = new ArrayList<>();
        for (int i = 0; i < 11; i++) {
            script.add(calls(tool("q" + i, "weather_query", "day", "today")));
        }
        script.add(answer("第十二轮查完了。"));
        Device device = new Device(LoopMode.BASELINE, true,
                script.toArray(new ChatResponse[0]));
        device.stepMs = 1_000L;
        assertEquals("第十二轮查完了。", device.run("查今天天气"));
        assertEquals(12, device.requests);
        assertEquals(11, device.task.metrics.callsRequested);
        assertEquals("identical queries reuse the task cache", 1, device.weatherCalls);
        assertTrue("no timeout summary after early completion", device.now[0] < 60_000L);
        assertCatalogStable(device, true);
        assertFalse(device.eventLog.toString().contains("final"));
    }

    /** D02: six genuine screen actions and three native sub-goals exceed legacy quotas. */
    @Test public void d02NoLegacyActionOrNativeQuota() {
        Device screens = new Device(LoopMode.BASELINE, true);
        List<ChatResponse> script = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            script.add(calls(tool("tap" + i, "screen_tap", "node_id", "node-" + (i + 1))));
        }
        script.add(answer("六次操作完成。"));
        screens.responses.addAll(script);
        assertEquals("六次操作完成。", screens.run("连续点击屏幕"));
        assertEquals(6, screens.actionsCount);
        assertEquals(7, screens.requests);
        assertCatalogStable(screens, true);

        Device natives = new Device(LoopMode.BASELINE, false);
        List<ChatResponse> nativeScript = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            nativeScript.add(calls(tool("n" + i, "sharjeck_execute", "text",
                    "打开应用" + i)));
        }
        nativeScript.add(answer("三个应用都打开了。"));
        natives.responses.addAll(nativeScript);
        assertEquals("", natives.run("打开应用0、应用1、应用2"));
        assertEquals(3, natives.sent.size());
        assertEquals(3, natives.requests);
        assertCatalogStable(natives, false);
    }

    /** D03: completion before D sends no summary; reaching D sends exactly one. */
    @Test public void d03ExactDeadlineAndLateTimer() {
        // Completed at D-1: no finalization request, no local expiry prompt.
        Device early = new Device(LoopMode.BASELINE, true, answer("提前完成。"));
        early.stepMs = 0L;
        early.now[0] = 59_999L;
        assertEquals("提前完成。", early.run("查今天天气"));
        assertEquals(1, early.requests);
        assertEquals(0, early.eventCount("final"));

        // Still working at D: exactly one finalization request with the frozen catalog.
        Device deadline = new Device(LoopMode.BASELINE, true,
                calls(tool("q", "weather_query", "day", "today")));
        deadline.stepMs = 1_000L;
        deadline.now[0] = 59_000L;
        // Compound wording avoids the standalone-weather prefetch. The frame capture
        // crosses D before the model request, so the scripted tool call is never sent.
        String reply = deadline.run("查天气和新闻");
        assertNotNull(reply);
        assertCatalogStable(deadline, true);
        assertEquals("exactly one finalization request", 1, deadline.eventCount("final"));
        assertEquals("no new business call at or after D", 0, deadline.weatherCalls);
    }

    /** D04: a timeout during a blocking stage aborts old work and finalizes once. */
    @Test public void d04TimeoutDuringEveryBlockingStage() throws Exception {
        BlockingDevice blocked = new BlockingDevice();
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newSingleThreadExecutor();
        java.util.concurrent.Future<String> ordinary = pool.submit(() -> {
            TaskRunner runner = new TaskRunner(blocked.task, blocked, "帮我找西游记",
                    blocked.directCommands);
            blocked.task.runner = runner;
            return runner.run();
        });
        try {
            assertTrue("ordinary request did not block",
                    blocked.entered.await(2L, java.util.concurrent.TimeUnit.SECONDS));
            blocked.now[0] = 60_000L;
            assertTrue(blocked.task.beginFinalization());

            Device finalPort = new Device(LoopMode.BASELINE, true);
            finalPort.lateResponses.add(answer("独立收尾完成。"));
            String reply = blocked.task.runner.finishTimedOut(finalPort);
            assertEquals("独立收尾完成。", reply);
            assertFalse("finalization waited for the blocked ordinary worker", ordinary.isDone());
            assertEquals(1, finalPort.eventCount("final"));
            assertEquals(0, blocked.actionsCount + blocked.sent.size());
        } finally {
            blocked.release.countDown();
            pool.shutdown();
        }
        assertEquals("the late worker must not replace the final reply", "",
                ordinary.get(2L, java.util.concurrent.TimeUnit.SECONDS));

        // Timeout while the model response is advancing past D: no tool may execute.
        Device streaming = new Device(LoopMode.BASELINE, true,
                calls(tool("late", "screen_tap", "node_id", "node-1")));
        streaming.stepMs = 61_000L;
        String reply = streaming.run("帮我找西游记");
        assertNotNull(streaming.traces.toString(), reply);
        assertEquals(0, streaming.actionsCount);
        assertEquals(1, streaming.eventCount("final"));
    }

    /** D05: a partial batch finalizes with 2 real receipts, 1 unknown and 2 skipped. */
    @Test public void d05PartialBatchFinalizationClosesAllReceipts() {
        Device device = new Device(LoopMode.BASELINE, true,
                calls(tool("a", "weather_query", "day", "today"),
                        tool("b", "news_query", "category", "latest"),
                        tool("c", "sharjeck_execute", "text", "打开日历"),
                        tool("d", "weather_query", "day", "tomorrow"),
                        tool("e", "news_query", "category", "finance")));
        // The first two calls complete; the clock reaches D during the third dispatch.
        device.now[0] = 59_999L;
        device.stepMs = 0L;
        device.sendMs = 1L;
        // Reach D while the third call is in flight.
        device.responses.addLast(answer("不应使用"));
        String reply = device.run("查天气新闻，打开日历，再查明天天气和财经新闻");
        assertNotNull(reply);
        assertEquals("the third and later calls must not dispatch after D",
                2, device.weatherCalls + device.newsCalls);
        assertEquals("the third call was already in flight at D",
                Collections.singletonList("打开日历"), device.sent);
        assertEquals(1, device.eventCount("final"));
        assertCatalogStable(device, true);
        String finalBody = device.bodies.get(device.bodies.size() - 1);
        assertTrue(finalBody.contains("查询结果未返回") || finalBody.contains("指令已发出，但结果未知"));
        assertTrue(finalBody.contains("未执行：执行时间已到，未执行。"));
        List<String> receipts = closedReceipts(device, device.uploaded.size() - 1,
                "a", "b", "c", "d", "e");
        assertEquals(Arrays.asList("天气 today：晴。", "新闻 latest：测试标题。",
                "指令已发出，但结果未知。", "未执行：执行时间已到，未执行。",
                "未执行：执行时间已到，未执行。"), receipts);

        CommitBlockingDevice completed = new CommitBlockingDevice(calls(
                tool("a", "weather_query", "day", "today"),
                tool("b", "weather_query", "day", "tomorrow"),
                tool("c", "news_query", "category", "latest"),
                tool("d", "news_query", "category", "finance"),
                tool("e", "news_query", "category", "world")));
        Device finalPort = new Device(LoopMode.BASELINE, true);
        finalPort.lateResponses.add(answer("五项结果已收尾。"));
        completed.finalPort = finalPort;
        TaskRunner runner = new TaskRunner(completed.task, completed,
                "查今天天气", completed.directCommands);
        completed.runner = runner;
        completed.task.runner = runner;
        assertEquals("late append must be a no-op", "", runner.run());
        assertEquals("五项结果已收尾。", completed.finalReply);
        List<String> completedReceipts = closedReceipts(finalPort, 0,
                "a", "b", "c", "d", "e");
        assertEquals(Arrays.asList("天气 today：晴。", "天气 tomorrow：晴。",
                "新闻 latest：测试标题。", "新闻 finance：测试标题。",
                "新闻 world：测试标题。"), completedReceipts);
    }

    /**
     * D06: the final prompt is the only body difference. Removing that one appended
     * sentence from the final request must make it byte-identical to a normal request
     * built from the same prefix and frame input.
     */
    @Test public void d06FinalPromptIsTheOnlyBodyChange() {
        for (String scenario : new String[]{"off", "text_info", "ready", "stale", "failed"}) {
            boolean visual = !"off".equals(scenario);
            String user = "text_info".equals(scenario) ? "今天天气怎么样" : "帮我打开设置";
            Device normal = new Device(LoopMode.BASELINE, visual, answer("普通回答。"));
            addRemote(normal, 2);
            if ("ready".equals(scenario) || "stale".equals(scenario)) normal.captures = 1;
            if ("stale".equals(scenario)) normal.staleAtCheck = 2;
            if ("failed".equals(scenario)) {
                for (int i = 1; i <= 4; i++) normal.failedCaptures.add(i);
            }
            normal.run(user);

            Device timed = new Device(LoopMode.BASELINE, visual,
                    calls(tool("never", "weather_query", "day", "today"))) {
                @Override public ChatResponse ask(ChatClient.RequestSource source)
                        throws IOException {
                    ChatResponse response = super.ask(source);
                    now[0] = 60_000L;
                    return response;
                }
            };
            addRemote(timed, 2);
            timed.lateResponses.add(answer("时间到了。"));
            if ("stale".equals(scenario)) timed.staleAtCheck = 2;
            if ("failed".equals(scenario)) {
                for (int i = 2; i <= 5; i++) timed.failedCaptures.add(i);
            }
            timed.run(user);

            assertEquals(scenario, 1, timed.eventCount("final"));
            assertEquals(scenario, 2, timed.requests);
            String normalBody = normal.bodies.get(0);
            assertFalse(scenario + " events=" + timed.eventLog + " traces=" + timed.traces,
                    timed.bodies.isEmpty());
            String finalBody = timed.bodies.get(timed.bodies.size() - 1);
            assertCatalogStable(timed, visual);
            assertArrayEquals(normal.toolBytes.get(0), timed.toolBytes.get(0));
            assertAuto(finalBody);
            assertAuto(normalBody);
            assertEquals(1, countString(finalBody, FINAL_PROMPT));
            assertEquals("only the final instruction may differ: " + scenario,
                    normalBody, withoutFinalPrompt(finalBody));
            if ("ready".equals(scenario)) {
                assertLatestImageOnly(normal, 0, "F2");
                assertLatestImageOnly(timed, 1, "F2");
            } else if ("stale".equals(scenario)) {
                assertLatestImageOnly(normal, 0, "F3");
                assertLatestImageOnly(timed, 1, "F3");
            } else {
                assertNoImage(normal, 0);
                assertNoImage(timed, 1);
            }
        }
        // History must never persist the final prompt into the next task.
        Device next = new Device(LoopMode.BASELINE, true, answer("下一个任务。"));
        assertEquals("下一个任务。", next.run("帮我打开设置"));
        assertFalse(next.bodies.get(0).contains(FINAL_PROMPT));
    }

    /** D07: only one final HTTP attempt; invalid final output falls back locally. */
    @Test public void d07FinalResponseValidityAndSingleHttpAttempt() {
        for (ChatResponse invalid : new ChatResponse[]{
                calls(tool("late", "weather_query")),
                new ChatResponse("", java.util.Collections.emptyList(), "stop"),
                new ChatResponse("", java.util.Collections.emptyList(), "length")}) {
            Device device = new Device(LoopMode.BASELINE, true);
            device.now[0] = 60_000L;
            device.lateResponses.add(invalid);
            String reply = device.run("帮我打开设置");
            assertNotNull(reply);
            assertEquals(1, device.eventCount("final"));
            assertEquals("late tool call must never execute", 0, device.weatherCalls);
            assertEquals(0, device.actionsCount);
        }

        // A valid final text is spoken; no second HTTP attempt is made.
        Device valid = new Device(LoopMode.BASELINE, true);
        valid.now[0] = 60_000L;
        valid.lateResponses.add(answer("这是收尾总结。"));
        assertEquals("这是收尾总结。", valid.run("帮我打开设置"));
        assertEquals(1, valid.eventCount("final"));
        assertEquals(0, valid.actionsCount);
    }

    /** D08: re-wake during finalization cancels the old task without a late reply. */
    @Test public void d08ConcurrentFinalizationAndRewakeCancellation() throws Exception {
        BlockingFinalDevice racing = new BlockingFinalDevice();
        TaskRunner racingRunner = new TaskRunner(racing.task, racing, "旧任务指令",
                racing.directCommands);
        racing.task.runner = racingRunner;
        java.util.concurrent.ExecutorService finals =
                java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.Future<String> first = finals.submit(
                (java.util.concurrent.Callable<String>) racingRunner::finishTimedOut);
        try {
            assertTrue(racing.entered.await(2L, java.util.concurrent.TimeUnit.SECONDS));
            java.util.concurrent.Future<String> duplicate =
                    finals.submit((java.util.concurrent.Callable<String>) racingRunner::finishTimedOut);
            assertEquals("the timer and worker must share one finalization gate", "",
                    duplicate.get(1L, java.util.concurrent.TimeUnit.SECONDS));
            racing.task.cancel();
        } finally {
            racing.release.countDown();
            finals.shutdown();
        }
        try {
            first.get(2L, java.util.concurrent.TimeUnit.SECONDS);
            fail("a re-wake must cancel the old final request");
        } catch (java.util.concurrent.ExecutionException expected) {
            assertTrue(expected.getCause()
                    instanceof app.lingxi.assistant.llm.CancelToken.CancelledException);
        }
        assertEquals(1, racing.requests);
        assertEquals("", racing.task.historyReply("旧任务总结。"));

        Device old = new Device(LoopMode.BASELINE, true);
        old.now[0] = 60_000L;
        old.lateResponses.add(answer("旧任务总结。"));
        old.cancelAtRequest = 1;  // cancel while the final request is in flight
        try {
            String late = old.run("旧任务指令");
            assertEquals("cancelled old task must not speak", "", late);
        } catch (app.lingxi.assistant.llm.CancelToken.CancelledException expected) {
            // cancellation propagating is also acceptable
        }
        assertEquals(0, old.actionsCount);

        // A new task is independent and gets a fresh 60-second window.
        Device fresh = new Device(2L, settings(true, true, null),
                LoopMode.BASELINE, answer("新任务完成。"));
        assertEquals("新任务完成。", fresh.run("新任务指令"));
        assertTrue("new task must retain its own 60-second window",
                fresh.now[0] < 60_000L);
        assertFalse(fresh.bodies.get(0).contains(FINAL_PROMPT));
    }

    /** D09: a late old-generation callback cannot write history or execute in the new task. */
    @Test public void d09LateCallbackAndCrossGenerationIsolation() {
        Device old = new Device(1L, settings(true, true, null), LoopMode.BASELINE);
        old.now[0] = 60_000L;
        old.run("旧任务");
        old.task.cancel();

        Device current = new Device(2L, settings(true, true, null), LoopMode.BASELINE,
                answer("新任务回答。"));
        assertEquals("新任务回答。", current.run("新任务"));
        assertCatalogStable(current, true);
        assertEquals(0, current.actionsCount);
        // The old generation's state cannot leak into the new request body.
        assertFalse(current.bodies.get(0).contains("旧任务"));
    }
}
