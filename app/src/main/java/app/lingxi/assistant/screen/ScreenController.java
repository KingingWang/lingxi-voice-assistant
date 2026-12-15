package app.lingxi.assistant.screen;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.util.Base64;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;

import app.lingxi.assistant.llm.CancelToken;

/**
 * Single entry point for short screen automation.
 *
 * <p>Flow per action: verify task is still active, consume the shared action budget, re-read
 * live node bounds (node taps), inject one fixed root command, then return a fresh observation
 * so the model can verify the result before the next action.
 */
public final class ScreenController {
    private static final String TAG = "LingxiScreen";
    private static final int SCREENSHOT_MAX_DIMENSION = 1024;
    private static final int SCREENSHOT_JPEG_QUALITY = 72;
    private static final long COMMAND_TIMEOUT_MS = 4_000L;
    private static final long SCREENSHOT_TIMEOUT_MS = 6_000L;
    private static final AtomicInteger SCREENSHOT_SEQUENCE = new AtomicInteger();

    public static final class Observation {
        private final NodeIndex nodes;
        private final int width;
        private final int height;
        private final String imageBase64;
        private final boolean accessibilityReady;

        Observation(NodeIndex nodes, int width, int height,
                    String imageBase64, boolean accessibilityReady) {
            this.nodes = nodes;
            this.width = width;
            this.height = height;
            this.imageBase64 = imageBase64;
            this.accessibilityReady = accessibilityReady;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("width", width);
            map.put("height", height);
            map.put("accessibility", accessibilityReady ? "ready" : "unavailable");
            map.put("nodes", nodes.toMapList(width, height));
            String actionHint = nodes.videoActionHint(width, height);
            if (!actionHint.isEmpty()) map.put("action_hint", actionHint);
            map.put("image", imageBase64);
            map.put("note", "点击优先用 node id；无节点时用 0-999 归一化坐标，不要用压缩图片像素");
            return map;
        }
    }

    public interface Clock {
        long now();
    }

    private final RootBridge shell;
    private final Clock clock;
    private final int displayWidth;
    private final int displayHeight;
    private ScreenBudget budget;
    private CancelToken token;
    private NodeIndex lastObservedNodes;
    private Observation lastObservation;
    private long lastObservationAtMs;
    private final ScreenPulse.RepeatTapGuard repeatTapGuard = new ScreenPulse.RepeatTapGuard();

    public ScreenController(int displayWidth, int displayHeight) {
        this(displayWidth, displayHeight, new RootBridge(), System::currentTimeMillis);
    }

    ScreenController(int displayWidth, int displayHeight, RootBridge shell, Clock clock) {
        this.displayWidth = displayWidth;
        this.displayHeight = displayHeight;
        this.shell = shell;
        this.clock = clock;
    }

    /** Starts a new short task. Every screen action consumes one unit of the shared budget. */
    public void beginTask(CancelToken token) {
        this.budget = new ScreenBudget(System.currentTimeMillis());
        this.token = token;
        this.lastObservedNodes = null;
        this.lastObservation = null;
        this.lastObservationAtMs = 0L;
        this.repeatTapGuard.reset();
    }

    /** Invalidates queued bridge work immediately on a new wake. */
    public void cancel() {
        shell.close();
    }

    public void extendForVideo() {
        ScreenBudget current = budget;
        if (current != null) current.extendForVideo();
    }

    /** Internal hook for the orchestrator's shared 20s / 5-action budget. */
    void beginTask(ScreenBudget budget, CancelToken token) {
        this.budget = budget;
        this.token = token;
        this.lastObservedNodes = null;
        this.lastObservation = null;
        this.lastObservationAtMs = 0L;
        this.repeatTapGuard.reset();
    }

    public Observation observe() {
        return observe(null);
    }

