package app.lingxi.assistant.screen;

/**
 * Maps 0-999 normalized model coordinates to physical display pixels.
 *
 * <p>Screenshots sent to the model may be downscaled, but the model never reasons in compressed
 * pixels. It always emits normalized coordinates, which are converted here using the real
 * display size captured alongside the screenshot.
 */
public final class NormalizedCoordinates {
    public static final int MAX = 999;

    private NormalizedCoordinates() {
    }

    public static int toPixel(double normalized, int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("invalid size " + size);
        }
        double clamped = Math.max(0.0, Math.min(MAX, normalized));
        return (int) Math.round(clamped * (size - 1) / MAX);
    }

    public static double toNormalized(int pixel, int size) {
        if (size <= 0) {
            throw new IllegalArgumentException("invalid size " + size);
        }
        int clamped = Math.max(0, Math.min(size - 1, pixel));
        return (double) clamped * MAX / (size - 1);
    }

    /** Rejects NaN, infinite, and far-out-of-range values instead of clamping bad input. */
    public static boolean isValid(double normalized) {
        return !Double.isNaN(normalized) && !Double.isInfinite(normalized)
                && normalized >= -0.5 && normalized <= MAX + 0.5;
    }
}
