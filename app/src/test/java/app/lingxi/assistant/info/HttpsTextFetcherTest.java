package app.lingxi.assistant.info;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertThrows;

public final class HttpsTextFetcherTest {
    @Test public void refusesNonHttpsCredentialsAndFragments() {
        HttpsTextFetcher fetcher = new HttpsTextFetcher();
        assertThrows(IOException.class,
                () -> fetcher.get("http://example.org/weather", null, 1_000L));
        assertThrows(IOException.class,
                () -> fetcher.get("https://user@example.org/weather", null, 1_000L));
        assertThrows(IOException.class,
                () -> fetcher.get("https://example.org/weather#private", null, 1_000L));
    }
}
