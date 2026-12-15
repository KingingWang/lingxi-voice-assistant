package app.lingxi.assistant.wake;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class AsrPolicyTest {
    @Test public void transportErrorsAreRetryable() {
        assertTrue(AsrPolicy.isRetryable(AsrPolicy.ERROR_RECOGNIZER_BUSY));
        assertTrue(AsrPolicy.isRetryable(AsrPolicy.ERROR_SERVER));
        assertTrue(AsrPolicy.isRetryable(AsrPolicy.ERROR_AUDIO));
        assertTrue(AsrPolicy.isRetryable(AsrPolicy.ERROR_NETWORK));
        assertTrue(AsrPolicy.isRetryable(AsrPolicy.ERROR_NETWORK_TIMEOUT));
    }

    @Test public void silenceOutcomesAreNotRetryable() {
        assertFalse(AsrPolicy.isRetryable(AsrPolicy.ERROR_SPEECH_TIMEOUT));
        assertFalse(AsrPolicy.isRetryable(AsrPolicy.ERROR_NO_MATCH));
        assertFalse(AsrPolicy.isRetryable(android.speech.SpeechRecognizer.ERROR_CLIENT));
    }

    @Test public void allowsExactlyOneControlledRetry() {
        assertTrue(AsrPolicy.shouldRetry(AsrPolicy.ERROR_SERVER, 0));
        assertFalse(AsrPolicy.shouldRetry(AsrPolicy.ERROR_SERVER, 1));
        assertFalse(AsrPolicy.shouldRetry(AsrPolicy.ERROR_SERVER, 2));
        assertFalse(AsrPolicy.shouldRetry(AsrPolicy.ERROR_NO_MATCH, 0));
        assertEquals(1, AsrPolicy.MAX_RETRIES);
    }

    @Test public void sessionDeadlineIsIndependentOfTaskBudget() {
        // Must end before the shortest task budget (20s) so a stuck recognizer cannot leave
        // the user waiting past the point where the task itself would have expired.
        assertTrue(AsrPolicy.SESSION_TIMEOUT_MS > 0L);
        assertTrue(AsrPolicy.SESSION_TIMEOUT_MS < 20_000L);
    }
}
