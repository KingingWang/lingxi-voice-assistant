package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.screen.FrameCaptureException;
import app.lingxi.assistant.screen.NodeIndex;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.skills.SkillCatalog;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

/** Model-directed replays after retiring application-specific Java automation. */
public final class LoopScenarioTest {
    private static final String USER = "帮我找电视剧《西游记》，全屏播放";

    private static ChatResponse answer(String text) {
        return new ChatResponse(text, Collections.emptyList(), "stop");
    }

    private static ChatResponse call(String name, Object... args) {
        return new ChatResponse("", Collections.singletonList(
                new ToolCall("id-" + name, name, Json.obj(args))), "tool_calls");
    }

    private static ChatResponse calls(ToolCall... calls) {
        return new ChatResponse("", Arrays.asList(calls), "tool_calls");
    }

    private static NodeIndex.Node node(int id, String text, String description) {
        return new NodeIndex.Node(id, text, description, true, false, false,
                0, 0, 200, 100);
    }

    private static ScreenFacts facts(NodeIndex.Node... nodes) {
        return ScreenFacts.from(new NodeIndex(Arrays.asList(nodes), true, false,
                new ArrayList<int[]>()), "test.video", 1, 1000, 600);
    }

    private static ScreenFacts launcherFacts() {
        return ScreenFacts.from(new NodeIndex(
                Collections.singletonList(node(1, "桌面", "")), true, false,
                new ArrayList<int[]>()), "app.launcher", 1, 1000, 600);
    }

