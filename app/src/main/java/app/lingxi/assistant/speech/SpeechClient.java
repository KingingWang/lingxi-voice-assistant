package app.lingxi.assistant.speech;

import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.util.Json;

import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Minimal OpenAI-compatible speech client returning streaming 22.05 kHz PCM16 mono. */
public final class SpeechClient {
    private static final int MAX_AUDIO_BYTES = 8 * 1024 * 1024;
    private static final int MAX_INPUT_CHARS = 512;
    private static final int MAX_SSE_LINE_CHARS = 1024 * 1024;
    private static final int[] BASE64 = new int[128];

    static {
        Arrays.fill(BASE64, -1);
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        for (int i = 0; i < alphabet.length(); i++) BASE64[alphabet.charAt(i)] = i;
    }
    private static final ScheduledExecutorService DEADLINE_WATCHDOG =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "lingxi-tts-deadline");
                thread.setDaemon(true);
                return thread;
            });

    public static final class HttpStatusException extends IOException {
        private final int status;

        HttpStatusException(int status) {
            super("TTS HTTP " + status);
            this.status = status;
        }

        public int getStatus() {
            return status;
        }
    }

    private final String endpoint;
    private final String apiKey;

    public SpeechClient(String baseUrl, String apiKey) {
        endpoint = normalizeSpeechUrl(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey.trim();
    }

    public static String normalizeSpeechUrl(String baseUrl) {
        if (baseUrl == null) throw new IllegalArgumentException("empty TTS base url");
        String value = baseUrl.trim();
        if (value.isEmpty()) throw new IllegalArgumentException("empty TTS base url");
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        if (value.endsWith("/audio/speech")) return value;
        if (value.endsWith("/chat/completions")) {
            return value.substring(0, value.length() - "chat/completions".length())
                    + "audio/speech";
        }
        if (value.endsWith("/v1")) return value + "/audio/speech";
        return value + "/v1/audio/speech";
    }

    /** One attempt only: the caller owns the whole-answer Sharjeck fallback. */
    public byte[] synthesize(String model, String text, CancelToken token, long timeoutMs)
            throws IOException {
        String input = text == null ? "" : text.trim();
        if (input.isEmpty() || input.length() > MAX_INPUT_CHARS) {
            throw new IOException("invalid TTS input length");
        }
        long deadlineNs = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMs));
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        AtomicBoolean expired = new AtomicBoolean();
        ScheduledFuture<?> deadline = DEADLINE_WATCHDOG.schedule(() -> {
            expired.set(true);
            connection.disconnect();
        }, Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
        if (token != null) token.onAbort(connection::disconnect);
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setConnectTimeout((int) Math.min(10_000L, Math.max(1L, timeoutMs)));
            connection.setReadTimeout((int) Math.max(1L, timeoutMs));
            connection.setDoOutput(true);
            connection.setUseCaches(false);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream, audio/pcm");
            if (!apiKey.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            Map<String, Object> body = Json.obj();
            body.put("model", model);
            body.put("input", input);
            body.put("voice", "alloy");
            body.put("response_format", "pcm");
            body.put("stream", true);
            byte[] payload = Json.write(body).getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(payload.length);
            if (token != null) token.check();
            try (OutputStream output = connection.getOutputStream()) {
                output.write(payload);
                output.flush();
            }
            if (token != null) token.check();
            int status = connection.getResponseCode();
            if (status != 200) throw new HttpStatusException(status);
            String contentType = connection.getContentType();
            String normalizedType = contentType == null ? ""
                    : contentType.toLowerCase(Locale.ROOT);
            boolean eventStream = normalizedType.startsWith("text/event-stream");
            if (!eventStream && !normalizedType.startsWith("audio/pcm")
                    && !normalizedType.startsWith("application/octet-stream")) {
                throw new IOException("unexpected TTS content type");
            }
            try (InputStream inputStream = connection.getInputStream();
                 ByteArrayOutputStream audio = new ByteArrayOutputStream()) {
                if (eventStream) readEventStream(inputStream, audio, token, deadlineNs);
                else readRawPcm(inputStream, audio, token, deadlineNs);
                if (token != null) token.check();
                if (expired.get()) throw new IOException("TTS deadline reached");
                byte[] bytes = audio.toByteArray();
                if (bytes.length == 0 || bytes.length % 2 != 0) {
                    throw new IOException("TTS returned invalid PCM");
                }
                return bytes;
            }
        } catch (IOException | RuntimeException error) {
            if (token != null && token.isCancelled()) throw new CancelToken.CancelledException();
            if (expired.get()) throw new IOException("TTS deadline reached");
            throw error;
        } finally {
            deadline.cancel(false);
            if (token != null) token.clearAbort();
            connection.disconnect();
        }
    }

    private static void readRawPcm(InputStream input, ByteArrayOutputStream audio,
                                   CancelToken token, long deadlineNs) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            if (token != null) token.check();
            if (read == 0) continue;
            append(audio, buffer, 0, read);
            checkDeadline(deadlineNs);
        }
    }

    private static void readEventStream(InputStream input, ByteArrayOutputStream audio,
                                        CancelToken token, long deadlineNs) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        boolean done = false;
        String line;
        while ((line = reader.readLine()) != null) {
            if (token != null) token.check();
            checkDeadline(deadlineNs);
            if (line.length() > MAX_SSE_LINE_CHARS) throw new IOException("TTS event too large");
            if (!line.startsWith("data:")) continue;
            String data = line.substring(5).trim();
            if (data.isEmpty()) continue;
            if ("[DONE]".equals(data)) {
                done = true;
                break;
            }
            Map<String, Object> event;
            try {
                event = Json.parseObject(data);
            } catch (RuntimeException malformed) {
                throw new IOException("malformed TTS event");
            }
            if (event.containsKey("error")) throw new IOException("TTS event reported an error");
            String type = String.valueOf(event.get("type"));
            if ("speech.audio.done".equals(type)) {
                done = true;
                break;
            }
            if (!"speech.audio.delta".equals(type)) continue;
            Object encoded = event.get("audio");
            if (!(encoded instanceof String)) throw new IOException("TTS audio delta is missing");
            byte[] decoded = decodeBase64((String) encoded);
            append(audio, decoded, 0, decoded.length);
        }
        if (!done) throw new IOException("TTS event stream ended early");
    }

    private static void checkDeadline(long deadlineNs) throws IOException {
        if (System.nanoTime() >= deadlineNs) throw new IOException("TTS deadline reached");
    }

    private static void append(ByteArrayOutputStream audio, byte[] bytes, int offset, int length)
            throws IOException {
        if (audio.size() + length > MAX_AUDIO_BYTES) {
            throw new IOException("TTS audio exceeded the size limit");
        }
        audio.write(bytes, offset, length);
    }

    /** Android 7-compatible base64 decoder; keeps protocol parsing testable on the JVM. */
    private static byte[] decodeBase64(String value) throws IOException {
        if (value.isEmpty() || value.length() % 4 != 0) throw new IOException("invalid TTS base64");
        ByteArrayOutputStream decoded = new ByteArrayOutputStream(value.length() * 3 / 4);
        int accumulator = 0;
        int bits = -8;
        boolean padding = false;
        int paddingCount = 0;
        for (int i = 0; i < value.length(); i++) {
            char current = value.charAt(i);
            if (current == '=') {
                padding = true;
                paddingCount++;
                if (paddingCount > 2 || i < value.length() - 2) {
                    throw new IOException("invalid TTS base64 padding");
                }
                continue;
            }
            if (padding || current >= BASE64.length || BASE64[current] < 0) {
                throw new IOException("invalid TTS base64 data");
            }
            accumulator = (accumulator << 6) | BASE64[current];
            bits += 6;
            if (bits >= 0) {
                decoded.write((accumulator >> bits) & 0xFF);
                bits -= 8;
            }
        }
        return decoded.toByteArray();
    }
}
