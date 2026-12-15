package app.lingxi.assistant.screen;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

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

    @Test public void bridgeAvailabilityIsFalseWithoutDeployedDirectory() {
        assertTrue("a missing bridge directory must report unavailable",
                !RootBridge.isAvailable(MISSING_BRIDGE_DIR));
    }
}
