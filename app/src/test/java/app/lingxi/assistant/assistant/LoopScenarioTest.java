package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.screen.NodeIndex;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

public final class LoopScenarioTest {
    private static final String USER = "帮我找电视剧《西游记》，全屏播放";

    private static ChatResponse answer(String text) {
        return new ChatResponse(text, Collections.emptyList(), "stop");
    }

    private static ChatResponse call(String name, Object... args) {
        return new ChatResponse("", Collections.singletonList(
                new ToolCall("id-" + name, name, Json.obj(args))), "tool_calls");
    }

    private static NodeIndex.Node node(int id, String text, String description) {
        return new NodeIndex.Node(id, text, description, true, false, false,
                0, 0, 200, 100);
    }

    private static ScreenFacts facts(NodeIndex.Node... nodes) {
        return ScreenFacts.from(new NodeIndex(Arrays.asList(nodes), true, false,
                new ArrayList<int[]>()), "test.video", 1, 1000, 600);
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
        final List<List<String>> offered = new ArrayList<>();
        int asks, captures, waits, localCaptures;
        int observed = -1;
        int failFrame;
        boolean sensitiveFailure;
        boolean cancelOnLocalFrame;
        int retryPreparationsOnAsk;
        int failActionAt;
        int actionAttempts;
        int failSendAt;
        int sendAttempts;
        int cancelOnWait;
        int cancelBeforeActionAt;
        int cancelOnResponse;
        String utterance = USER;
        long now;

        Device(LoopMode mode, List<ScreenFacts> frames, ChatResponse... responses) {
            task = new TaskSession(1L, new AppSettings.Snapshot(Json.obj(
                    "api_base_url", "https://example.org", "api_key", "test",
                    "screen_all_requests", true)), () -> now, mode);
            task.budget = new TaskBudget(0);
            this.frames = frames;
            this.responses = new ArrayDeque<>(Arrays.asList(responses));
        }

        String run() {
            return new TaskRunner(task, this, utterance, Collections.emptyMap(),
                    new FakeVideoProfile()).run();
        }

        @Override public boolean send(String command) {
            sendAttempts++;
            sent.add(command);
            if (sendAttempts == failSendAt) throw new IllegalStateException("native interrupted");
            return true;
        }
        @Override public boolean remember(String preference) { return false; }
        @Override public void extend() { task.budget.extendForVideo(); }
        @Override public List<Map<String, Object>> initial(String user) {
            return new ArrayList<>(Collections.singletonList(Messages.text("user", user)));
        }
        @Override public Map<String, McpTool> discover(String user) { return Collections.emptyMap(); }
        @Override public Map<String, Object> observe() {
            observed = ++captures - 1;
            if (captures == failFrame) {
                if (sensitiveFailure) throw new app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException("blocked");
                throw new IllegalStateException("capture failed");
            }
            return Json.obj("image", "F" + captures, "nodes", Collections.singletonList("n" + captures),
                    "coverage", "complete", "action_hint", "");
        }
        @Override public ScreenFacts currentFacts(GoalSpec goal) {
            return observed < 0 || frames.isEmpty() ? null
                    : frames.get(Math.min(observed, frames.size() - 1));
        }
        @Override public ScreenFacts captureFacts(GoalSpec goal) {
            localCaptures++;
            observed = ++captures - 1;
            if (captures == failFrame) {
                if (sensitiveFailure) throw new app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException("blocked");
                throw new IllegalStateException("capture failed");
            }
            if (cancelOnLocalFrame) task.token.cancel();
            return currentFacts(goal);
        }
        @Override public void checkFrame() { }
        @Override public void releaseFrame(boolean retainBinding) { }
        @Override public void awaitChange(long limitMs) { waits++; now += limitMs; }
        @Override public void awaitOutcome(long beforeSequence, long limitMs, boolean searchProbe) {
            waits++;
            now += limitMs;
            if (cancelOnWait == waits) {
                task.token.cancel();
                task.check();
            }
        }
        @Override public int usedActions() { return task.budget.usedActions(); }
        @Override public long remainingMs() { return task.remaining(); }
        @Override public long markBeforeAction() {
            if (cancelBeforeActionAt == actionAttempts + 1) task.token.cancel();
            return 0;
        }
        @Override public String act(ToolCall call) {
            task.check();
            actionAttempts++;
            if (actionAttempts == failActionAt) throw new IllegalStateException("bridge interrupted");
            task.check();
            assertTrue(task.budget.tryScreenAction(now));
            actions.add(call.getName() + ":" + call.argumentString("node_id"));
            return "sent";
        }
        @Override public String weather(String day) { return ""; }
        @Override public String news(String category) { return ""; }
        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            asks++;
            int preparations = asks == retryPreparationsOnAsk ? 3 : 1;
            for (int attempt = 0; attempt < preparations; attempt++) {
                try {
                    ChatClient.Request request = source.beforeUpload(source.prepare());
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
            }
            if (responses.isEmpty()) throw new IOException("no scripted response");
            ChatResponse next = responses.removeFirst();
            if (cancelOnResponse == asks) {
                task.token.cancel();
                task.check();
            }
            return next;
        }
    }

