package app.lingxi.assistant.screen;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import app.lingxi.assistant.llm.CancelToken;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class RootBridgeTest {
    @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void timeoutMarksClaimedRequestCancelled() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        RootBridge bridge = new RootBridge(directory);
        AtomicBoolean cancelObserved = new AtomicBoolean();
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = new Thread(() -> {
            try {
                File request = awaitRequest(directory);
                String id = request.getName().replace(".request", "");
                assertTrue(request.delete());
                File cancel = new File(directory, id + ".cancel");
                long deadline = System.currentTimeMillis() + 2_000L;
                while (!cancel.isFile() && System.currentTimeMillis() < deadline) {
                    Thread.sleep(5L);
                }
                cancelObserved.set(cancel.isFile());
            } catch (Throwable error) {
                daemonFailure.set(error);
            }
        });
        daemon.start();

        try {
            bridge.run("input tap 10 20", 80L);
            fail("expected timeout");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("timed out"));
        }
        daemon.join(2_000L);
        assertFalse("test daemon is still running", daemon.isAlive());
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());
        assertTrue("timed-out claimed request needs a cancellation marker",
                cancelObserved.get());
    }

    @Test
    public void completedRequestDoesNotLeaveCancellationMarker() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        RootBridge bridge = new RootBridge(directory);
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = new Thread(() -> {
            try {
                File request = awaitRequest(directory);
                String id = request.getName().replace(".request", "");
                assertTrue(request.delete());
                File temporary = new File(directory, id + ".done.tmp");
                write(temporary, "0\n");
                assertTrue(temporary.renameTo(new File(directory, id + ".done")));
            } catch (Throwable error) {
                daemonFailure.set(error);
            }
        });
        daemon.start();

        bridge.run("input tap 10 20", 2_000L);
        daemon.join(2_000L);
        assertFalse("test daemon is still running", daemon.isAlive());
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());
        File[] leftovers = directory.listFiles((dir, name) -> name.endsWith(".cancel"));
        assertTrue(leftovers != null && leftovers.length == 0);
    }

    @Test
    public void closeUsesCancellationSemantics() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        RootBridge bridge = new RootBridge(directory);
        AtomicReference<Throwable> result = new AtomicReference<>();
        Thread runner = new Thread(() -> {
            try {
                bridge.run("input tap 10 20", 2_000L);
            } catch (Throwable error) {
                result.set(error);
            }
        });
        runner.start();
        awaitRequest(directory);
        bridge.close();
        runner.join(2_000L);
        assertFalse("request thread is still running", runner.isAlive());
        assertTrue(result.get() instanceof CancelToken.CancelledException);
    }

    @Test
    public void closeDuringScreenshotPreventsArtifactRead() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        RootBridge bridge = new RootBridge(directory);
        AtomicReference<Throwable> result = new AtomicReference<>();
        Thread runner = new Thread(() -> {
            try {
                bridge.runScreenshot(
                        "/data/local/tmp/lingxi_screen_bridge/screen_1.jpg", 5_000L);
            } catch (Throwable error) {
                result.set(error);
            }
        });
        runner.start();
        awaitRequest(directory);
        bridge.close();
        runner.join(2_000L);
        assertFalse("screenshot thread is still running", runner.isAlive());
        assertTrue("a new wake must stop the capture before any artifact bytes are read",
                result.get() instanceof CancelToken.CancelledException);
    }

    @Test
    public void availabilityReflectsBridgeDirectory() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        assertTrue(RootBridge.isAvailable(directory));
        assertFalse(RootBridge.isAvailable(new File(directory, "missing")));
        assertFalse(RootBridge.isAvailable(null));
    }

    @Test
    public void closedBridgeIsTerminalForQueuedAndLaterCalls() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        RootBridge bridge = new RootBridge(directory);
        bridge.close();
        try {
            bridge.run("input tap 10 20", 500L);
            fail("a closed bridge must reject later calls");
        } catch (CancelToken.CancelledException expected) {
            // required: close is terminal for this task's bridge
        }
        try {
            bridge.runScreenshot(
                    "/data/local/tmp/lingxi_screen_bridge/screen_9.jpg", 500L);
            fail("a closed bridge must reject later screenshots");
        } catch (CancelToken.CancelledException expected) {
            // required
        }
        File[] published = directory.listFiles((dir, name) ->
                name.endsWith(".request") || name.endsWith(".tmp"));
        assertTrue("a closed bridge must never publish a request",
                published != null && published.length == 0);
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

    private static void write(File file, String value) throws Exception {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(value.getBytes("UTF-8"));
        }
    }
}
