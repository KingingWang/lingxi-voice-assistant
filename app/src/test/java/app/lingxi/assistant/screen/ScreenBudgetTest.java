package app.lingxi.assistant.screen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ScreenBudgetTest {
    @Test public void allowsAtMostFiveActions() {
        ScreenBudget budget = new ScreenBudget(1_000L);
        for (int i = 0; i < ScreenBudget.MAX_ACTIONS; i++) {
            assertTrue(budget.tryAction(2_000L));
        }
        assertFalse(budget.tryAction(2_000L));
        assertEquals(5, budget.usedActions());
    }

    @Test public void expiresAfterTwentySeconds() {
        ScreenBudget budget = new ScreenBudget(1_000L);
        assertTrue(budget.tryAction(20_999L));
        assertFalse(budget.tryAction(21_000L));
    }

    @Test public void remainingTimeNeverNegative() {
        ScreenBudget budget = new ScreenBudget(1_000L);
        assertEquals(0L, budget.remainingMs(99_000L));
    }

    @Test public void videoFlowUsesFortySecondsWithoutExtraActions() {
        ScreenBudget budget = new ScreenBudget(1_000L);
        budget.extendForVideo();
        assertTrue(budget.tryAction(21_000L));
        assertTrue(budget.tryAction(40_999L));
        assertFalse(budget.tryAction(41_000L));
        assertEquals(2, budget.usedActions());
    }
}
