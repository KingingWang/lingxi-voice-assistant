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
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.llm.ChatClient;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.screen.NodeIndex;
import app.lingxi.assistant.screen.ScreenFacts;
import app.lingxi.assistant.screen.VideoProfile;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class GoalExecutorTest {
    private static final GoalSpec GOAL = GoalSpec.fromUser("找电视剧西游记全屏播放");

    private static NodeIndex.Node node(int id, String text, String description) {
        return new NodeIndex.Node(id, text, description, true, false, false,
                0, 0, 200, 100);
    }

    private static NodeIndex.Node focusedNode(int id, String text, String description) {
        return new NodeIndex.Node(id, text, description, true, true, true,
                0, 0, 200, 100);
    }

    private static ScreenFacts facts(NodeIndex.Node... nodes) {
        return ScreenFacts.from(new NodeIndex(Arrays.asList(nodes), true, false,
                new ArrayList<int[]>()), "test.video", 1, 1000, 600);
    }

    private static ScreenFacts loading() {
        return facts(node(1, "正在搜索", ""));
    }

    private static ScreenFacts results() {
        return facts(node(1, "搜索", ""), node(12, "西游记", "电视剧"));
    }

    private static ScreenFacts detail() {
        return facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(7, "", ""), node(9, "预览播放中", ""),
                node(10, "西游记", "电视剧"));
    }

    private static final class Device implements TaskRunner.Port {
        final TaskSession task;
        final VideoProfile profile;
        final Deque<ScreenFacts> probes = new ArrayDeque<>();
        final Deque<ScreenFacts> captures = new ArrayDeque<>();
        ScreenFacts current;
        int actions;
        final List<String> actionNames = new ArrayList<>();
        int probeCount;
        int captureCount;
        int waits;
        long now;
        boolean cancelOnWait;
        int cancelOnWaitAt;
        boolean seedOscillationOnProbe;

        Device(ScreenFacts initial) {
            this(initial, new FakeVideoProfile());
        }

        Device(ScreenFacts initial, VideoProfile profile) {
            current = initial;
            this.profile = profile;
            task = new TaskSession(1L, new AppSettings.Snapshot(Json.obj(
                    "api_base_url", "https://example.org", "api_key", "test",
                    "screen_all_requests", true)), () -> now, LoopMode.VIDEO);
            task.budget = new TaskBudget(0);
            task.budget.extendForVideo();
        }

        GoalExecutor.Result run() {
            task.skillEntered = true;
            return new GoalExecutor(task, this, new VideoSkill(profile)).run(GOAL);
        }

        @Override public boolean send(String command) { return false; }
        @Override public boolean remember(String preference) { return false; }
        @Override public void extend() { task.budget.extendForVideo(); }
        @Override public List<Map<String, Object>> initial(String user) {
            return Collections.emptyList();
        }
        @Override public Map<String, McpTool> discover(String user) {
            return Collections.emptyMap();
        }
        @Override public ChatResponse ask(ChatClient.RequestSource source) throws IOException {
            return null;
        }
        @Override public Map<String, Object> observe() { return Collections.emptyMap(); }
        @Override public void checkFrame() { }
        @Override public void releaseFrame(boolean retainBinding) { }
        @Override public void awaitChange(long limitMs) {
            waits++;
            now += limitMs;
            if (cancelOnWait) task.token.cancel();
            if (cancelOnWaitAt == waits) task.token.cancel();
        }
        @Override public String act(ToolCall call) {
            task.check();
            assertTrue(task.budget.tryScreenAction(now));
            actions++;
            actionNames.add(call.getName() + ":" + Json.write(call.getArguments()));
            return "sent";
        }
        @Override public String weather(String day) { return ""; }
        @Override public String news(String category) { return ""; }
        @Override public ScreenFacts currentFacts(GoalSpec goal) { return current; }
        @Override public ScreenFacts probeFacts(GoalSpec goal) {
            task.check();
            probeCount++;
            ScreenFacts probed = probes.removeFirst();
            if (seedOscillationOnProbe) {
                task.notebook.recordPage("seed-b");
                task.notebook.recordPage(probed.pageKey());
                task.notebook.recordPage("seed-b");
            }
            return probed;
        }
        @Override public ScreenFacts captureFacts(GoalSpec goal) {
            task.check();
            captureCount++;
            current = captures.removeFirst();
            return current;
        }
        @Override public int usedActions() { return task.budget.usedActions(); }
        @Override public long remainingMs() { return task.remaining(); }
        @Override public long markBeforeAction() { return 0L; }
        @Override public void awaitOutcome(long marker, long limitMs, boolean searchProbe) {
            awaitChange(limitMs);
        }
    }

    @Test public void loadingPageProbesWithoutPixelsThenTapsFromFreshBoundFrames() {
        Device device = new Device(loading());
        device.probes.add(results());
        device.captures.add(results());
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(2, result.submitted);
        assertEquals(2, device.actions);
        assertEquals(1, device.probeCount);
        assertEquals(2, device.captureCount);
        assertEquals(3, device.waits);
        assertEquals(1_150L, device.now);
    }

    @Test public void offscreenTitleUsesOneLocalGridSwipeBeforeTheExactResultTap() {
        Device device = new Device(facts(node(1, "搜索", ""), node(99, "结果网格", ""),
                node(13, "新西游记", "电视剧")));
        device.captures.add(results());
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(3, result.submitted);
        assertEquals(3, device.actions);
        assertTrue(device.actionNames.get(0).startsWith("screen_swipe:"));
        assertTrue(device.actionNames.get(0).contains("\"x1\":"));
        assertTrue(device.actionNames.get(1).startsWith("screen_tap:"));
        assertTrue(device.actionNames.get(2).startsWith("screen_tap:"));
    }

    @Test public void detailLoadingHasItsOwnBoundedWaitBeforeThePreviewAction() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(loading());
        device.probes.add(detail());
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.REVIEW, result.kind);
        assertEquals(3, result.submitted);
        assertEquals(3, device.actions);
        assertEquals(1, device.probeCount);
        assertEquals(3, device.captureCount);
        assertTrue(device.actionNames.get(2).contains("node_id\":\"7"));
    }

    @Test public void retainedResultOffsetRevealsEarlierItemsOnceEvenWhenAlreadyAtTop() {
        ScreenFacts scrollableResults = facts(node(1, "搜索", ""), node(99, "结果网格", ""),
                node(12, "西游记", "电视剧"));
        Device device = new Device(scrollableResults, new FakeVideoProfile(false, true));
        device.captures.add(scrollableResults);
        device.captures.add(facts(node(1, "搜索", ""), node(99, "结果网格", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(4, result.submitted);
        assertEquals(4, device.actions);
        assertTrue(device.actionNames.get(0).startsWith("screen_swipe:"));
        Map<String, Object> swipe = Json.parseObject(
                device.actionNames.get(0).substring("screen_swipe:".length()));
        assertTrue(((Number) swipe.get("y1")).doubleValue()
                < ((Number) swipe.get("y2")).doubleValue());
        assertEquals(3, device.captureCount);
    }

    @Test public void topBoundaryAndResultFocusDoNotBlockRequiredActivation() {
        ScreenFacts scrollableResults = facts(node(1, "搜索", ""), node(99, "结果网格", ""),
                node(12, "西游记", "电视剧"));
        Device device = new Device(scrollableResults, new FakeVideoProfile(false, true, false));
        device.captures.add(scrollableResults);
        device.captures.add(facts(node(1, "搜索", ""), node(99, "结果网格", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.REVIEW, result.kind);
        assertEquals(4, result.submitted);
        assertTrue(device.actionNames.get(0).startsWith("screen_swipe:"));
        assertTrue(device.actionNames.get(1).startsWith("screen_tap:"));
        assertTrue(device.actionNames.get(2).startsWith("screen_tap:"));
        assertTrue(device.actionNames.get(3).startsWith("screen_tap:"));
    }

    @Test public void stillLoadingStopsAfterTwoProbesWithoutCaptureOrAction() {
        Device device = new Device(loading());
        device.probes.add(loading());
        device.probes.add(loading());

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.REVIEW, result.kind);
        assertEquals(0, result.submitted);
        assertEquals(2, device.probeCount);
        assertEquals(0, device.captureCount);
        assertEquals(0, device.actions);
        assertEquals(2, device.waits);
    }

    @Test public void unrecognizedProbeDoesNotCaptureOrClick() {
        Device device = new Device(loading());
        device.probes.add(facts(node(1, "其他页面", "")));

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.HANDOFF, result.kind);
        assertEquals(1, device.probeCount);
        assertEquals(0, device.captureCount);
        assertEquals(0, device.actions);
    }

    @Test public void cancellationAndInsufficientBudgetStopBeforeAnotherProbe() {
        Device cancelled = new Device(loading());
        cancelled.cancelOnWait = true;
        assertThrows(CancelToken.CancelledException.class, cancelled::run);
        assertEquals(0, cancelled.probeCount);
        assertEquals(0, cancelled.actions);

        Device expired = new Device(loading());
        expired.now = 34_000L;
        GoalExecutor.Result result = expired.run();
        assertEquals(GoalExecutor.Result.Kind.REVIEW, result.kind);
        assertEquals(0, expired.probeCount);
        assertEquals(0, expired.waits);
    }

    @Test public void resultActivationWaitsForCompleteDetailBeforePreview() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(facts(node(1, "", "")));
        device.probes.add(detail());
        device.captures.add(detail());
        device.seedOscillationOnProbe = true;

        GoalExecutor.Result result = device.run();

        assertEquals(3, result.submitted);
        assertEquals(3, device.actions);
        assertEquals(1, device.probeCount);
        assertEquals(3, device.captureCount);
        assertEquals(4, device.waits);
        assertEquals(1_600L, device.now);
    }

    @Test public void incompleteDetailNeverAuthorizesPreview() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(facts(node(1, "", "")));
        for (int probe = 0; probe < 24; probe++) {
            device.probes.add(facts(node(1, "", "")));
        }

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.HANDOFF, result.kind);
        assertEquals(2, result.submitted);
        assertEquals(2, device.actions);
        assertEquals(24, device.probeCount);
        assertEquals(2, device.captureCount);
    }

    @Test public void detailPlayerMayAttachAfterTheShortSearchWaitBudget() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(facts(node(1, "", "")));
        device.probes.add(facts(node(1, "", "")));
        device.probes.add(facts(node(1, "", "")));
        device.probes.add(facts(node(1, "", "")));
        device.probes.add(detail());
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(3, result.submitted);
        assertEquals(3, device.actions);
        assertEquals(4, device.probeCount);
        assertEquals(3, device.captureCount);
    }

    @Test public void detailClassificationWithoutPlayerAlsoWaits() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(facts(node(8, "第01集", "")));
        device.probes.add(facts(node(8, "第01集", "")));
        device.probes.add(detail());
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(3, result.submitted);
        assertEquals(3, device.actions);
        assertEquals(2, device.probeCount);
        assertEquals(3, device.captureCount);
    }

    @Test public void searchShapedDetailTransitionAlsoWaits() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(facts(node(1, "快速搜索", ""), node(2, "其他", "")));
        device.probes.add(detail());
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(3, result.submitted);
        assertEquals(3, device.actions);
        assertEquals(1, device.probeCount);
        assertEquals(3, device.captureCount);
    }

    @Test public void loadingAfterResultActivationUsesTheBoundedDetailWait() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(loading());
        device.probes.add(detail());
        device.captures.add(detail());

        GoalExecutor.Result result = device.run();

        assertEquals(3, result.submitted);
        assertEquals(3, device.actions);
        assertEquals(1, device.probeCount);
        assertEquals(3, device.captureCount);
        assertEquals(4, device.waits);
    }

    @Test public void cancellationDuringDetailWaitStopsBeforeAnotherProbeOrAction() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(facts(node(1, "", "")));
        device.cancelOnWaitAt = 3;

        assertThrows(CancelToken.CancelledException.class, device::run);
        assertEquals(0, device.probeCount);
        assertEquals(2, device.actions);
    }

    @Test public void unfocusedFirstEpisodeGetsOneConfirmationThenCompletesLocally() {
        Device device = new Device(results());
        device.captures.add(facts(node(1, "搜索", ""),
                focusedNode(12, "西游记", "电视剧")));
        device.captures.add(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(10, "西游记", "电视剧")));
        device.captures.add(facts(focusedNode(8, "第01集", ""), node(12, "收藏", ""),
                node(10, "西游记", "电视剧")));
        device.probes.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.COMPLETED, result.kind);
        assertEquals("已经为您全屏播放。", result.message);
        assertEquals(4, result.submitted);
        assertEquals(4, device.actions);
        assertEquals(3, device.captureCount);
        assertEquals(1, device.probeCount);
    }

    @Test public void firstEpisodeOpeningPlayerStopsInnerLoopForOuterReview() {
        Device device = new Device(facts(node(8, "第01集", ""), node(12, "收藏", ""),
                node(10, "西游记", "电视剧")));
        device.captures.add(facts(node(1, "正在获取播放信息", "")));

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.REVIEW, result.kind);
        assertTrue(result.reviewOnly);
        assertEquals(1, result.submitted);
        assertEquals(1, device.actions);
        assertEquals(1, device.captureCount);
        assertEquals(0, device.probeCount);
    }

    @Test public void activatingFocusedEpisodeCompletesAsSoonAsPlayerIsVerified() {
        Device device = new Device(facts(focusedNode(8, "第01集", ""),
                node(12, "收藏", ""), node(10, "西游记", "电视剧")));
        device.probes.add(loading());
        device.probes.add(facts(node(1, "退出全屏", ""), node(2, "播放中", ""),
                node(3, "西游记", "电视剧")));

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.COMPLETED, result.kind);
        assertEquals("已经为您全屏播放。", result.message);
        assertEquals(1, result.submitted);
        assertEquals(1, device.actions);
        assertEquals(2, device.probeCount);
        assertEquals(0, device.captureCount);
    }

    @Test public void slowPlayerReturnsPendingReceiptWithoutAnotherActionOrModel() {
        Device device = new Device(facts(focusedNode(8, "第01集", ""),
                node(12, "收藏", ""), node(10, "西游记", "电视剧")));
        for (int probe = 0; probe < 24; probe++) device.probes.add(loading());

        GoalExecutor.Result result = device.run();

        assertEquals(GoalExecutor.Result.Kind.PLAYBACK_PENDING, result.kind);
        assertEquals("播放指令已发出，请稍等。", result.message);
        assertEquals(1, result.submitted);
        assertEquals(1, device.actions);
        assertEquals(24, device.probeCount);
        assertEquals(0, device.captureCount);
    }
}
