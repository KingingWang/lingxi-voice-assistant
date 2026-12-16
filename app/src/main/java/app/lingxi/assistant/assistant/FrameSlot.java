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

/** One generation's single-use ASR preview. All captures share one serial executor. */
final class FrameSlot<T> {
    private final Executor executor;
    private final BooleanSupplier active;
    private final Supplier<T> capture;
    private final BooleanSupplier fresh;
    private final Runnable clear;
    private FutureTask<Void> pending;
    private long attempt;
    private T frame;
    private boolean closed;

    FrameSlot(Executor executor, BooleanSupplier active, Supplier<T> capture,
              BooleanSupplier fresh, Runnable clear) {
        this.executor = executor;
        this.active = active;
        this.capture = capture;
        this.fresh = fresh;
        this.clear = clear;
    }

    synchronized void start() {
        checkOwner();
        if (pending != null) return;
        long ticket = ++attempt;
        pending = new FutureTask<>(() -> {
            checkOwner();
            clear.run();
            T result = capture.get();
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
        start();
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
            throw new IllegalStateException("screen deadline reached");
        } catch (ExecutionException e) {
            checkOwner();
            if (e.getCause() instanceof Error) throw (Error) e.getCause();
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
        if (result == null) throw new IllegalStateException("screen unavailable");
        return result;
    }

    private synchronized void checkOwner() {
        if (!active.getAsBoolean()) throw new CancelToken.CancelledException();
        if (closed) throw new IllegalStateException("capture stopped");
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
