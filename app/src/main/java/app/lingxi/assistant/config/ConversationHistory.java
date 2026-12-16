package app.lingxi.assistant.config;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Only completed text pairs cross task boundaries. Never retain a request or tool transcript. */
public final class ConversationHistory {
    public static final class Turn {
        public final String user;
        public final String assistant;

        Turn(String user, String assistant) {
            this.user = user;
            this.assistant = assistant;
        }
    }

    private static final int MAX_TURNS = 10;
    private static final int MAX_USER_CHARS = 200;
    private static final int MAX_ASSISTANT_CHARS = 240;
    private static final int MAX_TOTAL_CHARS = 4_000;
    private final Deque<Turn> turns = new ArrayDeque<>();

    public synchronized void add(String user, String assistant) {
        if (user == null || assistant == null
                || user.trim().isEmpty() || assistant.trim().isEmpty()) return;
        turns.addLast(new Turn(truncate(user.trim(), MAX_USER_CHARS),
                truncate(assistant.trim(), MAX_ASSISTANT_CHARS)));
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

    private int totalChars() {
        int total = 0;
        for (Turn turn : turns) {
            total += turn.user.codePointCount(0, turn.user.length())
                    + turn.assistant.codePointCount(0, turn.assistant.length());
        }
        return total;
    }

    private static String truncate(String value, int max) {
        if (value.codePointCount(0, value.length()) <= max) return value;
        return value.substring(0, value.offsetByCodePoints(0, max));
    }
}
