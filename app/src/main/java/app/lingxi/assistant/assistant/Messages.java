package app.lingxi.assistant.assistant;

import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class Messages {
    private Messages() { }

    static Map<String, Object> text(String role, String text) {
        return Json.obj("role", role, "content", text == null ? "" : text);
    }

    static Map<String, Object> assistant(ChatResponse response) {
        Map<String, Object> message = text("assistant", response.getContent());
        if (response.hasToolCalls()) {
            List<Object> calls = new ArrayList<>();
            for (ToolCall call : response.getToolCalls()) {
                Map<String, Object> function = Json.obj("name", call.getName(),
                        "arguments", Json.write(call.getArguments()));
                calls.add(Json.obj("id", call.getId(), "type", "function", "function", function));
            }
            message.put("tool_calls", calls);
        }
        return message;
    }

    static Map<String, Object> tool(ToolCall call, String content) {
        Map<String, Object> result = text("tool", content);
        result.put("tool_call_id", call.getId());
        return result;
    }

    static Map<String, Object> screenshot(String description, String jpegBase64) {
        List<Object> content = new ArrayList<>();
        content.add(Json.obj("type", "text", "text", description));
        String imageUrl = jpegBase64 == null ? "" : jpegBase64.trim();
        if (!imageUrl.startsWith("data:image/")) {
            imageUrl = "data:image/jpeg;base64," + imageUrl;
        }
        content.add(Json.obj("type", "image_url", "image_url",
                Json.obj("url", imageUrl, "detail", "high")));
        return Json.obj("role", "user", "content", content);
    }
}
