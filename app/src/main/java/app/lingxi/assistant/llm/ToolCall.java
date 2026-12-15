package app.lingxi.assistant.llm;

import java.util.LinkedHashMap;
import java.util.Map;

/** A fully assembled function call returned by the model. */
public final class ToolCall {
    private final String id;
    private final String name;
    private final Map<String, Object> arguments;

    public ToolCall(String id, String name, Map<String, Object> arguments) {
        this.id = id;
        this.name = name;
        this.arguments = arguments == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(arguments);
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public Map<String, Object> getArguments() {
        return arguments;
    }

    public String argumentString(String key) {
        Object value = arguments.get(key);
        return value == null ? null : String.valueOf(value);
    }
}
