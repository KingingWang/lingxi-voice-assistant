package app.lingxi.assistant.config;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Two completed turns, including tool calls and results, held only in process memory. */
public final class ConversationHistory {
    public static final class Turn {
        public final String user;
        public final String assistant;
        public final List<Map<String, Object>> messages;

        Turn(String user, String assistant) {
            this(user, assistant, Arrays.asList(
                    message("user", user), message("assistant", assistant)));
        }

        Turn(String user, String assistant, List<Map<String, Object>> messages) {
            this.user = user;
            this.assistant = assistant;
            this.messages = Collections.unmodifiableList(messages);
        }
    }

    private static final int MAX_TURNS = 2;
    private final Deque<Turn> turns = new ArrayDeque<>();

    public synchronized void add(String user, String assistant) {
        if (user == null || assistant == null || user.trim().isEmpty()) {
            return;
        }
        add(Arrays.asList(message("user", user.trim()), message("assistant", assistant.trim())));
    }

    /** Stores one complete user -> tool calls/results -> final assistant transcript. */
    public synchronized void add(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) return;
        List<Map<String, Object>> copy = new ArrayList<>();
        String user = "";
        String assistant = "";
        for (Map<String, Object> message : messages) {
            if (message == null) continue;
            Object role = message.get("role");
            if (!"user".equals(role) && !"assistant".equals(role) && !"tool".equals(role)) {
                continue;
            }
            Map<String, Object> frozen = freeze(message);
            copy.add(frozen);
            Object content = frozen.get("content");
            if ("user".equals(role) && user.isEmpty() && content instanceof String) {
                user = ((String) content).trim();
            }
            if ("assistant".equals(role) && content instanceof String
                    && !((String) content).trim().isEmpty()) {
                assistant = ((String) content).trim();
            }
        }
        if (user.isEmpty() || copy.isEmpty()) return;
        turns.addLast(new Turn(user, assistant, copy));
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

    private static Map<String, Object> message(String role, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content == null ? "" : content);
        return message;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> freeze(Map<String, Object> message) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : message.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map) {
                copy.put(entry.getKey(), freeze((Map<String, Object>) value));
            } else if (value instanceof List) {
                List<Object> values = new ArrayList<>();
                for (Object item : (List<?>) value) {
                    values.add(item instanceof Map
                            ? freeze((Map<String, Object>) item) : item);
                }
                copy.put(entry.getKey(), Collections.unmodifiableList(values));
            } else {
                copy.put(entry.getKey(), value);
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
