package app.lingxi.assistant.config;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Only completed text pairs cross task boundaries. Never retain a request or tool transcript. */
public final class ConversationHistory {
    /** Local-only provenance for read-back; never serialized into a model request. */
    public enum Source { ANSWER, LOCAL_INFO, ACTION_RECEIPT, NOT_REPEATABLE }

    public static final class Turn {
        public final String user;
        public final String assistant;
        public final Source source;
        public final long timestampMs;
        public final String contextNote;

        Turn(String user, String assistant, Source source) {
            this(user, assistant, source, -1L, "");
        }

        Turn(String user, String assistant, Source source, long timestampMs, String contextNote) {
            this.user = user;
            this.assistant = assistant;
            this.source = source == null ? Source.ANSWER : source;
            this.timestampMs = timestampMs;
            this.contextNote = contextNote == null ? "" : contextNote;
        }
    }

    private static final int MAX_TURNS = 10;
    private static final int MAX_USER_CHARS = 200;
    private static final int MAX_ASSISTANT_CHARS = 240;
    private static final int MAX_CONTEXT_NOTE_CHARS = 160;
    private static final int MAX_TOTAL_CHARS = 4_000;
    private final Deque<Turn> turns = new ArrayDeque<>();

    public synchronized void add(String user, String assistant) {
        add(user, assistant, Source.ANSWER, -1L, "");
    }

    public synchronized void add(String user, String assistant, Source source) {
        add(user, assistant, source, -1L, "");
    }

    public synchronized void add(String user, String assistant, Source source,
                                 long timestampMs, String contextNote) {
        if (user == null || assistant == null
                || user.trim().isEmpty() || assistant.trim().isEmpty()) return;
        String note = contextNote == null ? "" : truncate(contextNote.trim(), MAX_CONTEXT_NOTE_CHARS);
        turns.addLast(new Turn(truncate(user.trim(), MAX_USER_CHARS),
                truncate(assistant.trim(), MAX_ASSISTANT_CHARS), source, timestampMs, note));
        while (turns.size() > MAX_TURNS || totalChars() > MAX_TOTAL_CHARS) {
            turns.removeFirst();
        }
    }

    public synchronized List<Turn> snapshot() {
        return new ArrayList<>(turns);
    }

    public synchronized void clear() {
        turns.clear();
    }

    /** Newest turn only; read-back never falls back to an older, more private reply. */
    public synchronized Turn latest() {
        return turns.peekLast();
    }

    private int totalChars() {
        int total = 0;
        for (Turn turn : turns) {
            total += turn.user.codePointCount(0, turn.user.length())
                    + turn.assistant.codePointCount(0, turn.assistant.length())
                    + turn.contextNote.codePointCount(0, turn.contextNote.length());
        }
        return total;
    }

    private static String truncate(String value, int max) {
        if (value.codePointCount(0, value.length()) <= max) return value;
        return value.substring(0, value.offsetByCodePoints(0, max));
    }
}
