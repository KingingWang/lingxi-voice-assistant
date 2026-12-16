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
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

public class TaskRunnerTest {
    private static class Device implements TaskRunner.Port {
        final TaskSession task;
        final List<String> sent = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<List<String>> offered = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        int screens, actions, saves, requests, discovery;
        int weatherCalls, newsCalls;
        IOException weatherError, newsError;
        int failFrame, revokeFrame;
        ChatResponse response, followUp;
        boolean repeat, late;
        long now;
        List<Map<String, Object>> lastMessages;

        Device(boolean configured) {
            this(configured, configured);
        }

        Device(boolean configured, boolean screen) {
            AppSettings.Snapshot config = new AppSettings.Snapshot(configured
                    ? Json.obj("api_base_url", "https://example.org", "api_key", "test",
                            "screen_all_requests", screen) : Json.obj());
            // These are the original single-step contract tests. Mode-specific coverage
            // lives in LoopScenarioTest, so a VIDEO build must not rewrite their fixture.
            task = new TaskSession(1L, config, () -> now, LoopMode.BASELINE);
            task.budget = new TaskBudget(0);
        }

        String run(String user) {
            return new TaskRunner(task, this, user, DirectCommandWhitelist.parse(
                    PromptTestFiles.read(DirectCommandWhitelist.ASSET))).run();
        }

