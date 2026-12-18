package app.lingxi.assistant.assistant;

import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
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

    /** Validate the complete batch before the first side effect. */
    static boolean valid(ChatResponse response, List<ToolSpec> offered) {
        if (!"tool_calls".equals(response.getFinishReason())
                || response.getToolCalls().isEmpty()) return false;
        Set<String> ids = new HashSet<>();
        for (ToolCall call : response.getToolCalls()) {
            if (call.getId() == null || call.getId().trim().isEmpty() || !ids.add(call.getId())) {
                return false;
            }
            boolean matched = false;
            for (ToolSpec tool : offered) {
                if (tool.getName().equals(call.getName())) {
                    if (!validArgs(call, tool.getParameters())) return false;
                    matched = true;
                    break;
                }
            }
            if (!matched) return false;
        }
        return true;
    }

    static boolean valid(ChatResponse response, FrozenToolCatalog catalog) {
        return valid(response, catalog.tools());
    }

    static ToolSpec declaration(ToolCall call, FrozenToolCatalog catalog) {
        return catalog.get(call.getName());
    }

    static boolean validArgs(ToolCall call, Map<String, Object> schema) {
        Map<String, Object> args = call.getArguments();
        if (!validObject(args, schema, 0)) return false;
        if (ManualContext.TOOL.equals(call.getName())) {
            return call.argumentString("skill_id").matches("[a-z0-9][a-z0-9_-]{0,31}");
        }
        if ("screen_tap".equals(call.getName())) {
            if (!(args.containsKey("node_id") ? args.size() == 1
                    : args.size() == 2 && args.containsKey("x") && args.containsKey("y"))) {
                return false;
            }
        }
        if (call.getName().startsWith("screen_")) {
            for (String key : new String[]{"x", "y", "x1", "y1", "x2", "y2"}) {
                Object value = args.get(key);
                if (value instanceof Number) {
                    double number = ((Number) value).doubleValue();
                    if (number < 0 || number > 999) return false;
                }
            }
        }
        return true;
    }

    private static boolean validObject(Object value, Object schemaValue, int depth) {
        if (depth > 16 || !(value instanceof Map) || !(schemaValue instanceof Map)) return false;
        Map<?, ?> spec = (Map<?, ?>) schemaValue;
        if (!"object".equals(spec.get("type"))) return false;
        Map<?, ?> args = (Map<?, ?>) value;
        Object required = spec.get("required");
        if (required != null) {
            if (!(required instanceof List)) return false;
            for (Object name : (List<?>) required) {
                if (!(name instanceof String) || !args.containsKey(name)) return false;
            }
        }
        Object props = spec.get("properties");
        if (!(props instanceof Map)) return args.isEmpty();
        for (Map.Entry<?, ?> item : args.entrySet()) {
            if (!(item.getKey() instanceof String)) return false;
            Object prop = ((Map<?, ?>) props).get(item.getKey());
            // The assistant never forwards model-invented fields, even when a remote schema
            // omits additionalProperties. Only definitions present in the frozen catalog
            // can be validated and executed.
            if (!(prop instanceof Map) || !validValue(item.getValue(), (Map<?, ?>) prop, depth + 1)) {
                return false;
            }
        }
        return true;
    }

    private static boolean validValue(Object value, Map<?, ?> spec, int depth) {
        if (depth > 16) return false;
        Object options = spec.get("enum");
        if (options instanceof List && !((List<?>) options).contains(value)) return false;
        if (spec.containsKey("const") && !java.util.Objects.equals(spec.get("const"), value)) {
            return false;
        }
        Object type = spec.get("type");
        if ("string".equals(type)) {
            if (!(value instanceof String) || ((String) value).trim().isEmpty()) return false;
            int length = ((String) value).codePointCount(0, ((String) value).length());
            Object minimum = spec.get("minLength");
            Object maximum = spec.get("maxLength");
            if (minimum instanceof Number && length < ((Number) minimum).intValue()) return false;
            if (maximum instanceof Number && length > ((Number) maximum).intValue()) return false;
            return true;
        }
        if ("boolean".equals(type)) return value instanceof Boolean;
        if ("number".equals(type)) {
            if (!(value instanceof Number)) return false;
            double number = ((Number) value).doubleValue();
            return Double.isFinite(number) && withinBounds(number, spec);
        }
        if ("integer".equals(type)) {
            if (!(value instanceof Number)) return false;
            double number = ((Number) value).doubleValue();
            return Double.isFinite(number) && number == Math.rint(number)
                    && withinBounds(number, spec);
        }
        if ("object".equals(type)) return validObject(value, spec, depth + 1);
        if ("array".equals(type)) {
            if (!(value instanceof List)) return false;
            Object items = spec.get("items");
            // An array without a concrete item schema cannot be validated safely.
            if (!(items instanceof Map)) return false;
            List<?> values = (List<?>) value;
            Object minimum = spec.get("minItems");
            Object maximum = spec.get("maxItems");
            if (minimum instanceof Number && values.size() < ((Number) minimum).intValue()) return false;
            if (maximum instanceof Number && values.size() > ((Number) maximum).intValue()) return false;
            for (Object item : values) {
                if (!validValue(item, (Map<?, ?>) items, depth + 1)) return false;
            }
            return true;
        }
        // Unsupported or missing schemas fail closed instead of becoming arbitrary arguments.
        return false;
    }

    private static boolean withinBounds(double value, Map<?, ?> spec) {
        Object minimum = spec.get("minimum");
        Object maximum = spec.get("maximum");
        if (minimum instanceof Number && value < ((Number) minimum).doubleValue()) return false;
        if (maximum instanceof Number && value > ((Number) maximum).doubleValue()) return false;
        return true;
    }
}
