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
import app.lingxi.assistant.screen.FrameCaptureException;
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

    private static NodeIndex.Node focusedNode(int id, String text, String description) {
        return new NodeIndex.Node(id, text, description, true, true, true,
                0, 0, 200, 100);
    }

    private static ScreenFacts facts(NodeIndex.Node... nodes) {
        return facts(1, nodes);
    }

    private static ScreenFacts facts(int windowId, NodeIndex.Node... nodes) {
        return ScreenFacts.from(new NodeIndex(Arrays.asList(nodes), true, false,
                new ArrayList<int[]>()), "test.video", windowId, 1000, 600);
    }

    private static ScreenFacts launcherFacts() {
        return ScreenFacts.from(new NodeIndex(
                Collections.singletonList(node(1, "桌面", "")), true, false,
                new ArrayList<int[]>()), "app.halotv.launcher", 1, 1000, 600);
    }

    private static ScreenFacts partialVideoFacts() {
        return ScreenFacts.from(new NodeIndex(Arrays.asList(
                node(1, "搜索", ""), node(12, "西游记", "电视剧")),
                false, false, new ArrayList<int[]>()),
                "test.video", 1, 1000, 600);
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

    private static List<ScreenFacts> fourStepFramesBeforeFreshPreview() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts(node(1, "搜索", ""), node(99, "结果网格", ""),
                node(13, "新西游记", "电视剧")));
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(1, "搜索", ""), focusedNode(12, "西游记", "电视剧")));
        frames.add(facts(2, node(8, "第01集", ""), node(12, "收藏", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(2, focusedNode(8, "第01集", ""), node(12, "收藏", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(2, focusedNode(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(3, node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        return frames;
    }

    private static final class Device implements TaskRunner.Port {
        final TaskSession task;
        final Deque<ChatResponse> responses;
        final List<ScreenFacts> frames;
        final Deque<ScreenFacts> probeFrames = new ArrayDeque<>();
        final List<String> sent = new ArrayList<>();
        final List<String> actions = new ArrayList<>();
        final List<String> uploads = new ArrayList<>();
        final List<String> bodies = new ArrayList<>();
        final List<String> traces = new ArrayList<>();
        final List<List<String>> offered = new ArrayList<>();
        final List<Integer> offeredExecutions = new ArrayList<>();
        final List<Integer> failedCaptures = new ArrayList<>();
        int asks, captures, waits, localCaptures, localProbes;
        int observed = -1;
        int failFrame;
        int failProbeAt;
        int extraFailedFrames;
        boolean sensitiveFailure;
        boolean genericCaptureFailure;
        boolean genericProbeFailure;
        boolean genericStaleFailure;
        int staleCheckAt;
        int checkCalls;
        boolean sensitiveCheckFailure;
        boolean cancelOnLocalFrame;
        int cancelOnAwaitChange;
        int retryPreparationsOnAsk;
        int failActionAt;
        int actionAttempts;
        int failSendAt;
        int sendAttempts;
        int cancelOnWait;
        int cancelBeforeActionAt;
        int cancelOnResponse;
        boolean deterministicOuterRules;
        String utterance = USER;
        long now;
        long nextProbeNow;
        long nextActionNow;

        Device(LoopMode mode, List<ScreenFacts> frames, ChatResponse... responses) {
            this(1L, null, mode, frames, responses);
        }

        Device(long generation, NativeSearchGate nativeSearches, LoopMode mode,
               List<ScreenFacts> frames, ChatResponse... responses) {
            task = nativeSearches == null
                    ? new TaskSession(generation, new AppSettings.Snapshot(Json.obj(
                    "api_base_url", "https://example.org", "api_key", "test",
                    "screen_all_requests", true)), () -> now, mode)
                    : new TaskSession(generation, new AppSettings.Snapshot(Json.obj(
                    "api_base_url", "https://example.org", "api_key", "test",
                    "screen_all_requests", true)), () -> now, mode, nativeSearches);
            task.budget = new TaskBudget(0);
            this.frames = frames;
            this.responses = new ArrayDeque<>(Arrays.asList(responses));
        }

        String run() {
            return new TaskRunner(task, this, utterance, Collections.emptyMap(),
                    new FakeVideoProfile(deterministicOuterRules)).run();
        }

        @Override public boolean send(String command) {
            sendAttempts++;
            sent.add(command);
            if (sendAttempts == failSendAt) throw new IllegalStateException("native interrupted");
            return true;
        }
        @Override public boolean remember(String preference) { return false; }
        @Override public List<Map<String, Object>> initial(String user) {
            return new ArrayList<>(Collections.singletonList(Messages.text("user", user)));
        }
        @Override public Map<String, McpTool> discover() { return Collections.emptyMap(); }
        @Override public Map<String, Object> observe() {
            observed = ++captures - 1;
            if (failsCapture()) {
                if (sensitiveFailure) throw new app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException("blocked");
                if (genericCaptureFailure) throw new IllegalStateException("capture failed");
                throw FrameCaptureException.of(FrameCaptureException.Reason.CAPTURE_TIMEOUT,
                        "capture failed");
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
            if (failsCapture()) {
                if (sensitiveFailure) throw new app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException("blocked");
                if (genericCaptureFailure) throw new IllegalStateException("capture failed");
                throw FrameCaptureException.of(FrameCaptureException.Reason.CAPTURE_TIMEOUT,
                        "capture failed");
            }
            if (cancelOnLocalFrame) task.token.cancel();
            return currentFacts(goal);
        }
        @Override public ScreenFacts probeFacts(GoalSpec goal) {
            localProbes++;
            if (localProbes == failProbeAt) {
                if (genericProbeFailure) throw new IllegalStateException("probe transition");
                throw FrameCaptureException.of(FrameCaptureException.Reason.NODES_UNAVAILABLE,
                        "probe transition");
            }
            if (nextProbeNow > 0L) {
                now = nextProbeNow;
                nextProbeNow = 0L;
            }
            return probeFrames.isEmpty() ? currentFacts(goal) : probeFrames.removeFirst();
        }
        @Override public void checkFrame() {
            checkCalls++;
            if (sensitiveCheckFailure) {
                throw new app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException("blocked");
            }
            if (checkCalls == staleCheckAt) {
                if (genericStaleFailure) throw new IllegalStateException("stale frame");
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_CHANGED,
                        "stale frame");
            }
        }
        @Override public void releaseFrame(boolean retainBinding) { }
        @Override public void awaitChange(long limitMs) {
            waits++;
            now += limitMs;
            if (cancelOnAwaitChange == waits) task.token.cancel();
        }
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
            if (nextActionNow > 0L) {
                now = nextActionNow;
                nextActionNow = 0L;
            }
            return "sent";
        }
        @Override public String weather(String day) { return ""; }
        @Override public String news(String category) { return ""; }
        @Override public void trace(String message) { traces.add(message); }
        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            int askNumber = asks + 1;
            int preparations = askNumber == retryPreparationsOnAsk ? 3 : 1;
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
                    offeredExecutions.add(task.metrics.callsExecuted);
                } finally {
                    source.release();
                }
            }
            // A preparation intercepted by the deterministic inner loop never becomes an
            // HTTP request or consumes a model response.
            asks++;
            now += 1_000L;
            if (responses.isEmpty()) throw new IOException("no scripted response");
            ChatResponse next = responses.removeFirst();
            if (cancelOnResponse == asks) {
                task.token.cancel();
                task.check();
            }
            return next;
        }

        private boolean failsCapture() {
            return failedCaptures.contains(captures) || failFrame > 0 && captures >= failFrame
                    && captures <= failFrame + extraFailedFrames;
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
        assertEquals(state(video), "已经为您全屏播放。", video.run());

        assertEquals(4, baseline.asks);
        assertEquals(2, video.asks);
        assertEquals(4, baseline.captures);
        assertEquals(4, video.captures);
        assertEquals(0, baseline.localCaptures);
        assertEquals(1, video.localCaptures);
        assertEquals(Arrays.asList("F1", "F2", "F3", "F4"), baseline.uploads);
        assertEquals(Arrays.asList("F1", "F2"), video.uploads);
        assertEquals(1, video.sent.size());
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:7"), video.actions);
        assertEquals(2, baseline.actions.size());
        assertEquals(3, baseline.waits);
        assertEquals(3, video.waits);
        assertTrue(baseline.task.completed);
        assertTrue(video.task.completed);
        assertTrue(video.offered.get(1).contains("screen_navigate"));
        assertEquals(video.offered.get(0), video.offered.get(1));
        assertEquals(1, video.responses.size());
        assertEquals(2, video.usedActions());
        assertTrue(video.task.notebook.hasMilestone(VideoSkill.MILESTONE_FULLSCREEN));
        assertTrue(video.task.notebook.hasMilestone(VideoSkill.MILESTONE_PLAYBACK));
    }

    @Test public void nonVideoNativeCommandsIgnoreAccidentalObservationAndFinishSilently() {
        Device music = new Device(LoopMode.VIDEO, Collections.singletonList(launcherFacts()),
                call("sharjeck_execute", "text", "我想听刀郎的西海情歌", "observe_after", true),
                answer("指令已发出，没能确认结果。"));
        music.utterance = "我想听刀郎的西海情歌";
        music.deterministicOuterRules = true;

        assertEquals("", music.run());
        assertEquals(Collections.singletonList("我想听刀郎的西海情歌"), music.sent);
        assertEquals(1, music.asks);
        assertEquals(1, music.task.nativeCalls);
        assertEquals(0, music.waits);
        assertFalse(music.task.review);
        assertTrue(music.traces.contains("native_handoff owner=sharjeck"));

        Device app = new Device(LoopMode.VIDEO, Collections.singletonList(launcherFacts()),
                call("sharjeck_execute", "text", "打开文件管理", "observe_after", true),
                answer("指令已发出，没能确认结果。"));
        app.utterance = "打开文件管理";
        app.deterministicOuterRules = true;

        assertEquals("", app.run());
        assertEquals(Collections.singletonList("打开文件管理"), app.sent);
        assertEquals(1, app.asks);
        assertEquals(0, app.waits);
        assertFalse(app.task.review);
    }

    @Test public void explicitVideoGoalDoesNotOverrideAModelRefusal() {
        Device device = new Device(LoopMode.VIDEO, standardFrames(),
                answer("我现在无法操作电视。"));

        assertEquals("我现在无法操作电视。", device.run());
        assertTrue(device.sent.isEmpty());
        assertEquals(0, device.task.nativeCalls);
        assertEquals(1, device.asks);
        assertTrue(device.actions.isEmpty());
    }

    @Test public void modelClarificationIsNeverReplacedByTheFallbackSearch() {
        String clarification = "您想看86版还是2011版？";
        Device device = new Device(LoopMode.VIDEO, standardFrames(), answer(clarification));

        assertEquals(clarification, device.run());
        assertTrue(device.sent.isEmpty());
        assertTrue(device.actions.isEmpty());
        assertEquals(1, device.asks);
    }

    @Test public void reviewedProfileCompletesDeterministicallyWithoutSearchOrModel() {
        Device video = new Device(LoopMode.VIDEO, standardFramesWithoutHome(),
                answer("模型复核"));
        video.deterministicOuterRules = true;

        assertEquals(state(video), "已经为您全屏播放。", video.run());
        assertTrue(video.sent.isEmpty());
        assertEquals(0, video.task.nativeCalls);
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:7"), video.actions);
        assertEquals(0, video.asks);
        assertEquals(0, video.bodies.size());
        assertEquals(3, video.captures);
        assertEquals(1, video.localCaptures);
        assertTrue(video.uploads.isEmpty());
        assertEquals(1, video.task.metrics.callsExecuted);
        assertEquals(1, video.responses.size());
    }

    @Test public void fourLocalStepsResumeOnceForFreshVerifiedFullscreenAction() {
        List<ScreenFacts> frames = fourStepFramesBeforeFreshPreview();
        Device video = new Device(LoopMode.VIDEO, frames, answer("模型可能误报"));
        video.deterministicOuterRules = true;
        video.probeFrames.add(frames.get(4));
        video.probeFrames.add(frames.get(5));

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(video.actions.toString() + " " + video.traces,
                Arrays.asList("screen_swipe:null", "screen_tap:12", "screen_tap:12",
                        "screen_tap:8", "screen_tap:8", "screen_tap:7"), video.actions);
        assertEquals(6, video.usedActions());
        assertEquals(4, video.localCaptures);
        assertEquals(2, video.localProbes);
        assertEquals(0, video.asks);
        assertTrue(video.bodies.isEmpty());
        assertTrue(video.uploads.isEmpty());
        assertEquals(1, video.responses.size());
        assertTrue(video.traces.contains("native_goal reason=fresh_playback_continuation"));
        assertTrue(video.traces.contains("native_complete reason=verified_terminal_frame"));
    }

    @Test public void fourthFocusedEpisodeUsesFifthActionInsteadOfWaitingForPlayback() {
        List<ScreenFacts> frames = fourStepFramesBeforeFreshPreview();
        frames.set(5, frames.get(4));
        Device video = new Device(LoopMode.VIDEO, frames, answer("不应到达"));
        video.deterministicOuterRules = true;
        video.probeFrames.add(frames.get(6));

        assertEquals(state(video), "已经为您全屏播放。", video.run());
        assertEquals(Arrays.asList("screen_swipe:null", "screen_tap:12", "screen_tap:12",
                "screen_tap:8", "screen_tap:8"), video.actions);
        assertEquals(5, video.usedActions());
        assertEquals(1, video.localProbes);
        assertTrue(video.bodies.isEmpty());
        assertTrue(video.uploads.isEmpty());
        assertTrue(video.task.completed);
        assertFalse(video.traces.toString().contains("fresh_playback_continuation"));
        assertTrue(video.traces.toString().contains("goal_result kind=COMPLETED"));
    }

    @Test public void missingPreviewStopsAfterTheOneFocusedActivation() {
        List<ScreenFacts> frames = fourStepFramesBeforeFreshPreview();
        frames.set(5, facts(2, node(8, "HD国语", ""), node(9, "第02集", ""),
                node(12, "收藏", ""), node(10, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames, answer("模型可能误报"));
        video.deterministicOuterRules = true;
        for (int probe = 0; probe < 24; probe++) video.probeFrames.add(frames.get(5));

        assertEquals("播放指令已发出，请稍等。", video.run());
        assertEquals(Arrays.asList("screen_swipe:null", "screen_tap:12", "screen_tap:12",
                "screen_tap:8", "screen_tap:8"), video.actions);
        assertEquals(5, video.usedActions());
        assertFalse(video.traces.toString().contains("fresh_playback_continuation"));
    }

    @Test public void interruptedInnerLoopRefreshesDelayedPreviewBeforeFinalReview() {
        List<ScreenFacts> frames = fourStepFramesBeforeFreshPreview();
        Device video = new Device(LoopMode.VIDEO, frames, answer("模型可能误报"));
        video.deterministicOuterRules = true;
        // Keep the preview page stable across the failed outer capture and its retry.
        frames.add(6, frames.get(5));
        video.failFrame = 6;
        video.probeFrames.add(frames.get(5));

        String reply = video.run();
        assertEquals(state(video), "已经为您全屏播放。", reply);
        assertEquals(Arrays.asList("screen_swipe:null", "screen_tap:12", "screen_tap:12",
                "screen_tap:8", "screen_tap:8", "screen_tap:7"), video.actions);
        assertEquals(6, video.usedActions());
        assertEquals(1, video.localProbes);
        assertEquals(0, video.asks);
        assertTrue(video.bodies.isEmpty());
        assertTrue(video.uploads.isEmpty());
        assertTrue(video.traces.toString().contains("fresh_playback_continuation"));
    }

    @Test public void playbackTransitionWithoutLoadingTextStillRefreshesFullscreen() {
        List<ScreenFacts> frames = fourStepFramesBeforeFreshPreview();
        frames.set(4, facts(2, node(1, "播放器切换", "")));
        frames.set(5, facts(2, node(1, "播放器切换", "")));
        Device video = new Device(LoopMode.VIDEO, frames, answer("模型可能误报"));
        video.deterministicOuterRules = true;
        video.probeFrames.add(frames.get(6));

        assertEquals(state(video), "已经为您全屏播放。", video.run());
        assertEquals(Arrays.asList("screen_swipe:null", "screen_tap:12", "screen_tap:12",
                "screen_tap:8"), video.actions);
        assertEquals(1, video.localProbes);
        assertTrue(video.uploads.isEmpty());
        assertTrue(video.task.completed);
        assertTrue(state(video), video.traces.toString().contains("goal_result kind=COMPLETED")
                || video.traces.toString().contains(
                "native_complete reason=verified_terminal_frame"));
    }

    @Test public void fourthFocusWaitsThroughUnclassifiedTransitionAndCompletesLocally() {
        List<ScreenFacts> frames = fourStepFramesBeforeFreshPreview();
        frames.set(4, facts(2, node(1, "播放器切换", "")));
        Device video = new Device(LoopMode.VIDEO, frames,
                answer("不应到达"));
        video.deterministicOuterRules = true;
        video.probeFrames.add(frames.get(6));

        assertEquals(state(video), "已经为您全屏播放。", video.run());
        assertEquals(Arrays.asList("screen_swipe:null", "screen_tap:12", "screen_tap:12",
                "screen_tap:8", "screen_tap:7"), video.actions);
        assertEquals(5, video.usedActions());
        assertEquals(0, video.localProbes);
        assertEquals(0, video.asks);
        assertTrue(video.bodies.isEmpty());
        assertEquals(1, video.responses.size());
        assertTrue(video.task.completed);
        assertTrue(video.traces.toString().contains("goal_result kind=COMPLETED")
                || video.traces.toString().contains(
                "native_complete reason=verified_terminal_frame"));
    }

    @Test public void terminalFramePreparedForReviewCompletesWithoutHttp() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"),
                answer("不应到达"));
        video.nextActionNow = 29_000L;

        assertEquals(state(video), "已经为您全屏播放。", video.run());
        assertEquals(1, video.asks);
        assertEquals(1, video.bodies.size());
        assertEquals(Collections.singletonList("F1"), video.uploads);
        assertEquals(1, video.responses.size());
        assertEquals(29_450L, video.now);
        assertTrue(video.task.completed);
        assertTrue(video.traces.toString().contains("native_complete reason=verified_terminal_frame"));
    }

    @Test public void delayedPlayerProbeCompletesWithoutAnotherCaptureOrHttp() {
        ScreenFacts detail = facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧"));
        ScreenFacts transition = facts(node(1, "播放器切换", ""));
        ScreenFacts fullscreen = facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧"));
        Device video = new Device(LoopMode.VIDEO, Arrays.asList(detail, transition),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"),
                answer("不应到达"));
        video.probeFrames.add(fullscreen);
        video.nextActionNow = 29_000L;
        video.deterministicOuterRules = true;
        video.task.nativeCalls = 1;

        String reply = video.run();
        String state = video.traces + " asks=" + video.asks + " actions=" + video.actions
                + " probes=" + video.localProbes + " captures=" + video.captures
                + " now=" + video.now + " skill=" + video.task.skillEntered;
        assertEquals(state, "已经为您全屏播放。", reply);
        assertEquals(0, video.asks);
        assertTrue(video.bodies.isEmpty());
        assertTrue(video.uploads.isEmpty());
        assertEquals(2, video.captures);
        assertEquals(1, video.localProbes);
        assertEquals(2, video.responses.size());
        assertTrue(video.task.completed);
    }

    @Test public void slowActivatedPlayerFinishesWithPendingReceiptInsteadOfTimeout() {
        ScreenFacts detail = facts(focusedNode(8, "第01集", ""),
                node(12, "收藏", ""), node(10, "西游记", "电视剧"));
        Device video = new Device(LoopMode.VIDEO, Collections.singletonList(detail),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"),
                answer("不应到达"));
        for (int probe = 0; probe < 24; probe++) video.probeFrames.add(detail);

        assertEquals("播放指令已发出，请稍等。", video.run());
        assertEquals(1, video.asks);
        assertEquals(1, video.actions.size());
        assertEquals(24, video.localProbes);
        assertEquals(1, video.responses.size());
        assertTrue(video.task.completed);
        assertTrue(video.traces.toString().contains("goal_result kind=PLAYBACK_PENDING"));
    }

    @Test public void atomicScreenActionCannotBypassTheOfferedVideoGoalTool() {
        Device device = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_tap", "x", 900, "y", 500), answer("已经播放"));

        assertEquals("已经为您全屏播放。", device.run());
        assertEquals(Collections.singletonList("我想看电视剧西游记"), device.sent);
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:7"), device.actions);
        assertEquals(2, device.asks);
        assertEquals(device.offered.get(0), device.offered.get(1));
        assertTrue(device.traces.contains("native_goal reason=atomic_screen_action_replaced"));
        assertFalse(device.actions.toString().contains("900"));
    }

    @Test public void zeroActionTransitionHandoffGetsOnlyOneFreshFrameRetry() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "正在搜索", "")));
        frames.addAll(standardFrames().subList(1, standardFrames().size()));
        Device device = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经播放"));
        device.probeFrames.add(facts(node(1, "其他页面", "")));

        assertEquals("已经为您全屏播放。", device.run());
        assertEquals(1, device.sent.size());
        assertEquals(2, device.actions.size());
        assertEquals(3, device.asks);
        assertEquals(1, device.localProbes);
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
        assertEquals(0, video.localProbes);
        assertEquals(video.offered.get(0), video.offered.get(1));
        assertTrue(video.offered.get(1).contains("screen_navigate"));
        assertTrue(video.offered.get(1).contains("screen_tap"));
    }

    @Test public void loadingSearchIsOfferedToTheInnerLoopAndWaitsWithoutAnotherModelTurn() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "正在搜索", "")));
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("模型复核"));
        video.probeFrames.add(frames.get(2));

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(2, video.asks);
        assertEquals(1, video.localProbes);
        assertEquals(2, video.actions.size());
        assertEquals(Arrays.asList("F1", "F2"), video.uploads);
        assertTrue(video.offered.get(1).contains("screen_navigate"));
    }

    @Test public void focusedResultAllowsOneConfirmationAndVerifiedDetailWindowChange() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(1, "搜索", ""), focusedNode(12, "西游记", "电视剧")));
        frames.add(facts(2, node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(3, node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("模型复核"));

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:12", "screen_tap:7"),
                video.actions);
        assertEquals(3, video.usedActions());
        assertEquals(2, video.localCaptures);
        assertEquals(2, video.asks);
    }

    @Test public void resultDetailTransitionIsWaitedOutBeforeTheFinalReview() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(1, "搜索", ""), focusedNode(12, "西游记", "电视剧")));
        frames.add(facts(2, node(1, "", "")));
        frames.add(facts(2, node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(3, node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("模型复核"));
        video.probeFrames.add(frames.get(4));

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(2, video.asks);
        assertEquals(1, video.localProbes);
        assertEquals(3, video.localCaptures);
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:12", "screen_tap:7"),
                video.actions);
        assertEquals(Arrays.asList("F1", "F2"), video.uploads);
        assertEquals(video.offered.get(0), video.offered.get(1));
    }

    @Test public void slowDetailPlayerIsAwaitedBeforeThePreviewAction() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts(node(1, "搜索", ""), focusedNode(12, "西游记", "电视剧")));
        frames.add(facts(2, node(1, "", "")));
        frames.add(facts(2, node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(3, node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("模型复核"));
        for (int probe = 0; probe < 16; probe++) video.probeFrames.add(frames.get(1));
        video.probeFrames.add(frames.get(2));

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(17, video.localProbes);
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:7"), video.actions);
        assertEquals(0, video.sendAttempts);
    }

    @Test public void videoGoalUsesCanonicalSearchAndAlwaysReviewsWhenVisual() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "全屏"),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("模型复核"));

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(Collections.singletonList("我想看电视剧西游记"), video.sent);
        assertEquals(2, video.asks);
        assertEquals(2, video.actions.size());
    }

    @Test public void nativeTransitionIsProbedOnceWithoutAnExtraModelTurn() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "影视切换中", "")));
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("模型复核"));
        video.probeFrames.add(frames.get(2));

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(2, video.asks);
        assertEquals(1, video.localProbes);
        assertEquals(Arrays.asList("F1", "F3"), video.uploads);
        assertEquals(2, video.actions.size());
    }

    @Test public void nativeColdStartWaitsForTheVideoAppWithoutRepeatingSearchOrModel() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(launcherFacts());
        frames.add(launcherFacts());
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames, answer("模型复核"));
        video.deterministicOuterRules = true;
        for (int probe = 0; probe < 6; probe++) video.probeFrames.add(launcherFacts());
        video.probeFrames.add(frames.get(1));

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(1, video.sendAttempts);
        assertEquals(7, video.localProbes);
        assertEquals(2, video.actions.size());
        assertEquals(0, video.asks);
        assertEquals(0, video.bodies.size());
        assertTrue(video.uploads.isEmpty());
    }

    @Test public void bareTitleNativeSearchRecoversFromCaptureFailureAndEntersLocalGoal() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(launcherFacts());
        frames.add(facts(node(1, "搜索", ""), node(12, "红楼梦", "电视剧")));
        // The failed capture consumes one observation. Keep a fresh result page for the retry.
        frames.add(facts(node(1, "搜索", ""), node(12, "红楼梦", "电视剧")));
        frames.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "红楼梦", "电视剧")));
        frames.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "红楼梦", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧红楼梦", "observe_after", true),
                answer("模型复核"));
        video.utterance = "播放红楼梦";
        video.deterministicOuterRules = true;
        video.failedCaptures.add(2);

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(Collections.singletonList("我想看电视剧红楼梦"), video.sent);
        assertEquals(Arrays.asList("screen_tap:12", "screen_tap:7"), video.actions);
        assertNotNull(video.task.goal);
        assertEquals("红楼梦", video.task.goal.title);
        assertTrue(video.traces.contains("native_goal reason=model_classified_bare_title"));
        assertTrue(video.traces.toString(), video.traces.contains(
                "frame_unavailable stage=prepare attempts=1 reason=CAPTURE_TIMEOUT"));
        assertEquals(1, video.task.nativeCalls);
        assertTrue("the model must not end the task after the failed capture",
                video.actions.size() == 2);
    }

    @Test public void incompleteNativeScanIsReplacedBeforeAnyGoalAction() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(partialVideoFacts());
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧")));
        frames.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames, answer("模型复核"));
        video.deterministicOuterRules = true;

        assertEquals(state(video), "已经为您全屏播放。", video.run());
        assertEquals(0, video.sendAttempts);
        assertEquals(0, video.localProbes);
        assertEquals(2, video.actions.size());
        assertTrue(video.uploads.isEmpty());
        assertTrue(video.traces.contains("frame_retry stage=incomplete_scan"));
    }

    @Test public void nativeProbeFailureRefreshesInsteadOfDroppingTheWholeFrame() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "影视切换中", "")));
        frames.add(facts(node(1, "影视切换中", "")));
        frames.addAll(standardFrames().subList(1, standardFrames().size()));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("模型复核"));
        video.failProbeAt = 1;
        video.failFrame = 2;

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(2, video.asks);
        assertEquals(1, video.localProbes);
        assertEquals(2, video.actions.size());
        assertFalse(video.bodies.get(1).contains("本轮截图不可用"));
    }

    @Test public void v03BlankRectangleIsNotAPlayingPreviewAndResultIsNotRepeated() {
        List<ScreenFacts> frames = standardFrames();
        frames.set(2, facts(node(7, "", ""), node(10, "西游记", "电视剧")));
        frames.set(3, frames.get(2));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经播放"));
        assertEquals("指令已发出，没能确认结果。", video.run());
        assertEquals(Collections.singletonList("screen_tap:12"), video.actions);
        assertEquals(1, video.localCaptures);
        assertReadOnlyOffer(video, 2);
    }

    @Test public void reviewedNoticeAllowsOneCanonicalResearchBeforeTheFormalSkill() {
        List<ScreenFacts> frames = Arrays.asList(
                facts(),
                facts(node(1, "测试公告可关闭", "")),
                // The real home can contain watch-history episodes and a favorite button;
                // generic classification then says VIDEO_DETAIL and review says MISMATCH.
                facts(node(1, "影视首页", ""), node(2, "第1集", ""), node(3, "收藏", "")),
                facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")),
                facts(node(8, "第01集", ""), node(12, "收藏", ""),
                        node(7, "", ""), node(9, "预览播放中", ""),
                        node(10, "西游记", "电视剧")),
                facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                        node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                // The exact notice is intercepted locally before HTTP. No scripted goal
                // response is consumed; the next real model response is the final review.
                answer("模型复核"));

        String noticeResult = video.run();
        assertEquals("actions=" + video.actions + " sends=" + video.sent
                        + " captures=" + video.captures + " offered=" + video.offered
                        + " traces=" + video.traces,
                "已经为您全屏播放。", noticeResult);
        assertEquals(2, video.sendAttempts);
        assertEquals(video.sent.get(0), video.sent.get(1));
        assertEquals(state(video),
                Arrays.asList("screen_key:null", "screen_tap:12", "screen_tap:7"), video.actions);
        assertEquals(1, video.asks);
        assertEquals(1, video.bodies.size());
        assertTrue(video.task.skillEntered);
    }

    @Test public void noticeResearchWithoutResultsCannotBeDescribedAsPlayback() {
        List<ScreenFacts> frames = Arrays.asList(
                facts(), facts(node(1, "测试公告可关闭", "")),
                facts(node(1, "影视首页", "")), facts(node(1, "影视首页", "")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                // Local notice interception does not consume a model response.
                answer("已经播放"));

        assertEquals("指令已发出，没能确认结果。", video.run());
        assertEquals(2, video.sendAttempts);
        assertEquals(2, video.asks);
        assertEquals(2, video.bodies.size());
        assertEquals(Collections.singletonList("screen_key:null"), video.actions);
    }

    @Test public void reviewedNoticeFastPathKeepsTheWholePlaybackSequenceLocal() {
        List<ScreenFacts> frames = Arrays.asList(
                facts(node(1, "测试公告可关闭", "")),
                facts(node(1, "影视首页", ""), node(2, "第1集", ""), node(3, "收藏", "")),
                // The strict native start verifies home once more before dispatch; the
                // following frame is the result page produced by that dispatch.
                facts(node(1, "影视首页", ""), node(2, "第1集", ""), node(3, "收藏", "")),
                facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")),
                facts(node(8, "第01集", ""), node(12, "收藏", ""),
                        node(7, "", ""), node(9, "预览播放中", ""),
                        node(10, "西游记", "电视剧")),
                facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                        node(3, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames, answer("模型复核"));
        video.deterministicOuterRules = true;

        String reply = video.run();
        assertEquals(state(video), "已经为您全屏播放。", reply);
        // This path starts on the notice itself, so dismissing it precedes the first search.
        // One canonical dispatch is sufficient; no duplicate search or model call is needed.
        assertEquals(1, video.sendAttempts);
        assertEquals(Collections.singletonList("我想看电视剧西游记"), video.sent);
        assertEquals(state(video),
                Arrays.asList("screen_key:null", "screen_tap:12", "screen_tap:7"), video.actions);
        assertEquals(0, video.asks);
        assertTrue(video.bodies.isEmpty());
        assertEquals(6, video.captures);
        assertTrue(video.uploads.isEmpty());
    }

    @Test public void httpRetryCannotRepeatNativeTransitionProbeOrSearch() {
        List<ScreenFacts> frames = new ArrayList<>();
        frames.add(facts());
        frames.add(facts(node(1, "影视切换中", "")));
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        frames.add(facts(node(1, "搜索", ""), node(12, "西游记", "电视剧")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("模型复核"));
        video.probeFrames.add(frames.get(2));
        video.retryPreparationsOnAsk = 2;

        assertEquals("指令已发出，但没能确认结果。", video.run());
        assertEquals(1, video.localProbes);
        assertEquals(1, video.sendAttempts);
        assertTrue(video.actions.isEmpty());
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

    @Test public void sensitiveCaptureAfterNativeSearchSkipsTransientRetry() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true));
        video.failFrame = 2;
        video.sensitiveFailure = true;

        assertThrows(app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException.class,
                video::run);
        assertEquals(1, video.asks);
        assertEquals(2, video.captures);
        assertEquals(1, video.waits);
        assertTrue(video.actions.isEmpty());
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
        missing.extraFailedFrames = 3;
        assertEquals("指令已发出，没能确认结果。", missing.run());
        assertEquals(7, missing.captures);
        assertTrue(missing.waits >= 3);
        assertEquals(Arrays.asList("F1", "F2"), missing.uploads);
        assertTrue(missing.task.completed);
        assertEquals("指令已发出，没能确认结果。",
                missing.task.historyReply("指令已发出，没能确认结果。"));
    }

    @Test public void oneVideoCaptureFailureRetriesOnceWithoutAnExtraModelTurn() {
        List<ScreenFacts> frames = standardFrames();
        frames.add(2, frames.get(1));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("不应到达"));
        video.failFrame = 2;

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(2, video.asks);
        assertEquals(5, video.captures);
        assertEquals(4, video.waits);
        assertEquals(Arrays.asList("F1", "F3"), video.uploads);
        assertEquals(2, video.actions.size());
    }

    @Test public void nativeColdStartRetriesTwoTransitionsButNeverExceedsThreeCaptures() {
        List<ScreenFacts> recoveringFrames = standardFrames();
        recoveringFrames.add(2, recoveringFrames.get(1));
        recoveringFrames.add(3, recoveringFrames.get(1));
        Device recovering = new Device(LoopMode.VIDEO, recoveringFrames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("不应到达"));
        recovering.failFrame = 2;
        recovering.extraFailedFrames = 1;

        assertEquals("已经为您全屏播放。", recovering.run());
        assertEquals(6, recovering.captures);
        assertEquals(2, recovering.asks);
        assertEquals(Arrays.asList("F1", "F4"), recovering.uploads);
        assertEquals(2, recovering.actions.size());

        Device unavailable = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("不应直接声称播放"));
        unavailable.failFrame = 2;
        unavailable.extraFailedFrames = 3;

        assertEquals("指令已发出，但没能确认结果。", unavailable.run());
        assertEquals(5, unavailable.captures);
        assertEquals(2, unavailable.asks);
        // One native outcome wait plus three capture backoffs precedes the final failed attempt.
        assertEquals(4, unavailable.waits);
        assertEquals(Collections.singletonList("F1"), unavailable.uploads);
        assertTrue(unavailable.actions.isEmpty());
    }

    @Test public void staleUploadFrameRefreshesOnceWithoutAnotherModelTurnOrAction() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                answer("完成"));
        video.staleCheckAt = 1;

        assertEquals("完成", video.run());
        assertEquals(1, video.asks);
        assertEquals(2, video.captures);
        assertEquals(Collections.singletonList("F2"), video.uploads);
        assertTrue(video.actions.isEmpty());
        assertTrue(video.sent.isEmpty());
        assertTrue(video.bodies.get(0).contains("base64,F2"));
        assertFalse(video.bodies.get(0).contains("base64,F1"));
    }

    @Test public void homeRetryCannotResetTheRemainingCaptureRetryBudget() {
        List<ScreenFacts> frames = standardFrames();
        frames.set(2, facts(node(1, "影视首页", "")));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("不应被当成播放成功"));
        video.failedCaptures.addAll(Arrays.asList(2, 4, 5));

        assertEquals("指令已发出，但没能确认结果。", video.run());
        assertEquals(2, video.sendAttempts);
        assertEquals(5, video.captures);
        assertEquals(2, video.asks);
        assertEquals(Collections.singletonList("F1"), video.uploads);
        assertTrue(video.bodies.get(1).contains("本轮截图不可用"));
        assertTrue(video.actions.isEmpty());
    }

    @Test public void sensitiveUploadFrameNeverEntersTheStaleRefreshPath() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("不应到达"));
        video.sensitiveCheckFailure = true;

        assertThrows(app.lingxi.assistant.screen.ScreenSafety.ScreenSafetyException.class,
                video::run);
        assertEquals(1, video.captures);
        assertEquals(0, video.asks);
        assertTrue(video.actions.isEmpty());
        assertTrue(video.sent.isEmpty());
    }

    @Test public void oneTransientCaptureFailureRetriesWithinTheSharedBudget() {
        Device beforeNative = new Device(LoopMode.VIDEO, standardFrames(), answer("完成"));
        beforeNative.failFrame = 1;
        assertEquals("完成", beforeNative.run());
        assertEquals(2, beforeNative.captures);
        assertEquals(1, beforeNative.waits);
        assertTrue(beforeNative.bodies.get(0).contains("base64,F2"));

        Device baseline = new Device(LoopMode.BASELINE, standardFrames(), answer("完成"));
        baseline.failFrame = 1;
        assertEquals("完成", baseline.run());
        assertEquals(2, baseline.captures);
        assertEquals(1, baseline.waits);
        assertTrue(baseline.bodies.get(0).contains("base64,F2"));
    }

    @Test public void cancellationDuringCaptureRetryPreventsEveryLaterEffect() {
        Device video = videoForCancellation();
        video.failFrame = 2;
        video.cancelOnAwaitChange = 2;

        assertThrows(app.lingxi.assistant.llm.CancelToken.CancelledException.class, video::run);
        assertEquals(2, video.captures);
        assertEquals(2, video.waits);
        assertEquals(1, video.asks);
        assertEquals(2, video.responses.size());
        assertTrue(video.actions.isEmpty());
        assertEquals("", video.task.historyReply("旧回答"));
    }

    @Test public void actionCountIsDiagnosticAndDoesNotBlockLegalSteps() {
        Device video = new Device(LoopMode.VIDEO, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("已经完成"));
        for (int action = 0; action < 4; action++) assertTrue(video.task.budget.tryScreenAction(0));
        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(2, video.actions.size());
        assertEquals(6, video.usedActions());
    }

    @Test public void retryPreparationsCannotSettleTheSameStepMoreThanOnce() {
        List<ScreenFacts> frames = standardFrames();
        // Repeated preparations model HTTP retries against one stable result page. They must
        // not manufacture later detail/fullscreen frames or settle the same pending step twice.
        frames.add(2, frames.get(1));
        frames.add(2, frames.get(1));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"), answer("完成"));
        video.retryPreparationsOnAsk = 2;
        String reply = video.run();
        assertEquals(state(video), "已经为您全屏播放。", reply);
        assertEquals(1, video.task.notebook.settledCount());
        assertEquals(2, video.actions.size());
        assertEquals(6, video.captures);
        assertEquals(2, video.asks);
    }

    @Test public void aSecondGoalCallOrToolOnReviewTurnCannotReplayTheSkill() {
        List<ScreenFacts> frames = standardFrames();
        frames.set(3, frames.get(2));
        Device video = new Device(LoopMode.VIDEO, frames,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"));
        assertEquals("指令已发出，没能确认结果。", video.run());
        assertEquals(2, video.actions.size());
        assertEquals(3, video.asks);
        assertReadOnlyOffer(video, 2);
        assertEquals(2, video.task.metrics.callsExecuted);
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
        assertReadOnlyOffer(device, 1);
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
        assertEquals(1, video.asks);
        assertEquals(3, baseline.captures);
        assertEquals(3, video.captures);
        assertEquals(Arrays.asList("F1", "F2", "F3"), baseline.uploads);
        assertEquals(Collections.singletonList("F1"), video.uploads);
        assertEquals(2, baseline.waits);
        assertEquals(2, video.waits);
        assertTrue(video.sent.isEmpty());
        assertEquals(2, video.actions.size());
        assertTrue(video.offered.get(0).contains("screen_navigate"));
        assertTrue(video.offered.get(0).contains("sharjeck_execute"));
        assertEquals(video.offered.get(0), video.offered.get(video.offered.size() - 1));
        assertEquals(0, video.task.nativeCalls);
    }

    private static List<ScreenFacts> standardFramesWithoutHome() {
        List<ScreenFacts> frames = standardFrames();
        frames.remove(0);
        return frames;
    }

    private static void assertReadOnlyOffer(Device device, int index) {
        assertFalse(device.offered.get(index).isEmpty());
        assertEquals(device.offered.get(0), device.offered.get(index));
    }

    private static String state(Device device) {
        return "asks=" + device.asks + " captures=" + device.captures
                + " waits=" + device.waits + " probes=" + device.localProbes
                + " localCaptures=" + device.localCaptures
                + " sent=" + device.sent + " actions=" + device.actions
                + " uploads=" + device.uploads + " offered=" + device.offered
                + " traces=" + device.traces;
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
        assertEquals("没能确认指令是否发出。", runner.run());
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
                answer("已完成"));
        device.retryPreparationsOnAsk = 2;
        assertEquals("指令已发出，但没能确认结果。", device.run());
        assertEquals(2, device.sendAttempts);
        assertEquals(2, device.task.nativeCalls);
        assertEquals(2, device.asks);
        assertTrue(device.actions.isEmpty());
        assertEquals(device.sent.get(0), device.sent.get(1));

        Device changed = new Device(LoopMode.BASELINE, standardFrames(),
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                call("sharjeck_execute", "text", "我想看电视剧红楼梦", "observe_after", true));
        assertEquals("指令已发出，但没能确认结果。", changed.run());
        assertEquals(1, changed.sendAttempts);
    }

    @Test public void repeatedWakesCannotQueueDuplicateVideoSearches() {
        NativeSearchGate shared = new NativeSearchGate(() -> 0L);
        List<ScreenFacts> home = Arrays.asList(
                facts(node(1, "影视首页", "")), facts(node(1, "影视首页", "")),
                facts(node(1, "影视首页", "")));
        Device first = new Device(1L, shared, LoopMode.VIDEO, home,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("第一轮结束"));
        first.retryPreparationsOnAsk = 2;
        assertEquals("指令已发出，但没能确认结果。", first.run());
        assertEquals(2, first.sendAttempts);

        Device second = new Device(2L, shared, LoopMode.VIDEO, home,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("第二轮结束"));
        second.retryPreparationsOnAsk = 2;
        assertEquals("指令已发出，但没能确认结果。", second.run());
        Device third = new Device(3L, shared, LoopMode.VIDEO, home,
                call("sharjeck_execute", "text", "我想看电视剧西游记", "observe_after", true),
                answer("第三轮结束"));
        third.retryPreparationsOnAsk = 2;
        assertEquals("指令已发出，但没能确认结果。", third.run());

        assertEquals(0, second.sendAttempts);
        assertEquals(0, third.sendAttempts);
        assertEquals(2, first.task.nativeCalls);
        assertEquals(2, second.task.nativeCalls);
        assertEquals(2, third.task.nativeCalls);
        assertTrue(second.traces.contains("native_search_suppressed phase=INITIAL"));
        assertTrue(second.traces.contains("native_search_suppressed phase=HOME_RETRY"));
        assertTrue(third.traces.contains("native_search_suppressed phase=INITIAL"));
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

    @Test public void verifiedTerminalPlaybackSkipsFinalCaptureAndModelNearDeadline() {
        ScreenFacts detail = facts(focusedNode(8, "第01集", ""),
                node(12, "收藏", ""), node(10, "西游记", "电视剧"));
        ScreenFacts fullscreen = facts(node(1, "退出全屏", ""),
                node(2, "播放中", ""), node(3, "西游记", "电视剧"));
        Device video = new Device(LoopMode.VIDEO,
                Arrays.asList(detail, fullscreen),
                call("screen_navigate", "goal", "PLAY_FULLSCREEN", "title", "西游记",
                        "content_type", "TV_SERIES"),
                answer("不应到达"));
        video.probeFrames.add(fullscreen);
        video.nextProbeNow = 39_900L;

        assertEquals("已经为您全屏播放。", video.run());
        assertEquals(video.traces.toString() + " actions=" + video.actions
                + " probes=" + video.localProbes, 1, video.asks);
        assertEquals(1, video.bodies.size());
        assertEquals(Collections.singletonList("F1"), video.uploads);
        assertEquals(1, video.localProbes);
        assertEquals(39_900L, video.now);
        assertTrue(video.task.completed);
        assertEquals(1, video.responses.size());
    }
}
