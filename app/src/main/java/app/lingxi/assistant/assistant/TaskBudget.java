package app.lingxi.assistant.assistant;

final class TaskBudget {
    static final long DURATION_MS = 20_000L;
    static final long VIDEO_DURATION_MS = 40_000L;
    static final int MAX_SCREEN_ACTIONS = 5;
    static final int MAX_MCP_CALLS = 3;

    private final long startedAtMs;
    private volatile long durationMs = DURATION_MS;
    private int screenActions;
    private int mcpCalls;

    TaskBudget(long startedAtMs) {
        this.startedAtMs = startedAtMs;
    }

    long remainingMs(long nowMs) {
        return Math.max(0L, startedAtMs + durationMs - nowMs);
    }

    void extendForVideo() {
        durationMs = VIDEO_DURATION_MS;
    }

    boolean tryScreenAction(long nowMs) {
        if (remainingMs(nowMs) <= 0L || screenActions >= MAX_SCREEN_ACTIONS) return false;
        screenActions++;
        return true;
    }

    boolean tryMcpCall(long nowMs) {
        if (remainingMs(nowMs) <= 0L || mcpCalls >= MAX_MCP_CALLS) return false;
        mcpCalls++;
        return true;
    }
}
