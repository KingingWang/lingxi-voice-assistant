package app.lingxi.assistant.assistant;

import app.lingxi.assistant.screen.ScreenBudget;

final class TaskBudget {
    static final long DURATION_MS = ScreenBudget.DURATION_MS;
    static final long VIDEO_DURATION_MS = ScreenBudget.VIDEO_DURATION_MS;
    static final int MAX_SCREEN_ACTIONS = ScreenBudget.MAX_ACTIONS;
    static final int MAX_MCP_CALLS = 3;

    private final ScreenBudget screen;
    private int mcpCalls;

    TaskBudget(long startedAtMs) {
        screen = new ScreenBudget(startedAtMs);
    }

    long remainingMs(long nowMs) {
        return screen.remainingMs(nowMs);
    }

    void extendForVideo() {
        screen.extendForVideo();
    }

    boolean tryScreenAction(long nowMs) {
        return screen.tryAction(nowMs);
    }

    int usedActions() {
        return screen.usedActions();
    }

    boolean tryMcpCall(long nowMs) {
        if (remainingMs(nowMs) <= 0L || mcpCalls >= MAX_MCP_CALLS) return false;
        mcpCalls++;
        return true;
    }
}
