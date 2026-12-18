package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.util.Collections;

import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.util.Json;

import static org.junit.Assert.*;

public class ExecutionPolicyTest {
    @Test public void readsLinkLabelsWithoutSendingCommands() {
        assertEquals("请看说明", ExecutionPolicy.speech("请看[说明](https://example.org)"));
    }

    @Test public void missingCompletionUnknownToolsAndReadOnlyTurnsCannotAct() {
        ToolCall key = new ToolCall("k", "screen_key", Json.obj("key", "back"));
        ChatResponse complete = new ChatResponse("", Collections.singletonList(key), "tool_calls");
        assertTrue(ExecutionPolicy.valid(complete, ToolSchemas.baseTools()));
        assertFalse(ExecutionPolicy.valid(complete, Collections.emptyList()));
        assertFalse(ExecutionPolicy.valid(new ChatResponse("", complete.getToolCalls(), ""),
                ToolSchemas.baseTools()));
        assertFalse(ExecutionPolicy.valid(new ChatResponse("", java.util.Arrays.asList(key, key),
                "tool_calls"), ToolSchemas.baseTools()));
    }

    @Test public void rejectsConflictingTapArgumentsBeforeDispatch() {
        ToolCall call = new ToolCall("t", "screen_tap", Json.obj("node_id", "1", "x", 1, "y", 2));
        assertFalse(ExecutionPolicy.valid(new ChatResponse("", Collections.singletonList(call),
                "tool_calls"), ToolSchemas.baseTools()));
    }

    @Test public void manualReadsAcceptIdsOnlyAndNeverStepsOrPaths() {
        ToolCall valid = new ToolCall("v", "skill_read", Json.obj("skill_id", "video"));
        ChatResponse response = new ChatResponse("", Collections.singletonList(valid), "tool_calls");
        assertTrue(ExecutionPolicy.valid(response,
                Collections.singletonList(ToolSchemas.skillRead())));
        for (ToolCall invalid : new ToolCall[]{
                new ToolCall("v", "skill_execute", Json.obj("skill_id", "video")),
                new ToolCall("v", "skill_read", Json.obj("skill_id", "../video")),
                new ToolCall("v", "skill_read", Json.obj("skill_id", "video", "steps", "tap")),
                new ToolCall("v", "skill_read", Json.obj("path", "video/SKILL.md"))}) {
            assertFalse(ExecutionPolicy.valid(new ChatResponse("", Collections.singletonList(invalid),
                    "tool_calls"), Collections.singletonList(ToolSchemas.skillRead())));
        }
    }
}