    /**
     * Returns a fresh observation. A full-resolution capture that is still young is reused:
     * native {@code screencap} costs ~1.2s on this box, so re-reading it inside the same model
     * turn would dominate the 20s budget without adding information. Actions always invalidate
     * the cache, so a reused frame can never hide the effect of a tap.
     */
    public Observation observe(double[] region) {
        if (token != null) {
            token.check();
        }
        if (region == null && lastObservation != null
                && System.currentTimeMillis() - lastObservationAtMs
                < ScreenPulse.SCREENSHOT_REUSE_WINDOW_MS) {
            Log.i(TAG, "reusing recent screenshot; ageMs="
                    + (System.currentTimeMillis() - lastObservationAtMs));
            return lastObservation;
        }
        long started = System.currentTimeMillis();
        String remotePath = newScreenshotPath();
        FutureTask<byte[]> capture = new FutureTask<>(
                () -> shell.runScreenshot(remotePath, SCREENSHOT_TIMEOUT_MS));
        Thread captureThread = new Thread(capture, "lingxi-screen-capture");
        captureThread.start();
        ScreenAccessibilityService service = ScreenAccessibilityService.get();
        NodeIndex nodes;
        long nodesFinished = System.currentTimeMillis();
        String image;
        try {
            nodes = service != null
                    ? service.observeNodes(displayWidth, displayHeight)
                    : new NodeIndex(new java.util.ArrayList<>());
            nodesFinished = System.currentTimeMillis();
            if (token != null) {
                token.check();
            }
            image = encodeForModel(awaitCapture(capture), region);
        } finally {
            if (!capture.isDone()) capture.cancel(true);
            if (token == null || !token.isCancelled()) {
                try {
                    shell.run(RootCommands.deleteScreenshot(remotePath), COMMAND_TIMEOUT_MS);
                } catch (RuntimeException e) {
                    Log.w(TAG, "failed to delete screenshot", e);
                }
            }
        }
        if (token != null) {
            token.check();
        }
        lastObservedNodes = nodes;
        Observation observation = new Observation(
                nodes, displayWidth, displayHeight, image, service != null);
        if (region == null) {
            lastObservation = observation;
            lastObservationAtMs = System.currentTimeMillis();
        }
        long finished = System.currentTimeMillis();
        Log.i(TAG, "observation timing: nodes=" + (nodesFinished - started)
                + "ms capture+encode+cleanup=" + (finished - nodesFinished)
                + "ms actionableNodes=" + nodes.getNodes().size());
        return observation;
    }

    private byte[] awaitCapture(FutureTask<byte[]> capture) {
        try {
            return capture.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelToken.CancelledException();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IllegalStateException("screen capture failed", cause);
        }
    }

    public String tapNode(String nodeId) {
        return guarded(() -> {
            ScreenAccessibilityService service = ScreenAccessibilityService.get();
            if (service == null) {
                throw new IllegalStateException("无障碍节点读取未开启，请改用坐标点击");
            }
            int id = parseNodeId(nodeId);
            NodeIndex index = lastObservedNodes;
            if (index == null) {
                throw new IllegalStateException("请先使用最新自动截图中的节点编号");
            }
            int[] center = service.findLiveNodeCenter(index, id);
            if (center == null) {
                throw new IllegalStateException("节点已消失或不可点击，请重新观察屏幕");
            }
            requireTapAllowed(NormalizedCoordinates.toNormalized(center[0], displayWidth),
                    NormalizedCoordinates.toNormalized(center[1], displayHeight));
            Log.i(TAG, "touch node " + id + " at " + center[0] + "," + center[1]
                    + " display=" + displayWidth + "x" + displayHeight);
            shell.run(RootCommands.tap(center[0], center[1]), COMMAND_TIMEOUT_MS);
            return "已触屏点击节点 " + id;
        });
    }

    public String tap(double normalizedX, double normalizedY) {
        return guarded(() -> {
            requireValidCoordinate(normalizedX, normalizedY);
            int x = NormalizedCoordinates.toPixel(normalizedX, displayWidth);
            int y = NormalizedCoordinates.toPixel(normalizedY, displayHeight);
            requireTapAllowed(normalizedX, normalizedY);
            Log.i(TAG, "touch coordinate at " + x + "," + y
                    + " display=" + displayWidth + "x" + displayHeight);
            shell.run(RootCommands.tap(x, y), COMMAND_TIMEOUT_MS);
            return "已点击 (" + x + "," + y + ")";
        });
    }

    public String swipe(double x1, double y1, double x2, double y2) {
        return guarded(() -> {
            requireValidCoordinate(x1, y1);
            requireValidCoordinate(x2, y2);
            shell.run(RootCommands.swipe(
                    NormalizedCoordinates.toPixel(x1, displayWidth),
                    NormalizedCoordinates.toPixel(y1, displayHeight),
                    NormalizedCoordinates.toPixel(x2, displayWidth),
                    NormalizedCoordinates.toPixel(y2, displayHeight), 350), COMMAND_TIMEOUT_MS);
            return "已滑动";
        });
    }

    public String key(String key) {
        String normalized = key == null ? "" : key.toLowerCase(Locale.ROOT);
        ScreenSafety.checkKey(normalized);
        boolean escape = "home".equals(normalized) || "back".equals(normalized);
        return guarded(() -> {
            shell.run(RootCommands.key(normalized), COMMAND_TIMEOUT_MS);
            return "已按键 " + normalized;
        }, escape);
    }

