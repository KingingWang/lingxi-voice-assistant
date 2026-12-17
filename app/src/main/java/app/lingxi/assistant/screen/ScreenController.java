package app.lingxi.assistant.screen;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

import app.lingxi.assistant.feedback.CaptureCoordinator;
import app.lingxi.assistant.llm.CancelToken;

/**
 * Single entry point for screen observation and short screen automation.
 *
 * <p>Every model request owns exactly one fresh frame: {@link #observe()} streams an in-memory
 * screenshot from the root bridge (never a file) after a fresh safety node scan, and any
 * previous frame, node index and Base64 reference are dropped before the capture. Callers
 * decide reuse through {@link #canReuseObservation()}, release the uploaded image through
 * {@link #releaseImage()} and drop everything through {@link #clearObservation()}.
 *
 * <p>Flow per action: verify task is still active, consume the shared action budget, re-read
 * live node bounds (node taps), inject one fixed root command, then invalidate the frame the
 * action was based on so the orchestrator waits for the window and captures a fresh one.
 */
public final class ScreenController {
    private static final String TAG = "LingxiScreen";
    private static final int SCREENSHOT_MAX_DIMENSION = 1024;
    private static final int SCREENSHOT_JPEG_QUALITY = 72;
    private static final long COMMAND_TIMEOUT_MS = 4_000L;
    private static final long SCREENSHOT_TIMEOUT_MS = 6_000L;
    private static final long AWAIT_POLL_MS = 25L;
    /** A window event starts a short quiet period; the first event alone is not completion. */
    private static final long AWAIT_QUIET_MS = 250L;
    private static final long MAX_SETTLE_MS = 600L;
    /** Feedback must be confirmed hidden before the first target-window read. Activity/player
     *  transitions can briefly block the main thread beyond 150ms on the reviewed TV box. */
    private static final long CAPTURE_ISOLATION_TIMEOUT_MS = 400L;
    /** The vendor ASR overlay is transient; never publish it as the captured target. */
    private static final String SHARJECK_PACKAGE = "com.peasun.aispeech";
    private static final long ASR_OVERLAY_WAIT_POLL_MS = 50L;
    private static final long ASR_OVERLAY_WAIT_MAX_MS = 3_000L;
    private static final long WINDOW_READY_WAIT_POLL_MS = 50L;
    private static final long WINDOW_READY_WAIT_MAX_MS = 1_500L;
    /** Kept free on every capture so the model call still has time budget afterwards. */
    private static final long MODEL_RESERVE_MS = 1_500L;
    private static final long MIN_SCREENSHOT_TIMEOUT_MS = 1_000L;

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

        /** False after {@link ScreenController#releaseImage()}: the binding stays, the pixels go. */
        boolean hasImage() {
            return imageBase64 != null && !imageBase64.isEmpty();
        }

