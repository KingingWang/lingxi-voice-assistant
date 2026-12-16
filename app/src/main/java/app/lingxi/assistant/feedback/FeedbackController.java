package app.lingxi.assistant.feedback;

import java.util.ArrayList;
import java.util.List;

/** Pure state machine. All methods must be called on one serial thread. */
public final class FeedbackController implements FeedbackSink {
    public interface Clock {
        long now();
    }

    public interface Cancellable {
        void cancel();
    }

    public interface Scheduler {
        Cancellable schedule(Runnable action, long delayMs);
    }

    public interface SettingsProvider {
        FeedbackSettings settings();
    }

    public interface Listener {
        void render(RenderState state);
    }

    private static final long PROCESSING_DELAY_MS = 400L;
    private static final long ECHO_MS = 2_500L;
    private static final long NATIVE_RECEIPT_MS = 1_500L;
    private static final long ERROR_MS = 4_000L;
    private static final long FINISHED_FALLBACK_MS = 4_000L;

    private static final int PHASE_WAKING = 1;
    private static final int PHASE_READY = 2;
    private static final int PHASE_LISTENING = 3;
    private static final int PHASE_RECOGNIZED = 5;
    private static final int PHASE_TERMINAL = 100;

    private final long sessionId;
    private final Clock clock;
    private final Scheduler scheduler;
    private final SettingsProvider settings;
    private final Listener listener;
    private final List<Cancellable> timers = new ArrayList<>();

    private long activeGeneration = -1L;
    private long sequence;
    private long revision;
    private long processingToken;
    private long expiryToken;
    private long echoToken;
    private boolean terminal;
    private boolean finished;
    private boolean specific;
    private boolean expiryPending;
    private int phase;
    private String echo = "";
    private RenderState state = RenderState.NONE;

    public FeedbackController(long sessionId, Clock clock, Scheduler scheduler,
                              SettingsProvider settings, Listener listener) {
        this.sessionId = sessionId;
        this.clock = clock;
        this.scheduler = scheduler;
        this.settings = settings;
        this.listener = listener;
    }

    /** Only a real wake calls this. It immediately removes every previous visual. */
    public void begin(long generation) {
        cancelTimers();
        activeGeneration = generation;
        sequence = 0L;
        terminal = false;
        finished = false;
        specific = false;
        expiryPending = false;
        phase = 0;
        echo = "";
        publish(RenderState.Mode.NONE, "", "", null, 0L, false);
    }

    public boolean isActive(long generation) {
        return generation == activeGeneration;
    }

    public RenderState currentState() {
        return state;
    }

    /** Clears one finished subtitle revision without touching a newer wake or answer. */
    public void dismissIfCurrent(long generation, long revision) {
        if (generation != activeGeneration || revision != state.revision) {
            return;
        }
        cancelTimers();
        publish(RenderState.Mode.NONE, "", "", null, 0L, terminal);
    }

    /** Immediate removal for stop, settings-off, host destruction and service shutdown. */
    public void dismiss() {
        cancelTimers();
        activeGeneration = -1L;
        terminal = false;
        finished = false;
        specific = false;
        expiryPending = false;
        phase = 0;
        echo = "";
        publish(RenderState.Mode.NONE, "", "", null, 0L, false);
    }

    @Override public void emit(long generation, FeedbackEvent.Type type, String payload) {
        emitSpeech(generation, type, payload, 0L);
    }

    @Override public void emitWeather(long generation, FeedbackEvent.WeatherCard card) {
        accept(generation, FeedbackEvent.Type.WEATHER_READY, "", card, 0L);
    }

    @Override public void emitSpeech(long generation, FeedbackEvent.Type type,
                                    String payload, long speechId) {
        accept(generation, type, payload, null, speechId);
    }

