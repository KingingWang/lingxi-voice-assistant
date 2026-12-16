package app.lingxi.assistant.feedback;

import android.accessibilityservice.AccessibilityService;
import android.annotation.SuppressLint;
import android.app.KeyguardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.screen.ScreenAccessibilityService;
import app.lingxi.assistant.screen.ScreenController;

/** Process owner for the feedback controller and its single current overlay host. */
public final class FeedbackRuntime {
    public enum Diagnostic {
        DISABLED, WAITING_FOR_ACCESSIBILITY, AVAILABLE, MOUNT_FAILED, REMOVAL_FAILED
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CaptureCoordinator COORDINATOR = CaptureCoordinator.get();

    private static FeedbackController controller;
    // Process-owned current host only. attach/detach/stop clear it; no old Service is retained.
    @SuppressLint("StaticFieldLeak")
    private static FeedbackOverlay overlay;
    private static AppSettings settings;
    @SuppressLint("StaticFieldLeak")
    private static AccessibilityService host;
    private static long sessionId;

    private static FeedbackSink sink = FeedbackSink.NONE;

    /** Never look up a new session's controller from an old worker's posted callback. */
    private static final class SessionSink implements FeedbackSink {
        private final FeedbackController owner;

        SessionSink(FeedbackController owner) {
            this.owner = owner;
        }

        @Override public void emit(long generation, FeedbackEvent.Type type, String payload) {
            onMain(() -> {
                if (owner == controller) owner.emit(generation, type, payload);
            });
        }

        @Override public void emitWeather(long generation, FeedbackEvent.WeatherCard card) {
            onMain(() -> {
                if (owner == controller) owner.emitWeather(generation, card);
            });
        }

        @Override public void emitSpeech(long generation, FeedbackEvent.Type type,
                                         String payload, long speechId) {
            onMain(() -> {
                if (owner == controller) owner.emitSpeech(generation, type, payload, speechId);
            });
        }
    }

    private FeedbackRuntime() { }

    public static synchronized void start(Context context) {
        if (controller != null) {
            return;
        }
        settings = new AppSettings(context.getApplicationContext());
        sessionId = System.currentTimeMillis() ^ System.nanoTime();
        controller = new FeedbackController(sessionId, SystemClock::elapsedRealtime,
                FeedbackRuntime::schedule, settings::getFeedbackSettings,
                state -> {
                    FeedbackOverlay current = overlay;
                    if (current != null) {
                        current.render(state);
                    }
                });
        sink = new SessionSink(controller);
        ScreenController.installCaptureGate(timeoutMs -> {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                throw new IllegalStateException("cannot wait for window isolation on main");
            }
            return COORDINATOR.acquire(timeoutMs)::close;
        });
        ScreenController.installDiagnosticSink((stage, exceptionType, elapsedMs) ->
                android.util.Log.i("LingxiScreen", "observation stopped: stage=" + stage
                        + " type=" + exceptionType + " elapsedMs=" + elapsedMs));
        ScreenAccessibilityService connected = ScreenAccessibilityService.get();
        if (connected != null) {
            host = connected;
            overlay = new FeedbackOverlay(connected, controller, settings::getFeedbackSettings,
                    COORDINATOR);
            updateHost();
        }
    }

    public static synchronized void stop() {
        FeedbackOverlay current = overlay;
        overlay = null;
        host = null;
        if (current != null) {
            current.destroy();
        }
        if (controller != null) {
            controller.dismiss();
        }
        controller = null;
        sink = FeedbackSink.NONE;
        settings = null;
        // The process gate must also protect late work after a service restart.
        FeedbackWindowRegistry.clear();
    }

    public static synchronized void attach(ScreenAccessibilityService service) {
        start(service);
        if (host == service && overlay != null) {
            return;
        }
        FeedbackOverlay previous = overlay;
        controller.dismiss();
        if (previous != null) {
            previous.destroy();
        }
        host = service;
        overlay = new FeedbackOverlay(service, controller, settings::getFeedbackSettings,
                COORDINATOR);
        updateHost();
    }

    public static synchronized void detach(ScreenAccessibilityService service) {
        if (host != service) {
            return;
        }
        controller.dismiss();
        FeedbackOverlay current = overlay;
        overlay = null;
        host = null;
        if (current != null) {
            current.destroy();
        }
    }

    public static FeedbackSink sink() {
        return sink;
    }

    public static void begin(long generation) {
        onMain(() -> {
            FeedbackController current = controller;
            if (current == null) return;
            if (canDisplay() && settings.getFeedbackSettings().showsAnything()) {
                updateHost();
                current.begin(generation);
            } else {
                current.dismiss();
            }
        });
    }

    public static void dismiss() {
        onMain(() -> {
            FeedbackController current = controller;
            if (current != null) current.dismiss();
        });
    }

    public static void settingsChanged() {
        // A settings change can revoke echo or subtitles independently of the master switch.
        // Start with a clean state at the next wake, never re-render pre-change content.
        onMain(() -> {
            dismiss();
            updateHost();
        });
    }

    private static void updateHost() {
        COORDINATOR.setHost(settings != null && settings.getFeedbackSettings().showsAnything()
                ? overlay : null);
    }

    public static boolean isFeedbackEvent(CharSequence packageName, int windowId) {
        if (FeedbackWindowRegistry.isFeedbackEvent(packageName, windowId,
                SystemClock.elapsedRealtime())) return true;
        return overlay != null && host != null && packageName != null
                && host.getPackageName().contentEquals(packageName) && overlay.ownsWindow(windowId);
    }

    private static boolean canDisplay() {
        if (host == null || overlay == null || overlay.isMountFailed()
                || COORDINATOR.isQuarantined()) return false;
        PowerManager power = host.getSystemService(PowerManager.class);
        KeyguardManager lock = host.getSystemService(KeyguardManager.class);
        return power != null && power.isInteractive() && lock != null && !lock.isKeyguardLocked();
    }

    public static boolean canShowSubtitles(long generation) {
        return controller != null && controller.isActive(generation)
                && canDisplay() && settings.getFeedbackSettings().showsSubtitles();
    }

    public static Diagnostic diagnostic() {
        if (COORDINATOR.isQuarantined()) return Diagnostic.REMOVAL_FAILED;
        AppSettings current = settings;
        if (current == null || !current.getFeedbackSettings().showsAnything()) {
            return Diagnostic.DISABLED;
        }
        if (ScreenAccessibilityService.get() == null || overlay == null) {
            return Diagnostic.WAITING_FOR_ACCESSIBILITY;
        }
        return overlay.isMountFailed() ? Diagnostic.MOUNT_FAILED : Diagnostic.AVAILABLE;
    }

    private static FeedbackController.Cancellable schedule(Runnable action, long delayMs) {
        Runnable scheduled = action;
        MAIN.postDelayed(scheduled, delayMs);
        return () -> MAIN.removeCallbacks(scheduled);
    }

    private static void onMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            MAIN.post(action);
        }
    }
}
