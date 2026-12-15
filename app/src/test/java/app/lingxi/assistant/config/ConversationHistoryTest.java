package app.lingxi.assistant.config;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ConversationHistoryTest {
    @Test public void retainsOnlyTwoCompletedTurns() {
        ConversationHistory history = new ConversationHistory();
        history.add("一", "甲");
        history.add("二", "乙");
        history.add("三", "丙");
        assertEquals(2, history.snapshot().size());
        assertEquals("二", history.snapshot().get(0).user);
        assertEquals("三", history.snapshot().get(1).user);
    }
}
