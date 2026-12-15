package app.lingxi.assistant.mcp;

import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal MCP client over Streamable HTTP.
 *
 * <p>Supported surface: initialize, tools/list and tools/call, JSON or SSE responses, Bearer
 * auth, per-tool allow list, per-call timeout and cooperative cancellation. stdio transports,
 * resources, prompts and long-lived subscriptions are intentionally out of scope.
 */
public final class McpClient {
    public static final String PROTOCOL_2026_07_28 = "2026-07-28"; // Current published schema.
    public static final String PROTOCOL_2025_11_25 = "2025-11-25";
    /** One MCP response body may not grow past this; oversized frames are protocol abuse. */
    private static final int MAX_RESPONSE_CHARS = 1_000_000;
    private static final int MAX_ERROR_DETAIL_CHARS = 200;

    private final McpConfig config;
    private final AtomicLong nextId = new AtomicLong(1);
    private volatile String negotiatedProtocol = PROTOCOL_2026_07_28;
    private volatile String sessionId = "";
    private volatile boolean initialized;

    public McpClient(McpConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("config");
        }
        this.config = config;
    }

    public McpConfig getConfig() {
        return config;
    }

    /** Local OpenAI tool name: mcp_{endpoint}_{remoteTool}. */
    public String localToolName(String remoteToolName) {
        String endpoint = config.getName().isEmpty() ? "server" : config.getName();
        return sanitize("mcp_" + endpoint + "_" + remoteToolName);
    }

    /** Currently negotiated protocol version, exposed for tests and diagnostics. */
    public String negotiatedProtocol() {
        return negotiatedProtocol;
    }

    public synchronized void initialize(CancelToken token, long timeoutMs) throws IOException {
        initialized = false;
        sessionId = "";
        negotiatedProtocol = PROTOCOL_2026_07_28;
        Map<String, Object> params = Json.obj(
                "protocolVersion", PROTOCOL_2026_07_28,
                "capabilities", Json.obj(),
                "clientInfo", Json.obj("name", "lingxi-voice-assistant", "version", "0.2.0"));
        Map<String, Object> response = rpc("initialize", params, token, timeoutMs);
        Object protocol = response.get("protocolVersion");
        if (!PROTOCOL_2025_11_25.equals(protocol) && !PROTOCOL_2026_07_28.equals(protocol)) {
            throw new IOException("unsupported MCP protocol version");
        }
        negotiatedProtocol = (String) protocol;
        post(Json.obj("jsonrpc", "2.0", "method", "notifications/initialized"),
                false, false, -1L, token, timeoutMs);
        initialized = true;
    }

    /** Discovers tools and keeps only locally allowed names. */
    public List<McpTool> listTools(CancelToken token, long timeoutMs) throws IOException {
        ensureInitialized(token, timeoutMs);
        Map<String, Object> response = rpc("tools/list", Json.obj(), token, timeoutMs);
        Object toolsValue = response.get("tools");
        List<McpTool> tools = new ArrayList<>();
        if (!(toolsValue instanceof List)) {
            return tools;
        }
        for (Object item : (List<?>) toolsValue) {
            if (!(item instanceof Map)) {
                continue;
            }
            Map<?, ?> tool = (Map<?, ?>) item;
            String name = String.valueOf(tool.get("name"));
            if (!config.isToolAllowed(name)) {
                continue;
            }
            Object schemaValue = tool.get("inputSchema");
            Map<String, Object> schema = schemaValue instanceof Map
                    ? copyMap(schemaValue) : Json.obj("type", "object");
            tools.add(new McpTool(this, name,
                    tool.get("description") == null ? "" : String.valueOf(tool.get("description")),
                    schema));
        }
        return tools;
    }

    /** Executes an allowed remote tool and returns its textual content. */
    public String callTool(String remoteToolName, Map<String, Object> arguments,
                           CancelToken token, long timeoutMs) throws IOException {
        if (!config.isToolAllowed(remoteToolName)) {
            throw new IOException("MCP tool not allowed: " + remoteToolName);
        }
        ensureInitialized(token, timeoutMs);
        Map<String, Object> params = Json.obj(
                "name", remoteToolName,
                "arguments", arguments == null ? Json.obj() : arguments);
        Map<String, Object> response = rpc("tools/call", params, token, timeoutMs);
        boolean isError = Boolean.TRUE.equals(response.get("isError"));
        Object resultValue = response.get("content");
        if (!(resultValue instanceof List)) {
            if (isError) {
                throw new IOException("MCP tool error: " + bounded(Json.write(response)));
            }
            return Json.write(response);
        }
        StringBuilder text = new StringBuilder();
        for (Object item : (List<?>) resultValue) {
            if (item instanceof Map && "text".equals(((Map<?, ?>) item).get("type"))) {
                Object textValue = ((Map<?, ?>) item).get("text");
                if (textValue != null) {
                    if (text.length() > 0) {
                        text.append('\n');
                    }
                    text.append(textValue);
                }
            }
        }
        if (isError) {
            throw new IOException("MCP tool error: "
                    + bounded(text.length() == 0 ? Json.write(response) : text.toString()));
        }
        return text.length() == 0 ? Json.write(response) : text.toString();
    }

    private void ensureInitialized(CancelToken token, long timeoutMs) throws IOException {
        if (!initialized) {
            initialize(token, timeoutMs);
        }
    }

    private Map<String, Object> rpc(String method, Map<String, Object> params,
                                    CancelToken token, long timeoutMs) throws IOException {
        if (token != null) {
            token.check();
        }
        long id = nextId.getAndIncrement();
        Map<String, Object> request = Json.obj(
                "jsonrpc", "2.0", "id", id, "method", method, "params", params);
        return post(request, "initialize".equals(method), true, id, token, timeoutMs);
    }

    private Map<String, Object> post(Map<String, Object> request, boolean initialize,
                                     boolean expectResult, long expectedId,
                                     CancelToken token, long timeoutMs)
            throws IOException {
        if (token != null) {
            token.check();
        }
        byte[] payload = Json.write(request).getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection)
                new URL(config.getUrl()).openConnection();
        // Never follow redirects automatically: a 3xx must not forward the Bearer token
        // or the JSON-RPC body to a different URL.
        connection.setInstanceFollowRedirects(false);
        if (token != null) {
            token.onAbort(connection::disconnect);
        }
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout((int) Math.min(timeoutMs, 10_000L));
            connection.setReadTimeout((int) timeoutMs);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json, text/event-stream");
            connection.setRequestProperty("MCP-Protocol-Version", negotiatedProtocol);
            if (!initialize && !sessionId.isEmpty()) {
                connection.setRequestProperty("MCP-Session-Id", sessionId);
            }
            if (!config.getBearerToken().isEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer " + config.getBearerToken());
            }
            try (OutputStream output = connection.getOutputStream()) {
                if (token != null) token.check();
                output.write(payload);
                output.flush();
            }
            if (token != null) {
                token.check();
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                String body = readQuietly(connection.getErrorStream());
                throw new IOException("MCP HTTP " + status + ": " + bounded(body));
            }
            if (!expectResult) {
                return Json.obj();
            }
            String contentType = connection.getHeaderField("Content-Type");
            Map<String, Object> result;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                if (contentType != null && contentType.contains("text/event-stream")) {
                    result = readSse(reader, token, expectedId);
                } else {
                    StringBuilder body = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (token != null) {
                            token.check();
                        }
                        if (body.length() > MAX_RESPONSE_CHARS) {
                            throw new IOException("MCP response exceeded the size limit");
                        }
                        body.append(line);
                    }
                    result = parseResponse(body.toString(), expectedId);
                    if (result == null) {
                        throw new IOException(
                                "MCP response did not match the current request");
                    }
                }
            }
            if (initialize) {
                sessionId = validatedSessionId(connection.getHeaderField("MCP-Session-Id"));
            }
            return result;
        } catch (IOException | RuntimeException e) {
            if (token != null && token.isCancelled()) {
                throw new CancelToken.CancelledException();
            }
            throw e;
        } finally {
            if (token != null) {
                token.clearAbort();
            }
            connection.disconnect();
        }
    }

    private static String validatedSessionId(String value) throws IOException {
        if (value == null) {
            return "";
        }
        if (value.isEmpty() || value.length() > 512) {
            throw new IOException("invalid MCP session id");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c > 0x7e) {
                throw new IOException("invalid MCP session id");
            }
        }
        return value;
    }

    private Map<String, Object> readSse(BufferedReader reader, CancelToken token, long expectedId)
            throws IOException {
        String line;
        StringBuilder data = new StringBuilder();
        while ((line = reader.readLine()) != null) {
            if (token != null) {
                token.check();
            }
            if (data.length() > MAX_RESPONSE_CHARS) {
                throw new IOException("MCP response exceeded the size limit");
            }
            if (line.isEmpty()) {
                if (data.length() > 0) {
                    // A null result means this event was a server notification or an
                    // unrelated frame; keep reading until our response id arrives.
                    Map<String, Object> matched = parseResponse(data.toString(), expectedId);
                    data.setLength(0);
                    if (matched != null) {
                        return matched;
                    }
                }
                continue;
            }
            if (line.startsWith("data:")) {
                String value = line.substring(5).trim();
                if (data.length() > 0) {
                    data.append('\n');
                }
                data.append(value);
            }
        }
        if (data.length() > 0) {
            Map<String, Object> matched = parseResponse(data.toString(), expectedId);
            if (matched != null) {
                return matched;
            }
        }
        throw new IOException("MCP SSE stream ended without response");
    }

    /**
     * Unwraps one JSON-RPC frame. Returns {@code null} for frames that must be skipped:
     * server notifications (they carry "method") and responses for other request ids.
     */
    private static Map<String, Object> parseResponse(String body, long expectedId)
            throws IOException {
        try {
            Object parsed = Json.parse(body);
            if (!(parsed instanceof Map)) {
                throw new IllegalArgumentException("expected object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> envelope = (Map<String, Object>) parsed;
            if (envelope.containsKey("method")) {
                return null;
            }
            if (!matchesId(envelope.get("id"), expectedId)) {
                return null;
            }
            if (envelope.containsKey("error")) {
                Object error = envelope.get("error");
                throw new IOException("MCP error: " + bounded(Json.write(error)));
            }
            Object result = envelope.get("result");
            if (!(result instanceof Map)) {
                throw new IOException("MCP response missing result");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> resultMap = (Map<String, Object>) result;
            return resultMap;
        } catch (IllegalArgumentException e) {
            throw new IOException("bad MCP response: " + e.getMessage(), e);
        }
    }

    private static boolean matchesId(Object idValue, long expectedId) {
        if (expectedId < 0L) {
            return false;
        }
        if (idValue instanceof Number) {
            return ((Number) idValue).doubleValue() == expectedId;
        }
        return idValue instanceof String
                && ((String) idValue).equals(Long.toString(expectedId));
    }

    private static String bounded(String value) {
        if (value == null) {
            return "";
        }
        String flat = value.replaceAll("\\s+", " ").trim();
        return flat.length() <= MAX_ERROR_DETAIL_CHARS
                ? flat : flat.substring(0, MAX_ERROR_DETAIL_CHARS) + "…";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copyMap(Object value) {
        return new LinkedHashMap<>((Map<String, Object>) value);
    }

    private static String sanitize(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_') {
                out.append(c);
            } else if (c >= 'A' && c <= 'Z') {
                out.append((char) (c - 'A' + 'a'));
            } else if (out.length() > 0 && out.charAt(out.length() - 1) != '_') {
                out.append('_');
            }
        }
        if (out.length() == 0) {
            return "mcp_tool";
        }
        char first = out.charAt(0);
        if (first >= '0' && first <= '9') {
            out.insert(0, '_');
        }
        return out.toString();
    }

    private static String readQuietly(InputStream stream) {
        if (stream == null) {
            return "";
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder out = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null && out.length() < 2_000) {
                out.append(line);
            }
            return out.toString();
        } catch (IOException e) {
            return "";
        }
    }
}
