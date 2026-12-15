package app.lingxi.assistant.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Minimal HTTP/1.1 server for unit tests.
 *
 * <p>Android's {@code android.jar} test platform does not expose {@code com.sun.net.httpserver},
 * so tests use this ServerSocket-based server instead. It supports exactly what the LLM/MCP
 * clients need: one request per connection, request headers + body capture, chunked or
 * fixed-length streaming responses, and a hook to hold a stream open for cancellation tests.
 */
public final class TinyHttpServer implements AutoCloseable {
    public interface Handler {
        /** Handles one request; writes a raw HTTP response (status line + headers + body). */
        void handle(Request request, Response response) throws IOException;
    }

    public static final class Request {
        public final String method;
        public final String path;
        public final Map<String, String> headers;
        public final String body;

        Request(String method, String path, Map<String, String> headers, String body) {
            this.method = method;
            this.path = path;
            this.headers = headers;
            this.body = body;
        }

        public String header(String name) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name)) {
                    return entry.getValue();
                }
            }
            return null;
        }
    }

    public static final class Response implements AutoCloseable {
        private final OutputStream output;
        private final Map<String, String> extraHeaders = new LinkedHashMap<>();
        private boolean headersSent;

        Response(OutputStream output) {
            this.output = output;
        }

        public void setHeader(String name, String value) {
            if (headersSent) {
                throw new IllegalStateException("headers already sent");
            }
            extraHeaders.put(name, value);
        }

        /** Sends status + headers with chunked transfer encoding for streaming. */
        public void beginStream(int status, String contentType) throws IOException {
            writeHeaders(status, contentType, -1);
        }

        /** Sends status + headers with a fixed body length. */
        public void beginFixed(int status, String contentType, int length) throws IOException {
            writeHeaders(status, contentType, length);
        }

        public void writeChunk(String text) throws IOException {
            byte[] payload = text.getBytes(StandardCharsets.UTF_8);
            output.write((Integer.toHexString(payload.length) + "\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            output.write(payload);
            output.write("\r\n".getBytes(StandardCharsets.UTF_8));
            output.flush();
        }

        public void writeBody(String text) throws IOException {
            output.write(text.getBytes(StandardCharsets.UTF_8));
            output.flush();
        }

        public void finishChunked() throws IOException {
            output.write("0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            output.flush();
        }

        @Override
        public void close() {
            try {
                output.close();
            } catch (IOException ignored) {
            }
        }

        private void writeHeaders(int status, String contentType, int length) throws IOException {
            if (headersSent) {
                throw new IllegalStateException("headers already sent");
            }
            headersSent = true;
            StringBuilder head = new StringBuilder();
            head.append("HTTP/1.1 ").append(status).append(" OK\r\n");
            head.append("Content-Type: ").append(contentType).append("\r\n");
            if (length >= 0) {
                head.append("Content-Length: ").append(length).append("\r\n");
            } else {
                head.append("Transfer-Encoding: chunked\r\n");
            }
            for (Map.Entry<String, String> header : extraHeaders.entrySet()) {
                head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            output.write(head.toString().getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }

    private final ServerSocket serverSocket;
    private final Handler handler;
    private Thread acceptor;
    private volatile boolean closed;

    private TinyHttpServer(ServerSocket serverSocket, Handler handler) {
        this.serverSocket = serverSocket;
        this.handler = handler;
    }

    public static TinyHttpServer start(Handler handler) throws IOException {
        ServerSocket socket = new ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"));
        TinyHttpServer server = new TinyHttpServer(socket, handler);
        server.acceptor = new Thread(server::acceptLoop, "tiny-http");
        server.acceptor.setDaemon(true);
        server.acceptor.start();
        return server;
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port();
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket socket = serverSocket.accept();
                Thread worker = new Thread(() -> serve(socket), "tiny-http-worker");
                worker.setDaemon(true);
                worker.start();
            } catch (IOException e) {
                if (!closed) {
                    return;
                }
            }
        }
    }

    private void serve(Socket socket) {
        try (Socket client = socket) {
            client.setSoTimeout(10_000);
            InputStream input = client.getInputStream();
            String requestLine = readLine(input);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                return;
            }
            Map<String, String> headers = new HashMap<>();
            String line;
            while ((line = readLine(input)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    headers.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
                }
            }
            int contentLength = 0;
            String lengthValue = headers.get("Content-Length");
            if (lengthValue != null) {
                contentLength = Integer.parseInt(lengthValue.trim());
            }
            String body = contentLength > 0 ? readFully(input, contentLength) : "";
            Request request = new Request(parts[0], parts[1], headers, body);
            try (Response response = new Response(client.getOutputStream())) {
                handler.handle(request, response);
            }
        } catch (IOException ignored) {
            // client disconnected (e.g. cancelled mid-stream)
        }
    }

    private static String readLine(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int previous = -1;
        int current;
        while ((current = input.read()) >= 0) {
            if (previous == '\r' && current == '\n') {
                byte[] bytes = out.toByteArray();
                return new String(bytes, 0, Math.max(0, bytes.length - 1), StandardCharsets.UTF_8);
            }
            out.write(current);
            previous = current;
        }
        return out.size() == 0 ? null : new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String readFully(InputStream input, int length) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[Math.min(length, 4096)];
        int remaining = length;
        while (remaining > 0) {
            int count = input.read(buffer, 0, Math.min(buffer.length, remaining));
            if (count < 0) {
                break;
            }
            out.write(buffer, 0, count);
            remaining -= count;
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    @Override
    public void close() {
        closed = true;
        try {
            serverSocket.close();
        } catch (IOException ignored) {
        }
    }
}
