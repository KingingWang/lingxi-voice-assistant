package app.lingxi.assistant.screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Immutable, bounded facts derived from one already safety-scanned {@link NodeIndex}.
 * Raw screen text never leaves this class through fingerprints. Candidate labels are used
 * only for exact target matching in the current step and are never retained by TaskNotebook.
 */
public final class ScreenFacts {
    public enum Page {
        HOME, SEARCH_LOADING, SEARCH_RESULTS, VIDEO_DETAIL, FULLSCREEN, ERROR, UNKNOWN
    }

    public static final class Candidate {
        private final int nodeId;
        private final String text;
        private final String description;
        private final String ownText;
        private final String ownDescription;
        private final String resourceId;
        private final boolean clickable;
        private final boolean focused;
        private final boolean selected;
        private final boolean enabled;
        private final boolean visible;
        private final int left;
        private final int top;
        private final int right;
        private final int bottom;
        private final String contentType;

        Candidate(NodeIndex.Node node, int displayWidth, int displayHeight) {
            this.nodeId = node.getId();
            this.text = node.getText();
            this.description = node.getDescription();
            this.ownText = node.getOwnText();
            this.ownDescription = node.getOwnDescription();
            this.resourceId = node.getResourceId();
            this.clickable = node.isClickable();
            this.focused = node.isFocused();
            this.selected = node.isSelected();
            this.enabled = node.isEnabled();
            this.visible = node.isVisible();
            this.left = bucket(node.getLeft(), displayWidth);
            this.top = bucket(node.getTop(), displayHeight);
            this.right = bucket(node.getRight(), displayWidth);
            this.bottom = bucket(node.getBottom(), displayHeight);
            this.contentType = contentType(text + " " + description);
        }

        public int nodeId() { return nodeId; }
        public String text() { return text; }
        public String description() { return description; }
        public String ownText() { return ownText; }
        public String ownDescription() { return ownDescription; }
        public String resourceId() { return resourceId; }
        public boolean clickable() { return clickable; }
        public boolean focused() { return focused; }
        public boolean selected() { return selected; }
        public boolean enabled() { return enabled; }
        public boolean visible() { return visible; }
        public int top() { return top; }
        public int bottom() { return bottom; }
        public int left() { return left; }
        public int right() { return right; }
        public String contentType() { return contentType; }
        public boolean containsLabel(String label) {
            return text.contains(label) || description.contains(label);
        }

        /** Normalized upper-left preview heuristic; never an activation authority alone. */
        public boolean isUpperLeftBlank(int displayWidth, int displayHeight) {
            int width = right - left;
            int height = bottom - top;
            return ownText.isEmpty() && ownDescription.isEmpty()
                    && left < 999 / 2 && top < 999 / 2
                    && width >= 999 / 5 && height >= 999 / 6;
        }

        private static String contentType(String label) {
            String value = label == null ? "" : label;
            if (value.contains("电视剧") || value.contains("类型：电视")) return "TV_SERIES";
            if (value.contains("电影")) return "MOVIE";
            return "";
        }
    }

    private final Page page;
    private final boolean coverageComplete;
    private final boolean loading;
    private final boolean error;
    private final String packageName;
    private final int windowId;
    private final int focusedNodeId;
    private final List<Candidate> candidates;
    private final boolean fullscreen;
    private final boolean boundary;

    private ScreenFacts(Page page, boolean coverageComplete, boolean loading, boolean error,
                        String packageName, int windowId, int focusedNodeId,
                        List<Candidate> candidates,
                        boolean fullscreen, boolean boundary) {
        this.page = page;
        this.coverageComplete = coverageComplete;
        this.loading = loading;
        this.error = error;
        this.packageName = packageName == null ? "" : packageName;
        this.windowId = windowId;
        this.focusedNodeId = focusedNodeId;
        this.candidates = Collections.unmodifiableList(new ArrayList<>(candidates));
        this.fullscreen = fullscreen;
        this.boundary = boundary;
    }

