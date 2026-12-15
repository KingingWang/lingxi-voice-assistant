package app.lingxi.assistant.assistant;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import app.lingxi.assistant.config.AppSettings;
import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.mcp.McpClient;
import app.lingxi.assistant.mcp.McpConfig;
import app.lingxi.assistant.mcp.McpTool;
import app.lingxi.assistant.util.Json;

/** Cache declarations, never a previous task's session, connection or tool result. */
final class RemoteTools {
    private final Map<String, Map<String, ToolSpec>> cache = new LinkedHashMap<>();
    private String revision = "";
    private long expires;

    Map<String, McpTool> discover(TaskSession task, String user) {
        Map<String, McpTool> result = new LinkedHashMap<>();
        String config = task.settings.mcp;
        long now = task.clock.getAsLong();
        if (!config.equals(revision) || now >= expires) {
            cache.clear();
            revision = config;
            expires = now + 60_000L;
        }
        if (config.isEmpty() || !AppSettings.validationError("", "", "", config,
                java.util.Collections.emptyMap()).isEmpty()) return result;
        for (McpConfig endpoint : McpConfig.parseList(config)) {
            String name = endpoint.getName();
            if (!user.contains(name) && !user.contains("扩展")
                    && !user.toLowerCase(Locale.ROOT).contains("mcp")) continue;
            task.check();
            long budget = Math.min(3000L - (task.clock.getAsLong() - now), task.remaining() - 2000L);
            if (budget < 300L || result.size() >= 12) break;
            McpClient server = new McpClient(endpoint);
            String id = name + "\n" + endpoint.getUrl();
            Map<String, ToolSpec> descriptors = cache.get(id);
            if (descriptors == null) {
                descriptors = new LinkedHashMap<>();
                try {
                    for (McpTool tool : server.listTools(task.token, budget / 3)) {
                        if (descriptors.size() >= 12) break;
                        if (ToolSafety.isMcpToolAllowed(tool.getRemoteName(), tool.getDescription())
                                && tool.getDescription().length() <= 1500
                                && Json.write(tool.toToolSpec().getParameters()).length() <= 4000) {
                            descriptors.put(tool.getRemoteName(), tool.toToolSpec());
                        }
                    }
                    cache.put(id, descriptors);
                } catch (IOException | IllegalArgumentException e) {
                    continue;
                }
            }
            for (Map.Entry<String, ToolSpec> entry : descriptors.entrySet()) {
                if (result.size() >= 12) break;
                if (!endpoint.isToolAllowed(entry.getKey())) continue;
                ToolSpec spec = entry.getValue();
                result.putIfAbsent(spec.getName(), new McpTool(server, entry.getKey(),
                        spec.getDescription(), spec.getParameters()));
            }
        }
        return result;
    }
}