    private static List<ScreenFacts> standardFrames() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        return frames;
    }

    private static final class Device implements TaskRunner.Port {
        final TaskSession task;
        final Deque<ChatResponse> responses;
        final List<ScreenFacts> frames;
        final List<String> sent = new ArrayList<>();
        final List<String> actions = new ArrayList<>();
        final List<String> uploads = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<String> traces = new ArrayList<>();
        final List<List<String>> offered = new ArrayList<>();
        int asks, captures, waits, observed = -1;
        int failFrame, extraFailedFrames, staleCheckAt, checkCalls;
        int failActionAt, actionAttempts, failSendAt, sendAttempts;
        int cancelOnWait, cancelBeforeActionAt, cancelOnResponse;
        String utterance = USER;
        long now;
        SkillCatalog manuals = videoCatalog("6.2.14");

        Device(LoopMode mode, List<ScreenFacts> frames, ChatResponse... responses) {
            this(1L, null, mode, frames, responses);
        }

        Device(long generation, NativeSearchGate nativeSearches, LoopMode mode,
               List<ScreenFacts> frames, ChatResponse... responses) {
            AppSettings.Snapshot settings = new AppSettings.Snapshot(Json.obj(
                    "api_base_url", "https://example.org", "api_key", "test",
                    "screen_all_requests", true));
            task = nativeSearches == null
                    ? new TaskSession(generation, settings, () -> now, mode)
                    : new TaskSession(generation, settings, () -> now, mode, nativeSearches);
            task.budget = new TaskBudget(0);
            this.frames = frames;
            this.responses = new ArrayDeque<>(Arrays.asList(responses));
        }

        String run() {
            return new TaskRunner(task, this, utterance, Collections.emptyMap()).run();
        }

        @Override public SkillCatalog manuals() { return manuals; }
        @Override public boolean send(String command) {
            sendAttempts++;
            if (sendAttempts == failSendAt) throw new IllegalStateException("native interrupted");
            sent.add(command);
            return true;
        }
        @Override public boolean remember(String preference) { return false; }
        @Override public String weather(String day) { return "晴"; }
        @Override public String news(String category) { return "新闻"; }
        @Override public List<Map<String, Object>> initial(String user) {
            List<Map<String, Object>> prefix = new ArrayList<>();
            prefix.add(Messages.text("system", "固定系统规则"));
            prefix.add(Messages.text("user", user));
            return prefix;
        }
        @Override public Map<String, McpTool> discover() { return Collections.emptyMap(); }
        @Override public Map<String, Object> observe() {
            observed = ++captures - 1;
            if (failFrame > 0 && captures >= failFrame
                    && captures < failFrame + 1 + extraFailedFrames) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.CAPTURE_TIMEOUT,
                        "capture failed");
            }
            return Json.obj("image", "F" + captures,
                    "nodes", Collections.singletonList("node-" + captures),
                    "coverage", "complete", "action_hint", "hint-" + captures);
        }
        @Override public void checkFrame() {
            checkCalls++;
            if (staleCheckAt > 0 && captures == staleCheckAt) {
                staleCheckAt = 0;
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_CHANGED,
                        "stale frame");
            }
        }
        @Override public void releaseFrame(boolean retainBinding) { }
        @Override public void awaitChange(long limitMs) {
            waits++;
            now += limitMs;
            if (cancelOnWait == waits) task.token.cancel();
        }
        @Override public String act(ToolCall call) {
            actionAttempts++;
            if (cancelBeforeActionAt == actionAttempts) {
                task.token.cancel();
                throw new CancelToken.CancelledException();
            }
            if (failActionAt == actionAttempts) throw new IllegalStateException("action interrupted");
            task.budget.tryScreenAction(now);
            actions.add(call.getName() + ":" + call.argumentString("node_id"));
            return "sent";
        }
        @Override public ScreenFacts currentFacts() {
            return observed < 0 || frames.isEmpty() ? null
                    : frames.get(Math.min(observed, frames.size() - 1));
        }
        @Override public int usedActions() { return actions.size(); }
        @Override public long remainingMs() { return task.remaining(); }
        @Override public long markBeforeAction() { return actions.size(); }
        @Override public void awaitOutcome(long beforeSequence, long limitMs, boolean searchProbe) {
            awaitChange(limitMs);
        }
        @Override public void trace(String message) { traces.add(message); }
        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            asks++;
            ChatClient.Request request = source.beforeUpload(source.prepare());
            try {
                String body = Json.write(request.messages);
                bodies.add(body);
                for (int frame = 1; frame <= captures + 1; frame++) {
                    if (body.contains("base64,F" + frame)) uploads.add("F" + frame);
                }
                List<String> names = new ArrayList<>();
                for (ToolSpec tool : request.tools) names.add(tool.getName());
                offered.add(names);
            } finally {
                source.release();
            }
            now += 1_000L;
            if (cancelOnResponse == asks) {
                task.token.cancel();
                task.check();
            }
            ChatResponse next = responses.pollFirst();
            if (next == null) throw new IOException("no scripted response");
            return next;
        }
    }

    @Test public void modelDirectsSearchAndTwoScreenActionsWithoutLocalAutomation() {
        Device device = new Device(LoopMode.GUARDED, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "node_id", "12"),
                call("screen_tap", "node_id", "7"),
                answer("已经为您全屏播放。"));
        assertEquals("已经为您全屏播放。", device.run());
        assertEquals(Collections.singletonList("我想看电视剧西游记"), device.sent);
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:7"), device.actions);
        assertEquals(4, device.asks);
        assertEquals(Arrays.asList("F1", "F2", "F3", "F4"), device.uploads);
        assertStableSkillReadCatalog(device);
    }

    @Test public void currentApplicationManualIsPreloadedWithoutAnExtraModelTurn() {
        Device device = new Device(LoopMode.GUARDED,
                Collections.singletonList(standardFrames().get(1)), answer("看到了。"));
        assertEquals("看到了。", device.run());
        assertEquals(1, device.asks);
        assertTrue(device.bodies.get(0).contains("skill_read"));
        assertTrue(device.bodies.get(0).contains("VIDEO_MANUAL_MARKER"));
        assertEquals(Collections.singletonList("F1"), device.uploads);
        assertStableSkillReadCatalog(device);
    }

    @Test public void modelRefusalAndClarificationAreNeverReplacedBySearch() {
        for (String text : new String[]{"我现在无法操作电视。", "您想看86版还是2011版？"}) {
            Device device = new Device(LoopMode.GUARDED, standardFrames(), answer(text));
            assertEquals(text, device.run());
            assertTrue(device.sent.isEmpty());
            assertTrue(device.actions.isEmpty());
            assertEquals(1, device.asks);
        }
    }

    @Test public void nonVideoNativeCommandsHandOffSilently() {
        for (String command : new String[]{"我想听刀郎的西海情歌", "打开文件管理"}) {
            Device device = new Device(LoopMode.GUARDED,
                    Collections.singletonList(launcherFacts()),
                    call("sharjeck_execute", "text", command, "observe_after", true),
                    answer("不应到达"));
            device.utterance = command;
            assertEquals("", device.run());
            assertEquals(Collections.singletonList(command), device.sent);
            assertEquals(1, device.asks);
            assertEquals(0, device.waits);
            assertFalse(device.task.review);
        }
    }

    @Test public void shadowIsByteForByteBehaviorallyIdenticalToBaseline() {
        ChatResponse[] script = new ChatResponse[]{
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "node_id", "12"), call("screen_tap", "node_id", "7"),
                answer("已经为您全屏播放。")};
        Device baseline = new Device(LoopMode.BASELINE, standardFrames(), script);
        Device shadow = new Device(LoopMode.SHADOW, standardFrames(), script);
        assertEquals(baseline.run(), shadow.run());
        assertEquals(baseline.asks, shadow.asks);
        assertEquals(baseline.captures, shadow.captures);
        assertEquals(baseline.uploads, shadow.uploads);
        assertEquals(baseline.offered, shadow.offered);
        assertEquals(baseline.bodies, shadow.bodies);
        assertEquals(baseline.actions, shadow.actions);
        assertEquals(baseline.sent, shadow.sent);
        assertEquals(baseline.waits, shadow.waits);
    }

    @Test public void guardedSingleActionStillEntersOneReadOnlyReview() {
        Device device = new Device(LoopMode.GUARDED, standardFrames(),
                call("screen_tap", "node_id", "12"), answer("已点击"));
        device.utterance = "帮我点一下右上角";
        assertEquals("已点击", device.run());
        assertEquals(1, device.actions.size());
        assertEquals(2, device.asks);
        assertStableSkillReadCatalog(device);
    }

    @Test public void duplicateNativeSearchIsNotReplayedWithinOneTask() {
        Device device = new Device(LoopMode.GUARDED,
                Collections.singletonList(facts(node(1, "影视首页", ""))),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("已完成"));
        device.run();
        assertEquals(1, device.sendAttempts);
        assertEquals(Collections.singletonList("我想看电视剧西游记"), device.sent);
    }

    @Test public void repeatedWakesCannotQueueDuplicateVideoSearches() {
        NativeSearchGate shared = new NativeSearchGate(() -> 0L);
        List<ScreenFacts> home = Collections.singletonList(facts(node(1, "影视首页", "")));
        Device first = new Device(1L, shared, LoopMode.GUARDED, home,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("第一轮结束"));
        first.run();
        Device second = new Device(2L, shared, LoopMode.GUARDED, home,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("第二轮结束"));
        second.run();
        assertEquals(1, first.sendAttempts);
        assertEquals(0, second.sendAttempts);
        assertTrue(second.traces.contains("native_search_suppressed phase=INITIAL"));
    }

    @Test public void unknownNativeDispatchIsNeverReplayedOrDescribedAsSuccess() {
        Device device = new Device(LoopMode.GUARDED, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "node_id", "12"), answer("已经播放"));
        device.failSendAt = 1;
        assertTrue(device.run().contains("没能确认"));
        assertEquals(1, device.sendAttempts);
        assertTrue(device.actions.isEmpty());
        assertTrue(device.task.dispatchUnknown);
        assertEquals("", device.task.historyReply("旧回答"));
    }

    @Test public void unknownScreenDispatchIsNeverReplayedOrDescribedAsSuccess() {
        Device device = new Device(LoopMode.GUARDED, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "node_id", "12"), answer("已经播放"));
        device.failActionAt = 1;
        assertTrue(device.run().contains("没能确认"));
        assertEquals(1, device.actionAttempts);
        assertTrue(device.actions.isEmpty());
        assertTrue(device.task.dispatchUnknown);
        assertEquals("", device.task.historyReply("旧回答"));
    }

    @Test public void cancellationAtWaitSubmissionAndHttpResponseStopsLaterEffects() {
        Device waiting = videoForCancellation();
        waiting.cancelOnWait = 1;
        assertThrows(CancelToken.CancelledException.class, waiting::run);
        assertTrue(waiting.actions.isEmpty());
        assertEquals("", waiting.task.historyReply("旧回答"));

        Device submitting = videoForCancellation();
        submitting.cancelBeforeActionAt = 1;
        assertThrows(CancelToken.CancelledException.class, submitting::run);
        assertTrue(submitting.actions.isEmpty());
        assertEquals("", submitting.task.historyReply("旧回答"));

        Device responding = videoForCancellation();
        responding.cancelOnResponse = 2;
        assertThrows(CancelToken.CancelledException.class, responding::run);
        assertTrue(responding.actions.isEmpty());
        assertEquals(1, responding.sendAttempts);
        assertEquals("", responding.task.historyReply("旧回答"));
    }

    private static Device videoForCancellation() {
        return new Device(LoopMode.GUARDED, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "node_id", "12"), answer("不应到达"));
    }

    @Test public void staleUploadFrameRefreshesBeforeAnyAction() {
        List<ScreenFacts> frames = standardFrames();
        frames.remove(0);
        Device device = new Device(LoopMode.GUARDED, frames,
                call("screen_tap", "node_id", "12"), answer("已点击"));
        device.utterance = "帮我点一下右上角";
        device.staleCheckAt = 1;
        assertEquals("已点击", device.run());
        assertEquals(1, device.actions.size());
        assertEquals(2, device.asks);
        assertEquals(Arrays.asList("F2", "F3"), device.uploads);
    }

    @Test public void rejectedFirstFrameDoesNotPublishItsManualOrMarkItRead() {
        Device device = new Device(LoopMode.GUARDED, Arrays.asList(facts(), launcherFacts(), facts()),
                call("skill_read", "skill_id", "video"), answer("已读取"));
        device.staleCheckAt = 1;
        device.run();
        assertEquals(Arrays.asList("F2", "F3"), device.uploads);
        assertFalse(device.bodies.get(0).contains("VIDEO_MANUAL_MARKER"));
        assertEquals(1, count(device.bodies.get(1), "VIDEO_MANUAL_MARKER"));
        assertEquals(1, count(device.bodies.get(1), "tool_call_id"));
    }

    @Test public void openingAnotherAppNeverAutomaticallyLoadsItsManualMidTask() {
        Device device = new Device(LoopMode.GUARDED, Arrays.asList(launcherFacts(), facts()),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("找到了。"));
        device.run();
        assertEquals(2, device.bodies.size());
        assertFalse(device.bodies.get(0).contains("VIDEO_MANUAL_MARKER"));
        assertFalse(device.bodies.get(1).contains("VIDEO_MANUAL_MARKER"));
        assertTrue(device.bodies.get(1).contains("6.2.14"));
    }

    @Test public void multipleReadReceiptsRetainOneBodyPerManualAndOneCommonSection() {
        Device device = new Device(LoopMode.GUARDED, Arrays.asList(facts(), facts()),
                calls(new ToolCall("repeat", "skill_read", Json.obj("skill_id", "video")),
                        new ToolCall("new", "skill_read", Json.obj("skill_id", "opera"))),
                answer("已读取"));
        device.manuals = commonCatalog();
        assertEquals("已读取", device.run());
        String body = device.bodies.get(1);
        assertEquals(1, count(body, "VIDEO_MANUAL_MARKER"));
        assertEquals(1, count(body, "OPERA_MANUAL_MARKER"));
        assertEquals(1, count(body, "COMMON_VIDEO_MARKER"));
        assertEquals(3, count(body, "\"tool_call_id\""));
        assertTrue(device.actions.isEmpty());
        assertTrue(device.sent.isEmpty());
        assertEquals("已读取", device.task.historyReply("已读取"));
    }

    @Test public void shortWeatherAndNewsRequestsNeverPreloadAnAppManual() {
        for (String question : new String[]{"今天天气", "今天有什么新闻"}) {
            Device device = new Device(LoopMode.GUARDED, Collections.singletonList(facts()),
                    answer("已查询"));
            device.utterance = question;
            device.run();
            assertEquals(question, 0, device.captures);
            assertFalse(device.bodies.get(0).contains("VIDEO_MANUAL_MARKER"));
            assertStableSkillReadCatalog(device);
        }
    }

    @Test public void transientCaptureFailuresRetryWithinTheSharedBudget() {
        Device device = new Device(LoopMode.GUARDED, standardFrames(), answer("看到了。"));
        device.failFrame = 1;
        device.extraFailedFrames = 2;
        assertEquals("看到了。", device.run());
        assertEquals(4, device.captures);
        assertEquals(1, device.asks);
        assertEquals(Collections.singletonList("F4"), device.uploads);
    }

    @Test public void repeatedLogicalTapIsBlockedByTheTaskNotebook() {
        List<ScreenFacts> frames = Arrays.asList(standardFrames().get(1), standardFrames().get(1));
        Device device = new Device(LoopMode.GUARDED, frames,
                call("screen_tap", "node_id", "12"),
                call("screen_tap", "node_id", "12"), answer("已停止重复操作"));
        // A single-action request would stop at its read-only review, before the dedup gate.
        device.utterance = "帮我找到这个节目并播放";
        device.run();
        assertEquals(1, device.actions.size());
        assertEquals(3, device.asks);
        assertTrue(device.bodies.get(2).contains("已停止重复操作"));
    }

    @Test public void mixedBatchCannotUseAStaleFrameForTheSecondScreenAction() {
        List<ScreenFacts> frames = Arrays.asList(standardFrames().get(1), standardFrames().get(2));
        Device device = new Device(LoopMode.GUARDED, frames,
                calls(new ToolCall("a", "screen_tap", Json.obj("node_id", "12")),
                        new ToolCall("b", "screen_tap", Json.obj("node_id", "7"))),
                answer("已点击"));
        device.utterance = "帮我点一下右上角";
        device.run();
        assertEquals(Collections.singletonList("screen_tap:12"), device.actions);
        assertEquals(2, device.asks);
        assertTrue(device.bodies.get(1).contains("未执行"));
    }

    @Test public void unverifiedApplicationVersionStillReceivesTheReferenceManual() {
        Device device = new Device(LoopMode.GUARDED,
                Collections.singletonList(standardFrames().get(1)), answer("看到了。"));
        device.manuals = videoCatalog("9.9.9");
        assertEquals("看到了。", device.run());
        assertTrue(device.bodies.get(0).contains("VIDEO_MANUAL_MARKER"));
        assertTrue(device.bodies.get(0).contains("未验证")
                || device.bodies.get(0).contains("版本"));
    }

    @Test public void commonKnowledgeIsIncludedOnceAcrossMultipleManualReads() {
        Device device = new Device(LoopMode.GUARDED,
                Collections.singletonList(standardFrames().get(1)),
                call("skill_read", "skill_id", "opera"), answer("看到了。"));
        device.manuals = commonCatalog();
        device.run();
        assertEquals(2, device.asks);
        assertEquals(1, count(device.bodies.get(1), "COMMON_VIDEO_MARKER"));
        assertTrue(device.bodies.get(1).contains("OPERA_MANUAL_MARKER"));
    }

    private static void assertStableSkillReadCatalog(Device device) {
        assertFalse(device.offered.isEmpty());
        for (List<String> names : device.offered) {
            assertEquals(device.offered.get(0), names);
            assertTrue(names.contains("skill_read"));
            assertFalse(names.contains("skill_execute"));
        }
    }

    private static int count(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static SkillCatalog videoCatalog(String version) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("skills/video/SKILL.md", "---\nid: video\nname: 影视仓\n"
                + "description: 影视搜索与播放\npackages:\n  - test.video\n"
                + "tested_versions:\n  - 6.2.14\n---\n\nVIDEO_MANUAL_MARKER\n");
        Map<String, String> installed = new LinkedHashMap<>();
        installed.put("test.video", version);
        return SkillCatalog.load(files, installed);
    }

    private static SkillCatalog commonCatalog() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("skills/common/video.md", "COMMON_VIDEO_MARKER\n");
        files.put("skills/video/SKILL.md", "---\nid: video\nname: 影视仓\n"
                + "description: 影视搜索与播放\npackages:\n  - test.video\n"
                + "extends: common/video\n---\n\nVIDEO_MANUAL_MARKER\n");
        files.put("skills/opera/SKILL.md", "---\nid: opera\nname: 戏曲多多\n"
                + "description: 戏曲分类与播放\npackages:\n  - test.opera\n"
                + "extends: common/video\n---\n\nOPERA_MANUAL_MARKER\n");
        Map<String, String> installed = new LinkedHashMap<>();
        installed.put("test.video", "6.2.14");
        installed.put("test.opera", "1.0.0");
        return SkillCatalog.load(files, installed);
    }
}
