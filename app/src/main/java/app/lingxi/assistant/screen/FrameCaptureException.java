package app.lingxi.assistant.screen;

/**
 * Typed frame-pipeline failure.
 *
 * <p>The retry policy must distinguish a transient capture race from permission, safety,
 * accessibility and deadline failures without parsing localized exception messages.
 */
public final class FrameCaptureException extends IllegalStateException {
    public enum Reason {
        RECOGNIZER_ACTIVE(true),
        WINDOW_NOT_READY(true),
        WINDOW_CHANGED(true),
        NODES_UNAVAILABLE(true),
        BRIDGE_BUSY(true),
        CAPTURE_TIMEOUT(true),
        EMPTY_IMAGE(true),
        DECODE_FAILED(true),
        ENCODE_FAILED(true),
        ACCESSIBILITY_DISABLED(false),
        BRIDGE_UNAVAILABLE(false),
        ISOLATION_FAILED(false),
        DEADLINE_REACHED(false),
        CLOSED(false),
        UNKNOWN(false);

        private final boolean retryable;

        Reason(boolean retryable) {
            this.retryable = retryable;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }

    private final Reason reason;

    private FrameCaptureException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public static FrameCaptureException of(Reason reason, String message) {
        return new FrameCaptureException(reason, message, null);
    }

    public static FrameCaptureException of(Reason reason, String message, Throwable cause) {
        return new FrameCaptureException(reason, message, cause);
    }

    public Reason getReason() {
        return reason;
    }

    public boolean isRetryable() {
        return reason.isRetryable();
    }
}
