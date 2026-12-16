package app.lingxi.assistant.screen;

import java.util.List;

/**
 * Classifies the current page from already-collected safety facts.
 * Only bounded structural signals are used; raw screen text never leaves this class.
 */
public final class PageClassifier {
    private PageClassifier() { }

    public static ScreenFacts.Page classify(NodeIndex index, boolean loading, boolean error,
                                            List<ScreenFacts.Candidate> candidates) {
        if (index == null || !index.isCoverageComplete()) return ScreenFacts.Page.UNKNOWN;
        if (error) return ScreenFacts.Page.ERROR;
        if (loading) return ScreenFacts.Page.SEARCH_LOADING;

        boolean hasSearchBox = false;
        boolean hasEpisode = false;
        boolean hasDetailControls = false;

        for (ScreenFacts.Candidate node : candidates) {
            String label = node.text() + " " + node.description();
            if (label.contains("搜索") && !hasSearchBox) hasSearchBox = true;
            if (label.matches(".*第\\d+集.*")) hasEpisode = true;
            if (label.contains("播放") || label.contains("选集")
                    || label.contains("收藏") || label.contains("下载")) {
                hasDetailControls = true;
            }
        }

        if (hasDetailControls && hasEpisode) return ScreenFacts.Page.VIDEO_DETAIL;
        if (hasSearchBox && candidates.size() > 1 && !hasEpisode) {
            return ScreenFacts.Page.SEARCH_RESULTS;
        }
        if (hasEpisode) return ScreenFacts.Page.VIDEO_DETAIL;
        return ScreenFacts.Page.UNKNOWN;
    }
}
