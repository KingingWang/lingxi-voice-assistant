package app.lingxi.assistant.screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Snapshot of visible accessibility nodes with stable per-observation ids.
 *
 * <p>Node ids are valid only for the observation that produced them. Before every tap the
 * controller re-resolves the node and uses its live bounds center, so a list that scrolled
 * between observe and tap cannot cause a stale-coordinate click.
 */
public final class NodeIndex {
    public static final class Node {
        private final int id;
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

        public Node(int id, String text, String description, boolean clickable,
                    int left, int top, int right, int bottom) {
            this(id, text, description, clickable, false, false,
                    true, true, left, top, right, bottom);
        }

        public Node(int id, String text, String description, boolean clickable,
                    boolean focused, boolean selected,
                    int left, int top, int right, int bottom) {
            this(id, text, description, clickable, focused, selected, true, true,
                    left, top, right, bottom);
        }

        public Node(int id, String text, String description, boolean clickable,
                    boolean focused, boolean selected, boolean enabled, boolean visible,
                    int left, int top, int right, int bottom) {
            this(id, text, description, text, description, clickable, focused, selected,
                    enabled, visible, left, top, right, bottom);
        }

        /** Separate own labels from effective labels aggregated from descendant views. */
        public Node(int id, String text, String description, String ownText,
                    String ownDescription, boolean clickable, boolean focused, boolean selected,
                    boolean enabled, boolean visible, int left, int top, int right, int bottom) {
            this(id, text, description, ownText, ownDescription, clickable, focused, selected,
                    enabled, visible, left, top, right, bottom, "");
        }

        /** Full local metadata. Resource ids and bounds never enter the model node map. */
        public Node(int id, String text, String description, String ownText,
                    String ownDescription, boolean clickable, boolean focused, boolean selected,
                    boolean enabled, boolean visible, int left, int top, int right, int bottom,
                    String resourceId) {
            this.id = id;
            this.text = text == null ? "" : text;
            this.description = description == null ? "" : description;
            this.ownText = ownText == null ? "" : ownText;
            this.ownDescription = ownDescription == null ? "" : ownDescription;
            this.resourceId = resourceId == null ? "" : resourceId;
            this.clickable = clickable;
            this.focused = focused;
            this.selected = selected;
            this.enabled = enabled;
            this.visible = visible;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public int getId() {
            return id;
        }

        public String getText() {
            return text;
        }

        public String getDescription() {
            return description;
        }

        public String getOwnText() {
            return ownText;
        }

        public String getOwnDescription() {
            return ownDescription;
        }

        public String getResourceId() { return resourceId; }

        public boolean isClickable() {
            return clickable;
        }

        /** Input focus reported by the accessibility tree; never sent to the model. */
        public boolean isFocused() {
            return focused;
        }

        /** Selection is not focus and never authorizes activation by itself. */
        public boolean isSelected() {
            return selected;
        }

        public boolean isEnabled() { return enabled; }
        public boolean isVisible() { return visible; }

        public int getLeft() { return left; }
        public int getTop() { return top; }
        public int getRight() { return right; }
        public int getBottom() { return bottom; }

        public int centerX() {
            return (left + right) / 2;
        }

        public int centerY() {
            return (top + bottom) / 2;
        }

        public Map<String, Object> toMap(int width, int height) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("id", id);
            map.put("text", text);
            map.put("desc", description);
            map.put("clickable", clickable);
            map.put("center", pair(
                    NormalizedCoordinates.toNormalized(centerX(), width),
                    NormalizedCoordinates.toNormalized(centerY(), height)));
            return map;
        }

        private static List<Object> pair(double first, double second) {
            List<Object> pair = new ArrayList<>();
            pair.add(round(first));
            pair.add(round(second));
            return pair;
        }

        private static double round(double value) {
            return Math.round(value * 10.0) / 10.0;
        }
    }

    private final List<Node> nodes;
    private final boolean coverageComplete;
    private final boolean staticSensitiveText;
    private final List<int[]> sensitiveRegions;
    private final int focusNodeId;
    private final boolean loading;
    private final boolean error;
    private final boolean fullscreen;
    private final boolean boundary;

    public NodeIndex(List<Node> nodes) {
        this(nodes, true, false, new ArrayList<int[]>(), -1);
    }

    public NodeIndex(List<Node> nodes, boolean coverageComplete, boolean staticSensitiveText,
                     List<int[]> sensitiveRegions) {
        this(nodes, coverageComplete, staticSensitiveText, sensitiveRegions, -1);
    }

    public NodeIndex(List<Node> nodes, boolean coverageComplete, boolean staticSensitiveText,
                     List<int[]> sensitiveRegions, int focusNodeId) {
        this(nodes, coverageComplete, staticSensitiveText, sensitiveRegions, focusNodeId,
                false, false, false);
    }

    public NodeIndex(List<Node> nodes, boolean coverageComplete, boolean staticSensitiveText,
                     List<int[]> sensitiveRegions, int focusNodeId,
                     boolean loading, boolean error, boolean fullscreen) {
        this(nodes, coverageComplete, staticSensitiveText, sensitiveRegions, focusNodeId,
                loading, error, fullscreen, false);
    }

