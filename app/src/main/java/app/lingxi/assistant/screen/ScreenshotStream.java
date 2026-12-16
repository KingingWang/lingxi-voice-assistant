package app.lingxi.assistant.screen;

import java.io.IOException;

/**
 * One-shot non-blocking byte stream over the daemon-created screenshot FIFO.
 *
 * <p>{@link #read} returns {@code >0} bytes read, or {@code 0} when there is no data right
 * now. A {@code 0} is ambiguous between "writer has not opened the FIFO yet", "EAGAIN" and
 * "EOF", so callers must never treat {@code 0} as completion; success is decided solely by
 * the daemon's done marker plus a final drain.
 */
interface ScreenshotStream {
    int read(byte[] dst, int off, int len) throws IOException;

    /** Releases the underlying file descriptor; safe to call twice, never throws. */
    void close();

    interface Factory {
        /**
         * Opens the FIFO for non-blocking reading.
         *
         * @throws NotReadyException while the daemon has not created the FIFO yet or
         *                           permissions are still being applied; retry until deadline
         * @throws IOException       on any other open/verify failure; do not retry
         */
        ScreenshotStream open(String fifoPath) throws IOException;
    }

    /** Startup race: the FIFO is not readable yet; the caller retries within its deadline. */
    final class NotReadyException extends IOException {
        NotReadyException(String path) {
            super("screenshot fifo not ready: " + path);
        }
    }
}
