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
        ChatResponse response;
        boolean repeat, late;
        long now;

        Device(boolean configured) {
            AppSettings.Snapshot config = new AppSettings.Snapshot(configured
                    ? Json.obj("api_base_url", "https://example.org", "api_key", "test",
                            "screen_enabled", true) : Json.obj());
            task = new TaskSession(1L, config, () -> now);
            task.budget = new TaskBudget(0);
        }

        String run(String user) {
            return new TaskRunner(task, this, user).run();
        }

        @Override public boolean send(String command) { sent.add(command); return true; }
        @Override public boolean remember(String text) { saves++; return true; }
        @Override public void extend() { task.budget.extendForVideo(); }
        @Override public void awaitChange(long ms) { now += ms; }
        @Override public List<Map<String, Object>> initial(String user) { return new ArrayList<>(); }
        @Override public Map<String, McpTool> discover(String user) {
            discovery++;
            return Collections.emptyMap();
        }
        @Override public void observe(List<Map<String, Object>> messages) { screens++; }
        @Override public String act(ToolCall call) { actions++; return "已点击"; }
        @Override public ChatResponse ask(List<Map<String, Object>> messages,
                                           List<ToolSpec> tools) throws IOException {
            requests++;
            if (late) task.token.cancel();
            if (response == null || (!repeat && requests > 1)) throw new IOException("network");
            return response;
        }
    }

    private static ChatResponse call(String name, Object... args) {
        return new ChatResponse("", Collections.singletonList(
                new ToolCall("id", name, Json.obj(args))), "tool_calls");
    }

    @Test public void fastAndCancelPathsNeverConsultTheModelOrDiscoverTools() {
        for (String command : new String[]{"暂停", "继续", "返回", "回主页", "算了"}) {
            Device device = new Device(true);
            device.run(command);
            assertEquals("算了".equals(command) ? 0 : 1, device.sent.size());
            assertEquals(0, device.discovery + device.requests + device.screens);
        }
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
