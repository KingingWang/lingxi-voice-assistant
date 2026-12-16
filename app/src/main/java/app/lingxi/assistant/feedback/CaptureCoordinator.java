package app.lingxi.assistant.feedback;

import java.util.HashSet;
import java.util.Set;

/**
 * Process-wide capture isolation. Every real window read/capture/action owns one id; feedback
 * hosts stay hidden until all active ids are released.
 */
public final class CaptureCoordinator {
    public interface Host {
        void requestHide(long captureId);
        void requestRestore(long captureId);
    }

    public interface Lease extends AutoCloseable {
        long captureId();
        @Override void close();
    }

    public static final class IsolationException extends RuntimeException {
        IsolationException(String message) {
            super(message, null, false, false);
        }
    }

    private static final CaptureCoordinator INSTANCE = new CaptureCoordinator();

    private final Set<Long> active = new HashSet<>();
    private final Set<Long> confirmed = new HashSet<>();
    private long nextId;
    private Host host;
    private long hostVersion;
    private boolean unsafeWindow;

    CaptureCoordinator() { }

    public static CaptureCoordinator get() {
        return INSTANCE;
    }

    /** A new host starts unmounted and cannot render during an active lease. */
    public synchronized void setHost(Host value) {
        if (host == value) return;
        host = value;
        hostVersion++;
        notifyAll();
    }

    /** Removes only the matching current host; an old instance cannot detach a newer one. */
    public synchronized void clearHost(Host value) {
        if (host == value) setHost(null);
    }

    /** A detached service can't attest to a failed WindowManager removal. Fail closed
     * for this process rather than trusting a later host or a late frame callback. */
    public synchronized void removalFailed() {
        unsafeWindow = true;
        notifyAll();
    }

    synchronized boolean isQuarantined() {
        return unsafeWindow;
    }

    public synchronized boolean canShow() {
        return !unsafeWindow && active.isEmpty();
    }

    public synchronized boolean isActive(long captureId) {
        return active.contains(captureId);
    }

    /** Called by the host after its window is actually removed and frame callbacks elapsed. */
    public synchronized void confirmHidden(Host owner, long captureId) {
        if (host == owner && !unsafeWindow && active.contains(captureId)) {
            confirmed.add(captureId);
            notifyAll();
        }
    }

    public Lease acquire(long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(0L, timeoutMs) * 1_000_000L;
        long id;
        Host current;
        long version;
        synchronized (this) {
            if (unsafeWindow) throw new IsolationException("feedback window removal failed");
            id = ++nextId;
            active.add(id);
            current = host;
            version = hostVersion;
        }
        Lease lease = new LeaseImpl(id);
        if (current == null) return lease;
        boolean acquired = false;
        try {
            current.requestHide(id);
            synchronized (this) {
                while (version == hostVersion && !unsafeWindow) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    if (confirmed.remove(id)) {
                        acquired = true;
                        return lease;
                    }
                    wait(remaining / 1_000_000L, (int) (remaining % 1_000_000L));
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {
            // The host is optional. Its failure must not authorize a capture.
        } finally {
            if (!acquired) lease.close();
        }
        throw new IsolationException("feedback hide was not confirmed");
    }

    private final class LeaseImpl implements Lease {
        private final long id;
        private boolean closed;

        LeaseImpl(long id) {
            this.id = id;
        }

        @Override public long captureId() {
            return id;
        }

        @Override public void close() {
            Host restoreHost = null;
            synchronized (CaptureCoordinator.this) {
                if (closed) {
                    return;
                }
                closed = true;
                active.remove(id);
                confirmed.remove(id);
                if (canShow()) {
                    restoreHost = host;
                }
            }
            if (restoreHost != null) {
                try {
                    restoreHost.requestRestore(id);
                } catch (RuntimeException ignored) {
                    // A UI failure must not turn an already sent action into a failed action.
                }
            }
        }
    }
}
