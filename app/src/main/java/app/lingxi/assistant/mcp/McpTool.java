package app.lingxi.assistant.mcp;

import app.lingxi.assistant.llm.ToolSpec;
import app.lingxi.assistant.util.Json;

import java.util.Map;

/** One tool exposed by a remote MCP server, mapped to an OpenAI tool declaration. */
public final class McpTool {
    private final McpClient server;
    private final String remoteName;
    private final String description;
    private final Map<String, Object> inputSchema;
    private final String localName;

    public McpTool(McpClient server, String remoteName, String description,
                   Map<String, Object> inputSchema) {
        this(server, remoteName, description, inputSchema, server.localToolName(remoteName));
    }

    /** Binds the exact frozen public alias; execution never recomputes a different name. */
    public McpTool(McpClient server, String remoteName, String description,
                   Map<String, Object> inputSchema, String localName) {
        this.server = server;
        this.remoteName = remoteName;
        this.description = description == null ? "" : description;
        this.inputSchema = inputSchema == null
                ? Json.obj("type", "object", "properties", Json.obj()) : inputSchema;
        this.localName = localName;
    }

    public McpClient getServer() {
        return server;
    }

    public String getRemoteName() {
        return remoteName;
    }

    public String getLocalName() {
        return localName;
    }

    public String getDescription() {
        return description;
    }

    public ToolSpec toToolSpec() {
        return new ToolSpec(localName, description, inputSchema);
    }
}
