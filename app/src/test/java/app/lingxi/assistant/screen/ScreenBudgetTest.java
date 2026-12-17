package app.lingxi.assistant.screen;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ScreenBudgetTest {
    @Test public void allowsUnlimitedActionsInsideSixtySeconds() {
        ScreenBudget budget = new ScreenBudget(1_000L);
        for (int i = 0; i < 20; i++) assertTrue(budget.tryAction(2_000L));
        assertEquals(20, budget.usedActions());
    }

    @Test public void expiresAtTheNonExtendableDeadline() {
        ScreenBudget budget = new ScreenBudget(1_000L);
        assertTrue(budget.tryAction(60_999L));
        assertFalse(budget.tryAction(61_000L));
        assertEquals(0L, budget.remainingMs(99_000L));
    }
}
