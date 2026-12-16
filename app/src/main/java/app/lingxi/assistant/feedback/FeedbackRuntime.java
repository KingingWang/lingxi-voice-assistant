package app.lingxi.assistant.feedback;

import android.annotation.SuppressLint;
import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.screen.ScreenAccessibilityService;
import app.lingxi.assistant.screen.ScreenController;

/** Process owner for the feedback controller and its single current overlay host. */
public final class FeedbackRuntime {
    public enum Diagnostic {
        DISABLED, WAITING_FOR_ACCESSIBILITY, AVAILABLE, MOUNT_FAILED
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

    private static final FeedbackSink SINK = new FeedbackSink() {
        @Override public void emit(long generation, FeedbackEvent.Type type, String payload) {
            onMain(() -> {
                FeedbackController current = controller;
                if (current != null) current.emit(generation, type, payload);
            });
        }

        @Override public void emitWeather(long generation, FeedbackEvent.WeatherCard card) {
            onMain(() -> {
                FeedbackController current = controller;
                if (current != null) current.emitWeather(generation, card);
            });
        }

        @Override public void emitSpeech(long generation, FeedbackEvent.Type type,
                                         String payload, long speechId) {
            onMain(() -> {
                FeedbackController current = controller;
                if (current != null) current.emitSpeech(generation, type, payload, speechId);
            });
        }
    };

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
        ScreenController.installCaptureGate(timeoutMs -> {
            CaptureCoordinator.Lease lease = COORDINATOR.acquire(timeoutMs);
            return new ScreenController.CaptureLease() {
                @Override public void close() {
                    lease.close();
                }
            };
        });
        ScreenAccessibilityService connected = ScreenAccessibilityService.get();
        if (connected != null) {
            host = connected;
            overlay = new FeedbackOverlay(connected, controller, settings::getFeedbackSettings,
                    COORDINATOR);
            if (settings.getFeedbackSettings().enabled) {
                COORDINATOR.setHost(overlay);
            }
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
        settings = null;
        ScreenController.installCaptureGate(null);
        FeedbackWindowRegistry.clear();
    }

    public static synchronized void attach(ScreenAccessibilityService service) {
        start(service);
        if (host == service && overlay != null) {
            return;
        }
        FeedbackOverlay previous = overlay;
        if (previous != null) {
            previous.destroy();
        }
        host = service;
        overlay = new FeedbackOverlay(service, controller, settings::getFeedbackSettings,
                COORDINATOR);
        COORDINATOR.setHost(settings.getFeedbackSettings().enabled ? overlay : null);
        overlay.render(controller.currentState());
    }

    public static synchronized void detach(ScreenAccessibilityService service) {
        if (host != service) {
            return;
        }
        FeedbackOverlay current = overlay;
        overlay = null;
        host = null;
        if (current != null) {
            current.destroy();
        }
    }

    public static FeedbackSink sink() {
        return SINK;
    }

    public static void begin(long generation) {
        onMain(() -> {
            FeedbackController current = controller;
            if (current != null) current.begin(generation);
        });
    }

    public static void dismiss() {
        onMain(() -> {
            FeedbackController current = controller;
            if (current != null) current.dismiss();
        });
    }

    public static void settingsChanged() {
        onMain(() -> {
            FeedbackController current = controller;
            AppSettings currentSettings = settings;
            if (current == null || currentSettings == null) {
                return;
            }
            if (!currentSettings.getFeedbackSettings().enabled) {
                current.dismiss();
                COORDINATOR.setHost(null);
            } else if (overlay != null) {
                COORDINATOR.setHost(overlay);
            }
            FeedbackOverlay currentOverlay = overlay;
            if (currentOverlay != null) {
                currentOverlay.refresh();
            }
        });
    }

    public static boolean canShowSubtitles() {
        AppSettings current = settings;
        FeedbackOverlay currentOverlay = overlay;
        return current != null && current.getFeedbackSettings().showsSubtitles()
                && currentOverlay != null && !currentOverlay.isMountFailed();
    }

    public static Diagnostic diagnostic() {
        AppSettings current = settings;
        if (current == null || !current.getFeedbackSettings().enabled) {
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
