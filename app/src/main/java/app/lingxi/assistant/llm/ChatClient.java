package app.lingxi.assistant.llm;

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
import java.util.concurrent.TimeUnit;

/**
 * Minimal streaming OpenAI-compatible chat client.
 *
 * <p>Design constraints for the elderly voice assistant: thinking is always disabled, requests
 * are cancellable by closing the HTTP connection, and tool-call argument deltas are assembled
 * fully before any tool may execute.
 */
public final class ChatClient {
    private static final int MAX_HTTP_ATTEMPTS = 4;
    private static final long[] RETRY_BACKOFF_MS = {250L, 500L, 1_000L};
    /** Hard cap on one streamed completion; a runaway stream must not exhaust memory. */
    private static final long MAX_STREAM_CHARS = 4_000_000L;

    /** A non-200 response with its attempt number for diagnostics. */
    public static final class HttpStatusException extends IOException {
        private final int status;

        HttpStatusException(int status, String detail, int attempt) {
            super("HTTP " + status + " (attempt " + attempt + "/" + MAX_HTTP_ATTEMPTS + ")"
                    + (detail.isEmpty() ? "" : ": " + detail));
            this.status = status;
        }

        public int getStatus() {
            return status;
        }

        /** Only transient statuses may be retried; auth/bad-request failures fail fast. */
        boolean isRetryable() {
            return status == 408 || status == 425 || status == 429
                    || status == 500 || status == 502 || status == 503 || status == 504;
        }
    }

    /**
     * The provider stream violated the protocol: it ended without a completion signal,
     * carried invalid tool-call arguments, or was truncated while requesting tools.
     * Callers must treat this as "no response" and never execute partial tool calls.
     */
    public static final class ProtocolException extends IOException {
        ProtocolException(String message) {
            super(message);
        }
    }

    /** Normalizes a base URL to the chat completions endpoint. */
    public static String normalizeChatUrl(String baseUrl) {
        if (baseUrl == null) {
            throw new IllegalArgumentException("empty base url");
        }
        String trimmed = baseUrl.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("empty base url");
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        if (trimmed.endsWith("/v1")) {
            return trimmed + "/chat/completions";
        }
        return trimmed + "/v1/chat/completions";
    }

    private final String apiKey;
    private final String baseUrlField;

    public ChatClient(String baseUrl, String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.baseUrlField = normalizeChatUrl(baseUrl);
    }

    public ChatResponse stream(List<Map<String, Object>> messages,
                               List<ToolSpec> tools,
                               String model,
                               CancelToken token,
                               long timeoutMs) throws IOException {
        return stream(messages, tools, model, token, timeoutMs, () -> { });
    }

    /** Recheck screen permission and task ownership for every attempt, including retries. */
    public ChatResponse stream(List<Map<String, Object>> messages, List<ToolSpec> tools,
                               String model, CancelToken token, long timeoutMs,
                               Runnable beforeUpload) throws IOException {
        long deadlineNs = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
        for (int attempt = 1; ; attempt++) {
            long remainingMs = remainingMs(deadlineNs);
            if (remainingMs <= 0L) throw new IOException("model deadline reached");
            try {
                return streamOnce(messages, tools, model, token, remainingMs, attempt, beforeUpload);
            } catch (HttpStatusException error) {
                if (token != null) token.check();
                if (!error.isRetryable() || attempt >= MAX_HTTP_ATTEMPTS) throw error;
                long pauseMs = Math.min(RETRY_BACKOFF_MS[attempt - 1], remainingMs(deadlineNs));
                if (pauseMs <= 0L) throw error;
                pauseBeforeRetry(pauseMs, token);
            }
        }
    }

