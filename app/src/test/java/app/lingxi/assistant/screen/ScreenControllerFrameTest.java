package app.lingxi.assistant.screen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import app.lingxi.assistant.llm.CancelToken;

/**
 * JVM tests for the single-frame lifecycle: at most one in-memory observation, reuse only for
 * a fresh bound frame with its image, image release that keeps the action binding, clear that
 * drops everything, and keys/taps that never act without a verified safe window.
 */
public final class ScreenControllerFrameTest {
    private static final File MISSING_BRIDGE_DIR = new File("build/missing-bridge-dir");
    private static final String SAFE_PACKAGE = "com.example.tv";

    @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private static final class FakeWindow implements ScreenController.WindowSource {
        String pkg = SAFE_PACKAGE;
        int windowId = 7;
        long sequence = 1L;
        NodeIndex index = emptyIndex(true);
        int[] center;

        @Override public String packageName() {
            return pkg;
        }

        @Override public int windowId() {
            return windowId;
        }

        @Override public long changeSequence() {
            return sequence;
        }

        @Override public NodeIndex nodes(int width, int height) {
            return index;
        }

        @Override public int[] liveCenter(NodeIndex index, int id) {
            return center;
        }
    }

    private static final class FakeClock implements ScreenController.Clock {
        long now;

        @Override public long now() {
            return now;
        }
    }

    private static NodeIndex emptyIndex(boolean coverageComplete) {
        return new NodeIndex(new ArrayList<NodeIndex.Node>(), coverageComplete, false,
                new ArrayList<int[]>());
    }

    private static ScreenController.Observation frame(String image, String pkg, int windowId) {
        return new ScreenController.Observation(emptyIndex(true), 100, 100, image, true,
                pkg, windowId, true);
    }

    private static ScreenController controller(FakeClock clock, FakeWindow window, File bridge) {
        ScreenController controller = new ScreenController(100, 100, new RootBridge(bridge),
                clock, window);
        controller.beginTask(new CancelToken());
        return controller;
    }

    private static ScreenController controller(FakeClock clock, FakeWindow window) {
        return controller(clock, window, MISSING_BRIDGE_DIR);
    }

