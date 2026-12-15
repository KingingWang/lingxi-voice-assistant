package app.lingxi.assistant.llm;

import app.lingxi.assistant.util.Json;

import java.util.LinkedHashMap;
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
        this.description = description;
        this.parameters = parameters;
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
}
