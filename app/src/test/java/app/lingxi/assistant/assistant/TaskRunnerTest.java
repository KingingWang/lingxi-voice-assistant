package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.config.ConversationHistory;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.net.TinyHttpServer;
import app.lingxi.assistant.screen.FrameCaptureException;
import app.lingxi.assistant.screen.NodeIndex;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.skills.SkillCatalog;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

public class TaskRunnerTest {
    private static class Device implements TaskRunner.Port {
        final TaskSession task;
        final List<String> sent = new ArrayList<>();
        final List<String> visualSent = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<List<String>> offered = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        int screens, actions, saves, requests, discovery;
        int weatherCalls, newsCalls;
        IOException weatherError, newsError;
        int failFrame, revokeFrame;
        int failFrameCount = 1;
        int transientFrameFailure;
        ChatResponse response, followUp;
        final List<ChatResponse> sequence = new ArrayList<>();
        boolean repeat, late;
        long now;
        List<Map<String, Object>> lastMessages;
        final List<ScreenFacts> factFrames = new ArrayList<>();
        SkillCatalog manuals = SkillCatalog.empty();

        Device(boolean configured) {
            this(configured, configured);
        }

        Device(boolean configured, boolean screen) {
            this(configured, screen, LoopMode.BASELINE);
        }

        Device(boolean configured, boolean screen, LoopMode mode) {
            AppSettings.Snapshot config = new AppSettings.Snapshot(configured
                    ? Json.obj("api_base_url", "https://example.org", "api_key", "test",
                            "screen_all_requests", screen) : Json.obj());
            task = new TaskSession(1L, config, () -> now, mode);
            task.budget = new TaskBudget(0);
        }

        String run(String user) {
            return new TaskRunner(task, this, user, DirectCommandWhitelist.parse(
                    PromptTestFiles.read(DirectCommandWhitelist.ASSET))).run();
        }

