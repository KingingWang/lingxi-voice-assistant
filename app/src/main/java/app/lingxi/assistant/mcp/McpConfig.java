package app.lingxi.assistant.mcp;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parsed MCP endpoint configuration.
 *
 * <p>Allowed tool names are enforced locally. Server-provided annotations are display hints
 * only and never treated as an authorization boundary.
 */
public final class McpConfig {
    private final String name;
    private final String url;
    private final String bearerToken;
    private final Set<String> allowedTools;

    public McpConfig(String name, String url, String bearerToken, Set<String> allowedTools) {
        this.name = safe(name);
        this.url = safe(url);
        this.bearerToken = safe(bearerToken);
        this.allowedTools = new LinkedHashSet<>();
        if (allowedTools != null) {
            for (String tool : allowedTools) {
                if (tool != null && !tool.trim().isEmpty()) {
                    this.allowedTools.add(tool.trim());
                }
            }
        }
    }

    public String getName() {
        return name;
    }

    public String getUrl() {
        return url;
    }

    public String getBearerToken() {
        return bearerToken;
    }

    public boolean isToolAllowed(String remoteToolName) {
        // An empty list means "no tool may run"; the user must opt in per tool.
        return remoteToolName != null && allowedTools.contains(remoteToolName);
    }

    public Set<String> getAllowedTools() {
        return new LinkedHashSet<>(allowedTools);
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    /** Parses a JSON array of endpoints: [{name,url,token,allow:[tool,...]}]. */
    public static List<McpConfig> parseList(String json) {
        List<McpConfig> configs = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) {
            return configs;
        }
        Object parsed = app.lingxi.assistant.util.Json.parse(json);
        if (!(parsed instanceof List)) {
            throw new IllegalArgumentException("mcp config must be a JSON array");
        }
        for (Object item : (List<?>) parsed) {
            if (!(item instanceof Map)) {
                throw new IllegalArgumentException("expected MCP endpoint");
            }
            Map<?, ?> map = (Map<?, ?>) item;
            if (!(map.get("name") instanceof String) || !(map.get("url") instanceof String)
                    || (map.containsKey("token") && !(map.get("token") instanceof String))) {
                throw new IllegalArgumentException("invalid MCP endpoint");
            }
            Set<String> allow = new LinkedHashSet<>();
            Object allowValue = map.get("allow");
            if (allowValue instanceof List) {
                for (Object tool : (List<?>) allowValue) {
                    if (!(tool instanceof String) || ((String) tool).trim().isEmpty()) {
                        throw new IllegalArgumentException("invalid allowed tool");
                    }
                    allow.add((String) tool);
                }
            }
            configs.add(new McpConfig(
                    string(map.get("name")),
                    string(map.get("url")),
                    string(map.get("token")),
                    allow));
        }
        return configs;
    }

    private static String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
