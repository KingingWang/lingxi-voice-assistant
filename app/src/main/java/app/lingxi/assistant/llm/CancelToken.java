package app.lingxi.assistant.llm;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Cooperative cancellation handle shared by one wake task.
 *
 * <p>Every blocking step checks {@link #isCancelled()} and every side effect checks the token
 * immediately before acting, so a new wake word always supersedes an older task even when an
 * old HTTP response arrives late.
 */
public final class CancelToken {
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicReference<Runnable> abortAction = new AtomicReference<>();

    /** Registers a callback that forcibly closes the in-flight network stream. */
    public void onAbort(Runnable action) {
        abortAction.set(action);
        if (cancelled.get()) {
            runAbort();
        }
    }

    public void clearAbort() {
        abortAction.compareAndSet(abortAction.get(), null);
    }

    public void cancel() {
        cancelled.set(true);
        runAbort();
    }

    private void runAbort() {
        Runnable action = abortAction.getAndSet(null);
        if (action != null) {
            try {
                action.run();
            } catch (RuntimeException ignored) {
                // The cooperative isCancelled() flag still stops every caller.
            }
        }
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void check() {
        if (cancelled.get()) {
            throw new CancelledException();
        }
    }

    public static final class CancelledException extends RuntimeException {
        public CancelledException() {
            super("task cancelled", null, false, false);
        }
    }
}
