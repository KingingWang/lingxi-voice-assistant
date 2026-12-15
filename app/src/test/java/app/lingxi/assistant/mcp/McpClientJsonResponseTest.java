package app.lingxi.assistant.mcp;

import app.lingxi.assistant.llm.CancelToken;
import app.lingxi.assistant.net.TinyHttpServer;
import app.lingxi.assistant.util.Json;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public final class McpClientJsonResponseTest {
    @Test
    public void acceptsPlainJsonResponsesAndDowngradesProtocol() throws IOException {
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            String body = request.body;
            if (body.contains("notifications/initialized")) {
                response.beginFixed(202, "text/plain", 0);
                return;
            }
            String payload = body.contains("initialize")
                    ? Json.write(Json.obj("jsonrpc", "2.0", "id", 1,
                            "result", Json.obj("protocolVersion", "2025-11-25")))
                    : Json.write(Json.obj("jsonrpc", "2.0", "id", 2,
                            "result", Json.obj("tools", Collections.emptyList())));
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            response.beginFixed(200, "application/json", bytes.length);
            response.writeBody(payload);
        })) {
            McpClient client = new McpClient(new McpConfig("legacy", server.baseUrl() + "/mcp",
                    "", Collections.<String>emptySet()));
            client.initialize(null, 5_000L);
            assertEquals("2025-11-25", client.negotiatedProtocol());
            assertEquals(0, client.listTools(null, 5_000L).size());
        }
    }

    @Test
    public void preCancelledTokenStopsRequestBeforeSideEffects() throws IOException {
        boolean[] served = new boolean[1];
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            served[0] = true;
            response.beginFixed(204, "text/plain", 0);
        })) {
            CancelToken token = new CancelToken();
            token.cancel();
            McpClient client = new McpClient(new McpConfig("srv", server.baseUrl() + "/mcp",
                    "", Collections.singleton("x")));
            try {
                client.initialize(token, 5_000L);
                fail("expected cancellation");
            } catch (CancelToken.CancelledException expected) {
                assertTrue(expected instanceof CancelToken.CancelledException);
            }
            assertFalse("server must not see a pre-cancelled request", served[0]);
        }
    }
}
