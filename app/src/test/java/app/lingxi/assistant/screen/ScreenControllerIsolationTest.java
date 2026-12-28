package app.lingxi.assistant.screen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import app.lingxi.assistant.llm.CancelToken;

/** Locks the release-blocking order: isolate, then read the target window, then release. */
public final class ScreenControllerIsolationTest {
    private static final File MISSING_BRIDGE_DIR = new File("build/missing-bridge-dir");
    private static final String SAFE_PACKAGE = "com.example.tv";

    private static final class FakeWindow implements ScreenController.WindowSource {
        String pkg = SAFE_PACKAGE;
        int windowId = 7;
        long sequence = 3L;
        NodeIndex index = new NodeIndex(new ArrayList<NodeIndex.Node>(), true, false,
                new ArrayList<int[]>());
        final List<String> events;
        int[] center;

        FakeWindow(List<String> events) {
            this.events = events;
        }

        @Override public String packageName() {
            events.add("package");
            return pkg;
        }

        @Override public int windowId() {
            events.add("window");
            return windowId;
        }

        @Override public long changeSequence() {
            events.add("sequence");
            return sequence;
        }

        @Override public NodeIndex nodes(int width, int height) {
            events.add("nodes");
            return index;
        }

        @Override public int[] liveCenter(NodeIndex index, int id) {
            return center;
        }
    }

    private static final class FakeGate implements ScreenController.CaptureGate {
        final List<String> events;
        boolean fail;
        int releases;

        FakeGate(List<String> events) {
            this.events = events;
        }

        @Override public ScreenController.CaptureLease acquire(long timeoutMs) {
            assertEquals(400L, timeoutMs);
            events.add("isolate");
            if (fail) throw new IllegalStateException("feedback hide timed out");
            return () -> {
                releases++;
                events.add("restore");
            };
        }
    }

    private static ScreenController controller(FakeWindow window, FakeGate gate) {
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), () -> 0L, window, gate);
        controller.beginTask(new CancelToken());
        return controller;
    }

    private static ScreenController.Observation frame() {
        return new ScreenController.Observation(
                new NodeIndex(Collections.emptyList(), true, false, Collections.emptyList()),
                100, 100, "data:image/jpeg;base64,AAAA", true, SAFE_PACKAGE, 7, true);
    }

    @Test public void failedIsolationStopsBeforeAnyTargetWindowRead() {
        List<String> events = new ArrayList<>();
        FakeWindow window = new FakeWindow(events);
        FakeGate gate = new FakeGate(events);
        gate.fail = true;
        ScreenController controller = controller(window, gate);

        assertThrows(IllegalStateException.class, controller::observe);
        assertEquals(Collections.singletonList("isolate"), events);
        assertEquals(0, gate.releases);
    }

    @Test public void revokedPermissionDuringHideReleasesLeaseWithoutReadingWindow() {
        List<String> events = new ArrayList<>();
        AtomicInteger allowed = new AtomicInteger(1);
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), () -> 0L, new FakeWindow(events), timeout -> {
                    assertEquals(65L, timeout);
                    allowed.set(0);
                    return () -> events.add("restore");
                });
        controller.beginTask(new CancelToken(), () -> 65L, () -> true, () -> allowed.get() == 1,
                () -> events.add("dismiss"));
        assertThrows(SecurityException.class, controller::observe);
        assertEquals(Collections.singletonList("restore"), events);
    }

    @Test public void pageContentDoesNotBlockCaptureAndIsolationIsReleased() {
        List<String> events = new ArrayList<>();
        FakeWindow window = new FakeWindow(events);
        window.pkg = "com.android.settings";
        FakeGate gate = new FakeGate(events);
        ScreenController controller = controller(window, gate);
        controller.beginTask(new CancelToken(), () -> 5000L, () -> true, () -> true,
                () -> events.add("dismiss"));

        FrameCaptureException failure = assertThrows(FrameCaptureException.class,
                controller::observe);
        assertEquals(FrameCaptureException.Reason.BRIDGE_UNAVAILABLE, failure.getReason());
        assertEquals("[isolate, package, package, window, nodes, package, window, sequence, restore]",
                events.toString());
        assertFalse(events.contains("dismiss"));
        assertEquals(1, gate.releases);
    }

    @Test public void emptyWindowRootWaitsForTheRealWindowInsteadOfSensitivePage() {
        List<String> events = new ArrayList<>();
        FakeWindow window = new FakeWindow(events);
        window.pkg = "";
        FakeGate gate = new FakeGate(events);
        long[] now = {0L};
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), () -> now[0], window, gate,
                millis -> {
                    now[0] += millis;
                    if (now[0] >= 300L) window.pkg = SAFE_PACKAGE;
                });
        controller.beginTask(new CancelToken());

        assertThrows(IllegalStateException.class, controller::observe);
        assertTrue(now[0] >= 300L);
        assertFalse(events.contains("dismiss"));
        assertEquals(1, gate.releases);
    }

    @Test public void stuckEmptyWindowRootHasABoundedFailure() {
        List<String> events = new ArrayList<>();
        FakeWindow window = new FakeWindow(events);
        window.pkg = "";
        FakeGate gate = new FakeGate(events);
        long[] now = {0L};
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), () -> now[0], window, gate,
                millis -> now[0] += millis);
        controller.beginTask(new CancelToken());

        assertThrows(IllegalStateException.class, controller::observe);
        assertTrue(now[0] >= 1_500L);
        assertTrue(now[0] <= 1_550L);
        assertEquals(1, gate.releases);
    }

    @Test public void previewReuseAndUploadChecksReadOnlyAnIsolatedTarget() {
        List<String> events = new ArrayList<>();
        FakeWindow window = new FakeWindow(events);
        FakeGate gate = new FakeGate(events);
        ScreenController controller = controller(window, gate);
        controller.publishObservation(frame(), 0L, window.sequence);
        events.clear();

        assertTrue(controller.canReuseObservation());
        assertEquals("[isolate, sequence, package, window, restore]", events.toString());
        events.clear();

        controller.assertObservationAllowed();
        assertEquals("[isolate, package, nodes, package, window, restore]",
                events.toString());
        assertEquals(2, gate.releases);
    }

    @Test public void failedActionIsolationConsumesNoScreenBudget() {
        List<String> events = new ArrayList<>();
        FakeWindow window = new FakeWindow(events);
        FakeGate gate = new FakeGate(events);
        gate.fail = true;
        AtomicInteger actions = new AtomicInteger();
        ScreenController controller = new ScreenController(100, 100,
                new RootBridge(MISSING_BRIDGE_DIR), () -> 0L, window, gate);
        controller.beginTask(new CancelToken(), () -> 5_000L, () -> {
            actions.incrementAndGet();
            return true;
        });
        controller.publishObservation(frame(), 0L, window.sequence);

        assertThrows(IllegalStateException.class, () -> controller.key("enter"));
        assertEquals(Collections.singletonList("isolate"), events);
        assertEquals(0, actions.get());
        events.clear();
        assertFalse(controller.canReuseObservation());
        assertEquals(Collections.singletonList("isolate"), events);
    }
}
