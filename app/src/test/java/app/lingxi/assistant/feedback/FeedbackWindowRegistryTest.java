package app.lingxi.assistant.feedback;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

public final class FeedbackWindowRegistryTest {
    private static final String PACKAGE = "app.lingxi.assistant";

    @After public void clear() {
        FeedbackWindowRegistry.clear();
    }

    @Test public void onlyConfirmedPackageAndWindowPairsAreIgnored() {
        FeedbackWindowRegistry.register(PACKAGE, 9, 100L);
        assertTrue(FeedbackWindowRegistry.isFeedbackEvent(PACKAGE, 9, 100L));
        assertFalse(FeedbackWindowRegistry.isFeedbackEvent("com.example.tv", 9, 100L));
        assertFalse(FeedbackWindowRegistry.isFeedbackEvent(PACKAGE, 10, 100L));
    }

    @Test public void lateRemovalEventsAreBrieflyRetiredAndThenExpire() {
        FeedbackWindowRegistry.register(PACKAGE, 9, 100L);
        FeedbackWindowRegistry.unregister(9, 200L);
        assertTrue(FeedbackWindowRegistry.isFeedbackEvent(PACKAGE, 9, 900L));
        assertFalse(FeedbackWindowRegistry.isFeedbackEvent(PACKAGE, 9, 1_000L));
        assertFalse(FeedbackWindowRegistry.isFeedbackEvent(PACKAGE, 9, 1_001L));
    }

    @Test public void registeringAReusedIdReplacesTheOldOwner() {
        FeedbackWindowRegistry.register(PACKAGE, 9, 100L);
        FeedbackWindowRegistry.register("com.example.other", 9, 200L);
        assertFalse(FeedbackWindowRegistry.isFeedbackEvent(PACKAGE, 9, 200L));
        assertTrue(FeedbackWindowRegistry.isFeedbackEvent("com.example.other", 9, 200L));
    }
}
