package app.lingxi.assistant.screen;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

import app.lingxi.assistant.screen.NodeIndex.Node;

/** Reads visible nodes and re-resolves their live centers without any model-supplied shell text. */
public final class ScreenAccessibilityService extends AccessibilityService {
    private static final String TAG = "LingxiScreen";
    private static final int MAX_NODES = 80;
    private static final int MAX_VISITED_NODES = 120;
    private static final int MAX_DEPTH = 18;
    private static final long OBSERVE_BUDGET_MS = 700L;
    private static final long LIVE_NODE_BUDGET_MS = 1_200L;

    private static volatile ScreenAccessibilityService instance;

    public static ScreenAccessibilityService get() {
        return instance;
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

    @Override public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "screen accessibility connected");
    }

    @Override public void onAccessibilityEvent(android.view.accessibility.AccessibilityEvent event) {
        // Events are intentionally ignored; every observation reads a fresh tree.
    }

    @Override public void onInterrupt() {
    }

    @Override public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    /** Builds a fresh node index from the current window. */
    public NodeIndex observeNodes(int width, int height) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return new NodeIndex(new ArrayList<>());
        }
        List<Node> nodes = new ArrayList<>();
        try {
            collect(root, nodes, 0, width, height, new int[1],
                    android.os.SystemClock.elapsedRealtime() + OBSERVE_BUDGET_MS);
        } finally {
            root.recycle();
        }
        return new NodeIndex(nodes);
    }

    /** Re-resolves a node and returns its live center, or null when it is gone. */
    public int[] findLiveNodeCenter(NodeIndex index, int nodeId) {
        Node node = index.findById(nodeId);
        if (node == null) {
            return null;
        }
        ScreenSafety.checkNodeText(node.getText());
        ScreenSafety.checkNodeText(node.getDescription());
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

    private void collect(AccessibilityNodeInfo node, List<Node> nodes,
                         int depth, int width, int height, int[] visited, long deadline) {
        if (node == null || nodes.size() >= MAX_NODES || depth > MAX_DEPTH
                || visited[0] >= MAX_VISITED_NODES
                || android.os.SystemClock.elapsedRealtime() >= deadline) {
            return;
        }
        visited[0]++;
        // Screenshots already carry static text. The node side channel is only for actions;
        // skipping duplicate static/child text avoids hundreds of binder calls on RN pages.
        if (node.isClickable()) {
            String text = node.getText() == null ? "" : node.getText().toString().trim();
            String description = node.getContentDescription() == null
                    ? "" : node.getContentDescription().toString().trim();
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            if (!bounds.isEmpty() && bounds.right > 0 && bounds.bottom > 0
                    && bounds.left < width && bounds.top < height) {
                nodes.add(new Node(nodes.size(), text, description,
                        node.isClickable(), bounds.left, bounds.top, bounds.right, bounds.bottom));
            }
        }
        int childCount = node.getChildCount();
        for (int i = 0; i < childCount && nodes.size() < MAX_NODES
                && visited[0] < MAX_VISITED_NODES
                && android.os.SystemClock.elapsedRealtime() < deadline; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                continue;
            }
            try {
                collect(child, nodes, depth + 1, width, height, visited, deadline);
            } finally {
                child.recycle();
            }
        }
    }
}