    public static ScreenFacts from(NodeIndex index, String packageName, int windowId,
                                   int width, int height) {
        Page page = Page.UNKNOWN;
        boolean loading = index != null && index.isLoading();
        boolean error = index != null && index.hasError();
        boolean fullscreen = index != null && index.isFullscreen();
        List<Candidate> candidates = new ArrayList<>();
        if (index != null) {
            for (NodeIndex.Node node : index.getNodes()) {
                Candidate candidate = new Candidate(node, width, height);
                candidates.add(candidate);
                String label = (candidate.text + " " + candidate.description).toLowerCase(Locale.ROOT);
                if (label.contains("正在搜索") || label.contains("加载中")) loading = true;
                if (label.contains("加载失败") || label.contains("播放失败")) error = true;
                if (label.contains("退出全屏")) fullscreen = true;
            }
            page = fullscreen ? Page.FULLSCREEN : PageClassifier.classify(
                    index, loading, error, candidates);
        }
        return new ScreenFacts(page, index != null && index.isCoverageComplete(), loading, error,
                packageName, windowId, index == null ? -1 : index.getFocusNodeId(),
                candidates, fullscreen,
                index != null && index.isAtBoundary());
    }

    public Page page() { return page; }
    public boolean isCoverageComplete() { return coverageComplete; }
    public boolean isLoading() { return loading; }
    public boolean hasError() { return error; }
    public String packageName() { return packageName; }
    public int windowId() { return windowId; }
    public int focusedNodeId() { return focusedNodeId; }
    public List<Candidate> candidates() { return candidates; }
    public boolean isFullscreen() { return fullscreen; }
    public boolean isAtBoundary() { return boundary; }

    /** Logical page identity: category plus stable role buckets, never raw text or node ids. */
    public String pageKey() {
        List<String> roles = new ArrayList<>();
        for (Candidate candidate : candidates) {
            roles.add(role(candidate) + ":" + candidate.left + ":" + candidate.top
                    + ":" + candidate.right + ":" + candidate.bottom);
        }
        Collections.sort(roles);
        return Integer.toHexString(packageName.hashCode()) + ":" + page.name()
                + ":" + roles.hashCode();
    }

    /** Visible candidate set and order; ignores node ids, clock text and progress numbers. */
    public String contentKey() {
        List<String> labels = new ArrayList<>();
        for (Candidate candidate : candidates) {
            labels.add(normalizeContent(candidate.text) + "|"
                    + normalizeContent(candidate.description));
        }
        return page.name() + ":" + labels.hashCode();
    }

    /** Focused target is tracked separately so focus movement alone cannot change pageKey. */
    public String focusKey() {
        for (Candidate candidate : candidates) {
            if (candidate.focused || candidate.nodeId == focusedNodeId) {
                return role(candidate) + ":" + candidate.left + ":" + candidate.top
                        + ":" + candidate.right + ":" + candidate.bottom;
            }
        }
        return "";
    }

    private static String role(Candidate candidate) {
        String label = candidate.text + " " + candidate.description;
        if (label.contains("搜索")) return "search";
        if (label.matches(".*第\\d+集.*")) return "episode";
        if (candidate.clickable) return "button";
        return "label";
    }

    private static String normalizeContent(String value) {
        String normalized = value == null ? "" : value;
        // Strip volatile clock/progress text while preserving episode numbers, years and seasons.
        normalized = normalized.replaceAll("\\d{1,2}:\\d{2}(:\\d{2})?", "#")
                .replaceAll("\\d+%", "#");
        return normalized;
    }

    private static int bucket(int value, int displaySize) {
        if (displaySize <= 0) return 0;
        long normalized = Math.round(value * 1000.0 / displaySize);
        return (int) Math.max(0L, Math.min(999L, normalized / 20 * 20));
    }
}