    private ChatResponse streamOnce(List<Map<String, Object>> messages,
                                    List<ToolSpec> tools,
                                    String model,
                                    CancelToken token,
                                    long timeoutMs,
                                    int attempt, Runnable beforeUpload) throws IOException {
        if (token != null) {
            token.check();
        }
        HttpURLConnection connection = null;
        try {
            connection = open(messages, tools, model, timeoutMs, token, beforeUpload);
            int status = connection.getResponseCode();
            if (status != 200) {
                String body = readQuietly(connection.getErrorStream());
                String detail = body.replaceAll("\\s+", " ").trim();
                if (detail.length() > 120) detail = detail.substring(0, 120);
                throw new HttpStatusException(status, detail, attempt);
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    connection.getInputStream(), StandardCharsets.UTF_8))) {
                return readStream(reader, token);
            }
        } catch (IOException | RuntimeException e) {
            // Depending on the Android/JDK HTTP implementation, aborting the socket may surface
            // as IOException or as a RuntimeException from a half-closed internal connection.
            if (token != null && token.isCancelled()) {
                throw new CancelToken.CancelledException();
            }
            throw e;
        } finally {
            if (token != null) {
                token.clearAbort();
            }
            if (connection != null) connection.disconnect();
        }
    }

    private static long remainingMs(long deadlineNs) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime()));
    }

    private static void pauseBeforeRetry(long durationMs, CancelToken token) throws IOException {
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs);
        while (System.nanoTime() < deadlineNs) {
            if (token != null) token.check();
            long remainingMs = Math.max(1L, remainingMs(deadlineNs));
            try {
                Thread.sleep(Math.min(50L, remainingMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (token != null) token.check();
                throw new IOException("interrupted during HTTP retry", e);
            }
        }
        if (token != null) token.check();
    }

    private HttpURLConnection open(List<Map<String, Object>> messages,
                                   List<ToolSpec> tools,
                                   String model,
                                   long timeoutMs,
                                   CancelToken token, Runnable beforeUpload) throws IOException {
        Map<String, Object> body = Json.obj();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", true);
        body.put("stream_options", Json.obj("include_usage", true));
        body.put("temperature", 0.2);
        // ds-v4f = deepseek-v4.1-flash: thinking must stay off for low latency.
        Map<String, Object> thinking = Json.obj();
        thinking.put("type", "disabled");
        body.put("thinking", thinking);
        if (tools != null && !tools.isEmpty()) {
            List<Object> declarations = new ArrayList<>();
            for (ToolSpec tool : tools) {
                declarations.add(tool.toOpenAi());
            }
            body.put("tools", declarations);
            body.put("tool_choice", "auto");
        }
        byte[] payload = Json.write(body).getBytes(StandardCharsets.UTF_8);
        URL url = new URL(normalizeChatUrl(baseUrl()));
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        // Never follow redirects automatically: a 3xx must not forward the Authorization
        // header or the request body to an attacker-chosen URL.
        connection.setInstanceFollowRedirects(false);
        if (token != null) {
            // Register before DNS/connect/output so preemption cannot leave the single worker
            // stuck behind an old request for the whole connect timeout.
            token.onAbort(connection::disconnect);
        }
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout((int) Math.min(timeoutMs, 10_000L));
            connection.setReadTimeout((int) timeoutMs);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream");
            if (!apiKey.isEmpty()) {
                connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            }
            try (OutputStream output = connection.getOutputStream()) {
                beforeUpload.run();
                if (token != null) token.check();
                output.write(payload);
                output.flush();
            }
            return connection;
        } catch (IOException | RuntimeException e) {
            connection.disconnect();
            throw e;
        }
    }

    private String baseUrl() {
        return baseUrlField;
    }

    private static ChatResponse readStream(BufferedReader reader, CancelToken token)
            throws IOException {
        StringBuilder content = new StringBuilder();
        Map<Integer, ToolAccumulator> tools = new LinkedHashMap<>();
        String finishReason = "";
        boolean sawDone = false;
        boolean malformed = false;
        long totalChars = 0L;
        long promptTokens = -1L;
        long promptCacheHitTokens = -1L;
        long promptCacheMissTokens = -1L;
        String line;
        while ((line = reader.readLine()) != null) {
            if (token != null) {
                token.check();
            }
            totalChars += line.length();
            if (totalChars > MAX_STREAM_CHARS) {
                throw new ProtocolException("model stream exceeded the size limit");
            }
            if (!line.startsWith("data:")) {
                continue;
            }
            String data = line.substring(5).trim();
            if (data.isEmpty() || "[DONE]".equals(data)) {
                if ("[DONE]".equals(data)) {
                    sawDone = true;
                    break;
                }
                continue;
            }
            Map<String, Object> event;
            try {
                event = Json.parseObject(data);
            } catch (RuntimeException e) {
                malformed = true;
                continue;
            }
            if (event.containsKey("error")) throw new ProtocolException("model reported an error");
            Object usageValue = event.get("usage");
            if (usageValue instanceof Map) {
                Map<?, ?> usage = (Map<?, ?>) usageValue;
                promptTokens = longValue(usage.get("prompt_tokens"), promptTokens);
                promptCacheHitTokens = longValue(
                        usage.get("prompt_cache_hit_tokens"), promptCacheHitTokens);
                promptCacheMissTokens = longValue(
                        usage.get("prompt_cache_miss_tokens"), promptCacheMissTokens);
            }
            Object choicesValue = event.get("choices");
            if (!(choicesValue instanceof List) || ((List<?>) choicesValue).isEmpty()) {
                continue;
            }
            Object choiceValue = ((List<?>) choicesValue).get(0);
            if (!(choiceValue instanceof Map)) {
                continue;
            }
            Map<?, ?> choice = (Map<?, ?>) choiceValue;
            Object reasonValue = choice.get("finish_reason");
            if (reasonValue != null) {
                finishReason = String.valueOf(reasonValue);
            }
            Object deltaValue = choice.get("delta");
            if (!(deltaValue instanceof Map)) {
                continue;
            }
            Map<?, ?> delta = (Map<?, ?>) deltaValue;
            Object contentValue = delta.get("content");
            if (contentValue instanceof String) {
                content.append(contentValue);
            }
            Object toolCallsValue = delta.get("tool_calls");
            if (!(toolCallsValue instanceof List)) {
                continue;
            }
            for (Object item : (List<?>) toolCallsValue) {
                if (!(item instanceof Map)) {
                    continue;
                }
                Map<?, ?> toolDelta = (Map<?, ?>) item;
                Object indexValue = toolDelta.get("index");
                int index = indexValue instanceof Number
                        ? ((Number) indexValue).intValue() : 0;
                ToolAccumulator accumulator = tools.get(index);
                if (accumulator == null) {
                    accumulator = new ToolAccumulator();
                    tools.put(index, accumulator);
                }
                Object idValue = toolDelta.get("id");
                if (idValue != null) {
                    accumulator.id = String.valueOf(idValue);
                }
                Object functionValue = toolDelta.get("function");
                if (!(functionValue instanceof Map)) {
                    continue;
                }
                Map<?, ?> function = (Map<?, ?>) functionValue;
                Object nameValue = function.get("name");
                if (nameValue != null) {
                    accumulator.name = String.valueOf(nameValue);
                }
                Object argumentsValue = function.get("arguments");
                if (argumentsValue != null) {
                    accumulator.arguments.append(argumentsValue);
                }
            }
        }
        if (!sawDone && finishReason.isEmpty()) {
            throw new ProtocolException(
                    "model stream ended without a completion signal; refusing partial result");
        }
        List<ToolCall> calls = new ArrayList<>();
        for (ToolAccumulator accumulator : tools.values()) {
            if (accumulator.name.isEmpty()) {
                throw new ProtocolException("model stream contained a tool call without a name");
            }
            Map<String, Object> parsed = new LinkedHashMap<>();
            String raw = accumulator.arguments.toString();
            if (!raw.trim().isEmpty()) {
                Object value;
                try {
                    value = Json.parse(raw);
                } catch (RuntimeException e) {
                    throw new ProtocolException(
                            "model stream contained invalid tool-call arguments");
                }
                if (!(value instanceof Map)) {
                    throw new ProtocolException(
                            "model stream contained invalid tool-call arguments");
                }
                for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                    parsed.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            calls.add(new ToolCall(accumulator.id, accumulator.name, parsed));
        }
        if (!calls.isEmpty() && (malformed || !"tool_calls".equals(finishReason))) {
            throw new ProtocolException(
                    "model stream was truncated or invalid while requesting tool calls");
        }
        return new ChatResponse(content.toString(), calls, finishReason,
                promptTokens, promptCacheHitTokens, promptCacheMissTokens);
    }

    private static long longValue(Object value, long fallback) {
        if (value instanceof Number) return ((Number) value).longValue();
        if (value instanceof String) {
            try {
                return Long.parseLong((String) value);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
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

    private static final class ToolAccumulator {
        String id = "";
        String name = "";
        final StringBuilder arguments = new StringBuilder();
    }
}