    @Test public void reuseRequiresFreshBoundFrameWithImage() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window);
        assertFalse("no capture, no reuse", controller.canReuseObservation());
        controller.publishObservation(frame("data:image/jpeg;base64,AAAA", SAFE_PACKAGE, 7),
                clock.now(), window.sequence);
        assertTrue(controller.canReuseObservation());

        clock.now += ScreenPulse.SCREENSHOT_REUSE_WINDOW_MS + 1L;
        assertFalse("an aged prefetch frame must not be reused", controller.canReuseObservation());
        clock.now = 0L;

        window.sequence = 2L;
        assertFalse("a window change invalidates the frame", controller.canReuseObservation());
        window.sequence = 1L;

        window.windowId = 8;
        assertFalse("a window id change invalidates the frame", controller.canReuseObservation());
        window.windowId = 7;

        window.pkg = "com.example.other";
        assertFalse("a package change invalidates the frame", controller.canReuseObservation());
        window.pkg = SAFE_PACKAGE;
        assertTrue(controller.canReuseObservation());
    }

    @Test public void captureWaitsForTheTransientSharjeckRecognizerToLeave() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        window.pkg = "com.peasun.aispeech";
        List<String> reads = Collections.synchronizedList(new ArrayList<>());
        List<String> isolationEvents = Collections.synchronizedList(new ArrayList<>());
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), clock, new ScreenController.WindowSource() {
                    @Override public String packageName() {
                        reads.add("package");
                        return window.pkg;
                    }

                    @Override public int windowId() {
                        return window.windowId;
                    }

                    @Override public long changeSequence() {
                        return window.sequence;
                    }

                    @Override public NodeIndex nodes(int width, int height) {
                        return window.index;
                    }

                    @Override public int[] liveCenter(NodeIndex index, int id) {
                        return window.center;
                    }
                }, timeout -> {
                    isolationEvents.add("isolate");
                    return () -> isolationEvents.add("restore");
                }, millis -> {
                    clock.now += millis;
                    // Longer than the old 1.2s timeout, still inside the bounded 3s wait.
                    if (clock.now >= 1_300L) {
                        window.pkg = SAFE_PACKAGE;
                        window.sequence++;
                    }
                });
        controller.beginTask(new CancelToken());

        try {
            ScreenController.Observation observation = controller.observe();
            assertEquals(7, observation.getWindowId());
            assertEquals(SAFE_PACKAGE, observation.getPackageName());
            fail("the missing bridge must still stop before a real capture");
        } catch (IllegalStateException expected) {
            assertFalse("the recognizer must have released before bridge capture",
                    expected.getMessage().contains("语音识别窗口"));
        }
        assertTrue(reads.size() >= 2);
        assertEquals("package", reads.get(0));
        assertEquals("[isolate, restore]", isolationEvents.toString());
    }

    @Test public void stuckRecognizerFailsClosedAtTheBoundedFakeDeadline() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        window.pkg = "com.peasun.aispeech";
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), clock, window, null,
                millis -> clock.now += millis);
        controller.beginTask(new CancelToken());

        try {
            controller.observe();
            fail("a stuck recognizer must never be captured as the target window");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("语音识别窗口"));
        }
        assertTrue("fake clock proves the wait is bounded", clock.now >= 3_000L);
        assertTrue("bounded wait does not become an unbounded sleep", clock.now <= 3_100L);
    }

    @Test public void releaseImageKeepsBindingButDropsPixelsAndReuse() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window);
        controller.publishObservation(frame("data:image/jpeg;base64,AAAA", SAFE_PACKAGE, 7),
                clock.now(), window.sequence);

        controller.releaseImage();
        assertFalse("an uploaded frame without image must not be reused",
                controller.canReuseObservation());
        // The binding survives: a tap the model already committed to is still verified
        // against the exact frame it saw, and the upload gate still passes.
        controller.assertObservationAllowed();

        Map<String, Object> released = frame(null, SAFE_PACKAGE, 7).toMap();
        assertFalse("the released frame must not carry Base64 pixels",
                released.containsKey("image"));
        assertTrue("nodes stay for verification", released.containsKey("nodes"));
        assertTrue("action_hint stays in the schema", released.containsKey("action_hint"));
    }

    @Test public void localProbeReadsSafeFactsWithoutCapturingOrPublishingAnImage() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        window.index = new NodeIndex(Collections.singletonList(
                new NodeIndex.Node(0, "河南坠子", "", true, 10, 10, 40, 40)));
        ScreenController controller = controller(clock, window);

        ScreenFacts facts = controller.probeFacts();

        assertEquals("河南坠子", facts.candidates().get(0).text());
        assertEquals(SAFE_PACKAGE, facts.packageName());
        assertEquals(null, controller.currentFacts());
        assertFalse(controller.canReuseObservation());
    }

    @Test public void clearObservationDropsBindingNodesAndReuse() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window);
        controller.publishObservation(frame("data:image/jpeg;base64,AAAA", SAFE_PACKAGE, 7),
                clock.now(), window.sequence);

        controller.clearObservation();
        assertFalse(controller.canReuseObservation());
        try {
            controller.assertObservationAllowed();
            fail("a cleared frame must never pass the upload gate");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("绑定失效"));
        }
        try {
            controller.tap(500d, 500d);
            fail("a cleared frame must never allow coordinate taps");
        } catch (IllegalStateException expected) {
            // required: no blind actions after clear
        }
        // Clearing twice is safe and never throws.
        controller.clearObservation();
    }

    @Test public void actionHintIsAlwaysPresentEvenWhenEmpty() {
        Map<String, Object> map = frame("data:image/jpeg;base64,AAAA", SAFE_PACKAGE, 7).toMap();
        assertTrue("every observation keeps a stable schema", map.containsKey("action_hint"));
        assertEquals("an empty index produces an empty hint", "", map.get("action_hint"));
        assertTrue(map.containsKey("image"));
    }

    @Test public void successfulKeyActionInvalidatesTheFrameItWasBasedOn() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window, directory);
        controller.publishObservation(frame("data:image/jpeg;base64,AAAA", SAFE_PACKAGE, 7),
                clock.now(), window.sequence);
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = daemonWritingDone(directory, daemonFailure);
        daemon.start();

        assertEquals("已按键 enter", controller.key("enter"));
        daemon.join(2_000L);
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());

        assertFalse("a post-action frame must never be reused", controller.canReuseObservation());
        try {
            controller.assertObservationAllowed();
            fail("the pre-action frame must be gone after the action");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("绑定失效"));
        }
    }

    @Test public void tapNodeWithoutLiveNodeFailsBeforeAnyBridgeAction() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window);
        controller.publishObservation(frame("data:image/jpeg;base64,AAAA", SAFE_PACKAGE, 7),
                clock.now(), window.sequence);

        // center == null: the node vanished between observe and tap; the fake bridge would
        // fail on a missing directory, so reaching it at all would be an error.
        try {
            controller.tapNode("3");
            fail("a vanished node must never be tapped");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("节点已消失"));
        }

        // Without any observed index the node id is meaningless and rejected.
        controller.clearObservation();
        try {
            controller.tapNode("3");
            fail("node taps require the latest automatic frame");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("绑定失效"));
        }
    }

    @Test public void releasedCaptureKeepsOneBoundActionButWindowChangeStillStopsIt()
            throws Exception {
        File directory = temporaryFolder.newFolder("opera-bridge");
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        NodeIndex index = new NodeIndex(Collections.singletonList(
                new NodeIndex.Node(3, "36:24 河南坠子", "", true,
                        10, 30, 90, 80)));
        window.index = index;
        window.center = new int[]{50, 55};
        ScreenController controller = controller(clock, window, directory);
        controller.publishObservation(new ScreenController.Observation(index, 100, 100,
                "data:image/jpeg;base64,AAAA", true, SAFE_PACKAGE, 7, true),
                clock.now(), window.sequence);

        controller.releaseImage();
        assertFalse("the local action binding must not retain screenshot pixels",
                controller.canReuseObservation());
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = daemonWritingDone(directory, daemonFailure);
        daemon.start();
        assertEquals("已按键 enter", controller.key("enter"));
        daemon.join(2_000L);
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());

        ScreenController changed = controller(clock, window);
        changed.publishObservation(new ScreenController.Observation(index, 100, 100,
                "data:image/jpeg;base64,AAAA", true, SAFE_PACKAGE, 7, true),
                clock.now(), window.sequence);
        changed.releaseImage();
        window.windowId = 8;
        try {
            changed.key("enter");
            fail("a changed window must still invalidate a released local-action binding");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("绑定失效"));
        }
    }

    @Test public void everyKeyRequiresBoundWindowButNotAPackageAllowlist() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window);

        // No frame at all: even plain navigation keys are rejected, never blind.
        try {
            controller.key("enter");
            fail("a key without a bound frame must be rejected");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("绑定失效"));
        }

        // Page/package content is not a task-level blocker. The missing test bridge proves
        // these keys reached the ordinary command transport rather than a page-policy reject.
        window.pkg = "com.android.settings";
        controller.publishObservation(frame("data:image/jpeg;base64,AAAA", window.pkg, 7),
                clock.now(), window.sequence);
        try {
            controller.key("home");
            fail("the missing bridge must still stop the key command");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("root bridge I/O failed"));
        }
        try {
            controller.key("back");
            fail("the missing bridge must still stop the key command");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("root bridge I/O failed"));
        }

        // Accessibility gone mid-task: keys fail closed instead of guessing.
        window.pkg = null;
        try {
            controller.key("back");
            fail("keys must fail closed without the accessibility service");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("无障碍未开启"));
        }
    }

    @Test public void captureAllowsPageContentButFailsClosedOnMissingWindows() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window);

        window.pkg = "com.android.settings";
        try {
            controller.observe();
            fail("the missing bridge must still stop the capture");
        } catch (FrameCaptureException expected) {
            assertEquals(FrameCaptureException.Reason.BRIDGE_UNAVAILABLE, expected.getReason());
        }

        window.pkg = null;
        try {
            controller.observe();
            fail("capture must fail closed without the accessibility service");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("无障碍未开启"));
        }

        window.pkg = SAFE_PACKAGE;
        window.index = null;
        try {
            controller.observe();
            fail("a null node scan must fail closed");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("节点读取不可用"));
        }
    }

    @Test public void actionsFailClosedWhenTheNodeScanIsNull() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window);
        controller.publishObservation(frame("data:image/jpeg;base64,AAAA", SAFE_PACKAGE, 7),
                clock.now(), window.sequence);
        window.index = null;
        try {
            controller.key("enter");
            fail("actions must fail closed when nodes cannot be scanned");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("节点读取不可用"));
        }
    }

    @Test public void loginPromptDoesNotInvalidateCaptureOrTask() {
        FakeClock clock = new FakeClock();
        FakeWindow window = new FakeWindow();
        ScreenController controller = controller(clock, window);
        controller.publishObservation(frame("preview", SAFE_PACKAGE, 7), clock.now(), window.sequence);
        window.index = new NodeIndex(Collections.singletonList(
                new NodeIndex.Node(0, "请先登录", "", true, 0, 0, 40, 40)));
        controller.assertObservationAllowed();
        assertTrue(controller.canReuseObservation());
        try {
            controller.observe();
            fail("the missing bridge must still stop the capture");
        } catch (FrameCaptureException expected) {
            assertEquals(FrameCaptureException.Reason.BRIDGE_UNAVAILABLE, expected.getReason());
        }
    }

    private static Thread daemonWritingDone(File directory, AtomicReference<Throwable> failure) {
        return new Thread(() -> {
            try {
                File request = awaitRequest(directory);
                String id = request.getName().replace(".request", "");
                assertTrue(request.delete());
                writeDone(directory, id, "0");
            } catch (Throwable error) {
                failure.set(error);
            }
        });
    }

    private static File awaitRequest(File directory) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (System.currentTimeMillis() < deadline) {
            File[] requests = directory.listFiles((dir, name) -> name.endsWith(".request"));
            if (requests != null && requests.length == 1) return requests[0];
            Thread.sleep(5L);
        }
        throw new AssertionError("request was not published");
    }

    private static void writeDone(File directory, String id, String status) throws Exception {
        File temporary = new File(directory, id + ".done.tmp");
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write((status + "\n").getBytes("UTF-8"));
        }
        assertTrue(temporary.renameTo(new File(directory, id + ".done")));
    }
}
