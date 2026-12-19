package app.lingxi.assistant.assistant;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.config.ConversationHistory.Source;
import app.lingxi.assistant.feedback.FeedbackEvent;
import app.lingxi.assistant.feedback.FeedbackPrivacy;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.BuildConfig;

import java.util.concurrent.Future;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/** One wake owns its credentials, time, screen, and history of irreversible submissions. */
final class TaskSession {
    enum Effect { NONE, REJECTED, UNKNOWN, SENT, VERIFIED, INFO }
    enum Phase { RUNNING, FINALIZING, DONE, CANCELLED }

    final long generation;
    final AppSettings.Snapshot settings;
    final CancelToken token = new CancelToken();
    final CancelToken finalToken = new CancelToken();
    final LongSupplier clock;
    final LoopMode loopMode;
    final TaskNotebook notebook;
    final NativeSearchGate nativeSearches;
    final TaskMetrics metrics = new TaskMetrics();
    volatile TaskBudget budget;
    private Phase phase = Phase.RUNNING;
    private int sideEffectsInFlight;
    Future<?> worker, finalWork, timeout, reminder;
    volatile TaskRunner runner;
    volatile String user;
    volatile Effect effect = Effect.NONE;
    final boolean visual;
    boolean confirmationOnly, completed;
    boolean review, reviewAnnounced;
    boolean privateReply;
    boolean submitted;
    boolean reviewOnly;
    boolean dispatchUnknown;
    boolean blockedAny;
    FeedbackEvent.Type outcome;
    static final String TOOL_PREFIX = "工具结果（仅供参考）：";
    static final String CONTEXT_NOTE_PREFIX = "执行摘要（仅供参考）：";
    int nativeCalls;
    private String toolSummary = "";
    private String informationSummary = "";
    private final List<String> contextFacts = new ArrayList<>();
    private int screenActionCount;
    private boolean memorySaved;

    TaskSession(long generation, AppSettings.Snapshot settings, LongSupplier clock) {
        this(generation, settings, clock, LoopMode.parse(BuildConfig.LOOP_MODE),
                new NativeSearchGate(clock));
    }

    TaskSession(long generation, AppSettings.Snapshot settings, LongSupplier clock,
                NativeSearchGate nativeSearches) {
        this(generation, settings, clock, LoopMode.parse(BuildConfig.LOOP_MODE), nativeSearches);
    }

    TaskSession(long generation, AppSettings.Snapshot settings, LongSupplier clock, LoopMode mode) {
        this(generation, settings, clock, mode, new NativeSearchGate(clock));
    }

    TaskSession(long generation, AppSettings.Snapshot settings, LongSupplier clock, LoopMode mode,
                NativeSearchGate nativeSearches) {
        this.generation = generation;
        this.settings = settings;
        this.visual = settings.screenEnabled;
        this.clock = clock;
        this.loopMode = mode == null ? LoopMode.BASELINE : mode;
        this.notebook = new TaskNotebook(generation);
        this.nativeSearches = nativeSearches == null ? new NativeSearchGate(clock) : nativeSearches;
    }

    long remaining() {
        TaskBudget current = budget;
        // A speculative capture runs during ASR, before the command deadline starts.
        return current == null ? 0L : current.remainingMs(clock.getAsLong());
    }

    long finalRemaining() {
        TaskBudget current = budget;
        return current == null ? 0L
                : Math.max(0L, current.finalDeadlineMs() - clock.getAsLong());
    }

    void check() {
        token.check();
        if (remaining() <= 0) throw new Expired();
    }

    void checkFinal() {
        finalToken.check();
        if (phase != Phase.FINALIZING || finalRemaining() <= 0L) throw new Expired();
    }

    synchronized boolean beginFinalization() {
        if (phase != Phase.RUNNING) return false;
        phase = Phase.FINALIZING;
        if (sideEffectsInFlight > 0) {
            // A dispatch that started before D may still return after the freeze. Its late
            // callback must never turn an uncertain side effect into a completed one.
            dispatchUnknown = true;
            effect = Effect.UNKNOWN;
        }
        token.cancel();
        return true;
    }

