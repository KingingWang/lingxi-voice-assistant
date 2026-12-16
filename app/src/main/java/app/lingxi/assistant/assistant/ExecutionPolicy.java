package app.lingxi.assistant.assistant;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import app.lingxi.assistant.llm.ChatResponse;
import app.lingxi.assistant.llm.ToolCall;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.util.Json;

final class ExecutionPolicy {
    private static final Pattern IMAGE_DATA = Pattern.compile(
            "data:image/|;base64,|/9j/[^\\s]{16}|iVBORw0KGgo", Pattern.CASE_INSENSITIVE);

    private ExecutionPolicy() { }

    // A provider echo must not turn the one-shot image into speech, history or a tool argument.
    static boolean containsImageData(String text) {
        return text != null && IMAGE_DATA.matcher(text).find();
    }

    static boolean containsImageData(ChatResponse response) {
        if (containsImageData(response.getContent())) return true;
        for (ToolCall call : response.getToolCalls()) {
            if (containsImageData(call.getId()) || containsImageData(Json.write(call.getArguments()))) return true;
        }
        return false;
    }

    static String speech(String text) {
        if (text == null) return "";
        String value = text.replaceAll("\\[([^]]*)]\\([^)]*\\)", "$1")
                .replaceAll("https?://\\S+", "").replaceAll("[#*`_>]+", "").trim();
        return value.length() <= 240 ? value : value.substring(0, 240) + "……";
    }

    // A call is only authorized by the tools offered for THIS turn. Validate before dispatch.
    static boolean valid(ChatResponse response, List<ToolSpec> offered) {
        if (!"tool_calls".equals(response.getFinishReason()) || response.getToolCalls().size() != 1) {
            return false;
        }
        ToolCall call = response.getToolCalls().get(0);
        if (call.getId() == null || call.getId().trim().isEmpty()) return false;
        for (ToolSpec tool : offered) {
            if (tool.getName().equals(call.getName())) {
                return validArgs(call, tool.getParameters());
            }
        }
        return false;
    }

    private static boolean validArgs(ToolCall call, Map<String, Object> schema) {
        Map<String, Object> args = call.getArguments();
        Object required = schema.get("required");
        if (required instanceof List && !args.keySet().containsAll((List<?>) required)) return false;
        Object props = schema.get("properties");
        if (!(props instanceof Map)) return args.isEmpty();
        for (Map.Entry<String, Object> item : args.entrySet()) {
            Object prop = ((Map<?, ?>) props).get(item.getKey());
            if (!(prop instanceof Map)) return false;
            Map<?, ?> spec = (Map<?, ?>) prop;
            Object value = item.getValue();
            Object type = spec.get("type");
            if ("string".equals(type) && (!(value instanceof String)
                    || ((String) value).trim().isEmpty())) return false;
            if ("boolean".equals(type) && !(value instanceof Boolean)) return false;
            if ("number".equals(type) && (!(value instanceof Number)
                    || !Double.isFinite(((Number) value).doubleValue()))) return false;
            Object options = spec.get("enum");
            if (options instanceof List && !((List<?>) options).contains(value)) return false;
        }
        return !"screen_tap".equals(call.getName()) || (args.containsKey("node_id")
                ? args.size() == 1 : args.containsKey("x") && args.containsKey("y"));
    }
}
