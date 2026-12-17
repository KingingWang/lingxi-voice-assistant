package app.lingxi.assistant.assistant;

import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.screen.FrameCaptureException;
import app.lingxi.assistant.screen.ScreenSafety;

/** One generation's single-use ASR preview. All captures share one serial executor. */
final class FrameSlot<T> {
    interface Capture<T> {
        T get(long timeoutMs);
    }

    private final Executor executor;
    private final BooleanSupplier active;
    private final Capture<T> capture;
    private final BooleanSupplier fresh;
    private final Runnable clear;
    private FutureTask<Void> pending;
    private long attempt;
    private T frame;
    private boolean closed;

    FrameSlot(Executor executor, BooleanSupplier active, Supplier<T> capture,
              BooleanSupplier fresh, Runnable clear) {
        this(executor, active, timeout -> capture.get(), fresh, clear);
    }

    FrameSlot(Executor executor, BooleanSupplier active, Capture<T> capture,
              BooleanSupplier fresh, Runnable clear) {
        this.executor = executor;
        this.active = active;
        this.capture = capture;
        this.fresh = fresh;
        this.clear = clear;
    }

    synchronized void start() {
        start(Long.MAX_VALUE);
    }

    private synchronized void start(long timeoutMs) {
        checkOwner();
        if (pending != null) return;
        long ticket = ++attempt;
        pending = new FutureTask<>(() -> {
            checkOwner();
            clear.run();
            T result = capture.get(timeoutMs);
            synchronized (FrameSlot.this) {
                if (closed || ticket != attempt || !active.getAsBoolean()) {
                    clear.run();
                    return null;
                }
                frame = result;
            }
            return null;
        });
        executor.execute(pending);
    }

    T take(long timeoutMs) {
        long endNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        boolean preview;
        synchronized (this) {
            preview = pending != null;
        }
        if (preview) {
            await(endNs, true);
            if (hasFrame() && fresh.getAsBoolean()) return consume();
            discard();
        }
        start(timeoutMs);
        await(endNs, false);
        return consume();
    }

    private void await(long endNs, boolean speculative) {
        FutureTask<Void> future;
        synchronized (this) {
            checkOwner();
            future = pending;
        }
        try {
            future.get(Math.max(0, endNs - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelToken.CancelledException();
        } catch (CancellationException e) {
            throw new CancelToken.CancelledException();
        } catch (TimeoutException e) {
            discard();
            if (speculative) {
                // An ASR preview is optional. Its timeout must not consume the requested
                // frame's active capture path; take() will start one fresh capture below.
                return;
            }
            throw FrameCaptureException.of(FrameCaptureException.Reason.CAPTURE_TIMEOUT,
                    "screen capture timed out");
        } catch (ExecutionException e) {
            checkOwner();
            if (e.getCause() instanceof Error) throw (Error) e.getCause();
            if (e.getCause() instanceof CancelToken.CancelledException
                    || e.getCause() instanceof SecurityException
                    || e.getCause() instanceof ScreenSafety.ScreenSafetyException) {
                throw (RuntimeException) e.getCause();
            }
            if (e.getCause() instanceof FrameCaptureException) {
                FrameCaptureException failure = (FrameCaptureException) e.getCause();
                // The optional ASR preview uses a different, shorter budget. Its deadline
                // must not poison the first real capture after the command budget starts.
                boolean expiredPreview = speculative
                        && failure.getReason() == FrameCaptureException.Reason.DEADLINE_REACHED;
                if (!failure.isRetryable() && !expiredPreview) throw failure;
            }
            if (!speculative && e.getCause() instanceof RuntimeException) {
                // Only a failed ASR preview is optional. A requested frame must preserve
                // revocation, sensitive-page and transition failures for the safety layer.
                throw (RuntimeException) e.getCause();
            }
            // A failed speculative capture may be retried once when text arrives.
        }
    }

    private synchronized boolean hasFrame() {
        checkOwner();
        return frame != null;
    }

    private synchronized T consume() {
        checkOwner();
        T result = frame;
        frame = null;
        pending = null;
        if (result == null) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.EMPTY_IMAGE,
                    "screen capture returned no frame");
        }
        return result;
    }

    private synchronized void checkOwner() {
        if (!active.getAsBoolean()) throw new CancelToken.CancelledException();
        if (closed) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.CLOSED,
                    "capture stopped");
        }
    }

    private synchronized void discard() {
        attempt++;
        if (pending != null) pending.cancel(true);
        frame = null;
        pending = null;
        clear.run();
    }

    /** Invalidates even a completed ASR preview while keeping later captures available. */
    void invalidate() {
        discard();
    }

    synchronized void close() {
        closed = true;
        discard();
    }
}
