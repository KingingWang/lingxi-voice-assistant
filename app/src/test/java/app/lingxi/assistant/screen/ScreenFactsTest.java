package app.lingxi.assistant.screen;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

import app.lingxi.assistant.screen.ScreenFacts.Candidate;
import app.lingxi.assistant.screen.ScreenFacts.Page;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ScreenFactsTest {
    private static final int W = 1000;
    private static final int H = 600;

    private static NodeIndex.Node node(int id, String text, boolean clickable,
                                       int left, int top, int right, int bottom) {
        return new NodeIndex.Node(id, text, "", clickable, false, false,
                left, top, right, bottom);
    }

    private static ScreenFacts facts(NodeIndex.Node... nodes) {
        return ScreenFacts.from(new NodeIndex(Arrays.asList(nodes), true, false,
                new ArrayList<int[]>()), "com.example.tv", 7, W, H);
    }

    @Test public void loadingAndErrorLabelsClassifyConservatively() {
        ScreenFacts loading = facts(node(0, "正在搜索", false, 0, 0, 100, 40));
        assertEquals(Page.SEARCH_LOADING, loading.page());
        assertTrue(loading.isLoading());

        ScreenFacts error = facts(node(0, "加载失败", false, 0, 0, 100, 40));
        assertEquals(Page.ERROR, error.page());
        assertTrue(error.hasError());
    }

    @Test public void blankPreviewAndReorderingDoNotCreateClickAuthority() {
        ScreenFacts previewOnly = facts(node(0, "", true, 0, 0, 300, 200));
        assertEquals(Page.UNKNOWN, previewOnly.page());
        assertEquals(1, previewOnly.candidates().size());
        assertTrue(previewOnly.candidates().get(0).isUpperLeftBlank(W, H));

        ScreenFacts first = facts(node(0, "第01集", true, 0, 100, 200, 150),
                node(1, "选集", true, 0, 200, 200, 250));
        ScreenFacts reordered = facts(node(7, "第01集", true, 0, 100, 200, 150),
                node(8, "选集", true, 0, 200, 200, 250));
        assertEquals(first.pageKey(), reordered.pageKey());
        assertEquals(first.contentKey(), reordered.contentKey());
    }

    @Test public void differentEpisodesAndCandidatesAreNotMerged() {
        ScreenFacts firstEpisode = facts(node(0, "第01集", true, 0, 100, 200, 150));
        ScreenFacts tenthEpisode = facts(node(0, "第10集", true, 0, 100, 200, 150));
        assertEquals(Page.VIDEO_DETAIL, firstEpisode.page());
        assertEquals(Page.VIDEO_DETAIL, tenthEpisode.page());
        assertFalse(firstEpisode.contentKey().equals(tenthEpisode.contentKey()));
    }

    @Test public void volatileClockAndProgressTextDoesNotChangeContentIdentity() {
        ScreenFacts before = facts(node(0, "西游记 第01集 12:30", true, 0, 100, 200, 150));
        ScreenFacts after = facts(node(4, "西游记 第01集 45:10", true, 0, 100, 200, 150));
        assertEquals(before.contentKey(), after.contentKey());
    }

    @Test public void unknownFocusStaysUnknownAndContentTypeIsExplicit() {
        NodeIndex.Node focused = new NodeIndex.Node(3, "电视剧 西游记", "", true,
                true, false, 0, 0, 200, 100);
        ScreenFacts screen = ScreenFacts.from(new NodeIndex(Arrays.asList(focused), true,
                false, new ArrayList<int[]>(), 0), "com.example.tv", 7, W, H);
        assertEquals(0, screen.focusedNodeId());
        assertEquals("TV_SERIES", screen.candidates().get(0).contentType());

        ScreenFacts unknown = facts(node(0, "西游记", true, 0, 0, 100, 100));
        assertEquals(-1, unknown.focusedNodeId());
    }

    @Test public void visibleCandidateOrderIsPartOfContentIdentity() {
        ScreenFacts first = facts(node(0, "西游记", true, 0, 0, 100, 100),
                node(1, "红楼梦", true, 0, 100, 100, 200));
        ScreenFacts reversed = facts(node(0, "红楼梦", true, 0, 0, 100, 100),
                node(1, "西游记", true, 0, 100, 100, 200));
        assertFalse(first.contentKey().equals(reversed.contentKey()));
    }
}