        @Override public SkillCatalog manuals() { return manuals; }
        @Override public boolean send(String command) { sent.add(command); return true; }
        @Override public boolean sendForVisualTask(String command) {
            visualSent.add(command);
            return send(command);
        }
        @Override public boolean remember(String text) { saves++; return true; }
        @Override public void awaitChange(long ms) { events.add("wait" + ms); now += ms; }
        @Override public List<Map<String, Object>> initial(String user) {
            List<Map<String, Object>> prefix = new ArrayList<>();
            prefix.add(Messages.text("system", "固定规则"));
            prefix.add(Messages.text("user", "上一问"));
            prefix.add(Messages.text("assistant", "上一答"));
            prefix.add(Messages.text("user", user));
            return prefix;
        }
        @Override public Map<String, McpTool> discover() {
            discovery++;
            return Collections.emptyMap();
        }
        @Override public String weather(String day) throws IOException {
            weatherCalls++;
            if (weatherError != null) throw weatherError;
            return "测试市今天晴，最高8℃，最低1℃。";
        }
        @Override public String news(String category) throws IOException {
            newsCalls++;
            if (newsError != null) throw newsError;
            return "最近新闻（中新网）：\n1. 测试新闻（12月16日 10:30）";
        }
        @Override public Map<String, Object> observe() {
            events.add("frame" + ++screens);
            if (failFrame > 0 && screens >= failFrame && screens < failFrame + failFrameCount) {
                // A real cold-start binding failure can itself take longer than the
                // subsequent bounded retry window; it must not suppress the first retry.
                now += 2_000L;
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_NOT_READY,
                        "synthetic window transition");
            }
            if (screens == transientFrameFailure) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.CAPTURE_TIMEOUT,
                        "synthetic transient capture timeout");
            }
            return Json.obj("image", "frame-" + screens, "nodes", Collections.singletonList("node-" + screens),
                    "coverage", "complete", "action_hint", "hint-" + screens);
        }
        @Override public void checkFrame() {
            if (screens == revokeFrame) throw new SecurityException();
        }
        @Override public void releaseFrame(boolean retainBinding) {
            events.add(retainBinding ? "releaseImage" : "clear");
        }
        @Override public String act(ToolCall call) { events.add("act"); actions++; return "已点击"; }
        @Override public app.lingxi.assistant.screen.ScreenFacts currentFacts() {
            if (factFrames.isEmpty()) return null;
            return factFrames.get(Math.min(screens - 1, factFrames.size() - 1));
        }
        @Override public int usedActions() { return actions; }
        @Override public long remainingMs() { return 30_000L - actions * 500L; }
        @Override public long markBeforeAction() { return actions; }
        @Override public void awaitOutcome(long beforeSequence, long limitMs, boolean searchProbe) {
            awaitChange(limitMs);
        }
        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            requests++;
            now += 1_000L;
            try {
                ChatClient.Request request = source.beforeUpload(source.prepare());
                lastMessages = request.messages;
                bodies.add(Json.write(request.messages));
                offered.add(toolNames(request.tools));
            } finally {
                source.release();
            }
            if (late) task.token.cancel();
            if (requests <= sequence.size()) return sequence.get(requests - 1);
            if (requests > 1 && followUp != null) return followUp;
            if (response == null || (!repeat && requests > 1)) throw new IOException("network");
            return response;
        }
    }

    private static ChatResponse answer() {
        return new ChatResponse("好的", Collections.emptyList(), "stop");
    }

    private static ChatResponse call(String name, Object... args) {
        return new ChatResponse("", Collections.singletonList(
                new ToolCall("id", name, Json.obj(args))), "tool_calls");
    }

    @Test public void fastAndCancelPathsNeverConsultTheModelOrDiscoverTools() {
        for (String command : new String[]{"暂停", "继续", "返回", "回主页", "上一首",
                "下一首", "音量调大", "音量小一点", "算了"}) {
            Device device = new Device(true);
            device.run(command);
            assertEquals("算了".equals(command) ? 0 : 1, device.sent.size());
            assertEquals(0, device.discovery + device.requests + device.screens);
            assertFalse(device.task.completed);
        }
    }

    @Test public void obviousInformationIsPrefetchedBeforeOneModelCall() {
        Device weather = new Device(true);
        weather.response = new ChatResponse("测试市今天晴，最高8℃，最低1℃。",
                Collections.emptyList(), "stop");
        assertEquals("测试市今天晴，最高8℃，最低1℃。", weather.run("今天天气"));
        assertEquals(1, weather.weatherCalls);
        assertEquals(1, weather.requests);
        assertEquals(0, weather.sent.size());
        assertEquals("assistant", weather.lastMessages.get(4).get("role"));
        assertEquals("tool", weather.lastMessages.get(5).get("role"));
        assertEquals("测试市今天晴，最高8℃，最低1℃。",
                weather.lastMessages.get(5).get("content"));
        assertTextOnlyRequest(weather.bodies.get(0), weather.lastMessages.subList(0, 6));
        assertEquals(0, weather.screens);
        assertTrue(weather.offered.get(0).contains("weather_query"));
        assertTrue(weather.offered.get(0).contains("news_query"));
        assertTrue(weather.offered.get(0).contains("screen_tap"));

        Device news = new Device(true);
        news.response = new ChatResponse("第一条是测试新闻。",
                Collections.emptyList(), "stop");
        assertEquals("第一条是测试新闻。", news.run("最近新闻"));
        assertEquals(1, news.newsCalls);
        assertEquals(1, news.requests);
        assertEquals(0, news.sent.size());
        assertEquals("tool", news.lastMessages.get(5).get("role"));
        assertTrue(news.lastMessages.get(5).get("content").toString()
                .contains("测试新闻"));
        assertTextOnlyRequest(news.bodies.get(0), news.lastMessages.subList(0, 6));
        assertEquals(0, news.screens);
        assertTrue(news.offered.get(0).contains("screen_tap"));
    }

    @Test public void directInformationFailureFallsBackToSharjeckOnce() {
        Device weather = new Device(true);
        weather.weatherError = new IOException("weather unavailable");
        assertEquals("", weather.run("今天天气"));
        assertEquals(Collections.singletonList("今天天气"), weather.sent);
        assertEquals(0, weather.requests);
        assertTrue(weather.task.historyReply("").contains("未核实"));

        Device news = new Device(true);
        news.newsError = new IOException("news unavailable");
        assertEquals("", news.run("最近新闻"));
        assertEquals(Collections.singletonList("最近新闻"), news.sent);
        assertEquals(0, news.requests);
    }

    @Test public void prefetchedInformationIsSpokenWhenTheModelCallFails() {
        Device weather = new Device(true);
        assertEquals("测试市今天晴，最高8℃，最低1℃。", weather.run("今天天气"));
        assertEquals(1, weather.requests);
        assertEquals(0, weather.sent.size());

        Device news = new Device(true);
        String reply = news.run("最近新闻");
        assertTrue(reply.contains("测试新闻"));
        assertFalse(reply.contains("https://"));
        assertEquals(1, news.requests);
        assertEquals(0, news.sent.size());
    }

    @Test public void missingModelAnswerCarriesOnlyTextualToolOutcomeIntoNextTask() {
        Device weather = new Device(true);
        String question = "出门要不要带伞";
        weather.response = call("weather_query", "day", "today");
        weather.followUp = new ChatResponse("", Collections.emptyList(), "stop");
        String spoken = weather.run(question);
        ConversationHistory history = new ConversationHistory();
        history.add(question, weather.task.historyReply(spoken));
        List<Map<String, Object>> next = Messages.initial(
                "{{SHARJECK_CAPABILITIES}} {{INSTALLED_APPS}} {{MEMORY}}",
                "规则", () -> "日历", "", history.snapshot(), "那明天呢");
        assertEquals(4, next.size());
        assertEquals(Messages.text("user", question), next.get(1));
        assertEquals(Messages.text("assistant", "工具结果（仅供参考）：测试市今天晴，最高8℃，最低1℃。"),
                next.get(2));
        assertEquals(Messages.text("user", "那明天呢"), next.get(3));
        String serialized = Json.write(next);
        assertFalse(serialized.contains("tool_calls") || serialized.contains("tool_call_id"));
        assertFalse(serialized.contains("image_url") || serialized.contains("node-"));
    }

    @Test public void nativeSubmissionIsNotProofAndCancelledOrRejectedTasksLeaveNoHistory() {
        Device nativeOnly = new Device(true);
        nativeOnly.response = call("sharjeck_execute", "text", "打开日历");
        String reply = nativeOnly.run("打开日历");
        assertEquals("", reply);
        assertTrue(nativeOnly.task.historyReply(reply).contains("结果未核实"));
        nativeOnly.task.token.cancel();
        assertEquals("", nativeOnly.task.historyReply(reply));
        for (String command : new String[]{"取消", "关闭蓝牙", "恢复出厂设置"}) {
            Device device = new Device(true);
            assertEquals("", device.task.historyReply(device.run(command)));
        }
        Device rejected = new Device(true);
        rejected.response = call("sharjeck_execute", "text", "关闭蓝牙");
        assertEquals("", rejected.task.historyReply(rejected.run("打开日历")));
        assertTrue(rejected.sent.isEmpty());
    }

    @Test public void correctedMusicTargetIsDeliveredToSharjeck() {
        Device device = new Device(true);
        device.response = call("sharjeck_execute", "text", "我想听谢春花的借我");

        assertEquals("", device.run("给我放一首借我谢成花的借我"));

        assertEquals(Collections.singletonList("我想听谢春花的借我"), device.sent);
        assertEquals(1, device.task.nativeCalls);
    }

    @Test public void politeOperaAppLaunchKeepsNativeToolWhenCaptureFails() {
        Device device = new Device(true);
        device.failFrame = 1;
        device.response = call("sharjeck_execute", "text", "打开戏曲多多");
        assertEquals("", device.run("请帮我打开戏曲多多"));
        assertTrue(device.offered.get(0).contains("sharjeck_execute"));
        assertEquals(Collections.singletonList("打开戏曲多多"), device.sent);

        Device unconfigured = new Device(false);
        assertEquals("", unconfigured.run("请帮我打开戏曲多多"));
        assertEquals(Collections.singletonList("请帮我打开戏曲多多"), unconfigured.sent);
    }

    @Test public void operaLaunchIsModelDirectedAndReviewUsesFreshFrames() {
        Device device = new Device(true, true, LoopMode.GUARDED);
        device.manuals = operaCatalog();
        device.factFrames.add(operaHome());
        device.factFrames.add(operaHome());
        device.factFrames.add(operaVideos());
        device.factFrames.add(operaPlaying());
        device.sequence.add(calls(
                new ToolCall("launch", "sharjeck_execute", Json.obj(
                        "text", "打开戏曲多多", "observe_after", true)),
                new ToolCall("read", "skill_read", Json.obj("skill_id", "opera"))));
        device.sequence.add(call("screen_tap", "node_id", "1"));
        device.sequence.add(call("screen_tap", "node_id", "3"));
        device.sequence.add(new ChatResponse("已经开始播放河南坠子。",
                Collections.emptyList(), "stop"));

        assertEquals("已经开始播放河南坠子。", device.run("我想听河南坠子"));
        assertEquals(Collections.singletonList("打开戏曲多多"), device.sent);
        assertEquals(Collections.singletonList("打开戏曲多多"), device.visualSent);
        assertEquals(2, device.actions);
        assertEquals(4, device.requests);
        assertTrue(device.events.contains("wait3000"));
        for (List<String> tools : device.offered) {
            assertTrue(tools.contains("sharjeck_execute"));
            assertTrue(tools.contains("screen_tap"));
            assertTrue(tools.contains("memory_save"));
            assertTrue(tools.contains("skill_read"));
            assertFalse(tools.contains("skill_execute"));
        }
        assertTrue(device.bodies.get(3).contains("frame-4"));
        assertTrue(device.bodies.get(1).contains("OPERA_MANUAL_MARKER"));
    }

    @Test public void readingAManualNeverAuthorizesAnUnrequestedOrNegatedLaunch() {
        for (String user : new String[]{"不要打开戏曲多多", "别打开戏曲多多播放豫剧", "河南坠子"}) {
            Device device = new Device(true);
            device.manuals = operaCatalog();
            device.response = calls(
                    new ToolCall("read", "skill_read", Json.obj("skill_id", "opera")),
                    new ToolCall("launch", "sharjeck_execute", Json.obj("text", "打开戏曲多多")));
            device.run(user);
            assertTrue(user, device.sent.isEmpty());
        }
        Device noVisual = new Device(true, false);
        noVisual.response = call("sharjeck_execute", "text", "打开戏曲多多");
        noVisual.run("我想听河南坠子");
        assertTrue(noVisual.sent.isEmpty());
    }

    @Test public void operaPlaybackCommandIsNotDelegatedToNative() {
        Device device = new Device(true);
        device.manuals = operaCatalog();
        device.response = call("sharjeck_execute", "text", "播放河南坠子",
                "observe_after", true);

        String reply = device.run("我想听河南坠子");
        assertTrue(reply, reply.contains("不能") || reply.contains("没能"));
        assertTrue(device.sent.isEmpty());
        assertEquals(0, device.actions);
    }

    @Test public void unsupportedOperaCategoryIsAModelDecisionNotALocalBlock() {
        Device device = new Device(true);
        device.response = new ChatResponse("这个分类还没有适配。",
                Collections.emptyList(), "stop");
        assertEquals("这个分类还没有适配。", device.run("我想听昆曲"));
        assertTrue(device.sent.isEmpty());
        assertEquals(0, device.actions);
        assertEquals(1, device.requests);
        assertTrue(device.task.completed);
    }

    private static ScreenFacts operaHome() {
        return operaPage(false);
    }

    private static ScreenFacts operaVideos() {
        return operaPage(true);
    }

    private static ScreenFacts operaPlaying() {
        List<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(new NodeIndex.Node(0, "退出全屏", "", true,
                60, 40, 260, 140));
        return ScreenFacts.from(new NodeIndex(nodes, true, false, new ArrayList<int[]>(),
                -1, false, false, true), "com.duoduo.opreatv", 9, 1920, 1200);
    }

    private static ScreenFacts operaPage(boolean selected) {
        List<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(new NodeIndex.Node(0, "热门", "", true, 60, 121, 194, 196));
        nodes.add(new NodeIndex.Node(1, "河南坠子", "", true, selected, selected,
                1770, 121, 1875, 196));
        nodes.add(new NodeIndex.Node(2, "47:13", "", true, 60, 219, 510, 557));
        nodes.add(new NodeIndex.Node(3, selected ? "河南坠子经典选段" : "黄梅戏花腔联唱",
                "", true, 510, 219, 960, 557));
        if (selected) {
            nodes.set(2, new NodeIndex.Node(2, "47:13 河南坠子经典选段", "", true,
                    60, 219, 510, 557));
        }
        return ScreenFacts.from(new NodeIndex(nodes, true, false, new ArrayList<int[]>()),
                "com.duoduo.opreatv", 7, 1920, 1200);
    }

    private static SkillCatalog operaCatalog() {
        Map<String, String> files = new java.util.LinkedHashMap<>();
        files.put("skills/opera/SKILL.md", "---\nid: opera\nname: 戏曲多多\n"
                + "description: 戏曲分类与播放\npackages:\n  - com.duoduo.opreatv\n---\n\n"
                + "OPERA_MANUAL_MARKER\n");
        Map<String, String> installed = new java.util.LinkedHashMap<>();
        installed.put("com.duoduo.opreatv", "1.0.0");
        return SkillCatalog.load(files, installed);
    }

    private static ChatResponse calls(ToolCall... calls) {
        return new ChatResponse("", java.util.Arrays.asList(calls), "tool_calls");
    }

    @Test public void fallbackCannotStoreAnImageOrStaleScreenNode() {
        Device device = new Device(true);
        device.response = call("screen_tap", "node_id", "1");
        String summary = device.task.historyReply(device.run("帮我点一下右上角"));
        assertTrue(summary.contains("结果未核实"));
        assertFalse(summary.contains("node") || summary.contains("frame-"));
        // Once image data appears, the task is private: no part of it may enter the next
        // model request, not even the earlier textual receipt.
        device.task.result(TaskSession.Effect.SENT, "data:image/jpeg;base64,fake");
        assertEquals("", device.task.historyReply(""));
        assertEquals(ConversationHistory.Source.NOT_REPEATABLE, device.task.historySource());
    }

    @Test public void implicitInformationStillUsesTheModelToolLoop() {
        Device weather = new Device(true);
        weather.response = call("weather_query", "day", "today");
        weather.followUp = new ChatResponse("今天有雨，出门带伞。",
                Collections.emptyList(), "stop");
        assertEquals("今天有雨，出门带伞。", weather.run("出门要不要带伞"));
        assertEquals(1, weather.weatherCalls);
        assertEquals(2, weather.requests);
        assertTrue(weather.offered.get(1).contains("weather_query"));
        assertEquals(2, weather.screens);
        assertEquals("今天有雨，出门带伞。", weather.task.historyReply("今天有雨，出门带伞。"));

        Device news = new Device(true);
        news.response = call("news_query", "category", "latest");
        news.followUp = new ChatResponse("今天有这些新鲜事。",
                Collections.emptyList(), "stop");
        assertEquals("今天有这些新鲜事。", news.run("今天有什么新鲜事"));
        assertEquals(1, news.newsCalls);
        assertEquals(2, news.requests);
        assertTrue(news.offered.get(1).contains("news_query"));
    }

    private static List<String> toolNames(List<ToolSpec> tools) {
        List<String> names = new ArrayList<>();
        for (ToolSpec tool : tools) {
            names.add(tool.getName());
        }
        return names;
    }

    @Test public void noNativeReplayOnFailedReviewOrUnsolicitedSecondTool() {
        for (boolean repeat : new boolean[]{false, true}) {
            Device device = new Device(true);
            device.repeat = repeat;
            device.response = call("screen_tap", "x", 420, "y", 340);
            String reply = device.run("帮我点一下右上角");
            assertTrue(reply, reply.contains("没能确认结果"));
            assertEquals(1, device.actions);
            assertEquals(2, device.requests);
            assertTrue(device.sent.isEmpty());
        }
    }

    @Test public void nativeSearchIsNotReplayedOnNetworkFailure() {
        Device device = new Device(true);
        device.response = call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true);
        device.run("我想看电视剧西游记");
        assertEquals(1, device.sent.size());
        assertEquals(2, device.requests);
        assertTrue(device.events.contains("wait3000"));
    }

    @Test public void fallbackOnlySendsExplicitNativeCommandsBeforeAnyAction() {
        for (boolean configured : new boolean[]{true, false}) {
            for (String text : new String[]{"豫剧起源于哪里", "记住我喜欢蓝色",
                    "电视无法上网怎么办", "不要暂停", "不要关蓝牙，然后恢复出厂设置"}) {
                Device device = new Device(configured);
                device.run(text);
                assertTrue(text, device.sent.isEmpty());
                assertEquals(device.requests, device.screens);
                assertFalse(device.task.completed);
            }
            Device nativeOnly = new Device(configured);
            nativeOnly.run("打开日历");
            assertEquals(Collections.singletonList("打开日历"), nativeOnly.sent);
            Device opera = new Device(configured);
            opera.run("我想听豫剧");
            assertTrue(opera.sent.isEmpty());
        }
    }

    @Test public void disabledScreenNeverAddsMessagesOrAuthorizesActions() {
        Device device = new Device(true, false);
        device.response = call("screen_key", "key", "enter");
        device.run("点一下屏幕");
        assertTextOnlyRequest(device.bodies.get(0), device.lastMessages);
        assertFalse(device.offered.get(0).toString().contains("screen_"));
        assertTrue(device.offered.get(0).contains("skill_read"));
        assertEquals(0, device.screens + device.actions);
        assertTrue(device.sent.isEmpty());
        assertFalse(device.task.completed);
    }

    @Test public void authorizedQuestionsAlwaysGetOneLastFrameAndAllScreenTools() {
        for (String user : new String[]{"今天星期几", "豫剧起源于哪里", "我想听音乐", "帮我看看屏幕上是什么"}) {
            Device device = new Device(true);
            device.response = answer();
            device.run(user);
            String body = device.bodies.get(0);
            assertSingleFrame(body, device.initial(user), 1);
            assertTrue(body.contains("action_hint") && body.contains("node-1") && body.contains("coverage"));
            assertTrue(device.offered.get(0).contains("screen_tap"));
            assertTrue(device.offered.get(0).contains("screen_swipe"));
            assertTrue(device.offered.get(0).contains("screen_key"));
            assertEquals(0, device.actions);
            assertTrue(device.task.completed);
        }
    }

    private static void assertSingleFrame(String body, List<Map<String, Object>> prefix, int frame) {
        List<?> messages = (List<?>) Json.parse(body);
        assertEquals(prefix.size() + 1, messages.size());
        assertPrefixAllowsSkillDirectory(prefix, messages.subList(0, prefix.size()));
        assertEquals(1, body.split("data:image/", -1).length - 1);
        Map<?, ?> tail = (Map<?, ?>) messages.get(prefix.size());
        assertEquals("user", tail.get("role"));
        List<?> parts = (List<?>) tail.get("content");
        assertEquals(2, parts.size());
        assertEquals("text", ((Map<?, ?>) parts.get(0)).get("type"));
        assertTrue(Json.write(parts.get(1)).contains("data:image/jpeg;base64,frame-" + frame));
    }

    private static void assertTextOnlyRequest(String body, List<Map<String, Object>> prefix) {
        List<?> messages = (List<?>) Json.parse(body);
        assertPrefixAllowsSkillDirectory(prefix, messages);
        assertEquals(0, body.split("image_url", -1).length - 1);
        assertEquals(0, body.split("data:image/", -1).length - 1);
    }

    private static void assertPrefixAllowsSkillDirectory(List<Map<String, Object>> expected,
                                                         List<?> actual) {
        assertEquals(expected.size(), actual.size());
        Map<?, ?> expectedSystem = expected.get(0);
        Map<?, ?> actualSystem = (Map<?, ?>) actual.get(0);
        assertEquals("system", actualSystem.get("role"));
        assertTrue(String.valueOf(actualSystem.get("content"))
                .contains(String.valueOf(expectedSystem.get("content"))));
        assertEquals(expected.subList(1, expected.size()), actual.subList(1, actual.size()));
    }

    @Test public void httpRetriesRebuildTheFrameAndCannotReuseFailedAttemptData() throws IOException {
        List<String> attempts = Collections.synchronizedList(new ArrayList<>());
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            attempts.add(request.body);
            if (attempts.size() < 3) {
                response.beginFixed(503, "application/json", 0);
                return;
            }
            response.beginStream(200, "text/event-stream");
            response.writeChunk("data: {\"choices\":[{\"delta\":{\"content\":\"ok\"}}]}\n\n");
            response.writeChunk("data: [DONE]\n\n");
            response.finishChunked();
        })) {
            Device device = new Device(true) {
                @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
                    return new ChatClient(server.baseUrl(), "test")
                            .stream(source, "test", task.token, 5000L);
                }
            };
            device.failFrame = 3;
            String user = "今天星期几";
            assertEquals("ok", device.run(user));
            // HTTP 503 keeps the whole request frozen: every retry re-captures its own frame
            // with the same shared 4-attempt budget and never reuses the failed attempt data.
            // Attempt 3 hits the injected transient failure once and recovers inside its own
            // capture budget, so no uploaded request needs the no-frame fallback.
            assertEquals(3, attempts.size());
            assertEquals(4, device.screens);
            assertSingleFrame(Json.write(Json.parseObject(attempts.get(0)).get("messages")),
                    device.initial(user), 1);
            assertSingleFrame(Json.write(Json.parseObject(attempts.get(1)).get("messages")),
                    device.initial(user), 2);
            assertSingleFrame(Json.write(Json.parseObject(attempts.get(2)).get("messages")),
                    device.initial(user), 4);
            for (String attempt : attempts) {
                Map<?, ?> body = Json.parseObject(attempt);
                assertEquals("auto", body.get("tool_choice"));
                assertTrue(body.get("tools").toString().contains("screen_tap"));
                assertTrue(body.get("tools").toString().contains("sharjeck_execute"));
                assertTrue(body.get("tools").toString().contains("memory_save"));
            }
            assertEquals(Json.write(Json.parseObject(attempts.get(0)).get("tools")),
                    Json.write(Json.parseObject(attempts.get(1)).get("tools")));
            assertEquals(Json.write(Json.parseObject(attempts.get(0)).get("tools")),
                    Json.write(Json.parseObject(attempts.get(2)).get("tools")));
            // No attempt ever carried the no-frame fallback or a stale frame from the
            // previous attempt; each carried exactly one newest frame at the tail.
            for (String attempt : attempts) {
                assertFalse(attempt.contains("本轮截图不可用"));
                assertEquals(1, attempt.split("data:image/", -1).length - 1);
            }
            assertFalse(attempts.get(0).contains("frame-2") || attempts.get(0).contains("frame-4"));
            assertFalse(attempts.get(1).contains("frame-1") || attempts.get(1).contains("frame-4"));
            assertFalse(attempts.get(2).contains("frame-1") || attempts.get(2).contains("frame-2"));
        }
    }

    @Test public void singleActionWaitsAndReplacesOnlyTheTailWithTheSameFrozenTools() {
        Device device = new Device(true);
        device.response = call("screen_tap", "x", 400, "y", 300);
        device.followUp = answer();
        String user = "帮我点一下右上角";
        device.run(user);
        List<Map<String, Object>> prefix = device.initial(user);
        prefix.add(Messages.assistant(device.response));
        prefix.add(Messages.tool(device.response.getToolCalls().get(0), "已点击；请根据新画面复核，不能确认时不要声称完成。"));
        String second = device.bodies.get(1);
        assertSingleFrame(second, prefix, 2);
        assertFalse(second.contains("frame-1") || second.contains("node-1") || second.contains("hint-1"));
        assertTrue(second.contains("frame-2") && second.contains("node-2") && second.contains("hint-2"));
        assertEquals(device.offered.get(0), device.offered.get(1));
        assertTrue(device.offered.get(1).contains("screen_tap"));
        assertTrue(device.offered.get(1).contains("sharjeck_execute"));
        assertTrue(device.offered.get(1).contains("memory_save"));
        assertEquals("[frame1, releaseImage, act, wait450, clear, frame2, releaseImage]", device.events.toString());
        assertTrue(device.task.completed);
    }

    @Test public void captureFailureOrPermissionChangeKeepsDeclarationsButStopsScreenActions() {
        for (boolean stale : new boolean[]{true, false}) {
            Device device = new Device(true);
            if (stale) device.revokeFrame = 1;
            else {
                device.failFrame = 1;
                device.failFrameCount = FrameRetryPolicy.MAX_ATTEMPTS;
            }
            device.response = answer();
            assertEquals("好的", device.run("今天星期几"));
            assertFalse(device.bodies.get(0).contains("image_url"));
            assertFalse(device.bodies.get(0).contains("\"nodes\""));
            assertFalse(device.bodies.get(0).contains("node-1"));
            assertFalse(device.bodies.get(0).contains("action_hint"));
            assertTrue(device.bodies.get(0).contains("本轮截图不可用，不得声称已看到最新画面。"));
            assertPrefixAllowsSkillDirectory(device.initial("今天星期几"),
                    device.lastMessages.subList(0, device.initial("今天星期几").size()));
            assertTrue(device.offered.get(0).contains("screen_tap"));
            assertTrue(device.offered.get(0).contains("sharjeck_execute"));
            assertTrue(device.offered.get(0).contains("memory_save"));
            assertEquals(0, device.actions);
        }
    }

    @Test public void failedSecondFrameDisablesExecutionWithoutRemovingDeclarations() {
        Device device = new Device(true);
        device.response = call("screen_key", "key", "enter");
        device.repeat = true;
        device.followUp = new ChatResponse("已经完成", Collections.emptyList(), "stop");
        device.failFrame = 2;
        device.failFrameCount = FrameRetryPolicy.MAX_ATTEMPTS;
        String reply = device.run("帮我找到这部电视剧然后全屏");
        assertTrue(reply, reply.contains("没能确认"));
        assertFalse(device.task.confirmationOnly);
        assertEquals(1, device.actions);
        assertFalse(device.bodies.get(1).contains("image_url"));
        assertFalse(device.bodies.get(1).contains("node-1"));
        assertEquals(device.offered.get(0), device.offered.get(1));
        assertTrue(device.offered.get(1).contains("screen_tap"));
        assertTrue(device.task.completed);
        assertEquals(ConversationHistory.Source.ACTION_RECEIPT,
                device.task.historySource());
    }

    @Test public void missingFrameAfterNativeSearchCannotAuthorizeARepeatSearchOrBlindAction() {
        Device device = new Device(true);
        device.response = call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true);
        device.repeat = true;
        device.failFrame = 2;
        device.run("我想看电视剧西游记");
        assertEquals(1, device.sent.size());
        assertEquals(device.offered.get(0), device.offered.get(1));
        assertTrue(device.offered.get(1).contains("sharjeck_execute"));
        assertEquals(0, device.actions);
    }

    @Test public void incompleteFilteredAndEchoedResultsCannotBeSaved() {
        for (String reason : new String[]{"content_filter", "length", "tool_calls", "invalid"}) {
            Device device = new Device(true);
            device.response = new ChatResponse("未完成", Collections.emptyList(), reason);
            device.run("还有什么");
            assertFalse(device.task.completed);
        }
        Device echo = new Device(true);
        echo.response = call("memory_save", "text", "data:image/jpeg;base64,fake");
        echo.run("记住我喜欢蓝色");
        assertEquals(0, echo.saves);
        assertFalse(echo.task.completed);
    }

    @Test public void cancelledResponsesCannotCommitAnyAction() {
        for (int round = 0; round < 100; round++) {
            for (String text : new String[]{"打开日历", "记住我喜欢蓝色", "点一下按钮"}) {
                Device device = new Device(true);
                device.response = text.startsWith("打开") ? call("sharjeck_execute", "text", "打开日历")
                        : text.startsWith("记住") ? call("memory_save", "text", "我喜欢蓝色")
                        : call("screen_key", "key", "enter");
                device.late = true;
                assertThrows(CancelToken.CancelledException.class, () -> device.run(text));
                assertEquals(0, device.actions + device.sent.size() + device.saves);
            }
        }
    }

    @Test public void historySourceDistinguishesAnswersInfoReceiptsAndUnrepeatableTasks() {
        Device device = new Device(true);
        assertEquals(app.lingxi.assistant.config.ConversationHistory.Source.NOT_REPEATABLE,
                device.task.historySource());

        device.task.result(TaskSession.Effect.INFO, "明天小雨，8到15度。");
        assertEquals(app.lingxi.assistant.config.ConversationHistory.Source.LOCAL_INFO,
                device.task.historySource());

        device.task.result(TaskSession.Effect.SENT, "指令已发送给夏杰，执行结果未核实。");
        assertEquals(app.lingxi.assistant.config.ConversationHistory.Source.ACTION_RECEIPT,
                device.task.historySource());

        device.task.completed = true;
        assertEquals(app.lingxi.assistant.config.ConversationHistory.Source.ANSWER,
                device.task.historySource());

        device.task.effect = TaskSession.Effect.REJECTED;
        assertEquals(app.lingxi.assistant.config.ConversationHistory.Source.NOT_REPEATABLE,
                device.task.historySource());

        device.task.effect = TaskSession.Effect.SENT;
        device.task.token.cancel();
        assertEquals(app.lingxi.assistant.config.ConversationHistory.Source.NOT_REPEATABLE,
                device.task.historySource());
    }

    @Test public void modelHistoryNeverCarriesTheLocalReadBackSource() {
        ConversationHistory history = new ConversationHistory();
        history.add("用户", "助手", ConversationHistory.Source.LOCAL_INFO);
        List<Map<String, Object>> messages = Messages.initial(
                "{{SHARJECK_CAPABILITIES}} {{INSTALLED_APPS}} {{MEMORY}}",
                "规则", () -> "日历", "", history.snapshot(), "再来");
        String serialized = Json.write(messages);
        assertEquals(Messages.text("user", "用户"), messages.get(1));
        assertEquals(Messages.text("assistant", "助手"), messages.get(2));
        assertEquals(Messages.text("user", "再来"), messages.get(3));
        assertFalse(serialized.contains("LOCAL_INFO"));
        assertFalse(serialized.contains("source"));
    }

    @Test public void readBackDoesNotExposeInternalMarkersOrRepeatCommands() {
        RecentConversation history = new RecentConversation();
        Device weather = new Device(true);
        String reply = weather.run("今天天气");
        history.complete(weather.task, "今天天气", reply, true);
        assertEquals(reply, history.readBack(weather.task));
        assertTrue(history.snapshot(weather.task).get(0).assistant.startsWith(TaskSession.TOOL_PREFIX));
        Device memory = new Device(true);
        memory.response = call("memory_save", "text", "我喜欢蓝色");
        reply = memory.run("记住我喜欢蓝色");
        history.complete(memory.task, "记住我喜欢蓝色", reply, true);
        assertEquals("已记住这条长期偏好。", history.readBack(memory.task));
        Device screen = new Device(true);
        screen.response = call("screen_key", "key", "enter");
        screen.followUp = answer();
        reply = screen.run("帮我点一下");
        history.complete(screen.task, "帮我点一下", reply, true);
        assertTrue(history.readBack(screen.task).contains("结果还没有确认"));
        assertEquals(1, screen.actions);
    }

    @Test public void repeatsNeverRefreshExpiryOrCrossSettingsScopes() {
        RecentConversation history = new RecentConversation();
        Device device = new Device(true);
        device.task.completed = true;
        history.complete(device.task, "提问", "测试回答", true);
        device.now = 119_999L;
        assertEquals("测试回答", history.readBack(device.task));
        assertEquals("测试回答", history.readBack(device.task));
        assertEquals(1, history.snapshot(device.task).size());
        device.now++;
        assertEquals("刚才没有可以重复的回答。", history.readBack(device.task));
        // Read-back expires after 2 minutes, while model context stays in the same scope.
        assertEquals(1, history.snapshot(device.task).size());
        assertEquals(0L, history.snapshot(device.task).get(0).timestampMs);
        history.complete(device.task, "再次提问", "新回答", true);
        TaskSession other = new TaskSession(2L, new AppSettings.Snapshot(
                Json.obj("memory_scope", "other")), () -> device.now);
        assertEquals("刚才没有可以重复的回答。", history.readBack(other));
        assertTrue(history.snapshot(device.task).isEmpty());
        assertEquals(0, device.requests + device.newsCalls + device.weatherCalls
                + device.discovery + device.saves + device.actions + device.sent.size());
    }

    @Test public void toolContextNoteRecordsSafeFactsAndNeverEntersReadBack() {
        RecentConversation history = new RecentConversation();
        Device weather = new Device(true);
        String reply = weather.run("后天天气怎么样");
        history.complete(weather.task, "后天天气怎么样", reply, true);
        ConversationHistory.Turn turn = history.snapshot(weather.task).get(0);
        assertEquals("查天气(后天)", turn.contextNote);
        assertEquals(reply, history.readBack(weather.task));
        assertFalse(history.readBack(weather.task).contains("查天气"));

        Device screen = new Device(true);
        screen.response = call("screen_tap", "x", 321, "y", 654);
        screen.followUp = answer();
        String screenReply = screen.run("帮我点一下");
        history.complete(screen.task, "帮我点一下", screenReply, true);
        String note = history.snapshot(screen.task).get(1).contextNote;
        assertEquals("屏幕操作1次（未核实）", note);
        assertFalse(note.contains("321"));
        assertFalse(note.contains("654"));
        assertTrue(history.readBack(screen.task).contains("结果还没有确认"));

        Device privateTask = new Device(true);
        privateTask.task.recordNativeFact("打开爱奇艺", false);
        privateTask.task.privateReply = true;
        assertEquals("", privateTask.task.historyContextNote());
    }

    @Test public void toolContextNoteBlocksSensitiveCommandsAndUnknownOrCancelledTasks() {
        Device sensitive = new Device(true);
        sensitive.task.recordNativeFact("输入密码123456", false);
        sensitive.task.recordMcpFact("mcp_token_read");
        assertEquals("调用扩展（已发送，未核实）", sensitive.task.historyContextNote());

        Device unknown = new Device(true);
        unknown.task.recordScreenFact();
        unknown.task.unknown();
        assertEquals("", unknown.task.historyContextNote());

        Device cancelled = new Device(true);
        cancelled.task.recordWeatherFact("today");
        cancelled.task.cancel();
        assertEquals("", cancelled.task.historyContextNote());
    }

    @Test public void unavailableOrSensitiveLatestAnswerNeverExposesAnOlderOne() {
        RecentConversation history = new RecentConversation();
        TaskSession task = new Device(true).task;
        task.completed = true;
        String empty = history.readBack(task);
        history.complete(task, "问题", "上一次的回答", true);
        history.blockRepeat();
        assertEquals(empty, history.readBack(task));
        assertEquals(1, history.snapshot(task).size());
        history.complete(task, "问题", "新回答", true);
        assertEquals("新回答", history.readBack(task));
        history.complete(task, "问题", "投递失败", false);
        assertEquals(empty, history.readBack(task));
        assertEquals(2, history.snapshot(task).size());
        history.complete(task, "私密", "123 456", true);
        assertEquals(empty, history.readBack(task));
        task.privateReply = true;
        history.complete(task, "不可重复", "截短后看起来安全的内容", true);
        assertEquals(empty, history.readBack(task));
        history.clear();
        assertTrue(history.snapshot(task).isEmpty());
        assertEquals(empty, history.readBack(task));
    }

    @Test public void newsFallbackReadsOnlySafeHeadlinesWithoutLinkLines() {
        Device news = new Device(true) {
            @Override public String news(String category) {
                return "最近新闻（中新网）：1. 测试新闻\nhttps://example.org/story\n2. 测试标题";
            }
        };
        String reply = news.run("最近新闻");
        assertTrue(news.bodies.get(0).contains("https://example.org/story"));
        assertEquals("最近新闻（中新网）：1. 测试新闻 2. 测试标题", reply);
        RecentConversation history = new RecentConversation();
        history.complete(news.task, "最近新闻", reply, true);
        assertEquals(reply, history.readBack(news.task));
        news.task.result(TaskSession.Effect.INFO, "1. 测试新闻\n2. 验证码");
        assertEquals(ConversationHistory.Source.NOT_REPEATABLE, news.task.historySource());
    }

    @Test public void privacyCheckPrecedesSpeechAndHistoryTruncation() {
        Device device = new Device(true);
        String content = String.join("", Collections.nCopies(250, "字")) + "验证码";
        device.response = new ChatResponse(content, Collections.emptyList(), "stop");
        assertFalse(device.run("讲个故事").contains("验证码"));
        assertTrue(device.task.privateReply);
        assertEquals(ConversationHistory.Source.NOT_REPEATABLE, device.task.historySource());
    }

    @Test public void noSuccessClaimWhenReviewFrameIsUnavailable() {
        Device device = new Device(true);
        device.response = call("screen_key", "key", "enter");
        device.failFrame = 2;
        device.failFrameCount = FrameRetryPolicy.MAX_ATTEMPTS;
        device.followUp = new ChatResponse("已成功播放", Collections.emptyList(), "stop");
        String reply = device.run("帮我点一下");
        assertTrue(reply, reply.contains("没能确认结果"));
        assertFalse(reply.contains("已成功播放"));
        assertTrue(device.task.completed);
        assertEquals(ConversationHistory.Source.ACTION_RECEIPT,
                device.task.historySource());
    }

    @Test public void modelMayExecutePastEightTurnsUntilItsGoalCompletes() {
        Device device = new Device(true);
        for (int i = 0; i < 11; i++) {
            device.sequence.add(call("screen_tap", "x", 100 + i * 25, "y", 100));
        }
        device.sequence.add(answer());

        String reply = device.run("帮我找到这部电视剧然后全屏");

        assertEquals(11, device.actions);
        assertEquals("好的", reply);
        for (List<String> tools : device.offered) assertEquals(device.offered.get(0), tools);
        assertTrue(device.offered.get(10).contains("screen_tap"));
        assertTrue(device.offered.get(10).contains("sharjeck_execute"));
    }
}
