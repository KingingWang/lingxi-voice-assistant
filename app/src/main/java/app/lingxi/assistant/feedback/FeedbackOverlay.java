package app.lingxi.assistant.feedback;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.Collections;
import java.util.List;

/** Accessibility-overlay host. It never starts an Activity and never owns business state. */
public final class FeedbackOverlay implements CaptureCoordinator.Host {
    private final AccessibilityService service;
    private final FeedbackController controller;
    private final FeedbackController.SettingsProvider settings;
    private final CaptureCoordinator coordinator;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WindowManager windows;
    private final int displayWidth;
    private final int displayHeight;

    private FeedbackView view;
    private RenderState desired = RenderState.NONE;
    private long renderedRevision = -1L;
    private int pageIndex;
    private List<SubtitlePolicy.Page> pages = Collections.emptyList();
    private Runnable pageAction;
    private int mountedWindowId = -1;
    private boolean mountFailed;

    public FeedbackOverlay(AccessibilityService service, FeedbackController controller,
                           FeedbackController.SettingsProvider settings,
                           CaptureCoordinator coordinator) {
        this.service = service;
        this.controller = controller;
        this.settings = settings;
        this.coordinator = coordinator;
        windows = (WindowManager) service.getSystemService(
                android.content.Context.WINDOW_SERVICE);
        android.util.DisplayMetrics metrics = service.getResources().getDisplayMetrics();
        displayWidth = metrics.widthPixels;
        displayHeight = metrics.heightPixels;
    }

    public boolean isMountFailed() {
        return mountFailed;
    }

