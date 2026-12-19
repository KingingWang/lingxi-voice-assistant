package app.lingxi.assistant.speech;

import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.net.TinyHttpServer;
import app.lingxi.assistant.util.Json;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public final class SpeechClientTest {
    @Test public void normalizesIndependentSpeechUrls() {
        assertEquals("https://h/v1/audio/speech", SpeechClient.normalizeSpeechUrl("https://h/"));
        assertEquals("https://h/v1/audio/speech", SpeechClient.normalizeSpeechUrl("https://h/v1"));
        assertEquals("https://h/v1/audio/speech",
                SpeechClient.normalizeSpeechUrl("https://h/v1/chat/completions"));
        assertEquals("https://h/v1/audio/speech",
                SpeechClient.normalizeSpeechUrl("https://h/v1/audio/speech"));
    }

    @Test public void streamsBase64PcmDeltasInOrder() throws Exception {
        byte[] first = {1, 2, 3, 4};
        byte[] second = {5, 6};
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            assertEquals("/v1/audio/speech", request.path);
            assertEquals("Bearer tts-secret", request.header("Authorization"));
            Map<String, Object> body = Json.parseObject(request.body);
            assertEquals("tts-model", body.get("model"));
            assertEquals("你好", body.get("input"));
            assertEquals("pcm", body.get("response_format"));
            assertEquals(Boolean.TRUE, body.get("stream"));
            response.beginStream(200, "text/event-stream");
            response.writeChunk(delta(first));
            response.writeChunk(delta(second));
            response.writeChunk("data: {\"type\":\"speech.audio.done\"}\n\n");
            response.finishChunked();
        })) {
            byte[] audio = new SpeechClient(server.baseUrl(), "tts-secret")
                    .synthesize("tts-model", "你好", new CancelToken(), 5_000L);
            assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6}, audio);
        }
    }

    @Test public void acceptsRawPcmForCompatibleProviders() throws Exception {
        String pcm = new String(new byte[]{1, 2, 3, 4}, StandardCharsets.ISO_8859_1);
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            response.beginFixed(200, "audio/pcm", 4);
            response.writeBody(pcm);
        })) {
            byte[] audio = new SpeechClient(server.baseUrl(), "")
                    .synthesize("model", "test", null, 5_000L);
            assertArrayEquals(new byte[]{1, 2, 3, 4}, audio);
        }
    }

    @Test public void malformedAudioAndHttpErrorsFailWithoutRetry() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            if (requests.incrementAndGet() == 1) {
                response.beginStream(200, "text/event-stream");
                response.writeChunk("data: {\"type\":\"speech.audio.delta\",\"audio\":\"%%%=\"}\n\n");
                response.writeChunk("data: [DONE]\n\n");
                response.finishChunked();
            } else {
                response.beginFixed(404, "application/json", 0);
            }
        })) {
            SpeechClient client = new SpeechClient(server.baseUrl(), "");
            try {
                client.synthesize("model", "bad base64", null, 5_000L);
                fail("malformed audio must fail");
            } catch (IOException expected) {
            }
            try {
                client.synthesize("model", "missing", null, 5_000L);
                fail("HTTP 404 must fail");
            } catch (SpeechClient.HttpStatusException expected) {
                assertEquals(404, expected.getStatus());
            }
            assertEquals(2, requests.get());
        }
    }

    private static String delta(byte[] bytes) {
        return "data: {\"type\":\"speech.audio.delta\",\"audio\":\""
                + Base64.getEncoder().encodeToString(bytes) + "\"}\n\n";
    }
}
