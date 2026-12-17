package app.lingxi.assistant.screen;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import app.lingxi.assistant.llm.CancelToken;

/**
 * Talks to the device-specific, fixed-command root daemon through atomic request files.
 *
 * <p>The app cannot execute {@code su} on the target box (it is root:shell 4750). More
 * importantly, this protocol never executes app-provided shell text: the daemon independently
 * parses and allow-lists every command and every numeric argument. The shared directory is
 * root:appUid 0770, so other applications cannot submit requests.
 *
 * <p>Screenshots never touch the disk. The daemon runs {@code screencap} and streams the encoded
 * bytes through a per-request FIFO under {@link #STREAM_DIRECTORY}; this bridge drains
 * that FIFO into memory with a hard {@link #MAX_SCREENSHOT_BYTES} cap and a monotonic
 * deadline, interleaving the drain with the done-marker poll so a full 64 KiB pipe can never
 * deadlock the exchange.
 */
final class RootBridge {
    private static final File DEFAULT_DIRECTORY =
            new File("/data/local/tmp/lingxi_screen_bridge");
    static final String STREAM_DIRECTORY = "/data/local/tmp/lingxi_screen_stream";
    private static final int MAX_SCREENSHOT_BYTES = 12 * 1024 * 1024;
    private static final long POLL_INTERVAL_MS = 10L;
    private static final AtomicLong NEXT_ID =
            new AtomicLong(System.currentTimeMillis() * 1_000L);

    private final File directory;
    private final ScreenshotStream.Factory streamFactory;
    private final Object publishLock = new Object();
    private volatile long generation;
    private volatile boolean closed;
    private File activeRequest;
    private File activeDone;

    RootBridge() {
        this(DEFAULT_DIRECTORY);
    }

    RootBridge(File directory) {
        // The Os-backed factory is only resolved when a screenshot actually runs, so plain
        // JVM tests that inject a fake never touch the android.system stubs.
        this(directory, OsScreenshotStream::open);
    }

    RootBridge(File directory, ScreenshotStream.Factory streamFactory) {
        this.directory = directory;
        this.streamFactory = streamFactory;
    }

    /** The fixed bridge directory; exposed so diagnostics can report availability. */
    static File defaultDirectory() {
        return DEFAULT_DIRECTORY;
    }

    /** True when the bridge directory exists and this app may write requests into it. */
    static boolean isAvailable(File directory) {
        return directory != null && directory.isDirectory() && directory.canWrite();
    }

