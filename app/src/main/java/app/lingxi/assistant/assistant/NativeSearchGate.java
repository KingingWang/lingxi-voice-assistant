package app.lingxi.assistant.assistant;

import java.text.Normalizer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * Process-local duplicate suppression for canonical native searches.
 *
 * <p>A new wake cancels Lingxi's worker but cannot retract an Intent already accepted by
 * Sharjeck. One logical search therefore stays reserved for {@link #PENDING_WINDOW_MS}
 * across wake generations, so retries and re-wakes cannot queue another delayed Intent.
 * Cancellation and unknown delivery never release the reservation: only the owning
 * generation may roll back a dispatch that was never delivered, via {@link #abort}.
 * Command text is neither logged nor persisted and this in-memory registry is bounded.</p>
 */
final class NativeSearchGate {
    static final long PENDING_WINDOW_MS = 60_000L;
    private static final int MAX_ENTRIES = 4;

    enum Decision { SEND, ALREADY_PENDING }

    private static final class Entry {
        final long generation;
        final long sentAt;

        Entry(long generation, long sentAt) {
            this.generation = generation;
            this.sentAt = sentAt;
        }
    }

    private final LongSupplier clock;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();

    NativeSearchGate(LongSupplier clock) {
        this.clock = clock;
    }

    synchronized Decision authorize(String command, long generation) {
        if (!isVideoSearch(command)) return Decision.SEND;
        long now = clock.getAsLong();
        String key = normalize(command);
        Entry entry = entries.get(key);
        if (entry != null && elapsed(now, entry.sentAt) >= PENDING_WINDOW_MS) {
            entries.remove(key);
            entry = null;
        }
        if (entry != null) return Decision.ALREADY_PENDING;
        entries.put(key, new Entry(generation, now));
        trim();
        return Decision.SEND;
    }

    /**
     * Rolls back only an undelivered reservation owned by this generation. Callers must not
     * abort after a delivery whose outcome is unknown; such submissions stay protected.
     */
    synchronized void abort(String command, long generation) {
        if (!isVideoSearch(command)) return;
        String key = normalize(command);
        Entry entry = entries.get(key);
        if (entry != null && entry.generation == generation) entries.remove(key);
    }

    static boolean isVideoSearch(String command) {
        return command != null && command.trim().matches("^我想看(?:电视剧|电影).+$");
    }

    /** Shared key normalization: NFKC, lowercase, whitespace and title brackets removed. */
    static String normalize(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT).replaceAll("[\\s《》「」『』<>]+", "");
    }

    private static long elapsed(long now, long then) {
        return now < then ? 0L : now - then;
    }

    private void trim() {
        while (entries.size() > MAX_ENTRIES) {
            entries.remove(entries.keySet().iterator().next());
        }
    }
}
