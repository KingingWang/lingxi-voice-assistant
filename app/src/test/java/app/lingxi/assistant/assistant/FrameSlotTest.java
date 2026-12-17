package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.screen.FrameCaptureException;

import static org.junit.Assert.*;

public class FrameSlotTest {
    @Test public void requestedCaptureUsesTheSameDeadlineAsTheOuterTake() {
        AtomicLong receivedBudget = new AtomicLong();
        FrameSlot<String> slot = new FrameSlot<>(Runnable::run, () -> true,
                budget -> {
                    receivedBudget.set(budget);
                    return "frame";
                }, () -> true, () -> { });

        assertEquals("frame", slot.take(2_345L));
        assertEquals(2_345L, receivedBudget.get());
    }

    @Test public void asrPreviewIsSingleUseAndAlwaysClearedBeforeAnotherCapture() {
        List<String> events = new ArrayList<>();
        FrameSlot<String> slot = new FrameSlot<>(Runnable::run, () -> true,
                () -> { events.add("capture"); return "frame"; },
                () -> true, () -> events.add("clear"));
        slot.start();
        slot.start();
        assertEquals("frame", slot.take(100));
        assertEquals("[clear, capture]", events.toString());
        assertEquals("frame", slot.take(100));
        assertEquals("[clear, capture, clear, capture]", events.toString());
    }

    @Test public void expiredOrChangedWindowDiscardsTheAsrPreview() {
        AtomicInteger captures = new AtomicInteger();
        FrameSlot<Integer> slot = new FrameSlot<>(Runnable::run, () -> true,
                captures::incrementAndGet, () -> false, () -> { });
        slot.start();
        assertEquals(2, slot.take(100).intValue());
    }

    @Test public void explicitInvalidationCannotReuseACompletedPrefetchedFrame() {
        AtomicInteger captures = new AtomicInteger();
        AtomicInteger clears = new AtomicInteger();
        FrameSlot<Integer> slot = new FrameSlot<>(Runnable::run, () -> true,
                captures::incrementAndGet, () -> true, clears::incrementAndGet);
        slot.start();
        slot.invalidate();

        assertEquals(2, slot.take(100).intValue());
        assertEquals(2, captures.get());
        assertEquals(3, clears.get());
    }

    @Test public void failedPreviewRetriesOnceWhenTextArrives() {
        AtomicInteger captures = new AtomicInteger();
        FrameSlot<Integer> slot = new FrameSlot<>(Runnable::run, () -> true, () -> {
            if (captures.incrementAndGet() == 1) throw new IllegalStateException();
            return 2;
        }, () -> true, () -> { });
        slot.start();
        assertEquals(2, slot.take(100).intValue());
    }

    @Test public void deadlineFailedPreviewRetriesWithFreshTaskBudget() {
        AtomicInteger captures = new AtomicInteger();
        FrameSlot<Integer> slot = new FrameSlot<>(Runnable::run, () -> true, () -> {
            if (captures.incrementAndGet() == 1) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.DEADLINE_REACHED,
                        "preview budget is not the task budget");
            }
            return 2;
        }, () -> true, () -> { });

        slot.start();
        assertEquals(2, slot.take(100).intValue());
        assertEquals(2, captures.get());
    }

    @Test public void nonDeadlinePreviewFailureStillFailsClosed() {
        AtomicInteger captures = new AtomicInteger();
        FrameSlot<Integer> slot = new FrameSlot<>(Runnable::run, () -> true, () -> {
            captures.incrementAndGet();
            throw FrameCaptureException.of(FrameCaptureException.Reason.ACCESSIBILITY_DISABLED,
                    "accessibility revoked");
        }, () -> true, () -> { });

        slot.start();
        FrameCaptureException failure = assertThrows(FrameCaptureException.class,
                () -> slot.take(100));
        assertEquals(FrameCaptureException.Reason.ACCESSIBILITY_DISABLED, failure.getReason());
        assertEquals(1, captures.get());
    }

    @Test public void securityFailureDuringPreviewIsNeverRetried() {
        AtomicInteger captures = new AtomicInteger();
        FrameSlot<Integer> slot = new FrameSlot<>(Runnable::run, () -> true, () -> {
            captures.incrementAndGet();
            throw new SecurityException("revoked");
        }, () -> true, () -> { });

        slot.start();
        assertThrows(SecurityException.class, () -> slot.take(100));
        assertEquals(1, captures.get());
    }

    @Test public void directCaptureFailureIsNotMisreportedAsAnEmptyFrame() {
        FrameSlot<Integer> slot = new FrameSlot<>(Runnable::run, () -> true, () -> {
            throw new SecurityException("revoked");
        }, () -> true, () -> { });

        assertThrows(SecurityException.class, () -> slot.take(100));
    }

    @Test public void newerGenerationRejectsEvenAnAlreadyCompletedFrame() {
        TaskGate gate = new TaskGate();
        long generation = gate.begin();
        FrameSlot<String> previous = new FrameSlot<>(Runnable::run, () -> gate.isActive(generation),
                () -> "previous", () -> true, () -> { });
        previous.start();
        gate.begin();
        assertThrows(CancelToken.CancelledException.class, () -> previous.take(100));
        previous.close();
    }

    @Test public void cancellationDiscardsEvenALateCaptureAndDoesNotBlockTheNextWake() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        try {
            FrameSlot<String> previous = new FrameSlot<>(executor, () -> true, () -> {
                entered.countDown();
                try {
                    interrupted.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException expected) {
                    interrupted.countDown();
                }
                return "previous";
            }, () -> true, () -> { });
            previous.start();
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            previous.close();
            assertTrue(interrupted.await(2, TimeUnit.SECONDS));
            assertThrows(IllegalStateException.class, () -> previous.take(100));
            FrameSlot<String> next = new FrameSlot<>(executor, () -> true, () -> "new",
                    () -> true, () -> { });
            assertEquals("new", next.take(2000));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test public void timedOutFrameCannotLeakIntoTheNextRequest() {
        List<Runnable> queue = new ArrayList<>();
        AtomicInteger captures = new AtomicInteger();
        FrameSlot<Integer> slot = new FrameSlot<>(queue::add, () -> true,
                captures::incrementAndGet, () -> true, () -> { });
        slot.start();
        FrameCaptureException timeout = assertThrows(FrameCaptureException.class,
                () -> slot.take(0));
        assertEquals(FrameCaptureException.Reason.CAPTURE_TIMEOUT, timeout.getReason());
        slot.start();
        // take(0) may have started and then cancelled its own zero-budget fallback in
        // addition to the speculative preview. Drain every queued generation; only the
        // newest live ticket may publish a frame.
        for (Runnable queued : new ArrayList<>(queue)) queued.run();
        assertEquals(1, slot.take(100).intValue());
        assertEquals(1, captures.get());
    }
}