    synchronized boolean completeRunning() {
        if (phase != Phase.RUNNING || remaining() <= 0L || sideEffectsInFlight > 0) return false;
        phase = Phase.DONE;
        return true;
    }

    synchronized boolean completeFinal() {
        if (phase != Phase.FINALIZING) return false;
        phase = Phase.DONE;
        return true;
    }

    synchronized void cancel() {
        phase = Phase.CANCELLED;
        token.cancel();
        finalToken.cancel();
    }

    synchronized Phase phase() { return phase; }

    /** Marks the exact dispatch boundary of an irreversible or externally visible call. */
    synchronized void beginSideEffect() {
        token.check();
        if (phase != Phase.RUNNING || remaining() <= 0L) throw new Expired();
        sideEffectsInFlight++;
    }

    /**
     * Closes one dispatch boundary. A callback that arrives after D is deliberately treated
     * as unknown; a callback after finalization/cancellation cannot mutate the frozen task.
     */
    synchronized void endSideEffect(boolean delivered) {
        endSideEffect(delivered, true);
    }

    synchronized void endSideEffect(boolean delivered, boolean marksSubmitted) {
        if (sideEffectsInFlight > 0) sideEffectsInFlight--;
        if (!delivered || phase != Phase.RUNNING) return;
        if (remaining() > 0L) {
            if (marksSubmitted) submitted = true;
        } else {
            dispatchUnknown = true;
            effect = Effect.UNKNOWN;
        }
    }

    /** Retain just the latest known outcome, never the tool call, image or node binding. */
    void result(Effect outcome, String text) {
        effect = merge(effect, outcome);
        boolean image = ExecutionPolicy.containsImageData(text);
        // NewsService puts source links on separate lines. Keep them in the model's tool
        // message, but check the complete, untruncated local summary without these lines.
        if (outcome == Effect.INFO && text != null && text.indexOf('\n') >= 0) {
            text = text.replaceAll("(?m)^https?://\\S+$", "").replaceAll("\\n+", " ");
        }
        privateReply |= image || FeedbackPrivacy.isSensitive(text);
        if (!image && outcome == Effect.INFO && text != null && !text.trim().isEmpty()) {
            String spoken = ExecutionPolicy.speech(text);
            if (!spoken.isEmpty() && !informationSummary.contains(spoken)) {
                informationSummary = informationSummary.isEmpty() ? spoken
                        : informationSummary + "；" + spoken;
            }
        }
        if (!image && outcome != Effect.INFO) {
            String spoken = ExecutionPolicy.speech(text);
            if (!spoken.isEmpty() && !toolSummary.contains(spoken)) {
                String combined = toolSummary.isEmpty() ? spoken : toolSummary + "；" + spoken;
                toolSummary = combined.length() <= 240 ? combined : combined.substring(0, 240) + "……";
            }
        }
    }

    /** A deterministic local rejection never erases an earlier submission or result. */
    void rejected() {
        blockedAny = true;
        effect = merge(effect, Effect.REJECTED);
    }

    /** Delivery or completion is uncertain; this dominates every later successful receipt. */
    void unknown() {
        dispatchUnknown = true;
        effect = merge(effect, Effect.UNKNOWN);
    }

    private static Effect merge(Effect previous, Effect next) {
        return priority(next) > priority(previous) ? next : previous;
    }

    private static int priority(Effect value) {
        if (value == Effect.UNKNOWN) return 5;
        if (value == Effect.SENT) return 4;
        if (value == Effect.VERIFIED) return 3;
        if (value == Effect.INFO) return 2;
        if (value == Effect.REJECTED) return 1;
        return 0;
    }

    String historyReply(String reply) {
        // Cancellation, an uncertain side effect and a deterministic rejection dominate a
        // later `completed` flag. A late model answer must never make such a task repeatable.
        if (phase == Phase.CANCELLED || token.isCancelled()
                || dispatchUnknown || effect == Effect.UNKNOWN
                || blockedAny || effect == Effect.REJECTED) {
            return "";
        }
        // Image data or sensitive text makes the whole task private. This dominates a
        // terminal model answer and any earlier textual receipt, so neither can cross
        // into the next request after the task has been marked private.
        if (privateReply) return "";
        if (completed) return reply;
        if (!informationSummary.isEmpty() && !privateReply) return TOOL_PREFIX + informationSummary;
        return toolSummary.isEmpty() ? "" : TOOL_PREFIX + toolSummary;
    }