    @Test public void v01DualLoopSavesOneModelTurnWithoutUploadingTheLocalFrame() {
        Device baseline = new Device(LoopMode.BASELINE, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "node_id", "12"), call("screen_tap", "node_id", "7"),
                answer("已经为您全屏播放。"));
        assertEquals("已经为您全屏播放。", baseline.run());

        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("模型可能误报，但本地证据应约束结果"));
        assertEquals("已经为您全屏播放。", video.run());

        assertEquals(4, baseline.asks);
        assertEquals(3, video.asks);
        assertEquals(4, baseline.captures);
        assertEquals(4, video.captures);
        assertEquals(0, baseline.localCaptures);
        assertEquals(1, video.localCaptures);
        assertEquals(Arrays.asList("F1", "F2", "F3", "F4"), baseline.uploads);
        assertEquals(Arrays.asList("F1", "F2", "F4"), video.uploads);
        assertEquals(1, video.sent.size());
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:7"), video.actions);
        assertEquals(2, baseline.actions.size());
        assertEquals(3, baseline.waits);
        assertEquals(3, video.waits);
        assertTrue(baseline.task.completed);
        assertTrue(video.task.completed);
        assertTrue(video.offered.get(1).contains("screen_navigate"));
        assertTrue(video.offered.get(2).isEmpty());
        assertEquals(2, video.usedActions());
        assertTrue(video.task.notebook.hasMilestone(VideoSkill.MILESTONE_FULLSCREEN));
        assertTrue(video.task.notebook.hasMilestone(VideoSkill.MILESTONE_PLAYBACK));
    }

    @Test public void v02SameTitleWithoutReliableTypeNeverClicksTheFirstResult() {
        List<ScreenFacts> frames = standardFrames();
        frames.set(1, facts(node(1, "搜索", ""), node(12, "西游记", ""),
                node(13, "西游记", "")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "node_id", "12"));
        assertTrue(video.run().contains("没能"));
        assertTrue(video.actions.isEmpty());
        assertFalse(video.offered.get(1).contains("screen_navigate"));
        assertFalse(video.offered.get(1).contains("screen_tap"));
    }

    @Test public void v03BlankRectangleIsNotAPlayingPreviewAndResultIsNotRepeated() {
        List<ScreenFacts> frames = standardFrames();
        frames.set(2, facts(node(7, "", ""), node(10, "西游记", "电视剧")));
        frames.set(3, frames.get(2));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经播放"));
        assertTrue(video.run().contains("没能确认"));
        assertEquals(Collections.singletonList("screen_tap:12"), video.actions);
        assertEquals(1, video.localCaptures);
        assertFalse(video.offered.get(2).contains("screen_navigate"));
        assertFalse(video.offered.get(2).contains("screen_tap"));
    }

    @Test public void v04SensitiveIntermediatePageHasNoUploadOrSecondAction() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"));
        video.failFrame = 3;
        video.sensitiveFailure = true;
        assertTrue(video.run().contains("手动"));
        assertEquals(Collections.singletonList("screen_tap:12"), video.actions);
        assertEquals(Arrays.asList("F1", "F2"), video.uploads);
        assertEquals(2, video.asks);
    }

    @Test public void v05NewWakeBetweenStepsCancelsEveryLaterEffect() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("不应到达"));
        video.cancelOnLocalFrame = true;
        assertThrows(app.lingxi.assistant.llm.CancelToken.CancelledException.class, video::run);
        assertEquals(Collections.singletonList("screen_tap:12"), video.actions);
        assertEquals(2, video.asks);
        assertEquals("", video.task.historyReply("旧回答"));
        assertEquals(Arrays.asList("F1", "F2"), video.uploads);
    }

    @Test public void v06FullscreenBufferingOrMissingFrameCannotClaimPlayback() {
        List<ScreenFacts> buffering = standardFrames();
        buffering.set(3, facts(node(1, "退出全屏", ""), node(2, "缓冲", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, buffering,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经播放"));
        assertEquals("已经进入全屏，还没确认开始播放。", video.run());

        Device missing = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经播放"));
        missing.failFrame = 4;
        assertEquals("指令已发出，没能确认结果。", missing.run());
        assertTrue(missing.task.completed);
        assertEquals("指令已发出，没能确认结果。",
                missing.task.historyReply("指令已发出，没能确认结果。"));
    }

    @Test public void sharedBudgetAllowsOnlyOneOfTwoStepsAfterFourEarlierActions() {
        List<ScreenFacts> frames = standardFrames();
        frames.set(3, frames.get(2));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经完成"));
        for (int action = 0; action < 4; action++) assertTrue(video.task.budget.tryScreenAction(0));
        assertEquals("已打开节目详情，还没确认播放。", video.run());
        assertEquals(1, video.actions.size());
        assertEquals(5, video.usedActions());
    }

    @Test public void retryPreparationsCannotSettleTheSameStepMoreThanOnce() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("完成"));
        video.retryPreparationsOnAsk = 3;
        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(2, video.task.notebook.settledCount());
        assertEquals(2, video.actions.size());
        assertEquals(6, video.captures);
        assertEquals(3, video.asks);
    }

    @Test public void aSecondGoalCallOrToolOnReviewTurnCannotReplayTheSkill() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"));
        assertEquals("指令已发出，没能确认结果。", video.run());
        assertEquals(2, video.actions.size());
        assertEquals(3, video.asks);
        assertTrue(video.offered.get(2).isEmpty());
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
        assertEquals(0, shadow.localCaptures);
    }

    @Test public void guardedSingleActionStillEntersOneReadOnlyReview() {
        Device device = new Device(LoopMode.GUARDED, standardFrames(),
                call("screen_tap", "node_id", "12"), answer("已点击"));
        device.utterance = "帮我点一下右上角";
        assertEquals("已点击", device.run());
        assertEquals(1, device.actions.size());
        assertEquals(2, device.asks);
        assertTrue(device.offered.get(1).isEmpty());
        assertFalse(device.offered.get(0).contains("screen_navigate"));
    }

    @Test public void startingFromUniqueResultsNeedsOnlyTwoDecisions() {
        List<ScreenFacts> baselineFrames = standardFramesWithoutHome();
        Device baseline = new Device(LoopMode.BASELINE, baselineFrames,
                call("screen_tap", "node_id", "12"), call("screen_tap", "node_id", "7"),
                answer("已经为您全屏播放。"));
        Device video = new Device(LoopMode.VIDEO, standardFramesWithoutHome(),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("完成"));
        assertEquals("已经为您全屏播放。", baseline.run());
        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(3, baseline.asks);
        assertEquals(2, video.asks);
        assertEquals(3, baseline.captures);
        assertEquals(3, video.captures);
        assertEquals(Arrays.asList("F1", "F2", "F3"), baseline.uploads);
        assertEquals(Arrays.asList("F1", "F3"), video.uploads);
        assertEquals(2, baseline.waits);
        assertEquals(2, video.waits);
        assertTrue(video.sent.isEmpty());
        assertEquals(2, video.actions.size());
    }

    private static List<ScreenFacts> standardFramesWithoutHome() {
        List<ScreenFacts> frames = standardFrames();
        frames.remove(0);
        return frames;
    }

    @Test public void unknownBridgeDispatchIsNeverReplayedOrDescribedAsSuccess() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经播放"));
        video.failActionAt = 1;
        assertEquals("没能确认指令是否发出。", video.run());
        assertEquals(1, video.actionAttempts);
        assertTrue(video.actions.isEmpty());
        assertTrue(video.task.dispatchUnknown);
        assertEquals("", video.task.historyReply("旧回答"));
    }

    @Test public void nativeDispatchInterruptionIsUnknownAndNeverRetried() {
        Device device = new Device(LoopMode.GUARDED, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true));
        device.failSendAt = 1;
        TaskRunner runner = new TaskRunner(device.task, device, USER,
                Collections.emptyMap(), new FakeVideoProfile());
        assertThrows(IllegalStateException.class, runner::run);
        assertEquals("没能确认指令是否发出。", runner.incomplete());
        assertEquals(1, device.sendAttempts);
        assertTrue(device.task.dispatchUnknown);
        assertEquals("", device.task.historyReply("旧回答"));
    }

    @Test public void verifiedHomeAllowsOnlyOneVerbatimSearchRetry() {
        List<ScreenFacts> home = Arrays.asList(
                facts(node(1, "影视首页", "")), facts(node(1, "影视首页", "")),
                facts(node(1, "影视首页", "")));
        Device device = new Device(LoopMode.VIDEO, home,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true));
        assertTrue(device.run().contains("指令已发出"));
        assertEquals(2, device.sendAttempts);
        assertEquals(2, device.task.nativeCalls);
        assertEquals(3, device.asks);
        assertTrue(device.actions.isEmpty());

        Device changed = new Device(LoopMode.VIDEO, home,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("sharjeck_execute", "text", "我想看电视剧红楼梦", "observe_after", true));
        assertEquals("已停止重复操作。", changed.run());
        assertEquals(1, changed.sendAttempts);
    }

    @Test public void oneNoProgressStepIsSettledOnlyOnce() {
        List<ScreenFacts> frames = Arrays.asList(
                facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")),
                facts(node(1, "搜索", ""), node(99, "西游记", "电视剧")));
        Device device = new Device(LoopMode.VIDEO, frames,
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经播放"));
        assertTrue(device.run().contains("没能确认"));
        assertEquals(1, device.actions.size());
        assertEquals(1, device.task.notebook.settledCount());
        assertFalse(device.task.notebook.hasConsecutiveNoProgress());
    }

    @Test public void cancellationAtWaitSubmissionAndHttpResponseStopsLaterEffects() {
        Device waiting = videoForCancellation();
        waiting.cancelOnWait = 2;
        assertThrows(app.lingxi.assistant.llm.CancelToken.CancelledException.class, waiting::run);
        assertEquals(1, waiting.actions.size());
        assertEquals(2, waiting.asks);
        assertEquals("", waiting.task.historyReply("旧回答"));

        Device submitting = videoForCancellation();
        submitting.cancelBeforeActionAt = 2;
        assertThrows(app.lingxi.assistant.llm.CancelToken.CancelledException.class, submitting::run);
        assertEquals(1, submitting.actions.size());
        assertEquals(2, submitting.asks);
        assertEquals("", submitting.task.historyReply("旧回答"));

        Device responding = videoForCancellation();
        responding.cancelOnResponse = 2;
        assertThrows(app.lingxi.assistant.llm.CancelToken.CancelledException.class, responding::run);
        assertTrue(responding.actions.isEmpty());
        assertEquals(2, responding.asks);
        assertEquals(1, responding.sendAttempts);
        assertEquals("", responding.task.historyReply("旧回答"));
    }

    private static Device videoForCancellation() {
        return new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("不应到达"));
    }
}