    public NodeIndex(List<Node> nodes, boolean coverageComplete, boolean staticSensitiveText,
                     List<int[]> sensitiveRegions, int focusNodeId,
                     boolean loading, boolean error, boolean fullscreen, boolean boundary) {
        this.nodes = Collections.unmodifiableList(new ArrayList<>(nodes));
        this.coverageComplete = coverageComplete;
        this.staticSensitiveText = staticSensitiveText;
        List<int[]> regions = new ArrayList<>();
        if (sensitiveRegions != null) {
            for (int[] region : sensitiveRegions) {
                if (region != null && region.length == 4) {
                    regions.add(region.clone());
                }
            }
        }
        this.sensitiveRegions = Collections.unmodifiableList(regions);
        this.focusNodeId = focusNodeId;
        this.loading = loading;
        this.error = error;
        this.fullscreen = fullscreen;
        this.boundary = boundary;
    }

    /** False when the traversal hit its node/visit/time caps: coordinate targets cannot be
     *  verified against an unknown remainder, so coordinate actions must fail closed. */
    public boolean isCoverageComplete() {
        return coverageComplete;
    }

    /** True when any visited node (including non-clickable static labels) shows credential
     *  content such as password or OTP text. */
    public boolean hasStaticSensitiveText() {
        return staticSensitiveText;
    }

    /** Whether a pixel point falls inside a login/QR/forbidden region collected during scan. */
    public boolean isSensitivePoint(int pixelX, int pixelY) {
        for (int[] region : sensitiveRegions) {
            if (pixelX >= region[0] && pixelX <= region[2]
                    && pixelY >= region[1] && pixelY <= region[3]) {
                return true;
            }
        }
        return false;
    }

    public List<Node> getNodes() {
        return nodes;
    }

    public Node findById(int id) {
        for (Node node : nodes) {
            if (node.id == id) {
                return node;
            }
        }
        return null;
    }

    /** Local id of the focused clickable node, or -1 when unknown. */
    public int getFocusNodeId() {
        return focusNodeId;
    }

    public boolean isLoading() { return loading; }
    public boolean hasError() { return error; }
    public boolean isFullscreen() { return fullscreen; }
    public boolean isAtBoundary() { return boundary; }

    /** Finds the best node for a tap, preferring clickable nodes with matching visible text. */
    public Node findTappable(String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        String needle = text.trim();
        Node best = null;
        for (Node node : nodes) {
            if (!node.clickable) {
                continue;
            }
            if (needle.equals(node.text) || needle.equals(node.description)) {
                return node;
            }
            if (best == null && (node.text.contains(needle) || node.description.contains(needle))) {
                best = node;
            }
        }
        return best;
    }

    public List<Object> toMapList(int width, int height) {
        List<Object> list = new ArrayList<>();
        for (Node node : nodes) {
            // Static nodes are retained only for local page/title/player recognition. Offering
            // them as model targets would add noise and could suggest a non-actionable tap.
            if (!node.clickable) continue;
            list.add(node.toMap(width, height));
        }
        return list;
    }

    /** Structured hints for two visually ambiguous video controls; no device action is taken. */
    public String videoActionHint(int width, int height) {
        Node dismiss = null;
        boolean networkDisk = false;
        for (Node node : nodes) {
            if ("我不需要".equals(node.text) || "关闭".equals(node.text)) {
                dismiss = node;
            }
            if (node.text.contains("百度网盘") || node.text.contains("夸克")
                    || node.text.contains("UC浏览器") || node.text.contains("刷新二维码")
                    || "我不需要".equals(node.text)) {
                networkDisk = true;
            }
        }
        if (networkDisk && dismiss != null) {
            return "可选网盘登录弹窗：只用节点 " + dismiss.id + "（" + dismiss.text
                    + "）关闭，不扫码，不点二维码，不登录；出现支付或授权要求时停止并告知用户。";
        }
        boolean episodes = false;
        boolean detailControls = false;
        Node preview = null;
        long previewArea = 0L;
        for (Node node : nodes) {
            if (node.text.matches("第0*1集")) episodes = true;
            if ("快速搜索".equals(node.text)) detailControls = true;
            boolean blank = node.ownText.isEmpty() && node.ownDescription.isEmpty();
            boolean upperLeft = node.left < width / 2 && node.top < height / 2;
            boolean large = node.right - node.left >= width / 5
                    && node.bottom - node.top >= height / 6;
            long area = (long) (node.right - node.left) * (node.bottom - node.top);
            if (blank && upperLeft && large && area > previewArea) {
                preview = node;
                previewArea = area;
            }
        }
        // During FastSearch -> Detail navigation there is a short frame where only the
        // preview is readable. It is still a valid preview target; waiting for every episode
        // label would encourage the model to guess coordinates and can exhaust the task budget.
        if ((episodes || detailControls || nodes.size() == 1) && preview != null) {
            return "节点 " + preview.id + " 是左上角无文字视频预览；若正在播放，点它全屏，"
                    + "不要重复点第01集。没有该节点时才用预览中心坐标。";
        }
        return "";
    }
}
