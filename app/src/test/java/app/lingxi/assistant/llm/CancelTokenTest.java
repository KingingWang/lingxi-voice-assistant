package app.lingxi.assistant.llm;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class CancelTokenTest {
    @Test
    public void cancelMakesCheckThrow() {
        CancelToken token = new CancelToken();
        assertFalse(token.isCancelled());
        token.check();
        token.cancel();
        assertTrue(token.isCancelled());
        try {
            token.check();
            fail("expected cancellation");
        } catch (CancelToken.CancelledException expected) {
            assertFalse(expected.getMessage().contains("password"));
        }
    }
}