    private void accept(long generation, FeedbackEvent.Type type, String payload,
                        FeedbackEvent.WeatherCard weather, long speechId) {
        if (activeGeneration < 0 || generation != activeGeneration || type == null) {
            return;
        }
        FeedbackEvent event = new FeedbackEvent(sessionId, generation, ++sequence, type,
                clock.now(), payload, weather, speechId);
        if (type == FeedbackEvent.Type.DISMISS) {
            dismiss();
            return;
        }
        if (finished && !isTerminal(type)) {
            return;
        }
        if (terminal) {
            return;
        }
        FeedbackSettings preference = settings.settings();
        if (!preference.enabled) {
            publish(RenderState.Mode.NONE, "", "", null, event.speechId, false);
            return;
        }
        switch (event.type) {
            case WAKING:
                if (state.mode != RenderState.Mode.NONE || !advance(PHASE_WAKING)) {
                    break;
                }
                specific = false;
                status(preference, "已唤醒", event.speechId, false, 0L);
                break;
            case READY:
                if (advance(PHASE_READY)) {
                    status(preference, "我在听，您说", event.speechId, false, 0L);
                }
                break;
            case LISTENING:
                if (advance(PHASE_LISTENING)) {
                    status(preference, "正在听", event.speechId, false, 0L);
                }
                break;
            case ASR_RETRY:
                if (phase < PHASE_RECOGNIZED) {
                    // The next attempt is allowed to become ready and start listening again.
                    phase = PHASE_WAKING;
                    status(preference, "没听清，请再说一次", event.speechId, false, 0L);
                }
                break;
            case ECHO:
                if (advance(PHASE_RECOGNIZED)) {
                    showEcho(preference, event.payload, generation);
                }
                break;
            case PROCESSING:
                if (advance(PHASE_RECOGNIZED)) {
                    scheduleProcessing(generation);
                }
                break;
            case QUERY_WEATHER:
                scheduleQuery(generation, "正在查天气");
                break;
            case QUERY_NEWS:
                scheduleQuery(generation, "正在找新闻");
                break;
            case QUERY_DONE:
                cancelProcessing();
                specific = false;
                status(preference, "正在整理回答", event.speechId, false, 0L);
                break;
            case WEATHER_READY:
                cancelProcessing();
                specific = true;
                expiryToken++;
                expiryPending = false;
                if (preference.subtitles && event.weather != null) {
                    publish(RenderState.Mode.CARD, "", "", event.weather, event.speechId, false);
                } else {
                    status(preference, "天气已查到", event.speechId, false, 0L);
                }
                break;
            case NATIVE_SENT:
                cancelProcessing();
                specific = true;
                String safeReceipt = FeedbackPrivacy.answer(event.payload);
                String receipt = safeReceipt.isEmpty() ? "指令已交给夏杰" : safeReceipt;
                status(preference, receipt, event.speechId, false, NATIVE_RECEIPT_MS);
                break;
            case WAIT_SCREEN:
                cancelProcessing();
                specific = true;
                status(preference, "正在等待画面变化", event.speechId, false, 0L);
                break;
            case CHECK_SCREEN:
                cancelProcessing();
                specific = true;
                status(preference, "正在核对画面", event.speechId, false, 0L);
                break;
            case SLOW:
                if (!specific) {
                    status(preference, "还在处理，请稍等", event.speechId, false, 0L);
                }
                break;
            case ANSWER:
                answer(preference, event.payload, "灵犀回答", event.speechId, false);
                break;
            case REPEAT:
                answer(preference, event.payload, "刚才的回答", event.speechId, false);
                break;
            case VOICE_UNAVAILABLE:
                voiceUnavailable(preference, event.payload, event.speechId);
                break;
            case NO_SPEECH:
                terminalStatus(preference, "没听清，请再叫我一次", event.speechId);
                break;
            case ASR_FAILED:
                terminalStatus(preference, "识别暂不可用，请稍后再试", event.speechId);
                break;
            case FAILED:
                terminalStatus(preference, "这次没能完成，请再试一次", event.speechId);
                break;
            case REJECTED:
                terminalStatus(preference, "这个操作需要您手动完成", event.speechId);
                break;
            case TIMEOUT:
                terminalStatus(preference, "等待时间太长，已停止", event.speechId);
                break;
            case UNCONFIRMED:
                terminalStatus(preference, "指令已发出，没能确认结果", event.speechId);
                break;
            case TASK_FINISHED:
                finished = true;
                cancelProcessing();
                if (!terminal && state.visible() && !expiryPending) {
                    scheduleExpiry(activeGeneration, FINISHED_FALLBACK_MS);
                }
                break;
            default:
                break;
        }
    }

    private void showEcho(FeedbackSettings preference, String payload, long generation) {
        if (!preference.status || !preference.echo) {
            return;
        }
        String safe = FeedbackPrivacy.echo(payload);
        if (safe.isEmpty()) {
            return;
        }
        echo = safe;
        long token = ++echoToken;
        schedule(() -> {
            if (generation == activeGeneration && token == echoToken) {
                echo = "";
                repaintCurrent();
            }
        }, ECHO_MS);
        repaintCurrent();
    }

    private static boolean isTerminal(FeedbackEvent.Type type) {
        switch (type) {
            case ANSWER:
            case VOICE_UNAVAILABLE:
            case REPEAT:
            case NO_SPEECH:
            case ASR_FAILED:
            case FAILED:
            case REJECTED:
            case TIMEOUT:
            case UNCONFIRMED:
                return true;
            default:
                return false;
        }
    }

