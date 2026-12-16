package app.lingxi.assistant.screen;

/**
 * Pure function: action type + before facts + after facts → change classification.
 * No screenshots, no waiting, no next-step selection.
 */
public final class ActionFeedback {
    private ActionFeedback() { }

    /** Bounded, text-free observation summary safe to retain until one review is settled. */
    public static final class Summary {
        private final String packageName;
        private final int windowId;
        private final String pageKey;
        private final String contentKey;
        private final String focusKey;
        private final boolean coverageComplete;
        private final boolean loading;
        private final boolean error;
        private final boolean boundary;

        private Summary(ScreenFacts facts) {
            packageName = facts.packageName();
            windowId = facts.windowId();
            pageKey = facts.pageKey();
            contentKey = facts.contentKey();
            focusKey = facts.focusKey();
            coverageComplete = facts.isCoverageComplete();
            loading = facts.isLoading();
            error = facts.hasError() || facts.page() == ScreenFacts.Page.ERROR;
            boundary = facts.isAtBoundary();
        }

        public static Summary from(ScreenFacts facts) {
            return facts == null ? null : new Summary(facts);
        }

        public String pageKey() { return pageKey; }
    }

    public static ChangeKind classify(ChangeType actionType,
                                      ScreenFacts before, ScreenFacts after) {
        return classifySummaries(actionType, Summary.from(before), Summary.from(after));
    }

    public static ChangeKind classifySummaries(ChangeType actionType,
                                               Summary before, Summary after) {
        if (before == null || after == null) return ChangeKind.UNKNOWN;
        if (!after.coverageComplete || !before.coverageComplete) return ChangeKind.UNKNOWN;
        if (!before.packageName.equals(after.packageName)
                || before.windowId != after.windowId) return ChangeKind.MISMATCH;
        if (after.error) return ChangeKind.MISMATCH;
        if (after.loading && !before.loading) return ChangeKind.LOADING;
        if (before.loading && !after.loading) return ChangeKind.PAGE_CHANGED;

        if (!before.pageKey.equals(after.pageKey)) return ChangeKind.PAGE_CHANGED;

        if (!before.contentKey.equals(after.contentKey)) return ChangeKind.CONTENT_CHANGED;

        if (actionType == ChangeType.TAP) {
            if (focusMoved(before, after)) return ChangeKind.FOCUS_CHANGED;
        }
        if (actionType == ChangeType.SWIPE) {
            if (isAtBoundary(after)) return ChangeKind.BOUNDARY;
        }

        return ChangeKind.NO_CHANGE;
    }

    private static boolean focusMoved(Summary before, Summary after) {
        return !after.focusKey.isEmpty() && !before.focusKey.equals(after.focusKey);
    }

    private static boolean isAtBoundary(Summary after) {
        return after.boundary;
    }

    public enum ChangeType { TAP, SWIPE, KEY, NATIVE }
}
