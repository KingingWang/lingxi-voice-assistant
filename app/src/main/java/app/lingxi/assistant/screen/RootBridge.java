package app.lingxi.assistant.screen;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;

import app.lingxi.assistant.llm.CancelToken;

/**
 * Talks to the device-specific, fixed-command root daemon through atomic request files.
 *
 * <p>The app cannot execute {@code su} on the target box (it is root:shell 4750). More
 * importantly, this protocol never executes app-provided shell text: the daemon independently
 * parses and allow-lists every command and every numeric/path argument. The shared directory is
 * root:appUid 0770, so other applications cannot submit requests or read screenshots.
 */
final class RootBridge {
    private static final File DEFAULT_DIRECTORY =
            new File("/data/local/tmp/lingxi_screen_bridge");
    private static final int MAX_SCREENSHOT_BYTES = 12 * 1024 * 1024;
    private static final AtomicLong NEXT_ID =
            new AtomicLong(System.currentTimeMillis() * 1_000L);

    private final File directory;
    private final Object publishLock = new Object();
    private volatile long generation;
    private volatile boolean closed;
    private File activeRequest;
    private File activeDone;
    private File activeArtifact;

    RootBridge() {
        this(DEFAULT_DIRECTORY);
    }

    RootBridge(File directory) {
        this.directory = directory;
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
        return exchange(command, timeoutMs);
    }

    synchronized byte[] runScreenshot(String remotePath, long timeoutMs) {
        long callGeneration = generation;
        File artifact = new File(remotePath);
        synchronized (publishLock) {
            activeArtifact = artifact;
        }
        try {
            exchange(RootCommands.screenshot(remotePath), timeoutMs);
            // A new wake while the capture was in flight must not consume the stale
            // artifact; checkCurrent throws before any bytes are read.
            checkCurrent(callGeneration);
            return readBytes(artifact);
        } catch (IOException e) {
            throw new IllegalStateException("cannot read root bridge screenshot", e);
        } finally {
            synchronized (publishLock) {
                if (activeArtifact == artifact) activeArtifact = null;
            }
        }
    }

    private String exchange(String command, long timeoutMs) {
        if (closed) {
            // close() is terminal for this task's bridge: a queued or late call after a new
            // wake must never publish, even when the generation was captured after close().
            throw new CancelToken.CancelledException();
        }
        long callGeneration = generation;
        long id = NEXT_ID.incrementAndGet();
        File request = new File(directory, id + ".request");
        File temporary = new File(directory, id + ".tmp");
        File done = new File(directory, id + ".done");
        boolean published = false;
        boolean completed = false;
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
                published = true;
            }
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                checkCurrent(callGeneration);
                if (done.isFile()) {
                    completed = true;
                    String status = readFirstLine(done);
                    if (!"0".equals(status)) {
                        throw new IllegalStateException("root command rejected/failed: " + status);
                    }
                    return "";
                }
                Thread.sleep(10L);
            }
            throw new IllegalStateException("root bridge timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelToken.CancelledException();
        } catch (IOException e) {
            throw new IllegalStateException("root bridge I/O failed", e);
        } finally {
            // A timeout and a new wake have the same ownership rule: if the daemon already
            // claimed the request, its late result/artifact must not leak into a later task.
            if (published && !completed) markCancelled(request, done);
            temporary.delete();
            request.delete();
            done.delete();
            synchronized (publishLock) {
                if (activeRequest == request) activeRequest = null;
                if (activeDone == done) activeDone = null;
            }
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
            delete(activeArtifact);
            activeRequest = null;
            activeDone = null;
            activeArtifact = null;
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
            // The fixed commands are short; request/done/artifact deletion remains best effort.
        }
    }

    private void checkCurrent(long expected) {
        if (generation != expected) {
            throw new CancelToken.CancelledException();
        }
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

    private static byte[] readBytes(File file) throws IOException {
        long length = file.length();
        if (length <= 0L || length > MAX_SCREENSHOT_BYTES) {
            throw new IOException("invalid screenshot size");
        }
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream((int) length)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                output.write(buffer, 0, read);
            }
            return output.toByteArray();
        }
    }

    private static void delete(File file) {
        if (file != null) file.delete();
    }
}
