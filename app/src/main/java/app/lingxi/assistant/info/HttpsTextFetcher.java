package app.lingxi.assistant.info;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import app.lingxi.assistant.llm.CancelToken;

/** Fixed, credential-free HTTPS GET client with no redirects and a bounded response body. */
public final class HttpsTextFetcher implements TextFetcher {
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;
    private static final String USER_AGENT = "LingxiVoiceAssistant/0.2";

    @Override
    public String get(String url, CancelToken token, long timeoutMs) throws IOException {
        if (token != null) token.check();
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IOException("direct information service requires HTTPS");
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setInstanceFollowRedirects(false);
        if (token != null) token.onAbort(connection::disconnect);
        try {
            int timeout = (int) Math.max(1L, Math.min(timeoutMs, 15_000L));
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(timeout);
            connection.setReadTimeout(timeout);
            connection.setRequestProperty("Accept", "application/json, application/xml, text/xml");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("direct information service returned HTTP " + status);
            }
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8_192];
                int total = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (token != null) token.check();
                    total += count;
                    if (total > MAX_RESPONSE_BYTES) {
                        throw new IOException("direct information response is too large");
                    }
                    output.write(buffer, 0, count);
                }
                return new String(output.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException error) {
            if (token != null && token.isCancelled()) {
                throw new CancelToken.CancelledException();
            }
            throw error;
        } finally {
            if (token != null) token.clearAbort();
            connection.disconnect();
        }
    }
}
