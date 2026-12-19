package app.lingxi.assistant.assistant;

import java.util.List;

import app.lingxi.assistant.config.ConversationHistory;
import app.lingxi.assistant.feedback.FeedbackPrivacy;

/** One scoped text history shared by model context and read-back. Called under the controller lock. */
final class RecentConversation {
    private static final long IDLE_MS = 120_000L;
    private static final String EMPTY = "刚才没有可以重复的回答。";
    private final ConversationHistory turns = new ConversationHistory();
    private String scope = "";
    private long lastTurn;
    private boolean hasLastTurn;
    private boolean repeatBlocked;

    void clear() {
        turns.clear();
        hasLastTurn = false;
        repeatBlocked = true;
    }

    /** Interrupted or failed turns must not expose an older, unrelated answer. */
    void blockRepeat() {
        repeatBlocked = true;
    }

    private long prepareScope(TaskSession task) {
        long now = task.clock.getAsLong();
        if (!scope.equals(task.settings.scope)) {
            clear();
            scope = task.settings.scope;
        }
        return now;
    }

    List<ConversationHistory.Turn> snapshot(TaskSession task) {
        prepareScope(task);
        return turns.snapshot();
    }

    void complete(TaskSession task, String user, String reply, boolean delivered) {
        String result = task.historyReply(reply);
        if (!delivered || user == null || user.trim().isEmpty()
                || result == null || result.trim().isEmpty()) {
            blockRepeat();
            return;
        }
        long now = prepareScope(task);
        lastTurn = now;
        hasLastTurn = true;
        turns.add(user, result, task.historySource(), now, task.historyContextNote());
        repeatBlocked = false;
    }

    String readBack(TaskSession task) {
        long now = prepareScope(task);
        if (!hasLastTurn || now < lastTurn || now - lastTurn >= IDLE_MS) {
            repeatBlocked = true;
        }
        ConversationHistory.Turn turn = repeatBlocked ? null : turns.latest();
        if (turn == null) return EMPTY;
        switch (turn.source) {
            case ACTION_RECEIPT:
                return "刚才已经发出指令，结果还没有确认。";
            case ANSWER:
            case LOCAL_INFO:
                String value = turn.assistant;
                if (value.startsWith(TaskSession.TOOL_PREFIX)) {
                    value = value.substring(TaskSession.TOOL_PREFIX.length());
                }
                String safe = FeedbackPrivacy.answer(value);
                return safe.isEmpty() ? EMPTY : safe;
            default:
                return EMPTY;
        }
    }
}
