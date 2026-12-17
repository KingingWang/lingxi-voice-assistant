package app.lingxi.assistant.assistant;

import java.util.LinkedHashMap;
import java.util.function.LongSupplier;

/**
 * Process-local guard for fire-and-forget native video searches.
 *
 * <p>A new wake cancels Lingxi's worker but cannot retract an Intent already accepted by
 * Sharjeck. Keep one logical search across wake generations for a bounded protection window,
 * rather than letting every retry add another delayed Intent to Sharjeck's queue. Observing a
 * result only blocks automatic retry; it does not release cross-task dedup early. Command text
 * is neither logged nor persisted and this small in-memory registry is bounded.</p>
 */
final class NativeSearchGate {
    static final long PENDING_WINDOW_MS = 60_000L;
    private static final int MAX_ATTEMPTS = 4;

    enum Phase { INITIAL, HOME_RETRY }
    enum Decision { SEND, ALREADY_PENDING }

    private static final class Attempt {
        final long ownerGeneration;
        final long firstSentAt;
        long lastSentAt;
        long retryGeneration = -1L;
        long attachedGeneration = -1L;
        boolean retrySent;
        boolean ownerCancelled;
        boolean observed;
        boolean deliveryUnknown;

        Attempt(long ownerGeneration, long sentAt) {
            this.ownerGeneration = ownerGeneration;
            this.firstSentAt = sentAt;
            this.lastSentAt = sentAt;
        }
    }

    private final LongSupplier clock;
    private final LinkedHashMap<String, Attempt> attempts = new LinkedHashMap<>();

    NativeSearchGate(LongSupplier clock) {
        this.clock = clock;
    }

    synchronized Decision authorize(String command, long generation, Phase phase) {
        if (!isVideoSearch(command)) return Decision.SEND;
        long now = clock.getAsLong();
        String key = key(command);
        Attempt attempt = attempts.get(key);
        if (attempt != null && elapsed(now, attempt.lastSentAt) >= PENDING_WINDOW_MS) {
            attempts.remove(key);
            attempt = null;
        }
        if (phase == Phase.HOME_RETRY) {
            boolean wrongGeneration = attempt != null
                    && generation != attempt.ownerGeneration
                    && generation != attempt.attachedGeneration;
            boolean cancelledOwner = attempt != null && attempt.ownerCancelled
                    && attempt.ownerGeneration == generation;
            if (attempt == null || attempt.retrySent || attempt.observed || attempt.deliveryUnknown
                    || wrongGeneration || cancelledOwner) {
                return Decision.ALREADY_PENDING;
            }
            // An attached new wake may finish the one required cold-start retry. The old
            // cancelled generation itself cannot; retrySent prevents every later path.
            attempt.retrySent = true;
            attempt.retryGeneration = generation;
            attempt.lastSentAt = now;
            return Decision.SEND;
        }
        if (attempt != null) {
            attempt.attachedGeneration = generation;
            return Decision.ALREADY_PENDING;
        }
        attempts.put(key, new Attempt(generation, now));
        trim();
        return Decision.SEND;
    }

    synchronized void observe(String command) {
        Attempt attempt = attempts.get(key(command));
        if (attempt != null) attempt.observed = true;
    }

    synchronized void cancel(long generation) {
        for (Attempt attempt : attempts.values()) {
            if (attempt.ownerGeneration == generation) attempt.ownerCancelled = true;
            if (attempt.attachedGeneration == generation) attempt.attachedGeneration = -1L;
        }
    }

    synchronized void unknown(String command, long generation, Phase phase) {
        Attempt attempt = attempts.get(key(command));
        if (attempt == null) return;
        if (phase == Phase.HOME_RETRY && attempt.retryGeneration == generation
                || phase == Phase.INITIAL && attempt.ownerGeneration == generation) {
            attempt.deliveryUnknown = true;
        }
    }

    /** Roll back only an undelivered reservation; an attached caller owns no reservation. */
    synchronized void abort(String command, long generation, Phase phase) {
        if (!isVideoSearch(command)) return;
        String key = key(command);
        Attempt attempt = attempts.get(key);
        if (attempt == null) return;
        if (phase == Phase.HOME_RETRY) {
            if (attempt.retryGeneration == generation) {
                attempt.retrySent = false;
                attempt.retryGeneration = -1L;
                attempt.lastSentAt = attempt.firstSentAt;
            }
        } else if (attempt.ownerGeneration == generation && !attempt.retrySent) {
            attempts.remove(key);
        }
    }

    static boolean isVideoSearch(String command) {
        return command != null && command.trim().matches("^我想看(?:电视剧|电影).+$");
    }

    private static String key(String command) {
        return GoalSpec.normalizeTitle(command);
    }

    private static long elapsed(long now, long then) {
        return now < then ? 0L : now - then;
    }

    private void trim() {
        while (attempts.size() > MAX_ATTEMPTS) {
            attempts.remove(attempts.keySet().iterator().next());
        }
    }
}
