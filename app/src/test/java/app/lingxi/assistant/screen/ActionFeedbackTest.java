package app.lingxi.assistant.screen;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;

public final class ActionFeedbackTest {
    private static ScreenFacts facts(String pkg, boolean complete, boolean focused,
                                     String progress, NodeIndex.Node... extra) {
        ArrayList<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(new NodeIndex.Node(4, "西游记 第01集 " + progress, "", true,
                focused, false, 0, 0, 200, 100));
        nodes.addAll(Arrays.asList(extra));
        return ScreenFacts.from(new NodeIndex(nodes, complete, false,
                new ArrayList<int[]>(), focused ? 0 : -1), pkg, 7, 1000, 600);
    }

    @Test public void focusPageContentAndLoadingAreDifferentOutcomes() {
        ScreenFacts before = facts("test.video", true, false, "12:30");
        ScreenFacts focused = facts("test.video", true, true, "45:10");
        assertEquals(ChangeKind.FOCUS_CHANGED, ActionFeedback.classify(
                ActionFeedback.ChangeType.TAP, before, focused));
        assertEquals(ChangeKind.NO_CHANGE, ActionFeedback.classify(
                ActionFeedback.ChangeType.TAP, before,
                facts("test.video", true, false, "50:10")));
        ScreenFacts loading = facts("test.video", true, false, "50:10",
                new NodeIndex.Node(8, "加载中", "", true, 0, 100, 100, 150));
        assertEquals(ChangeKind.LOADING, ActionFeedback.classify(
                ActionFeedback.ChangeType.TAP, before, loading));
    }

    @Test public void missingPartialOrUnexpectedWindowNeverProvesSuccess() {
        ScreenFacts before = facts("test.video", true, false, "12:30");
        assertEquals(ChangeKind.UNKNOWN, ActionFeedback.classify(
                ActionFeedback.ChangeType.TAP, before, null));
        assertEquals(ChangeKind.UNKNOWN, ActionFeedback.classify(
                ActionFeedback.ChangeType.TAP, null, before));
        assertEquals(ChangeKind.UNKNOWN, ActionFeedback.classify(
                ActionFeedback.ChangeType.TAP, before,
                facts("test.video", false, false, "12:30")));
        assertEquals(ChangeKind.MISMATCH, ActionFeedback.classify(
                ActionFeedback.ChangeType.TAP, before,
                facts("other.app", true, false, "12:30")));
    }

    @Test public void pureNodeIdReorderingDoesNotInventFocusOrContentProgress() {
        ScreenFacts before = facts("test.video", true, true, "12:30");
        ScreenFacts after = facts("test.video", true, true, "12:30");
        assertEquals(before.pageKey(), after.pageKey());
        assertEquals(before.contentKey(), after.contentKey());
        assertEquals(before.focusKey(), after.focusKey());
        assertEquals(ChangeKind.NO_CHANGE, ActionFeedback.classify(
                ActionFeedback.ChangeType.TAP, before, after));
    }

    @Test public void boundaryComesFromStructuredFactsRatherThanActionHintText() {
        ScreenFacts before = facts("test.video", true, false, "12:30");
        java.util.List<NodeIndex.Node> nodes = new ArrayList<>();
        nodes.add(new NodeIndex.Node(4, "西游记 第01集 12:30", "", true,
                false, false, 0, 0, 200, 100));
        ScreenFacts after = ScreenFacts.from(new NodeIndex(nodes, true, false,
                new ArrayList<int[]>(), -1, false, false, false, true),
                "test.video", 7, 1000, 600);
        assertEquals(ChangeKind.BOUNDARY, ActionFeedback.classify(
                ActionFeedback.ChangeType.SWIPE, before, after));
    }
}
