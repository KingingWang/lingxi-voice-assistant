package app.lingxi.assistant.assistant;

import app.lingxi.assistant.config.ConversationHistory;
import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.util.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

final class Messages {
    private Messages() { }

    /** Render the system once per task; no user wording controls inventory inclusion. */
    static List<Map<String, Object>> initial(String template, String capabilities,
            Supplier<String> installedApps, String memory, List<ConversationHistory.Turn> history,
            String user) {
        return initial(template, capabilities, installedApps, memory, history, user, -1L);
    }

    static List<Map<String, Object>> initial(String template, String capabilities,
            Supplier<String> installedApps, String memory, List<ConversationHistory.Turn> history,
            String user, long nowMs) {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(text("system", AssistantPrompt.build(template, capabilities, installedApps.get(), memory)));
        for (ConversationHistory.Turn turn : history) {
            messages.add(text("user", formatUser(turn, nowMs)));
            String assistant = turn.contextNote.isEmpty()
                    ? turn.assistant
                    : turn.assistant + "\n" + TaskSession.CONTEXT_NOTE_PREFIX + turn.contextNote;
            messages.add(text("assistant", assistant));
        }
        messages.add(text("user", user));
        return messages;
    }

    private static String formatUser(ConversationHistory.Turn turn, long nowMs) {
        if (nowMs < 0L || turn.timestampMs < 0L || nowMs < turn.timestampMs) {
            return turn.user;
        }
        return "[" + relativeAge(nowMs - turn.timestampMs) + "] " + turn.user;
    }

    static String relativeAge(long ageMs) {
        if (ageMs < 120_000L) return "刚刚";
        if (ageMs < 600_000L) return "几分钟前";
        if (ageMs < 3_600_000L) return (ageMs / 60_000L) + "分钟前";
        if (ageMs < 86_400_000L) return (ageMs / 3_600_000L) + "小时前";
        return (ageMs / 86_400_000L) + "天前";
    }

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
