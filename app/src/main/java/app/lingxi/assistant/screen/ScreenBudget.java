package app.lingxi.assistant.screen;

/** One non-extensible 60-second execution window; action counts are diagnostics only. */
public final class ScreenBudget {
    public static final long DURATION_MS = 60_000L;

    private final long deadlineMs;
    private int actions;

    public ScreenBudget(long startedAtMs) {
        deadlineMs = startedAtMs + DURATION_MS;
    }

    public long remainingMs(long nowMs) {
        return Math.max(0L, deadlineMs - nowMs);
    }

    public synchronized boolean tryAction(long nowMs) {
        if (remainingMs(nowMs) <= 0L) return false;
        actions++;
        return true;
    }

    public synchronized int usedActions() {
        return actions;
    }
}