    public void render(RenderState state) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(() -> render(state));
            return;
        }
        desired = state;
        if (!state.visible() || !settings.settings().enabled || !coordinator.canShow()) {
            removeImmediate();
            return;
        }
        if (state.revision != renderedRevision) {
            renderedRevision = state.revision;
            pageIndex = 0;
            preparePages(state);
        }
        showCurrentPage();
    }

    public void refresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post(this::refresh);
            return;
        }
        if (!settings.settings().enabled) {
            removeImmediate();
            return;
        }
        renderedRevision = -1L;
        render(desired);
    }

    @Override public void requestHide(long captureId) {
        runOnMain(() -> {
            // Page timers keep advancing while hidden; only the mounted window is removed.
            removeWindowOnly();
            // Two compositor frames are extra buffering only; removal is the actual signal.
            Choreographer.getInstance().postFrameCallback(first ->
                    Choreographer.getInstance().postFrameCallback(second ->
                            coordinator.confirmHidden(captureId)));
        });
    }

    @Override public void requestRestore(long captureId) {
        runOnMain(() -> {
            if (coordinator.canShow()) {
                render(desired);
            }
        });
    }

    public void destroy() {
        runOnMain(() -> {
            cancelPageTimer();
            removeImmediate();
            desired = RenderState.NONE;
            coordinator.clearHost(this);
        });
    }

    private void preparePages(RenderState state) {
        cancelPageTimer();
        pages = Collections.emptyList();
        if (state.mode != RenderState.Mode.SUBTITLE) {
            return;
        }
        FeedbackView measuring = view == null ? new FeedbackView(service) : view;
        FeedbackSettings preference = settings.settings();
        int textWidth = Math.max(1, (int) (displayWidth * 0.80f)
                - 2 * dp(24));
        pages = SubtitlePolicy.paginate(state.primary, textWidth, 3,
                preference.isExtended(),
                (text, ignored) -> measuring.lineCount(text, textWidth,
                        preference.subtitleSp()));
        if (!pages.isEmpty()) {
            scheduleNextPage();
        }
    }

    private void showCurrentPage() {
        FeedbackSettings preference = settings.settings();
        if (!coordinator.canShow()) {
            return;
        }
        if (desired.mode == RenderState.Mode.SUBTITLE) {
            if (pages.isEmpty()) {
                removeImmediate();
                return;
            }
            pageIndex = Math.min(pageIndex, pages.size() - 1);
            mount(view -> view.renderSubtitle(pages.get(pageIndex).text,
                    desired.secondary, preference.subtitleSp()));
            return;
        }
        if (desired.mode == RenderState.Mode.CARD && desired.weather != null) {
            mount(view -> view.renderWeather(desired.weather));
            return;
        }
        mount(view -> view.renderCapsule(desired.primary, desired.secondary));
    }

    private void scheduleNextPage() {
        cancelPageTimer();
        if (pages.isEmpty()) {
            return;
        }
        long revision = desired.revision;
        long generation = desired.generation;
        pageAction = () -> {
            pageAction = null;
            if (desired.revision != revision) {
                return;
            }
            if (pageIndex + 1 < pages.size()) {
                pageIndex++;
                showCurrentPage();
                scheduleNextPage();
                return;
            }
            controller.dismissIfCurrent(generation, revision);
        };
        main.postDelayed(pageAction, pages.get(pageIndex).durationMs);
    }

    private void cancelPageTimer() {
        if (pageAction != null) {
            main.removeCallbacks(pageAction);
            pageAction = null;
        }
    }

    private interface RenderAction {
        void render(FeedbackView target);
    }

    private void mount(RenderAction action) {
        try {
            if (view == null) {
                view = new FeedbackView(service);
            }
            action.render(view);
            FeedbackSettings preference = settings.settings();
            int width = desired.mode == RenderState.Mode.CAPSULE
                    ? WindowManager.LayoutParams.WRAP_CONTENT
                    : Math.max(1, (int) (displayWidth * 0.80f));
            WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                    width, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_SECURE,
                    PixelFormat.TRANSLUCENT);
            params.gravity = desired.mode == RenderState.Mode.CAPSULE
                    ? Gravity.TOP | Gravity.START : Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            params.setTitle("LingxiFeedback");
            int horizontal = (int) (displayWidth * 0.05f);
            int vertical = (int) (displayHeight * 0.05f);
            if (desired.mode == RenderState.Mode.CAPSULE) {
                params.x = horizontal;
                params.y = vertical;
            } else {
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                int bottom = (int) (displayHeight * 0.08f);
                params.y = preference.isTop() ? vertical
                        : Math.max(vertical, displayHeight - bottom - view.getMeasuredHeight());
            }
            if (view.getParent() == null) {
                windows.addView(view, params);
                registerWindow();
            } else {
                windows.updateViewLayout(view, params);
            }
            scheduleWindowRegistration(view);
            mountFailed = false;
        } catch (RuntimeException failure) {
            mountFailed = true;
            removeImmediate();
        }
    }

    private void registerWindow() {
        if (view == null) {
            return;
        }
        int[] location = new int[2];
        view.getLocationOnScreen(location);
        Rect overlayBounds = new Rect(location[0], location[1],
                location[0] + view.getWidth(), location[1] + view.getHeight());
        List<AccessibilityWindowInfo> available = service.getWindows();
        for (AccessibilityWindowInfo window : available) {
            try {
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) {
                    continue;
                }
                try {
                    CharSequence packageName = root.getPackageName();
                    if (packageName == null
                            || !service.getPackageName().contentEquals(packageName)) {
                        continue;
                    }
                } finally {
                    root.recycle();
                }
                Rect bounds = new Rect();
                window.getBoundsInScreen(bounds);
                boolean sameType = window.getType()
                        == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY;
                boolean sameBounds = Math.abs(bounds.left - overlayBounds.left) <= 4
                        && Math.abs(bounds.top - overlayBounds.top) <= 4
                        && Math.abs(bounds.right - overlayBounds.right) <= 4
                        && Math.abs(bounds.bottom - overlayBounds.bottom) <= 4;
                if (mountedWindowId < 0 && sameType && sameBounds && window.getId() >= 0) {
                    mountedWindowId = window.getId();
                    FeedbackWindowRegistry.register(service.getPackageName(), mountedWindowId,
                            SystemClock.elapsedRealtime());
                }
            } finally {
                window.recycle();
            }
        }
    }

    /** Window bounds and ids are reliable only after the newly mounted view was laid out. */
    private void scheduleWindowRegistration(FeedbackView target) {
        Choreographer.getInstance().postFrameCallback(first ->
                Choreographer.getInstance().postFrameCallback(second -> {
                    if (view == target && target.getParent() != null) {
                        registerWindow();
                    }
                }));
    }

    private void removeImmediate() {
        cancelPageTimer();
        removeWindowOnly();
    }

    private void removeWindowOnly() {
        if (view == null) {
            return;
        }
        if (mountedWindowId >= 0) {
            FeedbackWindowRegistry.unregister(mountedWindowId, SystemClock.elapsedRealtime());
            mountedWindowId = -1;
        }
        try {
            if (view.getParent() != null) {
                windows.removeViewImmediate(view);
            }
        } catch (RuntimeException ignored) {
            // A host that is already gone has no residual window to manage.
        }
        view.clearContent();
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                service.getResources().getDisplayMetrics()));
    }

    private void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            main.post(action);
        }
    }
}
