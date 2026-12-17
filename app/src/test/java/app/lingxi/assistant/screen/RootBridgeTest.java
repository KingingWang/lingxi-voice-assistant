package app.lingxi.assistant.screen;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import app.lingxi.assistant.llm.CancelToken;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
                writeDone(directory, id, "0");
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
    public void screenshotStreamsChunkedBytesFromDaemonFifo() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        byte[] first = chunk((byte) 'a', 100_000);
        byte[] second = chunk((byte) 'b', 60_000);
        FakeFactory factory = new FakeFactory();
        factory.initialChunks.add(first);
        RootBridge bridge = new RootBridge(directory, factory);
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = new Thread(() -> {
            try {
                File request = awaitRequest(directory);
                String id = request.getName().replace(".request", "");
                assertEquals("capture stream", firstLine(request));
                assertTrue(request.delete());
                FakeStream stream = awaitOpened(factory);
                stream.push(second);
                writeDone(directory, id, "0");
            } catch (Throwable error) {
                daemonFailure.set(error);
            }
        });
        daemon.start();

        byte[] image = bridge.runScreenshot(5_000L);
        daemon.join(2_000L);
        assertFalse("test daemon is still running", daemon.isAlive());
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());

        byte[] expected = new byte[first.length + second.length];
        System.arraycopy(first, 0, expected, 0, first.length);
        System.arraycopy(second, 0, expected, first.length, second.length);
        assertArrayEquals("every chunk must arrive in order and in full", expected, image);

        assertEquals(1, factory.requestedPaths.size());
        String fifoPath = factory.requestedPaths.get(0);
        assertTrue("fifo must live in the fixed stream directory: " + fifoPath,
                fifoPath.startsWith(RootBridge.STREAM_DIRECTORY + "/")
                        && fifoPath.matches(".*/[0-9]+\\.fifo"));

        File[] leftovers = directory.listFiles();
        assertTrue("a successful capture leaves no control file, image or fifo behind",
                leftovers != null && leftovers.length == 0);
        assertTrue("the drain thread must own and close its descriptor",
                factory.firstOpened().closedFlag());
    }

    @Test
    public void screenshotWithEmptyStreamIsRejected() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        FakeFactory factory = new FakeFactory();
        RootBridge bridge = new RootBridge(directory, factory);
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = new Thread(() -> {
            try {
                File request = awaitRequest(directory);
                String id = request.getName().replace(".request", "");
                assertTrue(request.delete());
                awaitOpened(factory);
                writeDone(directory, id, "0");
            } catch (Throwable error) {
                daemonFailure.set(error);
            }
        });
        daemon.start();

        try {
            bridge.runScreenshot(2_000L);
            fail("a zero-byte capture must never reach the decoder");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("empty"));
        }
        daemon.join(2_000L);
        assertFalse("test daemon is still running", daemon.isAlive());
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());
    }

    @Test
    public void screenshotTimeoutClosesStreamAndMarksCancelled() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        FakeFactory factory = new FakeFactory();
        RootBridge bridge = new RootBridge(directory, factory);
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
            bridge.runScreenshot(80L);
            fail("expected timeout");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("timed out"));
        }
        daemon.join(2_000L);
        assertFalse("test daemon is still running", daemon.isAlive());
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());
        assertTrue("timed-out capture needs a cancellation marker", cancelObserved.get());
        assertTrue("a timed-out stream must not leak its descriptor",
                factory.firstOpened().closedFlag());
    }

    @Test
    public void closeDuringScreenshotStopsStreamBeforeAnyBytesAreUsed() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        FakeFactory factory = new FakeFactory();
        RootBridge bridge = new RootBridge(directory, factory);
        AtomicReference<Throwable> result = new AtomicReference<>();
        Thread runner = new Thread(() -> {
            try {
                bridge.runScreenshot(5_000L);
            } catch (Throwable error) {
                result.set(error);
            }
        });
        runner.start();
        awaitRequest(directory);
        awaitOpened(factory);
        bridge.close();
        runner.join(2_000L);
        assertFalse("screenshot thread is still running", runner.isAlive());
        assertTrue("a new wake must stop the capture before any frame is consumed",
                result.get() instanceof CancelToken.CancelledException);
        assertTrue("a cancelled stream must not leak its descriptor",
                factory.firstOpened().closedFlag());
    }

    @Test
    public void screenshotOverTwelveMegabytesIsRejected() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        FakeFactory factory = new FakeFactory();
        for (int i = 0; i < 12; i++) {
            factory.initialChunks.add(chunk((byte) ('a' + i), 1024 * 1024));
        }
        factory.initialChunks.add(new byte[]{0});
        RootBridge bridge = new RootBridge(directory, factory);

        try {
            bridge.runScreenshot(5_000L);
            fail("oversized capture must be rejected");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("exceeds"));
        }
    }

    @Test
    public void screenshotRetriesUntilFifoReady() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        byte[] data = chunk((byte) 'x', 2_048);
        FakeFactory factory = new FakeFactory();
        factory.notReadyTimes = 3;
        factory.initialChunks.add(data);
        RootBridge bridge = new RootBridge(directory, factory);
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = new Thread(() -> {
            try {
                File request = awaitRequest(directory);
                String id = request.getName().replace(".request", "");
                assertTrue(request.delete());
                awaitOpened(factory);
                writeDone(directory, id, "0");
            } catch (Throwable error) {
                daemonFailure.set(error);
            }
        });
        daemon.start();

        assertArrayEquals(data, bridge.runScreenshot(5_000L));
        daemon.join(2_000L);
        assertFalse("test daemon is still running", daemon.isAlive());
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());
        assertEquals("ENOENT/EACCES startup races retry instead of failing the task",
                4, factory.requestedPaths.size());
    }

    @Test
    public void screenshotFailsFastWhenDoneArrivesWithoutFifo() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        FakeFactory factory = new FakeFactory();
        factory.alwaysNotReady = true;
        RootBridge bridge = new RootBridge(directory, factory);
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = new Thread(() -> {
            try {
                File request = awaitRequest(directory);
                String id = request.getName().replace(".request", "");
                assertTrue(request.delete());
                writeDone(directory, id, "0");
            } catch (Throwable error) {
                daemonFailure.set(error);
            }
        });
        daemon.start();

        long startNanos = System.nanoTime();
        try {
            bridge.runScreenshot(10_000L);
            fail("a daemon that never creates the FIFO must not stall the full timeout");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("fifo unavailable"));
        }
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue("done marker with a missing fifo must fail fast, took " + elapsedMillis,
                elapsedMillis < 5_000L);
        daemon.join(2_000L);
        assertFalse("test daemon is still running", daemon.isAlive());
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());
    }

    @Test
    public void screenshotPropagatesDaemonFailureStatus() throws Exception {
        File directory = temporaryFolder.newFolder("bridge");
        FakeFactory factory = new FakeFactory();
        RootBridge bridge = new RootBridge(directory, factory);
        AtomicReference<Throwable> daemonFailure = new AtomicReference<>();
        Thread daemon = new Thread(() -> {
            try {
                File request = awaitRequest(directory);
                String id = request.getName().replace(".request", "");
                assertTrue(request.delete());
                awaitOpened(factory);
                writeDone(directory, id, "64");
            } catch (Throwable error) {
                daemonFailure.set(error);
            }
        });
        daemon.start();

        try {
            bridge.runScreenshot(2_000L);
            fail("a failed daemon command must surface its status");
        } catch (FrameCaptureException expected) {
            assertEquals(FrameCaptureException.Reason.BRIDGE_UNAVAILABLE, expected.getReason());
            assertFalse(expected.isRetryable());
            // The typed public layer keeps a stable reason; the daemon status stays on the
            // cause for diagnostics without leaking into model-facing text.
            assertNotNull(expected.getCause());
            assertTrue(expected.getCause().getMessage().contains("rejected/failed: 64"));
        }
        daemon.join(2_000L);
        assertFalse("test daemon is still running", daemon.isAlive());
        if (daemonFailure.get() != null) throw new AssertionError(daemonFailure.get());
        assertTrue("a failed capture must not leak its descriptor",
                factory.firstOpened().closedFlag());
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
        FakeFactory factory = new FakeFactory();
        RootBridge bridge = new RootBridge(directory, factory);
        bridge.close();
        try {
            bridge.run("input tap 10 20", 500L);
            fail("a closed bridge must reject later calls");
        } catch (CancelToken.CancelledException expected) {
            // required: close is terminal for this task's bridge
        }
        try {
            bridge.runScreenshot(500L);
            fail("a closed bridge must reject later screenshots");
        } catch (CancelToken.CancelledException expected) {
            // required
        }
        File[] published = directory.listFiles((dir, name) ->
                name.endsWith(".request") || name.endsWith(".tmp"));
        assertTrue("a closed bridge must never publish a request",
                published != null && published.length == 0);
        assertEquals("a closed bridge must never open the fifo",
                0, factory.requestedPaths.size());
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

    private static FakeStream awaitOpened(FakeFactory factory) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (System.currentTimeMillis() < deadline) {
            if (factory.openedCount() > 0) return factory.firstOpened();
            Thread.sleep(5L);
        }
        throw new AssertionError("fifo was never opened for reading");
    }

    private static void writeDone(File directory, String id, String status) throws Exception {
        File temporary = new File(directory, id + ".done.tmp");
        write(temporary, status + "\n");
        assertTrue(temporary.renameTo(new File(directory, id + ".done")));
    }

    private static void write(File file, String value) throws Exception {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(value.getBytes("UTF-8"));
        }
    }

    private static String firstLine(File file) throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), "UTF-8"))) {
            String value = reader.readLine();
            return value == null ? "" : value.trim();
        }
    }

    private static byte[] chunk(byte fill, int length) {
        byte[] data = new byte[length];
        Arrays.fill(data, fill);
        return data;
    }

    /** In-memory stand-in for the daemon FIFO: pushes from any thread, non-blocking reads. */
    private static final class FakeStream implements ScreenshotStream {
        private final ArrayDeque<byte[]> chunks = new ArrayDeque<>();
        private boolean closed;

        synchronized void push(byte[] data) {
            chunks.add(data.clone());
        }

        @Override public synchronized int read(byte[] dst, int off, int len) {
            if (closed) return 0;
            byte[] head = chunks.poll();
            if (head == null) return 0;
            int count = Math.min(len, head.length);
            System.arraycopy(head, 0, dst, off, count);
            if (count < head.length) {
                chunks.addFirst(Arrays.copyOfRange(head, count, head.length));
            }
            return count;
        }

        @Override public synchronized void close() {
            closed = true;
        }

        synchronized boolean closedFlag() {
            return closed;
        }
    }

    private static final class FakeFactory implements ScreenshotStream.Factory {
        final List<String> requestedPaths = new ArrayList<>();
        final List<FakeStream> opened = new ArrayList<>();
        final List<byte[]> initialChunks = new ArrayList<>();
        int notReadyTimes;
        boolean alwaysNotReady;

        @Override public synchronized ScreenshotStream open(String fifoPath) throws IOException {
            requestedPaths.add(fifoPath);
            if (alwaysNotReady) {
                throw new ScreenshotStream.NotReadyException(fifoPath);
            }
            if (notReadyTimes > 0) {
                notReadyTimes--;
                throw new ScreenshotStream.NotReadyException(fifoPath);
            }
            FakeStream stream = new FakeStream();
            for (byte[] data : initialChunks) {
                stream.push(data);
            }
            opened.add(stream);
            return stream;
        }

        synchronized int openedCount() {
            return opened.size();
        }

        synchronized FakeStream firstOpened() {
            return opened.get(0);
        }
    }
}
