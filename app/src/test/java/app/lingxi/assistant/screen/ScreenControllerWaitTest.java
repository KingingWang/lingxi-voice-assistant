package app.lingxi.assistant.screen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import app.lingxi.assistant.llm.CancelToken;

/**
 * JVM tests for the bounded settle wait. The accessibility service is unavailable in unit
 * tests, so {@code awaitChange} degrades to a polled wait; these cases lock the deadline and
 * cancellation behavior that keeps screen waits inside the shared task budget.
 */
public final class ScreenControllerWaitTest {
    private static final File MISSING_BRIDGE_DIR = new File("build/missing-bridge-dir");

    @Test public void awaitChangeIsBoundedByRemainingTaskBudget() {
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), () -> 0L);
        AtomicInteger consumedActions = new AtomicInteger();
        controller.beginTask(new CancelToken(), () -> 0L,
                () -> {
                    consumedActions.incrementAndGet();
                    return false;
                });
        long started = System.currentTimeMillis();
        controller.awaitChange(5_000L);
        long elapsed = System.currentTimeMillis() - started;
        assertTrue("awaitChange must respect the shared task deadline, waited " + elapsed + "ms",
                elapsed < 500L);
        assertTrue("waiting must not consume a screen action", consumedActions.get() == 0);
    }

    @Test public void awaitChangeWaitsBoundedTimeWithoutWindowEvents() {
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), System::currentTimeMillis);
        controller.beginTask(new CancelToken());
        long started = System.currentTimeMillis();
        controller.awaitChange(120L);
        long elapsed = System.currentTimeMillis() - started;
        assertTrue("waited too little: " + elapsed, elapsed >= 100L);
        assertTrue("waited too long: " + elapsed, elapsed < 2_000L);
    }

    @Test public void cancelledTaskStopsAwaitChangeImmediately() {
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), System::currentTimeMillis);
        CancelToken token = new CancelToken();
        controller.beginTask(token);
        token.cancel();
        long started = System.currentTimeMillis();
        try {
            controller.awaitChange(5_000L);
            fail("a cancelled task must not keep waiting");
        } catch (CancelToken.CancelledException expected) {
            assertTrue(System.currentTimeMillis() - started < 500L);
        }
    }

    @Test public void continuousVideoEventsNeitherSkipSettlingNorConsumeFullSearchTimeout() {
        AtomicLong sequence = new AtomicLong();
        ScreenController.WindowSource changing = new ScreenController.WindowSource() {
            @Override public String packageName() { return "com.example.tv"; }
            @Override public int windowId() { return 7; }
            @Override public long changeSequence() {
                return sequence.incrementAndGet() / 3L;
            }
            @Override public NodeIndex nodes(int width, int height) {
                return new NodeIndex(new java.util.ArrayList<NodeIndex.Node>(), true, false,
                        new java.util.ArrayList<int[]>());
            }
            @Override public int[] liveCenter(NodeIndex index, int id) { return null; }
        };
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), System::currentTimeMillis, changing);
        controller.beginTask(new CancelToken());
        long started = System.currentTimeMillis();
        controller.awaitChange(3_000L);
        long elapsed = System.currentTimeMillis() - started;
        assertTrue("continuous window changes must remain bounded, waited " + elapsed,
                elapsed >= 500L && elapsed < 2_000L);
        assertTrue(sequence.get() > 3L);
    }

    @Test public void bridgeAvailabilityIsFalseWithoutDeployedDirectory() {
        assertTrue("a missing bridge directory must report unavailable",
                !RootBridge.isAvailable(MISSING_BRIDGE_DIR));
    }

    @Test public void recognizerAndEmptyWindowWaitsShareTheCaptureDeadline() {
        for (String packageName : new String[]{"com.peasun.aispeech", ""}) {
            AtomicLong now = new AtomicLong();
            ScreenController.WindowSource window = window(packageName);
            ScreenController controller = new ScreenController(100, 100,
                    new RootBridge(MISSING_BRIDGE_DIR), now::get, window, null,
                    now::addAndGet);
            controller.beginTask(new CancelToken(), () -> 60_000L, () -> true);

            FrameCaptureException failure = null;
            try {
                controller.observe(140L);
            } catch (FrameCaptureException error) {
                failure = error;
            }
            assertEquals(packageName, FrameCaptureException.Reason.DEADLINE_REACHED,
                    failure == null ? null : failure.getReason());
            assertTrue("wait exceeded its budget: " + now.get(), now.get() <= 150L);
        }
    }

    @Test public void insufficientScreenshotBudgetStopsBeforePublishingBridgeWork() {
        AtomicLong now = new AtomicLong();
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), now::get, window("com.example.tv"),
                null, now::addAndGet);
        controller.beginTask(new CancelToken(), () -> 60_000L, () -> true);

        FrameCaptureException failure = null;
        try {
            controller.observe(500L);
        } catch (FrameCaptureException error) {
            failure = error;
        }
        assertEquals(FrameCaptureException.Reason.DEADLINE_REACHED,
                failure == null ? null : failure.getReason());
    }

    private static ScreenController.WindowSource window(String packageName) {
        return new ScreenController.WindowSource() {
            @Override public String packageName() { return packageName; }
            @Override public int windowId() { return 7; }
            @Override public long changeSequence() { return 1L; }
            @Override public NodeIndex nodes(int width, int height) {
                return new NodeIndex(new ArrayList<NodeIndex.Node>(), true, false,
                        new ArrayList<int[]>());
            }
            @Override public int[] liveCenter(NodeIndex index, int id) { return null; }
        };
    }
}
