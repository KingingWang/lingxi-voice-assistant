package app.lingxi.assistant.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TaskBudgetTest {
    @Test public void enforcesFiveScreenActions() {
        TaskBudget budget = new TaskBudget(1_000L);
        for (int i = 0; i < 5; i++) assertTrue(budget.tryScreenAction(2_000L));
        assertFalse(budget.tryScreenAction(2_000L));
    }

    @Test public void enforcesWallClockAndMcpLimit() {
        TaskBudget budget = new TaskBudget(1_000L);
        assertEquals(20_000L, budget.remainingMs(1_000L));
        assertEquals(0L, budget.remainingMs(21_001L));
        assertFalse(budget.tryScreenAction(21_001L));
        for (int i = 0; i < 3; i++) assertTrue(budget.tryMcpCall(2_000L));
        assertFalse(budget.tryMcpCall(2_000L));
    }

    @Test public void onlyVideoFlowExtendsDeadlineToFortySeconds() {
        TaskBudget budget = new TaskBudget(1_000L);
        budget.extendForVideo();
        assertEquals(30_000L, budget.remainingMs(11_000L));
        assertEquals(19_999L, budget.remainingMs(21_001L));
        assertEquals(0L, budget.remainingMs(41_001L));
        for (int i = 0; i < 5; i++) assertTrue(budget.tryScreenAction(2_000L));
        assertFalse("video extension must not add screen actions", budget.tryScreenAction(2_000L));
    }
}