        @Override public boolean send(String command) { sent.add(command); return true; }
        @Override public boolean remember(String text) { saves++; return true; }
        @Override public void extend() { task.budget.extendForVideo(); }
        @Override public void awaitChange(long ms) { events.add("wait" + ms); now += ms; }
        @Override public List<Map<String, Object>> initial(String user) {
            List<Map<String, Object>> prefix = new ArrayList<>();
            prefix.add(Messages.text("system", "固定规则"));
            prefix.add(Messages.text("user", "上一问"));
            prefix.add(Messages.text("assistant", "上一答"));
            prefix.add(Messages.text("user", user));
            return prefix;
        }
        @Override public Map<String, McpTool> discover(String user) {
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
            if (screens == failFrame) throw new IllegalStateException();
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
        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            requests++;
            try {
                ChatClient.Request request = source.beforeUpload(source.prepare());
                lastMessages = request.messages;
                bodies.add(Json.write(request.messages));
                offered.add(toolNames(request.tools));
            } finally {
                source.release();
            }
            if (late) task.token.cancel();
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
        assertSingleFrame(weather.bodies.get(0), weather.lastMessages.subList(0, 6), 1);
        assertTrue(weather.offered.get(0).contains("weather_query"));
        assertTrue(weather.offered.get(0).contains("news_query"));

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
        assertSingleFrame(news.bodies.get(0), news.lastMessages.subList(0, 6), 1);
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

    @Test public void fallbackCannotStoreAnImageOrStaleScreenNode() {
        Device device = new Device(true);
        device.response = call("screen_tap", "node_id", "1");
        String summary = device.task.historyReply(device.run("帮我点一下右上角"));
        assertTrue(summary.contains("结果未核实"));
        assertFalse(summary.contains("node") || summary.contains("frame-"));
        device.task.result(TaskSession.Effect.SENT, "data:image/jpeg;base64,fake");
        assertEquals("", device.task.historyReply(""));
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
        assertTrue(weather.events.contains("wait450"));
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
            assertTrue(device.run("帮我点一下右上角").contains("没能确认"));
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
            for (String text : new String[]{"我想听豫剧", "豫剧起源于哪里", "记住我喜欢蓝色",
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
        }
    }

    @Test public void disabledScreenNeverAddsMessagesOrAuthorizesActions() {
        Device device = new Device(true, false);
        device.response = call("screen_key", "key", "enter");
        device.run("点一下屏幕");
        assertEquals(Json.write(device.initial("点一下屏幕")), device.bodies.get(0));
        assertFalse(device.offered.get(0).toString().contains("screen_"));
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
        assertEquals(prefix, messages.subList(0, prefix.size()));
        assertEquals(1, body.split("data:image/", -1).length - 1);
        Map<?, ?> tail = (Map<?, ?>) messages.get(prefix.size());
        assertEquals("user", tail.get("role"));
        List<?> parts = (List<?>) tail.get("content");
        assertEquals(2, parts.size());
        assertEquals("text", ((Map<?, ?>) parts.get(0)).get("type"));
        assertTrue(Json.write(parts.get(1)).contains("data:image/jpeg;base64,frame-" + frame));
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
            assertEquals(3, attempts.size());
            assertEquals(3, device.screens);
            for (int i = 0; i < 2; i++) {
                assertSingleFrame(Json.write(Json.parseObject(attempts.get(i)).get("messages")),
                        device.initial(user), i + 1);
            }
            assertTrue(attempts.get(2).contains("本轮截图不可用"));
            assertFalse(attempts.get(2).contains("image_url"));
            assertFalse(attempts.get(2).contains("screen_tap"));
        }
    }

    @Test public void singleActionWaitsAndReplacesOnlyTheTailWithoutOfferingAnyTools() {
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
        assertTrue(device.offered.get(1).isEmpty());
        assertEquals("[frame1, releaseImage, act, wait450, clear, frame2, releaseImage]", device.events.toString());
        assertTrue(device.task.completed);
    }

    @Test public void captureFailureOrPermissionChangeDoesNotStopOrdinaryAnswers() {
        for (boolean stale : new boolean[]{true, false}) {
            Device device = new Device(true);
            if (stale) device.revokeFrame = 1;
            else device.failFrame = 1;
            device.response = answer();
            assertEquals("好的", device.run("今天天气怎么样"));
            assertFalse(device.bodies.get(0).contains("image_url"));
            assertFalse(device.bodies.get(0).contains("node-"));
            assertTrue(device.bodies.get(0).contains("本轮截图不可用，不得声称已看到最新画面。"));
            assertFalse(device.offered.get(0).toString().contains("screen_"));
        }
    }

    @Test public void failedSecondFrameDisablesEvenMultiStepScreenActions() {
        Device device = new Device(true);
        device.response = call("screen_key", "key", "enter");
        device.repeat = true;
        device.failFrame = 2;
        device.run("帮我找到这部电视剧然后全屏");
        assertFalse(device.task.confirmationOnly);
        assertEquals(1, device.actions);
        assertFalse(device.bodies.get(1).contains("image_url"));
        assertFalse(device.bodies.get(1).contains("node-1"));
        assertFalse(device.offered.get(1).toString().contains("screen_"));
        assertFalse(device.task.completed);
    }

    @Test public void missingFrameAfterNativeSearchCannotAuthorizeARepeatSearch() {
        Device device = new Device(true);
        device.response = call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true);
        device.repeat = true;
        device.failFrame = 2;
        device.run("我想看电视剧西游记");
        assertEquals(1, device.sent.size());
        assertFalse(device.offered.get(1).contains("sharjeck_execute"));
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
        assertTrue(history.snapshot(device.task).isEmpty());
        history.complete(device.task, "再次提问", "新回答", true);
        TaskSession other = new TaskSession(2L, new AppSettings.Snapshot(
                Json.obj("memory_scope", "other")), () -> device.now);
        assertEquals("刚才没有可以重复的回答。", history.readBack(other));
        assertTrue(history.snapshot(device.task).isEmpty());
        assertEquals(0, device.requests + device.newsCalls + device.weatherCalls
                + device.discovery + device.saves + device.actions + device.sent.size());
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
        device.followUp = new ChatResponse("已成功播放", Collections.emptyList(), "stop");
        assertTrue(device.run("帮我点一下").contains("没能确认"));
        assertFalse(device.task.completed);
    }

    @Test public void eighthModelTurnNeverExecutesAnUnreviewedSideEffect() {
        Device device = new Device(true);
        device.repeat = true;
        device.response = call("screen_key", "key", "enter");

        String reply = device.run("帮我找到这部电视剧然后全屏");

        assertEquals(8, device.requests);
        assertTrue(device.offered.get(7).isEmpty());
        assertEquals(7, device.actions);
        assertTrue(reply.contains("没能确认"));
    }
}
