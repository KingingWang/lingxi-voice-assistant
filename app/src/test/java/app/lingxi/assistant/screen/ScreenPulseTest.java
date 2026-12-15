package app.lingxi.assistant.screen;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ScreenPulseTest {
    @Test public void allowsFirstTapAndOneRetryThenRejectsThird() {
        ScreenPulse.RepeatTapGuard guard = new ScreenPulse.RepeatTapGuard();
        assertTrue(guard.allow(500, 300));
        assertTrue("one retry must stay available", guard.allow(501, 300));
        assertFalse("third tap on unchanged target must be rejected", guard.allow(500, 301));
    }

    @Test public void movingToAnotherTargetResetsRetryCount() {
        ScreenPulse.RepeatTapGuard guard = new ScreenPulse.RepeatTapGuard();
        assertTrue(guard.allow(500, 300));
        assertTrue(guard.allow(500, 300));
        assertTrue("a different target starts a fresh count", guard.allow(100, 800));
        assertTrue(guard.allow(101, 800));
        assertFalse(guard.allow(100, 801));
    }

    @Test public void resetClearsHistoryForNewTask() {
        ScreenPulse.RepeatTapGuard guard = new ScreenPulse.RepeatTapGuard();
        assertTrue(guard.allow(500, 300));
        assertTrue(guard.allow(500, 300));
        guard.reset();
        assertTrue("new wake must not inherit the old task's tap history", guard.allow(500, 300));
    }

    @Test public void sameTargetUsesSmallTolerance() {
        assertTrue(ScreenPulse.sameTarget(100, 200, 102, 198));
        assertFalse(ScreenPulse.sameTarget(100, 200, 110, 200));
    }

    @Test public void reuseWindowIsShortEnoughToStayWithinBudget() {
        assertTrue(ScreenPulse.SCREENSHOT_REUSE_WINDOW_MS >= 500L);
        assertTrue(ScreenPulse.SCREENSHOT_REUSE_WINDOW_MS <= 1_000L);
    }

    @Test public void frameBindingRequiresSameKnownWindow() {
        assertTrue(ScreenPulse.isFrameUsable("com.example.video", "com.example.video"));
        assertFalse(ScreenPulse.isFrameUsable("com.example.video", "com.android.settings"));
        assertFalse("unknown window must fail closed",
                ScreenPulse.isFrameUsable("com.example.video", ""));
        assertFalse(ScreenPulse.isFrameUsable("", "com.example.video"));
        assertFalse(ScreenPulse.isFrameUsable(null, "com.example.video"));
        assertFalse(ScreenPulse.isFrameUsable("com.example.video", null));
    }
}
