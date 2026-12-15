package app.lingxi.assistant.assistant;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.CancelToken;

import java.util.concurrent.Future;
import java.util.function.LongSupplier;

/** One wake owns its credentials, time, screen, and history of irreversible submissions. */
final class TaskSession {
    enum Effect { NONE, REJECTED, UNKNOWN, SENT, VERIFIED }

    final long generation;
    final AppSettings.Snapshot settings;
    final CancelToken token = new CancelToken();
    final LongSupplier clock;
    TaskBudget budget;
    Future<?> worker, timeout, reminder;
    volatile Effect effect = Effect.NONE;
    boolean visual, confirmationOnly;
    int nativeCalls;
    String search = "";

    TaskSession(long generation, AppSettings.Snapshot settings, LongSupplier clock) {
        this.generation = generation;
        this.settings = settings;
        this.clock = clock;
    }

    long remaining() {
        return budget.remainingMs(clock.getAsLong());
    }

    void check() {
        token.check();
        if (remaining() <= 0) throw new Expired();
    }

    static final class Expired extends RuntimeException { }
}
