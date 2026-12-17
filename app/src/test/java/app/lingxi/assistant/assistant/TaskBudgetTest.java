package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TaskBudgetTest {
    @Test public void allowsUnlimitedScreenAndMcpCallsInsideOneWindow() {
        TaskBudget budget = new TaskBudget(1_000L);
        for (int i = 0; i < 50; i++) assertTrue(budget.tryScreenAction(2_000L));
        for (int i = 0; i < 50; i++) assertTrue(budget.tryMcpCall(2_000L));
        assertEquals(50, budget.usedActions());
    }

    @Test public void deadlineIsSixtySecondsAndCannotBeExtended() {
        TaskBudget budget = new TaskBudget(1_000L);
        assertEquals(60_000L, budget.remainingMs(1_000L));
        assertEquals(1L, budget.remainingMs(60_999L));
        assertEquals(0L, budget.remainingMs(61_000L));
        assertFalse(budget.tryScreenAction(61_000L));
        assertFalse(budget.tryMcpCall(61_000L));
        assertEquals(71_000L, budget.finalDeadlineMs());
    }
}
