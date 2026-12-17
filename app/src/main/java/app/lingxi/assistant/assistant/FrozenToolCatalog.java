package app.lingxi.assistant.assistant;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.util.Json;

/** One task's immutable declarations and the matching, private MCP dispatch bindings. */
final class FrozenToolCatalog {
    private static final List<String> BASE_ORDER = Collections.unmodifiableList(Arrays.asList(
            "sharjeck_execute", "memory_save", "weather_query", "news_query",
            "screen_tap", "screen_swipe", "screen_key"));

    private final List<ToolSpec> tools;
    private final Map<String, ToolSpec> byName;
    private final Map<String, McpTool> remote;
    private final byte[] serialized;

    FrozenToolCatalog(boolean visual, boolean videoGoal, Map<String, McpTool> discovered) {
        Map<String, ToolSpec> base = new LinkedHashMap<>();
        for (ToolSpec tool : ToolSchemas.baseTools()) base.put(tool.getName(), tool);
        List<ToolSpec> ordered = new ArrayList<>();
        for (String name : BASE_ORDER) {
            if (!visual && name.startsWith("screen_")) continue;
            ordered.add(base.get(name));
        }
        if (visual && videoGoal) ordered.add(ToolSchemas.videoNavigation());
        List<String> remoteNames = new ArrayList<>();
        if (discovered != null) remoteNames.addAll(discovered.keySet());
        Collections.sort(remoteNames);
        Map<String, McpTool> bindings = new LinkedHashMap<>();
        for (String name : remoteNames) {
            McpTool tool = discovered.get(name);
            ordered.add(tool.toToolSpec());
            bindings.put(name, tool);
        }
        tools = Collections.unmodifiableList(ordered);
        remote = Collections.unmodifiableMap(bindings);
        Map<String, ToolSpec> index = new LinkedHashMap<>();
        List<Object> declarations = new ArrayList<>();
        for (ToolSpec tool : tools) {
            if (tool == null || index.put(tool.getName(), tool) != null) {
                throw new IllegalArgumentException("duplicate tool declaration");
            }
            declarations.add(tool.toOpenAi());
        }
        byName = Collections.unmodifiableMap(index);
        serialized = Json.write(declarations).getBytes(StandardCharsets.UTF_8);
        if (tools.isEmpty()) throw new IllegalArgumentException("empty assistant catalog");
    }

    List<ToolSpec> tools() { return tools; }
    ToolSpec get(String name) { return byName.get(name); }
    McpTool remote(String name) { return remote.get(name); }
    Map<String, McpTool> remote() { return remote; }
    List<String> endpointNames() {
        List<String> names = new ArrayList<>();
        for (McpTool tool : remote.values()) {
            String name = tool.getServer().getConfig().getName();
            if (name != null && !name.isEmpty() && !names.contains(name)) names.add(name);
        }
        Collections.sort(names);
        return Collections.unmodifiableList(names);
    }
    boolean contains(String name) { return byName.containsKey(name); }

    /** Exact declaration-array bytes, excluding surrounding HTTP whitespace. */
    byte[] serialized() { return serialized.clone(); }
}
