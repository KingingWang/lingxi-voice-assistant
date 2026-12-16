package app.lingxi.assistant.screen;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import java.io.FileDescriptor;
import java.io.IOException;

/**
 * {@link ScreenshotStream} over {@code android.system.Os} (API 24+).
 *
 * <p>The FIFO is opened read-only, non-blocking and with {@code O_NOFOLLOW} so a symlink
 * swapped into the stream directory can never redirect the read, and {@code fstat} proves
 * the path really is a FIFO before any byte is consumed. The daemon owns creation and
 * unlinking; this class only reads and closes its own descriptor.
 */
final class OsScreenshotStream implements ScreenshotStream {
    private FileDescriptor descriptor;

    private OsScreenshotStream(FileDescriptor descriptor) {
        this.descriptor = descriptor;
    }

    static ScreenshotStream open(String fifoPath) throws IOException {
        FileDescriptor opened;
        try {
            opened = Os.open(fifoPath,
                    OsConstants.O_RDONLY | OsConstants.O_NONBLOCK | OsConstants.O_NOFOLLOW, 0);
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.ENOENT || e.errno == OsConstants.EACCES) {
                throw new NotReadyException(fifoPath);
            }
            throw new IOException("cannot open screenshot fifo", e);
        }
        try {
            StructStat stat = Os.fstat(opened);
            if (!OsConstants.S_ISFIFO(stat.st_mode)) {
                closeQuietly(opened);
                throw new IOException("screenshot stream is not a FIFO");
            }
        } catch (ErrnoException e) {
            closeQuietly(opened);
            throw new IOException("cannot verify screenshot fifo", e);
        }
        return new OsScreenshotStream(opened);
    }

    @Override public int read(byte[] dst, int off, int len) throws IOException {
        FileDescriptor current = descriptor;
        if (current == null) {
            return 0;
        }
        try {
            // Os.read throws EAGAIN when a non-blocking read has nothing buffered; map that
            // to 0 so the drain loop keeps polling. A literal 0 is EOF-with-writer-closed,
            // which the caller also treats as "no data now" and resolves via the done marker.
            return Math.max(0, Os.read(current, dst, off, len));
        } catch (ErrnoException e) {
            if (e.errno == OsConstants.EAGAIN) {
                return 0;
            }
            throw new IOException("screenshot fifo read failed", e);
        }
    }

    @Override public void close() {
        FileDescriptor current = descriptor;
        descriptor = null;
        closeQuietly(current);
    }

    private static void closeQuietly(FileDescriptor descriptor) {
        if (descriptor == null || !descriptor.valid()) {
            return;
        }
        try {
            Os.close(descriptor);
        } catch (ErrnoException ignored) {
            // Nothing else to do; the descriptor is already dropped.
        }
    }
}
