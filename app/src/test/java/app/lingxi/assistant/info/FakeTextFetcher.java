package app.lingxi.assistant.info;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import app.lingxi.assistant.llm.CancelToken;

final class FakeTextFetcher implements TextFetcher {
    final Map<String, String> responses = new HashMap<>();
    final Set<String> failures = new HashSet<>();
    final List<String> requests = new ArrayList<>();

    @Override public String get(String url, CancelToken token, long timeoutMs)
            throws IOException {
        requests.add(url);
        if (token != null) token.check();
        for (String marker : failures) {
            if (url.contains(marker)) throw new IOException("fake failure: " + marker);
        }
        for (Map.Entry<String, String> response : responses.entrySet()) {
            if (url.contains(response.getKey())) return response.getValue();
        }
        throw new IOException("no fake response for " + url);
    }
}
