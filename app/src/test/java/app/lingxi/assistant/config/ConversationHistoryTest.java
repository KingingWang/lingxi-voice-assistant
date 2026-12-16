package app.lingxi.assistant.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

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

    @Test public void retainsToolCallsAndResultsForTheNextTask() {
        ConversationHistory history = new ConversationHistory();
        Map<String, Object> user = message("user", "今天天气");
        Map<String, Object> assistant = message("assistant", "");
        assistant.put("tool_calls", Arrays.asList(new LinkedHashMap<String, Object>() {{
            put("id", "call-1");
            put("type", "function");
        }}));
        Map<String, Object> tool = message("tool", "测试市今天晴，最高8℃，最低1℃。");
        tool.put("tool_call_id", "call-1");
        history.add(Arrays.asList(user, assistant, tool, message("assistant", "测试市今天晴。")));

        ConversationHistory.Turn turn = history.snapshot().get(0);
        assertEquals(4, turn.messages.size());
        assertEquals("assistant", turn.messages.get(1).get("role"));
        assertEquals("tool", turn.messages.get(2).get("role"));
        assertEquals("call-1", turn.messages.get(2).get("tool_call_id"));
        assertEquals("测试市今天晴，最高8℃，最低1℃。", turn.messages.get(2).get("content"));
        assertEquals("测试市今天晴。", turn.assistant);
    }

    @Test public void storedMessagesAreFrozenAgainstLaterMutation() {
        ConversationHistory history = new ConversationHistory();
        Map<String, Object> user = message("user", "查新闻");
        history.add(Arrays.asList(user, message("assistant", "好的")));
        user.put("content", "被修改");
        assertEquals("查新闻", history.snapshot().get(0).messages.get(0).get("content"));
        assertTrue(history.snapshot().get(0).messages.get(0).containsKey("role"));
    }

    private static Map<String, Object> message(String role, String content) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);
        message.put("content", content);
        return message;
    }
}