    private void scheduleProcessing(long generation) {
        scheduleStatus(generation, "正在处理", PROCESSING_DELAY_MS);
    }

    private void scheduleQuery(long generation, String text) {
        specific = true;
        scheduleStatus(generation, text, 150L);
    }

    private void scheduleStatus(long generation, String text, long delayMs) {
        cancelProcessing();
        long token = ++processingToken;
        schedule(() -> {
            if (generation != activeGeneration || token != processingToken || terminal || finished) {
                return;
            }
            status(settings.settings(), text, 0L, false, 0L);
        }, delayMs);
    }

    private void answer(FeedbackSettings preference, String payload, String label,
                        long speechId, boolean voiceUnavailable) {
        cancelTimers();
        echo = "";
        expiryPending = false;
        terminal = true;
        phase = PHASE_TERMINAL;
        specific = true;
        String safe = FeedbackPrivacy.answer(payload);
        if (safe.isEmpty()) {
            safe = FeedbackPrivacy.RECEIVED;
        }
        if (preference.subtitles) {
            String secondary = voiceUnavailable ? "语音暂不可用，请看屏幕" : label;
            publish(RenderState.Mode.SUBTITLE, safe, secondary, null, speechId, true);
            // If no window could be mounted, the Android page timer will never fire.
            scheduleExpiry(activeGeneration, SubtitlePolicy.MAX_TOTAL_MS);
        } else if (preference.status) {
            publish(RenderState.Mode.CAPSULE,
                    voiceUnavailable ? "语音暂不可用" : label,
                    "", null, speechId, true);
            scheduleExpiry(activeGeneration, ERROR_MS);
        } else {
            publish(RenderState.Mode.NONE, "", "", null, speechId, true);
        }
    }

    private void voiceUnavailable(FeedbackSettings preference, String payload, long speechId) {
        String safe = FeedbackPrivacy.answer(payload);
        if (safe.isEmpty()) {
            terminalStatus(preference, "语音暂不可用", speechId);
            return;
        }
        answer(preference, safe, "灵犀回答", speechId, true);
    }

    private void terminalStatus(FeedbackSettings preference, String text, long speechId) {
        cancelTimers();
        echo = "";
        terminal = true;
        phase = PHASE_TERMINAL;
        specific = true;
        status(preference, text, speechId, true, ERROR_MS);
    }

    private void status(FeedbackSettings preference, String text, long speechId,
                        boolean terminalState, long expiryMs) {
        expiryToken++;
        expiryPending = false;
        if (!preference.status) {
            publish(RenderState.Mode.NONE, "", "", null, speechId, terminalState);
            return;
        }
        publish(RenderState.Mode.CAPSULE, text, echo, null, speechId, terminalState);
        if (expiryMs > 0L) {
            scheduleExpiry(activeGeneration, expiryMs);
        }
    }

    private void scheduleExpiry(long generation, long delayMs) {
        long token = ++expiryToken;
        expiryPending = true;
        schedule(() -> {
            if (generation == activeGeneration && token == expiryToken) {
                expiryPending = false;
                publish(RenderState.Mode.NONE, "", "", null, 0L, terminal);
            }
        }, delayMs);
    }

    private void repaintCurrent() {
        if (state.mode == RenderState.Mode.CAPSULE) {
            publish(state.mode, state.primary, echo, state.weather, state.speechId, state.terminal);
        }
    }

    private void publish(RenderState.Mode mode, String primary, String secondary,
                         FeedbackEvent.WeatherCard weather, long speechId, boolean terminalState) {
        state = new RenderState(mode, primary, secondary, weather, activeGeneration,
                ++revision, speechId, terminalState);
        if (listener != null) {
            listener.render(state);
        }
    }

    private void cancelProcessing() {
        processingToken++;
    }

    /** ASR phases never regress inside one wake, even when vendor callbacks arrive late. */
    private boolean advance(int value) {
        if (value < phase) {
            return false;
        }
        phase = value;
        return true;
    }

    private void schedule(Runnable action, long delayMs) {
        Cancellable cancellable = scheduler.schedule(action, delayMs);
        if (cancellable != null) {
            timers.add(cancellable);
            while (timers.size() > 12) {
                timers.remove(0).cancel();
            }
        }
    }

    private void cancelTimers() {
        for (Cancellable timer : timers) {
            timer.cancel();
        }
        timers.clear();
        processingToken++;
        expiryToken++;
        echoToken++;
    }
}