        /** Copy that keeps window binding and node index but drops the Base64 image reference. */
        Observation withoutImage() {
            return new Observation(nodes, width, height, null, accessibilityReady,
                    packageName, windowId, coverageComplete);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("width", width);
            map.put("height", height);
            map.put("accessibility", accessibilityReady ? "ready" : "unavailable");
            map.put("coverage", coverageComplete ? "complete" : "partial");
            map.put("nodes", nodes.toMapList(width, height));
            // Always present so every request has a stable schema; "" means no video hint.
            map.put("action_hint", nodes.videoActionHint(width, height));
            if (hasImage()) map.put("image", imageBase64);
            map.put("note", "点击优先用 node id；无节点时用 0-999 归一化坐标，不要用压缩图片像素；"
                    + "coverage=partial 时坐标点击会被拒绝");
            return map;
        }
    }

    public interface Clock {
        long now();
    }

    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /**
     * Process-wide hook that hides every feedback host before a real window read, capture or
     * action. The production implementation is installed by the feedback runtime; JVM tests
     * inject a deterministic gate. A failed gate stops the operation before any bridge command.
     */
    public interface CaptureGate {
        CaptureLease acquire(long timeoutMs);
    }

    public interface CaptureLease extends AutoCloseable {
        @Override void close();
    }

    private static final CaptureLease NO_ISOLATION = () -> { };
    private static volatile CaptureGate globalCaptureGate;
    /** Optional failure diagnostics; production logs stages only, JVM tests leave it unset. */
    private static volatile DiagnosticSink diagnosticSink;

    public interface DiagnosticSink {
        void stopped(String stage, String exceptionType, long elapsedMs);
    }

    public static void installDiagnosticSink(DiagnosticSink sink) {
        diagnosticSink = sink;
    }

    /** Installs the one process-wide feedback isolation gate; {@code null} restores no-op. */
    public static void installCaptureGate(CaptureGate gate) {
        globalCaptureGate = gate;
    }

    /**
     * Live window facts. The production implementation binds to the accessibility service
     * statics; unit tests inject a fake so frame lifecycle is testable on the JVM.
     */
    interface WindowSource {
        /** Foreground package, or {@code null} when the accessibility service is not running. */
        String packageName();

        int windowId();

        long changeSequence();

        NodeIndex nodes(int width, int height);

        int[] liveCenter(NodeIndex index, int id);
    }

    private static final class ServiceWindow implements WindowSource {
        @Override public String packageName() {
            ScreenAccessibilityService service = ScreenAccessibilityService.get();
            return service == null ? null : service.currentPackageName();
        }

        @Override public int windowId() {
            ScreenAccessibilityService service = ScreenAccessibilityService.get();
            return service == null ? -1 : service.currentWindowId();
        }

        @Override public long changeSequence() {
            return ScreenAccessibilityService.windowChangeSequence();
        }

        @Override public NodeIndex nodes(int width, int height) {
            ScreenAccessibilityService service = ScreenAccessibilityService.get();
            return service == null ? null : service.observeNodes(width, height);
        }

        @Override public int[] liveCenter(NodeIndex index, int id) {
            ScreenAccessibilityService service = ScreenAccessibilityService.get();
            return service == null ? null : service.findLiveNodeCenter(index, id);
        }
    }

    private final RootBridge shell;
    private final Clock clock;
    private final WindowSource window;
    private final CaptureGate captureGate;
    private final Sleeper sleeper;
    private final int displayWidth;
    private final int displayHeight;
    private ScreenBudget budget;
    private CancelToken token;
    private LongSupplier remainingMs;
    private BooleanSupplier consumeAction;
    private BooleanSupplier authorized = () -> true;
    private Runnable sensitiveWindow = () -> { };
    private long observationDeadlineMs = Long.MAX_VALUE;
    // Prefetch captures run on the controller's capture executor while the task worker reads
    // and releases frames, so all frame state is published through volatile fields.
    private volatile NodeIndex lastObservedNodes;
    private volatile Observation lastObservation;
    private volatile long lastObservationAtMs;
    private volatile long lastObservationSequence;
    private volatile long lastActionSequence;
    private final ScreenPulse.RepeatTapGuard repeatTapGuard = new ScreenPulse.RepeatTapGuard();

    public ScreenController(int displayWidth, int displayHeight) {
        this(displayWidth, displayHeight, new RootBridge(), SystemClock::elapsedRealtime);
    }

    ScreenController(int displayWidth, int displayHeight, RootBridge shell, Clock clock) {
        this(displayWidth, displayHeight, shell, clock, new ServiceWindow());
    }

    ScreenController(int displayWidth, int displayHeight, RootBridge shell, Clock clock,
                     WindowSource window) {
        this(displayWidth, displayHeight, shell, clock, window, null);
    }

    ScreenController(int displayWidth, int displayHeight, RootBridge shell, Clock clock,
                     WindowSource window, CaptureGate captureGate) {
        this(displayWidth, displayHeight, shell, clock, window, captureGate, Thread::sleep);
    }

    ScreenController(int displayWidth, int displayHeight, RootBridge shell, Clock clock,
                     WindowSource window, CaptureGate captureGate, Sleeper sleeper) {
        this.displayWidth = displayWidth;
        this.displayHeight = displayHeight;
        this.shell = shell;
        this.clock = clock;
        this.window = window;
        this.captureGate = captureGate;
        this.sleeper = sleeper;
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
        beginTask(token, remainingMs, consumeAction, () -> true, () -> { });
    }

    public void beginTask(CancelToken token, LongSupplier remainingMs,
                          BooleanSupplier consumeAction, BooleanSupplier authorized,
                          Runnable sensitiveWindow) {
        beginTask(null, token, remainingMs, consumeAction);
        this.authorized = authorized;
        this.sensitiveWindow = sensitiveWindow;
    }

    /** Invalidates queued bridge work immediately on a new wake. */
    public void cancel() {
        discardFrameCache();
        shell.close();
    }

    /** Native search marks the event position before its external command is dispatched. */
    public void markExternalAction() {
        lastActionSequence = window.changeSequence();
    }

    /** Event position captured inside the guarded action path, immediately before dispatch. */
    public long lastActionSequence() {
        return lastActionSequence;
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
        discardFrameCache();
        this.repeatTapGuard.reset();
    }

    /** Diagnostics hook for the maintenance UI: is the fixed-command bridge directory usable. */
    public static boolean isBridgeAvailable() {
        return RootBridge.isAvailable(RootBridge.defaultDirectory());
    }

    /**
     * Captures the single latest frame for the next model request: a fresh safety node scan
     * first, then an in-memory screenshot streamed from the root bridge. No file ever touches
     * the disk, and the previous frame, node index and Base64 reference are dropped before the
     * capture starts. Reuse inside one window is the caller's decision through
     * {@link #canReuseObservation()}; this method always returns a fresh capture.
     */
    public Observation observe() {
        return observe(Long.MAX_VALUE);
    }

    /** Bounds the complete capture, not only the future waiting for its result. */
    public Observation observe(long timeoutMs) {
        long previousDeadline = observationDeadlineMs;
        observationDeadlineMs = timeoutMs == Long.MAX_VALUE ? Long.MAX_VALUE
                : clock.now() + Math.max(0L, timeoutMs);
        try {
            return observeWithBudget();
        } finally {
            observationDeadlineMs = previousDeadline;
        }
    }

    private Observation observeWithBudget() {
        discardFrameCache();
        if (token != null) {
            token.check();
        }
        long observationStarted = clock.now();
        String stage = "isolation";
        CaptureLease isolation;
        try {
            isolation = acquireObservationIsolation();
        } catch (RuntimeException stopped) {
            reportObservationStopped(stage, stopped, observationStarted);
            throw stopped;
        }
        try {
            stage = "package";
            awaitSharjeckRecognizerRelease();
            // Fresh identity gate after isolation: unknown window or sensitive package
            // fails closed before a capture is even queued.
            String capturedPackage = awaitReadablePackage();
            stage = "window";
            int capturedWindow = window.windowId();
            ScreenSafety.checkPackageName(capturedPackage);
            // One fresh safety scan before the capture starts; the same index is reused for
            // the observation so a capture never serializes behind a second traversal.
            stage = "nodes_read";
            NodeIndex nodes = window.nodes(displayWidth, displayHeight);
            if (nodes == null) {
                stage = "nodes_empty";
                throw FrameCaptureException.of(FrameCaptureException.Reason.NODES_UNAVAILABLE,
                        "节点读取不可用，已停止截图");
            }
            stage = "nodes_safety";
            assertIndexSafe(nodes);
            if (!isSameWindow(capturedPackage, capturedWindow)) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_CHANGED,
                        "窗口已切换，取消采集");
            }
            long sequence = window.changeSequence();
            long started = clock.now();
            stage = "permission";
            checkObservationPermission();
            stage = "capture";
            String image = encodeForModel(shell.runScreenshot(screenshotTimeoutMs()));
            if (token != null) {
                token.check();
            }
            // Pre-send binding re-check: package AND window id must still match the frame that
            // was scanned and captured; anything else is dropped instead of reaching the model.
            stage = "binding";
            if (!isSameWindow(capturedPackage, capturedWindow)) {
                discardFrameCache();
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_CHANGED,
                        "截图期间窗口已切换，本次画面已丢弃，不会发送");
            }
            Observation observation = new Observation(nodes, displayWidth, displayHeight, image,
                    true, capturedPackage, capturedWindow, nodes.isCoverageComplete());
            publishObservation(observation, clock.now(), sequence);
            Log.i(TAG, "observation timing: capture+encode=" + (clock.now() - started)
                    + "ms nodes=" + nodes.getNodes().size()
                    + " coverage=" + (nodes.isCoverageComplete() ? "complete" : "partial")
                    + " totalMs=" + (clock.now() - observationStarted));
            return observation;
        } catch (ScreenSafety.ScreenSafetyException blocked) {
            sensitiveWindow.run();
            throw blocked;
        } catch (RuntimeException stopped) {
            // Stage names and exception types only: never log package/window content, node
            // text, screenshots, user speech or model payloads.
            reportObservationStopped(stage, stopped, observationStarted);
            throw stopped;
        } finally {
            // The screenshot stream is fully drained before this point, so feedback may be
            // restored without extending isolation into the later HTTP request.
            isolation.close();
        }
    }

    private void reportObservationStopped(String stage, RuntimeException stopped, long started) {
        DiagnosticSink sink = diagnosticSink;
        if (sink != null) {
            sink.stopped(stage, stopped.getClass().getSimpleName(), clock.now() - started);
        }
    }

    /**
     * The stock recognizer briefly owns a full-screen PHONE window. It contains no target
     * content and closes at the end of ASR, so wait for the underlying application instead of
     * capturing the recognizer or failing the first model frame. The wait is bounded by the
     * same remaining-task budget and never marks this package as safe for capture or actions.
     */
    private void awaitSharjeckRecognizerRelease() {
        long deadline = boundedObservationDeadline(ASR_OVERLAY_WAIT_MAX_MS);
        while (SHARJECK_PACKAGE.equals(window.packageName())) {
            checkPermission();
            if (token != null) token.check();
            if (clock.now() >= deadline || remainingMs != null && remainingMs.getAsLong() <= 0) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.RECOGNIZER_ACTIVE,
                        "语音识别窗口尚未退出，本次不采集画面");
            }
            try {
                sleeper.sleep(Math.min(ASR_OVERLAY_WAIT_POLL_MS,
                        Math.max(1L, deadline - clock.now())));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancelToken.CancelledException();
            }
        }
    }

    /** Activity transitions can briefly expose no accessibility root. Wait only for that
     * transient state; a real forbidden package still goes through ScreenSafety immediately. */
    private String awaitReadablePackage() {
        String packageName = window.packageName();
        if (packageName == null) {
            throw FrameCaptureException.of(
                    FrameCaptureException.Reason.ACCESSIBILITY_DISABLED,
                    "无障碍未开启，已停用屏幕截图以防止采集敏感窗口");
        }
        long deadline = boundedObservationDeadline(WINDOW_READY_WAIT_MAX_MS);
        while (packageName.trim().isEmpty()) {
            checkPermission();
            if (clock.now() >= deadline) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_NOT_READY,
                        "当前窗口尚未就绪，已暂停本次截图");
            }
            try {
                sleeper.sleep(Math.min(WINDOW_READY_WAIT_POLL_MS,
                        Math.max(1L, deadline - clock.now())));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new CancelToken.CancelledException();
            }
            packageName = window.packageName();
            if (packageName == null) {
                throw FrameCaptureException.of(
                        FrameCaptureException.Reason.ACCESSIBILITY_DISABLED,
                        "无障碍未开启，已停用屏幕截图以防止采集敏感窗口");
            }
        }
        return packageName;
    }

    /**
     * True only when the latest capture still holds its image, is bound to the unchanged
     * foreground window (package, window id and no window-change event since the capture) and
     * is younger than the reuse window. This lets an ASR-period prefetch frame serve the first
     * model request without a second capture; anything stale forces a fresh {@link #observe()}.
     */
    public boolean canReuseObservation() {
        Observation frame = lastObservation;
        if (frame == null || !frame.hasImage()) {
            return false;
        }
        if (clock.now() - lastObservationAtMs > ScreenPulse.SCREENSHOT_REUSE_WINDOW_MS) {
            return false;
        }
        CaptureLease isolation;
        try {
            isolation = acquireIsolation();
        } catch (CancelToken.CancelledException cancelled) {
            throw cancelled;
        } catch (RuntimeException unavailable) {
            // Never reuse a frame when the current target window cannot be read cleanly.
            return false;
        }
        try {
            if (clock.now() - lastObservationAtMs > ScreenPulse.SCREENSHOT_REUSE_WINDOW_MS
                    || window.changeSequence() != lastObservationSequence) {
                return false;
            }
            return isSameWindow(frame.getPackageName(), frame.getWindowId());
        } finally {
            isolation.close();
        }
    }

    /** Drops the whole frame: image, node index and window binding. Never throws. */
    public void clearObservation() {
        discardFrameCache();
    }

    /**
     * Drops only the uploaded Base64 image while the window binding, coverage flag and node
     * index stay, so a tap the model already committed to is still verified against the exact
     * frame it saw. After this, {@link #canReuseObservation()} is false: no image, no reuse.
     */
    public void releaseImage() {
        Observation frame = lastObservation;
        if (frame == null || !frame.hasImage()) {
            return;
        }
        lastObservation = frame.withoutImage();
    }

    /** Text-free page summary derived from the retained, already safety-scanned observation. */
    public ScreenFacts currentFacts() {
        Observation frame = lastObservation;
        if (frame == null) return null;
        return ScreenFacts.from(frame.nodes, frame.packageName, frame.windowId,
                frame.width, frame.height);
    }

    /**
     * Read-only local probe for a known inner-loop target. It scans and safety-checks the
     * current window without capturing pixels or publishing a reusable observation. A later
     * model frame and every action still go through the normal bound-screenshot path.
     */
    public ScreenFacts probeFacts() {
        if (token != null) token.check();
        CaptureLease isolation = acquireObservationIsolation();
        try {
            String packageName = window.packageName();
            if (packageName == null) {
                throw FrameCaptureException.of(
                        FrameCaptureException.Reason.ACCESSIBILITY_DISABLED,
                        "无障碍未开启，已停止本地页面探测");
            }
            if (packageName.trim().isEmpty()) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_NOT_READY,
                        "当前窗口尚未就绪，已暂停本地页面探测");
            }
            int windowId = window.windowId();
            ScreenSafety.checkPackageName(packageName);
            NodeIndex nodes = window.nodes(displayWidth, displayHeight);
            if (nodes == null) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.NODES_UNAVAILABLE,
                        "节点读取不可用，已停止本地页面探测");
            }
            assertIndexSafe(nodes);
            checkObservationPermission();
            if (!isSameWindow(packageName, windowId)) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_CHANGED,
                        "本地探测期间窗口已切换");
            }
            return ScreenFacts.from(nodes, packageName, windowId, displayWidth, displayHeight);
        } catch (ScreenSafety.ScreenSafetyException blocked) {
            sensitiveWindow.run();
            throw blocked;
        } finally {
            isolation.close();
        }
    }

    /**
     * Publishes one captured frame as the single latest observation. Package-private so unit
     * tests can install a frame without Android services; {@link #observe()} uses the same
     * path, so there is no test-only production logic.
     */
    void publishObservation(Observation observation, long atMs, long sequence) {
        lastObservedNodes = observation == null ? null : observation.nodes;
        lastObservation = observation;
        lastObservationAtMs = atMs;
        lastObservationSequence = sequence;
    }

    public String tapNode(String nodeId) {
        return guarded(() -> {
            if (window.packageName() == null) {
                throw new IllegalStateException("无障碍节点读取未开启，请改用坐标点击");
            }
            int id = parseNodeId(nodeId);
            NodeIndex index = lastObservedNodes;
            if (index == null) {
                throw new IllegalStateException("请先使用最新自动截图中的节点编号");
            }
            int[] center = window.liveCenter(index, id);
            if (center == null) {
                throw new IllegalStateException("节点已消失或不可点击，请重新观察屏幕");
            }
            requireTapAllowed(NormalizedCoordinates.toNormalized(center[0], displayWidth),
                    NormalizedCoordinates.toNormalized(center[1], displayHeight));
            Log.i(TAG, "touch node " + id + " at " + center[0] + "," + center[1]
                    + " display=" + displayWidth + "x" + displayHeight);
            checkPermission();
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
            checkPermission();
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
            checkPermission();
            shell.run(RootCommands.swipe(startX, startY, endX, endY, 350), COMMAND_TIMEOUT_MS);
            return "已滑动";
        });
    }

    public String key(String key) {
        String normalized = key == null ? "" : key.toLowerCase(Locale.ROOT);
        ScreenSafety.checkKey(normalized);
        // No key escapes the bound-frame gate: back/home are navigation, not a license to
        // act without a verified, safe window behind the frame the model saw.
        return guarded(() -> {
            checkPermission();
            shell.run(RootCommands.key(normalized), COMMAND_TIMEOUT_MS);
            return "已按键 " + normalized;
        });
    }

    private String guarded(Action action) {
        if (token != null) {
            token.check();
        }
        CaptureLease isolation = acquireIsolation();
        try {
            assertObservationAllowedNow();
            if (!tryConsumeAction()) {
                throw new IllegalStateException("本次任务执行时间已到");
            }
            lastActionSequence = window.changeSequence();
            String result = action.run();
            // Every action invalidates the frame it was based on; the orchestrator waits for
            // the window to settle and captures a fresh screenshot for the next model request,
            // so a later action can never be bound to a pre-action frame.
            discardFrameCache();
            return result;
        } catch (ScreenSafety.ScreenSafetyException blocked) {
            discardFrameCache();
            sensitiveWindow.run();
            throw blocked;
        } finally {
            isolation.close();
        }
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
        long observedSequence = window.changeSequence();
        long quietDeadline = Long.MAX_VALUE;
        long deadline = clock.now() + limit;
        while (clock.now() < deadline) {
            if (token != null) {
                token.check();
            }
            long sequence = window.changeSequence();
            if (sequence != observedSequence) {
                // A player may keep reporting progress indefinitely after changing pages.
                if (quietDeadline == Long.MAX_VALUE) {
                    deadline = Math.min(deadline, clock.now() + MAX_SETTLE_MS);
                }
                observedSequence = sequence;
                quietDeadline = Math.min(deadline, clock.now() + AWAIT_QUIET_MS);
            }
            if (clock.now() >= quietDeadline) {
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

    /** Uses the pre-dispatch sequence so an early window event cannot be missed. */
    public ConditionWaiter.Result awaitChangeSince(long beforeSequence, long maxMs) {
        long remaining = remainingMs == null ? maxMs : remainingMs.getAsLong();
        return ConditionWaiter.await(beforeSequence, maxMs, remaining,
                clock::now, window::changeSequence, Thread::sleep, token, null,
                this::checkPermission);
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
        CaptureLease isolation = acquireObservationIsolation();
        try {
            assertObservationAllowedNow();
        } catch (ScreenSafety.ScreenSafetyException blocked) {
            discardFrameCache();
            sensitiveWindow.run();
            throw blocked;
        } finally {
            isolation.close();
        }
    }

    private void assertObservationAllowedNow() {
        String currentPackage = window.packageName();
        if (currentPackage == null) {
            throw FrameCaptureException.of(
                    FrameCaptureException.Reason.ACCESSIBILITY_DISABLED,
                    "无障碍未开启，已停止上传画面");
        }
        if (currentPackage.trim().isEmpty()) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_NOT_READY,
                    "当前窗口尚未就绪，已停止上传画面");
        }
        ScreenSafety.checkPackageName(currentPackage);
        NodeIndex index = window.nodes(displayWidth, displayHeight);
        if (index == null) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.NODES_UNAVAILABLE,
                    "节点读取不可用，已停止上传画面");
        }
        assertIndexSafe(index);
        checkObservationPermission();
        Observation frame = lastObservation;
        if (frame == null || !isSameWindow(frame.getPackageName(), frame.getWindowId())) {
            discardFrameCache();
            throw FrameCaptureException.of(FrameCaptureException.Reason.WINDOW_CHANGED,
                    "窗口已切换，最近一次画面绑定失效，已丢弃且不会上传");
        }
    }

    private CaptureLease acquireObservationIsolation() {
        long remaining = remainingObservationMs();
        if (remaining <= 0L) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.DEADLINE_REACHED,
                    "screen deadline reached");
        }
        try {
            return acquireIsolation();
        } catch (CancelToken.CancelledException | SecurityException stopped) {
            throw stopped;
        } catch (CaptureCoordinator.IsolationException isolationFailed) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.ISOLATION_FAILED,
                    "feedback isolation was not confirmed", isolationFailed);
        } catch (FrameCaptureException failure) {
            throw failure;
        }
    }

    private void checkObservationPermission() {
        if (token != null) token.check();
        if (!authorized.getAsBoolean()) throw new SecurityException("screen permission revoked");
        if (remainingObservationMs() <= 0L) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.DEADLINE_REACHED,
                    "screen deadline reached");
        }
    }

    private CaptureLease acquireIsolation() {
        CaptureGate gate = captureGate != null ? captureGate : globalCaptureGate;
        long timeout = Math.min(CAPTURE_ISOLATION_TIMEOUT_MS, remainingObservationMs());
        if (timeout <= 0) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.DEADLINE_REACHED,
                    "screen deadline reached");
        }
        CaptureLease lease;
        try {
            lease = gate == null ? NO_ISOLATION : gate.acquire(timeout);
        } catch (CancelToken.CancelledException | SecurityException stopped) {
            throw stopped;
        } catch (CaptureCoordinator.IsolationException isolationFailed) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.ISOLATION_FAILED,
                    "feedback isolation was not confirmed", isolationFailed);
        } catch (RuntimeException isolationFailed) {
            // A host that cannot prove its window is hidden is a hard isolation failure,
            // never a transient screenshot race that may be retried.
            throw FrameCaptureException.of(FrameCaptureException.Reason.ISOLATION_FAILED,
                    "feedback isolation was not confirmed", isolationFailed);
        }
        try {
            // Revocation/new wake can race the UI acknowledgement. Don't even read the
            // window if that happened, and don't leak the suppression lease on failure.
            checkPermission();
            return lease;
        } catch (RuntimeException cancelled) {
            lease.close();
            throw cancelled;
        }
    }

    private void checkPermission() {
        if (token != null) token.check();
        if (!authorized.getAsBoolean()) throw new SecurityException("screen permission revoked");
        if (remainingObservationMs() <= 0L) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.DEADLINE_REACHED,
                    "screen deadline reached");
        }
    }

    private long boundedObservationDeadline(long maximumWaitMs) {
        long bounded = Math.min(maximumWaitMs, remainingObservationMs());
        return bounded == Long.MAX_VALUE ? Long.MAX_VALUE : clock.now() + bounded;
    }

    private long remainingObservationMs() {
        long remaining = observationDeadlineMs == Long.MAX_VALUE ? Long.MAX_VALUE
                : Math.max(0L, observationDeadlineMs - clock.now());
        if (remainingMs != null) {
            remaining = Math.min(remaining, Math.max(0L, remainingMs.getAsLong()));
        }
        return remaining;
    }

    /** Fail closed when nodes/package cannot be inspected; never blind-tap a system window. */
    private void assertSafeWindow() {
        String currentPackage = window.packageName();
        if (currentPackage == null) {
            throw new IllegalStateException("无障碍未开启，已停用屏幕动作以防止误操作系统设置");
        }
        if (currentPackage.trim().isEmpty()) {
            throw new IllegalStateException("当前窗口尚未就绪，已暂停屏幕动作");
        }
        ScreenSafety.checkPackageName(currentPackage);
        NodeIndex index = window.nodes(displayWidth, displayHeight);
        if (index == null) {
            throw new IllegalStateException("节点读取不可用，已停止屏幕动作");
        }
        assertIndexSafe(index);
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
        String currentPackage = window.packageName();
        if (currentPackage == null) {
            return false;
        }
        return observedWindowId >= 0
                && ScreenPulse.isFrameUsable(observedPackage, currentPackage)
                && observedWindowId == window.windowId();
    }

    private void discardFrameCache() {
        lastObservation = null;
        lastObservationAtMs = 0L;
        lastObservationSequence = 0L;
        lastObservedNodes = null;
    }

    /** Caps the streaming capture so a normal loop always keeps model time in reserve. */
    private long screenshotTimeoutMs() {
        long limit = SCREENSHOT_TIMEOUT_MS;
        if (observationDeadlineMs != Long.MAX_VALUE) {
            limit = Math.min(limit, remainingObservationMs());
        } else if (remainingMs != null) {
            limit = Math.min(limit, remainingMs.getAsLong() - MODEL_RESERVE_MS);
        }
        if (limit < MIN_SCREENSHOT_TIMEOUT_MS) {
            throw FrameCaptureException.of(FrameCaptureException.Reason.DEADLINE_REACHED,
                    "insufficient time for a complete screenshot");
        }
        return limit;
    }

    private String encodeForModel(byte[] capture) {
        String stage = "decode";
        Bitmap bitmap = null;
        Bitmap scaled = null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(capture, 0, capture.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.DECODE_FAILED,
                        "截图解码失败：不是有效图片");
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            // Sub-sample very large captures during decode so full-resolution pixels never
            // all live in memory; the exact fit happens after decode.
            int sampleSize = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sampleSize * 2)
                    >= SCREENSHOT_MAX_DIMENSION) {
                sampleSize *= 2;
            }
            options.inSampleSize = sampleSize;
            bitmap = BitmapFactory.decodeByteArray(capture, 0, capture.length, options);
            if (bitmap == null) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.DECODE_FAILED,
                        "截图解码失败");
            }
            stage = "encode";
            int targetWidth = bitmap.getWidth();
            int targetHeight = bitmap.getHeight();
            if (targetWidth > SCREENSHOT_MAX_DIMENSION || targetHeight > SCREENSHOT_MAX_DIMENSION) {
                double scale = Math.min(
                        (double) SCREENSHOT_MAX_DIMENSION / targetWidth,
                        (double) SCREENSHOT_MAX_DIMENSION / targetHeight);
                targetWidth = Math.max(1, (int) Math.round(targetWidth * scale));
                targetHeight = Math.max(1, (int) Math.round(targetHeight * scale));
            }
            scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!scaled.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, out)
                    || out.size() == 0) {
                throw FrameCaptureException.of(FrameCaptureException.Reason.ENCODE_FAILED,
                        "截图编码失败");
            }
            return "data:image/jpeg;base64,"
                    + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (FrameCaptureException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw FrameCaptureException.of("encode".equals(stage)
                            ? FrameCaptureException.Reason.ENCODE_FAILED
                            : FrameCaptureException.Reason.DECODE_FAILED,
                    "截图处理失败", failure);
        } finally {
            // Release every intermediate pixel buffer as early as possible: the frame only
            // lives in memory and the scaled copy owns a separate allocation.
            if (scaled != null && scaled != bitmap) {
                scaled.recycle();
            }
            if (bitmap != null) bitmap.recycle();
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
}
