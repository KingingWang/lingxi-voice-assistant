package app.lingxi.assistant.screen;

/**
 * Per-task screen action budget: at most 5 actions within 20 seconds after ASR completes.
 *
 * <p>Video that has already started keeps playing normally; the budget only limits further
 * automated interactions, so an elderly user is never trapped in a long agent loop.
 */
public final class ScreenBudget {
    public static final long DURATION_MS = 20_000L;
    public static final long VIDEO_DURATION_MS = 40_000L;
    public static final int MAX_ACTIONS = 5;

    private final long startedAtMs;
    private volatile long durationMs = DURATION_MS;
    private int actions;

    public ScreenBudget(long startedAtMs) {
        this.startedAtMs = startedAtMs;
    }

    public long remainingMs(long nowMs) {
        return Math.max(0L, startedAtMs + durationMs - nowMs);
    }

    public void extendForVideo() {
        durationMs = VIDEO_DURATION_MS;
    }

    public synchronized boolean tryAction(long nowMs) {
        if (remainingMs(nowMs) <= 0L || actions >= MAX_ACTIONS) {
            return false;
        }
        actions++;
        return true;
    }

    public synchronized int usedActions() {
        return actions;
    }
}