    synchronized void recordNativeFact(String command, boolean suppressed) {
        if (suppressed) {
            addFact("夏杰搜索已在处理（未重复发送）");
            return;
        }
        if (command == null) return;
        String cleaned = command.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty() || ExecutionPolicy.containsImageData(cleaned)
                || FeedbackPrivacy.isSensitive(cleaned)) {
            return;
        }
        addFact("夏杰「" + truncateCodePoints(cleaned, 32) + "」（结果未核实）");
    }

    synchronized void recordWeatherFact(String day) {
        String label = weatherDayLabel(day);
        addFact(label.isEmpty() ? "查天气" : "查天气(" + label + ")");
    }

    synchronized void recordNewsFact() {
        addFact("查新闻");
    }

    synchronized void recordMemoryFact() {
        memorySaved = true;
    }

    synchronized void recordScreenFact() {
        screenActionCount++;
    }

    synchronized void recordMcpFact(String toolName) {
        String safe = toolName == null ? "" : toolName.trim();
        if (safe.isEmpty() || !safe.matches("[a-zA-Z0-9_.-]{1,64}")
                || FeedbackPrivacy.isSensitive(safe)) {
            addFact("调用扩展（已发送，未核实）");
            return;
        }
        addFact("扩展「" + safe + "」（已发送，未核实）");
    }

    private void addFact(String fact) {
        if (fact == null || fact.isEmpty() || contextFacts.contains(fact)) return;
        if (contextFacts.size() < 6) {
            contextFacts.add(fact);
        }
    }

    /** Bounded, sanitized local tool-fact summary for later model context only; never spoken. */
    synchronized String historyContextNote() {
        if (privateReply || phase == Phase.CANCELLED || token.isCancelled()
                || dispatchUnknown || effect == Effect.UNKNOWN
                || blockedAny || effect == Effect.REJECTED) {
            return "";
        }
        List<String> items = new ArrayList<>(contextFacts);
        if (memorySaved) items.add("已保存偏好");
        if (screenActionCount > 0) items.add("屏幕操作" + screenActionCount + "次（未核实）");
        if (items.isEmpty()) return "";
        StringBuilder note = new StringBuilder();
        for (String item : items) {
            if (note.length() > 0) note.append('；');
            note.append(item);
        }
        String value = truncateCodePoints(note.toString(), 160);
        return FeedbackPrivacy.isSensitive(value) ? "" : value;
    }

    private static String weatherDayLabel(String day) {
        if (day == null) return "";
        switch (day) {
            case "today": return "今天";
            case "tomorrow": return "明天";
            case "day_after_tomorrow": return "后天";
            default: return "";
        }
    }

    private static String truncateCodePoints(String value, int max) {
        if (value.codePointCount(0, value.length()) <= max) return value;
        return value.substring(0, value.offsetByCodePoints(0, max)) + "…";
    }

    String informationSpeech() {
        return informationSummary;
    }

    /** Provenance for local read-back only; the model still sees plain user/assistant text. */
    Source historySource() {
        if (privateReply || phase == Phase.CANCELLED || token.isCancelled()
                || dispatchUnknown || effect == Effect.UNKNOWN
                || blockedAny || effect == Effect.REJECTED) {
            return Source.NOT_REPEATABLE;
        }
        if (submitted || review || nativeCalls > 0) return Source.ACTION_RECEIPT;
        if (completed || effect == Effect.VERIFIED) return Source.ANSWER;
        if (effect == Effect.INFO) return Source.LOCAL_INFO;
        if (effect == Effect.SENT) return Source.ACTION_RECEIPT;
        return Source.NOT_REPEATABLE;
    }

    static final class Expired extends RuntimeException { }
}
