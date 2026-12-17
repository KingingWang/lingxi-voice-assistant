package app.lingxi.assistant.assistant;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.config.ConversationHistory.Source;
import app.lingxi.assistant.feedback.FeedbackEvent;
import app.lingxi.assistant.feedback.FeedbackPrivacy;
import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.BuildConfig;

import java.util.concurrent.Future;
import java.util.function.LongSupplier;

/** One wake owns its credentials, time, screen, and history of irreversible submissions. */
final class TaskSession {
    enum Effect { NONE, REJECTED, UNKNOWN, SENT, VERIFIED, INFO }

    final long generation;
    final AppSettings.Snapshot settings;
    final CancelToken token = new CancelToken();
    final LongSupplier clock;
    final LoopMode loopMode;
    final TaskNotebook notebook;
    final NativeSearchGate nativeSearches;
    volatile TaskBudget budget;
    Future<?> worker, timeout, reminder;
    volatile Effect effect = Effect.NONE;
    final boolean visual;
    boolean confirmationOnly, completed;
    boolean review, reviewAnnounced;
    boolean privateReply;
    boolean submitted;
    boolean skillEntered;
    boolean goalAttempted;
    boolean noticeSearchPending;
    boolean reviewOnly;
    boolean dispatchUnknown;
    boolean lastNativeSearchDuplicate;
    GoalSpec goal;
    OutcomePolicy.Evidence evidence = OutcomePolicy.Evidence.UNKNOWN_ALL;
    FeedbackEvent.Type outcome;
    static final String TOOL_PREFIX = "工具结果（仅供参考）：";
    int nativeCalls;
    String search = "";
    private String toolSummary = "";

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

    void check() {
        token.check();
        if (remaining() <= 0) throw new Expired();
    }

    /** Retain just the latest known outcome, never the tool call, image or node binding. */
    void result(Effect outcome, String text) {
        effect = outcome;
        boolean image = ExecutionPolicy.containsImageData(text);
        // NewsService puts source links on separate lines. Keep them in the model's tool
        // message, but check the complete, untruncated local summary without these lines.
        if (outcome == Effect.INFO && text != null && text.indexOf('\n') >= 0) {
            text = text.replaceAll("(?m)^https?://\\S+$", "").replaceAll("\\n+", " ");
        }
        privateReply = image || FeedbackPrivacy.isSensitive(text);
        toolSummary = image ? "" : ExecutionPolicy.speech(text);
    }

    String historyReply(String reply) {
        if (token.isCancelled() || effect == Effect.REJECTED || effect == Effect.UNKNOWN) return "";
        if (completed) return reply;
        return toolSummary.isEmpty() ? "" : TOOL_PREFIX + toolSummary;
    }

    String informationSpeech() {
        return effect == Effect.INFO ? toolSummary : "";
    }

    /** Provenance for local read-back only; the model still sees plain user/assistant text. */
    Source historySource() {
        if (privateReply || token.isCancelled() || effect == Effect.REJECTED || effect == Effect.UNKNOWN) {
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
