package app.lingxi.assistant.screen;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import app.lingxi.assistant.feedback.FeedbackRuntime;
import app.lingxi.assistant.screen.NodeIndex.Node;

/** Reads visible nodes and re-resolves their live centers without any model-supplied shell text. */
public final class ScreenAccessibilityService extends AccessibilityService {
    private static final String TAG = "LingxiScreen";
    private static final int MAX_NODES = 80;
    private static final int MAX_VISITED_NODES = 120;
    private static final int MAX_DEPTH = 18;
    private static final long OBSERVE_BUDGET_MS = 700L;
    private static final long LIVE_NODE_BUDGET_MS = 1_200L;
    private static final int MAX_SENSITIVE_REGIONS = 24;

    private static volatile ScreenAccessibilityService instance;

    /** Monotonic hint counter for window changes; used by bounded waits, never as authority. */
    private static final AtomicLong WINDOW_CHANGE_SEQUENCE = new AtomicLong();

    public static ScreenAccessibilityService get() {
        return instance;
    }

    public static long windowChangeSequence() {
        return WINDOW_CHANGE_SEQUENCE.get();
    }

    /** Returns the foreground package for the local screen safety policy. */
    public String currentPackageName() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "";
        try {
            CharSequence value = root.getPackageName();
            return value == null ? "" : value.toString();
        } finally {
            root.recycle();
        }
    }

    /** Stable id of the active window; -1 when the window is unknown. Observations bind to
     *  package + window id so a dialog or page swap invalidates stale frames. */
    public int currentWindowId() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return -1;
        try {
            return root.getWindowId();
        } finally {
            root.recycle();
        }
    }

    @Override public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        FeedbackRuntime.attach(this);
        Log.i(TAG, "screen accessibility connected");
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        // Observations still read a fresh tree; the counter only lets bounded waits return
        // early when the window actually changed instead of sleeping a fixed duration.
        if (event == null) return;
        int type = event.getEventType();
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                || type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (FeedbackRuntime.isFeedbackEvent(event.getPackageName(), event.getWindowId())) {
                return;
            }
            WINDOW_CHANGE_SEQUENCE.incrementAndGet();
        }
    }

    @Override public void onInterrupt() {
    }

    @Override public boolean onUnbind(android.content.Intent intent) {
        FeedbackRuntime.detach(this);
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        FeedbackRuntime.detach(this);
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** Returns null if the active window disappeared, not an empty but usable scan. */
    public NodeIndex observeNodes(int width, int height) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        Scan scan = new Scan();
        int[] visited = new int[1];
        long deadline = android.os.SystemClock.elapsedRealtime() + OBSERVE_BUDGET_MS;
        try {
            collect(root, scan, 0, width, height, visited, deadline);
        } finally {
            root.recycle();
        }
        boolean coverageComplete = !scan.incomplete && scan.nodes.size() < MAX_NODES
                && visited[0] < MAX_VISITED_NODES
                && android.os.SystemClock.elapsedRealtime() < deadline;
        return new NodeIndex(scan.nodes, coverageComplete,
                scan.staticSensitive, scan.sensitiveRegions, scan.focusNodeId,
                scan.loading, scan.error, scan.fullscreen, scan.boundary);
    }

    /** Re-resolves a node and returns its live center, or null when it is gone. */
    public int[] findLiveNodeCenter(NodeIndex index, int nodeId) {
        Node node = index.findById(nodeId);
        if (node == null) {
            return null;
        }
        // Target-level gate: QR/login/payment nodes are never approved even though the
        // surrounding window passed the window-level scan.
        ScreenSafety.checkTargetText(node.getText());
        ScreenSafety.checkTargetText(node.getDescription());
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return null;
        }
        try {
            AccessibilityNodeInfo live = findLiveNode(root, node, 0, new int[1],
                    android.os.SystemClock.elapsedRealtime() + LIVE_NODE_BUDGET_MS);
            if (live == null) {
                return null;
            }
            try {
                if (!live.isClickable() || !live.isEnabled() || !live.isVisibleToUser()) {
                    return null;
                }
                Rect bounds = new Rect();
                live.getBoundsInScreen(bounds);
                if (bounds.isEmpty()) {
                    return null;
                }
                return new int[]{bounds.centerX(), bounds.centerY()};
            } finally {
                live.recycle();
            }
        } finally {
            root.recycle();
        }
    }

    private AccessibilityNodeInfo findLiveNode(
            AccessibilityNodeInfo current, Node target, int depth,
            int[] visited, long deadline) {
        if (current == null || depth > MAX_DEPTH || visited[0] >= MAX_VISITED_NODES
                || android.os.SystemClock.elapsedRealtime() >= deadline) {
            return null;
        }
        visited[0]++;
        if (sameNode(current, target)) {
            return AccessibilityNodeInfo.obtain(current);
        }
        int childCount = current.getChildCount();
        for (int i = 0; i < childCount && visited[0] < MAX_VISITED_NODES
                && android.os.SystemClock.elapsedRealtime() < deadline; i++) {
            AccessibilityNodeInfo child = current.getChild(i);
            if (child == null) {
                continue;
            }
            try {
                AccessibilityNodeInfo match = findLiveNode(
                        child, target, depth + 1, visited, deadline);
                if (match != null) {
                    return match;
                }
            } finally {
                child.recycle();
            }
        }
        return null;
    }

    private boolean sameNode(AccessibilityNodeInfo current, Node target) {
        String text = current.getText() == null ? "" : current.getText().toString();
        String description = current.getContentDescription() == null
                ? "" : current.getContentDescription().toString();
        if (!text.equals(target.getText()) || !description.equals(target.getDescription())
                || current.isClickable() != target.isClickable()) {
            return false;
        }
        Rect bounds = new Rect();
        current.getBoundsInScreen(bounds);
        return Math.abs(bounds.left - target.getLeft()) <= 24
                && Math.abs(bounds.top - target.getTop()) <= 24
                && Math.abs(bounds.right - target.getRight()) <= 24
                && Math.abs(bounds.bottom - target.getBottom()) <= 24;
    }

    private void collect(AccessibilityNodeInfo node, Scan scan,
                         int depth, int width, int height, int[] visited, long deadline) {
        if (node == null || scan.nodes.size() >= MAX_NODES || depth > MAX_DEPTH
                || visited[0] >= MAX_VISITED_NODES
                || android.os.SystemClock.elapsedRealtime() >= deadline) {
            scan.incomplete = true;
            return;
        }
        visited[0]++;
        // Screenshots already carry static text. The node side channel is only for actions;
        // only clickable nodes are offered as targets, but every visited node's text is
        // checked once so non-clickable password/OTP labels and login/QR regions are caught.
        String text = node.getText() == null ? "" : node.getText().toString().trim();
        String description = node.getContentDescription() == null
                ? "" : node.getContentDescription().toString().trim();
        if (node.isPassword() || ScreenSafety.isHardSensitive(text) || ScreenSafety.isHardSensitive(description)) {
            scan.staticSensitive = true;
        }
        if (text.contains("正在搜索") || text.contains("加载中") || text.contains("缓冲")) {
            scan.loading = true;
        }
        if (text.contains("加载失败") || text.contains("播放失败")) scan.error = true;
        if (text.contains("退出全屏")) scan.fullscreen = true;
        if (text.contains("已经到底") || text.contains("没有更多")) scan.boundary = true;
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        boolean onScreen = !bounds.isEmpty() && bounds.right > 0 && bounds.bottom > 0
                && bounds.left < width && bounds.top < height;
        if (onScreen && (ScreenSafety.isSensitiveTarget(text)
                        || ScreenSafety.isSensitiveTarget(description))) {
            if (scan.sensitiveRegions.size() >= MAX_SENSITIVE_REGIONS) {
                scan.staticSensitive = true;
                return;
            }
            scan.sensitiveRegions.add(new int[]{
                    bounds.left, bounds.top, bounds.right, bounds.bottom});
        }
        if (node.isClickable() && onScreen) {
            scan.nodes.add(new Node(scan.nodes.size(), text, description,
                    true, node.isFocused(), node.isSelected(),
                    node.isEnabled(), node.isVisibleToUser(),
                    bounds.left, bounds.top, bounds.right, bounds.bottom));
            if (node.isFocused()) scan.focusNodeId = scan.nodes.size() - 1;
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && scan.nodes.size() < MAX_NODES
                && visited[0] < MAX_VISITED_NODES
                && android.os.SystemClock.elapsedRealtime() < deadline; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                scan.incomplete = true;
                continue;
            }
            try {
                collect(child, scan, depth + 1, width, height, visited, deadline);
            } finally {
                child.recycle();
            }
        }
    }

    /** One traversal accumulates targets, sensitive regions and the static-text flag. */
    private static final class Scan {
        final List<Node> nodes = new ArrayList<>();
        final List<int[]> sensitiveRegions = new ArrayList<>();
        boolean staticSensitive;
        boolean incomplete;
        int focusNodeId = -1;
        boolean loading;
        boolean error;
        boolean fullscreen;
        boolean boundary;
    }
}
