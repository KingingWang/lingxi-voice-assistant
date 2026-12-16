package app.lingxi.assistant.assistant;

import org.junit.Test;

import static org.junit.Assert.*;

public final class LoopGuardTest {
    @Test public void abacIsNotAbabAndANewMilestoneCanBreakTheOldPattern() {
        TaskNotebook notebook = new TaskNotebook(1L);
        for (String page : new String[]{"A", "B", "A", "C"}) notebook.recordPage(page);
        assertFalse(notebook.isAbabTrap());
        notebook = new TaskNotebook(1L);
        for (String page : new String[]{"A", "B", "A", "B"}) notebook.recordPage(page);
        assertTrue(notebook.isAbabTrap());
        notebook.recordMilestone("new-detail");
        assertFalse(notebook.isAbabTrap());
    }

    @Test public void logicalTargetDoesNotDependOnNodeOrToolCallIds() {
        TaskNotebook notebook = new TaskNotebook(1L);
        String key = TaskNotebook.actionKey("page", "stable-title", "TAP_RESULT");
        assertTrue(notebook.recordAction("page", "stable-title", "TAP_RESULT", "detail"));
        assertTrue(new LoopGuard(notebook).shouldBlockRepeat(key));
        assertTrue(notebook.hasActionType("TAP_RESULT"));
    }
}
