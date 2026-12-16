package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

public class TaskRunnerTest {
    private static class Device implements TaskRunner.Port {
        final TaskSession task;
        final List<String> sent = new ArrayList<>();
        int screens, actions, saves, requests, discovery;
        int weatherCalls, newsCalls;
        ChatResponse response, finalResponse;
        IOException weatherError, newsError;
        boolean repeat, late;
        long now;
        List<Map<String, Object>> lastMessages;
        List<ToolSpec> lastTools;

        Device(boolean configured) {
            AppSettings.Snapshot config = new AppSettings.Snapshot(configured
                    ? Json.obj("api_base_url", "https://example.org", "api_key", "test",
                            "screen_enabled", true) : Json.obj());
            task = new TaskSession(1L, config, () -> now);
            task.budget = new TaskBudget(0);
        }

        String run(String user) {
            return new TaskRunner(task, this, user, DirectCommandWhitelist.parse(
                    PromptTestFiles.read(DirectCommandWhitelist.ASSET))).run();
        }

        @Override public boolean send(String command) { sent.add(command); return true; }
        @Override public boolean remember(String text) { saves++; return true; }
        @Override public void extend() { task.budget.extendForVideo(); }
        @Override public void awaitChange(long ms) { now += ms; }
        @Override public List<Map<String, Object>> initial(String user) {
            List<Map<String, Object>> messages = new ArrayList<>();
            messages.add(Messages.text("user", user));
            return messages;
        }
        @Override public Map<String, McpTool> discover(String user) {
            discovery++;
            return Collections.emptyMap();
        }
        @Override public void observe(List<Map<String, Object>> messages) { screens++; }
        @Override public String act(ToolCall call) { actions++; return "已点击"; }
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
        @Override public ChatResponse ask(List<Map<String, Object>> messages,
                                           List<ToolSpec> tools) throws IOException {
            requests++;
            lastMessages = messages;
            lastTools = tools;
            if (late) task.token.cancel();
            if (finalResponse != null && requests > 1) return finalResponse;
            if (response == null || (!repeat && requests > 1)) throw new IOException("network");
            return response;
        }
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
        assertEquals("assistant", weather.lastMessages.get(1).get("role"));
        assertEquals("tool", weather.task.transcript.get(2).get("role"));
        assertEquals("测试市今天晴，最高8℃，最低1℃。",
                weather.task.transcript.get(2).get("content"));
        assertTrue(toolNames(weather.lastTools).contains("weather_query"));
        assertTrue(toolNames(weather.lastTools).contains("news_query"));

        Device news = new Device(true);
        news.response = new ChatResponse("第一条是测试新闻。",
                Collections.emptyList(), "stop");
        assertEquals("第一条是测试新闻。", news.run("最近新闻"));
        assertEquals(1, news.newsCalls);
        assertEquals(1, news.requests);
        assertEquals(0, news.sent.size());
        assertEquals("tool", news.lastMessages.get(2).get("role"));
        assertTrue(news.task.transcript.get(2).get("content").toString()
                .contains("测试新闻"));
    }

    @Test public void directInformationFailureFallsBackToSharjeckOnce() {
        Device weather = new Device(true);
        weather.weatherError = new IOException("weather unavailable");
        assertEquals("", weather.run("今天天气"));
        assertEquals(Collections.singletonList("今天天气"), weather.sent);
        assertEquals(0, weather.requests);
        assertEquals("直接查询失败，已把用户原话交给夏杰处理。",
                weather.task.transcript.get(2).get("content"));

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

    @Test public void implicitInformationStillUsesTheModelToolLoop() {
        Device weather = new Device(true);
        weather.response = call("weather_query", "day", "today");
        weather.finalResponse = new ChatResponse("今天有雨，出门带伞。",
                Collections.emptyList(), "stop");
        assertEquals("今天有雨，出门带伞。", weather.run("出门要不要带伞"));
        assertEquals(1, weather.weatherCalls);
        assertEquals(2, weather.requests);
        assertTrue(toolNames(weather.lastTools).contains("weather_query"));

        Device news = new Device(true);
        news.response = call("news_query", "category", "latest");
        news.finalResponse = new ChatResponse("今天有这些新鲜事。",
                Collections.emptyList(), "stop");
        assertEquals("今天有这些新鲜事。", news.run("今天有什么新鲜事"));
        assertEquals(1, news.newsCalls);
        assertEquals(2, news.requests);
        assertTrue(toolNames(news.lastTools).contains("news_query"));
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
    }

    @Test public void fallbackOnlySendsExplicitNativeCommandsBeforeAnyAction() {
        for (boolean configured : new boolean[]{true, false}) {
            for (String text : new String[]{"我想听豫剧", "豫剧起源于哪里", "记住我喜欢蓝色",
                    "电视无法上网怎么办", "不要暂停", "不要关蓝牙，然后恢复出厂设置"}) {
                Device device = new Device(configured);
                device.run(text);
                assertTrue(text, device.sent.isEmpty());
                if (!text.equals("我想听豫剧")) assertEquals(0, device.screens);
            }
            Device nativeOnly = new Device(configured);
            nativeOnly.run("打开日历");
            assertEquals(Collections.singletonList("打开日历"), nativeOnly.sent);
        }
    }

    @Test public void explicitVisualConsentRequiredEvenForModelRequestedObservation() {
        Device device = new Device(true);
        device.response = call("screen_observe");
        device.run("豫剧起源于哪里");
        assertEquals(0, device.screens + device.actions);
        assertTrue(device.sent.isEmpty());
    }

    @Test public void describingScreenDoesNotAuthorizeClicks() {
        Device device = new Device(true);
        device.response = call("screen_tap", "x", 400, "y", 300);
        device.run("帮我看看屏幕上是什么");
        assertEquals(1, device.screens);
        assertEquals(0, device.actions);
        assertTrue(device.sent.isEmpty());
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
}
