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

    CaptureCoordinator() { }

    public static CaptureCoordinator get() {
        return INSTANCE;
    }

    /** Main-thread registration. A new host is hidden immediately while isolation is active. */
    public synchronized void setHost(Host value) {
        if (value == null) {
            host = null;
            confirmed.addAll(active);
            notifyAll();
            return;
        }
        host = value;
        if (value != null) {
            for (Long id : active) {
                value.requestHide(id);
            }
        }
    }

    /** Removes only the matching current host; an old instance cannot detach a newer one. */
    public synchronized void clearHost(Host value) {
        if (host != value) {
            return;
        }
        host = null;
        confirmed.addAll(active);
        notifyAll();
    }

    public synchronized boolean canShow() {
        return active.isEmpty();
    }

    public synchronized boolean isActive(long captureId) {
        return active.contains(captureId);
    }

    /** Called by the host after its window is actually removed and frame callbacks elapsed. */
    public synchronized void confirmHidden(long captureId) {
        if (active.contains(captureId)) {
            confirmed.add(captureId);
            notifyAll();
        }
    }

    public Lease acquire(long timeoutMs) {
        long id;
        Host current;
        synchronized (this) {
            id = ++nextId;
            active.add(id);
            current = host;
        }
        if (current == null) {
            return new LeaseImpl(id);
        }
        current.requestHide(id);
        long deadline = System.nanoTime() + Math.max(0L, timeoutMs) * 1_000_000L;
        synchronized (this) {
            while (active.contains(id) && !confirmed.contains(id)) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0L) {
                    active.remove(id);
                    confirmed.remove(id);
                    boolean restore = active.isEmpty() && host != null;
                    Host restoreHost = host;
                    if (restore) {
                        restoreHost.requestRestore(id);
                    }
                    throw new IsolationException("feedback hide was not confirmed in time");
                }
                try {
                    long millis = remaining / 1_000_000L;
                    int nanos = (int) (remaining % 1_000_000L);
                    wait(millis, nanos);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    active.remove(id);
                    confirmed.remove(id);
                    if (active.isEmpty() && host != null) {
                        host.requestRestore(id);
                    }
                    throw new IsolationException("feedback isolation interrupted");
                }
            }
            confirmed.remove(id);
        }
        return new LeaseImpl(id);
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
                if (active.isEmpty()) {
                    restoreHost = host;
                }
            }
            if (restoreHost != null) {
                restoreHost.requestRestore(id);
            }
        }
    }
}