    private String guarded(Action action) {
        return guarded(action, false);
    }

    private String guarded(Action action, boolean escapeFromSensitiveWindow) {
        if (token != null) {
            token.check();
        }
        if (!escapeFromSensitiveWindow) {
            assertSafeWindow();
        }
        if (budget == null || !budget.tryAction(clock.now())) {
            throw new IllegalStateException("本次任务屏幕操作预算已用完");
        }
        String result = action.run();
        lastObservation = null;
        lastObservationAtMs = 0L;
        try {
            Thread.sleep(250L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (token != null) {
            token.check();
        }
        return result;
    }

    /** Fail closed when nodes/package cannot be inspected; never blind-tap a system window. */
    private void assertSafeWindow() {
        ScreenAccessibilityService service = ScreenAccessibilityService.get();
        if (service == null) {
            throw new IllegalStateException("无障碍未开启，已停用屏幕动作以防止误操作系统设置");
        }
        ScreenSafety.checkPackageName(service.currentPackageName());
        NodeIndex current = service.observeNodes(displayWidth, displayHeight);
        for (NodeIndex.Node node : current.getNodes()) {
            ScreenSafety.checkNodeText(node.getText());
            ScreenSafety.checkNodeText(node.getDescription());
        }
    }

    private interface Action {
        String run();
    }

    /** Stops a model that keeps tapping the same unchanged target instead of trying a new approach. */
    private void requireTapAllowed(double normalizedX, double normalizedY) {
        if (!repeatTapGuard.allow(normalizedX, normalizedY)) {
            throw new IllegalStateException("同一位置已连续点击过，画面没有变化；请换一种做法或直接告诉用户结果");
        }
    }

    private void requireValidCoordinate(double x, double y) {
        if (!NormalizedCoordinates.isValid(x) || !NormalizedCoordinates.isValid(y)) {
            throw new IllegalStateException("坐标必须是 0-999 之间的数字");
        }
    }

    private String encodeForModel(byte[] capture, double[] region) {
        Bitmap bitmap = BitmapFactory.decodeByteArray(capture, 0, capture.length);
        if (bitmap == null) {
            throw new IllegalStateException("截图解码失败");
        }
        try {
            Bitmap source = bitmap;
            Bitmap cropped = null;
            if (region != null && region.length == 4) {
                requireValidCoordinate(region[0], region[1]);
                requireValidCoordinate(region[2], region[3]);
                int left = NormalizedCoordinates.toPixel(region[0], displayWidth);
                int top = NormalizedCoordinates.toPixel(region[1], displayHeight);
                int width = Math.max(1, NormalizedCoordinates.toPixel(region[2], displayWidth) - left);
                int height = Math.max(1, NormalizedCoordinates.toPixel(region[3], displayHeight) - top);
                cropped = Bitmap.createBitmap(bitmap, left, top,
                        Math.min(width, bitmap.getWidth() - left),
                        Math.min(height, bitmap.getHeight() - top));
                source = cropped;
            }
            int targetWidth = source.getWidth();
            int targetHeight = source.getHeight();
            if (targetWidth > SCREENSHOT_MAX_DIMENSION || targetHeight > SCREENSHOT_MAX_DIMENSION) {
                double scale = Math.min(
                        (double) SCREENSHOT_MAX_DIMENSION / targetWidth,
                        (double) SCREENSHOT_MAX_DIMENSION / targetHeight);
                targetWidth = Math.max(1, (int) Math.round(targetWidth * scale));
                targetHeight = Math.max(1, (int) Math.round(targetHeight * scale));
            }
            Bitmap scaled = Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true);
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            scaled.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, out);
            return "data:image/jpeg;base64,"
                    + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } finally {
            bitmap.recycle();
            // cropped/scaled bitmaps share the same pixel storage or are cheap GC handles;
            // the original bitmap recycle above releases the underlying allocation.
        }
    }

    private int parseNodeId(String nodeId) {
        if (nodeId == null || nodeId.trim().isEmpty()) {
            throw new IllegalStateException("缺少 node_id 或 x/y 坐标");
        }
        try {
            return Integer.parseInt(nodeId.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("node_id 必须是数字: " + nodeId);
        }
    }

    private String newScreenshotPath() {
        int sequence = SCREENSHOT_SEQUENCE.incrementAndGet() % 1_000_000;
        long unique = System.currentTimeMillis() * 1_000L + sequence % 1_000;
        return String.format(Locale.ROOT,
                "/data/local/tmp/lingxi_screen_bridge/screen_%d.jpg", unique);
    }
}