    synchronized String run(String command, long timeoutMs) {
        if (closed) {
            // close() is terminal for this task's bridge: a queued or late call after a new
            // wake must never publish, even when the generation was captured after close().
            throw new CancelToken.CancelledException();
        }
        long callGeneration = generation;
        Published published = null;
        boolean completed = false;
        try {
            published = publish(command, callGeneration);
            long deadlineNanos = deadlineNanos(timeoutMs);
            while (System.nanoTime() - deadlineNanos < 0) {
                checkCurrent(callGeneration);
                if (published.done.isFile()) {
                    completed = true;
                    requireSuccess(published.done);
                    return "";
                }
                Thread.sleep(POLL_INTERVAL_MS);
            }
            throw new IllegalStateException("root bridge timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelToken.CancelledException();
        } catch (IOException e) {
            throw new IllegalStateException("root bridge I/O failed", e);
        } finally {
            discard(published, completed);
        }
    }

    /**
     * Publishes the fixed {@code capture stream} command and returns the screenshot bytes
     * straight from the daemon FIFO. The image only ever exists in memory; no {@code .jpg}
     * or {@code .png} file is created on either side of this exchange.
     */
    synchronized byte[] runScreenshot(long timeoutMs) {
        if (closed) {
            throw new CancelToken.CancelledException();
        }
        long callGeneration = generation;
        Published published = null;
        boolean completed = false;
        ScreenshotStream stream = null;
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        try {
            try {
                published = publish(RootCommands.captureStream(), callGeneration);
            } catch (CancelToken.CancelledException cancelled) {
                throw cancelled;
            } catch (IOException unavailable) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.BRIDGE_UNAVAILABLE,
                        "screenshot bridge directory unavailable", unavailable);
            } catch (IllegalStateException busy) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.BRIDGE_BUSY,
                        "screenshot bridge request could not be published", busy);
            }
            String fifoPath = STREAM_DIRECTORY + "/" + published.id + ".fifo";
            long deadlineNanos = deadlineNanos(timeoutMs);
            while (System.nanoTime() - deadlineNanos < 0) {
                checkCurrent(callGeneration);
                if (stream == null) {
                    try {
                        stream = streamFactory.open(fifoPath);
                    } catch (ScreenshotStream.NotReadyException notReady) {
                        if (published.done.isFile()) {
                            // The daemon finished without ever creating the FIFO (stale or
                            // foreign daemon): fail now instead of retrying to the deadline.
                            completed = true;
                            throw FrameCaptureException.of(
                                    FrameCaptureException.Reason.BRIDGE_UNAVAILABLE,
                                    "screenshot fifo unavailable, daemon status: "
                                            + readFirstLine(published.done));
                        }
                        // The daemon creates the FIFO after claiming the request; retry
                        // inside the same monotonic deadline instead of failing the task.
                        Thread.sleep(POLL_INTERVAL_MS);
                        continue;
                    } catch (IOException unavailable) {
                        throw FrameCaptureException.of(
                                FrameCaptureException.Reason.BRIDGE_UNAVAILABLE,
                                "screenshot fifo could not be opened", unavailable);
                    }
                }
                int read = stream.read(buffer, 0, buffer.length);
                if (read > 0) {
                    // Keep draining without sleeping: a full pipe would otherwise stall the
                    // daemon writer before it can ever produce the done marker.
                    appendCapped(image, buffer, read);
                    continue;
                }
                // read == 0 is ambiguous (writer not open yet / EAGAIN / EOF); only the done
                // marker decides completion, followed by one final drain.
                if (published.done.isFile()) {
                    try {
                        requireSuccess(published.done);
                    } catch (IllegalStateException rejected) {
                        throw FrameCaptureException.of(
                                FrameCaptureException.Reason.BRIDGE_UNAVAILABLE,
                                "screenshot bridge rejected the capture", rejected);
                    }
                    int tail;
                    while ((tail = stream.read(buffer, 0, buffer.length)) > 0) {
                        checkCurrent(callGeneration);
                        if (System.nanoTime() - deadlineNanos >= 0) {
                            throw FrameCaptureException.of(
                                    FrameCaptureException.Reason.CAPTURE_TIMEOUT,
                                    "screenshot stream timed out");
                        }
                        appendCapped(image, buffer, tail);
                    }
                    checkCurrent(callGeneration);
                    completed = true;
                    byte[] screenshot = image.toByteArray();
                    if (screenshot.length == 0) {
                        // A zero-byte capture is a daemon failure, not a usable frame; never
                        // hand it to the decoder or the model.
                        throw FrameCaptureException.of(FrameCaptureException.Reason.EMPTY_IMAGE,
                                "screenshot stream was empty");
                    }
                    return screenshot;
                }
                Thread.sleep(POLL_INTERVAL_MS);
            }
            throw FrameCaptureException.of(FrameCaptureException.Reason.CAPTURE_TIMEOUT,
                    "screenshot bridge timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelToken.CancelledException();
        } catch (FrameCaptureException failure) {
            throw failure;
        } catch (IOException e) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.BRIDGE_BUSY,
                    "screenshot stream failed", e);
        } catch (IllegalStateException failure) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.BRIDGE_BUSY,
                    "screenshot bridge failed", failure);
        } finally {
            // The draining thread owns its descriptor end-to-end: closing here avoids any
            // cross-thread close race with the read loop above.
            if (stream != null) stream.close();
            discard(published, completed);
        }
    }

    /** One published request/done pair plus its numeric id and staging file. */
    private static final class Published {
        final long id;
        final File temporary;
        final File request;
        final File done;

        Published(long id, File temporary, File request, File done) {
            this.id = id;
            this.temporary = temporary;
            this.request = request;
            this.done = done;
        }
    }

    private Published publish(String command, long callGeneration) throws IOException {
        long id = NEXT_ID.incrementAndGet();
        File request = new File(directory, id + ".request");
        File temporary = new File(directory, id + ".tmp");
        File done = new File(directory, id + ".done");
        Published published = new Published(id, temporary, request, done);
        try {
            writeRequest(temporary, command);
            synchronized (publishLock) {
                if (closed) {
                    throw new CancelToken.CancelledException();
                }
                checkCurrent(callGeneration);
                activeRequest = request;
                activeDone = done;
                if (!temporary.renameTo(request)) {
                    throw new IllegalStateException("cannot publish root bridge request");
                }
            }
        } catch (IOException | RuntimeException e) {
            // Nothing was visibly claimed by the daemon yet, so drop the staging files
            // without a cancellation marker and let the caller surface the failure.
            removeControlFiles(published);
            throw e;
        }
        return published;
    }

    /**
     * Shared timeout and new-wake ownership rule: if the daemon already claimed the request,
     * its late result or stream output must not leak into a later task, so mark it cancelled
     * and drop every control file. A {@code null} state means nothing was ever published.
     */
    private void discard(Published published, boolean completed) {
        if (published == null) {
            return;
        }
        if (!completed) markCancelled(published.request, published.done);
        removeControlFiles(published);
    }

    private void removeControlFiles(Published published) {
        published.temporary.delete();
        published.request.delete();
        published.done.delete();
        synchronized (publishLock) {
            if (activeRequest == published.request) activeRequest = null;
            if (activeDone == published.done) activeDone = null;
        }
    }

    private static long deadlineNanos(long timeoutMs) {
        // nanoTime is monotonic: a wall-clock jump can never shorten or extend a capture.
        return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
    }

    private static void requireSuccess(File done) throws IOException {
        String status = readFirstLine(done);
        if (!"0".equals(status)) {
            throw new IllegalStateException("root command rejected/failed: " + status);
        }
    }

    /** Prevents a queued old-generation request from being published or acted upon. */
    void close() {
        closed = true;
        synchronized (publishLock) {
            generation++;
            markCancelledIfClaimed();
            delete(activeRequest);
            delete(activeDone);
            activeRequest = null;
            activeDone = null;
        }
    }

    private void markCancelledIfClaimed() {
        if (activeRequest == null || activeDone == null) {
            return;
        }
        markCancelled(activeRequest, activeDone);
    }

    private void markCancelled(File request, File done) {
        if (done.isFile()) return;
        String name = request.getName();
        String id = name.substring(0, name.length() - ".request".length());
        try (FileOutputStream marker = new FileOutputStream(
                new File(directory, id + ".cancel"))) {
            marker.write(1);
        } catch (IOException ignored) {
            // The fixed commands are short; request/done deletion remains best effort.
        }
    }

    private void checkCurrent(long expected) {
        if (closed || generation != expected || Thread.currentThread().isInterrupted()) {
            throw new CancelToken.CancelledException();
        }
    }

    private static void appendCapped(ByteArrayOutputStream image, byte[] buffer, int read) {
        if (image.size() + read > MAX_SCREENSHOT_BYTES) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.UNKNOWN,
                    "screenshot exceeds " + MAX_SCREENSHOT_BYTES + " bytes");
        }
        image.write(buffer, 0, read);
    }

    private static void writeRequest(File file, String command) throws IOException {
        File parent = file.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new IOException("root bridge directory unavailable");
        }
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write((command + "\n").getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }

    private static String readFirstLine(File file) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String value = reader.readLine();
            return value == null ? "empty response" : value.trim();
        }
    }

    private static void delete(File file) {
        if (file != null) file.delete();
    }
}
