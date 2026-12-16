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

    @Test public void validatesVideoArgumentsAgainAtExecutionBoundary() {
        ToolCall valid = new ToolCall("v", "screen_navigate", Json.obj(
                "goal", "PLAY_FULLSCREEN", "title", "西游记", "content_type", "TV_SERIES"));
        ChatResponse response = new ChatResponse("", Collections.singletonList(valid), "tool_calls");
        assertTrue(ExecutionPolicy.valid(response,
                Collections.singletonList(ToolSchemas.videoNavigation())));
        assertNotNull(GoalSpec.fromCall(valid, "找电视剧西游记全屏播放", ""));
        ToolCall forged = new ToolCall("v", "screen_navigate", Json.obj(
                "goal", "PLAY_FULLSCREEN", "title", "西游记后传", "content_type", "TV_SERIES"));
        assertNull(GoalSpec.fromCall(forged, "找电视剧西游记全屏播放", ""));
        ToolCall array = new ToolCall("v", "screen_navigate", Json.obj(
                "goal", "PLAY_FULLSCREEN", "title", "西游记", "content_type", "TV_SERIES",
                "steps", Collections.singletonList("tap")));
        assertFalse(ExecutionPolicy.valid(new ChatResponse("", Collections.singletonList(array),
                "tool_calls"), Collections.singletonList(ToolSchemas.videoNavigation())));
    }
}
