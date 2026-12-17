package app.lingxi.assistant.llm;

import app.lingxi.assistant.util.Json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Serializable OpenAI function-tool declaration. */
public final class ToolSpec {
    private final String name;
    private final String description;
    private final Map<String, Object> parameters;
    private final boolean destructive;

    public ToolSpec(String name, String description, Map<String, Object> parameters) {
        this(name, description, parameters, false);
    }

    public ToolSpec(String name, String description,
                    Map<String, Object> parameters, boolean destructive) {
        this.name = name;
        this.description = description == null ? "" : description;
        this.parameters = immutableMap(parameters);
        this.destructive = destructive;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public Map<String, Object> getParameters() {
        return parameters;
    }

    /** Destructive tools are executed only after the local safety policy allows them. */
    public boolean isDestructive() {
        return destructive;
    }

    public Map<String, Object> toOpenAi() {
        Map<String, Object> function = Json.obj();
        function.put("name", name);
        function.put("description", description);
        function.put("parameters", parameters);
        return Json.obj("type", "function", "function", function);
    }

    private static Map<String, Object> immutableMap(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        if (source != null) {
            for (Map.Entry<String, Object> entry : source.entrySet()) {
                copy.put(entry.getKey(), immutable(entry.getValue()));
            }
        }
        return Collections.unmodifiableMap(copy);
    }

    @SuppressWarnings("unchecked")
    private static Object immutable(Object value) {
        if (value instanceof Map) {
            return immutableMap((Map<String, Object>) value);
        }
        if (value instanceof List) {
            List<Object> copy = new ArrayList<>();
            for (Object item : (List<?>) value) copy.add(immutable(item));
            return Collections.unmodifiableList(copy);
        }
        return value;
    }
}
