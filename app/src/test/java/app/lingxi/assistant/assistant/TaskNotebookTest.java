package app.lingxi.assistant.assistant;

import org.junit.Test;

import app.lingxi.assistant.screen.ChangeKind;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class TaskNotebookTest {
    @Test public void duplicateLogicalTargetsAreBlockedBeforeSpendingBudget() {
        TaskNotebook notebook = new TaskNotebook(1L);
        assertEquals(TaskNotebook.Gate.ALLOW, notebook.beforeAction("page-a", "result:西游记", "TAP_RESULT"));
        assertTrue(notebook.recordAction("page-a", "result:西游记", "TAP_RESULT", "page-b"));
        assertFalse(notebook.recordAction("page-b", "result:西游记", "TAP_RESULT", "page-b"));
        assertEquals(TaskNotebook.Gate.REVIEW_ONLY,
                notebook.beforeAction("page-b", "result:西游记", "TAP_RESULT"));
        assertEquals(TaskNotebook.Gate.ALLOW,
                notebook.beforeAction("page-b", "preview:西游记", "TAP_PREVIEW"));
    }

    @Test public void ababOscillationWithoutMilestonesEntersReviewOnly() {
        TaskNotebook notebook = new TaskNotebook(1L);
        notebook.recordPage("p1");
        notebook.recordPage("p2");
        notebook.recordPage("p1");
        notebook.recordPage("p2");
        assertTrue(notebook.isAbabTrap());
        assertEquals(TaskNotebook.Gate.REVIEW_ONLY,
                notebook.beforeAction("p1", "another-target", "TAP_RESULT"));
        notebook.recordMilestone(VideoSkill.MILESTONE_MATCHED);
        assertFalse(notebook.isAbabTrap());
    }

    @Test public void twoNoProgressStepsStopFurtherAutomaticActions() {
        TaskNotebook notebook = new TaskNotebook(1L);
        notebook.recordChange(ChangeKind.NO_CHANGE);
        assertFalse(notebook.hasConsecutiveNoProgress());
        notebook.recordChange(ChangeKind.NO_CHANGE);
        assertTrue(notebook.hasConsecutiveNoProgress());
        assertEquals(TaskNotebook.Gate.REVIEW_ONLY,
                notebook.beforeAction("page", "target", "TAP_RESULT"));
        notebook.recordMilestone(VideoSkill.MILESTONE_DETAIL);
        assertFalse(notebook.hasConsecutiveNoProgress());
    }

    @Test public void oneStepSettlesAtMostOnceAndDedupSurvivesLongTasks() {
        TaskNotebook notebook = new TaskNotebook(1L);
        int step = notebook.nextStepId();
        assertTrue(notebook.settleStep(step));
        assertFalse(notebook.settleStep(step));
        for (int i = 0; i < 20; i++) {
            String target = "target-" + i;
            assertTrue(notebook.recordAction("page-" + i, target, "TAP_RESULT", "next-" + i));
        }
        // Diagnostic windows may be bounded, but task-lifetime duplicate-side-effect keys
        // must never roll off merely because an old action has left the recent window.
        assertTrue(notebook.hasSubmitted(TaskNotebook.actionKey("page-0", "target-0", "TAP_RESULT")));
        assertTrue(notebook.hasSubmitted(TaskNotebook.actionKey("page-19", "target-19", "TAP_RESULT")));
        assertEquals(TaskNotebook.Gate.REVIEW_ONLY,
                notebook.beforeAction("page-0", "target-0", "TAP_RESULT"));
    }

    @Test public void blankPageOrTargetNeverAuthorizesAnAction() {
        TaskNotebook notebook = new TaskNotebook(1L);
        assertEquals(TaskNotebook.Gate.STOP, notebook.beforeAction("", "x", "TAP_RESULT"));
        assertEquals(TaskNotebook.Gate.STOP, notebook.beforeAction("x", "", "TAP_RESULT"));
        assertEquals(TaskNotebook.Gate.STOP, notebook.beforeAction("x", "target", ""));
        assertFalse(notebook.recordAction("", "x", "TAP_RESULT", "next"));
    }

    @Test public void resultTapAndSearchRemainBlockedWhenNodeIdsChange() {
        TaskNotebook notebook = new TaskNotebook(1L);
        notebook.recordAction("page", "result:西游记", "TAP_RESULT", "detail");
        assertTrue(notebook.hasActionType("TAP_RESULT"));
        assertFalse(notebook.hasActionType("TAP_PREVIEW"));
    }

    @Test public void ordinaryTargetMayBeUsedAgainAfterAVerifiedPageTransition() {
        TaskNotebook notebook = new TaskNotebook(1L);
        assertTrue(notebook.recordAction("page-a", "confirm", "screen_tap", "page-b"));
        assertEquals(TaskNotebook.Gate.ALLOW,
                notebook.beforeAction("page-b", "confirm", "screen_tap"));
        assertTrue(notebook.recordAction("page-a", "title", "TAP_RESULT", "page-b"));
        assertEquals(TaskNotebook.Gate.REVIEW_ONLY,
                notebook.beforeAction("page-b", "title", "TAP_RESULT"));
    }
}
