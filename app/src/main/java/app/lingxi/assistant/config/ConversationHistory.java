package app.lingxi.assistant.config;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Two completed turns, held only in process memory. */
public final class ConversationHistory {
    public static final class Turn {
        public final String user;
        public final String assistant;

        Turn(String user, String assistant) {
            this.user = user;
            this.assistant = assistant;
        }
    }

    private static final int MAX_TURNS = 2;
    private final Deque<Turn> turns = new ArrayDeque<>();

    public synchronized void add(String user, String assistant) {
        if (user == null || assistant == null || user.trim().isEmpty()) {
            return;
        }
        turns.addLast(new Turn(user.trim(), assistant.trim()));
        while (turns.size() > MAX_TURNS) {
            turns.removeFirst();
        }
    }

    public synchronized List<Turn> snapshot() {
        return new ArrayList<>(turns);
    }

    public synchronized void clear() {
        turns.clear();
    }
}
