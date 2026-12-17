package app.lingxi.assistant.assistant;

import app.lingxi.assistant.screen.ScreenBudget;

final class TaskBudget {
    static final long DURATION_MS = ScreenBudget.DURATION_MS;
    static final long FINALIZATION_MS = 10_000L;

    private final ScreenBudget screen;
    private final long startedAtMs;

    TaskBudget(long startedAtMs) {
        this.startedAtMs = startedAtMs;
        screen = new ScreenBudget(startedAtMs);
    }

    long remainingMs(long nowMs) {
        return screen.remainingMs(nowMs);
    }

    long deadlineMs() {
        return startedAtMs + DURATION_MS;
    }

    long startedAtMs() {
        return startedAtMs;
    }

    long finalDeadlineMs() {
        return deadlineMs() + FINALIZATION_MS;
    }

    boolean tryScreenAction(long nowMs) { return screen.tryAction(nowMs); }

    int usedActions() {
        return screen.usedActions();
    }

    boolean tryMcpCall(long nowMs) {
        return remainingMs(nowMs) > 0L;
    }
}
