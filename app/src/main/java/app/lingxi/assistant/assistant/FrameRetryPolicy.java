package app.lingxi.assistant.assistant;

/** Shared capture budget for prepare and the final before-upload validation. */
final class FrameRetryPolicy {
    static final int MAX_ATTEMPTS = 4;
    private static final long[] BACKOFF_MS = {120L, 250L, 500L};
    private int attempts;

    boolean tryCapture() {
        if (attempts >= MAX_ATTEMPTS) return false;
        attempts++;
        return true;
    }

    int attempts() { return attempts; }
    long backoffMs() { return BACKOFF_MS[Math.max(0, Math.min(attempts - 1, 2))]; }
}
