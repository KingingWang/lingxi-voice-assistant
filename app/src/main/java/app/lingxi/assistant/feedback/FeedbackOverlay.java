package app.lingxi.assistant.feedback;

import android.accessibilityservice.AccessibilityService;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;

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
    private volatile boolean mountFailed;
    private boolean destroyed;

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
        if (destroyed) return;
        if (!state.visible() || mountFailed || !settings.settings().showsAnything()) {
            removeImmediate();
            return;
        }
        desired = state;
        try {
            if (!coordinator.canShow()) {
                removeWindowOnly();
                return;
            }
            if (state.revision != renderedRevision) {
                renderedRevision = state.revision;
                pageIndex = 0;
                preparePages(state);
            }
            showCurrentPage();
        } catch (RuntimeException failure) {
            mountFailed = true;
            removeImmediate();
        }
    }

    @Override public void requestHide(long captureId) {
        runOnMain(() -> {
            if (destroyed || !coordinator.isActive(captureId)) return;
            if (view == null) {
                coordinator.confirmHidden(this, captureId);
                return;
            }
            if (!removeWindowOnly()) return;
            // Frame callbacks are extra buffering, never proof of successful removal.
            Choreographer.getInstance().postFrameCallback(first ->
                    Choreographer.getInstance().postFrameCallback(second -> {
                        if (!destroyed && (view == null || !view.isAttachedToWindow())) {
                            coordinator.confirmHidden(this, captureId);
                        }
                    }));
        });
    }

    @Override public void requestRestore(long captureId) {
        runOnMain(() -> {
            if (!destroyed && coordinator.canShow()) {
                render(controller.currentState());
            }
        });
    }

    public void destroy() {
        runOnMain(() -> {
            destroyed = true;
            removeImmediate();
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
        int lines = state.secondary.isEmpty() ? 3 : 2;
        pages = SubtitlePolicy.paginate(state.primary, textWidth, lines,
                preference.isExtended(),
                (text, ignored) -> measuring.lineCount(text, textWidth,
                        preference.subtitleSp()));
        if (!pages.isEmpty()) {
            scheduleNextPage();
        }
    }

    private void showCurrentPage() {
        FeedbackSettings preference = settings.settings();
        if (destroyed || mountFailed || !coordinator.canShow()) {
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
            if (destroyed || desired.revision != revision) {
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
            } else {
                windows.updateViewLayout(view, params);
            }
            if (mountedWindowId < 0) scheduleWindowRegistration(view);
            mountFailed = false;
        } catch (RuntimeException failure) {
            mountFailed = true;
            removeImmediate();
        }
    }

    /** Android may send the window-added event before the first animation callback. */
    boolean ownsWindow(int id) {
        if (destroyed || id < 0 || view == null || !view.isAttachedToWindow()) return false;
        if (mountedWindowId < 0) registerOwnWindow();
        return id == mountedWindowId;
    }

    private void scheduleWindowRegistration(FeedbackView target) {
        target.postOnAnimation(() -> {
            if (destroyed || view != target || !target.isAttachedToWindow()
                    || mountedWindowId >= 0) return;
            registerOwnWindow();
        });
    }

    /** Only inspect our own attached View, even with screen sharing enabled. */
    private void registerOwnWindow() {
        AccessibilityNodeInfo ownNode = null;
        try {
            ownNode = view.createAccessibilityNodeInfo();
            if (ownNode == null || ownNode.getWindowId() < 0) return;
            mountedWindowId = ownNode.getWindowId();
            FeedbackWindowRegistry.register(service.getPackageName(), mountedWindowId,
                    SystemClock.elapsedRealtime());
        } catch (RuntimeException ignored) {
            // Unknown window events must continue to invalidate stale observations.
        } finally {
            if (ownNode != null) ownNode.recycle();
        }
    }

    private void removeImmediate() {
        cancelPageTimer();
        desired = RenderState.NONE;
        pages = Collections.emptyList();
        renderedRevision = -1L;
        removeWindowOnly();
    }

    private boolean removeWindowOnly() {
        if (view == null) {
            return true;
        }
        try {
            view.clearContent();
            if (view.getParent() != null) {
                windows.removeViewImmediate(view);
            }
            if (view.getParent() != null || view.isAttachedToWindow()) {
                throw new IllegalStateException("feedback window still attached");
            }
        } catch (RuntimeException failure) {
            mountFailed = true;
            cancelPageTimer();
            desired = RenderState.NONE;
            pages = Collections.emptyList();
            coordinator.removalFailed();
            return false;
        }
        if (mountedWindowId >= 0) {
            FeedbackWindowRegistry.unregister(mountedWindowId, SystemClock.elapsedRealtime());
            mountedWindowId = -1;
        }
        return true;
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
