package app.lingxi.assistant.screen;

/**
 * Pure decision helpers for the short screen loop: screenshot reuse and repeat-tap limits.
 *
 * <p>Kept Android-free so unit tests can lock the behavior that keeps an elderly user's task
 * inside the 20 second budget: native {@code screencap} costs about 1.2s on the target box,
 * and a model that keeps tapping an unchanged target must be stopped, not retried.
 */
public final class ScreenPulse {
    /** A capture younger than this is reused instead of paying another ~1.2s native capture. */
    public static final long SCREENSHOT_REUSE_WINDOW_MS = 700L;
    /** Two taps within this distance (0-999 normalized) are treated as the same target. */
    private static final double SAME_TARGET_TOLERANCE = 2.0;

    private ScreenPulse() {
    }

    /** Whether two normalized points refer to the same on-screen target. */
    public static boolean sameTarget(double firstX, double firstY,
                                     double secondX, double secondY) {
        return Math.abs(firstX - secondX) <= SAME_TARGET_TOLERANCE
                && Math.abs(firstY - secondY) <= SAME_TARGET_TOLERANCE;
    }

    /**
     * Whether a captured frame may still drive actions: node ids and normalized coordinates
     * are only valid while the live window is the same package that produced the frame.
     * An empty or unknown package always fails closed.
     */
    public static boolean isFrameUsable(String observedPackage, String currentPackage) {
        return observedPackage != null && !observedPackage.isEmpty()
                && observedPackage.equals(currentPackage);
    }

    /** Per-task guard that stops a model from tapping an unchanged target again and again. */
    public static final class RepeatTapGuard {
        private boolean hasLast;
        private double lastX;
        private double lastY;
        private int repeats;

        /** Clears the tap history; every new wake starts with a fresh guard. */
        public void reset() {
            hasLast = false;
            repeats = 0;
        }

        /**
         * Records a tap attempt. The first tap and one retry on the same target are allowed;
         * the third is rejected so the remaining budget goes to a different approach or to an
         * honest final answer.
         *
         * @return {@code true} when this tap may proceed
         */
        public boolean allow(double normalizedX, double normalizedY) {
            if (hasLast && sameTarget(lastX, lastY, normalizedX, normalizedY)) {
                repeats++;
                return repeats < 2;
            }
            hasLast = true;
            lastX = normalizedX;
            lastY = normalizedY;
            repeats = 0;
            return true;
        }
    }
}
