package app.lingxi.assistant.screen;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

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
    private static final long ACTION_SETTLE_MS = 250L;
    private static final long AWAIT_POLL_MS = 25L;
    private static final AtomicInteger SCREENSHOT_SEQUENCE = new AtomicInteger();

    public static final class Observation {
        private final NodeIndex nodes;
        private final int width;
        private final int height;
        private final String imageBase64;
        private final boolean accessibilityReady;
        private final String packageName;
        private final int windowId;
        private final boolean coverageComplete;

        Observation(NodeIndex nodes, int width, int height,
                    String imageBase64, boolean accessibilityReady, String packageName,
                    int windowId, boolean coverageComplete) {
            this.nodes = nodes;
            this.width = width;
            this.height = height;
            this.imageBase64 = imageBase64;
            this.accessibilityReady = accessibilityReady;
            this.packageName = packageName == null ? "" : packageName;
            this.windowId = windowId;
            this.coverageComplete = coverageComplete;
        }

        /** The foreground window identity when this frame was captured; actions bind to it. */
        public String getPackageName() {
            return packageName;
        }

        public int getWindowId() {
            return windowId;
        }

        /** False when the node scan hit its caps: coordinate targets are unverifiable. */
        public boolean isCoverageComplete() {
            return coverageComplete;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("width", width);
            map.put("height", height);
            map.put("accessibility", accessibilityReady ? "ready" : "unavailable");
            map.put("coverage", coverageComplete ? "complete" : "partial");
            map.put("nodes", nodes.toMapList(width, height));
            String actionHint = nodes.videoActionHint(width, height);
            if (!actionHint.isEmpty()) map.put("action_hint", actionHint);
            map.put("image", imageBase64);
            map.put("note", "点击优先用 node id；无节点时用 0-999 归一化坐标，不要用压缩图片像素；"
                    + "coverage=partial 时坐标点击会被拒绝");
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
    private LongSupplier remainingMs;
    private BooleanSupplier consumeAction;
    private NodeIndex lastObservedNodes;
    private Observation lastObservation;
    private long lastObservationAtMs;
    private final ScreenPulse.RepeatTapGuard repeatTapGuard = new ScreenPulse.RepeatTapGuard();

    public ScreenController(int displayWidth, int displayHeight) {
        this(displayWidth, displayHeight, new RootBridge(), SystemClock::elapsedRealtime);
    }

    ScreenController(int displayWidth, int displayHeight, RootBridge shell, Clock clock) {
        this.displayWidth = displayWidth;
        this.displayHeight = displayHeight;
        this.shell = shell;
        this.clock = clock;
    }

    /** Starts a new short task. Every screen action consumes one unit of the shared budget. */
    public void beginTask(CancelToken token) {
        beginTask(new ScreenBudget(clock.now()), token, null, null);
    }

    /**
     * Binds this controller to the owning task's shared budget: one deadline and one action
     * counter for the whole wake, so screen waits and actions can never outlive the task.
     */
    public void beginTask(CancelToken token, LongSupplier remainingMs,
                          BooleanSupplier consumeAction) {
        beginTask(null, token, remainingMs, consumeAction);
    }

    /** Invalidates queued bridge work immediately on a new wake. */
    public void cancel() {
        lastObservation = null;
        lastObservationAtMs = 0L;
        lastObservedNodes = null;
        shell.close();
    }

    public void extendForVideo() {
        ScreenBudget current = budget;
        if (current != null) current.extendForVideo();
    }

    /** Internal hook for the orchestrator's shared 20s / 5-action budget. */
    void beginTask(ScreenBudget budget, CancelToken token) {
        beginTask(budget, token, null, null);
    }

    private void beginTask(ScreenBudget budget, CancelToken token, LongSupplier remainingMs,
                           BooleanSupplier consumeAction) {
        this.budget = budget;
        this.token = token;
        this.remainingMs = remainingMs;
        this.consumeAction = consumeAction;
        this.lastObservedNodes = null;
        this.lastObservation = null;
        this.lastObservationAtMs = 0L;
        this.repeatTapGuard.reset();
    }

    /** Diagnostics hook for the maintenance UI: is the fixed-command bridge directory usable. */
    public static boolean isBridgeAvailable() {
        return RootBridge.isAvailable(RootBridge.defaultDirectory());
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
        // Fresh identity gate before anything else: unknown window or sensitive package
        // fails closed before a capture is even queued.
        ScreenAccessibilityService service = ScreenAccessibilityService.get();
        if (service == null) {
            throw new IllegalStateException("无障碍未开启，已停用屏幕截图以防止采集敏感窗口");
        }
        String capturedPackage = service.currentPackageName();
        int capturedWindow = service.currentWindowId();
        ScreenSafety.checkPackageName(capturedPackage);
        if (region == null && lastObservation != null
                && clock.now() - lastObservationAtMs < ScreenPulse.SCREENSHOT_REUSE_WINDOW_MS
                && capturedPackage.equals(lastObservation.getPackageName())
                && capturedWindow == lastObservation.getWindowId()) {
            Log.i(TAG, "reusing recent screenshot; ageMs="
                    + (clock.now() - lastObservationAtMs));
            return lastObservation;
        }
        // One fresh safety scan before the capture starts; the same index is reused for the
        // observation so a capture never serializes behind a second traversal.
        NodeIndex nodes = service.observeNodes(displayWidth, displayHeight);
        assertIndexSafe(nodes);
        if (!isSameWindow(capturedPackage, capturedWindow)) {
            throw new IllegalStateException("窗口已切换，取消采集");
        }
        long started = clock.now();
        String remotePath = newScreenshotPath();
        String image;
        try {
            if (token != null) {
                token.check();
            }
            image = encodeForModel(shell.runScreenshot(remotePath, SCREENSHOT_TIMEOUT_MS), region);
        } finally {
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
        // Pre-send binding re-check: package AND window id must still match the frame that
        // was scanned and captured; anything else is dropped instead of reaching the model.
        if (!isSameWindow(capturedPackage, capturedWindow)) {
            discardFrameCache();
            throw new IllegalStateException("截图期间窗口已切换，本次画面已丢弃，不会发送");
        }
        lastObservedNodes = nodes;
        Observation observation = new Observation(nodes, displayWidth, displayHeight, image,
                true, capturedPackage, capturedWindow, nodes.isCoverageComplete());
        if (region == null) {
            lastObservation = observation;
            lastObservationAtMs = clock.now();
        }
        Log.i(TAG, "observation timing: capture+encode=" + (clock.now() - started)
                + "ms actionableNodes=" + nodes.getNodes().size()
                + " coverage=" + (nodes.isCoverageComplete() ? "complete" : "partial"));
        return observation;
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
            requireBoundFrame();
            int x = NormalizedCoordinates.toPixel(normalizedX, displayWidth);
            int y = NormalizedCoordinates.toPixel(normalizedY, displayHeight);
            requireTargetVerifiable(x, y);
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
            requireBoundFrame();
            int startX = NormalizedCoordinates.toPixel(x1, displayWidth);
            int startY = NormalizedCoordinates.toPixel(y1, displayHeight);
            int endX = NormalizedCoordinates.toPixel(x2, displayWidth);
            int endY = NormalizedCoordinates.toPixel(y2, displayHeight);
            requireTargetVerifiable(startX, startY);
            requireTargetVerifiable(endX, endY);
            shell.run(RootCommands.swipe(startX, startY, endX, endY, 350), COMMAND_TIMEOUT_MS);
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
            assertObservationAllowed();
        }
        if (!tryConsumeAction()) {
            throw new IllegalStateException("本次任务屏幕操作预算已用完");
        }
        String result = action.run();
        lastObservation = null;
        lastObservationAtMs = 0L;
        lastObservedNodes = null;
        awaitChange(ACTION_SETTLE_MS);
        return result;
    }

    private boolean tryConsumeAction() {
        BooleanSupplier consumer = consumeAction;
        if (consumer != null) {
            return consumer.getAsBoolean();
        }
        return budget != null && budget.tryAction(clock.now());
    }

    /**
     * Waits until the window reports a change or {@code maxMs} passes, always bounded by the
     * owning task's remaining budget. Accessibility events are only a hint; the wait polls in
     * short slices, so a missing service degrades to the previous fixed settle time.
     */
    public void awaitChange(long maxMs) {
        long limit = Math.max(0L, maxMs);
        LongSupplier remaining = remainingMs;
        if (remaining != null) {
            limit = Math.min(limit, Math.max(0L, remaining.getAsLong()));
        }
        long startSequence = ScreenAccessibilityService.windowChangeSequence();
        long deadline = clock.now() + limit;
        while (clock.now() < deadline) {
            if (token != null) {
                token.check();
            }
            if (ScreenAccessibilityService.windowChangeSequence() != startSequence) {
                return;
            }
            try {
                Thread.sleep(AWAIT_POLL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CancelToken.CancelledException();
            }
        }
        if (token != null) {
            token.check();
        }
    }

    /**
     * Pre-upload gate used by the orchestrator right before a frame goes to the model: the
     * live window must still be safe, and the latest observation must still be bound to that
     * exact window (package + window id). A stale binding is discarded, never sent.
     */
    public void assertObservationAllowed() {
        if (token != null) {
            token.check();
        }
        ScreenAccessibilityService service = ScreenAccessibilityService.get();
        if (service == null) {
            throw new IllegalStateException("无障碍未开启，已停用屏幕观察以防止采集敏感窗口");
        }
        assertSafeWindow();
        Observation frame = lastObservation;
        if (frame == null || !isSameWindow(frame.getPackageName(), frame.getWindowId())) {
            discardFrameCache();
            throw new IllegalStateException("窗口已切换，最近一次画面绑定失效，已丢弃且不会上传");
        }
    }

    /** Fail closed when nodes/package cannot be inspected; never blind-tap a system window. */
    private void assertSafeWindow() {
        ScreenAccessibilityService service = ScreenAccessibilityService.get();
        if (service == null) {
            throw new IllegalStateException("无障碍未开启，已停用屏幕动作以防止误操作系统设置");
        }
        ScreenSafety.checkPackageName(service.currentPackageName());
        assertIndexSafe(service.observeNodes(displayWidth, displayHeight));
    }

    /** One shared content gate: credential text anywhere (including non-clickable labels)
     *  blocks the window; forbidden clickable targets block individually. */
    private static void assertIndexSafe(NodeIndex index) {
        if (index.hasStaticSensitiveText()) {
            throw new ScreenSafety.ScreenSafetyException(
                    "当前窗口包含扫码登录、支付、密码或验证码等敏感内容，已停止操作；"
                            + "请告知用户这一步需要本人处理");
        }
        for (NodeIndex.Node node : index.getNodes()) {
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

    /**
     * Coordinate actions must bind to the frame the model actually saw: without a fresh
     * observation, after the foreground window changed (package or window id), or when the
     * node scan could not cover the window, coordinates are unverifiable and rejected.
     */
    private void requireBoundFrame() {
        Observation frame = lastObservation;
        if (frame == null) {
            throw new IllegalStateException("没有最新画面绑定，禁止盲点坐标；请等待下一次自动截图");
        }
        if (!isSameWindow(frame.getPackageName(), frame.getWindowId())) {
            discardFrameCache();
            throw new IllegalStateException("画面已经切换，坐标绑定失效；请等待最新截图后再操作");
        }
        if (!frame.isCoverageComplete()) {
            throw new IllegalStateException(
                    "当前画面节点覆盖不完整，坐标目标无法核实；请改用节点编号，或如实说明无法完成");
        }
    }

    /** Rejects coordinate endpoints that land inside a login/QR/forbidden region. */
    private void requireTargetVerifiable(int pixelX, int pixelY) {
        NodeIndex index = lastObservedNodes;
        if (index != null && index.isSensitivePoint(pixelX, pixelY)) {
            throw new ScreenSafety.ScreenSafetyException(
                    "坐标落在登录、扫码或支付等敏感区域，已拒绝本次操作");
        }
    }

    private boolean isSameWindow(String observedPackage, int observedWindowId) {
        ScreenAccessibilityService service = ScreenAccessibilityService.get();
        if (service == null) {
            return false;
        }
        return observedWindowId >= 0 && ScreenPulse.isFrameUsable(observedPackage, service.currentPackageName())
                && observedWindowId == service.currentWindowId();
    }

    private void discardFrameCache() {
        lastObservation = null;
        lastObservationAtMs = 0L;
        lastObservedNodes = null;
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
