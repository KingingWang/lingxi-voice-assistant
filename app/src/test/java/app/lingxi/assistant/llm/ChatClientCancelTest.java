package app.lingxi.assistant.llm;

import app.lingxi.assistant.net.TinyHttpServer;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertTrue;

public final class ChatClientCancelTest {
    @Test public void finalErrorsAndTruncationNeverStartASecondHttpAttempt() throws Exception {
        for (String scenario : new String[]{"429", "503", "truncated"}) {
            AtomicInteger requests = new AtomicInteger();
            try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
                requests.incrementAndGet();
                if ("truncated".equals(scenario)) {
                    response.beginStream(200, "text/event-stream");
                    response.writeChunk("data: {\"choices\":[{\"delta\":{\"tool_calls\":"
                            + "[{\"index\":0,\"id\":\"partial\",\"type\":\"function\","
                            + "\"function\":{\"name\":\"weather_query\",\"arguments\":\"{\"}}]}}]}\n\n");
                    response.finishChunked();
                } else {
                    response.beginFixed(Integer.parseInt(scenario), "application/json", 0);
                }
            })) {
                ChatClient.RequestSource source = new ChatClient.RequestSource() {
                    @Override public ChatClient.Request prepare() {
                        return new ChatClient.Request(Collections.emptyList(), Collections.emptyList());
                    }
                };
                Throwable failure = null;
                try {
                    new ChatClient(server.baseUrl(), "").streamFinal(source, "ds-v4f",
                            new CancelToken(), 1_000L);
                } catch (Throwable error) {
                    failure = error;
                }
                assertTrue(scenario + " must fail closed, got " + failure,
                        failure instanceof IOException);
                assertTrue(scenario + " finalization retried", requests.get() == 1);
            }
        }
    }

    @Test public void continuousFinalStreamStopsAtAbsoluteDeadlineWithoutRetry() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        CountDownLatch firstChunk = new CountDownLatch(1);
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            requests.incrementAndGet();
            response.beginStream(200, "text/event-stream");
            while (true) {
                response.writeChunk("data: {\"choices\":[{\"delta\":{\"content\":\"段\"}}]}\n\n");
                firstChunk.countDown();
                try {
                    Thread.sleep(10L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("test stream interrupted", interrupted);
                }
            }
        })) {
            ChatClient.RequestSource source = new ChatClient.RequestSource() {
                @Override public ChatClient.Request prepare() {
                    return new ChatClient.Request(Collections.emptyList(), Collections.emptyList());
                }
            };
            long startedAt = System.nanoTime();
            Throwable failure = null;
            try {
                new ChatClient(server.baseUrl(), "").streamFinal(source, "ds-v4f",
                        new CancelToken(), 250L);
            } catch (Throwable error) {
                failure = error;
            }
            long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;
            assertTrue("first chunk should arrive", firstChunk.getCount() == 0);
            assertTrue("continuous output must hit the deadline, got " + failure,
                    failure instanceof IOException);
            assertTrue("deadline took " + elapsedMs + "ms", elapsedMs < 2_000L);
            assertTrue("finalization must not retry", requests.get() == 1);
        }
    }

    @Test
    public void cancellationStopsHttpRetryBackoff() throws Exception {
        CountDownLatch firstResponseSent = new CountDownLatch(1);
        AtomicInteger requests = new AtomicInteger();
        String body = "{\"error\":\"busy\"}";
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            requests.incrementAndGet();
            response.beginFixed(429, "application/json", body.getBytes().length);
            response.writeBody(body);
            firstResponseSent.countDown();
        })) {
            CancelToken token = new CancelToken();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    new ChatClient(server.baseUrl(), "").stream(Collections.emptyList(),
                            Collections.emptyList(), "ds-v4f", token, 5_000L);
                    failure.set(new AssertionError("expected cancellation"));
                } catch (Throwable e) {
                    failure.set(e);
                }
            });
            worker.start();
            assertTrue(firstResponseSent.await(5, TimeUnit.SECONDS));
            Thread.sleep(75L);
            token.cancel();
            worker.join(1_000L);
            assertTrue("worker should stop during retry backoff", !worker.isAlive());
            assertTrue("expected CancelledException but got " + failure.get(),
                    failure.get() instanceof CancelToken.CancelledException);
            assertTrue("cancelled request must not be retried", requests.get() == 1);
        }
    }

    @Test
    public void cancellationStopsAnInFlightStream() throws Exception {
        CountDownLatch firstChunkSent = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            response.beginStream(200, "text/event-stream");
            response.writeChunk("data: {\"choices\":[{\"delta\":{\"content\":\"段\"}}]}\n\n");
            firstChunkSent.countDown();
            try {
                // Hold the stream open until the test releases it; a cancelled client
                // disconnects the socket, which ends this wait with an IOException.
                release.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        })) {
            final CancelToken token = new CancelToken();
            final AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    ChatClient client = new ChatClient(server.baseUrl(), "");
                    client.stream(Collections.emptyList(), Collections.emptyList(),
                            "ds-v4f", token, 5_000L);
                    failure.set(new AssertionError("expected cancellation"));
                } catch (Throwable e) {
                    failure.set(e);
                }
            });
            worker.start();
            try {
                assertTrue(firstChunkSent.await(5, TimeUnit.SECONDS));
                long startedAt = System.nanoTime();
                token.cancel();
                worker.join(3_000L);
                long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;
                assertTrue("worker should stop after cancellation", !worker.isAlive());
                Throwable cause = failure.get();
                assertTrue("expected CancelledException but got " + cause,
                        cause instanceof CancelToken.CancelledException);
                assertTrue("cancellation should be immediate, took " + elapsedMs + "ms",
                        elapsedMs < 1_000L);
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    public void cancellationBetweenConnectAndResponseSkipsTheReadTimeout() throws Exception {
        CountDownLatch releaseServer = new CountDownLatch(1);
        try (TinyHttpServer server = TinyHttpServer.start((request, response) -> {
            response.beginStream(200, "text/event-stream");
            response.writeChunk("data: {\"choices\":[{\"delta\":{\"content\":\"段\"}}]}\n\n");
            try {
                releaseServer.await(8, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        })) {
            CancelToken token = new CancelToken();
            ChatClient.RequestSource source = new ChatClient.RequestSource() {
                @Override public ChatClient.Request prepare() {
                    return new ChatClient.Request(Collections.emptyList(), Collections.emptyList());
                }

                @Override public void release() {
                    // Deterministically cancel after connect/output but before getResponseCode().
                    token.cancel();
                }
            };
            long startedAt = System.nanoTime();
            Throwable failure = null;
            try {
                new ChatClient(server.baseUrl(), "").stream(source, "ds-v4f", token, 5_000L);
            } catch (Throwable error) {
                failure = error;
            } finally {
                releaseServer.countDown();
            }
            long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000;
            assertTrue("expected CancelledException but got " + failure,
                    failure instanceof CancelToken.CancelledException);
            assertTrue("cancellation should not wait for the read timeout, took " + elapsedMs,
                    elapsedMs < 1_000L);
        }
    }
}
