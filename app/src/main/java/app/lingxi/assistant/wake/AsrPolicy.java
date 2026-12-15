package app.lingxi.assistant.wake;

/**
 * Pure decision rules for one voice-capture session: deadlines and retry limits.
 *
 * <p>The vendor recognition service may never call back (crash, mute, stuck binder), so the
 * application owns an independent session deadline instead of waiting forever. Retryable
 * transport errors get at most one controlled retry; "user said nothing" outcomes are not
 * retried because they already end the session with honest feedback.
 *
 * <p>Kept free of Android runtime calls so unit tests can lock the behavior. Error-code values
 * mirror {@code android.speech.SpeechRecognizer} constants (compile-time inlined ints).
 */
final class AsrPolicy {
    static final int ERROR_NETWORK_TIMEOUT = 1;
    static final int ERROR_NETWORK = 2;
    static final int ERROR_AUDIO = 3;
    static final int ERROR_SERVER = 4;
    static final int ERROR_SPEECH_TIMEOUT = 6;
    static final int ERROR_NO_MATCH = 7;
    static final int ERROR_RECOGNIZER_BUSY = 8;

    /** One controlled retry per wake generation; never an open retry loop. */
    static final int MAX_RETRIES = 1;

    /**
     * Hard cap for a single recognition session, independent of the 20s/40s task budget that
     * only starts after final text arrives.
     */
    static final long SESSION_TIMEOUT_MS = 15_000L;

    private AsrPolicy() { }

    static boolean isRetryable(int error) {
        return error == ERROR_RECOGNIZER_BUSY
                || error == ERROR_SERVER
                || error == ERROR_AUDIO
                || error == ERROR_NETWORK
                || error == ERROR_NETWORK_TIMEOUT;
    }

    static boolean shouldRetry(int error, int attemptsSoFar) {
        return attemptsSoFar < MAX_RETRIES && isRetryable(error);
    }
}
